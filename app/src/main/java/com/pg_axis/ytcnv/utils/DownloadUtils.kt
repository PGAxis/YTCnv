package com.pg_axis.ytcnv.utils

import android.util.Log
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.milliseconds

object DownloadUtils {

    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 20_000

    // Each concurrent range has its own cursor. File length alone is unreliable
    // because the output is preallocated before any bytes arrive.
    class StreamCheckpoint {
        private var source: String? = null
        private var length = 0L
        val written = LongArray(6)

        fun prepare(url: String, total: Long, fileLength: Long) {
            if (source != url || length != total || fileLength != total) {
                written.fill(0)
                source = url
                length = total
            }
        }
    }

    suspend fun downloadStream(
        url: String,
        outputPath: String,
        checkpoint: StreamCheckpoint,
        progressDispatcher: CoroutineDispatcher = Dispatchers.Main,
        onProgress: (Float) -> Unit,
        urlRefresher: (suspend () -> String)? = null
    ) = withContext(Dispatchers.IO) {
        val chunkCount = checkpoint.written.size
        val maxRetries = 6

        fun fetchTotalBytes(streamUrl: String): Long {
            val conn = URL(streamUrl).openConnection() as HttpURLConnection
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.setRequestProperty("Range", "bytes=0-0")
            conn.connect()
            val contentRange = conn.getHeaderField("Content-Range")
            conn.disconnect()
            return contentRange?.substringAfterLast('/')?.trim()?.toLongOrNull()
                ?: conn.contentLengthLong
        }

        suspend fun downloadChunk(
            streamUrl: String,
            file: RandomAccessFile,
            index: Int,
            start: Long,
            end: Long,
            downloaded: AtomicLong,
            totalBytes: Long
        ) {
            var retries = 0
            var currentUrl = streamUrl
            var position = start + checkpoint.written[index]
            var lastReportTime = 0L

            while (position <= end) {
                currentCoroutineContext().ensureActive()
                var conn: HttpURLConnection? = null
                try {
                    conn = URL(currentUrl).openConnection() as HttpURLConnection
                    conn.connectTimeout = CONNECT_TIMEOUT_MS
                    conn.readTimeout = READ_TIMEOUT_MS
                    conn.setRequestProperty("Range", "bytes=$position-$end")
                    conn.connect()
                    val code = conn.responseCode
                    if (code !in 200..299) {
                        val body = conn.errorStream?.bufferedReader()?.use { it.readText().take(300) }
                        Log.w("DL", "chunk $start-$end pos=$position -> HTTP $code $body")
                        throw IOException("HTTP $code")
                    }
                    if (code != HttpURLConnection.HTTP_PARTIAL ||
                        conn.getHeaderField("Content-Range")?.startsWith("bytes $position-") != true
                    ) throw IOException("Server did not honor byte range")
                    val buffer = ByteArray(32768)
                    conn.inputStream.use { input ->
                        while (position <= end) {
                            currentCoroutineContext().ensureActive()
                            val bytes = input.read(buffer, 0, minOf(buffer.size.toLong(), end - position + 1).toInt())
                            if (bytes < 0) throw IOException("Incomplete range")
                            synchronized(file) {
                                file.seek(position)
                                file.write(buffer, 0, bytes)
                            }
                            checkpoint.written[index] += bytes.toLong()
                            position += bytes
                            val total = downloaded.addAndGet(bytes.toLong())

                            val now = System.currentTimeMillis()
                            if (now - lastReportTime >= 100) {
                                lastReportTime = now
                                withContext(progressDispatcher) {
                                    onProgress(total.toFloat() / totalBytes.toFloat())
                                }
                            }
                        }
                    }
                    return
                } catch (e: IOException) {
                    if (++retries > maxRetries) throw e
                    delay((1000 * retries).milliseconds)
                    currentUrl = urlRefresher?.invoke() ?: streamUrl
                } finally {
                    conn?.disconnect()
                }
            }
        }

        val totalBytes = fetchTotalBytes(url)
        if (totalBytes <= 0) throw IOException("Unknown stream length")
        val chunkSize = totalBytes / chunkCount
        RandomAccessFile(outputPath, "rw").use { file ->
            checkpoint.prepare(url, totalBytes, file.length())
            file.setLength(totalBytes)
            val downloaded = AtomicLong(checkpoint.written.sum())
            withContext(progressDispatcher) { onProgress(downloaded.get().toFloat() / totalBytes) }
            coroutineScope {
                repeat(chunkCount) { i ->
                    val start = i * chunkSize
                    val end = if (i == chunkCount - 1) totalBytes - 1 else start + chunkSize - 1
                    launch { downloadChunk(url, file, i, start, end, downloaded, totalBytes) }
                }
            }
            withContext(progressDispatcher) { onProgress(1f) }
        }
    }

    suspend fun runFFmpeg(
        command: String,
        totalDurationSeconds: Long,
        onProgress: (Float) -> Unit
    ): Boolean = kotlinx.coroutines.suspendCancellableCoroutine { cont ->
        var lastNotifiedTime = 0L

        val session = FFmpegKit.executeAsync(command,
            { session ->
                @Suppress("DEPRECATION")
                cont.resume(ReturnCode.isSuccess(session.returnCode)) {}
            },
            null,
            { statistics ->
                if (cont.isActive && totalDurationSeconds > 0) {
                    val currentSeconds = statistics.time / 1000.0
                    val progress = (currentSeconds / totalDurationSeconds).toFloat().coerceIn(0f, 1f)
                    val now = System.currentTimeMillis()
                    if (now - lastNotifiedTime >= 1000) {
                        lastNotifiedTime = now
                        onProgress(progress)
                    }
                }
            }
        )
        cont.invokeOnCancellation { session.cancel() }
    }

    fun detectImageExtension(bytes: ByteArray): String {
        return when {
            bytes.size >= 3 &&
                    bytes[0] == 0xFF.toByte() &&
                    bytes[1] == 0xD8.toByte() &&
                    bytes[2] == 0xFF.toByte() -> "jpg"

            bytes.size >= 4 &&
                    bytes[0] == 0x89.toByte() &&
                    bytes[1] == 0x50.toByte() &&  // P
                    bytes[2] == 0x4E.toByte() &&  // N
                    bytes[3] == 0x47.toByte() -> "png" // G

            bytes.size >= 12 &&
                    bytes[0] == 0x52.toByte() &&  // R
                    bytes[1] == 0x49.toByte() &&  // I
                    bytes[2] == 0x46.toByte() &&  // F
                    bytes[3] == 0x46.toByte() &&  // F
                    bytes[8] == 0x57.toByte() &&  // W
                    bytes[9] == 0x45.toByte() &&  // E
                    bytes[10] == 0x42.toByte() && // B
                    bytes[11] == 0x50.toByte() -> "webp" // P

            else -> "jpg" // fallback
        }
    }
}