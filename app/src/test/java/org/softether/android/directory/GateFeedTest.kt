package org.softether.android.directory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GateFeedTest {
    @Test fun openVpnPortsAreNeverTreatedAsSoftEtherPorts() {
        val source = """
            *vpn_servers
            #IP,CountryLong,CountryShort,HostName,TcpPort,UdpPort,Score
            8.8.8.8,"Korea, Republic of",KR,vpn1.opengw.net,443,1194,42
            *
        """.trimIndent()
        val relay = GateFeed.csv(source).single()
        assertEquals("Korea, Republic of", relay.country)
        assertEquals("KR", relay.countryCode)
        assertEquals(42L, relay.score)
        assertEquals(null, relay.tcp)
        assertFalse(relay.udp)
        assertTrue(GateFeed.csv(source.substringBeforeLast('*')).isEmpty())
    }

    @Test fun htmlReadsSoftEtherColumnSeparatelyFromOpenVpn() {
        val source = """
            <table><tr>
            <td><img src="../images/flags/JP.png">Japan</td><td>vpn1.opengw.net<br>8.8.8.8</td>
            <td>17 sessions</td><td>123.50 Mbps<br>Ping: 9 ms<br>Logging policy:<br>2 Weeks</td>
            <td><a href='howto_softether.aspx'>SSL-VPN</a><br>TCP: 5555<br>UDP: Supported</td>
            <td>L2TP</td><td>OpenVPN TCP: 443 UDP: 1194</td><td>SSTP</td>
            <td>Operator</td><td>12,345</td>
            </tr></table>
        """.trimIndent()
        val relay = GateFeed.html(source).single()
        assertEquals(5555, relay.tcp)
        assertEquals("JP", relay.countryCode)
        assertTrue(relay.udp)
        assertEquals(null, relay.udpPort)
        assertEquals(9, relay.ping)
        assertEquals(123_500_000L, relay.speed)
        assertEquals(12_345L, relay.score)
        assertEquals("2 Weeks", relay.logging)
    }

    @Test fun mirrorDiscoveryPreservesNonstandardPortAndRejectsPrivateAddresses() {
        val source = """
            http://8.8.8.8:30805/en/
            http://127.0.0.1:3000/en/
            http://192.168.1.1:7001/en/
            http://8.8.8.8:30805/en/
        """.trimIndent()
        assertEquals(listOf("http://8.8.8.8:30805/en/"), GateFeed.mirrorUrls(source))
        assertFalse(GateFeed.validMirror("http://8.8.8.8:30805/en/?next=example.com"))
    }

    @Test fun customMirrorNormalizesAddressAndRejectsUnrelatedUrls() {
        assertEquals("http://8.8.8.8:30805/en/", GateFeed.customMirror("8.8.8.8:30805"))
        assertEquals("https://8.8.8.8:443/en/", GateFeed.customMirror("https://8.8.8.8/en"))
        assertEquals(null, GateFeed.customMirror("http://127.0.0.1:30805/en/"))
        assertEquals(null, GateFeed.customMirror("https://8.8.8.8/unrelated"))
    }

    @Test fun discoveryNormalizesOfficialLocalizedLinksAndResolvesPublicHostnameAddresses() {
        val source = """
            <a href="http://mirrors.example.com:24869/ja/">Mirror</a>
            http://9.9.9.9:4000/cn/
        """.trimIndent()
        val mirrors = GateFeed.mirrorUrls(source) { host ->
            assertEquals("mirrors.example.com", host)
            listOf("192.168.1.5", "8.8.8.8")
        }
        assertEquals(listOf("http://9.9.9.9:4000/en/", "http://8.8.8.8:24869/en/"), mirrors)
    }

    @Test fun discoveryKeepsOlderBackupsAndDoesNotRestoreRemovedMirrors() {
        val latest = "http://8.8.8.8:24869/en/"
        val older = "http://9.9.9.9:4000/en/"
        val removed = "http://1.1.1.1:3000/en/"
        assertEquals(listOf(latest, older),
            mergeDiscoveredMirrors(listOf(removed, latest), listOf(older, latest), setOf(removed)))
        assertEquals(listOf(older), mergeDiscoveredMirrors(emptyList(), listOf(older), emptySet()))
    }
}
