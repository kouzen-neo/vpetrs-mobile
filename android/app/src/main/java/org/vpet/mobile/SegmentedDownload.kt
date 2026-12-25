package org.vpet.mobile

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLongArray
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Resumable download of one large file, in several ranges at once when the server allows it.
 * Progress is kept beside the file (`.part` and `.part.state`), so it survives a pause, an error
 * or a killed process. Blocking; no Android dependencies.
 */
class SegmentedDownload(
    private val url: String,
    private val dest: File,
    private val connections: Int = 4,
    private val chunkBytes: Long = 4L * 1024 * 1024,
    private val maxErrors: Int = 5,
    private val backoffMillis: Long = 1000
) {
    private class Probe(val address: String, val total: Long, val ranged: Boolean, val etag: String)

    class HttpError(val code: Int) : IOException("HTTP $code")

    private val part = File(dest.path + ".part")
    private val state = File(dest.path + ".part.state")

    fun discard() {
        listOf(part, state, File(state.path + ".tmp"), dest).forEach { it.delete() }
    }

    /**
     * Returns false when [stopped] ended it; what arrived is kept for the next call.
     * [progress] gets (bytes on disk, total bytes) on the calling thread.
     */
    fun run(stopped: () -> Boolean, progress: (Long, Long) -> Unit): Boolean {
        if (dest.exists()) return true
        dest.parentFile?.mkdirs()
        val probe = retrying(stopped) { probe() } ?: return false
        val finished = if (probe.ranged && probe.total > 0) {
            segmented(probe, stopped, progress)
        } else {
            single(probe, stopped, progress)
        }
        if (!finished) return false
        if (!part.renameTo(dest)) throw IOException("Cannot save ${dest.name}")
        state.delete()
        return true
    }

    private fun open(address: String, range: String?): HttpURLConnection {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        connection.setRequestProperty("User-Agent", "vpet-mobile")
        // Sizes and ranges must refer to the file itself, not to a compressed copy.
        connection.setRequestProperty("Accept-Encoding", "identity")
        if (range != null) connection.setRequestProperty("Range", range)
        return connection
    }

    private fun probe(): Probe {
        val connection = open(url, "bytes=0-0")
        try {
            val code = connection.responseCode
            if (code != 200 && code != 206) throw HttpError(code)
            val total = if (code == 206) {
                connection.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: -1
            } else {
                connection.getHeaderField("Content-Length")?.toLongOrNull() ?: -1
            }
            return Probe(connection.url.toString(), total, code == 206, connection.getHeaderField("ETag").orEmpty())
        } finally {
            connection.disconnect()
        }
    }

    /** Client errors are final; a lost connection or a busy server is tried again. */
    private fun isFinal(error: IOException) =
        error is HttpError && error.code in 400..499 && error.code !in listOf(401, 403, 408, 410, 429)

    private fun <T> retrying(stopped: () -> Boolean, block: () -> T): T? {
        var errors = 0
        while (!stopped()) {
            try {
                return block()
            } catch (e: IOException) {
                if (isFinal(e) || ++errors >= maxErrors) throw e
                backoff(errors, stopped)
            }
        }
        return null
    }

    private fun backoff(errors: Int, stopped: () -> Boolean) {
        val until = System.nanoTime() + (backoffMillis shl minOf(errors - 1, 3)) * 1_000_000
        while (System.nanoTime() < until && !stopped()) Thread.sleep(20)
    }

    // ── Several ranges at once ───────────────────────────────────────────────

    private fun segmented(probe: Probe, stopped: () -> Boolean, progress: (Long, Long) -> Unit): Boolean {
        val total = probe.total
        val count = ((total + chunkBytes - 1) / chunkBytes).toInt()
        fun start(i: Int) = i * chunkBytes
        fun end(i: Int) = minOf(total, start(i) + chunkBytes)

        val done = AtomicLongArray(count)
        for (i in 0 until count) done.set(i, start(i))
        val header = "$url\t$total\t${probe.etag}\t$chunkBytes"
        val saved = if (part.length() == total && state.exists()) state.readLines() else emptyList()
        if (saved.size == count + 1 && saved[0] == header) {
            for (i in 0 until count) {
                done.set(i, saved[i + 1].toLongOrNull()?.takeIf { it in start(i)..end(i) } ?: start(i))
            }
        } else {
            state.delete()
            part.delete()
            RandomAccessFile(part, "rw").use { it.setLength(total) }
        }

        fun written() = (0 until count).sumOf { done.get(it) - start(it) }
        fun save() {
            val tmp = File(state.path + ".tmp")
            tmp.writeText(buildString {
                appendLine(header)
                for (i in 0 until count) appendLine(done.get(i))
            })
            tmp.renameTo(state)
        }
        save()

        val queue = ConcurrentLinkedQueue((0 until count).filter { done.get(it) < end(it) })
        val failure = AtomicReference<Throwable>()
        val address = AtomicReference(probe.address)
        val halted = { stopped() || failure.get() != null }
        val workers = List(connections.coerceIn(1, maxOf(1, queue.size))) {
            thread(name = "vpet-download-$it") {
                try {
                    RandomAccessFile(part, "rw").use { file ->
                        while (!halted()) {
                            val chunk = queue.poll() ?: break
                            fetchChunk(chunk, end(chunk), done, file, address, halted)
                        }
                    }
                } catch (e: Throwable) {
                    failure.compareAndSet(null, e)
                }
            }
        }

        var savedAt = System.nanoTime()
        while (workers.any { it.isAlive }) {
            workers.firstOrNull { it.isAlive }?.join(250)
            progress(written(), total)
            if (System.nanoTime() - savedAt > 1_000_000_000) {
                save()
                savedAt = System.nanoTime()
            }
        }
        save()
        progress(written(), total)
        failure.get()?.let { throw it }
        return written() == total
    }

    private fun fetchChunk(
        chunk: Int,
        end: Long,
        done: AtomicLongArray,
        file: RandomAccessFile,
        address: AtomicReference<String>,
        halted: () -> Boolean
    ) {
        var errors = 0
        while (!halted() && done.get(chunk) < end) {
            val from = done.get(chunk)
            try {
                val connection = open(address.get(), "bytes=$from-${end - 1}")
                try {
                    val code = connection.responseCode
                    if (code != 206) throw HttpError(code)
                    file.seek(from)
                    connection.inputStream.use { input ->
                        copy(input, end - from, halted) { buffer, n ->
                            file.write(buffer, 0, n)
                            done.addAndGet(chunk, n.toLong())
                        }
                    }
                } finally {
                    connection.disconnect()
                }
                if (done.get(chunk) == from && !halted()) throw IOException("Connection closed early")
                errors = 0
            } catch (e: IOException) {
                if (isFinal(e)) throw e
                // A signed address (GitHub releases) expires: follow the redirect again.
                if (e is HttpError && e.code in listOf(401, 403, 410)) {
                    runCatching { address.set(probe().address) }
                }
                if (done.get(chunk) > from) errors = 0
                if (++errors >= maxErrors) throw e
                backoff(errors, halted)
            }
        }
    }

    // ── One connection ───────────────────────────────────────────────────────

    private fun single(probe: Probe, stopped: () -> Boolean, progress: (Long, Long) -> Unit): Boolean {
        state.delete()
        part.delete()
        return retrying(stopped) {
            val connection = open(url, null)
            try {
                val code = connection.responseCode
                if (code != 200) throw HttpError(code)
                var got = 0L
                part.outputStream().use { out ->
                    connection.inputStream.use { input ->
                        copy(input, Long.MAX_VALUE, stopped) { buffer, n ->
                            out.write(buffer, 0, n)
                            got += n
                            progress(got, maxOf(probe.total, got))
                        }
                    }
                }
                if (!stopped() && probe.total > 0 && got != probe.total) throw IOException("Connection closed early")
                !stopped()
            } finally {
                connection.disconnect()
            }
        } ?: false
    }

    private fun copy(input: InputStream, limit: Long, stopped: () -> Boolean, write: (ByteArray, Int) -> Unit) {
        val buffer = ByteArray(128 * 1024)
        var left = limit
        while (left > 0 && !stopped()) {
            val n = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
            if (n < 0) break
            write(buffer, n)
            left -= n
        }
    }

    companion object {
        /** Bytes already saved for [dest] by an unfinished download. */
        fun savedBytes(dest: File): Pair<Long, Long>? {
            val state = File(dest.path + ".part.state")
            if (!state.exists()) return null
            val lines = runCatching { state.readLines() }.getOrNull() ?: return null
            val header = lines.firstOrNull()?.split('\t') ?: return null
            val total = header.getOrNull(1)?.toLongOrNull() ?: return null
            val chunk = header.getOrNull(3)?.toLongOrNull() ?: return null
            val bytes = lines.drop(1).withIndex().sumOf { (i, line) ->
                ((line.toLongOrNull() ?: (i * chunk)) - i * chunk).coerceIn(0, chunk)
            }
            return bytes to total
        }
    }
}
