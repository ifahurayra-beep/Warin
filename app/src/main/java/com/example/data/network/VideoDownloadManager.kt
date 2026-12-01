package com.example.data.network

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class DownloadOutcome(
    val file: File,
    val totalBytes: Long,
)

sealed interface DownloadExecutionResult {
    data class Completed(val outcome: DownloadOutcome) : DownloadExecutionResult
    data class Paused(
        val partFile: File,
        val downloadedBytes: Long,
        val totalBytes: Long,
    ) : DownloadExecutionResult
    data object Cancelled : DownloadExecutionResult
    data class Failed(val error: Throwable) : DownloadExecutionResult
}

class DownloadControlHandle {
    private val paused = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)
    private val activeCall = AtomicReference<Call?>(null)

    fun attachCall(call: Call) {
        activeCall.set(call)
        if (paused.get() || cancelled.get()) {
            call.cancel()
        }
    }

    fun requestPause() {
        paused.set(true)
        activeCall.get()?.cancel()
    }

    fun requestCancel() {
        cancelled.set(true)
        activeCall.get()?.cancel()
    }

    fun isPaused(): Boolean = paused.get()
    fun isCancelled(): Boolean = cancelled.get()
}

class VideoDownloadManager(
    private val context: Context,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build(),
) {
    private val hlsDownloader = HlsMediaDownloader(client)

    private val downloadDir: File
        get() = File(context.filesDir, "videos").apply {
            if (!exists()) mkdirs()
        }

    fun createPartFile(title: String): File {
        val sanitizedName = sanitizeTitle(title)
        return File(downloadDir, "${sanitizedName}_${System.currentTimeMillis()}.mp4.part")
    }

    suspend fun downloadVideo(
        streamUrl: String,
        title: String,
        partFile: File = createPartFile(title),
        controlHandle: DownloadControlHandle = DownloadControlHandle(),
        extraHeaders: Map<String, String> = emptyMap(),
        skipEmbeddedAds: Boolean = true,
        onProgress: (progress: Float, downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): DownloadExecutionResult = withContext(Dispatchers.IO) {
        val finalName = partFile.name.removeSuffix(".part").let {
            if (it.endsWith(".mp4")) it else "${sanitizeTitle(title)}_${System.currentTimeMillis()}.mp4"
        }
        val outputFile = File(downloadDir, finalName)

        val enrichedHeaders = buildEnrichedHeaders(extraHeaders)
        val lowerUrl = streamUrl.lowercase()
        if (lowerUrl.endsWith(".m3u8") || lowerUrl.contains(".m3u8?") || lowerUrl.contains("format=m3u8")) {
            return@withContext hlsDownloader.downloadHlsToMp4(
                playlistUrl = streamUrl,
                outputFile = outputFile,
                partFile = partFile,
                controlHandle = controlHandle,
                extraHeaders = enrichedHeaders,
                skipAdSegments = skipEmbeddedAds,
                onProgress = onProgress,
            )
        }

        var existingBytes = if (partFile.exists()) partFile.length() else 0L
        var downloaded = existingBytes
        var knownTotalBytes = -1L

        try {
            var attemptFromScratch = false
            while (true) {
                if (controlHandle.isCancelled()) {
                    partFile.delete()
                    return@withContext DownloadExecutionResult.Cancelled
                }
                if (controlHandle.isPaused()) {
                    return@withContext DownloadExecutionResult.Paused(partFile, downloaded, knownTotalBytes)
                }

                val requestBuilder = Request.Builder()
                    .url(streamUrl)
                    .header(
                        "User-Agent",
                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
                    )
                    .header("Accept", "*/*")

                enrichedHeaders.forEach { (key, value) ->
                    requestBuilder.header(key, value)
                }

                if (!attemptFromScratch && existingBytes > 0L) {
                    requestBuilder.header("Range", "bytes=$existingBytes-")
                }

                val call = client.newCall(requestBuilder.build())
                controlHandle.attachCall(call)

                call.execute().use { response ->
                    if (response.code == 416 && !attemptFromScratch && existingBytes > 0L) {
                        partFile.delete()
                        existingBytes = 0L
                        downloaded = 0L
                        attemptFromScratch = true
                        return@use
                    }

                    if (!response.isSuccessful) {
                        error("HTTP ${response.code}")
                    }

                    val contentType = response.header("Content-Type").orEmpty().lowercase()
                    if (contentType.contains("mpegurl") || contentType.contains("m3u8")) {
                        partFile.delete()
                        return@withContext hlsDownloader.downloadHlsToMp4(
                            playlistUrl = streamUrl,
                            outputFile = outputFile,
                            partFile = partFile,
                            controlHandle = controlHandle,
                            extraHeaders = enrichedHeaders,
                            skipAdSegments = skipEmbeddedAds,
                            onProgress = onProgress,
                        )
                    }

                    val body = response.body ?: error("Empty response body")
                    val isPartial = response.code == 206
                    val appendMode = isPartial && existingBytes > 0L

                    if (!appendMode) {
                        existingBytes = 0L
                        downloaded = 0L
                    }

                    val bodyLen = body.contentLength()
                    knownTotalBytes = when {
                        isPartial -> parseTotalFromContentRange(response.header("Content-Range"))
                            ?: if (bodyLen > 0L) existingBytes + bodyLen else -1L
                        bodyLen > 0L -> bodyLen
                        else -> -1L
                    }

                    body.byteStream().use { input ->
                        FileOutputStream(partFile, appendMode).use { output ->
                            val buffer = ByteArray(16 * 1024)
                            var lastReportTime = 0L

                            while (true) {
                                if (controlHandle.isCancelled()) {
                                    output.flush()
                                    partFile.delete()
                                    return@withContext DownloadExecutionResult.Cancelled
                                }
                                if (controlHandle.isPaused()) {
                                    output.flush()
                                    return@withContext DownloadExecutionResult.Paused(
                                        partFile = partFile,
                                        downloadedBytes = downloaded,
                                        totalBytes = knownTotalBytes,
                                    )
                                }

                                val read = input.read(buffer)
                                if (read == -1) break
                                output.write(buffer, 0, read)
                                downloaded += read

                                val now = System.currentTimeMillis()
                                if (now - lastReportTime >= 80L) {
                                    lastReportTime = now
                                    val progress = computeProgress(downloaded, knownTotalBytes)
                                    onProgress(progress, downloaded, knownTotalBytes)
                                }
                            }
                            output.flush()
                        }
                    }

                    val finalTotal = if (knownTotalBytes > 0L) knownTotalBytes else downloaded
                    onProgress(1f, downloaded, finalTotal)

                    if (!partFile.renameTo(outputFile)) {
                        partFile.copyTo(outputFile, overwrite = true)
                        partFile.delete()
                    }

                    return@withContext DownloadExecutionResult.Completed(
                        DownloadOutcome(file = outputFile, totalBytes = outputFile.length())
                    )
                }
            }
            @Suppress("UNREACHABLE_CODE")
            DownloadExecutionResult.Failed(IllegalStateException("Download did not complete"))
        } catch (e: IOException) {
            if (controlHandle.isPaused()) {
                val safeBytes = if (partFile.exists()) partFile.length() else downloaded
                DownloadExecutionResult.Paused(partFile, safeBytes, knownTotalBytes)
            } else if (controlHandle.isCancelled()) {
                partFile.delete()
                DownloadExecutionResult.Cancelled
            } else {
                DownloadExecutionResult.Failed(e)
            }
        } catch (e: Exception) {
            if (controlHandle.isPaused()) {
                val safeBytes = if (partFile.exists()) partFile.length() else downloaded
                DownloadExecutionResult.Paused(partFile, safeBytes, knownTotalBytes)
            } else if (controlHandle.isCancelled()) {
                partFile.delete()
                DownloadExecutionResult.Cancelled
            } else {
                partFile.delete()
                outputFile.delete()
                DownloadExecutionResult.Failed(e)
            }
        }
    }

    private fun computeProgress(downloaded: Long, total: Long): Float {
        return if (total > 0L) {
            (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
        } else {
            -1f
        }
    }

    private fun parseTotalFromContentRange(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        val totalPart = header.substringAfter('/', missingDelimiterValue = "").trim()
        return totalPart.toLongOrNull()?.takeIf { it > 0L }
    }

    private fun buildEnrichedHeaders(extraHeaders: Map<String, String>): Map<String, String> {
        val mutable = extraHeaders.toMutableMap()
        val referer = mutable.entries.firstOrNull { it.key.equals("Referer", ignoreCase = true) }?.value
        if (!referer.isNullOrBlank() && mutable.keys.none { it.equals("Origin", ignoreCase = true) }) {
            runCatching {
                val uri = URI(referer)
                if (!uri.scheme.isNullOrBlank() && !uri.host.isNullOrBlank()) {
                    mutable["Origin"] = "${uri.scheme}://${uri.host}"
                }
            }
        }
        return mutable
    }

    private fun sanitizeTitle(title: String): String {
        return title
            .replace(Regex("""[^a-zA-Z0-9_\- ]"""), "")
            .trim()
            .ifBlank { "clipvault_video" }
            .take(40)
    }
}
