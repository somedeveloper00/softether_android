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
import kotlinx.coroutines.withTimeoutOrNull

internal enum class SpeedTestStage { LATENCY, DOWNLOAD, UPLOAD }

internal data class SpeedTestProgress(
    val stage: SpeedTestStage = SpeedTestStage.LATENCY,
    val latencyMs: Double? = null,
    val jitterMs: Double? = null,
    val downloadMbps: Double? = null,
    val uploadMbps: Double? = null,
    val downloadHistory: List<Double> = emptyList(),
    val uploadHistory: List<Double> = emptyList(),
)

internal class SpeedTest(
    private val nanoTime: () -> Long = System::nanoTime,
    private val openConnection: (URL) -> HttpURLConnection,
) {
    constructor(network: Network) : this(openConnection = { url ->
        network.openConnection(url, Proxy.NO_PROXY) as HttpURLConnection
    })

    companion object {
        // Both providers may receive a full ramp if the first one fails late.
        const val MAX_PAYLOAD_MB = 20
        private const val FILE = "https://speedtest.milkywan.fr/files/10M.iso"
        private const val POST = "https://speedtest.milkywan.fr/"
        private const val FALLBACK = "https://speed.cloudflare.com"
        private const val BUFFER_SIZE = 16_384
        private val sizes = intArrayOf(65_536, 524_288, 4_194_304)
    }

    suspend fun run(onProgress: (SpeedTestProgress) -> Unit): SpeedTestProgress {
        var progress = SpeedTestProgress()
        onProgress(progress)
        val samples = mutableListOf<Double>()
        withTimeoutOrNull(5_000) {
            repeat(3) {
                try {
                    samples += request(SpeedTestStage.LATENCY, 0, false) / 1_000_000.0
                } catch (_: IOException) {
                    return@withTimeoutOrNull
                }
                val sorted = samples.sorted()
                progress = progress.copy(
                    latencyMs = (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2,
                    jitterMs = samples.zipWithNext { a, b -> abs(a - b) }.takeIf { it.isNotEmpty() }?.average(),
                )
                onProgress(progress)
            }
        }

        for (stage in listOf(SpeedTestStage.DOWNLOAD, SpeedTestStage.UPLOAD)) {
            progress = progress.copy(stage = stage)
            onProgress(progress)
            progress = measure(progress, fallback = false, onProgress)
                ?: measure(progress, fallback = true, onProgress)
                ?: progress
            onProgress(progress)
        }
        return progress
    }

    private suspend fun measure(
        baseline: SpeedTestProgress,
        fallback: Boolean,
        onProgress: (SpeedTestProgress) -> Unit,
    ): SpeedTestProgress? {
        var confirmed: SpeedTestProgress? = null
        var history = emptyList<Double>()
        fun publish(rate: Double): SpeedTestProgress {
            history = (history + rate).takeLast(48)
            val reading = if (baseline.stage == SpeedTestStage.DOWNLOAD) {
                baseline.copy(downloadMbps = rate, downloadHistory = history)
            } else {
                baseline.copy(uploadMbps = rate, uploadHistory = history)
            }
            onProgress(reading)
            return reading
        }
        try {
            withTimeoutOrNull(18_000) {
                for (bytes in sizes) {
                    val elapsed = request(baseline.stage, bytes, fallback) { publish(it) }
                    confirmed = publish(bytes * 8_000.0 / elapsed)
                    if (elapsed >= 1_000_000_000L) break
                }
            }
        } catch (_: IOException) {
            // A completed smaller sample is still usable if the next transfer fails.
        }
        return confirmed
    }

    private suspend fun request(stage: SpeedTestStage, bytes: Int, fallback: Boolean, onRate: ((Double) -> Unit)? = null): Long =
        suspendCancellableCoroutine { continuation ->
            val upload = stage == SpeedTestStage.UPLOAD
            val url = when {
                fallback && upload -> "$FALLBACK/__up"
                fallback -> "$FALLBACK/__down?bytes=$bytes"
                upload -> POST
                else -> FILE
            }
            val connection = try {
                openConnection(URL(url))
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
                    if (stage == SpeedTestStage.LATENCY) connection.requestMethod = "HEAD"
                    if (stage == SpeedTestStage.DOWNLOAD && !fallback) {
                        connection.setRequestProperty("Range", "bytes=0-${bytes - 1}")
                    }
                    if (upload) {
                        Random.nextBytes(buffer)
                        connection.requestMethod = "POST"
                        connection.doOutput = true
                        connection.setFixedLengthStreamingMode(bytes)
                        connection.setRequestProperty("Content-Type", "application/octet-stream")
                    }

                    if (stage != SpeedTestStage.LATENCY) connection.connect()
                    val started = nanoTime()
                    var lastUpdate = started
                    var previousBytes = 0
                    fun report(transferred: Int) {
                        val now = nanoTime()
                        if (now - lastUpdate >= 200_000_000L && continuation.isActive) {
                            onRate?.invoke((transferred - previousBytes) * 8_000.0 / (now - lastUpdate))
                            previousBytes = transferred
                            lastUpdate = now
                        }
                    }
                    if (upload) {
                        connection.outputStream.use { output ->
                            var remaining = bytes
                            while (remaining > 0 && continuation.isActive) {
                                val count = minOf(remaining, buffer.size)
                                output.write(buffer, 0, count)
                                remaining -= count
                                report(bytes - remaining)
                            }
                        }
                    }
                    if (!continuation.isActive) return@Runnable
                    val status = connection.responseCode
                    if (status !in 200..299) throw IOException("Speed test HTTP $status")
                    if (upload && !fallback) {
                        val accepted = connection.getHeaderField("X-Upload-Bytes")
                        if (accepted != null && accepted.toLongOrNull() != bytes.toLong()) {
                            throw IOException("Incomplete test upload")
                        }
                    }
                    if (stage == SpeedTestStage.DOWNLOAD) {
                        if (connection.contentType?.startsWith("text/", ignoreCase = true) == true) {
                            throw IOException("Expected binary test data")
                        }
                        connection.inputStream.use { input ->
                            var received = 0
                            while (received < bytes && continuation.isActive) {
                                val count = input.read(buffer, 0, minOf(buffer.size, bytes - received))
                                if (count == -1) throw IOException("Incomplete test download")
                                received += count
                                report(received)
                            }
                        }
                    }
                    (nanoTime() - started).coerceAtLeast(1)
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
