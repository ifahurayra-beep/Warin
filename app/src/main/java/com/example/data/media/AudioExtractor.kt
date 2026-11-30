package com.example.data.media

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer

class AudioExtractor {

    suspend fun extractAudioToM4a(sourceVideoFile: File, outputAudioFile: File): Result<File> =
        withContext(Dispatchers.IO) {
            runCatching {
                val extractor = MediaExtractor()
                var muxer: MediaMuxer? = null
                try {
                    extractor.setDataSource(sourceVideoFile.absolutePath)
                    var sourceAudioTrack = -1
                    var audioFormat: MediaFormat? = null
                    for (i in 0 until extractor.trackCount) {
                        val format = extractor.getTrackFormat(i)
                        val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                        if (mime.startsWith("audio/")) {
                            sourceAudioTrack = i
                            audioFormat = format
                            break
                        }
                    }

                    val format = audioFormat ?: error("No audio track found in video")
                    extractor.selectTrack(sourceAudioTrack)

                    muxer = MediaMuxer(
                        outputAudioFile.absolutePath,
                        MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,
                    )
                    val dstTrackIndex = muxer.addTrack(format)
                    muxer.start()

                    val maxBufferSize = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                        format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE).coerceAtLeast(64 * 1024)
                    } else {
                        256 * 1024
                    }
                    val buffer = ByteBuffer.allocate(maxBufferSize)
                    val bufferInfo = MediaCodec.BufferInfo()

                    while (true) {
                        bufferInfo.offset = 0
                        bufferInfo.size = extractor.readSampleData(buffer, 0)
                        if (bufferInfo.size < 0) {
                            bufferInfo.size = 0
                            break
                        }
                        bufferInfo.presentationTimeUs = extractor.sampleTime
                        val sampleFlags = extractor.sampleFlags
                        var codecFlags = 0
                        if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                            codecFlags = codecFlags or MediaCodec.BUFFER_FLAG_KEY_FRAME
                        }
                        if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0) {
                            codecFlags = codecFlags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
                        }
                        bufferInfo.flags = codecFlags
                        muxer.writeSampleData(dstTrackIndex, buffer, bufferInfo)
                        extractor.advance()
                    }
                    muxer.stop()
                    outputAudioFile
                } catch (e: Exception) {
                    outputAudioFile.delete()
                    throw e
                } finally {
                    runCatching { muxer?.release() }
                    runCatching { extractor.release() }
                }
            }
        }
}
