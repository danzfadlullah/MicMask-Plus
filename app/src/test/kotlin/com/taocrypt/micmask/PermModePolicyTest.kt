package com.taocrypt.micmask

import org.junit.Assert.assertEquals
import org.junit.Test

class PermModePolicyTest {
    @Test fun clampNeverNormal() {
        assertEquals(0, PermModePolicy.clampMode(2))
        assertEquals(0, PermModePolicy.clampMode(0))
        assertEquals(1, PermModePolicy.clampMode(1))
        assertEquals(0, PermModePolicy.clampMode(99))
        assertEquals(0, PermModePolicy.clampMode(-1))
    }

    @Test fun effectiveMigratesNormalToShizuku() {
        assertEquals(false to false, PermModePolicy.effective(storedForceNormal = true, storedRootMode = true))
        assertEquals(false to false, PermModePolicy.effective(storedForceNormal = true, storedRootMode = false))
        assertEquals(false to true, PermModePolicy.effective(storedForceNormal = false, storedRootMode = true))
        assertEquals(false to false, PermModePolicy.effective(storedForceNormal = false, storedRootMode = false))
    }
}
