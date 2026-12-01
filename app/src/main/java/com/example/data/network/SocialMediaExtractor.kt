package com.example.data.network

import com.example.data.model.ExtractedVideoInfo
import com.example.data.model.ExtractionErrorType
import com.example.data.model.MediaPlatform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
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

        private val json = Json { ignoreUnknownKeys = true }

        private val INSTAGRAM_SHORTCODE_REGEX =
            Regex("""/(?:reel|reels|p|tv)/([A-Za-z0-9_-]+)""")

        private val INSTAGRAM_VIDEO_PATTERNS = listOf(
            Regex(""""video_url"\s*:\s*"([^"]+)""""),
            Regex(""""playable_url"\s*:\s*"([^"]+)""""),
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

    suspend fun extractVideoInfo(rawInput: String): ExtractionResult = withContext(Dispatchers.IO) {
        val candidateUrl = facebookExtractor.extractFirstUrl(rawInput)
            ?: return@withContext ExtractionResult.Failure(ExtractionErrorType.EMPTY_URL)

        val normalizedUrl = candidateUrl.replaceFirst("http://", "https://", ignoreCase = true)

        if (isYouTubeUrl(normalizedUrl)) {
            return@withContext ExtractionResult.Failure(ExtractionErrorType.YOUTUBE_NOT_SUPPORTED)
        }

        val platform = detectPlatform(normalizedUrl)
            ?: return@withContext ExtractionResult.Failure(ExtractionErrorType.INVALID_URL)

        when (platform) {
            MediaPlatform.FACEBOOK -> facebookExtractor.extractVideoInfo(normalizedUrl)
            MediaPlatform.INSTAGRAM -> extractInstagram(normalizedUrl)
            MediaPlatform.PINTEREST -> extractPinterest(normalizedUrl)
            MediaPlatform.TIKTOK -> extractTikTok(normalizedUrl)
        }
    }

    private suspend fun extractInstagram(normalizedUrl: String): ExtractionResult {
        val uriPath = runCatching { URI(normalizedUrl).path.lowercase() }.getOrDefault("")
        if (uriPath.endsWith(".mp4")) {
            val size = fetchContentLength(normalizedUrl)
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
                )
            )
        }

        return try {
            val cleanBaseUrl = normalizedUrl.substringBefore("?")
            val shortcode = INSTAGRAM_SHORTCODE_REGEX.find(cleanBaseUrl)?.groupValues?.getOrNull(1)
            val candidatePages = buildList {
                if (shortcode != null) {
                    add("https://www.instagram.com/reel/$shortcode/embed/captioned/")
                    add("https://www.instagram.com/p/$shortcode/embed/")
                }
                add(normalizedUrl)
            }

            var resolvedUrl = normalizedUrl
            var bestVideoUrl: String? = null
            var bestTitle: String? = null
            var bestAuthor: String? = null
            var bestThumb: String? = null
            var sawLoginWall = false

            for ((index, pageUrl) in candidatePages.withIndex()) {
                val ua = if (index == candidatePages.lastIndex) MOBILE_USER_AGENT else DESKTOP_USER_AGENT
                val page = runCatching { fetchHtml(pageUrl, ua) }.getOrNull() ?: continue
                if (index == candidatePages.lastIndex) {
                    resolvedUrl = page.finalUrl
                }
                if (page.finalUrl.contains("/accounts/login", ignoreCase = true) ||
                    page.body.contains("loginForm", ignoreCase = true)
                ) {
                    sawLoginWall = true
                }
                val parsed = parseInstagramHtml(normalizedUrl, resolvedUrl, page.body)
                bestVideoUrl = bestVideoUrl ?: parsed.hdUrl
                bestTitle = bestTitle ?: parsed.title.takeIf { it != "Instagram Video" }
                bestAuthor = bestAuthor ?: parsed.author.takeIf { it != "Instagram Creator" }
                bestThumb = bestThumb ?: parsed.thumbnailUrl
                if (bestVideoUrl != null && bestThumb != null) break
            }

            if (bestVideoUrl == null) {
                return ExtractionResult.Failure(
                    if (sawLoginWall) ExtractionErrorType.PRIVATE_OR_LOGIN_REQUIRED
                    else ExtractionErrorType.NO_VIDEO_FOUND
                )
            }

            val size = fetchContentLength(bestVideoUrl)
            ExtractionResult.Success(
                ExtractedVideoInfo(
                    sourceUrl = normalizedUrl,
                    resolvedUrl = resolvedUrl,
                    title = bestTitle ?: "Instagram Video",
                    author = bestAuthor ?: "Instagram Creator",
                    thumbnailUrl = bestThumb,
                    durationMs = 0L,
                    hdUrl = bestVideoUrl,
                    sdUrl = null,
                    hdSizeBytes = size,
                    sdSizeBytes = null,
                    platform = MediaPlatform.INSTAGRAM,
                )
            )
        } catch (e: Exception) {
            ExtractionResult.Failure(ExtractionErrorType.NETWORK_ERROR, e.localizedMessage)
        }
    }

    internal fun parseInstagramHtml(sourceUrl: String, resolvedUrl: String, html: String): ExtractedVideoInfo {
        val videoUrl = findFirstMatch(html, INSTAGRAM_VIDEO_PATTERNS)?.let(::cleanStreamUrl)
        val thumb = findFirstMatch(html, INSTAGRAM_IMAGE_PATTERNS)?.let(::cleanStreamUrl)
        val author = findFirstMatch(html, INSTAGRAM_AUTHOR_PATTERNS)?.let(::unescapeHtmlAndJson)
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
        )
    }

    private suspend fun extractPinterest(normalizedUrl: String): ExtractionResult {
        val uriPath = runCatching { URI(normalizedUrl).path.lowercase() }.getOrDefault("")
        if (uriPath.endsWith(".mp4")) {
            val size = fetchContentLength(normalizedUrl)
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
                )
            )
        }

        return try {
            val page = fetchHtml(normalizedUrl, DESKTOP_USER_AGENT)
            val parsed = parsePinterestHtml(normalizedUrl, page.finalUrl, page.body)
            if (parsed.hdUrl == null && parsed.sdUrl == null) {
                return ExtractionResult.Failure(ExtractionErrorType.NO_VIDEO_FOUND)
            }
            val hdSize = parsed.hdUrl?.let { fetchContentLength(it) }
            val sdSize = parsed.sdUrl?.let { fetchContentLength(it) }
            ExtractionResult.Success(parsed.copy(hdSizeBytes = hdSize, sdSizeBytes = sdSize))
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

    private suspend fun extractTikTok(normalizedUrl: String): ExtractionResult {
        return try {
            val resolvedPage = runCatching { fetchHtml(normalizedUrl, DESKTOP_USER_AGENT) }.getOrNull()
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
            val headers = htmlParsed.requestHeaders
            val hdSize = htmlParsed.hdUrl?.let { fetchContentLength(it, headers) }
            val sdSize = htmlParsed.sdUrl?.let { fetchContentLength(it, headers) }
            ExtractionResult.Success(htmlParsed.copy(hdSizeBytes = hdSize, sdSizeBytes = sdSize))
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

    private fun fetchHtml(url: String, userAgent: String): HtmlResponse {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9")
            .build()

        client.newCall(request).execute().use { response ->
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

    private fun cleanStreamUrl(raw: String): String? {
        var cleaned = unescapeHtmlAndJson(raw).trim()
        if (cleaned.startsWith("//")) cleaned = "https:$cleaned"
        if (!cleaned.startsWith("http")) {
            cleaned = runCatching { URLDecoder.decode(cleaned, "UTF-8") }.getOrDefault(cleaned)
        }
        cleaned = cleaned.replaceFirst("http://", "https://", ignoreCase = true)
        return cleaned.takeIf { it.startsWith("https://") }
    }

    private fun unescapeHtmlAndJson(input: String): String {
        val jsonUnescaped = input
            .replace("\\/", "/")
            .replace("\\u0025", "%")
            .replace("\\u0026", "&")
            .replace("\\u003C", "<")
            .replace("\\u003E", ">")
            .replace("\\u003D", "=")
            .replace("\\u002F", "/")
            .replace("\\\"", "\"")
            .replace("\\n", " ")

        return jsonUnescaped
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#039;", "'")
            .replace("&#x27;", "'")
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
