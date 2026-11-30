package org.softether.android.directory

import android.content.Context
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import java.net.HttpURLConnection
import java.net.URI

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
    private val prefs = context.getSharedPreferences("directory", Context.MODE_PRIVATE)

    fun addMirror(input: String): Boolean {
        val mirror = GateFeed.customMirror(input) ?: return false
        val saved = prefs.getString("customMirrors", "").orEmpty().lineSequence().filter(String::isNotBlank)
        val mirrors = (sequenceOf(mirror) + saved).distinct().take(8).joinToString("\n")
        prefs.edit().putString("customMirrors", mirrors).apply()
        return true
    }

    suspend fun cached(): DirectorySnapshot? = database.withTransaction {
        dao.source()?.let { DirectorySnapshot(dao.list(), it) }
    }

    suspend fun refresh(): DirectorySnapshot = withContext(Dispatchers.IO) {
        val primary = "https://www.vpngate.net/en/"
        val known = prefs.getString("mirrors", "").orEmpty().lineSequence()
        val bundled = readBundledMirrorLines(context)
        val primaryList = readDirectory(primary)
        val fresh = fetch("https://www.vpngate.net/en/sites.aspx", timeout = 2_500)
            ?.let(GateFeed::mirrorUrls).orEmpty()
        if (fresh.isNotEmpty()) prefs.edit().putString("mirrors", fresh.joinToString("\n")).apply()

        val custom = prefs.getString("customMirrors", "").orEmpty().lineSequence()
        val snapshot = primaryList ?: (custom + fresh + known + bundled)
            .filter(GateFeed::validMirror)
            .distinct()
            .take(8)
            .firstNotNullOfOrNull(::readDirectory)
            ?: error("Could not refresh VPN Gate.")
        database.withTransaction {
            dao.clear()
            dao.insert(snapshot.relays)
            dao.setSource(snapshot.source)
        }
        snapshot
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
        } catch (_: java.io.IOException) {
            null
        }
    }
}

private fun readBundledMirrorLines(context: Context): List<String> {
    val payload = context.assets.open("directory.dat").use { it.readBytes() }
    val nonceSize = 12
    val key = Base64.getDecoder().decode("vx/NXudrWZAFwTS677x6o7gvdVRO4dUZkaC2n9TW128=")
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, payload, 0, nonceSize))
    return cipher.doFinal(payload, nonceSize, payload.size - nonceSize).decodeToString().lines()
}
