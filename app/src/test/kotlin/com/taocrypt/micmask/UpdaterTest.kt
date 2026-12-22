package com.taocrypt.micmask

import com.taocrypt.micmask.update.Updater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdaterTest {
    @Test fun enabledInFork() {
        assertFalse(Updater.DISABLED_IN_FORK)
        assertEquals("https://github.com/danzfadlullah/MicMask-Plus", Updater.REPO)
    }

    @Test fun versionOrdering() {
        assertTrue(Updater.isNewer("v1.0.1", "1.0.0"))
        assertTrue(Updater.isNewer("v2.1.4-id.4", "2.1.4"))
        assertTrue(Updater.isNewer("v2.1.4-id.5", "2.1.4-id.4"))
        assertTrue(Updater.isNewer("v2.1.5", "2.1.4-id.5"))
        assertTrue(Updater.isNewer("v2.1.4", "2.1.4-rc.1"))
        assertFalse(Updater.isNewer("v1.0.0", "1.0.0"))
        assertFalse(Updater.isNewer("v1.0.0", "1.0.1"))
    }

    @Test fun stabilityClassification() {
        assertFalse(Updater.isPre("1.0.0"))
        assertFalse(Updater.isPre("2.1.4-id.4"))
        assertTrue(Updater.isPre("1.0.0-alpha.1"))
        assertTrue(Updater.isPre("1.0.0-beta.2"))
        assertTrue(Updater.isPre("1.0.0-rc.1"))
    }

    @Test fun hybridAvailability() {
        val stable = Updater.Release("v1.1.0", "notes", "https://example.com", emptyList(), null)
        assertTrue(Updater.isUpdateAvailable(stable, currentVersion = "1.0.0", currentStamp = "aaa-1", isDev = false))
        assertFalse(Updater.isUpdateAvailable(stable, currentVersion = "1.1.0", currentStamp = "aaa-1", isDev = false))

        val dev = Updater.Release("dev-build", "notes", "https://example.com", emptyList(), null, buildStamp = "bbb-2")
        assertTrue(Updater.isUpdateAvailable(dev, currentVersion = "1.0.0", currentStamp = "aaa-1", isDev = true))
        assertFalse(Updater.isUpdateAvailable(dev, currentVersion = "1.0.0", currentStamp = "bbb-2", isDev = true))
        assertFalse(Updater.isUpdateAvailable(dev, currentVersion = "1.0.0", currentStamp = "local-", isDev = true))
        assertEquals("dev-build:bbb-2", Updater.skipKey(dev))
        assertEquals("v1.1.0", Updater.skipKey(stable))
    }

    @Test fun normalizeSha256() {
        val sha = "a".repeat(64)
        assertEquals(sha, Updater.normSha("sha256:${"A".repeat(64)}"))
        assertEquals(sha, Updater.normSha("  $sha  "))
        assertEquals(null, Updater.normSha("not-a-sha"))
        assertEquals(null, Updater.normSha(""))
    }
}
