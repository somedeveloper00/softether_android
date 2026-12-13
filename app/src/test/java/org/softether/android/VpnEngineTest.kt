package org.softether.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.softether.android.directory.Relay

class VpnEngineTest {
    @Test fun retriesOnlyANewPortForTheSelectedRelay() {
        val relay = Relay("8.8.8.8", "vpn1.opengw.net", "Japan", null, null, null, null, "", 443, true, 5620)
        val session = VpnConnection(relay, Transport.UDP)
        assertNull(session.freshUdpPort(null, listOf(relay)))
        assertNull(session.freshUdpPort(49898, listOf(relay.copy(udpPort = 49898))))
        assertNull(session.freshUdpPort(null, listOf(relay.copy(host = "other.opengw.net", udpPort = 12345))))
        assertEquals(12345, session.freshUdpPort(49898, listOf(relay.copy(udpPort = 12345))))
        assertEquals(5620, session.copy(udp = 0).freshUdpPort(null, listOf(relay)))
    }

    @Test fun retriesOnlyTransientNativeDialErrors() {
        assertTrue(isTransientDialError("Connect failed (1)"))
        assertTrue(isTransientDialError("Disconnected (3)\n"))
        assertTrue(isTransientDialError("Session timed out (13)"))
        assertFalse(isTransientDialError("Authentication failed (9)"))
        assertFalse(isTransientDialError("No DHCP server responded (13)"))
        assertFalse(isTransientDialError("Unknown error (113)"))
        assertFalse(isTransientDialError(""))
    }
}
