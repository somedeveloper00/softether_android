package org.softether.android.directory

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal enum class MirrorOrigin { CUSTOM, DISCOVERED, BUILT_IN }

internal data class BackupMirror(val url: String, val origin: MirrorOrigin)

internal class MirrorCatalog(context: Context) {
    private val prefs = context.getSharedPreferences("directory", Context.MODE_PRIVATE)
    private val builtIn = readBundledMirrors(context.assets.open("directory.dat").use { it.readBytes() })
    private val state = MutableStateFlow(readMirrors())
    val mirrors = state.asStateFlow()

    fun isBuiltIn(url: String): Boolean = url in builtIn

    @Synchronized
    fun add(input: String): Boolean {
        val mirror = GateFeed.customMirror(input) ?: return false
        if (mirror in builtIn) return true
        val custom = (listOf(mirror) + read("customMirrors")).distinct()
        prefs.edit()
            .putString("customMirrors", custom.joinToString("\n"))
            .putString("removedMirrors", (read("removedMirrors") - mirror).joinToString("\n"))
            .apply()
        state.value = readMirrors()
        return true
    }

    @Synchronized
    fun remove(mirror: BackupMirror) {
        if (mirror.url in builtIn || mirror !in state.value) return
        val removed = (read("removedMirrors") + mirror.url).distinct()
        prefs.edit()
            .putString("customMirrors", (read("customMirrors") - mirror.url).joinToString("\n"))
            .putString("mirrors", (read("mirrors") - mirror.url).joinToString("\n"))
            .putString("removedMirrors", removed.joinToString("\n"))
            .apply()
        state.value = readMirrors()
    }

    @Synchronized
    fun saveDiscovered(latest: List<String>) {
        if (latest.isEmpty()) return
        val removed = read("removedMirrors").toSet()
        val saved = mergeDiscoveredMirrors(latest, read("mirrors"), removed)
        prefs.edit()
            .putString("latestMirrors", latest.filter { it !in removed }.joinToString("\n"))
            .putString("mirrors", saved.joinToString("\n"))
            .apply()
        state.value = readMirrors()
    }

    @Synchronized
    fun fallbackUrls(): List<String> {
        val saved = read("mirrors")
        val latest = read("latestMirrors").ifEmpty { saved.take(6) }
        val removed = read("removedMirrors").toSet()
        return (read("customMirrors") + latest + builtIn + saved)
            .filter { it in builtIn || it !in removed }.distinct()
    }

    private fun read(key: String): List<String> =
        prefs.getString(key, "").orEmpty().lineSequence().filter(GateFeed::validMirror).toList()

    private fun readMirrors(): List<BackupMirror> {
        val removed = read("removedMirrors").toSet()
        val saved = read("mirrors").filter { it !in removed && it !in builtIn }
        val custom = read("customMirrors").filter { it !in removed && it !in builtIn }
        // Promote bundled sites that were published in the most recent snapshot.
        val builtInOrder = (read("latestMirrors").filter { it in builtIn } + builtIn).distinct()
        return custom.map { BackupMirror(it, MirrorOrigin.CUSTOM) } +
            saved.filter { it !in custom }.map { BackupMirror(it, MirrorOrigin.DISCOVERED) } +
            builtInOrder.map { BackupMirror(it, MirrorOrigin.BUILT_IN) }
    }
}

private fun readBundledMirrors(payload: ByteArray): List<String> {
    val key = Base64.getDecoder().decode("vx/NXudrWZAFwTS677x6o7gvdVRO4dUZkaC2n9TW128=")
    val nonceSize = 12
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, payload, 0, nonceSize))
    return cipher.doFinal(payload, nonceSize, payload.size - nonceSize).decodeToString()
        .lineSequence().filter(GateFeed::validMirror).distinct().toList()
}

internal fun mergeDiscoveredMirrors(latest: List<String>, previous: List<String>, removed: Set<String>): List<String> =
    (latest + previous).asSequence().filter { it !in removed && GateFeed.validMirror(it) }
        .distinct().take(64).toList()
