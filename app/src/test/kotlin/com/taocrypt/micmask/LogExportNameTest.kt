package com.taocrypt.micmask

import org.junit.Assert.assertEquals
import org.junit.Test

class LogExportNameTest {
    @Test fun kindPrefixed() = assertEquals("[High latency] Game lag 1200", LogExportCheck.exportBaseName("Game lag 1200", "High latency", "20261205-150000"))
    @Test fun noKind() = assertEquals("Game lag", LogExportCheck.exportBaseName("Game lag", "", "20261205-150000"))
    @Test fun emptyTitleWithKind() = assertEquals("[Slow _ interrupted download] micmask-logs-20261205-150000", LogExportCheck.exportBaseName("  ", "Slow / interrupted download", "20261205-150000"))
    @Test fun illegalCharsCleaned() = assertEquals("a_b", LogExportCheck.safeExportName("a/b"))
}
