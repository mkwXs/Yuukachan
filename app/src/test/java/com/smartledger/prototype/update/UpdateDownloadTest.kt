package com.smartledger.prototype.update

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.MessageDigest
import java.time.Instant
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.measureTimeMillis

class UpdateDownloadTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val bytes = ByteArray(3 * 1024 * 1024 + 17) { (it xor (it ushr 8)).toByte() }
    private val rangeHeader = Regex("bytes=([0-9]+)-([0-9]+)")

    @Test
    fun interruptedParallelReadsCancelPromptlyAndResumeWithoutRefetchingSavedBytes() = withServer { server ->
        val stall = AtomicBoolean(true)
        val requests = Collections.synchronizedList(mutableListOf<LongRange>())
        val concurrent = CountDownLatch(6)
        server.respondWith { request ->
            val range = requestRange(request)!!
            requests += range
            val response = response(range)
            if (range != 0L..0L && stall.get()) {
                concurrent.countDown()
                check(concurrent.await(8, TimeUnit.SECONDS))
                response.throttleBody(32L * 1024, 4, TimeUnit.SECONDS)
            } else {
                response
            }
        }

        val update = info(server)
        val directory = folder.newFolder()
        val previousBytes = 16 * 1024
        directory.resolve("${update.versionCode}-${update.sha256}.0.part").writeBytes(bytes.copyOf(previousBytes))
        val progress = MutableStateFlow(0L)
        val first = launch { downloader(directory).download(update) { progress.value = it } }
        withTimeout(10_000) { progress.first { it >= previousBytes + 6 * 32 * 1024 } }
        val elapsed = measureTimeMillis { withTimeout(2_500) { first.cancelAndJoin() } }
        assertTrue("Cancelled after ${elapsed}ms", elapsed < 2_500)
        println("Cancelled six blocked download connections after ${elapsed}ms")
        val saved = directory.listFiles().orEmpty().filter { it.name.endsWith(".part") }.sumOf { it.length() }
        assertEquals(previousBytes + 6L * 32 * 1024, saved)

        val firstRequestCount = requests.size
        stall.set(false)
        val result = withTimeout(10_000) { downloader(directory).download(update) {} }
        assertArrayEquals(bytes, result.readBytes())
        val resumed = requests.drop(firstRequestCount).filter { it != 0L..0L }.sortedBy { it.first }
        assertEquals(updateDownloadRanges(bytes.size.toLong()).mapIndexed { index, range ->
            (range.first + 32 * 1024 + if (index == 0) previousBytes else 0)..range.last
        }, resumed)
        assertEquals(listOf(result), directory.listFiles()?.toList())
    }

    @Test
    fun serverIgnoringRangesUsesOneCompleteResponse() = withServer { server ->
        val requests = Collections.synchronizedList(mutableListOf<String?>())
        server.respondWith { request ->
            requests += request.getHeader("Range")
            response(null)
        }
        val result = downloader(folder.newFolder()).download(info(server)) {}
        assertArrayEquals(bytes, result.readBytes())
        assertEquals(listOf("bytes=0-${bytes.lastIndex}"), requests)
    }

    @Test
    fun fastRangeServerKeepsOneConnection() = withServer { server ->
        server.respondWith { response(requestRange(it)) }
        val result = downloader(folder.newFolder()).download(info(server)) {}
        assertArrayEquals(bytes, result.readBytes())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun slowFirstConnectionSwitchesToRangesAndKeepsThePrefix() = withServer { server ->
        val requests = Collections.synchronizedList(mutableListOf<LongRange>())
        server.respondWith { request ->
            val range = requestRange(request)!!
            requests += range
            val response = response(range)
            if (range == 0L..bytes.lastIndex.toLong()) response.throttleBody(128L * 1024, 2, TimeUnit.SECONDS)
            else response
        }
        val result = withTimeout(10_000) { downloader(folder.newFolder()).download(info(server)) {} }
        assertArrayEquals(bytes, result.readBytes())
        val ranged = requests.filter { it != 0L..0L && it != 0L..bytes.lastIndex.toLong() }
        assertEquals(6, ranged.size)
        assertTrue(ranged.minOf { it.first } >= 256 * 1024)
    }

    @Test
    fun verifiesTransferredBytesAndRemovesCorruptCache() = withServer { server ->
        server.respondWith { response(requestRange(it)) }
        val directory = folder.newFolder()
        val bad = info(server).copy(sha256 = "a".repeat(64))
        val failure = runCatching { downloader(directory).download(bad) {} }.exceptionOrNull() as UpdateException
        assertEquals(UpdateProblem.CHECKSUM, failure.problem)
        assertTrue(directory.listFiles().orEmpty().isEmpty())
    }

    private fun requestRange(request: RecordedRequest): LongRange? =
        rangeHeader.matchEntire(request.getHeader("Range").orEmpty())?.destructured?.let { (start, end) ->
            start.toLong()..end.toLong()
        }

    private fun response(range: LongRange?): MockResponse {
        val start = range?.first?.toInt() ?: 0
        val end = range?.last?.toInt() ?: bytes.lastIndex
        return MockResponse()
            .setResponseCode(if (range == null) 200 else 206)
            .setBody(Buffer().write(bytes, start, end - start + 1))
            .apply { if (range != null) setHeader("Content-Range", "bytes $start-$end/${bytes.size}") }
    }

    private fun MockWebServer.respondWith(handler: (RecordedRequest) -> MockResponse) {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = handler(request)
        }
    }

    private fun info(server: MockWebServer): UpdateInfo {
        val url = server.url("/asset").toUri()
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
        return UpdateInfo("1.2.3", 41, "Yuukachan-1.2.3.apk", bytes.size.toLong(), sha, "", Instant.EPOCH, url, url)
    }

    private fun downloader(directory: java.io.File) =
        UpdateDownload(directory, UpdateHttp(forDownload = true) { it.host == "127.0.0.1" || it.host == "localhost" })

    private fun withServer(block: suspend kotlinx.coroutines.CoroutineScope.(MockWebServer) -> Unit) = runBlocking {
        MockWebServer().use { server ->
            server.start()
            block(server)
        }
    }
}
