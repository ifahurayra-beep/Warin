package com.example.data.network

import com.example.data.model.BrowserDetectedStream
import com.example.data.model.MediaPlatform
import com.example.data.model.StreamCategory
import com.example.data.model.StreamFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

data class JsVideoCandidate(
    val url: String,
    val title: String? = null,
    val poster: String? = null,
    val durationSec: Int? = null,
    val width: Int? = null,
    val height: Int? = null,
    val isAdDom: Boolean = false,
    val adReason: String? = null,
    val isPreviewHint: Boolean = false,
)

object BrowserStreamClassifier {

    private val AD_DOMAINS = listOf(
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "imasdk.googleapis.com",
        "dai.google.com",
        "2mdn.net",
        "adnxs.com",
        "adsrvr.org",
        "rubiconproject.com",
        "pubmatic.com",
        "openx.net",
        "criteo.com",
        "criteo.net",
        "taboola.com",
        "outbrain.com",
        "teads.tv",
        "springserve.com",
        "spotxchange.com",
        "spotx.tv",
        "smartadserver.com",
        "adform.net",
        "adcolony.com",
        "applovin.com",
        "moatads.com",
        "mgid.com",
        "juicyads.com",
        "exoclick.com",
        "trafficjunky.com",
        "adsterra.com",
        "propellerads.com",
        "hilltopads.net",
        "vidoomy.com",
        "aniview.com",
        "innovid.com",
        "serving-sys.com",
        "flashtalking.com",
        "extremereach.io",
        "jivox.com",
        "yieldmo.com",
        "sharethrough.com",
        "triplelift.com",
        "media.net",
    )

    private val AD_PATH_TOKENS = listOf(
        "/ads/",
        "/ad/",
        "/adserver",
        "/ad_break",
        "/adbreak",
        "/vast",
        "/vpaid",
        "/preroll",
        "/pre-roll",
        "/midroll",
        "/mid-roll",
        "/postroll",
        "/post-roll",
        "/advert",
        "/sponsor",
        "ad_type=",
        "adformat=",
        "adunit=",
        "ad_break=",
        "creative_id=",
        "campaign_id=",
        "promo_video",
    )

    private val YOUTUBE_BLOCKED_HOSTS = listOf(
        "youtube.com",
        "youtu.be",
        "googlevideo.com",
        "ytimg.com",
        "youtube-nocookie.com",
    )

    fun isYouTubeOrBlockedHost(rawUrl: String): Boolean {
        val host = runCatching { URI(rawUrl).host?.lowercase() }.getOrNull() ?: return false
        return YOUTUBE_BLOCKED_HOSTS.any { host == it || host.endsWith(".$it") }
    }

    fun detectHostPlatform(rawUrl: String): MediaPlatform? {
        val host = runCatching { URI(rawUrl).host?.lowercase() }.getOrNull() ?: return null
        return when {
            host.contains("facebook.com") || host.contains("fb.watch") || host.contains("fbcdn.net") -> MediaPlatform.FACEBOOK
            host.contains("instagram.com") || host.contains("instagr.am") || host.contains("cdninstagram.com") -> MediaPlatform.INSTAGRAM
            host.contains("pinterest.") || host == "pin.it" || host.contains("pinimg.com") -> MediaPlatform.PINTEREST
            host.contains("tiktok.com") || host.contains("tiktokcdn") -> MediaPlatform.TIKTOK
            else -> null
        }
    }

    fun isAdUrl(rawUrl: String): Boolean {
        val lower = rawUrl.lowercase()
        val host = runCatching { URI(lower).host }.getOrNull().orEmpty()
        if (AD_DOMAINS.any { host == it || host.endsWith(".$it") }) {
            return true
        }
        if (host.startsWith("ads.") || host.startsWith("ad.") || host.contains(".ads.")) {
            return true
        }
        return AD_PATH_TOKENS.any { lower.contains(it) }
    }

    fun classify(
        url: String,
        isAdDom: Boolean,
        domAdReason: String?,
        isPreviewHint: Boolean,
        durationSec: Int?,
        width: Int?,
        sizeBytes: Long?,
        hasFeatureVideoOnPage: Boolean,
    ): Pair<StreamCategory, String?> {
        if (isAdUrl(url)) {
            return StreamCategory.AD_VIDEO to "Ad Network"
        }
        if (isAdDom) {
            return StreamCategory.AD_VIDEO to (domAdReason?.takeIf { it.isNotBlank() } ?: "Ad Player")
        }
        if (hasFeatureVideoOnPage && durationSec != null && durationSec in 1..15 &&
            (sizeBytes == null || sizeBytes < 1_800_000L)
        ) {
            return StreamCategory.AD_VIDEO to "Short Ad / Promo"
        }
        if (isPreviewHint || (durationSec != null && durationSec in 1..6 && width != null && width in 1..300)) {
            return StreamCategory.PREVIEW_OR_CLIP to "Preview"
        }
        return StreamCategory.MAIN_VIDEO to null
    }
}

class BrowserPageScanner(
    private val socialMediaExtractor: SocialMediaExtractor = SocialMediaExtractor(),
    private val probeClient: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build(),
) {
    private val hlsInspector = HlsMediaDownloader(probeClient)

    suspend fun scanPage(
        pageUrl: String,
        pageTitle: String,
        jsCandidatesJson: String?,
        networkUrls: List<String>,
        headers: Map<String, String>,
    ): List<BrowserDetectedStream> = withContext(Dispatchers.IO) {
        if (pageUrl.isBlank() || BrowserStreamClassifier.isYouTubeOrBlockedHost(pageUrl)) {
            return@withContext emptyList()
        }

        val candidatesByUrl = linkedMapOf<String, JsVideoCandidate>()

        parseJsCandidates(jsCandidatesJson).forEach { cand ->
            val clean = cleanCandidateUrl(cand.url)
            if (isCandidateEligible(clean)) {
                candidatesByUrl[clean] = cand.copy(url = clean)
            }
        }

        networkUrls.forEach { raw ->
            val clean = cleanCandidateUrl(raw)
            if (isCandidateEligible(clean) && !candidatesByUrl.containsKey(clean)) {
                candidatesByUrl[clean] = JsVideoCandidate(url = clean)
            }
        }

        val platform = BrowserStreamClassifier.detectHostPlatform(pageUrl)

        val socialInfoJob = async {
            if (platform != null) {
                when (val res = socialMediaExtractor.extractVideoInfo(pageUrl, headers)) {
                    is ExtractionResult.Success -> res.info
                    is ExtractionResult.Failure -> null
                }
            } else {
                null
            }
        }

        val enrichedHeaders = buildHeadersWithOrigin(pageUrl, headers)

        val probedList = coroutineScope {
            candidatesByUrl.values.take(28).map { cand ->
                async {
                    probeCandidate(
                        candidate = cand,
                        pageUrl = pageUrl,
                        fallbackTitle = pageTitle.ifBlank { "Web Video" },
                        platform = platform,
                        headers = enrichedHeaders,
                    )
                }
            }.awaitAll().flatten()
        }

        val combined = mutableListOf<BrowserDetectedStream>()
        val socialInfo = socialInfoJob.await()
        if (socialInfo != null) {
            socialInfo.hdUrl?.takeIf { it.isNotBlank() && !BrowserStreamClassifier.isYouTubeOrBlockedHost(it) }?.let { hd ->
                combined += BrowserDetectedStream(
                    url = hd,
                    title = socialInfo.title,
                    pageUrl = pageUrl,
                    label = "${socialInfo.platform.displayName} • HD MP4",
                    platform = socialInfo.platform,
                    category = StreamCategory.MAIN_VIDEO,
                    format = StreamFormat.MP4,
                    qualityTag = "HD",
                    sizeBytes = socialInfo.hdSizeBytes,
                    durationSec = (socialInfo.durationMs / 1000L).toInt().takeIf { it > 0 },
                    thumbnailUrl = socialInfo.thumbnailUrl,
                )
            }
            socialInfo.sdUrl?.takeIf {
                it.isNotBlank() && it != socialInfo.hdUrl && !BrowserStreamClassifier.isYouTubeOrBlockedHost(it)
            }?.let { sd ->
                combined += BrowserDetectedStream(
                    url = sd,
                    title = socialInfo.title,
                    pageUrl = pageUrl,
                    label = "${socialInfo.platform.displayName} • SD MP4",
                    platform = socialInfo.platform,
                    category = StreamCategory.MAIN_VIDEO,
                    format = StreamFormat.MP4,
                    qualityTag = "SD",
                    sizeBytes = socialInfo.sdSizeBytes,
                    durationSec = (socialInfo.durationMs / 1000L).toInt().takeIf { it > 0 },
                    thumbnailUrl = socialInfo.thumbnailUrl,
                )
            }
        }

        probedList.forEach { stream ->
            if (combined.none { it.url == stream.url }) {
                combined += stream
            }
        }

        val hasFeatureVideo = combined.any {
            it.category == StreamCategory.MAIN_VIDEO &&
                ((it.durationSec ?: 0) >= 35 || (it.sizeBytes ?: 0L) >= 4_000_000L)
        }

        val reclassified = combined.map { stream ->
            val matchingCand = candidatesByUrl[stream.url]
            if (matchingCand != null && stream.category == StreamCategory.MAIN_VIDEO) {
                val (cat, reason) = BrowserStreamClassifier.classify(
                    url = stream.url,
                    isAdDom = matchingCand.isAdDom,
                    domAdReason = matchingCand.adReason,
                    isPreviewHint = matchingCand.isPreviewHint,
                    durationSec = stream.durationSec,
                    width = matchingCand.width,
                    sizeBytes = stream.sizeBytes,
                    hasFeatureVideoOnPage = hasFeatureVideo,
                )
                stream.copy(category = cat, adReason = reason)
            } else {
                stream
            }
        }

        reclassified.sortedWith(
            compareBy<BrowserDetectedStream> {
                when (it.category) {
                    StreamCategory.MAIN_VIDEO -> 0
                    StreamCategory.PREVIEW_OR_CLIP -> 1
                    StreamCategory.AD_VIDEO -> 2
                }
            }.thenByDescending { it.sizeBytes ?: 0L }
                .thenByDescending { resolutionHeight(it.resolution) ?: resolutionHeight(it.qualityTag) ?: 0 }
        )
    }

    private suspend fun probeCandidate(
        candidate: JsVideoCandidate,
        pageUrl: String,
        fallbackTitle: String,
        platform: MediaPlatform?,
        headers: Map<String, String>,
    ): List<BrowserDetectedStream> {
        val url = candidate.url
        val resolvedTitle = candidate.title?.takeIf { it.isNotBlank() } ?: fallbackTitle
        val resString = if (candidate.width != null && candidate.height != null && candidate.width > 0 && candidate.height > 0) {
            "${candidate.width}×${candidate.height}"
        } else {
            null
        }

        val looksHls = url.lowercase().let {
            it.endsWith(".m3u8") || it.contains(".m3u8?") || it.contains("format=m3u8")
        }

        if (looksHls) {
            val hls = hlsInspector.inspectPlaylist(url, headers)
            val hasEmbeddedAds = hls?.mediaPlaylist?.hasEmbeddedAds == true
            val durationSec = hls?.mediaPlaylist?.totalDurationSec?.takeIf { it > 0 } ?: candidate.durationSec
            val (cat, reason) = BrowserStreamClassifier.classify(
                url = url,
                isAdDom = candidate.isAdDom,
                domAdReason = candidate.adReason,
                isPreviewHint = candidate.isPreviewHint,
                durationSec = durationSec,
                width = candidate.width,
                sizeBytes = null,
                hasFeatureVideoOnPage = false,
            )

            if (hls != null && hls.isMaster && hls.variants.isNotEmpty()) {
                return hls.variants.take(4).map { variant ->
                    val labelTag = variant.qualityTag
                    BrowserDetectedStream(
                        url = variant.url,
                        title = resolvedTitle.take(100),
                        pageUrl = pageUrl,
                        label = "HLS • $labelTag",
                        platform = platform,
                        category = cat,
                        format = StreamFormat.HLS_M3U8,
                        qualityTag = labelTag,
                        sizeBytes = null,
                        durationSec = durationSec,
                        resolution = variant.resolution ?: resString,
                        thumbnailUrl = candidate.poster,
                        adReason = reason,
                        hasEmbeddedAds = hasEmbeddedAds,
                        skipEmbeddedAds = cat != StreamCategory.AD_VIDEO,
                    )
                }
            }

            if (hls?.mediaPlaylist?.segments?.isNotEmpty() == true) {
                val qualityTag = inferQualityTag(url, candidate.height)
                return listOf(
                    BrowserDetectedStream(
                        url = url,
                        title = resolvedTitle.take(100),
                        pageUrl = pageUrl,
                        label = "HLS • $qualityTag",
                        platform = platform,
                        category = cat,
                        format = StreamFormat.HLS_M3U8,
                        qualityTag = qualityTag,
                        sizeBytes = null,
                        durationSec = durationSec,
                        resolution = resString,
                        thumbnailUrl = candidate.poster,
                        adReason = reason,
                        hasEmbeddedAds = hasEmbeddedAds,
                        skipEmbeddedAds = cat != StreamCategory.AD_VIDEO,
                    )
                )
            }
        }

        // Probe progressive video URL
        val probeMeta = probeUrlMetadata(url, headers)
        if (probeMeta != null) {
            val mime = probeMeta.contentType.lowercase()
            if (mime.contains("text/html") || mime.startsWith("image/") ||
                mime.contains("javascript") || mime.contains("text/css")
            ) {
                return emptyList()
            }
            if (mime.contains("mpegurl") || mime.contains("m3u8")) {
                val (cat, reason) = BrowserStreamClassifier.classify(
                    url = url,
                    isAdDom = candidate.isAdDom,
                    domAdReason = candidate.adReason,
                    isPreviewHint = candidate.isPreviewHint,
                    durationSec = candidate.durationSec,
                    width = candidate.width,
                    sizeBytes = null,
                    hasFeatureVideoOnPage = false,
                )
                return listOf(
                    BrowserDetectedStream(
                        url = url,
                        title = resolvedTitle.take(100),
                        pageUrl = pageUrl,
                        label = "HLS Stream",
                        platform = platform,
                        category = cat,
                        format = StreamFormat.HLS_M3U8,
                        qualityTag = inferQualityTag(url, candidate.height),
                        durationSec = candidate.durationSec,
                        resolution = resString,
                        thumbnailUrl = candidate.poster,
                        adReason = reason,
                        skipEmbeddedAds = cat != StreamCategory.AD_VIDEO,
                    )
                )
            }
            // Ignore tiny non-video beacons under 15KB
            if (probeMeta.sizeBytes != null && probeMeta.sizeBytes in 1L..15_000L) {
                return emptyList()
            }
        }

        val qualityTag = inferQualityTag(url, candidate.height)
        val (cat, reason) = BrowserStreamClassifier.classify(
            url = url,
            isAdDom = candidate.isAdDom,
            domAdReason = candidate.adReason,
            isPreviewHint = candidate.isPreviewHint,
            durationSec = candidate.durationSec,
            width = candidate.width,
            sizeBytes = probeMeta?.sizeBytes,
            hasFeatureVideoOnPage = false,
        )

        return listOf(
            BrowserDetectedStream(
                url = url,
                title = resolvedTitle.take(100),
                pageUrl = pageUrl,
                label = "MP4 • $qualityTag",
                platform = platform,
                category = cat,
                format = StreamFormat.MP4,
                qualityTag = qualityTag,
                sizeBytes = probeMeta?.sizeBytes,
                durationSec = candidate.durationSec,
                resolution = resString,
                thumbnailUrl = candidate.poster,
                adReason = reason,
            )
        )
    }

    private data class ProbeMetadata(
        val contentType: String,
        val sizeBytes: Long?,
    )

    private fun probeUrlMetadata(url: String, headers: Map<String, String>): ProbeMetadata? {
        return runCatching {
            val headReq = Request.Builder().url(url).head().apply {
                headers.forEach { (k, v) -> header(k, v) }
            }.build()
            probeClient.newCall(headReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val cType = resp.header("Content-Type").orEmpty()
                    val len = resp.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0L }
                    return@runCatching ProbeMetadata(cType, len)
                }
            }

            // Fallback: Range 0-0 GET for CDNs blocking HEAD
            val rangeReq = Request.Builder().url(url).get()
                .header("Range", "bytes=0-0")
                .apply { headers.forEach { (k, v) -> header(k, v) } }
                .build()
            probeClient.newCall(rangeReq).execute().use { resp ->
                if (resp.isSuccessful || resp.code == 206) {
                    val cType = resp.header("Content-Type").orEmpty()
                    val totalFromRange = resp.header("Content-Range")
                        ?.substringAfter('/', "")
                        ?.trim()
                        ?.toLongOrNull()
                    val len = totalFromRange ?: resp.header("Content-Length")?.toLongOrNull()?.takeIf { it > 1L }
                    return@runCatching ProbeMetadata(cType, len)
                }
            }
            null
        }.getOrNull()
    }

    private fun parseJsCandidates(json: String?): List<JsVideoCandidate> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(json)
            val list = mutableListOf<JsVideoCandidate>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val url = obj.optString("url").trim()
                if (url.isBlank()) continue
                val durationDouble = obj.optDouble("duration", -1.0)
                val durationSec = if (durationDouble > 0.0 && !durationDouble.isNaN() && !durationDouble.isInfinite()) {
                    durationDouble.roundToInt()
                } else {
                    null
                }
                val width = obj.optInt("width", 0).takeIf { it > 0 }
                val height = obj.optInt("height", 0).takeIf { it > 0 }
                list += JsVideoCandidate(
                    url = url,
                    title = obj.optString("title").takeIf { it.isNotBlank() },
                    poster = obj.optString("poster").takeIf { it.startsWith("http") },
                    durationSec = durationSec,
                    width = width,
                    height = height,
                    isAdDom = obj.optBoolean("isAdDom", false),
                    adReason = obj.optString("adReason").takeIf { it.isNotBlank() },
                    isPreviewHint = obj.optBoolean("isPreview", false),
                )
            }
            list
        }.getOrDefault(emptyList())
    }

    private fun cleanCandidateUrl(raw: String): String {
        return raw.trim()
            .replace("&amp;", "&")
            .replace("\\u002F", "/")
            .replace("\\/", "/")
    }

    private fun isCandidateEligible(url: String): Boolean {
        if (!url.startsWith("https://") && !url.startsWith("http://")) return false
        if (BrowserStreamClassifier.isYouTubeOrBlockedHost(url)) return false
        val lower = url.lowercase()
        if (lower.contains("bytestart=") || lower.contains("byteend=")) return false
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") ||
            lower.endsWith(".webp") || lower.endsWith(".gif") || lower.endsWith(".css") ||
            lower.endsWith(".js") || lower.endsWith(".svg") || lower.endsWith(".woff2")
        ) {
            return false
        }
        return true
    }

    private fun buildHeadersWithOrigin(pageUrl: String, headers: Map<String, String>): Map<String, String> {
        val mutable = headers.toMutableMap()
        if (!mutable.containsKey("Origin")) {
            runCatching {
                val uri = URI(pageUrl)
                if (!uri.scheme.isNullOrBlank() && !uri.host.isNullOrBlank()) {
                    mutable["Origin"] = "${uri.scheme}://${uri.host}"
                }
            }
        }
        return mutable
    }

    private fun inferQualityTag(url: String, height: Int?): String {
        val lower = url.lowercase()
        return when {
            height != null && height >= 1080 -> "1080p"
            height != null && height >= 720 -> "720p"
            height != null && height >= 480 -> "480p"
            height != null && height >= 360 -> "360p"
            lower.contains("1080") -> "1080p"
            lower.contains("720") -> "720p"
            lower.contains("480") -> "480p"
            lower.contains("360") -> "360p"
            lower.contains("hd") -> "HD"
            else -> "Video"
        }
    }

    private fun resolutionHeight(text: String?): Int? {
        if (text.isNullOrBlank()) return null
        val match = Regex("""(\d{3,4})(?:p|$)""").find(text)
        return match?.groupValues?.get(1)?.toIntOrNull()
    }
}
