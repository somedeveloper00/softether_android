package org.softether.android.speedtest

import android.net.Network
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout

internal enum class SpeedTestStage { LATENCY, DOWNLOAD, UPLOAD }

internal data class SpeedTestResult(
    val latencyMs: Double,
    val jitterMs: Double,
    val downloadMbps: Double,
    val uploadMbps: Double,
)

internal class SpeedTest(private val openConnection: (URL) -> HttpURLConnection) {
    constructor(network: Network) : this({ url ->
        network.openConnection(url, Proxy.NO_PROXY) as HttpURLConnection
    })

    companion object {
        // Rounded up from the sum of the maximum download and upload payloads.
        const val MAX_PAYLOAD_MB = 57
        private const val ENDPOINT = "https://speed.cloudflare.com"
        private const val BUFFER_SIZE = 32_768
        private val downloadSizes = intArrayOf(100_000, 500_000, 2_500_000, 12_500_000, 25_000_000)
        private val uploadSizes = intArrayOf(100_000, 500_000, 2_500_000, 12_500_000)
    }

    suspend fun run(onStage: (SpeedTestStage) -> Unit): SpeedTestResult = withTimeout(60_000) {
        onStage(SpeedTestStage.LATENCY)
        // Warm up DNS and TLS before sampling idle HTTP round trips.
        request(SpeedTestStage.LATENCY, 0)
        val samples = List(8) { request(SpeedTestStage.LATENCY, 0) / 1_000_000.0 }
        val sorted = samples.sorted()
        val latency = (sorted[3] + sorted[4]) / 2
        val jitter = samples.zipWithNext { first, second -> abs(second - first) }.average()

        onStage(SpeedTestStage.DOWNLOAD)
        val download = throughput(SpeedTestStage.DOWNLOAD, downloadSizes)
        onStage(SpeedTestStage.UPLOAD)
        val upload = throughput(SpeedTestStage.UPLOAD, uploadSizes)
        SpeedTestResult(latency, jitter, download, upload)
    }

    private suspend fun throughput(stage: SpeedTestStage, sizes: IntArray): Double {
        for (bytes in sizes) {
            val elapsedNanos = request(stage, bytes)
            // Stop ramping once a sample is long enough to measure a sustained rate.
            if (elapsedNanos >= 1_000_000_000L || bytes == sizes.last()) {
                return bytes * 8_000.0 / elapsedNanos
            }
        }
        error("A throughput test requires at least one sample size.")
    }

    private suspend fun request(stage: SpeedTestStage, bytes: Int): Long =
        suspendCancellableCoroutine { continuation ->
            val upload = stage == SpeedTestStage.UPLOAD
            val path = if (upload) "__up" else "__down"
            val connection = try {
                openConnection(URL("$ENDPOINT/$path?bytes=$bytes"))
            } catch (failure: IOException) {
                continuation.resumeWithException(failure)
                return@suspendCancellableCoroutine
            }
            continuation.invokeOnCancellation {
                Dispatchers.IO.dispatch(EmptyCoroutineContext, Runnable { connection.disconnect() })
            }
            Dispatchers.IO.dispatch(continuation.context, Runnable {
                val elapsedNanos = try {
                    if (!continuation.isActive) return@Runnable
                    connection.connectTimeout = 8_000
                    connection.readTimeout = 8_000
                    connection.instanceFollowRedirects = false
                    connection.useCaches = false
                    connection.setRequestProperty("Accept-Encoding", "identity")
                    val buffer = ByteArray(BUFFER_SIZE)
                    if (upload) {
                        Random.nextBytes(buffer)
                        connection.requestMethod = "POST"
                        connection.doOutput = true
                        connection.setFixedLengthStreamingMode(bytes)
                        connection.setRequestProperty("Content-Type", "application/octet-stream")
                    }

                    val started = System.nanoTime()
                    if (upload) {
                        connection.outputStream.use { output ->
                            var remaining = bytes
                            while (remaining > 0 && continuation.isActive) {
                                val count = minOf(remaining, buffer.size)
                                output.write(buffer, 0, count)
                                remaining -= count
                            }
                        }
                    }
                    if (!continuation.isActive) return@Runnable
                    if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                        throw IOException("Unexpected speed test response: ${connection.responseCode}")
                    }
                    if (!upload) {
                        connection.inputStream.use { input ->
                            var received = 0
                            while (continuation.isActive) {
                                val count = input.read(buffer)
                                if (count == -1) break
                                received += count
                                if (received > bytes) break
                            }
                            if (received != bytes) throw IOException("Unexpected speed test payload length")
                        }
                    }
                    (System.nanoTime() - started).coerceAtLeast(1)
                } catch (failure: Exception) {
                    continuation.resumeWithException(failure)
                    return@Runnable
                } finally {
                    connection.disconnect()
                }
                continuation.resume(elapsedNanos)
            })
        }
}
