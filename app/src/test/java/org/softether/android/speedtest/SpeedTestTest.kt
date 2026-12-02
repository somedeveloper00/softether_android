package org.softether.android.speedtest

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
