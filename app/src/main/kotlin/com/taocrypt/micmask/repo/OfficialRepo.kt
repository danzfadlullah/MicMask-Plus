package com.taocrypt.micmask.repo

/** Official model repository detection: the address contains Taocrypt/MicMask (case-insensitive; CNB / ModelScope, etc. all count). Pure Kotlin, easy to unit-test */
object OfficialRepo {
    fun isOfficial(url: String): Boolean = url.lowercase().replace('\\', '/').contains("taocrypt/micmask")
}
