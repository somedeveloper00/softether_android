package org.softether.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnEngineTest {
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
