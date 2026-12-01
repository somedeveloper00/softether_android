package org.softether.android.directory

import androidx.room.Entity
import androidx.room.PrimaryKey
import org.jsoup.Jsoup
import java.net.URI

@Entity
data class Relay(
    @PrimaryKey val ip: String,
    val host: String,
    val country: String,
    val score: Long?,
    val ping: Int?,
    val speed: Long?,
    val sessions: Int?,
    val logging: String,
    val tcp: Int?,
    val udp: Boolean,
    val udpPort: Int? = null,
    val countryCode: String? = null,
)

internal object GateFeed {
    private val ipPattern = Regex("""\b(?:\d{1,3}\.){3}\d{1,3}\b""")
    private val hostPattern = Regex("""[a-z0-9-]+\.opengw\.net""", RegexOption.IGNORE_CASE)
    private val tcpPattern = Regex("""TCP:\s*([\d,]+)""")
    private val udpPattern = Regex("""UDP:\s*(Supported|\d+)""")
    private val pingPattern = Regex("""Ping:\s*(\d+)\s*ms""")
    private val speedPattern = Regex("""([\d,.]+)\s*Mbps""")
    private val sessionPattern = Regex("""([\d,]+)\s+sessions?""")
    private val flagPath = Regex("""/flags/([A-Z]{2})\.png""", RegexOption.IGNORE_CASE)

    fun csv(body: String): List<Relay> {
        val lines = body.trimStart('\uFEFF').lineSequence().filter { it.isNotBlank() }.iterator()
        if (!lines.hasNext() || lines.next().trim() != "*vpn_servers" || !lines.hasNext()) return emptyList()
        val headers = fields(lines.next().removePrefix("#")).mapIndexed { index, name -> name to index }.toMap()
        if (!headers.keys.containsAll(listOf("HostName", "IP", "CountryLong"))) return emptyList()
        val relays = mutableListOf<Relay>()
        for (line in lines) {
            if (line.trim() == "*") return relays
            val values = fields(line)
            if (values.size != headers.size) continue
            fun value(name: String) = values.getOrNull(headers[name] ?: -1).orEmpty().trim()
            val ip = value("IP")
            if (!publicIpv4(ip)) continue
            val udpPort = port(value("SEUdpPort"))
            relays += Relay(ip, value("HostName"), value("CountryLong"), number(value("Score")),
                number(value("Ping"))?.toInt(), number(value("Speed")), number(value("NumVpnSessions"))?.toInt(),
                value("LogType"), port(value("SETcpPort")), udpPort != null, udpPort,
                value("CountryShort").takeIf { it.matches(Regex("[A-Za-z]{2}")) }?.uppercase())
        }
        return emptyList()
    }

    fun html(body: String): List<Relay> = Jsoup.parse(body).select("tr").mapNotNull { row ->
        val cells = row.children().filter { it.tagName() == "td" }
        val protocol = cells.indexOfFirst { it.selectFirst("a[href*=howto_softether.aspx]") != null }
        if (protocol != 4 || cells.size < 10) return@mapNotNull null
        val address = cells[1].text()
        val ip = ipPattern.find(address)?.value?.takeIf(::publicIpv4) ?: return@mapNotNull null
        val transport = cells[protocol].text()
        val tcp = port(tcpPattern.find(transport)?.groupValues?.get(1).orEmpty())
        val udp = udpPattern.find(transport)?.groupValues?.get(1)
        if (tcp == null && udp == null) return@mapNotNull null
        val metrics = cells[3].text()
        Relay(ip, hostPattern.find(address)?.value.orEmpty(), cells[0].text(),
            number(cells.last().text()), pingPattern.find(metrics)?.groupValues?.get(1)?.toIntOrNull(),
            speedPattern.find(metrics)?.groupValues?.get(1)?.replace(",", "")
                ?.toDoubleOrNull()?.times(1_000_000)?.toLong(),
            sessionPattern.find(cells[2].text())?.groupValues?.get(1)?.let(::number)?.toInt(),
            metrics.substringAfter("Logging policy:", "").trim(), tcp, udp != null, port(udp.orEmpty()),
            flagPath.find(cells[0].selectFirst("img")?.attr("src").orEmpty())?.groupValues?.get(1)?.uppercase())
    }

    fun mirrorUrls(body: String, resolveHost: (String) -> List<String> = { emptyList() }): List<String> {
        val page = Jsoup.parse(body)
        val links = page.select("a[href]").map { it.attr("href") }
        return (sequenceOf(page.text()) + links.asSequence())
            .flatMap { mirrorPattern.findAll(it).map(MatchResult::value) }
            .distinct()
            .flatMap { url ->
                val uri = URI(url)
                val host = uri.host ?: return@flatMap emptySequence()
                val addresses = when {
                    ipPattern.matches(host) -> listOf(host)
                    uri.scheme == "http" -> resolveHost(host)
                    else -> emptyList()
                }
                addresses.asSequence().map { "${uri.scheme}://$it:${uri.port}/en/" }
            }
            .filter(::validMirror).distinct().toList()
    }

    private val mirrorPattern = Regex("""https?://[a-zA-Z0-9][a-zA-Z0-9.-]*:\d{1,5}/(?:en|ja|cn)/""")

    fun validMirror(url: String): Boolean = runCatching {
        val uri = URI(url)
        uri.scheme in listOf("http", "https") && uri.port in 1..65535 &&
            uri.rawPath == "/en/" && uri.rawUserInfo == null && uri.rawQuery == null &&
            uri.rawFragment == null && uri.host?.let(::publicIpv4) == true
    }.getOrDefault(false)

    fun customMirror(input: String): String? = runCatching {
        val text = input.trim()
        val uri = URI(if ("://" in text) text else "http://$text")
        require(uri.path in listOf("", "/", "/en", "/en/"))
        require(uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null)
        val port = if (uri.port == -1) if (uri.scheme == "https") 443 else 80 else uri.port
        URI(uri.scheme, null, uri.host, port, "/en/", null, null).toString().takeIf(::validMirror)
    }.getOrNull()

    private fun publicIpv4(ip: String): Boolean {
        if (!ipPattern.matches(ip)) return false
        val octets = ip.split('.')
        if (octets.any { it.toInt() !in 0..255 || it != it.toInt().toString() }) return false
        val (a, b) = octets.map { it.toInt() }
        return a in 1..223 && a != 10 && a != 127 && !(a == 100 && b in 64..127) &&
            !(a == 169 && b == 254) && !(a == 172 && b in 16..31) && !(a == 192 && b == 168)
    }

    private fun number(value: String) = value.replace(",", "").trim().toLongOrNull()?.takeIf { it >= 0 }
    private fun port(value: String) = number(value)?.takeIf { it in 1..65535 }?.toInt()

    private fun fields(line: String): List<String> {
        val fields = mutableListOf<String>()
        val field = StringBuilder()
        var quoted = false
        var index = 0
        while (index < line.length) {
            when (val char = line[index]) {
                '"' -> if (quoted && line.getOrNull(index + 1) == '"') {
                    field.append('"')
                    index++
                } else {
                    quoted = !quoted
                }
                ',' -> if (quoted) field.append(char) else {
                    fields.add(field.toString())
                    field.clear()
                }
                else -> field.append(char)
            }
            index++
        }
        if (quoted) return emptyList()
        fields.add(field.toString())
        return fields
    }
}
