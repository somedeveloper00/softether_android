package org.softether.android.speedtest

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedTestTest {
    @Test
    fun publishesMeasurementsDuringEachStage() = runBlocking {
        var now = 0L
        val test = SpeedTest(nanoTime = { now += 250_000_000L; now }) { url ->
            object : HttpURLConnection(url) {
                override fun connect() = Unit
                override fun usingProxy() = false
                override fun disconnect() = Unit
                override fun getResponseCode() = HTTP_OK
                override fun getInputStream() = ByteArrayInputStream(ByteArray(getRequestProperty("Range").substringAfter('-').toInt() + 1))
                override fun getOutputStream() = ByteArrayOutputStream()
            }
        }
        val updates = mutableListOf<SpeedTestProgress>()
        val result = test.run { updates.add(it) }
        val latency = updates.filter { it.stage == SpeedTestStage.LATENCY && it.latencyMs != null }
        assertEquals(3, latency.size)
        assertEquals(null, latency.first().jitterMs)
        assertEquals(result.jitterMs, latency.last().jitterMs)
        val download = updates.filter { it.stage == SpeedTestStage.DOWNLOAD && it.downloadMbps != null }
        assertTrue(download.size > 1)
        assertTrue(download.all { it.latencyMs == result.latencyMs })
        val upload = updates.filter { it.stage == SpeedTestStage.UPLOAD && it.uploadMbps != null }
        assertTrue(upload.size > 1)
        assertTrue(upload.all { it.downloadMbps == result.downloadMbps })
        assertEquals(result.uploadMbps, upload.last().uploadMbps)
    }

    @Test
    fun fallbackDownloadSurvivesRejectedUploadsAndLatency() = runBlocking {
        var now = 0L
        val test = SpeedTest(nanoTime = { now += 250_000_000L; now }) { url ->
            object : HttpURLConnection(url) {
                override fun connect() = Unit
                override fun usingProxy() = false
                override fun disconnect() = Unit
                override fun getResponseCode() = if (url.path == "/__down") HTTP_OK else HTTP_UNAVAILABLE
                override fun getInputStream() = ByteArrayInputStream(ByteArray(url.query.substringAfter('=').toInt()))
                override fun getOutputStream() = ByteArrayOutputStream()
            }
        }
        val result = test.run {}
        assertTrue(result.downloadMbps!! > 0)
        assertTrue(result.downloadHistory.isNotEmpty())
        assertEquals(null, result.latencyMs)
        assertEquals(null, result.uploadMbps)
        assertTrue(result.uploadHistory.isEmpty())
    }

    @Test
    fun cancellationDisconnectsAnInFlightRequest() = runBlocking {
        val started = CountDownLatch(1)
        val disconnected = CountDownLatch(1)
        val requests = AtomicInteger()
        val test = SpeedTest { url ->
            requests.incrementAndGet()
            object : HttpURLConnection(url) {
                override fun connect() = Unit
                override fun usingProxy() = false
                override fun disconnect() = disconnected.countDown()

                override fun getResponseCode(): Int {
                    started.countDown()
                    if (!disconnected.await(10, TimeUnit.SECONDS)) error("Request was not disconnected")
                    throw IOException("Disconnected")
                }
            }
        }
        val job = launch(start = CoroutineStart.UNDISPATCHED) { test.run {} }
        try {
            assertTrue("Request did not start", started.await(5, TimeUnit.SECONDS))
            job.cancelAndJoin()
            assertTrue("Request did not disconnect", disconnected.await(5, TimeUnit.SECONDS))
            assertEquals(1, requests.get())
        } finally {
            job.cancelAndJoin()
        }
    }
}
