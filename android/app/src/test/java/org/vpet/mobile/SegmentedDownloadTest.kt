package org.vpet.mobile

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.random.Random

class SegmentedDownloadTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val data = Random(1).nextBytes(1_000_003)
    private lateinit var server: ServerSocket

    private var ranges = true
    private var status = 0
    private val drops = AtomicInteger(0)
    private val served = AtomicLong(0)

    @Before
    fun start() {
        server = ServerSocket(0)
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        socket.use {
                            val reader = it.getInputStream().bufferedReader()
                            var range: String? = null
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.isEmpty()) break
                                if (line.startsWith("Range:", ignoreCase = true)) range = line.substringAfter("bytes=")
                            }
                            answer(it.getOutputStream(), range.takeIf { ranges })
                        }
                    }
                }
            }
        }
    }

    private fun answer(out: java.io.OutputStream, range: String?) {
        if (status != 0) {
            out.write("HTTP/1.1 $status X\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            return
        }
        val from = range?.substringBefore('-')?.toInt() ?: 0
        val to = range?.substringAfter('-')?.toIntOrNull() ?: (data.size - 1)
        val length = to - from + 1
        val head = if (range == null) "HTTP/1.1 200 OK\r\n" else
            "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes $from-$to/${data.size}\r\n"
        out.write("${head}Content-Length: $length\r\nETag: \"v1\"\r\nConnection: close\r\n\r\n".toByteArray())
        val send = if (length > 1000 && drops.getAndDecrement() > 0) length / 2 else length
        out.write(data, from, send)
        served.addAndGet(send.toLong())
    }

    @After
    fun stop() = server.close()

    private fun download(dest: File) = SegmentedDownload(
        "http://127.0.0.1:${server.localPort}/a.zip", dest,
        chunkBytes = 100_000, maxErrors = 3, backoffMillis = 1
    )

    @Test
    fun downloadsInRanges() {
        val dest = File(folder.root, "a.zip")
        assertTrue(download(dest).run({ false }) { _, _ -> })
        assertArrayEquals(data, dest.readBytes())
        assertFalse(File(dest.path + ".part.state").exists())
    }

    @Test
    fun pauseThenResumeFetchesOnlyTheRest() {
        val dest = File(folder.root, "a.zip")
        var stop = false
        assertFalse(download(dest).run({ stop || served.get() > 300_000 }) { _, _ -> })
        val (saved, total) = SegmentedDownload.savedBytes(dest)!!
        assertEquals(data.size.toLong(), total)
        served.set(0)
        assertTrue(download(dest).run({ false }) { _, _ -> })
        assertArrayEquals(data, dest.readBytes())
        assertTrue("fetched ${served.get()} with $saved saved", served.get() <= total - saved + 1)
    }

    @Test
    fun survivesDroppedConnections() {
        drops.set(6)
        val dest = File(folder.root, "a.zip")
        assertTrue(download(dest).run({ false }) { _, _ -> })
        assertArrayEquals(data, dest.readBytes())
    }

    @Test
    fun serverWithoutRanges() {
        ranges = false
        val dest = File(folder.root, "a.zip")
        assertTrue(download(dest).run({ false }) { _, _ -> })
        assertArrayEquals(data, dest.readBytes())
    }

    @Test(expected = IOException::class)
    fun missingFileFails() {
        status = 404
        download(File(folder.root, "a.zip")).run({ false }) { _, _ -> }
    }
}
