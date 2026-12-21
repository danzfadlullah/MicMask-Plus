package com.taocrypt.micmask

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** One-time migration of legacy Chinese pack/clip names to English (pure directory part). */
class SfxMigrationTest {
    private fun tmp(block: (File) -> Unit) {
        val root = Files.createTempDirectory("sfxmig").toFile()
        try { block(root) } finally { root.deleteRecursively() }
    }

    @Test fun renamesPacksClipsAndMeta() = tmp { root ->
        val fx = File(root, "效果包").apply { mkdirs() }
        File(fx, "大笑.pcm").writeText("a")
        File(fx, "失败.pcm").writeText("b")
        File(fx, ".pack.json").writeText("""{"format":"mim3","group":"效果包"}""")
        val local = File(root, "本地").apply { mkdirs() }
        File(local, "my clip.pcm").writeText("c")

        assertTrue(SoundBoard.migrateLegacyDirs(root))

        assertFalse(File(root, "效果包").exists())
        assertFalse(File(root, "本地").exists())
        val preset = File(root, "Preset SFX")
        assertTrue(File(preset, "Laugh.pcm").isFile)
        assertTrue(File(preset, "Fail.pcm").isFile)
        assertFalse(File(preset, "大笑.pcm").exists())
        assertTrue(File(preset, ".pack.json").readText().contains("\"group\":\"Preset SFX\""))
        assertTrue(File(root, "Local/my clip.pcm").isFile)
    }

    @Test fun secondRunIsNoOp() = tmp { root ->
        assertFalse(SoundBoard.migrateLegacyDirs(root))
        val preset = File(root, "Preset SFX").apply { mkdirs() }
        File(preset, "Laugh.pcm").writeText("a")
        assertFalse(SoundBoard.migrateLegacyDirs(root))
        assertTrue(File(preset, "Laugh.pcm").isFile)
    }
}
