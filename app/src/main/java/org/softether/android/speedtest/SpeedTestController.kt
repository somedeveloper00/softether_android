package org.softether.android.speedtest

import android.net.ConnectivityManager
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.softether.android.R
import org.softether.android.TunnelPhase
import org.softether.android.VpnEngine
import org.softether.android.findVpnNetwork

internal sealed interface SpeedTestStatus {
    data object Ready : SpeedTestStatus
    data class Running(val progress: SpeedTestProgress) : SpeedTestStatus
    data class Finished(val result: SpeedTestProgress) : SpeedTestStatus
    data class Message(val label: Int) : SpeedTestStatus
}

internal class SpeedTestController(
    private val networks: ConnectivityManager,
    private val scope: CoroutineScope,
) {
    private val mutableStatus = MutableStateFlow<SpeedTestStatus>(SpeedTestStatus.Ready)
    val status = mutableStatus.asStateFlow()
    private var job: Job? = null

    fun start() {
        if (job?.isActive == true) return
        val session = VpnEngine.state.value
        val network = if (session.active && session.phase == TunnelPhase.CONNECTED) {
            networks.findVpnNetwork()
        } else null
        if (network == null) {
            mutableStatus.value = SpeedTestStatus.Message(R.string.speed_test_no_tunnel)
            return
        }

        mutableStatus.value = SpeedTestStatus.Running(SpeedTestProgress())
        job = scope.launch {
            mutableStatus.value = try {
                SpeedTestStatus.Finished(SpeedTest(network).run { progress ->
                    launch {
                        if (mutableStatus.value is SpeedTestStatus.Running) {
                            mutableStatus.value = SpeedTestStatus.Running(progress)
                        }
                    }
                })
            } catch (_: TimeoutCancellationException) {
                SpeedTestStatus.Message(R.string.speed_test_timeout)
            } catch (_: SocketTimeoutException) {
                SpeedTestStatus.Message(R.string.speed_test_timeout)
            } catch (_: IOException) {
                SpeedTestStatus.Message(R.string.speed_test_failed)
            }
        }
    }

    fun cancel() {
        close()
        mutableStatus.value = SpeedTestStatus.Message(R.string.speed_test_cancelled)
    }

    fun close() {
        job?.cancel()
    }
}
