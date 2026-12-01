package com.example.data.network

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.roundToInt

data class HlsVariant(
    val url: String,
    val bandwidth: Long,
    val resolution: String?,
    val qualityTag: String,
)

data class HlsSegment(
    val url: String,
    val durationSec: Double,
    val sequenceNumber: Long,
    val isAdSegment: Boolean,
    val keyMethod: String? = null,
    val keyUri: String? = null,
    val keyIvHex: String? = null,
    val mapUri: String? = null,
)

data class HlsMediaPlaylist(
    val segments: List<HlsSegment>,
    val totalDurationSec: Int,
    val hasEmbeddedAds: Boolean,
    val adSegmentCount: Int,
    val hasUnsupportedDrm: Boolean,
)

data class HlsInspectionResult(
    val isMaster: Boolean,
    val variants: List<HlsVariant>,
    val mediaPlaylist: HlsMediaPlaylist?,
)

class HlsMediaDownloader(
    private val client: OkHttpClient,
) {
    suspend fun inspectPlaylist(
        playlistUrl: String,
        headers: Map<String, String>,
    ): HlsInspectionResult? = withContext(Dispatchers.IO) {
        runCatching {
            val content = fetchText(playlistUrl, headers) ?: return@runCatching null
            if (isMasterPlaylist(content)) {
                val variants = parseMasterVariants(content, playlistUrl)
                val topPlaylist = variants.firstOrNull()?.let { first ->
                    fetchText(first.url, headers)?.let { parseMediaPlaylist(it, first.url) }
                }
                HlsInspectionResult(
                    isMaster = true,
                    variants = variants,
                    mediaPlaylist = topPlaylist,
                )
            } else {
                val media = parseMediaPlaylist(content, playlistUrl)
                HlsInspectionResult(
                    isMaster = false,
                    variants = emptyList(),
                    mediaPlaylist = media,
                )
            }
        }.getOrNull()
    }

    suspend fun downloadHlsToMp4(
        playlistUrl: String,
        outputFile: File,
        partFile: File,
        controlHandle: DownloadControlHandle,
        extraHeaders: Map<String, String>,
        skipAdSegments: Boolean,
        onProgress: (progress: Float, downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): DownloadExecutionResult = withContext(Dispatchers.IO) {
        val tempDir = File(outputFile.parentFile, ".hls_tmp_${System.currentTimeMillis()}").apply {
            mkdirs()
        }
        val rawStreamFile = File(tempDir, "stream.raw")

        try {
            val initialText = fetchText(playlistUrl, extraHeaders)
                ?: return@withContext DownloadExecutionResult.Failed(IllegalStateException("Failed to load HLS playlist"))

            val targetMediaUrl = if (isMasterPlaylist(initialText)) {
                val variants = parseMasterVariants(initialText, playlistUrl)
                variants.firstOrNull()?.url
                    ?: return@withContext DownloadExecutionResult.Failed(IllegalStateException("No playable HLS variants"))
            } else {
                playlistUrl
            }

            val mediaText = if (targetMediaUrl == playlistUrl) {
                initialText
            } else {
                fetchText(targetMediaUrl, extraHeaders)
                    ?: return@withContext DownloadExecutionResult.Failed(IllegalStateException("Failed to load HLS media playlist"))
            }

            val parsed = parseMediaPlaylist(mediaText, targetMediaUrl)
            if (parsed.hasUnsupportedDrm) {
                return@withContext DownloadExecutionResult.Failed(IllegalStateException("DRM protected stream cannot be downloaded"))
            }

            val candidateSegments = if (skipAdSegments) {
                val clean = parsed.segments.filterNot { it.isAdSegment }
                clean.ifEmpty { parsed.segments }
            } else {
                parsed.segments
            }

            if (candidateSegments.isEmpty()) {
                return@withContext DownloadExecutionResult.Failed(IllegalStateException("No media segments found in HLS playlist"))
            }

            val keyCache = mutableMapOf<String, ByteArray>()
            val writtenMaps = mutableSetOf<String>()
            var totalBytesDownloaded = 0L
            var firstChunkBytes: ByteArray? = null
            var isFmp4 = candidateSegments.any {
                !it.mapUri.isNullOrBlank() ||
                    it.url.substringBefore('?').endsWith(".m4s", ignoreCase = true) ||
                    it.url.substringBefore('?').endsWith(".mp4", ignoreCase = true)
            }

            FileOutputStream(rawStreamFile).use { rawOut ->
                val totalCount = candidateSegments.size
                for ((index, segment) in candidateSegments.withIndex()) {
                    if (controlHandle.isCancelled()) {
                        return@withContext DownloadExecutionResult.Cancelled
                    }
                    if (controlHandle.isPaused()) {
                        return@withContext DownloadExecutionResult.Paused(partFile, 0L, -1L)
                    }

                    val mapUrl = segment.mapUri
                    if (!mapUrl.isNullOrBlank() && writtenMaps.add(mapUrl)) {
                        val initBytes = fetchBytes(mapUrl, extraHeaders, controlHandle)
                        if (initBytes != null) {
                            rawOut.write(initBytes)
                            totalBytesDownloaded += initBytes.size
                        }
                    }

                    var segBytes = fetchBytes(segment.url, extraHeaders, controlHandle)
                        ?: error("Failed segment ${index + 1}/$totalCount")

                    if (segment.keyMethod.equals("AES-128", ignoreCase = true) && !segment.keyUri.isNullOrBlank()) {
                        val keyBytes = keyCache.getOrPut(segment.keyUri) {
                            fetchBytes(segment.keyUri, extraHeaders, controlHandle)
                                ?: error("Failed to fetch AES-128 key")
                        }
                        segBytes = decryptAes128(segBytes, keyBytes, segment.keyIvHex, segment.sequenceNumber)
                    }

                    if (firstChunkBytes == null && segBytes.isNotEmpty()) {
                        firstChunkBytes = segBytes
                        if (segBytes[0] == 0x47.toByte()) {
                            isFmp4 = false
                        }
                    }

                    rawOut.write(segBytes)
                    totalBytesDownloaded += segBytes.size

                    val progress = ((index + 1).toFloat() / totalCount.toFloat()) * 0.92f
                    onProgress(progress, totalBytesDownloaded, -1L)
                }
                rawOut.flush()
            }

            if (controlHandle.isCancelled()) {
                return@withContext DownloadExecutionResult.Cancelled
            }
            if (controlHandle.isPaused()) {
                return@withContext DownloadExecutionResult.Paused(partFile, 0L, -1L)
            }

            onProgress(0.95f, totalBytesDownloaded, totalBytesDownloaded)

            if (isFmp4) {
                val remuxed = runCatching { remuxToMp4(rawStreamFile, outputFile) }.isSuccess
                if (!remuxed) {
                    rawStreamFile.copyTo(outputFile, overwrite = true)
                }
            } else {
                val remuxResult = runCatching { remuxToMp4(rawStreamFile, outputFile) }
                if (remuxResult.isFailure) {
                    rawStreamFile.copyTo(outputFile, overwrite = true)
                }
            }

            partFile.delete()
            onProgress(1f, outputFile.length(), outputFile.length())
            DownloadExecutionResult.Completed(
                DownloadOutcome(file = outputFile, totalBytes = outputFile.length())
            )
        } catch (e: Exception) {
            outputFile.delete()
            partFile.delete()
            if (controlHandle.isCancelled()) {
                DownloadExecutionResult.Cancelled
            } else if (controlHandle.isPaused()) {
                DownloadExecutionResult.Paused(partFile, 0L, -1L)
            } else {
                DownloadExecutionResult.Failed(e)
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun fetchText(url: String, headers: Map<String, String>): String? {
        val builder = Request.Builder().url(url).get()
        headers.forEach { (k, v) -> builder.header(k, v) }
        if (!headers.keys.any { it.equals("User-Agent", ignoreCase = true) }) {
            builder.header("User-Agent", DEFAULT_UA)
        }
        return client.newCall(builder.build()).execute().use { resp ->
            if (!resp.isSuccessful) return null
            resp.body?.string()
        }
    }

    private fun fetchBytes(
        url: String,
        headers: Map<String, String>,
        controlHandle: DownloadControlHandle,
    ): ByteArray? {
        val builder = Request.Builder().url(url).get()
        headers.forEach { (k, v) -> builder.header(k, v) }
        if (!headers.keys.any { it.equals("User-Agent", ignoreCase = true) }) {
            builder.header("User-Agent", DEFAULT_UA)
        }
        val call = client.newCall(builder.build())
        controlHandle.attachCall(call)
        return call.execute().use { resp ->
            if (!resp.isSuccessful) return null
            resp.body?.bytes()
        }
    }

    private fun decryptAes128(
        encrypted: ByteArray,
        key: ByteArray,
        ivHex: String?,
        sequenceNumber: Long,
    ): ByteArray {
        val ivBytes = if (!ivHex.isNullOrBlank()) {
            val clean = ivHex.removePrefix("0x").removePrefix("0X").padStart(32, '0')
            ByteArray(16) { idx ->
                clean.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
            }
        } else {
            ByteBuffer.allocate(16).putLong(8, sequenceNumber).array()
        }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ivBytes))
        return cipher.doFinal(encrypted)
    }

    private fun remuxToMp4(sourceFile: File, outputFile: File) {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            extractor.setDataSource(sourceFile.absolutePath)
            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            val trackMapping = mutableMapOf<Int, Int>()
            val lastPtsMap = mutableMapOf<Int, Long>()
            var maxBufferSize = 256 * 1024

            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                    extractor.selectTrack(i)
                    val dstTrack = muxer.addTrack(format)
                    trackMapping[i] = dstTrack
                    lastPtsMap[i] = -1L
                    if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                        maxBufferSize = maxOf(
                            maxBufferSize,
                            format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE),
                        )
                    }
                }
            }

            if (trackMapping.isEmpty()) {
                error("No audio or video tracks found in stream")
            }

            muxer.start()
            val buffer = ByteBuffer.allocate(maxBufferSize)
            val bufferInfo = MediaCodec.BufferInfo()

            while (true) {
                bufferInfo.offset = 0
                bufferInfo.size = extractor.readSampleData(buffer, 0)
                if (bufferInfo.size < 0) {
                    bufferInfo.size = 0
                    break
                }
                val srcTrack = extractor.sampleTrackIndex
                val dstTrack = trackMapping[srcTrack]
                if (dstTrack != null) {
                    var pts = extractor.sampleTime
                    val prevPts = lastPtsMap[srcTrack] ?: -1L
                    if (pts <= prevPts) {
                        pts = prevPts + 1L
                    }
                    lastPtsMap[srcTrack] = pts
                    bufferInfo.presentationTimeUs = pts

                    val sampleFlags = extractor.sampleFlags
                    var codecFlags = 0
                    if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                        codecFlags = codecFlags or MediaCodec.BUFFER_FLAG_KEY_FRAME
                    }
                    if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0) {
                        codecFlags = codecFlags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
                    }
                    bufferInfo.flags = codecFlags
                    muxer.writeSampleData(dstTrack, buffer, bufferInfo)
                }
                extractor.advance()
            }
            muxer.stop()
        } catch (e: Exception) {
            outputFile.delete()
            throw e
        } finally {
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    companion object {
        private const val DEFAULT_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

        fun isMasterPlaylist(content: String): Boolean {
            return content.contains("#EXT-X-STREAM-INF")
        }

        fun parseMasterVariants(content: String, baseUrl: String): List<HlsVariant> {
            val lines = content.lines().map { it.trim() }
            val variants = mutableListOf<HlsVariant>()
            for (i in lines.indices) {
                val line = lines[i]
                if (!line.startsWith("#EXT-X-STREAM-INF")) continue
                val nextUri = lines.drop(i + 1).firstOrNull { it.isNotBlank() && !it.startsWith("#") } ?: continue
                val resolved = resolveUrl(baseUrl, nextUri)
                val bandwidth = Regex("""BANDWIDTH=(\d+)""").find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                val resolution = Regex("""RESOLUTION=(\d+x\d+)""").find(line)?.groupValues?.get(1)
                val height = resolution?.substringAfter('x')?.toIntOrNull()
                val qualityTag = when {
                    height != null && height >= 1080 -> "1080p"
                    height != null && height >= 720 -> "720p"
                    height != null && height >= 480 -> "480p"
                    height != null && height >= 360 -> "360p"
                    height != null -> "${height}p"
                    bandwidth >= 2_000_000L -> "HD"
                    bandwidth > 0L -> "${(bandwidth / 1000L)}k"
                    else -> "HLS"
                }
                variants += HlsVariant(
                    url = resolved,
                    bandwidth = bandwidth,
                    resolution = resolution,
                    qualityTag = qualityTag,
                )
            }
            return variants
                .distinctBy { it.url }
                .sortedWith(
                    compareByDescending<HlsVariant> {
                        it.resolution?.substringAfter('x')?.toIntOrNull() ?: 0
                    }.thenByDescending { it.bandwidth }
                )
        }

        fun parseMediaPlaylist(content: String, baseUrl: String): HlsMediaPlaylist {
            val lines = content.lines().map { it.trim() }
            val segments = mutableListOf<HlsSegment>()

            var mediaSequence = 0L
            var currentDuration = 0.0
            var totalDuration = 0.0
            var inAdCueBlock = false
            var inAdDiscontinuityBlock = false
            var keyMethod: String? = null
            var keyUri: String? = null
            var keyIv: String? = null
            var mapUri: String? = null
            var hasUnsupportedDrm = false
            var pendingDiscontinuity = false

            for (line in lines) {
                if (line.isBlank()) continue
                when {
                    line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                        mediaSequence = line.substringAfter(':').trim().toLongOrNull() ?: 0L
                    }
                    line.startsWith("#EXT-X-MAP:") -> {
                        val rawMap = Regex("""URI="([^"]+)"""").find(line)?.groupValues?.get(1)
                        if (!rawMap.isNullOrBlank()) {
                            mapUri = resolveUrl(baseUrl, rawMap)
                        }
                    }
                    line.startsWith("#EXT-X-KEY:") -> {
                        keyMethod = Regex("""METHOD=([^,\s]+)""").find(line)?.groupValues?.get(1)
                        val rawKey = Regex("""URI="([^"]+)"""").find(line)?.groupValues?.get(1)
                        keyUri = rawKey?.let { resolveUrl(baseUrl, it) }
                        keyIv = Regex("""IV=([^,\s]+)""").find(line)?.groupValues?.get(1)
                        if (keyMethod.equals("SAMPLE-AES", ignoreCase = true) ||
                            keyMethod.equals("SAMPLE-AES-CTR", ignoreCase = true) ||
                            keyMethod.equals("SAMPLE-AES-CENC", ignoreCase = true)
                        ) {
                            hasUnsupportedDrm = true
                        }
                    }
                    line.startsWith("#EXT-X-CUE-OUT") -> {
                        inAdCueBlock = true
                    }
                    line.startsWith("#EXT-X-CUE-IN") -> {
                        inAdCueBlock = false
                        inAdDiscontinuityBlock = false
                    }
                    line.startsWith("#EXT-X-DATERANGE:") -> {
                        val upper = line.uppercase()
                        if (upper.contains("SCTE35") || upper.contains("AD") || upper.contains("INTERSTITIAL")) {
                            inAdCueBlock = true
                        }
                    }
                    line.startsWith("#EXT-X-DISCONTINUITY") && !line.startsWith("#EXT-X-DISCONTINUITY-SEQUENCE") -> {
                        pendingDiscontinuity = true
                        if (inAdDiscontinuityBlock) {
                            inAdDiscontinuityBlock = false
                        }
                    }
                    line.startsWith("#EXTINF:") -> {
                        currentDuration = line.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: 0.0
                    }
                    !line.startsWith("#") -> {
                        val segUrl = resolveUrl(baseUrl, line)
                        val segIsAdHost = BrowserStreamClassifier.isAdUrl(segUrl)
                        if (pendingDiscontinuity && segIsAdHost) {
                            inAdDiscontinuityBlock = true
                        }
                        pendingDiscontinuity = false
                        val isAd = inAdCueBlock || inAdDiscontinuityBlock || segIsAdHost
                        if (!isAd) {
                            totalDuration += currentDuration
                        }
                        segments += HlsSegment(
                            url = segUrl,
                            durationSec = currentDuration,
                            sequenceNumber = mediaSequence + segments.size,
                            isAdSegment = isAd,
                            keyMethod = keyMethod,
                            keyUri = keyUri,
                            keyIvHex = keyIv,
                            mapUri = mapUri,
                        )
                        currentDuration = 0.0
                    }
                }
            }

            val adCount = segments.count { it.isAdSegment }
            return HlsMediaPlaylist(
                segments = segments,
                totalDurationSec = totalDuration.roundToInt(),
                hasEmbeddedAds = adCount > 0,
                adSegmentCount = adCount,
                hasUnsupportedDrm = hasUnsupportedDrm,
            )
        }

        fun resolveUrl(baseUrl: String, relativeOrAbsolute: String): String {
            return runCatching { URI(baseUrl).resolve(relativeOrAbsolute).toString() }
                .getOrDefault(relativeOrAbsolute)
        }
    }
}
