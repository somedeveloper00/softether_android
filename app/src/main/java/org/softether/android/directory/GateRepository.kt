package org.softether.android.directory

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import java.io.IOException
import java.io.UncheckedIOException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI
import java.net.UnknownHostException

@Entity
internal data class ListSource(
    @PrimaryKey val id: Int = 0,
    val source: String,
    val fetchedAt: Long,
)

@Dao
internal interface RelayDao {
    @Query("SELECT * FROM Relay") suspend fun list(): List<Relay>
    @Query("SELECT * FROM ListSource WHERE id = 0") suspend fun source(): ListSource?
    @Query("DELETE FROM Relay") suspend fun clear()
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insert(relays: List<Relay>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun setSource(source: ListSource)
}

@Database(entities = [Relay::class, ListSource::class], version = 2, exportSchema = false)
internal abstract class RelayDatabase : RoomDatabase() {
    abstract fun relays(): RelayDao
}

private val addCountryCode = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE Relay ADD COLUMN countryCode TEXT")
    }
}

internal data class DirectorySnapshot(val relays: List<Relay>, val source: ListSource)

internal class GateRepository(private val context: Context) {
    private val database = Room.databaseBuilder(context, RelayDatabase::class.java, "vpngate.db")
        .addMigrations(addCountryCode).build()
    private val dao = database.relays()
    private val catalog = MirrorCatalog(context)
    fun isBuiltInMirror(url: String) = catalog.isBuiltIn(url)

    suspend fun cached(): DirectorySnapshot? = database.withTransaction {
        dao.source()?.let { DirectorySnapshot(dao.list(), it) }
    }

    suspend fun refresh(): DirectorySnapshot = withContext(Dispatchers.IO) {
        val snapshot = coroutineScope {
            val windows = async { WindowsRelayDirectory.fetch() }
            val discovered = async { readPrimaryMirrorList()?.let(catalog::saveDiscovered) }
            val primary = readDirectory("https://www.vpngate.net/en/")
            discovered.await()
            val nativeRows = windows.await()
            val table = primary ?: if (nativeRows.isEmpty()) firstBackupResult(::readDirectory) else null
            if (nativeRows.isEmpty()) table else {
                val byIp = nativeRows.groupBy { it.ip }
                val merged = table?.relays.orEmpty().map { relay ->
                    val port = WindowsRelayDirectory.udpPort(relay.ip, relay.host, byIp[relay.ip].orEmpty())
                    if (port == null) relay else relay.copy(udp = true, udpPort = port)
                }
                DirectorySnapshot((merged + nativeRows).distinctBy { it.ip }, table?.source
                    ?: ListSource(source = "VPN Gate", fetchedAt = System.currentTimeMillis()))
            }
        }
            ?: error("Could not refresh VPN Gate.")
        database.withTransaction {
            dao.clear()
            dao.insert(snapshot.relays)
            dao.setSource(snapshot.source)
        }
        snapshot
    }

    private fun readPrimaryMirrorList(): List<String>? = sequenceOf("en", "ja", "cn")
        .firstNotNullOfOrNull { locale -> readMirrorList("https://www.vpngate.net/$locale/") }

    private fun readMirrorList(site: String): List<String>? = fetch(URI(site).resolve("sites.aspx").toString())
        ?.let { html -> GateFeed.mirrorUrls(html, ::resolveMirrorHost) }
        ?.takeIf { it.isNotEmpty() }

    private suspend fun <T : Any> firstBackupResult(read: (String) -> T?): T? {
        val fallbackUrls = catalog.fallbackUrls().toMutableList()
        try {
            for (batch in fallbackUrls.chunked(6)) {
                val result = coroutineScope {
                    val remaining = batch.map { url -> async { read(url) } }.toMutableList()
                    try {
                        while (remaining.isNotEmpty()) {
                            val (request, value) = select<Pair<Deferred<T?>, T?>> {
                                for (attempt in remaining) attempt.onAwait { attempt to it }
                            }
                            if (value != null) return@coroutineScope value
                            remaining.remove(request)
                        }
                        null
                    } finally {
                        remaining.forEach { it.cancel() }
                    }
                }
                if (result != null) return result
            }
            return null
        } finally {
            fallbackUrls.clear()
        }
    }

    private fun resolveMirrorHost(host: String): List<String> = try {
        InetAddress.getAllByName(host).filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }
    } catch (_: UnknownHostException) {
        emptyList()
    }

    private fun readDirectory(site: String): DirectorySnapshot? {
        val uri = URI(site)
        val html = fetch(site)?.let(GateFeed::html).orEmpty()
        // Mirrors often expose the public relay table without the CSV route.
        val csv = if (uri.host == "www.vpngate.net" || html.isEmpty()) {
            fetch(uri.resolve("/api/iphone/").toString())?.let(GateFeed::csv).orEmpty()
        } else {
            emptyList()
        }
        val measurements = csv.associateBy { it.ip }
        val relays = (html.map { row ->
            val stats = measurements[row.ip]
            row.copy(score = stats?.score ?: row.score, ping = stats?.ping ?: row.ping,
                speed = stats?.speed ?: row.speed, sessions = stats?.sessions ?: row.sessions,
                udpPort = row.udpPort ?: stats?.udpPort, udp = row.udp || stats?.udp == true,
                countryCode = row.countryCode ?: stats?.countryCode)
        } + csv.filter { it.tcp != null || it.udp }).distinctBy { it.ip }

        if (relays.isEmpty()) return null
        return DirectorySnapshot(relays, ListSource(source = site, fetchedAt = System.currentTimeMillis()))
    }

    private fun fetch(url: String, timeout: Int = 3_500): String? {
        return try {
            val response = Jsoup.connect(url)
                .userAgent("SoftEtherGate Android")
                .followRedirects(false)
                .ignoreContentType(true)
                .timeout(timeout)
                .maxBodySize(16 * 1024 * 1024)
                .execute()
            if (response.statusCode() == HttpURLConnection.HTTP_OK) response.body() else null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            null
        } catch (_: UncheckedIOException) {
            null
        }
    }
}
