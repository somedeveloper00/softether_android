package org.softether.android

import android.os.Debug
import android.os.Process
import java.io.File
import kotlin.system.exitProcess

/** Stops release processes when a debugger or ptrace tracer is detected. */
internal object ReleaseAnalysisGuard {
    fun check() {
        if (BuildConfig.DEBUG || !isDebuggerAttached()) return
        Process.killProcess(Process.myPid())
        exitProcess(0)
    }

    private fun isDebuggerAttached(): Boolean =
        Debug.isDebuggerConnected() || Debug.waitingForDebugger() || tracerPidIsNonZero()

    private fun tracerPidIsNonZero(): Boolean = runCatching {
        File("/proc/self/status").useLines { lines ->
            lines.firstOrNull { it.startsWith("TracerPid:") }
                ?.substringAfter(':')
                ?.trim()
                ?.toIntOrNull()
                ?.let { it != 0 }
                ?: false
        }
    }.getOrDefault(false)
}
