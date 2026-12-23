package org.softether.android.directory

import android.content.Context
import java.security.MessageDigest

internal class MirrorCatalog(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("directory", Context.MODE_PRIVATE)
    private val builtInDigests = readBundledMirrorDigests(appContext)

    fun isBuiltIn(url: String): Boolean {
        val encoded = url.toByteArray(Charsets.UTF_8)
        val digest = sha256(encoded)
        return try {
            builtInDigests.any { MessageDigest.isEqual(it, digest) }
        } finally {
            encoded.fill(0)
            digest.fill(0)
        }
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
    }

    @Synchronized
    fun fallbackUrls(): List<String> {
        val saved = read("mirrors")
        val latest = read("latestMirrors").ifEmpty { saved.take(6) }
        val removed = read("removedMirrors").toSet()
        val builtIn = readBundledMirrors(appContext)
        return try {
            (read("customMirrors") + latest + builtIn + saved)
                .filter { it in builtIn || it !in removed }
                .distinct()
        } finally {
            builtIn.clear()
        }
    }

    private fun read(key: String): List<String> =
        prefs.getString(key, "").orEmpty().lineSequence().filter(GateFeed::validMirror).toList()

}

private fun readBundledPlaintext(context: Context): ByteArray? {
    val sealed = runCatching {
        context.assets.open("directory.dat").use { it.readBytes() }
    }.getOrNull() ?: return null
    return try {
        runCatching { MirrorSeal.open(sealed) }.getOrNull()
    } finally {
        sealed.fill(0)
    }
}

private fun readBundledMirrors(context: Context): MutableList<String> {
    val plaintext = readBundledPlaintext(context) ?: return mutableListOf()
    try {
        val mirrors = linkedSetOf<String>()
        forEachValidMirror(plaintext, mirrors::add)
        return mirrors.toMutableList()
    } finally {
        plaintext.fill(0)
    }
}

private fun readBundledMirrorDigests(context: Context): List<ByteArray> {
    val plaintext = readBundledPlaintext(context) ?: return emptyList()
    try {
        val digests = mutableListOf<ByteArray>()
        forEachValidMirror(plaintext) { mirror ->
            val encoded = mirror.toByteArray(Charsets.UTF_8)
            try {
                digests += sha256(encoded)
            } finally {
                encoded.fill(0)
            }
        }
        return digests
    } finally {
        plaintext.fill(0)
    }
}

private fun forEachValidMirror(plaintext: ByteArray, consume: (String) -> Unit) {
    var start = 0
    while (start < plaintext.size) {
        var end = start
        while (end < plaintext.size && plaintext[end] != '\n'.code.toByte()) end++
        val contentEnd = if (end > start && plaintext[end - 1] == '\r'.code.toByte()) end - 1 else end
        if (contentEnd > start) {
            val mirror = String(plaintext, start, contentEnd - start, Charsets.UTF_8)
            if (GateFeed.validMirror(mirror)) consume(mirror)
        }
        start = end + 1
    }
}

private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

internal fun mergeDiscoveredMirrors(latest: List<String>, previous: List<String>, removed: Set<String>): List<String> =
    (latest + previous).asSequence().filter { it !in removed && GateFeed.validMirror(it) }
        .distinct().take(64).toList()
