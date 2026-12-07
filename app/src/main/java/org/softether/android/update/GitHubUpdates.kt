package org.softether.android.update

import android.content.Context
import android.content.pm.PackageManager
import org.json.JSONArray
import org.json.JSONObject
import org.softether.android.BuildConfig
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import javax.net.ssl.HttpsURLConnection

private const val REPOSITORY = "somedeveloper00/softether_android"
private const val RELEASES = "https://api.github.com/repos/$REPOSITORY/releases?per_page=100"
private const val MAX_APK_BYTES = 5_000_000L
private val tagPattern = Regex("""v(\d+\.\d+\.\d+)(?:-([0-9a-f]{12,64}))?""")
private val assetHosts = setOf("github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")
private val redirectCodes = setOf(301, 302, 303, 307, 308)

internal data class ReleaseNotes(val version: String, val text: String)

internal data class AppRelease(
    val version: String,
    val asset: ApkAsset,
    val changelog: List<ReleaseNotes>,
)

internal data class ApkAsset(val name: String, val url: String, val size: Long)

private data class PublishedRelease(val version: String, val notes: String, val asset: ApkAsset?)

internal class GitHubUpdates(private val context: Context) {
    private val downloadDirectory = File(context.cacheDir, "app-update")
    fun check(): AppRelease? {
        val installed = versionParts(BuildConfig.VERSION_NAME)
        val newer = mutableListOf<PublishedRelease>()
        var page = 1
        do {
            val releases = request(URI("$RELEASES&page=$page"), setOf("api.github.com"), "application/vnd.github+json") { input ->
                val response = ByteArrayOutputStream()
                input.copyBounded(response, 8_000_000)
                JSONArray(response.toString(Charsets.UTF_8.name()))
            }
            for (index in 0 until releases.length()) {
                val release = releases.getJSONObject(index)
                if (release.getBoolean("draft") || release.getBoolean("prerelease")) continue
                val tag = release.getString("tag_name")
                val (version, commit) = tagPattern.matchEntire(tag)?.destructured ?: continue
                if (compareVersions(versionParts(version), installed) <= 0) continue
                val asset = if (commit.isEmpty()) null else findApk(release, tag, version, commit)
                val notes = if (release.isNull("body")) "" else plainReleaseNotes(release.getString("body"))
                newer += PublishedRelease(version, notes, asset)
            }
            page++
        } while (releases.length() == 100)

        val ordered = newer.sortedWith { left, right ->
            compareVersions(versionParts(right.version), versionParts(left.version))
        }
        val latest = ordered.firstOrNull { it.asset != null } ?: return null
        val changelog = ordered
            .dropWhile { it.version != latest.version }
            .groupBy { it.version }
            .map { (version, entries) ->
                ReleaseNotes(version, entries.firstOrNull { it.notes.isNotBlank() }?.notes.orEmpty())
            }
        return AppRelease(latest.version, checkNotNull(latest.asset), changelog)
    }

    private fun findApk(release: JSONObject, tag: String, version: String, commit: String): ApkAsset? {
        val name = "SoftEther-VPN-Gate-$version-${commit.take(12)}-arm64-release.apk"
        val url = "https://github.com/$REPOSITORY/releases/download/$tag/$name"
        val assets = release.getJSONArray("assets")
        for (index in 0 until assets.length()) {
            val asset = assets.getJSONObject(index)
            val size = asset.optLong("size")
            if (asset.optString("name") == name && asset.optString("state") == "uploaded" &&
                asset.optString("browser_download_url") == url && size in 1 until MAX_APK_BYTES
            ) return ApkAsset(name, url, size)
        }
        return null
    }

    fun download(release: AppRelease): File {
        val (name, url, size) = release.asset
        val apk = File(downloadDirectory, name)
        downloadDirectory.mkdirs()
        val temporary = File.createTempFile("update-", ".apk", context.cacheDir)
        try {
            request(URI(url), assetHosts, "application/octet-stream") { input ->
                temporary.outputStream().buffered().use { output ->
                    if (input.copyBounded(output, size) != size) throw IOException("Incomplete APK")
                }
            }
            verify(temporary, release.version)
            if (!temporary.renameTo(apk)) throw IOException("Could not save verified APK")
            return apk
        } finally {
            temporary.delete()
        }
    }

    @Suppress("DEPRECATION") // The flags overloads are available back to the minimum SDK.
    private fun verify(file: File, version: String) {
        val manager = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val installed = manager.getPackageInfo(context.packageName, flags)
        val downloaded = manager.getPackageArchiveInfo(file.path, flags)
            ?: throw IOException("Invalid APK")
        val installedSigners = installed.signingInfo?.apkContentsSigners?.toSet().orEmpty()
        val downloadedSigners = downloaded.signingInfo?.apkContentsSigners?.toSet().orEmpty()
        if (downloaded.packageName != context.packageName || downloaded.versionName != version ||
            downloaded.longVersionCode <= installed.longVersionCode ||
            installedSigners.isEmpty() || downloadedSigners != installedSigners
        ) throw IOException("APK does not match the installed app")
    }

    private fun <T> request(uri: URI, hosts: Set<String>, accept: String, read: (InputStream) -> T): T {
        var target = uri
        repeat(5) {
            if (target.scheme != "https" || target.host !in hosts ||
                target.userInfo != null || target.port != -1
            ) throw IOException("Unexpected download URL")
            val connection = target.toURL().openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 10_000
                connection.readTimeout = 15_000
                connection.setRequestProperty("Accept", accept)
                connection.setRequestProperty("User-Agent", "SoftEther-VPN-Gate-Android")
                val status = connection.responseCode
                if (status == 200) return connection.inputStream.use(read)
                if (status !in redirectCodes) throw IOException("GitHub returned HTTP $status")
                val location = connection.getHeaderField("Location") ?: throw IOException("Missing redirect URL")
                target = target.resolve(location)
            } finally {
                connection.disconnect()
            }
        }
        throw IOException("Too many redirects")
    }

    private fun InputStream.copyBounded(output: OutputStream, limit: Long): Long {
        val buffer = ByteArray(32 * 1024)
        var total = 0L
        while (true) {
            val count = read(buffer)
            if (count < 0) return total
            total += count
            if (total > limit) throw IOException("GitHub response exceeded the expected size")
            output.write(buffer, 0, count)
        }
    }
}

private val compareLink = Regex("""\[Compare with v[^]]+]\(https://github\.com/[^)]+\)""")
private val commitSuffix = Regex(""" \([a-f0-9]{7,64}\)$""")

private fun plainReleaseNotes(body: String): String = body.lineSequence()
    .map { it.trim() }
    .filterNot { it.equals("## Changelog", ignoreCase = true) || compareLink.matches(it) }
    .joinToString("\n") { line ->
        line.replace(commitSuffix, "").replace(Regex("""^[-*] """), "• ")
    }
    .trim()

private fun versionParts(version: String) = version.split('.').map { it.toBigInteger() }

private fun compareVersions(left: List<java.math.BigInteger>, right: List<java.math.BigInteger>): Int {
    for (index in left.indices) {
        val comparison = left[index].compareTo(right[index])
        if (comparison != 0) return comparison
    }
    return 0
}
