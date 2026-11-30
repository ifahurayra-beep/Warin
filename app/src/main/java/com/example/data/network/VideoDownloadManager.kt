package com.example.data.network

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

data class DownloadOutcome(
    val file: File,
    val totalBytes: Long,
)

class VideoDownloadManager(
    private val context: Context,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build(),
) {
    private val downloadDir: File
        get() = File(context.filesDir, "videos").apply {
            if (!exists()) mkdirs()
        }

    suspend fun downloadVideo(
        streamUrl: String,
        title: String,
        onProgress: (progress: Float, downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): Result<DownloadOutcome> = withContext(Dispatchers.IO) {
        val sanitizedName = title
            .replace(Regex("""[^a-zA-Z0-9_\- ]"""), "")
            .trim()
            .ifBlank { "fb_video" }
            .take(40)
        val outputFile = File(downloadDir, "${sanitizedName}_${System.currentTimeMillis()}.mp4")
        val tempFile = File(downloadDir, "${outputFile.name}.part")

        try {
            val request = Request.Builder()
                .url(streamUrl)
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
                )
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    error("HTTP ${response.code}")
                }
                val body = response.body ?: error("Empty response body")
                val contentLength = body.contentLength()

                body.byteStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        var downloaded = 0L
                        var lastReportTime = 0L

                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            downloaded += read

                            val now = System.currentTimeMillis()
                            if (now - lastReportTime >= 80L) {
                                lastReportTime = now
                                val progress = if (contentLength > 0L) {
                                    (downloaded.toFloat() / contentLength.toFloat()).coerceIn(0f, 1f)
                                } else {
                                    -1f
                                }
                                onProgress(progress, downloaded, contentLength)
                            }
                        }
                        output.flush()
                        onProgress(1f, downloaded, if (contentLength > 0L) contentLength else downloaded)
                    }
                }
            }

            if (!tempFile.renameTo(outputFile)) {
                tempFile.copyTo(outputFile, overwrite = true)
                tempFile.delete()
            }

            Result.success(DownloadOutcome(file = outputFile, totalBytes = outputFile.length()))
        } catch (e: Exception) {
            tempFile.delete()
            outputFile.delete()
            Result.failure(e)
        }
    }
}
