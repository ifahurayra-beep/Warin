package com.example.data.network

import com.example.data.model.ExtractedVideoInfo
import com.example.data.model.ExtractionErrorType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

sealed interface ExtractionResult {
    data class Success(val info: ExtractedVideoInfo) : ExtractionResult
    data class Failure(val errorType: ExtractionErrorType, val detail: String? = null) : ExtractionResult
}

class FacebookVideoExtractor(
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

        private val ALLOWED_HOST_SUFFIXES = listOf(
            "facebook.com",
            "fb.watch",
            "fb.com",
            "fbcdn.net",
        )

        private val URL_IN_TEXT_REGEX = Regex("""https?://[^\s<>"']+""")

        private val HD_PATTERNS = listOf(
            Regex(""""browser_native_hd_url"\s*:\s*"([^"]+)""""),
            Regex(""""playable_url_quality_hd"\s*:\s*"([^"]+)""""),
            Regex(""""hd_src_no_ratelimit"\s*:\s*"([^"]+)""""),
            Regex(""""hd_src"\s*:\s*"([^"]+)""""),
            Regex("""hd_src\s*:\s*"([^"]+)""""),
            Regex("""<meta\s+property="og:video:secure_url"\s+content="([^"]+)""""),
            Regex("""<meta\s+property="og:video"\s+content="([^"]+)""""),
        )

        private val SD_PATTERNS = listOf(
            Regex(""""browser_native_sd_url"\s*:\s*"([^"]+)""""),
            Regex(""""playable_url"\s*:\s*"([^"]+)""""),
            Regex(""""sd_src_no_ratelimit"\s*:\s*"([^"]+)""""),
            Regex(""""sd_src"\s*:\s*"([^"]+)""""),
            Regex("""sd_src\s*:\s*"([^"]+)""""),
            Regex("""href="/video_redirect/\?src=([^"&]+)"""),
        )

        private val TITLE_PATTERNS = listOf(
            Regex("""<meta\s+property="og:title"\s+content="([^"]+)""""),
            Regex("""<meta\s+name="description"\s+content="([^"]+)""""),
            Regex(""""title"\s*:\s*\{\s*"text"\s*:\s*"([^"]+)""""),
            Regex("""<title[^>]*>([^<]+)</title>"""),
        )

        private val AUTHOR_PATTERNS = listOf(
            Regex(""""owner"\s*:\s*\{[^}]*"name"\s*:\s*"([^"]+)""""),
            Regex(""""actors"\s*:\s*\[\s*\{[^}]*"name"\s*:\s*"([^"]+)""""),
            Regex("""<meta\s+property="og:site_name"\s+content="([^"]+)""""),
        )

        private val THUMB_PATTERNS = listOf(
            Regex("""<meta\s+property="og:image"\s+content="([^"]+)""""),
            Regex(""""preferred_thumbnail"\s*:\s*\{\s*"image"\s*:\s*\{\s*"uri"\s*:\s*"([^"]+)""""),
            Regex(""""thumbnailImage"\s*:\s*\{\s*"uri"\s*:\s*"([^"]+)""""),
        )

        private val DURATION_REGEX = Regex(""""playable_duration_in_ms"\s*:\s*(\d+)""")
    }

    fun extractFirstUrl(rawInput: String): String? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null
        val match = URL_IN_TEXT_REGEX.find(trimmed)?.value ?: trimmed
        return match.trimEnd('.', ',', ')', ']', '"', '\'')
    }

    fun isValidFacebookUrl(rawUrl: String): Boolean {
        return try {
            val uri = URI(rawUrl)
            val scheme = uri.scheme?.lowercase() ?: return false
            if (scheme != "https" && scheme != "http") return false
            val host = uri.host?.lowercase() ?: return false
            ALLOWED_HOST_SUFFIXES.any { suffix ->
                host == suffix || host.endsWith(".$suffix")
            }
        } catch (_: Exception) {
            false
        }
    }

    suspend fun extractVideoInfo(
        rawInput: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ): ExtractionResult = withContext(Dispatchers.IO) {
        val candidateUrl = extractFirstUrl(rawInput)
            ?: return@withContext ExtractionResult.Failure(ExtractionErrorType.EMPTY_URL)

        val normalizedUrl = candidateUrl
            .replaceFirst("http://", "https://", ignoreCase = true)

        if (!isValidFacebookUrl(normalizedUrl)) {
            return@withContext ExtractionResult.Failure(ExtractionErrorType.INVALID_URL)
        }

        // Direct MP4 link on fbcdn.net
        val uriPath = runCatching { URI(normalizedUrl).path.lowercase() }.getOrDefault("")
        if (uriPath.endsWith(".mp4")) {
            val size = fetchContentLength(normalizedUrl, extraHeaders)
            return@withContext ExtractionResult.Success(
                ExtractedVideoInfo(
                    sourceUrl = normalizedUrl,
                    resolvedUrl = normalizedUrl,
                    title = "Facebook Video",
                    author = "Facebook",
                    thumbnailUrl = null,
                    durationMs = 0L,
                    hdUrl = normalizedUrl,
                    sdUrl = null,
                    hdSizeBytes = size,
                    sdSizeBytes = null,
                    requestHeaders = extraHeaders,
                )
            )
        }

        try {
            // Strategy 1: Fetch main Facebook page (resolves fb.watch and /share/v/ redirects)
            val desktopPage = fetchHtml(normalizedUrl, DESKTOP_USER_AGENT, extraHeaders)
            val resolvedUrl = desktopPage.finalUrl
            var parsed = parseHtml(normalizedUrl, resolvedUrl, desktopPage.body)

            // Strategy 2: Embed plugin endpoint if primary HTML lacked stream URLs
            if (parsed.hdUrl == null && parsed.sdUrl == null) {
                val encodedHref = URLEncoder.encode(resolvedUrl, "UTF-8")
                val embedUrl = "https://www.facebook.com/plugins/video.php?href=$encodedHref&show_text=0"
                val embedPage = runCatching { fetchHtml(embedUrl, DESKTOP_USER_AGENT, extraHeaders) }.getOrNull()
                if (embedPage != null) {
                    val embedParsed = parseHtml(normalizedUrl, resolvedUrl, embedPage.body)
                    parsed = mergeParsed(parsed, embedParsed)
                }
            }

            // Strategy 3: mbasic.facebook.com fallback
            if (parsed.hdUrl == null && parsed.sdUrl == null) {
                val mbasicUrl = toMbasicUrl(resolvedUrl)
                if (mbasicUrl != null) {
                    val mbasicPage = runCatching { fetchHtml(mbasicUrl, MOBILE_USER_AGENT, extraHeaders) }.getOrNull()
                    if (mbasicPage != null) {
                        val mbasicParsed = parseHtml(normalizedUrl, resolvedUrl, mbasicPage.body)
                        parsed = mergeParsed(parsed, mbasicParsed)
                    }
                }
            }

            if (parsed.hdUrl == null && parsed.sdUrl == null) {
                val indicatesLogin = desktopPage.body.contains("login_form", ignoreCase = true) ||
                    desktopPage.finalUrl.contains("/login", ignoreCase = true)
                return@withContext ExtractionResult.Failure(
                    if (indicatesLogin) ExtractionErrorType.PRIVATE_OR_LOGIN_REQUIRED
                    else ExtractionErrorType.NO_VIDEO_FOUND
                )
            }

            val hdSize = parsed.hdUrl?.let { fetchContentLength(it, extraHeaders) }
            val sdSize = parsed.sdUrl?.let { fetchContentLength(it, extraHeaders) }

            ExtractionResult.Success(
                parsed.copy(
                    hdSizeBytes = hdSize,
                    sdSizeBytes = sdSize,
                    requestHeaders = extraHeaders,
                )
            )
        } catch (e: Exception) {
            ExtractionResult.Failure(ExtractionErrorType.NETWORK_ERROR, e.localizedMessage)
        }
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
            val finalUrl = response.request.url.toString()
            val body = response.body?.string().orEmpty()
            return HtmlResponse(finalUrl = finalUrl, body = body)
        }
    }

    private fun fetchContentLength(
        url: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ): Long? {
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

    private fun parseHtml(sourceUrl: String, resolvedUrl: String, html: String): ExtractedVideoInfo {
        val hdUrl = findFirstMatch(html, HD_PATTERNS)?.let(::cleanStreamUrl)
        val sdUrl = findFirstMatch(html, SD_PATTERNS)?.let(::cleanStreamUrl)
        val rawTitle = findFirstMatch(html, TITLE_PATTERNS)?.let(::unescapeHtmlAndJson)
            ?.replace(" | Facebook", "")
            ?.replace("- Facebook", "")
            ?.trim()
            ?.takeIf { it.isNotBlank() && !it.equals("Facebook", ignoreCase = true) }
            ?: "Facebook Video"
        val author = findFirstMatch(html, AUTHOR_PATTERNS)?.let(::unescapeHtmlAndJson)
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: "Facebook Creator"
        val thumb = findFirstMatch(html, THUMB_PATTERNS)?.let(::cleanStreamUrl)
        val durationMs = DURATION_REGEX.find(html)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L

        return ExtractedVideoInfo(
            sourceUrl = sourceUrl,
            resolvedUrl = resolvedUrl,
            title = rawTitle.take(120),
            author = author.take(60),
            thumbnailUrl = thumb,
            durationMs = durationMs,
            hdUrl = hdUrl,
            sdUrl = if (sdUrl == hdUrl) null else sdUrl,
            hdSizeBytes = null,
            sdSizeBytes = null,
        )
    }

    private fun mergeParsed(base: ExtractedVideoInfo, extra: ExtractedVideoInfo): ExtractedVideoInfo {
        return base.copy(
            title = if (base.title == "Facebook Video" && extra.title != "Facebook Video") extra.title else base.title,
            author = if (base.author == "Facebook Creator" && extra.author != "Facebook Creator") extra.author else base.author,
            thumbnailUrl = base.thumbnailUrl ?: extra.thumbnailUrl,
            durationMs = if (base.durationMs > 0) base.durationMs else extra.durationMs,
            hdUrl = base.hdUrl ?: extra.hdUrl,
            sdUrl = base.sdUrl ?: extra.sdUrl,
        )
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

    private fun toMbasicUrl(url: String): String? {
        return try {
            val uri = URI(url)
            val host = uri.host?.lowercase() ?: return null
            if (host.contains("facebook.com")) {
                url.replaceFirst("://$host", "://mbasic.facebook.com")
            } else null
        } catch (_: Exception) {
            null
        }
    }
}
