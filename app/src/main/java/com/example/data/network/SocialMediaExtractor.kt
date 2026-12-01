package com.example.data.network

import com.example.data.model.ExtractedVideoInfo
import com.example.data.model.ExtractionErrorType
import com.example.data.model.MediaPlatform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class SocialMediaExtractor(
    private val facebookExtractor: FacebookVideoExtractor = FacebookVideoExtractor(),
    private val client: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build(),
) {
    companion object {
        private const val DESKTOP_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
        private const val MOBILE_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
        private const val IG_APP_ID = "936619743392459"

        private val json = Json { ignoreUnknownKeys = true }

        private val UNICODE_ESCAPE_REGEX = Regex("""\\+u([0-9a-fA-F]{4})""")

        private val INSTAGRAM_SHORTCODE_REGEX =
            Regex("""/(?:reel|reels|p|tv)/([A-Za-z0-9_-]+)""")

        private val CANONICAL_URL_REGEX =
            Regex("""<link[^>]+rel="canonical"[^>]+href="([^"]+)"""")

        private val OG_URL_REGEX =
            Regex("""<meta\s+property="og:url"\s+content="([^"]+)"""")

        private val INSTAGRAM_VIDEO_PATTERNS = listOf(
            Regex(""""video_url"\s*:\s*"([^"]+)""""),
            Regex(""""video_versions"\s*:\s*\[\s*\{[^}]*"url"\s*:\s*"([^"]+)""""),
            Regex(""""playable_url"\s*:\s*"([^"]+)""""),
            Regex("""<video[^>]+src="([^"]+)""""),
            Regex("""data-video-url="([^"]+)""""),
            Regex("""<meta\s+property="og:video:secure_url"\s+content="([^"]+)""""),
            Regex("""<meta\s+property="og:video"\s+content="([^"]+)""""),
            Regex(""""contentUrl"\s*:\s*"([^"]+\.mp4[^"]*)""""),
        )

        private val INSTAGRAM_IMAGE_PATTERNS = listOf(
            Regex(""""display_url"\s*:\s*"([^"]+)""""),
            Regex(""""thumbnail_src"\s*:\s*"([^"]+)""""),
            Regex("""<meta\s+property="og:image"\s+content="([^"]+)""""),
        )

        private val INSTAGRAM_AUTHOR_PATTERNS = listOf(
            Regex(""""username"\s*:\s*"([^"]+)""""),
            Regex("""<span[^>]*class="UsernameText"[^>]*>([^<]+)</span>"""),
        )

        private val PINTEREST_VIDEO_KEY_ORDER = listOf(
            "V_1080P",
            "V_720P",
            "V_480P",
            "V_EXP7",
            "V_EXP6",
            "V_EXP5",
            "V_EXP4",
            "V_EXP3",
        )

        private val PINTEREST_MP4_REGEX =
            Regex("""https:(?:\\/|/){2}v[0-9a-z-]*\.pinimg\.com(?:\\/|/)videos(?:\\/|/)[^"'\s<>]+\.mp4""")

        private val TIKTOK_PLAY_PATTERNS = listOf(
            Regex(""""playAddr"\s*:\s*"([^"]+)""""),
            Regex(""""downloadAddr"\s*:\s*"([^"]+)""""),
        )

        private val OG_TITLE_REGEX = Regex("""<meta\s+(?:property|name)="(?:og:title|twitter:title)"\s+content="([^"]+)"""")
        private val HTML_TITLE_REGEX = Regex("""<title[^>]*>([^<]+)</title>""")
        private val OG_IMAGE_REGEX = Regex("""<meta\s+property="og:image"\s+content="([^"]+)"""")
        private val OG_VIDEO_REGEX = Regex("""<meta\s+property="og:video(?::secure_url)?"\s+content="([^"]+)"""")
    }

    fun detectPlatform(rawUrl: String): MediaPlatform? {
        val host = extractHost(rawUrl) ?: return null
        return when {
            isFacebookHost(host) -> MediaPlatform.FACEBOOK
            isInstagramHost(host) -> MediaPlatform.INSTAGRAM
            isPinterestHost(host) -> MediaPlatform.PINTEREST
            isTikTokHost(host) -> MediaPlatform.TIKTOK
            else -> null
        }
    }

    fun isYouTubeUrl(rawUrl: String): Boolean {
        val host = extractHost(rawUrl) ?: return false
        return hostMatches(host, listOf("youtube.com", "youtu.be", "youtube-nocookie.com"))
    }

    suspend fun extractVideoInfo(
        rawInput: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ): ExtractionResult = withContext(Dispatchers.IO) {
        val candidateUrl = facebookExtractor.extractFirstUrl(rawInput)
            ?: return@withContext ExtractionResult.Failure(ExtractionErrorType.EMPTY_URL)

        val normalizedUrl = candidateUrl.replaceFirst("http://", "https://", ignoreCase = true)

        if (isYouTubeUrl(normalizedUrl)) {
            return@withContext ExtractionResult.Failure(ExtractionErrorType.YOUTUBE_NOT_SUPPORTED)
        }

        val platform = detectPlatform(normalizedUrl)
            ?: return@withContext ExtractionResult.Failure(ExtractionErrorType.INVALID_URL)

        when (platform) {
            MediaPlatform.FACEBOOK -> facebookExtractor.extractVideoInfo(normalizedUrl, extraHeaders)
            MediaPlatform.INSTAGRAM -> extractInstagram(normalizedUrl, extraHeaders)
            MediaPlatform.PINTEREST -> extractPinterest(normalizedUrl, extraHeaders)
            MediaPlatform.TIKTOK -> extractTikTok(normalizedUrl, extraHeaders)
            MediaPlatform.WEB -> ExtractionResult.Failure(ExtractionErrorType.INVALID_URL)
        }
    }

    private suspend fun extractInstagram(
        normalizedUrl: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ): ExtractionResult {
        val uriPath = runCatching { URI(normalizedUrl).path.lowercase() }.getOrDefault("")
        if (uriPath.endsWith(".mp4")) {
            val headers = extraHeaders + mapOf("Referer" to "https://www.instagram.com/")
            val size = fetchContentLength(normalizedUrl, headers)
            return ExtractionResult.Success(
                ExtractedVideoInfo(
                    sourceUrl = normalizedUrl,
                    resolvedUrl = normalizedUrl,
                    title = "Instagram Reel",
                    author = "Instagram",
                    thumbnailUrl = null,
                    durationMs = 0L,
                    hdUrl = normalizedUrl,
                    sdUrl = null,
                    hdSizeBytes = size,
                    sdSizeBytes = null,
                    platform = MediaPlatform.INSTAGRAM,
                    requestHeaders = headers,
                )
            )
        }

        return try {
            var resolvedUrl = normalizedUrl
            var bestParsed: ExtractedVideoInfo? = null
            var sawLoginWall = false

            // Step 1: Fetch the initial page first when it's a /share/ or instagr.am link (or to read canonical URL & HTML)
            val initialPage = runCatching { fetchHtml(normalizedUrl, MOBILE_USER_AGENT, extraHeaders) }.getOrNull()
            if (initialPage != null) {
                resolvedUrl = initialPage.finalUrl
                if (initialPage.finalUrl.contains("/accounts/login", ignoreCase = true) ||
                    initialPage.body.contains("loginForm", ignoreCase = true)
                ) {
                    sawLoginWall = true
                }

                // If canonical or og:url reveals the true /reel/<shortcode>/ URL, prefer it
                val canonical = (CANONICAL_URL_REGEX.find(initialPage.body)?.groupValues?.getOrNull(1)
                    ?: OG_URL_REGEX.find(initialPage.body)?.groupValues?.getOrNull(1))
                    ?.let(::cleanStreamUrl)
                if (canonical != null && INSTAGRAM_SHORTCODE_REGEX.containsMatchIn(canonical)) {
                    resolvedUrl = canonical
                }

                val initialParsed = parseInstagramHtml(normalizedUrl, resolvedUrl, initialPage.body)
                if (initialParsed.hdUrl != null) {
                    bestParsed = initialParsed
                }
            }

            val shortcode = extractInstagramShortcode(resolvedUrl)
                ?: extractInstagramShortcode(normalizedUrl)

            // Step 2: Instagram Public Web GraphQL API (uses WebView cookies/CSRF when logged in)
            if (bestParsed?.hdUrl == null && shortcode != null) {
                val gqlParsed = fetchInstagramGraphQl(normalizedUrl, resolvedUrl, shortcode, extraHeaders)
                if (gqlParsed != null) {
                    bestParsed = mergeInstagramInfo(bestParsed, gqlParsed)
                }
            }

            // Step 3: Instagram ?__a=1&__d=dis JSON endpoint
            if (bestParsed?.hdUrl == null && shortcode != null) {
                val apiParsed = fetchInstagramWebApi(normalizedUrl, resolvedUrl, shortcode, extraHeaders)
                if (apiParsed != null) {
                    bestParsed = mergeInstagramInfo(bestParsed, apiParsed)
                }
            }

            // Step 4: Embed endpoints (/reel/<code>/embed/captioned/ and /p/<code>/embed/)
            if (bestParsed?.hdUrl == null && shortcode != null) {
                val embedUrls = listOf(
                    "https://www.instagram.com/reel/$shortcode/embed/captioned/",
                    "https://www.instagram.com/p/$shortcode/embed/captioned/",
                    "https://www.instagram.com/p/$shortcode/embed/",
                )
                for (embedUrl in embedUrls) {
                    val embedPage = runCatching {
                        fetchHtml(
                            url = embedUrl,
                            userAgent = DESKTOP_USER_AGENT,
                            extraHeaders = extraHeaders + mapOf("Referer" to "https://www.instagram.com/"),
                        )
                    }.getOrNull() ?: continue
                    val parsed = parseInstagramHtml(normalizedUrl, resolvedUrl, embedPage.body)
                    bestParsed = mergeInstagramInfo(bestParsed, parsed)
                    if (bestParsed?.hdUrl != null) break
                }
            }

            // Step 5: Desktop UA direct HTML fallback
            if (bestParsed?.hdUrl == null) {
                val desktopPage = runCatching { fetchHtml(resolvedUrl, DESKTOP_USER_AGENT, extraHeaders) }.getOrNull()
                if (desktopPage != null) {
                    if (desktopPage.finalUrl.contains("/accounts/login", ignoreCase = true)) {
                        sawLoginWall = true
                    }
                    val parsed = parseInstagramHtml(normalizedUrl, desktopPage.finalUrl, desktopPage.body)
                    bestParsed = mergeInstagramInfo(bestParsed, parsed)
                }
            }

            val finalInfo = bestParsed
            if (finalInfo?.hdUrl == null) {
                return ExtractionResult.Failure(
                    if (sawLoginWall) ExtractionErrorType.PRIVATE_OR_LOGIN_REQUIRED
                    else ExtractionErrorType.NO_VIDEO_FOUND
                )
            }

            val mergedHeaders = extraHeaders + finalInfo.requestHeaders
            val size = fetchContentLength(finalInfo.hdUrl, mergedHeaders)
            ExtractionResult.Success(finalInfo.copy(hdSizeBytes = size, requestHeaders = mergedHeaders))
        } catch (e: Exception) {
            ExtractionResult.Failure(ExtractionErrorType.NETWORK_ERROR, e.localizedMessage)
        }
    }

    internal fun extractInstagramShortcode(url: String): String? {
        val uri = runCatching { URI(url) }.getOrNull()
        val path = uri?.path ?: url.substringBefore("?")
        if (path.startsWith("/share/", ignoreCase = true)) return null
        INSTAGRAM_SHORTCODE_REGEX.find(path)?.groupValues?.getOrNull(1)?.let { return it }

        // If Instagram redirected to /accounts/login/?next=%2Freel%2F<shortcode>%2F, recover shortcode from `next`
        val query = uri?.rawQuery.orEmpty()
        val nextParam = Regex("""(?:^|&)next=([^&]+)""").find(query)?.groupValues?.getOrNull(1)
        if (!nextParam.isNullOrBlank()) {
            val decodedNext = runCatching { URLDecoder.decode(nextParam, "UTF-8") }.getOrDefault(nextParam)
            if (!decodedNext.startsWith("/share/", ignoreCase = true)) {
                return INSTAGRAM_SHORTCODE_REGEX.find(decodedNext)?.groupValues?.getOrNull(1)
            }
        }
        return null
    }

    private fun fetchInstagramGraphQl(
        sourceUrl: String,
        resolvedUrl: String,
        shortcode: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ): ExtractedVideoInfo? {
        val docIds = listOf("8845758582119845", "10015901848480474")
        val csrfToken = extractCsrfToken(extraHeaders["Cookie"])
        for (docId in docIds) {
            val rawBody = runCatching {
                val formBody = FormBody.Builder()
                    .add("variables", """{"shortcode":"$shortcode"}""")
                    .add("doc_id", docId)
                    .build()
                val builder = Request.Builder()
                    .url("https://www.instagram.com/graphql/query")
                    .post(formBody)
                    .header("User-Agent", DESKTOP_USER_AGENT)
                    .header("Accept", "*/*")
                    .header("X-IG-App-ID", IG_APP_ID)
                    .header("X-Requested-With", "XMLHttpRequest")
                    .header("Origin", "https://www.instagram.com")
                    .header("Referer", "https://www.instagram.com/p/$shortcode/")
                extraHeaders.forEach { (k, v) -> builder.header(k, v) }
                if (!csrfToken.isNullOrBlank()) {
                    builder.header("X-CSRFToken", csrfToken)
                }
                client.newCall(builder.build()).execute().use { response ->
                    if (!response.isSuccessful) return@use null
                    response.body?.string()
                }
            }.getOrNull() ?: continue

            val parsed = parseInstagramJsonPayload(sourceUrl, resolvedUrl, rawBody)
            if (parsed?.hdUrl != null) return parsed
        }
        return null
    }

    private fun fetchInstagramWebApi(
        sourceUrl: String,
        resolvedUrl: String,
        shortcode: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ): ExtractedVideoInfo? {
        val csrfToken = extractCsrfToken(extraHeaders["Cookie"])
        val rawBody = runCatching {
            val builder = Request.Builder()
                .url("https://www.instagram.com/p/$shortcode/?__a=1&__d=dis")
                .header("User-Agent", DESKTOP_USER_AGENT)
                .header("Accept", "application/json")
                .header("X-IG-App-ID", IG_APP_ID)
                .header("Referer", "https://www.instagram.com/p/$shortcode/")
            extraHeaders.forEach { (k, v) -> builder.header(k, v) }
            if (!csrfToken.isNullOrBlank()) {
                builder.header("X-CSRFToken", csrfToken)
            }
            client.newCall(builder.build()).execute().use { response ->
                if (!response.isSuccessful) return@use null
                response.body?.string()
            }
        }.getOrNull() ?: return null

        return parseInstagramJsonPayload(sourceUrl, resolvedUrl, rawBody)
    }

    private fun extractCsrfToken(cookieHeader: String?): String? {
        if (cookieHeader.isNullOrBlank()) return null
        return Regex("""(?:^|;\s*)csrftoken=([^;]+)""")
            .find(cookieHeader)?.groupValues?.getOrNull(1)?.trim()
    }

    internal fun parseInstagramJsonPayload(
        sourceUrl: String,
        resolvedUrl: String,
        rawJson: String,
    ): ExtractedVideoInfo? {
        return runCatching {
            val root = json.parseToJsonElement(rawJson)
            val mediaObj = findInstagramMediaObject(root) ?: return null
            val videoUrl = extractInstagramVideoFromJson(mediaObj)?.let(::cleanStreamUrl)
                ?: return null

            val thumb = (mediaObj["display_url"]?.jsonPrimitive?.content
                ?: mediaObj["thumbnail_src"]?.jsonPrimitive?.content
                ?: mediaObj["image_versions2"]?.jsonObject?.get("candidates")?.jsonArray
                    ?.firstOrNull()?.jsonObject?.get("url")?.jsonPrimitive?.content)
                ?.let(::cleanStreamUrl)

            val ownerObj = mediaObj["owner"]?.jsonObject ?: mediaObj["user"]?.jsonObject
            val author = (ownerObj?.get("username")?.jsonPrimitive?.content
                ?: ownerObj?.get("full_name")?.jsonPrimitive?.content)
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: "Instagram Creator"

            val captionText = mediaObj["caption"]?.jsonObject?.get("text")?.jsonPrimitive?.content
                ?: mediaObj["edge_media_to_caption"]?.jsonObject
                    ?.get("edges")?.jsonArray?.firstOrNull()?.jsonObject
                    ?.get("node")?.jsonObject?.get("text")?.jsonPrimitive?.content
            val title = captionText
                ?.lineSequence()?.firstOrNull()?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: "Instagram Reel"

            val durationSec = mediaObj["video_duration"]?.jsonPrimitive?.doubleOrNull ?: 0.0

            ExtractedVideoInfo(
                sourceUrl = sourceUrl,
                resolvedUrl = resolvedUrl,
                title = title.take(120),
                author = author.take(60),
                thumbnailUrl = thumb,
                durationMs = (durationSec * 1000.0).toLong(),
                hdUrl = videoUrl,
                sdUrl = null,
                hdSizeBytes = null,
                sdSizeBytes = null,
                platform = MediaPlatform.INSTAGRAM,
                requestHeaders = mapOf("Referer" to "https://www.instagram.com/"),
            )
        }.getOrNull()
    }

    private fun findInstagramMediaObject(element: JsonElement): JsonObject? {
        if (element is JsonObject) {
            if (element.containsKey("video_url") || element.containsKey("video_versions") ||
                element.containsKey("carousel_media") || element.containsKey("edge_sidecar_to_children")
            ) {
                if (extractInstagramVideoFromJson(element) != null) return element
            }
            for ((_, value) in element) {
                val found = findInstagramMediaObject(value)
                if (found != null) return found
            }
        } else if (element is kotlinx.serialization.json.JsonArray) {
            for (item in element) {
                val found = findInstagramMediaObject(item)
                if (found != null) return found
            }
        }
        return null
    }

    private fun extractInstagramVideoFromJson(obj: JsonObject): String? {
        val direct = runCatching { obj["video_url"]?.jsonPrimitive?.content }.getOrNull()
            ?.takeIf { it.isNotBlank() }
        if (direct != null) return direct

        val versionsUrl = runCatching {
            obj["video_versions"]?.jsonArray?.firstOrNull()?.jsonObject?.get("url")?.jsonPrimitive?.content
        }.getOrNull()?.takeIf { it.isNotBlank() }
        if (versionsUrl != null) return versionsUrl

        val carouselVideo = runCatching {
            obj["carousel_media"]?.jsonArray?.firstNotNullOfOrNull { item ->
                extractInstagramVideoFromJson(item.jsonObject)
            }
        }.getOrNull()
        if (carouselVideo != null) return carouselVideo

        val sidecarVideo = runCatching {
            obj["edge_sidecar_to_children"]?.jsonObject?.get("edges")?.jsonArray
                ?.firstNotNullOfOrNull { edge ->
                    extractInstagramVideoFromJson(edge.jsonObject["node"]!!.jsonObject)
                }
        }.getOrNull()
        return sidecarVideo
    }

    internal fun parseInstagramHtml(sourceUrl: String, resolvedUrl: String, html: String): ExtractedVideoInfo {
        // Unescape HTML entities like &quot; so embedded JSON inside attributes/scripts also matches cleanly
        val normalizedHtml = html
            .replace("&quot;", "\"")
            .replace("&#34;", "\"")
            .replace("&amp;", "&")

        val videoUrl = (findFirstMatch(html, INSTAGRAM_VIDEO_PATTERNS)
            ?: findFirstMatch(normalizedHtml, INSTAGRAM_VIDEO_PATTERNS))
            ?.let(::cleanStreamUrl)
        val thumb = (findFirstMatch(html, INSTAGRAM_IMAGE_PATTERNS)
            ?: findFirstMatch(normalizedHtml, INSTAGRAM_IMAGE_PATTERNS))
            ?.let(::cleanStreamUrl)
        val author = (findFirstMatch(html, INSTAGRAM_AUTHOR_PATTERNS)
            ?: findFirstMatch(normalizedHtml, INSTAGRAM_AUTHOR_PATTERNS))
            ?.let(::unescapeHtmlAndJson)
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: "Instagram Creator"
        val title = (OG_TITLE_REGEX.find(html)?.groupValues?.getOrNull(1)
            ?: HTML_TITLE_REGEX.find(html)?.groupValues?.getOrNull(1))
            ?.let(::unescapeHtmlAndJson)
            ?.replace("on Instagram", "")
            ?.trim()
            ?.takeIf { it.isNotBlank() && !it.equals("Instagram", ignoreCase = true) }
            ?: "Instagram Video"

        return ExtractedVideoInfo(
            sourceUrl = sourceUrl,
            resolvedUrl = resolvedUrl,
            title = title.take(120),
            author = author.take(60),
            thumbnailUrl = thumb,
            durationMs = 0L,
            hdUrl = videoUrl,
            sdUrl = null,
            hdSizeBytes = null,
            sdSizeBytes = null,
            platform = MediaPlatform.INSTAGRAM,
            requestHeaders = mapOf("Referer" to "https://www.instagram.com/"),
        )
    }

    private fun mergeInstagramInfo(base: ExtractedVideoInfo?, extra: ExtractedVideoInfo): ExtractedVideoInfo {
        if (base == null) return extra
        return base.copy(
            title = if (base.title == "Instagram Video" && extra.title != "Instagram Video") extra.title else base.title,
            author = if (base.author == "Instagram Creator" && extra.author != "Instagram Creator") extra.author else base.author,
            thumbnailUrl = base.thumbnailUrl ?: extra.thumbnailUrl,
            durationMs = if (base.durationMs > 0L) base.durationMs else extra.durationMs,
            hdUrl = base.hdUrl ?: extra.hdUrl,
            sdUrl = base.sdUrl ?: extra.sdUrl,
        )
    }

    private suspend fun extractPinterest(
        normalizedUrl: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ): ExtractionResult {
        val uriPath = runCatching { URI(normalizedUrl).path.lowercase() }.getOrDefault("")
        if (uriPath.endsWith(".mp4")) {
            val size = fetchContentLength(normalizedUrl, extraHeaders)
            return ExtractionResult.Success(
                ExtractedVideoInfo(
                    sourceUrl = normalizedUrl,
                    resolvedUrl = normalizedUrl,
                    title = "Pinterest Video",
                    author = "Pinterest",
                    thumbnailUrl = null,
                    durationMs = 0L,
                    hdUrl = normalizedUrl,
                    sdUrl = null,
                    hdSizeBytes = size,
                    sdSizeBytes = null,
                    platform = MediaPlatform.PINTEREST,
                    requestHeaders = extraHeaders,
                )
            )
        }

        return try {
            val page = fetchHtml(normalizedUrl, DESKTOP_USER_AGENT, extraHeaders)
            val parsed = parsePinterestHtml(normalizedUrl, page.finalUrl, page.body)
            if (parsed.hdUrl == null && parsed.sdUrl == null) {
                return ExtractionResult.Failure(ExtractionErrorType.NO_VIDEO_FOUND)
            }
            val hdSize = parsed.hdUrl?.let { fetchContentLength(it, extraHeaders) }
            val sdSize = parsed.sdUrl?.let { fetchContentLength(it, extraHeaders) }
            ExtractionResult.Success(parsed.copy(hdSizeBytes = hdSize, sdSizeBytes = sdSize, requestHeaders = extraHeaders))
        } catch (e: Exception) {
            ExtractionResult.Failure(ExtractionErrorType.NETWORK_ERROR, e.localizedMessage)
        }
    }

    internal fun parsePinterestHtml(sourceUrl: String, resolvedUrl: String, html: String): ExtractedVideoInfo {
        val candidates = linkedSetOf<String>()

        for (key in PINTEREST_VIDEO_KEY_ORDER) {
            val keyRegex = Regex(""""$key"\s*:\s*\{[^}]*"url"\s*:\s*"([^"]+\.mp4[^"]*)"""")
            keyRegex.findAll(html).forEach { match ->
                cleanStreamUrl(match.groupValues[1])?.let(candidates::add)
            }
        }

        PINTEREST_MP4_REGEX.findAll(html).forEach { match ->
            cleanStreamUrl(match.value)?.let(candidates::add)
        }

        OG_VIDEO_REGEX.findAll(html).forEach { match ->
            val url = cleanStreamUrl(match.groupValues[1])
            if (url != null && url.contains(".mp4", ignoreCase = true)) {
                candidates.add(url)
            }
        }

        val list = candidates.toList()
        val hdUrl = list.firstOrNull()
        val sdUrl = list.lastOrNull()?.takeIf { it != hdUrl }

        val title = (OG_TITLE_REGEX.find(html)?.groupValues?.getOrNull(1)
            ?: HTML_TITLE_REGEX.find(html)?.groupValues?.getOrNull(1))
            ?.let(::unescapeHtmlAndJson)
            ?.replace("| Pinterest", "")
            ?.trim()
            ?.takeIf { it.isNotBlank() && !it.equals("Pinterest", ignoreCase = true) }
            ?: "Pinterest Video"

        val author = Regex(""""full_name"\s*:\s*"([^"]+)"""")
            .find(html)?.groupValues?.getOrNull(1)?.let(::unescapeHtmlAndJson)
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: "Pinterest Creator"

        val thumb = OG_IMAGE_REGEX.find(html)?.groupValues?.getOrNull(1)?.let(::cleanStreamUrl)

        return ExtractedVideoInfo(
            sourceUrl = sourceUrl,
            resolvedUrl = resolvedUrl,
            title = title.take(120),
            author = author.take(60),
            thumbnailUrl = thumb,
            durationMs = 0L,
            hdUrl = hdUrl,
            sdUrl = sdUrl,
            hdSizeBytes = null,
            sdSizeBytes = null,
            platform = MediaPlatform.PINTEREST,
        )
    }

    private suspend fun extractTikTok(
        normalizedUrl: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ): ExtractionResult {
        return try {
            val resolvedPage = runCatching { fetchHtml(normalizedUrl, DESKTOP_USER_AGENT, extraHeaders) }.getOrNull()
            val resolvedUrl = resolvedPage?.finalUrl ?: normalizedUrl

            // Strategy 1: Public TikWM resolver API (no-watermark HD & SD direct MP4)
            val encoded = URLEncoder.encode(resolvedUrl, "UTF-8")
            val apiUrl = "https://www.tikwm.com/api/?url=$encoded&hd=1"
            val apiJson = runCatching { fetchJson(apiUrl) }.getOrNull()
            if (apiJson != null) {
                val parsed = parseTikWmJson(normalizedUrl, resolvedUrl, apiJson)
                if (parsed != null && (parsed.hdUrl != null || parsed.sdUrl != null)) {
                    val hdSize = parsed.hdSizeBytes ?: parsed.hdUrl?.let { fetchContentLength(it) }
                    val sdSize = parsed.sdSizeBytes ?: parsed.sdUrl?.let { fetchContentLength(it) }
                    return ExtractionResult.Success(parsed.copy(hdSizeBytes = hdSize, sdSizeBytes = sdSize))
                }
            }

            // Strategy 2: Fallback to TikTok HTML rehydration JSON
            val html = resolvedPage?.body.orEmpty()
            val htmlParsed = parseTikTokHtml(normalizedUrl, resolvedUrl, html)
            if (htmlParsed.hdUrl == null && htmlParsed.sdUrl == null) {
                return ExtractionResult.Failure(ExtractionErrorType.NO_VIDEO_FOUND)
            }
            val headers = extraHeaders + htmlParsed.requestHeaders
            val hdSize = htmlParsed.hdUrl?.let { fetchContentLength(it, headers) }
            val sdSize = htmlParsed.sdUrl?.let { fetchContentLength(it, headers) }
            ExtractionResult.Success(htmlParsed.copy(hdSizeBytes = hdSize, sdSizeBytes = sdSize, requestHeaders = headers))
        } catch (e: Exception) {
            ExtractionResult.Failure(ExtractionErrorType.NETWORK_ERROR, e.localizedMessage)
        }
    }

    internal fun parseTikWmJson(sourceUrl: String, resolvedUrl: String, rawJson: String): ExtractedVideoInfo? {
        return runCatching {
            val root = json.parseToJsonElement(rawJson).jsonObject
            val code = root["code"]?.jsonPrimitive?.intOrNull ?: -1
            if (code != 0) return null
            val data = root["data"]?.jsonObject ?: return null

            fun resolveTikWmUrl(key: String): String? {
                val raw = data[key]?.jsonPrimitive?.content?.trim().orEmpty()
                if (raw.isBlank()) return null
                return when {
                    raw.startsWith("https://") -> raw
                    raw.startsWith("http://") -> raw.replaceFirst("http://", "https://")
                    raw.startsWith("/") -> "https://www.tikwm.com$raw"
                    else -> null
                }
            }

            val hdUrl = resolveTikWmUrl("hdplay")
            val sdUrl = resolveTikWmUrl("play") ?: resolveTikWmUrl("wmplay")
            val finalHd = hdUrl ?: sdUrl
            val finalSd = if (hdUrl != null && sdUrl != hdUrl) sdUrl else null

            val title = data["title"]?.jsonPrimitive?.content?.trim()
                ?.takeIf { it.isNotBlank() } ?: "TikTok Video"
            val authorObj = data["author"]?.jsonObject
            val author = (authorObj?.get("nickname")?.jsonPrimitive?.content
                ?: authorObj?.get("unique_id")?.jsonPrimitive?.content)
                ?.trim()
                ?.takeIf { it.isNotBlank() } ?: "TikTok Creator"
            val thumb = resolveTikWmUrl("cover") ?: resolveTikWmUrl("origin_cover")
            val durationSec = data["duration"]?.jsonPrimitive?.longOrNull ?: 0L
            val hdSize = data["hd_size"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0L }
            val sdSize = data["size"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0L }

            ExtractedVideoInfo(
                sourceUrl = sourceUrl,
                resolvedUrl = resolvedUrl,
                title = title.take(120),
                author = author.take(60),
                thumbnailUrl = thumb,
                durationMs = durationSec * 1000L,
                hdUrl = finalHd,
                sdUrl = finalSd,
                hdSizeBytes = if (hdUrl != null) hdSize else sdSize,
                sdSizeBytes = if (finalSd != null) sdSize else null,
                platform = MediaPlatform.TIKTOK,
            )
        }.getOrNull()
    }

    internal fun parseTikTokHtml(sourceUrl: String, resolvedUrl: String, html: String): ExtractedVideoInfo {
        val playUrl = findFirstMatch(html, TIKTOK_PLAY_PATTERNS)?.let(::cleanStreamUrl)
        val title = Regex(""""desc"\s*:\s*"([^"]+)"""")
            .find(html)?.groupValues?.getOrNull(1)?.let(::unescapeHtmlAndJson)
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: OG_TITLE_REGEX.find(html)?.groupValues?.getOrNull(1)?.let(::unescapeHtmlAndJson)
            ?: "TikTok Video"
        val author = Regex(""""nickname"\s*:\s*"([^"]+)"""")
            .find(html)?.groupValues?.getOrNull(1)?.let(::unescapeHtmlAndJson)
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: "TikTok Creator"
        val thumb = Regex(""""cover"\s*:\s*"([^"]+)"""")
            .find(html)?.groupValues?.getOrNull(1)?.let(::cleanStreamUrl)
            ?: OG_IMAGE_REGEX.find(html)?.groupValues?.getOrNull(1)?.let(::cleanStreamUrl)

        return ExtractedVideoInfo(
            sourceUrl = sourceUrl,
            resolvedUrl = resolvedUrl,
            title = title.take(120),
            author = author.take(60),
            thumbnailUrl = thumb,
            durationMs = 0L,
            hdUrl = playUrl,
            sdUrl = null,
            hdSizeBytes = null,
            sdSizeBytes = null,
            platform = MediaPlatform.TIKTOK,
            requestHeaders = mapOf("Referer" to "https://www.tiktok.com/"),
        )
    }

    private data class HtmlResponse(val finalUrl: String, val body: String)

    private fun fetchHtml(
        url: String,
        userAgent: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ): HtmlResponse {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Sec-Fetch-Dest", "document")
            .header("Sec-Fetch-Mode", "navigate")
            .header("Sec-Fetch-Site", "none")
            .header("Upgrade-Insecure-Requests", "1")
        extraHeaders.forEach { (k, v) -> builder.header(k, v) }

        client.newCall(builder.build()).execute().use { response ->
            return HtmlResponse(
                finalUrl = response.request.url.toString(),
                body = response.body?.string().orEmpty(),
            )
        }
    }

    private fun fetchJson(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", DESKTOP_USER_AGENT)
            .header("Accept", "application/json")
            .build()

        client.newCall(request).execute().use { response ->
            return response.body?.string().orEmpty()
        }
    }

    private fun fetchContentLength(url: String, extraHeaders: Map<String, String> = emptyMap()): Long? {
        return try {
            val builder = Request.Builder()
                .url(url)
                .head()
                .header("User-Agent", DESKTOP_USER_AGENT)
            extraHeaders.forEach { (k, v) -> builder.header(k, v) }
            client.newCall(builder.build()).execute().use { response ->
                response.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0L }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun findFirstMatch(text: String, patterns: List<Regex>): String? {
        for (pattern in patterns) {
            val match = pattern.find(text)?.groupValues?.getOrNull(1)
            if (!match.isNullOrBlank()) return match
        }
        return null
    }

    internal fun cleanStreamUrl(raw: String): String? {
        var cleaned = unescapeHtmlAndJson(raw).trim()
        if (cleaned.startsWith("//")) cleaned = "https:$cleaned"
        if (!cleaned.startsWith("http")) {
            cleaned = runCatching { URLDecoder.decode(cleaned, "UTF-8") }.getOrDefault(cleaned)
        }
        cleaned = cleaned.replaceFirst("http://", "https://", ignoreCase = true)
        return cleaned.takeIf { it.startsWith("https://") }
    }

    internal fun unescapeHtmlAndJson(input: String): String {
        val slashFixed = input
            .replace("\\\\/", "/")
            .replace("\\/", "/")
            .replace("\\\"", "\"")
            .replace("\\n", " ")

        val unicodeDecoded = UNICODE_ESCAPE_REGEX.replace(slashFixed) { match ->
            val codePoint = match.groupValues[1].toIntOrNull(16)
            if (codePoint != null) codePoint.toChar().toString() else match.value
        }

        return unicodeDecoded
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#34;", "\"")
            .replace("&#039;", "'")
            .replace("&#x27;", "'")
            .replace("&#x2F;", "/", ignoreCase = true)
            .replace("&lt;", "<")
            .replace("&gt;", ">")
    }

    private fun extractHost(rawUrl: String): String? {
        return try {
            val uri = URI(rawUrl)
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme != "https" && scheme != "http") return null
            uri.host?.lowercase()
        } catch (_: Exception) {
            null
        }
    }

    private fun isFacebookHost(host: String): Boolean =
        hostMatches(host, listOf("facebook.com", "fb.watch", "fb.com", "fbcdn.net"))

    private fun isInstagramHost(host: String): Boolean =
        hostMatches(host, listOf("instagram.com", "instagr.am", "cdninstagram.com"))

    private fun isPinterestHost(host: String): Boolean =
        host == "pin.it" ||
            host.endsWith(".pin.it") ||
            hostMatches(host, listOf("pinimg.com")) ||
            host == "pinterest.com" ||
            host.contains(".pinterest.") ||
            host.startsWith("pinterest.")

    private fun isTikTokHost(host: String): Boolean =
        hostMatches(host, listOf("tiktok.com", "tiktokcdn.com"))

    private fun hostMatches(host: String, suffixes: List<String>): Boolean {
        return suffixes.any { suffix ->
            host == suffix || host.endsWith(".$suffix")
        }
    }
}
