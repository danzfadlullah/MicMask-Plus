package com.taocrypt.micmask

import org.junit.Test

class PresetReposTest {
    @Test
    fun seedsOfficialThenBackupWhenEmpty() {
        val seeded = PresetRepos.seeded(emptyList())
        check(seeded.size == 2) { "harus 2 repo bawaan: $seeded" }
        check(seeded[0].url == "https://cnb.build/taocrypt/MicMask") { "pertama repo resmi CNB: ${seeded[0]}" }
        check(seeded[1].url == "https://github.com/danzfadlullah/MicMask-Plus") { "kedua repo backup fork: ${seeded[1]}" }
        check(seeded.all { it.on }) { "repo bawaan harus aktif" }
        println("PresetRepos: seed kosong -> resmi + backup, passed.")
    }

    @Test
    fun keepsExistingUserReposUntouched() {
        val mine = listOf(RepoEntry("https://example.com/repo-ku"), RepoEntry("https://cnb.build/taocrypt/MicMask"))
        check(PresetRepos.seeded(mine) == mine) { "daftar pengguna tidak boleh diubah" }
        val allOff = listOf(RepoEntry("https://cnb.build/taocrypt/MicMask", on = false))
        check(PresetRepos.seeded(allOff) == allOff) { "semua nonaktif tetap dihormati" }
        println("PresetRepos: daftar pengguna dipertahankan, passed.")
    }
}
