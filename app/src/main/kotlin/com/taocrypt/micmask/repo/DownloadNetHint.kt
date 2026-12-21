package com.taocrypt.micmask.repo

/**
 * Show the network explanation dialog once when a download is slow / interrupted (dl-net-hint). Model, voice, TTS, FCPE, speaker-embedding, and NPU component download entry points call [begin],
 * data reads call [bytes], chunk retries call [retry], failures call [failed]; at most once per download (between two begin calls).
 * Everything is wrapped in runCatching: calling it from JVM unit tests cannot crash on Android stubs.
 */
object DownloadNetHint {
    /** Dialog visibility toggle (rendered at the V2App root); also used when feedback triage selects "slow / interrupted download" */
    val show = androidx.compose.runtime.mutableStateOf(false)

    private class Session { val det = SlowDownloadDetector(); @Volatile var shown = false; @Volatile var item = "" }
    @Volatile private var cur: Session? = null
    private fun session(): Session = cur ?: Session().also { cur = it }

    /** A new download starts; [t] = this download's entry (decides which anchor on the resource download page the dialog opens, see ResourcePage.anchors), see TOPIC_*; the file being downloaded is recorded by [item] */
    fun begin(t: Int = TOPIC_GENERIC) { cur = Session(); pendTopic = t }

    /**
     * round8: the dialog opens the matching anchor on the official resource download page by download entry (ResourcePage.anchors) instead of searching tags on the Tencent Channel; below is the round6 / 7 classification (anchors reuse the same classification).
     * Originally: the dialog gave, by download entry, a search tag for the Tencent Channel "asset sharing" space (round6 fixed the entries; round7 split base / voice per the user's 12-15 new tag scheme):
     * #sound pack; #RVC base model (hubert_dyn8.onnx, rmvpe_q8.onnx, FCPE fcpe_q8.onnx) / #RVC voice model (shared by AI voice conversion and file voice conversion);
     * #MeanVC2 base model (real-time bundle, speaker encoder) / #MeanVC2 voice model (extracted speaker-embedding voices); #GPT-SoVITS base model / #GPT-SoVITS voice model.
     * [TOPIC_MODEL] / [TOPIC_FILE] / [TOPIC_TTS] are "entries"; when it is not yet known whether the base or the voice is missing, both tags are listed; during the download [item] records the file being downloaded,
     * and at dialog time [refine] replaces them with the specific base / voice tag. When the entry cannot be distinguished (feedback triage, speaker-embedding model, NPU components, etc.) -> [TOPIC_GENERIC] lists all mappings.
     */
    const val TOPIC_GENERIC = 0
    const val TOPIC_MV2 = 1
    const val TOPIC_SFX = 2
    const val TOPIC_MODEL = 3
    const val TOPIC_FILE = 4
    const val TOPIC_TTS = 5
    const val TOPIC_RVC_BASE = 6
    const val TOPIC_RVC_VOICE = 7
    const val TOPIC_TTS_BASE = 8
    const val TOPIC_TTS_VOICE = 9
    const val TOPIC_FCPE = 10

    /** round7: refine the entry into a base / voice tag by the file being downloaded; rules in [DownloadTopic.refine] (pure logic, unit test DownloadTopicTest) */
    fun refine(entry: Int, item: String): Int = DownloadTopic.refine(entry, item)

    /** round7: record the file being downloaded in the download progress callback (called by DownloadService.progress); the dialog refines the tag by it */
    fun item(name: String) { if (name.isNotBlank()) runCatching { session().item = name } }
    val topic = androidx.compose.runtime.mutableStateOf(TOPIC_GENERIC)
    @Volatile private var pendTopic = TOPIC_GENERIC

    fun bytes(n: Long) = runCatching {
        val s = session()
        if (s.det.add(System.currentTimeMillis(), n)) fire(s, "${DownloadNetRules.SLOW_WINDOW_MS / 1000} s sustained average < ${DownloadNetRules.SLOW_MIN_BPS / 1024} KB/s")
    }

    fun retry(e: Throwable) = runCatching { if (DownloadNetRules.isNetwork(e)) fire(session(), "network interruption retry ${e.javaClass.simpleName}") }

    /** Download failed: if it is a network problem, show the dialog (if not shown yet for this download) and return true; the caller appends a line to the error text */
    fun failed(e: Throwable?): Boolean = runCatching {
        if (!DownloadNetRules.isNetwork(e)) false else { fire(session(), "download failed ${e?.javaClass?.simpleName}"); true }
    }.getOrDefault(false)

    /** round6 (item 9): file voice conversion sentence-level model / TTS model download failed but not due to a network problem (e.g. missing from the repository, checksum failure): show the "model download failed" dialog with an explanation pointing to the official resource download page by entry [t] (round8) */
    val failMsg = androidx.compose.runtime.mutableStateOf("")
    fun modelFail(msg: String, t0: Int = TOPIC_GENERIC) = runCatching {
        val t = refine(t0, cur?.item ?: "")
        runCatching { com.taocrypt.micmask.L.i("Download network hint: model download failed (non-network, tag category $t), pointing to the official resource download page: $msg") }
        cur?.shown = true
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            importKind.value = 0; noRepo.value = false; noOfficial.value = false; proceed = null; topic.value = t
            failMsg.value = msg; show.value = true
        }
    }

    /** Open the explanation dialog directly (feedback triage) */
    fun open() { show.value = true; importKind.value = 0; noRepo.value = false; noOfficial.value = false; topic.value = TOPIC_GENERIC; proceed = null; failMsg.value = "" }

    /** round5: add "manual import" to the dialog when a MeanVC2 download fails: 0 = not shown, [IMPORT_MV2] real-time bundle, [IMPORT_MV2_SPEAKER] speaker encoder */
    const val IMPORT_MV2 = 1
    const val IMPORT_MV2_SPEAKER = 2
    val importKind = androidx.compose.runtime.mutableStateOf(0)

    /** round5: "no model repository enabled yet" mode (download entry points blocked without starting a download when no repository is enabled) */
    val noRepo = androidx.compose.runtime.mutableStateOf(false)

    /** No repository enabled: show the "no model repository enabled yet" dialog (includes "manual import" when [kind] is non-zero; the search hint uses #MeanVC2 base model when kind is non-zero, otherwise the entry [t]) */
    fun noRepo(kind: Int, t: Int = TOPIC_GENERIC) = runCatching {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            importKind.value = kind; noOfficial.value = false; proceed = null
            topic.value = if (kind != 0) TOPIC_MV2 else t; failMsg.value = ""; noRepo.value = true; show.value = true
        }
    }

    /** round6: "no official repository among the enabled repositories" mode (likewise does not download; [proceed] = continue this download after the user taps "download anyway") */
    val noOfficial = androidx.compose.runtime.mutableStateOf(false)
    @Volatile var proceed: (() -> Unit)? = null

    /** None of the enabled repositories is the official one: show the hint dialog (includes "manual import" when [kind] is non-zero); [onProceed] = "download anyway" */
    fun noOfficial(kind: Int, t: Int = TOPIC_GENERIC, onProceed: () -> Unit) = runCatching {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            importKind.value = kind; noRepo.value = false; proceed = onProceed
            topic.value = if (kind != 0) TOPIC_MV2 else t; failMsg.value = ""; noOfficial.value = true; show.value = true
        }
    }

    /** MeanVC2 real-time bundle / speaker encoder online download failed (timeout, unreachable, all repositories failed...): show the dialog regardless of whether it was already shown, with a "manual import" entry */
    fun failedWithImport(kind: Int) = runCatching {
        runCatching { com.taocrypt.micmask.L.i("Download network hint: MeanVC2 download failed, prompting manual import ($kind)") }
        cur?.shown = true
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            importKind.value = kind; noRepo.value = false; noOfficial.value = false; proceed = null; topic.value = TOPIC_MV2; failMsg.value = ""; show.value = true
        }
    }

    private fun fire(s: Session, why: String) {
        if (s.shown) return
        s.shown = true
        val t = refine(pendTopic, s.item)
        runCatching { com.taocrypt.micmask.L.i("Download network hint: $why (tag category $t)") }
        runCatching { android.os.Handler(android.os.Looper.getMainLooper()).post {
            importKind.value = 0; noRepo.value = false; noOfficial.value = false; proceed = null; topic.value = t; failMsg.value = ""; show.value = true
        } }
    }
}
