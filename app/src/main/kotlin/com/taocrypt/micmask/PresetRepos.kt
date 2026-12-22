package com.taocrypt.micmask

/**
 * fork: repositori model bawaan. Pengguna baru tidak perlu mengetik URL apa pun —
 * daftar repo kosong disemai dengan repo resmi (CNB) lebih dulu, lalu repo backup fork ini.
 * Daftar yang sudah diisi pengguna (termasuk semua nonaktif) tidak pernah diubah.
 */
object PresetRepos {
    const val OFFICIAL_URL = "https://cnb.build/taocrypt/MicMask"
    const val BACKUP_URL = "https://github.com/danzfadlullah/MicMask-Plus"

    fun seeded(existing: List<RepoEntry>): List<RepoEntry> =
        if (existing.isNotEmpty()) existing
        else listOf(RepoEntry(OFFICIAL_URL), RepoEntry(BACKUP_URL))
}
