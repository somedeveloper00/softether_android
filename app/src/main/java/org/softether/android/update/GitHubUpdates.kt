package org.softether.android.update

import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONException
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
private const val REPOSITORY_API = "https://api.github.com/repos/$REPOSITORY"
private const val PAGE_SIZE = 100
private const val MAX_APK_BYTES = 5_000_000L
internal const val APK_MIME_TYPE = "application/vnd.android.package-archive"
private val tagPattern = Regex("""v(\d+\.\d+\.\d+)-([0-9a-f]{12,64})""")
private val commitPattern = Regex("[0-9a-f]{12,64}")
private val assetHosts = setOf("github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")
private val redirectCodes = setOf(301, 302, 303, 307, 308)

internal data class AppRelease(
    val version: String,
    val asset: ApkAsset,
    val changelog: String?,
)

internal data class ApkAsset(val name: String, val url: String, val size: Long)

internal class GitHubUpdates(private val context: Context) {
    private val downloadDirectory = File(context.cacheDir, "app-update")

    fun check(): AppRelease? {
        var newestVersion = BuildConfig.VERSION_NAME
        var newestParts = versionParts(newestVersion)
        var newestCommit = ""
        var newestAsset: ApkAsset? = null
        var page = 1
        do {
            val releases = JSONArray(readGitHubPage("releases", page))
            for (index in 0 until releases.length()) {
                val release = releases.getJSONObject(index)
                if (release.getBoolean("draft") || release.getBoolean("prerelease")) continue
                val tag = release.getString("tag_name")
                val (version, commit) = tagPattern.matchEntire(tag)?.destructured ?: continue
                val parts = versionParts(version)
                if (compareVersions(parts, newestParts) <= 0) continue
                val asset = findApk(release, tag, version, commit) ?: continue
                newestVersion = version
                newestParts = parts
                newestCommit = commit
                newestAsset = asset
            }
            page++
        } while (releases.length() == PAGE_SIZE)

        val asset = newestAsset ?: return null
        val changelog = try {
            changelog(BuildConfig.GIT_COMMIT, newestCommit)
        } catch (_: IOException) {
            null
        } catch (_: JSONException) {
            null
        }
        return AppRelease(newestVersion, asset, changelog)
    }

    private fun changelog(installedCommit: String, releaseCommit: String): String? {
        if (!commitPattern.matches(installedCommit)) return null
        val subjects = mutableListOf<String>()
        var page = 1
        do {
            val comparison = JSONObject(readGitHubPage("compare/$installedCommit...$releaseCommit", page))
            val commits = comparison.getJSONArray("commits")
            val total = comparison.getInt("total_commits")
            for (index in 0 until commits.length()) {
                val message = commits.getJSONObject(index).getJSONObject("commit").getString("message")
                subjects += message.lineSequence().first().trim()
            }
            if (subjects.size == total) {
                return subjects.asReversed().filter { it.isNotEmpty() }.joinToString("\n") { "• $it" }
            }
            if (commits.length() == 0 || subjects.size > total) throw IOException("Incomplete changelog")
            page++
        } while (true)
    }

    private fun readGitHubPage(path: String, page: Int): String {
        val uri = URI("$REPOSITORY_API/$path?per_page=$PAGE_SIZE&page=$page")
        return request(uri, setOf("api.github.com"), "application/vnd.github+json") { input ->
            val response = ByteArrayOutputStream()
            input.copyBounded(response, 8_000_000)
            response.toString(Charsets.UTF_8.name())
        }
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

    fun cachedApk(release: AppRelease): File? {
        val apk = File(downloadDirectory, release.asset.name)
        if (!apk.isFile || apk.length() != release.asset.size) return null
        return try {
            verify(apk, release.version)
            apk
        } catch (_: IOException) {
            null
        }
    }

    fun download(release: AppRelease): File {
        cachedApk(release)?.let { return it }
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

    fun saveToDownloads(apk: File): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, apk.name)
            put(MediaStore.Downloads.MIME_TYPE, APK_MIME_TYPE)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val downloads = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val destination = resolver.insert(downloads, values)
            ?: throw IOException("Could not create an APK in Downloads")
        try {
            apk.inputStream().use { input ->
                val output = resolver.openOutputStream(destination)
                    ?: throw IOException("Could not open the APK in Downloads")
                output.use { input.copyTo(it) }
            }
            val publish = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            if (resolver.update(destination, publish, null, null) != 1) {
                throw IOException("Could not publish the APK in Downloads")
            }
            return destination
        } catch (failure: Exception) {
            runCatching { resolver.delete(destination, null, null) }
            throw failure
        }
    }

    fun hasSavedApk(uri: Uri, size: Long): Boolean = try {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize == size } == true
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }

    @Suppress("DEPRECATION") // The flags overloads are available back to the minimum SDK.
    private fun verify(file: File, version: String) {
        val manager = context.packageManager
        val installed = manager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        // Some Android builds collect archive certificates only when GET_SIGNATURES is also set.
        val archiveFlags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
        val downloaded = manager.getPackageArchiveInfo(file.path, archiveFlags)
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

private fun versionParts(version: String) = version.split('.').map { it.toBigInteger() }

private fun compareVersions(left: List<java.math.BigInteger>, right: List<java.math.BigInteger>): Int {
    for (index in left.indices) {
        val comparison = left[index].compareTo(right[index])
        if (comparison != 0) return comparison
    }
    return 0
}
