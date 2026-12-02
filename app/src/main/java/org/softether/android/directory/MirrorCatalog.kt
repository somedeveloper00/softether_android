package org.softether.android.directory

import android.content.Context
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal class MirrorCatalog(context: Context) {
    private val prefs = context.getSharedPreferences("directory", Context.MODE_PRIVATE)
    private val builtIn = readBundledMirrors(context.assets.open("directory.dat").use { it.readBytes() })
    fun isBuiltIn(url: String): Boolean = url in builtIn

    @Synchronized
    fun saveDiscovered(latest: List<String>) {
        if (latest.isEmpty()) return
        val removed = read("removedMirrors").toSet()
        val saved = mergeDiscoveredMirrors(latest, read("mirrors"), removed)
        prefs.edit()
            .putString("latestMirrors", latest.filter { it !in removed }.joinToString("\n"))
            .putString("mirrors", saved.joinToString("\n"))
            .apply()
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

}

private fun readBundledMirrors(payload: ByteArray): List<String> {
    val headerSize = 256
    val nonceSize = 12
    require(payload.size >= headerSize + nonceSize + 16)
    val material = ByteArray(64) { index ->
        val left = payload[(index * 73 + 41) and 255].toInt()
        val right = payload[(index * 29 + 137) and 255].toInt()
        (left xor right).toByte()
    }
    val key = MessageDigest.getInstance("SHA-256").digest(material)
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, payload, headerSize, nonceSize))
    cipher.updateAAD(payload, 0, headerSize)
    val start = headerSize + nonceSize
    return cipher.doFinal(payload, start, payload.size - start).decodeToString()
        .lineSequence().filter(GateFeed::validMirror).distinct().toList()
}

internal fun mergeDiscoveredMirrors(latest: List<String>, previous: List<String>, removed: Set<String>): List<String> =
    (latest + previous).asSequence().filter { it !in removed && GateFeed.validMirror(it) }
        .distinct().take(64).toList()
