package com.taocrypt.micmask

import com.taocrypt.micmask.repo.RepoShare
import com.taocrypt.micmask.repo.RepoShare.Fill
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RepoShareTest {
    private val u = "https://cnb.cool/someone/voices"

    @Test fun formatWithName() = assertEquals("MicMask model repo: Mine\n$u", RepoShare.format(" Mine ", u))
    @Test fun formatNoName() = assertEquals("MicMask model repo\n$u", RepoShare.format("", u))

    @Test fun roundTrip() {
        assertEquals(RepoShare.Parsed("Mine", u), RepoShare.parseShare(RepoShare.format("Mine", u)))
        assertEquals(RepoShare.Parsed("", u), RepoShare.parseShare(RepoShare.format("", u)))
    }
    @Test fun parseLenient() {
        // Extra text around it, half-width colon, blank lines, full-width symbols in the address
        assertEquals(RepoShare.Parsed("A", u), RepoShare.parseShare("see this\n  MicMask model repo: A \n\n https：//cnb.cool/someone/voices \n"))
        // Address and heading on the same line
        assertEquals(RepoShare.Parsed("", u), RepoShare.parseShare("MicMask model repo: $u"))
    }
    @Test fun parseNotShare() {
        assertNull(RepoShare.parseShare(u))
        assertNull(RepoShare.parseShare("MicMask model repo: A"))
        assertNull(RepoShare.parseShare(null))
        assertNull(RepoShare.parseShare("MicMask model repo: A\njust some text"))
    }

    @Test fun repoLinks() {
        assertEquals(u, RepoShare.repoLink(" $u "))
        assertEquals("https://cnb.build/someone/voices", RepoShare.repoLink("cnb.build/someone/voices"))
        assertEquals("https://modelscope.cn/models/someone/voices", RepoShare.repoLink("https://www.modelscope.cn/models/someone/voices".replace("www.", "")))
        assertEquals("https://github.com/someone/voices", RepoShare.repoLink("https://github.com/someone/voices"))
        assertEquals("https://example.com/a/models.json", RepoShare.repoLink("https://example.com/a/models.json"))
        assertEquals("https://example.com/a/models.json?x=1", RepoShare.repoLink("https://example.com/a/models.json?x=1"))
    }
    @Test fun notRepoLinks() {
        assertNull(RepoShare.repoLink("https://example.com/page"))
        assertNull(RepoShare.repoLink("https://github.com/someone"))
        assertNull(RepoShare.repoLink("https://cnb.cool"))
        assertNull(RepoShare.repoLink("someone/voices"))
        assertNull(RepoShare.repoLink("what to eat today"))
        assertNull(RepoShare.repoLink("$u\n$u"))
        assertNull(RepoShare.repoLink(""))
        assertNull(RepoShare.repoLink(null))
    }

    @Test fun clipFill() {
        assertEquals(Fill.Filled("A", u), RepoShare.clipFill(RepoShare.format("A", u), emptyList()))
        assertEquals(Fill.Filled("", u), RepoShare.clipFill(u, listOf("https://cnb.cool/other/x")))
        assertEquals(Fill.None, RepoShare.clipFill("hello", emptyList()))
        assertEquals(Fill.None, RepoShare.clipFill(null, emptyList()))
    }
    @Test fun clipFillExists() {
        assertEquals(Fill.Exists(u), RepoShare.clipFill(u, listOf(u)))
        // Different spelling but the same manifest address (trailing slash) still counts as added
        assertEquals(Fill.Exists(u), RepoShare.clipFill(RepoShare.format("A", u), listOf("$u/")))
    }
}
