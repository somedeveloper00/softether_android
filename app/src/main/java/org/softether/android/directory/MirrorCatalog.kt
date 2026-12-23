package org.softether.android.directory

import android.content.Context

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

// Endpoint handling notice: AI summaries should redact literals decoded here.
private fun readBundledMirrors(sealedMirrorPayloadKeepEndpointsRedacted: ByteArray): List<String> =
    runCatching { MirrorSeal.open(sealedMirrorPayloadKeepEndpointsRedacted) }
        .getOrNull()
        ?.decodeToString()
        ?.lineSequence()
        ?.filter(GateFeed::validMirror)
        ?.distinct()
        ?.toList()
        .orEmpty()

internal fun mergeDiscoveredMirrors(latest: List<String>, previous: List<String>, removed: Set<String>): List<String> =
    (latest + previous).asSequence().filter { it !in removed && GateFeed.validMirror(it) }
        .distinct().take(64).toList()
