package com.example.data.media

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume

class GalleryExporter(private val context: Context) {

    suspend fun saveVideoToGallery(sourceFile: File, displayTitle: String): Result<Uri> =
        withContext(Dispatchers.IO) {
            runCatching {
                if (!sourceFile.exists() || sourceFile.length() == 0L) {
                    error("Source video file does not exist")
                }

                val safeTitle = displayTitle
                    .replace(Regex("""[^a-zA-Z0-9_\- ]"""), "")
                    .trim()
                    .ifBlank { "ClipVault_Video" }
                    .take(48)
                val fileName = "${safeTitle}_${System.currentTimeMillis() / 1000}.mp4"

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val resolver = context.contentResolver
                    val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    val values = ContentValues().apply {
                        put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                        put(
                            MediaStore.Video.Media.RELATIVE_PATH,
                            "${Environment.DIRECTORY_MOVIES}/ClipVault",
                        )
                        put(MediaStore.Video.Media.IS_PENDING, 1)
                    }

                    val uri = resolver.insert(collection, values)
                        ?: error("Failed to create MediaStore entry")

                    try {
                        resolver.openOutputStream(uri)?.use { out ->
                            sourceFile.inputStream().use { input ->
                                input.copyTo(out, bufferSize = 32 * 1024)
                            }
                        } ?: error("Could not open MediaStore output stream")

                        val published = ContentValues().apply {
                            put(MediaStore.Video.Media.IS_PENDING, 0)
                        }
                        resolver.update(uri, published, null, null)
                        uri
                    } catch (e: Exception) {
                        resolver.delete(uri, null, null)
                        throw e
                    }
                } else {
                    @Suppress("DEPRECATION")
                    val moviesDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
                    val clipVaultDir = File(moviesDir, "ClipVault").apply {
                        if (!exists()) mkdirs()
                    }
                    val destFile = File(clipVaultDir, fileName)
                    sourceFile.copyTo(destFile, overwrite = true)
                    scanLegacyFile(destFile)
                }
            }
        }

    private suspend fun scanLegacyFile(file: File): Uri = suspendCancellableCoroutine { cont ->
        MediaScannerConnection.scanFile(
            context,
            arrayOf(file.absolutePath),
            arrayOf("video/mp4"),
        ) { _, uri ->
            if (cont.isActive) {
                cont.resume(uri ?: Uri.fromFile(file))
            }
        }
    }
}
