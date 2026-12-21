package org.softether.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HandednessTest {
    @Test fun restoresSavedHandedness() {
        assertEquals(Handedness.LEFT, Handedness.fromPreference("LEFT"))
        assertEquals(Handedness.RIGHT, Handedness.fromPreference("RIGHT"))
    }

    @Test fun leavesHandednessUnsetWithoutAValidChoice() {
        assertNull(Handedness.fromPreference(null))
        assertNull(Handedness.fromPreference("unknown"))
    }
}
