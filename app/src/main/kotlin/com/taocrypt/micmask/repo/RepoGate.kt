package com.taocrypt.micmask.repo

/** round5: download entry points first check whether any model repository is enabled; round6: then check whether an official repository is among the enabled ones (pure logic, unit tests in FgStopGateTest.repoGate / RepoGateTest) */
object RepoGate {
    /** None of the enabled-repository addresses is valid */
    fun none(enabledUrls: List<String>): Boolean = enabledUrls.none { it.isNotBlank() }

    enum class State { NONE, NO_OFFICIAL, OK }

    /**
     * round6: repository check before downloading. Official detection uses the same [OfficialRepo.isOfficial] as the explanation / risk confirmation when adding a repository (address contains Taocrypt/MicMask),
     * with no separate address written out. No enabled repository -> [State.NONE]; some enabled but none official (base models, MeanVC2, etc. may be missing) -> [State.NO_OFFICIAL].
     */
    fun check(enabledUrls: List<String>): State {
        val urls = enabledUrls.filter { it.isNotBlank() }
        return when {
            urls.isEmpty() -> State.NONE
            urls.none { OfficialRepo.isOfficial(it) } -> State.NO_OFFICIAL
            else -> State.OK
        }
    }

    /** In this process, once the user taps "download anyway" on the "no official repository" dialog it no longer blocks ([acked]); no enabled repository always blocks */
    fun blocks(s: State, acked: Boolean): Boolean = s == State.NONE || (s == State.NO_OFFICIAL && !acked)
}
