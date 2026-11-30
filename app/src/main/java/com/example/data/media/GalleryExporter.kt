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
        saveMedia(sourceFile = sourceFile, displayTitle = displayTitle, isAudio = false)

    suspend fun saveAudioToMusic(sourceFile: File, displayTitle: String): Result<Uri> =
        saveMedia(sourceFile = sourceFile, displayTitle = displayTitle, isAudio = true)

    private suspend fun saveMedia(
        sourceFile: File,
        displayTitle: String,
        isAudio: Boolean,
    ): Result<Uri> = withContext(Dispatchers.IO) {
        runCatching {
            if (!sourceFile.exists() || sourceFile.length() == 0L) {
                error("Source media file does not exist")
            }

            val safeTitle = displayTitle
                .replace(Regex("""[^a-zA-Z0-9_\- ]"""), "")
                .trim()
                .ifBlank { if (isAudio) "ClipVault_Audio" else "ClipVault_Video" }
                .take(48)
            val ext = if (isAudio) "m4a" else "mp4"
            val mimeType = if (isAudio) "audio/mp4" else "video/mp4"
            val fileName = "${safeTitle}_${System.currentTimeMillis() / 1000}.$ext"

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = context.contentResolver
                val collection = if (isAudio) {
                    MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                } else {
                    MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                }
                val relativePath = if (isAudio) {
                    "${Environment.DIRECTORY_MUSIC}/ClipVault"
                } else {
                    "${Environment.DIRECTORY_MOVIES}/ClipVault"
                }

                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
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
                        put(MediaStore.MediaColumns.IS_PENDING, 0)
                    }
                    resolver.update(uri, published, null, null)
                    uri
                } catch (e: Exception) {
                    resolver.delete(uri, null, null)
                    throw e
                }
            } else {
                val baseDirType = if (isAudio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES
                @Suppress("DEPRECATION")
                val baseDir = Environment.getExternalStoragePublicDirectory(baseDirType)
                val clipVaultDir = File(baseDir, "ClipVault").apply {
                    if (!exists()) mkdirs()
                }
                val destFile = File(clipVaultDir, fileName)
                sourceFile.copyTo(destFile, overwrite = true)
                scanLegacyFile(destFile, mimeType)
            }
        }
    }

    private suspend fun scanLegacyFile(file: File, mimeType: String): Uri =
        suspendCancellableCoroutine { cont ->
            MediaScannerConnection.scanFile(
                context,
                arrayOf(file.absolutePath),
                arrayOf(mimeType),
            ) { _, uri ->
                if (cont.isActive) {
                    cont.resume(uri ?: Uri.fromFile(file))
                }
            }
        }
}
