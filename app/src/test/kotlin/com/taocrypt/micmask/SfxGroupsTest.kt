package com.taocrypt.micmask

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** SFX group rename / move: duplicates, empty names, reserved names, config migration */
class SfxGroupsTest {
    private val groups = listOf("Preset SFX", "Streamer picks", "Quick recording")

    @Test fun rename() {
        assertEquals(SfxGroups.Check.Ok("Funny"), SfxGroups.checkNew("  Funny ", groups, "Streamer picks"))
        assertEquals(SfxGroups.Check.Empty, SfxGroups.checkNew("   ", groups, "Streamer picks"))
        assertEquals(SfxGroups.Check.Empty, SfxGroups.checkNew("///", groups, "Streamer picks"))
        assertEquals(SfxGroups.Check.Reserved, SfxGroups.checkNew("Local", groups, "Streamer picks"))
        assertEquals(SfxGroups.Check.Reserved, SfxGroups.checkNew("Preset SFX", groups, "Streamer picks"))
        assertEquals(SfxGroups.Check.Same, SfxGroups.checkNew("Streamer picks", groups, "Streamer picks"))
        assertEquals(SfxGroups.Check.Exists("Quick recording"), SfxGroups.checkNew("Quick recording", groups, "Streamer picks"))
        // Case differences count as duplicates (some file systems are case-insensitive)
        assertEquals(SfxGroups.Check.Exists("ABC"), SfxGroups.checkNew("abc", groups + "ABC", "Streamer picks"))
        // Illegal characters replaced, long names truncated
        val c = SfxGroups.checkNew("a/b" + "x".repeat(60), groups)
        assertTrue(c is SfxGroups.Check.Ok && c.name.startsWith("a_b") && c.name.length == 40)
    }

    @Test fun moveAndConfig() {
        assertEquals("Preset SFX", SfxGroups.dirOf("Preset SFX"))
        assertEquals("Laugh (3)", SfxGroups.uniqueName("Laugh") { it == "Laugh" || it == "Laugh (2)" })
        assertEquals("New group", SfxGroups.uniqueName("New group") { false })
        assertEquals("Funny/Laugh", SfxGroups.renameId("Streamer picks/Laugh", "Streamer picks", "Funny"))
        assertEquals("Streamer picks2/Laugh", SfxGroups.renameId("Streamer picks2/Laugh", "Streamer picks", "Funny"))
        assertEquals(setOf("Funny", "x"), SfxGroups.renameOff(setOf("Streamer picks", "x"), "Streamer picks", "Funny"))
        assertEquals(setOf("x"), SfxGroups.renameOff(setOf("x"), "Streamer picks", "Funny"))
    }
}