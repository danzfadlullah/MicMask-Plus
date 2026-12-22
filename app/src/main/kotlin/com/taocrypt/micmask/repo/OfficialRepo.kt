package com.taocrypt.micmask.repo

/** Official model repository detection: recognizes upstream Taocrypt/MicMask and fork danzfadlullah/MicMask-Plus (case-insensitive). Pure Kotlin, easy to unit-test */
object OfficialRepo {
    fun isOfficial(url: String): Boolean {
        val norm = url.lowercase().replace('\\', '/')
        return norm.contains("taocrypt/micmask") || norm.contains("danzfadlullah/micmask-plus")
    }
}
