package media.grab.os.download

import media.grab.os.network.HttpClient
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Multi-connection range downloader for large media files (>= 2 MB when server supports
 * `Accept-Ranges: bytes`), falling back transparently to fast 128 KB buffered streaming.
 */
object ParallelDownloader {

    private const val CHUNK_THRESHOLD_BYTES = 2L * 1024L * 1024L
    private const val PARALLEL_CONNECTIONS = 4
    private const val BUFFER_SIZE = 128 * 1024

    fun downloadToFile(
        url: String,
        destFile: File,
        headers: Map<String, String> = emptyMap(),
        onProgress: (Int) -> Unit
    ) {
        val probe = probeRangeSupport(url, headers)
        if (probe != null && probe.contentLength >= CHUNK_THRESHOLD_BYTES && probe.supportsRanges) {
            val parallelOk = runCatching {
                downloadInParallel(url, destFile, probe.contentLength, headers, onProgress)
            }.isSuccess
            if (parallelOk) return
        }
        singleStreamDownload(url, destFile, headers, onProgress)
    }

    private data class ProbeResult(val contentLength: Long, val supportsRanges: Boolean)

    private fun probeRangeSupport(url: String, headers: Map<String, String>): ProbeResult? =
        runCatching {
            val headReq = HttpClient.request(url, mobile = true, extraHeaders = headers)
                .newBuilder()
                .head()
                .build()
            HttpClient.client.newCall(headReq).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val len = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                val acceptRanges = resp.header("Accept-Ranges").orEmpty()
                ProbeResult(len, acceptRanges.contains("bytes", ignoreCase = true))
            }
        }.getOrNull()

    private fun downloadInParallel(
        url: String,
        destFile: File,
        totalBytes: Long,
        headers: Map<String, String>,
        onProgress: (Int) -> Unit
    ) {
        RandomAccessFile(destFile, "rw").use { it.setLength(totalBytes) }

        val chunkSize = totalBytes / PARALLEL_CONNECTIONS
        val ranges = (0 until PARALLEL_CONNECTIONS).map { idx ->
            val start = idx * chunkSize
            val end = if (idx == PARALLEL_CONNECTIONS - 1) totalBytes - 1 else ((idx + 1) * chunkSize) - 1
            start to end
        }

        val doneBytes = AtomicLong(0L)
        val lastPct = AtomicInteger(-1)
        val pool = Executors.newFixedThreadPool(PARALLEL_CONNECTIONS)
        try {
            val tasks = ranges.map { (start, end) ->
                Callable {
                    val req = HttpClient.request(url, mobile = true, extraHeaders = headers)
                        .newBuilder()
                        .header("Range", "bytes=$start-$end")
                        .build()
                    HttpClient.client.newCall(req).execute().use { resp ->
                        if (resp.code != 206) {
                            throw IllegalStateException("Expected 206 Partial Content, got ${resp.code}")
                        }
                        val body = resp.body ?: throw IllegalStateException("Empty range body")
                        RandomAccessFile(destFile, "rw").use { raf ->
                            raf.seek(start)
                            body.byteStream().use { input ->
                                val buf = ByteArray(BUFFER_SIZE)
                                var read: Int
                                while (input.read(buf).also { read = it } != -1) {
                                    raf.write(buf, 0, read)
                                    val cur = doneBytes.addAndGet(read.toLong())
                                    val pct = ((cur * 100L) / totalBytes).toInt().coerceIn(0, 100)
                                    val prev = lastPct.get()
                                    if (pct != prev && lastPct.compareAndSet(prev, pct)) {
                                        onProgress(pct)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            val futures = pool.invokeAll(tasks)
            for (f in futures) {
                f.get()
            }
        } catch (t: Throwable) {
            runCatching { destFile.delete() }
            throw t
        } finally {
            pool.shutdownNow()
        }
    }

    private fun singleStreamDownload(
        url: String,
        destFile: File,
        headers: Map<String, String>,
        onProgress: (Int) -> Unit
    ) {
        HttpClient.client.newCall(HttpClient.request(url, mobile = true, extraHeaders = headers))
            .execute()
            .use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                val body = resp.body ?: throw IllegalStateException("Empty body")
                val total = body.contentLength()
                body.byteStream().use { input ->
                    destFile.outputStream().use { output ->
                        val buf = ByteArray(BUFFER_SIZE)
                        var read: Int
                        var done = 0L
                        var lastPct = -1
                        while (input.read(buf).also { read = it } != -1) {
                            output.write(buf, 0, read)
                            done += read
                            if (total > 0) {
                                val pct = ((done * 100L) / total).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    onProgress(pct)
                                }
                            }
                        }
                    }
                }
            }
    }
}
