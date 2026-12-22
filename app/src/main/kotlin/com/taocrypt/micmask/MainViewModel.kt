package com.taocrypt.micmask

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import micmask.core.RvcConfig
import micmask.core.Wav
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

data class UiState(
    val modelDir: String = "",
    val modelItems: List<ModelStore.Item> = emptyList(),
    val modelsReady: Boolean = false,

    // ---- Unpack models from the APK on first launch (only the full package has work to do) ----
    val importing: Boolean = false,
    val importDone: Int = 0,
    val importTotal: Int = 0,
    val importName: String = "",
    val engineLoaded: Boolean = false,

    val loadingEngine: Boolean = false,
    val engineLog: String = "",

    val srcName: String? = null,
    val srcInfo: String? = null,

    val busy: Boolean = false,
    val stage: String = "",
    val progress: Float = 0f,

    val resultFile: File? = null,
    /** File voice conversion: true after tapping Start conversion (kept during conversion and after completion, for the file_result slot); cleared on input change/failure */
    val fileVcStarted: Boolean = false,
    val resultDisplay: String? = null,
    val resultSeconds: Float = 0f,
    val elapsedMs: Long = 0L,

    val error: String? = null,
    val toast: String? = null,

    // ---------------------------------------------------------------- Recording
    val recording: Boolean = false,
    val recElapsedMs: Long = 0L,
    /** 0..1 realtime level */
    val recLevel: Float = 0f,
    /** 0..1 peak level of this recording; hitting 1 suggests possible clipping */
    val recPeakLevel: Float = 0f,
    val recSampleRate: Int = 0,
    /** wav written to disk by the most recent recording (original sample rate) */
    val recFile: File? = null,
    val recSeconds: Float = 0f,
    val recCount: Int = 0,

    // ---------------------------------------------------------------- Synthesis (GPT-SoVITS)
    val ttsDir: String = "",
    val ttsModelItems: List<TtsAssetStore.Item> = emptyList(),
    val ttsReady: Boolean = false,
    val ttsMissing: List<String> = emptyList(),
    /** Ready emotion reference features (a subset of joy/sad/angry/calm) */
    val ttsRefsReady: List<String> = emptyList(),
    /** Currently selected emotion */
    val ttsEmotion: String = "calm",

    val ttsText: String = "",
    val ttsRefText: String = "",
    val ttsLang: String = "zh",
    val ttsSpeed: Float = 1.0f,
    val ttsTemperature: Float = 1.0f,
    val ttsTopK: Int = 15,
    val ttsTopP: Float = 1.0f,
    val ttsRepetition: Float = 1.35f,
    /** Reference audio in use (if unspecified, the newest one in the recording directory) */
    val ttsRefFile: File? = null,
    val ttsRefName: String? = null,

    val ttsBusy: Boolean = false,
    val ttsStage: String = "",
    val ttsProgress: Float = 0f,
    val ttsResultFile: File? = null,
    val ttsResultSeconds: Float = 0f,
    val ttsElapsedMs: Long = 0L,
    val ttsLog: String = "",

    /** Synthesis metrics (aligned with the PC pipeline, for A/B) */
    val ttsArSteps: Int = 0,
    val ttsMsPerStep: Double = 0.0,
    val ttsRms: Float = 0f,

    /** Favorite commonly used voices (at most 10, LFU eviction). Synthesis is slow, so keep a copy for reuse. */
    val library: List<TtsLibrary.Entry> = emptyList(),

    // Parameters
    val pitchShift: Float = 0f,
    val indexRate: Float = 0.3f,
    val protect: Float = 0.33f,
    val sid: Int = 0,
    val overlap: Int = 64,
    val useIndex: Boolean = true,
    /** 0 = follow ORT's default thread count (matches the PC benchmark; setting it explicitly changes INT8 graph numerics, see the VcEngine.load comment) */
    val threads: Int = 0,

    // ---------------- QQ voice sending ----------------
    /** Master switch: allow automatically playing audio out loud while QQ records */
    val qqAutoSend: Boolean = false,
    /** Whether the accessibility service is enabled in system settings (can only be enabled manually in Settings) */
    val qqWatchEnabled: Boolean = false,
    /** File name of the voice currently pending sending (null = none yet) */
    val qqPendingName: String? = null,
    /** Whether audio is currently playing out loud */
    val qqPlaying: Boolean = false,
    /** Audio routing: headset (disproven) or phone speaker (default, the only viable option) */
    val qqHeadsetMode: Boolean = false,
    /** Whether the floating mini window is open (service running) */
    val qqFloating: Boolean = false,
    /** Whether a headset is currently plugged in/connected */
    val qqHeadsetOn: Boolean = false,
    /** Current headset name */
    val qqHeadsetName: String = "",
    /** Actual output device name (for troubleshooting) */
    val qqLastOutput: String = "",
    /** Whether the last playback did not really play out loud because a headset was connected (QQ would record silence) */
    val qqBlockedByHeadset: Boolean = false,
    /** Experimental: Shizuku injection mode (no loudspeaker playback; takes over the target app's microphone directly) */
    val qqInjectMode: Boolean = false,
    val qqSelfTesting: Boolean = false,
    val liveOn: Boolean = false,
    val liveSemis: Float = 0f,
    val liveAi: Boolean = true,
    /** true=call mode (system echo cancellation + noise reduction, loudspeaker playback does not bleed in); false=raw microphone (quality first, a headset is recommended) */
    val liveAec: Boolean = true,
    /** On-device performance test result (empty = not tested yet) */
    val liveBench: String = "",
    /** File voice conversion page: the selected audio currently being read/decoded (shown on the input card); value is the file name */
    val srcLoading: String? = null,
    /** Current shell-engine stage while hot-switching a voice/timbre (shown on the voice list item); empty = not switching */
    val voiceStage: String = "",
    /** Hot-switching the voice/timbre during conversion: remembered here until the new voice/timbre really takes effect; the status line still shows the old voice/timbre */
    val voicePending: String = "",
    val liveVoices: List<String> = emptyList(),
    /** Pinned local voices/timbres */
    val voicePins: Set<String> = emptySet(),
    /** Voices/timbres with separate configuration (local voice list shows a "configured" label), see VoiceCfg; empty when the master switch is off */
    val voiceCfgs: Set<String> = emptySet(),
    /** Master switch for per-voice/timbre configuration (VoiceCfg.KEY_ENABLED, off by default) */
    val voiceCfgOn: Boolean = false,
    /** An imported voice pack carries configuration but this voice/timbre already has configuration locally: waiting for the user to pick "overwrite / keep local" voice id */
    val vcfgImportAsk: List<String> = emptyList(),
    /** Disabled sound packs (not shown in the floating window) */
    val packsOff: Set<String> = emptySet(),
    val liveVoice: String = "",
    val liveBenching: Boolean = false,
    /** Performance-test completion dialog content (null = do not show) */
    val benchDialog: String? = null,
    /** The main performance test has results and thread tuning is running in the background */
    val benchTuning: Boolean = false,
    /** Missing-base-model (HuBERT/RMVPE) prompt dialog: shown when only your own voice/timbre was imported and nothing was downloaded from a repo (alpha.7) */
    val baseMissDialog: Boolean = false,
    /** fork first-run wizard: showing */
    val essentialWizard: Boolean = false,
    /** fork wizard stage: 0 intro 1 downloading 2 benchmarking 3 done */
    val wizardPhase: Int = 0,
    /** fork wizard error message (empty = none) */
    val wizardError: String = "",
    /** fork wizard: models were already ready when opened (go straight to the benchmarking stage) */
    val wizardModelsReady: Boolean = false,
    /** fork wizard: detected device summary (chip / cores / memory / Android) */
    val wizardDeviceInfo: String = "",
    /** fork wizard: live benchmark progress 0..1 (< 0 means an indeterminate waiting state) */
    val wizardBenchProgress: Float = -1f,
    /** fork wizard: current benchmark stage description */
    val wizardBenchStage: String = "",
    /** fork wizard: measured synthesis time in ms for the three vocoder paths (-1 = untested/unavailable) */
    val wizardPathMsOrt: Int = -1,
    val wizardPathMsNeon: Int = -1,
    val wizardPathMsNpu: Int = -1,
    /** fork wizard: path code recommended by the benchmark, 1=ORT 2=NEON 3=NPU (0 = no recommendation) */
    val wizardRecommendedPath: Int = 0,
    /** fork wizard: path code currently selected by the user (0 = unselected/auto) */
    val wizardPathChoice: Int = 0,
    /** fork wizard: summary after the user taps a path */
    val wizardPathNote: String = "",
    /** fork: currently no Shizuku/ROOT permission (launch gate blocking) */
    val permBlocked: Boolean = false,
    /** fork cover lagu: imported song (empty = not imported) */
    val coverName: String = "",
    val coverDurationSec: Float = 0f,
    /** fork cover: song currently being decoded/imported */
    val coverImporting: Boolean = false,
    /** fork cover: song decoded and ready; creation can start */
    val coverReady: Boolean = false,
    /** fork cover stage: 0 idle 1 separating (including model download) 2 converting 3 mixing */
    val coverStage: Int = 0,
    /** fork cover separation progress 0..1 (model download takes the first 15%, then real chunk progress) */
    val coverSepProgress: Float = 0f,
    /** fork cover estimated total time in seconds (-1 = unknown, updated after the first chunk) */
    val coverEstSec: Float = -1f,
    val coverWarnLow: Boolean = false,
    val coverDone: Boolean = false,
    val coverError: String = "",
    val coverVocGainDb: Float = 0f,
    val coverInstGainDb: Float = 0f,
    /** alpha.11: currently a MeanVC2 voiceprint voice/timbre but the realtime bundle is missing files -> dialog before starting (missing file names, empty = do not show) */
    val mv2MissDialog: List<String> = emptyList(),
    /** Loudspeaker echo prompt dialog (at most once per conversion, can be dismissed with "don't remind again") */
    val echoAsk: Boolean = false,
    /** Confirmation dialog for opening monitor playback while playing out loud */
    val monSpeakerAsk: Boolean = false,
    /** alpha.32: explainer dialog saying this phone's system does not allow shell (Shizuku / adb) microphone injection */
    val shellNoRouteAsk: Boolean = false,
    /** 2.1.4: module anti-hang boot self-rescue -- self-rescue record to show (non-null = show the "previous boot was abnormal" dialog) */
    val moduleRescue: com.taocrypt.micmask.inject.ModuleRescueInfo.Rescue? = null,
    /** 2.1.4: module current status normal / soft / partial / hard ("" for modules not installed from 2.1.4 onward) */
    val moduleMode: String = "",
    /** alpha.32: explainer dialog saying this phone has a third-party Shizuku-compatible build (its launcher crashes the injection process, autolaunch does not help either) */
    val shizukuCompatAsk: Boolean = false,
    val logMsg: String = "",
    val liveMsg: String = "",
    /** Status-line performance summary and expanded details (during realtime AI voice conversion) */
    val livePerf: String = "",
    val livePerfDetail: String = "",
    /** latency-help: status-line "smooth / slow" (null = no inference data) and whether to show latency numbers (advanced setting "show latency value") */
    val livePerfFluent: Boolean? = null,
    val showLatNum: Boolean = true,
    val qqSelfTest: String = "",
    /** Injection target package name */
    val qqInjectTarget: String = com.taocrypt.micmask.inject.MicInjector.DEFAULT_TARGET,
    /** Shizuku status text */
    val qqShizuku: String = "",
    /** Most recent injection status */
    val qqInjectMsg: String = "",

    // ---------------- v2: online model repos ----------------
    val repoUrl: String = "",
    /** Multiple model repos (merged in order; for same-name voices/timbres/files the earlier repo wins), with remark names and switches */
    val repos: List<RepoEntry> = emptyList(),
    val repoModels: List<com.taocrypt.micmask.repo.ModelRepo.RModel> = emptyList(),
    /** Top-level previewSource of the model repo list (preview original audio); null if absent */
    val repoPreviewSource: com.taocrypt.micmask.repo.VoicePreview.Source? = null,
    val repoLoading: Boolean = false,
    val repoMsg: String = "",
    /** Number of voices/timbres obtained by the most recent successful model-list fetch in this run (>0 shows a prominent completion hint on the settings page "model repos"; cleared when a new fetch starts) */
    val repoDoneCount: Int = 0,
    /** Whether the most recent model-repo fetch succeeded (including partial repo failures and empty repos); false while loading / on total failure / when unconfigured (used by the alpha92 repo_list slot) */
    val repoOk: Boolean = false,
    /** AI page model-repo category tab: female / male / other */
    val repoTab: String = "female",
    /** AI page model repos: search term, optionally only one repo (address, empty = all) */
    val repoQuery: String = "",
    val repoFilter: String = "",
    /** Voice/timbre id currently downloading (null = idle) */
    val dlId: String? = null,
    val dlProgress: Float = 0f,
    val dlName: String = "",
    /** Loudspeaker mode: without Shizuku authorization, voice conversion and voice packs play out of the speaker instead and the sound card is disabled */
    val speakerMode: Boolean = false,
    /** The user chose normal mode (not via Shizuku) */
    val forceNormal: Boolean = false,
    /** Run mode chose ROOT (via su, not Shizuku) */
    val rootMode: Boolean = false,
    /** System-permission mode is in effect (the app is a priv-app and the user selected it) */
    val privMode: Boolean = false,
    /** The app itself has been granted MODIFY_AUDIO_ROUTING (system-permission module installed); when false the UI does not show system-permission mode */
    val privAvail: Boolean = false,
    /** In-process audio feeding (module Zygisk part) available: MICMASK_ZYGISK environment variable + /dev/micmask shared channel */
    val zygAvail: Boolean = false,
    /** The user enabled in-process audio feeding */
    val zygMode: Boolean = false,
    /** Allowlist of target apps for in-process audio feeding */
    val zygTargets: Set<String> = emptySet(),
    /** round10: ordinary audio shared in, waiting for the user to choose "file voice conversion / add to sound pack" */
    val shareAudioAsk: List<Uri> = emptyList(),
    /** round10: apps in the allowlist that are running and were started before being allowlisted (a restart is needed to take effect) */
    val zygRestart: List<String> = emptyList(),
    /** Record-and-convert (loudspeaker mode): converting / progress / result */
    val clipBusy: Boolean = false,
    val clipStage: String = "",
    val clipProgress: Float = 0f,
    val clipFile: File? = null,
    val clipSeconds: Float = 0f,
    /** Total size of TTS files in the repo (0 = the repo has no TTS) */
    val repoTtsSize: Long = 0L,
    /** Advanced-parameter expansion on the synthesis-parameters page */
    val ttsAdvanced: Boolean = false,
    /** Monitor playback / realtime preview listening */
    val liveMonitor: Boolean = false,
    /** Effect-chain parameters (FxChain.P_*) and the current preset name */
    val fx: List<Float> = com.taocrypt.micmask.inject.FxChain.neutral().toList(),
    val fxPreset: String = "Original",
    /** 0=AI 1=pitch 2=sound card: the three modes are independent (pitch and effect parameters do not affect each other) */
    val liveMode: Int = 0,
    val pitchSemis: Float = 0f,
    val aiSemis: Float = 0f,
    /** Output volume gain in dB (realtime voice conversion), one copy each for AI / normal */
    val aiGain: Float = 0f,
    val pitchGain: Float = 0f,
    /** AI realtime advanced: tier 0 auto/1 standard/2 power-saving, silence threshold in dB, feature/synthesis threads */
    val aiTier: Int = 0,
    val aiGate: Float = LiveRvc.GATE_DB,
    val aiFeatTh: Int = 3,
    val aiSynTh: Int = 4,
    val liveFloat: Boolean = false,
    val fxCard: List<Float> = com.taocrypt.micmask.inject.FxChain.neutral().toList(),
    val fxCardPreset: String = "Original",
    /** after-211: source of post effects for AI realtime voice conversion (AiPostFx.NONE/NORMAL/CARD) and the last source restored by the floating-window switch */
    val aiPostFx: Int = 0,
    val aiPostFxLast: Int = 1,
    /** User-saved presets: mode(1/2) -> list */
    val userPresets: Map<Int, List<UserPreset>> = emptyMap(),
    /** Recording-preview countdown (seconds, 0 = idle) */
    val previewLeft: Int = 0,
    /** Recording-preview stage: 0 idle 1 recording 2 converting (waiting for the conversion tail) 3 playing; at stage 3 previewLeft is the remaining seconds */
    val previewPhase: Int = 0,
    /** Currently shown on the voice-conversion page: 0=AI 1=pitch */
    val voiceTab: Int = 0,
    // ---------------- Voice packs ----------------
    val sounds: List<SoundBoard.Sound> = emptyList(),
    val repoSounds: List<com.taocrypt.micmask.repo.ModelRepo.RSound> = emptyList(),
    /** Material id currently playing */
    val sfxPlaying: String? = null,
    val sfxGain: Float = 0.8f,
    val sfxLoop: Boolean = false,
    /** Also play out loud while feeding audio (device speaker / current output): one switch each for sound packs and local audio, off by default */
    val sfxMonFx: Boolean = false,
    val sfxMonLocal: Boolean = false,
    /** Import/download-in-progress hint (empty = idle) */
    val sfxBusy: String = "",
    /** round6: repo material id currently downloading and its progress (-1 = unknown size / not started) */
    val sfxDlId: String? = null,
    val sfxDlPct: Int = -1,
    /** Voice page category: 0=effect packs 1=local audio */
    val sfxTab: Int = 0,
    /** Sound-effect multi-select: null = not multi-selecting */
    val sfxSel: Set<String>? = null,
    /** Tapping "rename" on the multi-select bar -> the corresponding group's card pops up an edit dialog */
    val sfxRename: String? = null,
    /** Material id being previewed in-page (via the speaker) */
    val sfxPreview: String? = null,
    /** Preset/effect-pack card grid (true) or list */
    val gridLayout: Boolean = true,
)

private typealias FxChain = com.taocrypt.micmask.inject.FxChain
const val GAIN_MIN = -24f
const val GAIN_MAX = 24f

class MainViewModel(app: Application) : AndroidViewModel(app) {

    companion object {
        /** phone15: readme file name inside a voice/timbre export pack */
        const val VOICE_MANIFEST = "micmask-voice.json"
        /** Benchmark configuration-scheme code (changes in sync with RvcCalSettings s3 / RvcTuner.CAL_LOGIC_PINNED); when changed, clear the old benchmark summary once at startup */
        const val CAL_EPOCH = "s3-cal2"
        /** latency-help: advanced setting "show latency value" */
        const val KEY_SHOW_LAT_NUM = "show_latency_num"
        /** Maximum file voice-conversion duration (seconds): whole-segment inference memory grows with duration; block before decoding once exceeded */
        const val MAX_FILE_SEC = 600
        /** round10 share dispatch: model files (same recognition as the original model import) / ordinary audio / other known non-audio extensions */
        val SHARE_MODEL_EXT = setOf("onnx", "zip", "index", "bin", "pth")
        val SHARE_AUDIO_EXT = setOf("mp3", "wav", "m4a", "ogg", "oga", "opus", "flac", "aac", "amr", "wma", "3gp", "3ga", "mp4", "webm", "mka", "aif", "aiff", "caf", "slk", "silk")
        val SHARE_KNOWN_OTHER = setOf("txt", "json", "pdf", "apk", "jpg", "jpeg", "png", "gif", "webp", "doc", "docx", "7z", "rar")
        /** Number of result-history entries kept (in-app copies, LRU) */
        const val MAX_RESULTS = 30
        @Volatile var current: MainViewModel? = null
        /** No model repo built in: the user fills in a repo they are entitled to use in Settings */
        const val DEFAULT_REPO = ""
        /** Repo list: new key repos (JSON); if absent, fall back to alpha41's repoUrls or the older single repoUrl */
        fun loadRepos(ctx: android.content.Context): List<RepoEntry> {
            val sp = Prefs.main(ctx)
            sp.getString("repos", null)?.let { js -> runCatching {
                val a = org.json.JSONArray(js)
                return (0 until a.length()).map { a.getJSONObject(it) }
                    .map { RepoEntry(it.optString("url"), it.optString("name"), it.optBoolean("on", true)) }.filter { it.url.isNotBlank() }
            } }
            val l = sp.getString("repoUrls", null)?.split('\n') ?: listOf(sp.getString("repoUrl", null).orEmpty())
            val legacy = l.map { it.trim() }.filter { it.isNotEmpty() }.distinct().map { RepoEntry(it) }
            // fork: belum pernah mengatur repo -> semai repo resmi + repo backup fork
            return PresetRepos.seeded(legacy)
        }
        /**
         * Loudspeaker playback duration (seconds) when triggered **automatically** by accessibility.
         *
         * Manual actions always use "tap once, play once" ([playPendingNow]) and do not use this value.
         * It is only needed for accessibility auto-triggering: the user may not have
         * switched to QQ yet, so the sound must linger a while to give time to press and hold to talk.
         */
        const val QQ_LOOP_SEC = 12
    }

    private val ctx: Context get() = getApplication()

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var engine: VcEngine? = null
    private var ttsEngine: TtsEngine? = null
    private var pendingSrc: Uri? = null
    private var pending16k: FloatArray? = null
        set(v) { field = v; _srcWave.value = v?.let { AudioIo.waveOf(it) } }
    /** Waveform thumbnail of the file voice-conversion input */
    private val _srcWave = MutableStateFlow<FloatArray?>(null)
    val srcWave: StateFlow<FloatArray?> = _srcWave.asStateFlow()

    private val recorder = Recorder(app)

    private val prefs = Prefs.main(ctx)

    init {
        calEpochCleanup()
        // The external data directory exists but cannot be written to (broken ownership): log one line per launch, prompt only once
        Thread({ runCatching { ExtDirCheck.onAppStart(ctx)?.let { msg ->
            // Pop a system long Toast directly (not via state.toast: during initialization another place's whole-state copy may overwrite it, and the prompt is given only once)
            android.os.Handler(android.os.Looper.getMainLooper()).post { android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_LONG).show() }
        } }.onFailure { L.w("External data directory check failed: ${it.javaClass.simpleName}: ${it.message}") } }, "ext-dir-check").start()
        // uiround2: the quick-settings tile "realtime voice conversion" brightens/dims in sync with the conversion switch
        viewModelScope.launch {
            var last: Boolean? = null
            state.collect { st -> if (st.liveOn != last) { last = st.liveOn; LiveTileService.requestUpdate(ctx) } }
        }
        // Audio relay: the receiving-end injection reuses the realtime conversion target app and recording source
        com.taocrypt.micmask.link.LinkHub.init(ctx)
        com.taocrypt.micmask.link.LinkHub.vcEngineFactory = { linkVcEngine() }
        // P3 quick recording: files handed back by the floating window are handled according to the caller
        viewModelScope.launch { QuickRec.result.collect { r -> if (r != null) { QuickRec.result.value = null; onQuickRec(r) } } }
        // Protocol revision 2 (E8): paired devices (computers) may view / switch this device's voice/timbre (the phone switch "allow paired devices to switch this device's voice/timbre" is off by default; when off this point is never reached)
        com.taocrypt.micmask.link.LinkHub.voiceCtl = linkVoiceCtl()
        // Round 6: node "noise reduction follows this device"; the requester hands this device's voiceprint threshold to the node
        com.taocrypt.micmask.link.LinkHub.localDenoise = { aiDnIn() }
        com.taocrypt.micmask.link.LinkHub.vcVoiceprint = {
            val d = if (vpOn()) Voiceprint.load(ctx) else null
            d?.let { com.taocrypt.micmask.link.MmVcVp(true, vpThr(), it.emb) }
        }
        com.taocrypt.micmask.link.LinkHub.targetProvider = {
            liveTarget() to (if (_state.value.liveAec) android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION else android.media.MediaRecorder.AudioSource.MIC)
        }
        // When realtime conversion starts the engine benchmarks/reads the cache and records the result on the current voice/timbre (temporary auto-downgrade results are not recorded)
        com.taocrypt.micmask.inject.MicInjector.onBench = { r ->
            val v = _state.value.liveVoice
            // "Vocoder preparing" is a temporary summary after a hot voice/timbre switch (ORT full graph sounds first); record only the final summary once NEON/NPU is in place
            if (v.isNotEmpty() && !r.contains("auto") && !r.contains("preparing") && _state.value.voicePending.isEmpty()) {
                ctx.getSharedPreferences("live", 0).edit().putString("bench_$v", r).apply()
                _state.value = _state.value.copy(liveBench = r)
            }
        }
        // round7 R1: the injection process reports inference loading stuck -> restart the injection process and restart AI voice conversion (auto-retry only once; stop and prompt if it keeps hanging)
        com.taocrypt.micmask.inject.MicInjector.onEngineStuck = {
            if (_state.value.liveOn && _state.value.liveAi) {
                val again = System.currentTimeMillis() - lastStuckMs < 120_000L
                lastStuckMs = System.currentTimeMillis()
                L.w("UI inference loading stuck: restarting injection process${if (again) " (second time within 2 minutes, voice change will not restart automatically again)" else " and restart voice change"}")
                _state.value = _state.value.copy(liveOn = false, liveMsg = tr("Inference got stuck, restarting the injection service…"))
                Thread {
                    com.taocrypt.micmask.inject.MicInjector.recycleStuck(ctx, "Inference loading stuck, App automatically restarting the injection process")
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        LiveService.stop(ctx)
                        if (!again && !_state.value.liveOn) toggleLive()
                        else _state.value = _state.value.copy(liveMsg = tr("Inference got stuck repeatedly and was stopped: use \"Stop injection\" in Settings, try again, and export logs to report it"))
                    }
                }.start()
            }
        }
        // alpha.32: shell lacks MODIFY_AUDIO_ROUTING (the ROM disallows Shizuku / adb injection) -> show an explainer; afterwards tapping Start in the same mode on the same device shows it directly without starting injection
        com.taocrypt.micmask.inject.MicInjector.onShellNoRoute = {
            _state.value = _state.value.copy(shellNoRouteAsk = true)
        }
        // alpha.32: third-party Shizuku-compatible build. Just detected -> prompt to tap once more (next time use autolaunch); if autolaunch also fails -> show an explainer
        com.taocrypt.micmask.inject.MicInjector.onShizukuCompat = { blocked ->
            _state.value = if (blocked) _state.value.copy(shizukuCompatAsk = true)
                else _state.value.copy(liveMsg = tr("Third-party Shizuku compatible build detected: MicMask will now start the injection process by itself. Please tap Start again"))
        }
        // Loudspeaker echo (two devices playing out loud with mics on at once -> the other side's sound is picked up by the mic, converted and sent back, getting shriller and shriller): prompt at most once per conversion, can be dismissed with "don't remind again"
        com.taocrypt.micmask.inject.MicInjector.onEchoRisk = {
            if (prefs.getBoolean("echo_hint_off", false)) L.i("UI speaker echo hint: do-not-show-again already set, not showing")
            else {
                L.i("UI speaker echo hint")
                // Dialogs are only visible while the app is in the foreground; Toasts are also visible from the floating window / background
                _state.value = _state.value.copy(echoAsk = true, toast = tr("Speaker echo: the other person's voice is picked up by your mic, voice-changed and sent back (getting higher and higher). Please use headphones, or turn off the monitor and raise the silence threshold"))
            }
        }
        // round7 N14: model file corrupted (ORT parse failure) -> locally rename this copy to .bad; for base models show "missing base model" to guide redownloading
        com.taocrypt.micmask.inject.MicInjector.onModelCorrupt = { name ->
            val f = ModelStore.locate(ctx, name)
            val ok = f?.let { runCatching { it.renameTo(File(it.path + ".bad")) }.getOrDefault(false) } ?: false
            L.w("UI model file corrupted: $name ${if (f == null) " (file not found on this device)" else if (ok) "renamed to ${f.name}.bad" else "rename failed"}")
            val base = name == ModelStore.HUBERT || name == ModelStore.RMVPE
            _state.value = _state.value.copy(toast = tr("Model file is corrupted: {0}. Please download it again from the model repository", name), baseMissDialog = base || _state.value.baseMissDialog)
            runCatching { refreshModels() }
        }
        // fork: normal mode removed -- force_normal in storage is migrated to Shizuku wholesale (root_mode kept)
        val storedNormal = prefs.getBoolean("force_normal", false)
        val storedRoot = prefs.getBoolean("root_mode", false)
        val (effNormal, effRoot) = PermModePolicy.effective(storedNormal, storedRoot)
        com.taocrypt.micmask.inject.MicInjector.forceNormal = effNormal
        com.taocrypt.micmask.inject.MicInjector.rootMode = effRoot
        if (effNormal != storedNormal || effRoot != storedRoot) {
            prefs.edit().putBoolean("force_normal", effNormal).putBoolean("root_mode", effRoot).apply()
            L.i("fork: permission mode migration force_normal=$storedNormal->$effNormal root_mode=$storedRoot->$effRoot")
        }
        val privAvail = com.taocrypt.micmask.inject.MicInjector.privGranted(ctx)
        if (privAvail) {
            // System permission first detected (module just flashed) and normal mode not selected: switch to system-permission mode automatically; afterwards the user's choice wins
            if (!prefs.contains("priv_mode") && !com.taocrypt.micmask.inject.MicInjector.forceNormal) {
                prefs.edit().putBoolean("priv_mode", true).apply()
                L.i("System permission detected (MODIFY_AUDIO_ROUTING granted), automatically enabling system permission mode")
            }
            com.taocrypt.micmask.inject.MicInjector.privMode = prefs.getBoolean("priv_mode", false) && !com.taocrypt.micmask.inject.MicInjector.forceNormal
        }
        if (com.taocrypt.micmask.inject.MicInjector.rootMode && !com.taocrypt.micmask.inject.MicInjector.forceNormal && !com.taocrypt.micmask.inject.MicInjector.privMode)
            Thread { com.taocrypt.micmask.inject.MicInjector.checkRoot(); android.os.Handler(android.os.Looper.getMainLooper()).post { refreshInjectState() } }.start()
        // In-process audio feeding (module Zygisk part): auto-enable the first time availability is detected (the allowlist is empty by default and only truly takes effect once a target app is chosen); afterwards the user's choice wins
        val zygAvail = com.taocrypt.micmask.inject.MicInjector.zygAvailable()
        if (zygAvail && !prefs.contains("zyg_mode")) {
            prefs.edit().putBoolean("zyg_mode", true).apply()
            L.i("In-process audio feed from the MicMask module detected (Zygisk ${com.taocrypt.micmask.inject.MicInjector.zygiskVersion()}), enabled automatically; takes effect after target apps are selected")
        }
        com.taocrypt.micmask.inject.MicInjector.zygMode = prefs.getBoolean("zyg_mode", false)
        com.taocrypt.micmask.inject.MicInjector.zygTargets = prefs.getStringSet("zyg_targets", emptySet())?.toSet() ?: emptySet()
        com.taocrypt.micmask.inject.MicInjector.zygModuleMismatch?.let { L.w("MicMask module: $it (status: ${com.taocrypt.micmask.inject.ShmSink.status().replace('\n', ' ')})") }
        if (com.taocrypt.micmask.inject.MicInjector.zygMode && !zygAvail) L.w("In-process audio feed enabled but unavailable: ${com.taocrypt.micmask.inject.MicInjector.zygUnavailableWhy()}, falling back to AudioPolicy injection during voice change")
        if (zygAvail) Thread { com.taocrypt.micmask.inject.MicInjector.pushZygTargets()?.let { L.w("In-process audio feed: whitelist sync failed: $it") } }.start()
        // round11: allowlists chosen by old versions have no "added-at" time -> record 0 (time unknown, treated as already in effect, no restart prompt; only newly added targets that are not yet hooked in prompt)
        run { val m = zygAddedAt(); val miss = com.taocrypt.micmask.inject.MicInjector.zygTargets - m.keys; if (miss.isNotEmpty()) { miss.forEach { m[it] = 0L }; saveZygAddedAt(m) } }
        _state.value = _state.value.copy(zygAvail = zygAvail, zygMode = com.taocrypt.micmask.inject.MicInjector.zygMode, zygTargets = com.taocrypt.micmask.inject.MicInjector.zygTargets)
        // 2.1.4: all launcher (HOME) apps on this device -> hard-reject in-process audio feeding; module anti-hang boot self-rescue: if there are unread self-rescue events, show a prompt
        runCatching {
            val home = android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME)
            com.taocrypt.micmask.inject.ZygDeny.homePkgs = ctx.packageManager.queryIntentActivities(home, android.content.pm.PackageManager.MATCH_ALL)
                .map { it.activityInfo.packageName }.filter { it != ctx.packageName }.toSet()
        }
        com.taocrypt.micmask.inject.ZygDeny.rejected(com.taocrypt.micmask.inject.MicInjector.zygTargets).takeIf { it.isNotEmpty() }
            ?.let { L.w("In-process audio feed: the whitelist contains critical system processes, the module will not load: ${it.joinToString()}") }
        runCatching {
            val mm = com.taocrypt.micmask.inject.ModuleRescue.mode(ctx)
            _state.value = _state.value.copy(moduleMode = mm, moduleRescue = com.taocrypt.micmask.inject.ModuleRescue.pending(ctx))
            if (mm.isNotEmpty() && mm != "normal") L.w("MicMask module current state: $mm (anti-bootloop self-rescue degraded; can be restored under Settings → Run mode → Module rescue)")
        }
        // round11: in-process audio feeding is on but the module does not match the app -> prompt once at startup
        if (com.taocrypt.micmask.inject.MicInjector.zygMode) com.taocrypt.micmask.inject.MicInjector.zygModuleMismatch?.let { _state.value = _state.value.copy(toast = it) }
        com.taocrypt.micmask.inject.MicInjector.recCompat = prefs.getBoolean("rec_compat", false)
        com.taocrypt.micmask.inject.MicInjector.loadScope(prefs)
        // exitstuck: an injection process left behind by the previous app process (one-tap cleanup / force-stopped) is orphaned; check and clean it up at startup
        com.taocrypt.micmask.inject.MicInjector.startupSweep(ctx)
        _state.value = _state.value.copy(forceNormal = com.taocrypt.micmask.inject.MicInjector.forceNormal, rootMode = com.taocrypt.micmask.inject.MicInjector.rootMode,
            privMode = com.taocrypt.micmask.inject.MicInjector.privMode, privAvail = privAvail)
        // Toasts are shown by the ViewModel directly with a system Toast, so they are visible while the app is in the background (floating-window operations)
        viewModelScope.launch {
            _state.collect { st -> st.toast?.let { msg ->
                android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show()
                _state.value = _state.value.copy(toast = null)
            } }
        }
        _state.value = _state.value.copy(liveAec = ctx.getSharedPreferences("live", 0).getBoolean("aec", true), liveBench = "",
            repos = loadRepos(ctx), repoUrl = loadRepos(ctx).firstOrNull { it.on }?.url ?: DEFAULT_REPO)
        refreshModels()
        runCatching {
            val spec = DeviceProfile.detect(ctx)
            val devSummary = DeviceProfile.formatSummary(spec)
            _state.value = _state.value.copy(
                permBlocked = !com.taocrypt.micmask.inject.MicInjector.shizukuPermitted(),
                wizardDeviceInfo = devSummary,
            )
            val ready = ModelStore.status(ctx).ready && ModelStore.voices(ctx).isNotEmpty()
            if (EssentialWizard.shouldShow(ready, prefs.getBoolean("essential_wizard_done", false))) {
                val phase = EssentialWizard.initialPhase(ready)
                _state.value = _state.value.copy(essentialWizard = true, wizardPhase = phase, wizardModelsReady = ready)
            }
        }
        migrateRoutingOnce()
        runCatching { restoreLiveFloat() }
        // The old standalone floating ball (FloatingPlayService) has merged into the voice-conversion floating window: close it if still open after an upgrade
        runCatching { if (FloatingPlayService.running) FloatingPlayService.toggle(ctx, false) }

        val s = _state.value
        _state.value = s.copy(
            pitchShift = readPitchPref(),
            indexRate = prefs.getFloat("indexRate", 0.3f),
            protect = prefs.getFloat("protect", 0.33f),
            sid = prefs.getInt("sid", 0),
            overlap = prefs.getInt("overlap", 64),
            useIndex = prefs.getBoolean("useIndex", true),
            threads = prefs.getInt("threads", 0),
            ttsLang = prefs.getString("ttsLang", "zh") ?: "zh",
            ttsSpeed = prefs.getFloat("ttsSpeed", 1.0f),
            ttsTemperature = prefs.getFloat("ttsTemperature", 1.0f),
            ttsTopK = prefs.getInt("ttsTopK", 15),
            ttsTopP = prefs.getFloat("ttsTopP", 1.0f),
            ttsRepetition = prefs.getFloat("ttsRepetition", 1.35f),
            qqAutoSend = prefs.getBoolean("qqAutoSend", false),
            // Default to loudspeaker playback: the headset path was disproven by measurement (a headset mic cannot pick up speaker sound)
            qqHeadsetMode = prefs.getBoolean("qqHeadsetMode", false),
        )
        // bind() first restores the "last pending voice" from qq_pending.txt,
        // then overwrites armed with the switch in prefs (prefs is the sole source of truth for switches).
        VoiceSender.bind(ctx)
        VoiceSender.setArmedState(_state.value.qqAutoSend)
        // bind() may have restored the last synthesized pending voice from disk -> sync it into the UI,
        // otherwise the UI shows "no pending voice yet" while one actually exists internally (tapping the button does nothing).
        _state.value = _state.value.copy(qqPendingName = VoiceSender.pendingFile?.name)
        // ⚠️ Must subscribe to playback state: loop playback auto-stops on a Handler timer,
        // without the callback the UI stays on "playing out loud" and the "start sending" button stays unclickable.
        VoiceSender.injectTarget = prefs.getString("qqInjectTarget", null)
            ?: com.taocrypt.micmask.inject.MicInjector.DEFAULT_TARGET
        VoiceSender.applyRoute(
            if (prefs.getBoolean("qqInjectMode", false)) VoiceSender.Route.INJECT
            else if (prefs.getBoolean("qqHeadsetMode", false)) VoiceSender.Route.HEADSET
            else VoiceSender.Route.SPEAKER
        )
        _state.value = _state.value.copy(
            qqInjectMode = prefs.getBoolean("qqInjectMode", false),
            qqInjectTarget = VoiceSender.injectTarget,
        )
        refreshInjectState()
        _state.value = _state.value.copy(qqFloating = FloatingPlayService.running)
        refreshHeadsetState()
        VoiceSender.onState = { st ->
            viewModelScope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
                _state.value = _state.value.copy(
                    qqPlaying = st == VoiceSender.State.PLAYING,
                    qqPendingName = VoiceSender.pendingFile?.name,
                    // Re-read the device name when playback starts/ends: getRoutedDevice() resolves asynchronously,
                    // a synchronous read would get "unknown".
                    qqLastOutput = VoiceSender.lastOutputName,
                    qqBlockedByHeadset = VoiceSender.lastBlockedByHeadset,
                    qqHeadsetOn = VoiceSender.hasHeadset(ctx),
                    qqHeadsetName = VoiceSender.headsetName(ctx),
                    qqInjectMsg = VoiceSender.injectMessage,
                )
            }
        }
        refreshModels()
        refreshTtsModels()
        refreshLibrary()
        // Full package: on first launch unpack the models in the APK into the working directory so users can use them right after installing.
        // The lite package has no models/ in assets, so this returns immediately.
        startAutoImport()
        restoreLastRecording()
        autoRunIfRequested()
        loopTestIfRequested()
        ttsAutoRunIfRequested()
        viewModelScope.launch {
            recorder.state.collect { r ->
                _state.value = _state.value.copy(
                    recording = r.recording,
                    recElapsedMs = r.elapsedMs,
                    recLevel = r.level,
                    recPeakLevel = r.peakLevel,
                    recSampleRate = r.sampleRate,
                )
            }
        }
    }

    /**
     * One-time routing migration (version 2).
     *
     * Background: v1's default routing was `qqHeadsetMode = true` ("headset as virtual mic"),
     * but that path was later disproven by measurement** (a headset mic cannot pick up speaker sound -> QQ records silence).
     * And `getBoolean(key, false)` on an existing key reads the old value `true` directly,
     * so **upgraded existing users stayed on the deprecated headset mode**, showing as "no sound at all in QQ".
     *
     * Do a hard migration here: reset routing to loudspeaker playback only the first time v2 runs.
     * Afterwards a manual switch back to headset is respected (with a UI warning that "QQ will record silence in this mode").
     */
    private fun migrateRoutingOnce() {
        val v = prefs.getInt("routeMigrated", 0)
        if (v >= 2) return
        prefs.edit()
            .putBoolean("qqHeadsetMode", false)
            .putInt("routeMigrated", 2)
            .apply()
        L.i("Route migration v1->v2: qqHeadsetMode forced to false (speaker), old value=$v")
    }

    // ------------------------------------------------ Auto-import models on first launch

    /**
     * Unpack the models bundled in the APK into the external private directory.
     *
     * Run on a background IO thread -- a 910 MB copy would ANR the UI thread directly.
     * Files that already exist with matching size are skipped, so the second launch is instantaneous.
     */
    private fun startAutoImport() {
        if (!ModelStore.hasBundledModels(ctx) && !TtsAssetStore.hasBundledModels(ctx)) return
        if (_state.value.importing) return

        viewModelScope.launch {
            _state.value = _state.value.copy(importing = true, importDone = 0,
                importTotal = 0, importName = tr("Preparing…"))
            val copied = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val n1 = ModelStore.ensureExtractedFromAssets(ctx) { d, t, n ->
                        _state.value = _state.value.copy(
                            importDone = d, importTotal = t, importName = n)
                    }
                    val n2 = TtsAssetStore.ensureExtractedFromAssets(ctx) { d, t, n ->
                        _state.value = _state.value.copy(
                            importDone = d, importTotal = t, importName = n)
                    }
                    n1 + n2
                }.getOrElse { t ->
                    L.w("Automatic model import failed: ${t.message}")
                    -1
                }
            }
            L.i("Automatic import done: copied=$copied")
            _state.value = _state.value.copy(importing = false, importName = "")
            refreshModels()
            refreshTtsModels()
            if (copied > 0) {
                _state.value = _state.value.copy(toast = tr("Models imported automatically ({0} files)", copied))
            } else if (copied < 0) {
                _state.value = _state.value.copy(error = tr("Automatic model import failed. Check storage space and try again"))
            }
        }
    }

    /**
     * Import models chosen from the phone: either a model zip, or several .onnx/.bin files selected directly.
     * Only the four file names in ModelStore are accepted, written to the internal private directory (write .part first, then rename).
     */
    private var compat = 0
    private val importAliases = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** Voice/timbre configuration carried in the import pack (voice id -> config); handled by vcfgImportDone after import */
    private val importCfgs = java.util.concurrent.ConcurrentHashMap<String, VoiceTune>()
    /** Imported configuration awaiting the user's overwrite decision */
    private val importCfgPending = java.util.concurrent.ConcurrentHashMap<String, VoiceTune>()
    private var compatErr: String? = null
    private var pthOk = 0
    private var idxOk = 0
    /** Actual retained entry count per .index in this import, spliced into the import-completion hint */
    private val idxNotes = mutableListOf<String>()
    private var mv2b = Mv2Batch()
    fun importModelFiles(uris: List<Uri>) {
        if (uris.isEmpty() || _state.value.importing) return
        val known0 = (ModelStore.required + ModelStore.optional + ModelStore.FCPE).toSet()
        // phone15: a voice/timbre retrieval index (<voice>_stream_index.bin) is also recognized; export packs carry it (previously only obtainable via .index conversion)
        val known = object : AbstractSet<String>() { override val size get() = known0.size; override fun iterator() = known0.iterator(); override fun contains(element: String) = element in known0 || ModelStore.VOICE_RE.matches(element) || ModelStore.INDEX_RE.matches(element) || ModelStore.MV2_RE.matches(element) }
        // Repeated downloads in a browser/cloud drive rename files to things like "hubert_dyn8 (1).onnx" or "rmvpe_q8-1.onnx"; recognize them by base file name
        val dupSuffix = Regex("""(?:\s*[（(]\d{1,3}[)）]|[-_ ]\d{1,3}|\s+copy)$""", RegexOption.IGNORE_CASE)
        fun canon(name: String): String {
            if (name in known) return name
            val ext = name.substringAfterLast('.', "")
            val stem = name.substringBeforeLast('.')
            val cand = (stem.replace(dupSuffix, "") + if (ext.isEmpty()) "" else ".$ext").trim()
            return known0.firstOrNull { it.equals(cand, ignoreCase = true) || it.equals(name, ignoreCase = true) }
                ?.also { if (it != name) L.i("Import: $name recognized as $it") } ?: name
        }
        viewModelScope.launch {
            _state.value = _state.value.copy(importing = true, importDone = 0,
                importTotal = known.size, importName = tr("Reading…"))
            val result = kotlinx.coroutines.withContext(Dispatchers.IO) {
                runCatching {
                    val dir = ModelStore.internalDir(ctx).also { it.mkdirs() }
                    var n = 0
                    compat = 0; compatErr = null; pthOk = 0; idxOk = 0; idxNotes.clear(); importAliases.clear(); importCfgs.clear()
                    val pthVids = ArrayList<String>(); val indexUris = ArrayList<Pair<Uri, String>>(); var pthTried = 0
                    mv2b = Mv2Batch()   // round5: MeanVC2 files (realtime bundle / speaker encoder) are also recognized
                    val mv2Tick = { nm: String, nb: Long -> _state.value = _state.value.copy(importName = "$nm · ${nb shr 20} MB") }
                    fun save(name: String, input: java.io.InputStream) {
                        _state.value = _state.value.copy(importName = name)
                        val dst = File(dir, name)
                        writeAtomic(dst) { tmp ->
                            tmp.outputStream().use { input.copyTo(it, 1 shl 20) }
                            if (name.endsWith(".onnx", true)) ModelCheck.onnxProblem(tmp)?.let { why ->
                                L.w("Import: $name verification failed ($why, ${tmp.length()} bytes)")
                                throw java.io.IOException(tr("{0} is incomplete or corrupted. Please download it again from the model repository", name))
                            }
                            // MeanVC2 voiceprint voice/timbre (the <voice>_mv2.emb in an export pack): must be exactly 256 numbers, otherwise rejected
                            if (ModelStore.MV2_RE.matches(name)) runCatching { MeanVc2Live.readEmb(tmp) }.onFailure { why ->
                                L.w("Import: $name is not a valid voiceprint file (${why.message})")
                                throw java.io.IOException(tr("{0} is not a valid voiceprint file", name))
                            }
                        }
                        ModelStore.dropExternal(ctx, name, "import")
                        n++
                        _state.value = _state.value.copy(importDone = n)
                    }
                    for (u in uris) {
                        val disp = queryName(u) ?: u.lastPathSegment.orEmpty()
                        val base = canon(disp.substringAfterLast('/'))
                        if (base.lowercase().endsWith(".zip")) {
                            ctx.contentResolver.openInputStream(u)!!.use { raw ->
                                java.util.zip.ZipInputStream(raw.buffered(1 shl 20)).use { z ->
                                    while (true) {
                                        val e = z.nextEntry ?: break
                                        val en = canon(e.name.substringAfterLast('/'))
                                        if (!e.isDirectory && en == VOICE_MANIFEST) {
                                            // phone15: readme of a voice/timbre export pack -> remember the display name and apply it after import (do not overwrite a name already set locally)
                                            runCatching {
                                                val j = org.json.JSONObject(String(z.readBytes().let { b -> if (b.size > 65536) b.copyOf(65536) else b }, Charsets.UTF_8))
                                                val vid = j.optString("voice"); val nm = j.optString("name")
                                                if (vid.isNotBlank() && nm.isNotBlank()) importAliases[vid] = nm
                                                // Per-voice/timbre configuration: an export pack may carry that voice's configuration (config field; old export packs do not have it)
                                                if (vid.isNotBlank()) j.optJSONObject("config")?.let { c -> VoiceCfg.decode(c.toString())?.let { importCfgs[vid] = it } }
                                            }
                                        } else if (!e.isDirectory && en in known) save(en, z)
                                        else if (!e.isDirectory && mv2ImportEntry(e.name, z, mv2b, mv2Tick)) { n++; _state.value = _state.value.copy(importDone = n) }
                                    }
                                }
                            }
                        } else if (base in known) {
                            ctx.contentResolver.openInputStream(u)!!.use { save(base, it) }
                        } else if (Mv2Import.identify(disp) != null) {
                            ctx.contentResolver.openInputStream(u)!!.use { mv2ImportEntry(disp, it, mv2b, mv2Tick) }
                            n++; _state.value = _state.value.copy(importDone = n)
                        } else if (base.lowercase().endsWith(".onnx")) {
                            // Compatibility mode: RVC ONNX exported by w-okada voice-changer; land it on disk and check first, then rename to <voice>_stream_compat.onnx
                            val tmp = File(dir, "compat_import.part")
                            _state.value = _state.value.copy(importName = base)
                            ctx.contentResolver.openInputStream(u)!!.use { i -> tmp.outputStream().use { i.copyTo(it, 1 shl 20) } }
                            val why = ModelStore.checkCompatOnnx(tmp)
                            if (why != null) { tmp.delete(); L.w("Compat import $base failed: $why"); compatErr = "$base：$why"; continue }
                            val vid = base.substringBeforeLast('.').replace(Regex("[^\\p{L}\\p{N}-]+"), "_").replace("_stream", "").trim('_').ifEmpty { "compat" }
                            val dst = File(dir, "${vid}_stream_compat.onnx")
                            dst.delete()
                            if (!tmp.renameTo(dst)) throw java.io.IOException(tr("Rename failed: {0}", dst.name))
                            L.i("Compat mode import $base → ${dst.name}")
                            n++; compat++
                            _state.value = _state.value.copy(importDone = n)
                        } else if (base.lowercase().endsWith(".pth")) {
                            // Import RVC .pth directly on the phone: template + weight recipe + calibration quantization (PthConvert), generating standard/power-saving streaming models
                            pthTried++
                            val why = runCatching { PthConvert.run(ctx, u, base) { s -> _state.value = _state.value.copy(importName = "$base · $s") } }
                                .fold({ n += 2; pthOk++; pthVids += it; _state.value = _state.value.copy(importDone = n); null }, { L.e("pth import $base failed", it); it.message ?: it.toString() })
                            if (why != null) compatErr = "$base：$why"
                        } else if (base.lowercase().endsWith(".index")) {
                            indexUris += u to base   // Wait until all .pth files are converted, then pair up voices/timbres
                        } else {
                            L.w("Skipping unrecognized file: $base")
                        }
                    }
                    for ((u, base) in indexUris) {
                        if (pthTried > 0 && pthVids.isEmpty()) continue   // If .pth files in the same batch failed, do not attach the index to another voice/timbre; .pth already reported the error
                        val v = IndexConvert.pickVoice(ctx, base, pthVids)
                        if (v == null) { compatErr = listOfNotNull(compatErr, tr("{0}: can't tell which voice it belongs to; import it together with the .pth, or rename it to include the voice name", base)).joinToString("；"); continue }
                        _state.value = _state.value.copy(importName = tr("{0} · converting index", base))
                        runCatching { IndexConvert.run(ctx, u, v) }
                            .onSuccess { inf -> n++; idxOk++; _state.value = _state.value.copy(importDone = n)
                                idxNotes += if (inf.memCapped) tr("{0}: kept {1} / {2} entries (limited by this phone's memory)", base, inf.kept, inf.ntotal)
                                    else tr("{0}: kept {1} / {2} entries", base, inf.kept, inf.ntotal) }
                            .onFailure { L.e("index import $base failed", it); compatErr = listOfNotNull(compatErr, "$base：${it.message}").joinToString("；") }
                    }
                    n
                }
            }
            _state.value = _state.value.copy(importing = false, importName = "")
            val mv2Note = kotlinx.coroutines.withContext(Dispatchers.IO) { mv2BatchMsg(mv2b) }
            for ((vid, nm) in importAliases) if (vid in ModelStore.voices(ctx) && ctx.getSharedPreferences("live", 0).getString("alias_$vid", null).isNullOrBlank()) {
                ModelStore.setVoiceAlias(ctx, vid, nm); L.i("Import: voice $vid display name → $nm (from the export package)")
            }
            vcfgImportDone()

            refreshModels()
            if (result.isSuccess && baseMissing()) { L.w("Base models (HuBERT/RMVPE) still missing after import, prompting to add the official repository"); _state.value = _state.value.copy(baseMissDialog = true) }
            _state.value = _state.value.copy(
                toast = result.fold(
                    { when {
                        idxOk > 0 && pthOk == 0 -> tr("Imported {0} index file(s); adjust the index ratio under AI → Advanced", idxOk) + idxNotes.joinToString("") { "；$it" } + (compatErr?.let { "；" + tr("Cannot import: {0}", it) } ?: "")
                        pthOk > 0 -> (if (idxOk > 0) tr("Created {0} voice(s) from .pth (with index)", pthOk) + idxNotes.joinToString("") { "；$it" } else tr("Created {0} voice(s) from .pth (standard + battery-saver); no .index included, so index retrieval is unavailable", pthOk)) + (compatErr?.let { "；" + tr("Cannot import: {0}", it) } ?: "")
                        compat > 0 -> tr("Imported {0} voice(s) in compatibility mode: clip conversion works; live mode is slow and only suits high-end phones. Converting with convert_rvc.py to a streaming model is much faster", compat)
                        it > 0 -> tr("Imported {0} model files", it)
                        compatErr != null -> tr("Cannot import: {0}", compatErr)
                        else -> tr("No model files found (pick the model zip or the .onnx/.bin files)")
                    } },
                    { L.e("Model import failed", it); tr("Model import failed: {0}", it.message) },
                ).let { t -> if (mv2Note == null) t else if (result.getOrNull() == mv2b.ok.size + mv2b.errs.size + (if (mv2b.spkNoConsent) 1 else 0)) mv2Note else "$t；$mv2Note" }
            )
        }
    }

    private fun queryName(u: Uri): String? = runCatching {
        ctx.contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()

    /** Settings page "re-import models" entry: clear partial files and run again */
    fun reimportModels() {
        if (_state.value.importing) return
        viewModelScope.launch {
            _state.value = _state.value.copy(importing = true, importDone = 0,
                importTotal = 0, importName = tr("Preparing…"))
            val copied = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    ModelStore.ensureExtractedFromAssets(ctx) { d, t, n ->
                        _state.value = _state.value.copy(
                            importDone = d, importTotal = t, importName = n)
                    } + TtsAssetStore.ensureExtractedFromAssets(ctx) { d, t, n ->
                        _state.value = _state.value.copy(
                            importDone = d, importTotal = t, importName = n)
                    }
                }.getOrElse { -1 }
            }
            _state.value = _state.value.copy(importing = false, importName = "")
            refreshModels()
            refreshTtsModels()
            _state.value = _state.value.copy(
                toast = if (copied > 0) tr("Imported {0} model files", copied) else tr("Models are up to date")
            )
        }
    }

    fun refreshModels() {
        val dir = ModelStore.modelDir(ctx)
        runCatching { refreshVoices() }
        val st = ModelStore.status(ctx)
        L.i("models dir=${dir.absolutePath} ready=${st.ready} " +
            st.items.joinToString(", ") { "${it.name}=${if (it.present) "${it.sizeBytes / 1048576}MB" else "missing"}" })
        _state.value = _state.value.copy(
            modelDir = dir.absolutePath,
            modelItems = st.items,
            modelsReady = st.ready,
        )
    }

    fun setPitch(v: Float) {
        val x = (Math.round(v.coerceIn(-24f, 24f) * 10f) / 10f)
        prefs.edit().putFloat("pitch", x).apply(); _state.value = _state.value.copy(pitchShift = x)
    }
    /** File pitch-shift pref: old versions stored Int, new versions store Float; migrate old integer values to float as-is when read */
    private fun readPitchPref(): Float {
        val raw = prefs.all["pitch"]
        return when (raw) {
            is Float -> raw
            is Int -> raw.toFloat().also { prefs.edit().remove("pitch").putFloat("pitch", it).apply() }
            is Long -> raw.toFloat().also { prefs.edit().remove("pitch").putFloat("pitch", it).apply() }
            else -> 0f
        }.coerceIn(-24f, 24f)
    }
    fun setIndexRate(v: Float) { prefs.edit().putFloat("indexRate", v).apply(); _state.value = _state.value.copy(indexRate = v) }
    fun setProtect(v: Float) { prefs.edit().putFloat("protect", v).apply(); _state.value = _state.value.copy(protect = v) }
    fun setSid(v: Int) { prefs.edit().putInt("sid", v).apply(); _state.value = _state.value.copy(sid = v) }
    fun setOverlap(v: Int) { prefs.edit().putInt("overlap", v).apply(); _state.value = _state.value.copy(overlap = v) }
    fun setUseIndex(v: Boolean) { prefs.edit().putBoolean("useIndex", v).apply(); _state.value = _state.value.copy(useIndex = v) }
    /** Reset file voice-conversion parameters to defaults (pitch/retrieval/protection/speaker/overlap/threads) */
    fun resetFileParams() {
        prefs.edit().remove("pitch").remove("indexRate").remove("protect").remove("sid").remove("overlap").remove("useIndex").remove("threads").apply()
        _state.value = _state.value.copy(pitchShift = 0f, indexRate = 0.3f, protect = 0.33f, sid = 0, overlap = 64, useIndex = true, threads = 0)
    }
    fun setThreads(v: Int) { prefs.edit().putInt("threads", v).apply(); _state.value = _state.value.copy(threads = v) }

    // ------------------------------------------------ QQ voice sending

    /** Switch "auto-play out loud while QQ records". The accessibility service must still be enabled manually in system Settings. */
    fun setQqAutoSend(v: Boolean) {
        prefs.edit().putBoolean("qqAutoSend", v).apply()
        VoiceSender.setArmedState(v)
        _state.value = _state.value.copy(qqAutoSend = v)
        L.i("QQ voice relay send = $v (accessibility service running=${QqWatchService.running})")
    }

    /**
     * Refresh the accessibility service enabled state (called when returning from the Settings page).
     *
     * Query system settings with Settings.Secure rather than only looking at QqWatchService.running:
     * the latter is an in-process static flag and is false after the app process is reclaimed by the system and reopened,
     * so the UI would show "not enabled" even though accessibility is on.
     */
    fun refreshQqWatchState() {
        val on = isQqWatchEnabled() || QqWatchService.running
        if (on && _state.value.qqAutoSend) VoiceSender.armed = true
        _state.value = _state.value.copy(
            qqWatchEnabled = on,
            qqPendingName = VoiceSender.pendingFile?.name,
            qqPlaying = VoiceSender.isPlaying,
        )
    }

    /** Whether this service's QQ listener is enabled in the system "Accessibility" list */
    private fun isQqWatchEnabled(): Boolean {
        val want = ctx.packageName + "http://x/" + QqWatchService::class.java.name
        val want2 = ctx.packageName + "/" + QqWatchService::class.java.name
        val flat = runCatching {
            android.provider.Settings.Secure.getString(
                ctx.contentResolver,
                android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            )
        }.getOrNull()
        if (flat.isNullOrBlank()) return false
        val hit = flat.split(":").any { it.equals(want2, ignoreCase = true) || it.equals(want, ignoreCase = true) }
        L.i("Accessibility list: $flat -> hit=$hit")
        return hit
    }

    /** Set the just-synthesized audio as "pending sending" */
    fun armQqPending(file: File) {
        VoiceSender.arm(file)
        _state.value = _state.value.copy(qqPendingName = file.name)
    }

    /** Refresh the headset detection result (called after headset plug/unplug or Bluetooth connect/disconnect) */
    fun refreshHeadsetState() {
        _state.value = _state.value.copy(
            qqHeadsetOn = VoiceSender.hasHeadset(ctx),
            qqHeadsetName = VoiceSender.headsetName(ctx),
        )
    }

    // ---------------- Experimental: Shizuku microphone injection ----------------

    fun refreshInjectState() {
        val inj = com.taocrypt.micmask.inject.MicInjector
        val txt = when {
            inj.privMode -> tr("System permission mode (MicMask holds the audio routing permission itself)") + (if (inj.binder != null) tr(", inject service: ") + inj.ping() else "")
            inj.rootMode -> if (inj.rootOk) tr("Root granted") + (if (inj.binder != null) tr(", inject service: ") + inj.ping() else "") else tr("Root not granted (allow MicMask in Magisk / KernelSU / APatch)")
            !inj.shizukuRunning() -> tr("Shizuku is not running (install Shizuku and start it via wireless debugging)")
            !inj.shizukuPermitted() -> tr("Shizuku is running, but this app isn't authorized")
            else -> tr("Shizuku authorized") + (if (inj.binder != null) tr(", inject service: ") + inj.ping() else "")
        }
        // round5: the target may carry a user (package@userId)
        val uids = com.taocrypt.micmask.inject.TargetSpec.tokens(_state.value.qqInjectTarget)
            .joinToString { t -> val tg = inj.resolveTargets(ctx, t); if (tg.uids.isEmpty()) tr("{0} not installed", t) else "uid=" + tg.uids.joinToString("/") }
        _state.value = _state.value.copy(
            speakerMode = !inj.shizukuGranted(),
            permBlocked = !inj.shizukuPermitted(),
            qqShizuku = txt + tr("\nTargets: {0}", uids) + "\nAndroid ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}) ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}",
            qqInjectMsg = VoiceSender.injectMessage,
        )
    }

    fun toast(msg: String) { _state.value = _state.value.copy(toast = msg) }

    /** Stop unconditionally (for the floating window/notification): ignore state and always send DISARM */
    fun stopAll() {
        statLiveEnd()
        stopSoundLocal(); stopPreview()
        // User stop: also clear other (orphan) injection processes; if the injection service is not connected (e.g. the app was cleaned up and reopened), end all injection processes
        com.taocrypt.micmask.inject.MicInjector.stopLive(ctx)
        LiveService.stop(ctx)
        SpeakerSfx.stopSfx()
        _state.value = _state.value.copy(liveOn = false, liveMsg = tr("Stopped"), sfxPlaying = null)
        L.i("UI stop (floating window)")
    }

    /** Whether loudspeaker mode is currently used (no Shizuku authorization) */
    fun speakerMode(): Boolean = !com.taocrypt.micmask.inject.MicInjector.shizukuGranted().also { g ->
        if (_state.value.speakerMode == g) _state.value = _state.value.copy(speakerMode = !g)
    }

    // ---------------- Audio relay "convert for the other side" (round 5 inference node) ----------------
    /**
     * Run one streaming RVC in the app process with the current voice/timbre and AI settings (same approach as the record-and-convert clipEngine), input is the other side's original audio, output goes back at a constant rate via LinkHub.
     * Returns null when there is no voice/timbre. A new engine per request, released at the end (not kept resident in memory).
     */
    private fun linkVoiceCtl() = object : com.taocrypt.micmask.link.LinkHub.VoiceCtl {
        override fun list(): List<com.taocrypt.micmask.link.MmVoiceItem> {
            val cur = ModelStore.currentVoice(ctx) ?: ""
            val cfgs = _state.value.voiceCfgs
            return orderVoices(ModelStore.voices(ctx)).map { v ->
                com.taocrypt.micmask.link.MmVoiceItem(v, ModelStore.voiceLabel(ctx, v), com.taocrypt.micmask.link.VoiceRemote.itemFlags(v, v == ModelStore.DEFAULT_VOICE, v in cfgs, cur))
            }
        }
        override fun current(): Pair<String, String> = (ModelStore.currentVoice(ctx) ?: "").let { it to (if (it.isEmpty()) "" else ModelStore.voiceLabel(ctx, it)) }
        // setLiveVoice silently does nothing in these three cases, so judge "busy" first
        override fun busy(): Boolean = _state.value.liveBenching || voiceSwitching || threadTune.isActive || _state.value.voicePending.isNotEmpty()
        override fun live(): Boolean = com.taocrypt.micmask.inject.MicInjector.liveOn && _state.value.liveAi
        override fun switch(id: String, done: (Int) -> Unit) {
            val posted = java.util.concurrent.CountDownLatch(1)
            android.os.Handler(android.os.Looper.getMainLooper()).post { try { setLiveVoice(id) } finally { posted.countDown() } }
            Thread({
                runCatching { posted.await(5, java.util.concurrent.TimeUnit.SECONDS) }
                // Hot switch: wait for voiceSwitching / voicePending to clear (setLiveVoice falls back to the old voice/timbre itself on failure); non-hot switches complete synchronously on the main thread
                val t0 = System.currentTimeMillis()
                while ((voiceSwitching || _state.value.voicePending.isNotEmpty()) && System.currentTimeMillis() - t0 < 75_000) Thread.sleep(100)
                done(if ((ModelStore.currentVoice(ctx) ?: "") == id) com.taocrypt.micmask.link.MmVoiceInfo.R_OK else com.taocrypt.micmask.link.MmVoiceInfo.R_FAILED)
            }, "link-voice-switch").start()
        }
    }

    private fun linkVcEngine(): com.taocrypt.micmask.link.LinkHub.VcEngine? {
        val voice = ModelStore.currentVoice(ctx) ?: return null
        val tu = _state.value
        val e = LiveRvc { canon -> ModelStore.engineLocate(ctx, voice, canon) }
        e.pickCache = File(ctx.filesDir, "pick_node_$voice.txt")
        e.tune(tu.aiTier, tu.aiGate, tu.aiFeatTh, tu.aiSynTh); e.setVocoder(aiTuneVoc())
        e.indexRate = aiIndex(); e.protect = aiProtect(); e.rmsFollow = aiRms(); e.formant = aiFormant(); e.formantAlgo = aiFormantAlgo(); e.phaseLock = aiPhaseLock()
        e.semis = prefs.getFloat("ai_semis", 0f)
        return object : com.taocrypt.micmask.link.LinkHub.VcEngine {
            private val inq = java.util.ArrayDeque<ShortArray>()
            /** Requester position at the end of each queued block (one-to-one with inq) */
            private val inqPos = java.util.ArrayDeque<Int>()
            private var inN = 0
            /** Pulled-sample count -> requester position (one entry per pull: [pull-count endpoint, requester-position endpoint]), for tap-point alignment */
            private val pullMap = java.util.ArrayDeque<LongArray>()
            private var pulled = 0L
            @Volatile private var pushed = 0L
            @Volatile private var lastPushStart = 0L
            override var onBlock: ((Long, Long, Long, Long, Boolean, Long) -> Unit)? = null
            private fun reqOf(x: Long): Long? = synchronized(inq) {
                for (e in pullMap) if (e[0] >= x) return e[1] - (e[0] - x)
                null
            }
            @Volatile private var blk = 300
            @Volatile private var started = false
            override val voice: String = voice
            override val lagMs: Int get() = e.lagMs.toInt()
            override val blockMs: Int get() = blk
            override fun start(onStage: (String) -> Unit, out: (ShortArray) -> Unit) {
                e.onConfig = { b -> blk = b }
                e.io = object : LiveRvc.Io {
                    override fun pull(max: Int): ShortArray = synchronized(inq) {
                        if (inN == 0) return ShortArray(0)
                        val n = minOf(max, inN); val o = ShortArray(n); var k = 0
                        var endPos = 0L
                        while (k < n) { val h = inq.peekFirst() ?: break
                            val hp = inqPos.peekFirst() ?: 0
                            val m = minOf(h.size, n - k); System.arraycopy(h, 0, o, k, m); k += m
                            endPos = (hp.toLong() and 0xffffffffL) - (h.size - m)
                            if (m == h.size) { inq.removeFirst(); inqPos.removeFirst() } else { inq.removeFirst(); inq.addFirst(h.copyOfRange(m, h.size)) } }
                        inN -= k; pulled += k
                        pullMap.addLast(longArrayOf(pulled, endPos)); while (pullMap.size > 400) pullMap.removeFirst()
                        if (k == n) o else o.copyOf(k)
                    }
                    override fun push(pcm: ShortArray) { lastPushStart = pushed; pushed += pcm.size; out(pcm) }
                }
                e.blockTrace = { inEnd, len, _, t0, t1, gated ->
                    val a = reqOf(inEnd - len); val b = reqOf(inEnd)
                    if (a != null && b != null) {
                        val nowMs = System.currentTimeMillis(); val nowNs = System.nanoTime()
                        onBlock?.invoke(a, b, nowMs - (nowNs - t0) / 1_000_000, nowMs - (nowNs - t1) / 1_000_000, gated, lastPushStart)
                    }
                }
                e.load({ m -> onStage(m) })
                blk = e.BLOCK * 10
                synchronized(inq) { inq.clear(); inqPos.clear(); inN = 0; pullMap.clear(); pulled = 0 }   // Drop original audio accumulated during loading; process in realtime from now on
                started = true
                e.start()
                L.i("Link: voice change for the other side, engine start: voice $voice tier ${tu.aiTier} block ${blk}ms ${e.benchSummary}")
            }
            override fun feed(pcm: ShortArray, endPos: Int) { if (!started) return; synchronized(inq) { inq.addLast(pcm.copyOf()); inqPos.addLast(endPos); inN += pcm.size; while (inN > LiveRvc.SR) { inN -= inq.removeFirst().size; inqPos.removeFirst() } } }
            override fun stop() { started = false; e.blockTrace = null; runCatching { e.stop() }; runCatching { e.release() } }
            override fun configure(denoise: Boolean, gateOn: Boolean, vp: com.taocrypt.micmask.link.MmVcVp?): String {
                e.denoiseIn = denoise
                e.gateDb = if (gateOn) tu.aiGate.coerceIn(-80f, LiveRvc.GATE_MAX) else -80f
                val vpOk = vp != null && vp.emb.size == SpeakerEmbedder.DIM && Voiceprint.modelReady(ctx)
                e.voiceprint(vpOk, vp?.thr ?: SpeakerGate.DEFAULT_THR, if (vpOk) vp!!.emb else null)
                return "Noise reduction ${if (denoise) "on" else "off"} · Silence gate ${if (gateOn) "${"%.0f".format(e.gateDb)} dB (silent blocks skip inference, output silence directly)" else "off (every block runs inference)"} · " +
                    when { vp == null -> "Voiceprint gate off (the other side has not enabled it, or this device turned off \"use the other side's voiceprint\")"; !Voiceprint.modelReady(ctx) -> "Voiceprint gate skipped (this device has not downloaded the voiceprint model)"
                        vp.emb.size != SpeakerEmbedder.DIM -> "Voiceprint gate skipped (voiceprint dimension ${vp.emb.size} does not match)"; else -> "Voiceprint gate using the other side's voiceprint, threshold ${"%.2f".format(vp.thr)}" }
            }
        }
    }

    // ---------------- Record-and-convert (loudspeaker mode): hold to record a line -> release to convert -> set as floating-ball pending ----------------
    private var clipEngine: LiveRvc? = null

    // fork cover lagu: in-memory audio buffer (not a StateFlow)
    private var coverMixL: FloatArray? = null
    private var coverMixR: FloatArray? = null
    private var coverVocL: FloatArray? = null
    private var coverVocR: FloatArray? = null
    private var coverConv44: FloatArray? = null
    @Volatile private var coverCancel = false
    private class CoverCancelled : RuntimeException("cover cancelled")
    private var clipEngineVoice: String? = null

    fun clipStart() {
        if (_state.value.clipBusy || _state.value.recording) return
        startRecording()
    }

    fun clipCancel() = cancelRecording()

    /** mode 0=AI voice/timbre, 1=pitch (pitch shift + pitch-page effects) */
    /** @param autoPlay release on the home page plays out loud directly; the floating window passes false and uses a manual play tap instead */
    fun clipStop(mode: Int, autoPlay: Boolean = true) {
        if (!_state.value.recording) return
        val r = recorder.stop()
        _state.value = _state.value.copy(recording = false, recElapsedMs = 0L, recLevel = 0f)
        if (r == null) { _state.value = _state.value.copy(toast = tr("Too short, hold and speak a bit longer")); return }
        clipRaw = r.file.absolutePath; clipSigDone = null
        clipConvert(mode, autoPlay, again = false)
    }

    // Record-and-convert original audio: keep the most recent recording so it can be reconverted after switching voice/timbre/preset without re-recording
    private var clipRaw: String? = null
    private var clipSigDone: String? = null

    /** Signature of the current conversion parameters: AI=voice/timbre+pitch+tier, normal=pitch+effects */
    private fun clipSig(mode: Int): String {
        val st = _state.value
        return if (mode == 0) "0|${ModelStore.currentVoice(ctx)}|${prefs.getFloat("ai_semis", 0f)}|${st.aiTier}|${st.aiGate}|${st.aiFeatTh}|${st.aiSynTh}|${aiIndex()}"
        else "1|${st.pitchSemis}|${st.fx.joinToString(",")}"
    }

    private fun clipStale(mode: Int): Boolean =
        clipRaw?.let { File(it).exists() } == true && clipSig(mode) != clipSigDone

    /** Called after the floating window switches voice/timbre/preset: reconvert if there is original audio and the parameters changed (no automatic loudspeaker playback) */
    fun clipReconvertIfStale(mode: Int) {
        val st = _state.value
        if (st.clipBusy || st.recording || st.qqPlaying || !clipStale(mode)) return
        clipConvert(mode, autoPlay = false, again = true)
    }

    /** Floating window play: if parameters changed, reconvert with the current voice/timbre/preset first, then play; otherwise play directly */
    fun clipPlay(mode: Int) {
        val st = _state.value
        if (st.clipBusy || st.recording) return
        if (clipStale(mode)) clipConvert(mode, autoPlay = true, again = true) else playPendingNow()
    }

    private fun clipConvert(mode: Int, autoPlay: Boolean, again: Boolean) {
        val raw = clipRaw ?: return
        val sig = clipSig(mode)
        val st0 = _state.value
        _state.value = st0.copy(clipBusy = true, clipStage = tr("Reading recording"), clipProgress = 0f)
        viewModelScope.launch {
            val res = kotlinx.coroutines.withContext(Dispatchers.Default) {
                runCatching {
                    val x = SoundBoard.decode(null, raw)
                    val y: ShortArray = if (mode == 0) {
                        val voice = ModelStore.currentVoice(ctx) ?: throw IllegalStateException(tr("No voice model yet, download one on the Voice Changing page first"))
                        val tu = _state.value
                        // Tier/thread changes require a new engine (executors cannot be reused after release)
                        clipEngine?.let { if (clipEngineVoice == voice && (it.tune(tu.aiTier, tu.aiGate, tu.aiFeatTh, tu.aiSynTh) or it.setVocoder(aiTuneVoc()))) { it.release(); clipEngine = null } }
                        val e = clipEngine?.takeIf { clipEngineVoice == voice } ?: run {
                            clipEngine?.release()
                            LiveRvc { canon -> ModelStore.engineLocate(ctx, voice, canon) }
                                .also { it.pickCache = File(ctx.filesDir, "pick_clip_$voice.txt"); it.tune(tu.aiTier, tu.aiGate, tu.aiFeatTh, tu.aiSynTh); it.setVocoder(aiTuneVoc()); clipEngine = it; clipEngineVoice = voice }
                        }
                        e.indexRate = aiIndex(); e.protect = aiProtect(); e.setVocoder(aiTuneVoc())
                        e.rmsFollow = aiRms(); e.formant = aiFormant(); e.formantAlgo = aiFormantAlgo()
                        if (e.phaseLock != aiPhaseLock()) { e.phaseLock = aiPhaseLock(); e.release() }
                        e.semis = prefs.getFloat("ai_semis", 0f)
                        _state.value = _state.value.copy(clipStage = tr("Loading model"))
                        e.load({ m -> _state.value = _state.value.copy(clipStage = m) })
                        _state.value = _state.value.copy(clipStage = tr("AI Voice"))
                        e.offline(x) { p -> _state.value = _state.value.copy(clipProgress = p) }
                    } else {
                        _state.value = _state.value.copy(clipStage = tr("Pitch shift"))
                        val sh = com.taocrypt.micmask.inject.PitchShifter(SoundBoard.SR)
                        val ratio = Math.pow(2.0, st0.pitchSemis / 12.0).toFloat()
                        val fx = com.taocrypt.micmask.inject.FxChain(SoundBoard.SR).also { it.set(st0.fx.toFloatArray()) }
                        val out = ShortArray(x.size); val hop = SoundBoard.SR / 100; val buf = FloatArray(hop)
                        var i = 0
                        while (i < x.size) {
                            val n = minOf(hop, x.size - i)
                            for (k in 0 until n) { val v = x[i + k] / 32768f; buf[k] = if (ratio == 1f) v else sh.process(v, ratio) }
                            for (k in n until hop) buf[k] = 0f
                            fx.process(buf, hop)
                            for (k in 0 until n) out[i + k] = (buf[k].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                            i += n; if (i % (hop * 50) == 0) _state.value = _state.value.copy(clipProgress = i.toFloat() / x.size)
                        }
                        out
                    }
                    val dir = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "clips").also { it.mkdirs() }
                    dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(9)?.forEach { it.delete() }
                    val f = File(dir, "clip_${System.currentTimeMillis()}.wav")
                    var pk = 1e-6f; for (v in y) pk = maxOf(pk, kotlin.math.abs(v / 32768f))
                    micmask.core.Wav.write(f, FloatArray(y.size) { y[it] / 32768f }, SoundBoard.SR, peak = minOf(0.95f, pk))
                    f to y.size / SoundBoard.SR.toFloat()
                }
            }
            res.onSuccess { (f, sec) ->
                clipSigDone = sig
                BeaconHub.event("normal_record", mapOf("ai" to (mode == 0), "sec" to sec.toInt()))
                if (mode == 0) BeaconHub.event("ai_start", mapOf("tier" to _state.value.aiTier, "mode" to "normal"))
                armQqPending(f)
                L.i("Record-convert ${if (mode == 0) "AI" else "normal"} → ${f.name} %.1fs".format(sec))
                // Play out loud directly after release-conversion completes (no separate floating ball/play button needed)
                if (autoPlay) runCatching { playPendingNow() }
                _state.value = _state.value.copy(clipBusy = false, clipStage = "", clipFile = f, clipSeconds = sec,
                    toast = when {
                        autoPlay -> tr("Converted, playing through the speaker")
                        again -> tr("Re-converted with the current voice. Tap ▶ to play")
                        else -> tr("Converted, tap ▶ to play")
                    })
            }.onFailure {
                L.e("Record-convert failed", it)
                _state.value = _state.value.copy(clipBusy = false, clipStage = "", toast = tr("Conversion failed: {0}", it.message))
            }
        }
    }

    // ---------------- Anonymous statistics (Beacon, no-op without consent) ----------------
    private var liveStatAt = 0L
    private var liveStatSeq = 0

    /** ai_start: wait for shell to report the recording path (at most 15 seconds) before sending; omit recPath if unavailable */
    private fun statLiveStart() {
        liveStatAt = System.currentTimeMillis()
        val seq = ++liveStatSeq
        val tier = _state.value.aiTier
        val inj = com.taocrypt.micmask.inject.MicInjector
        inj.recPathNow = ""
        viewModelScope.launch {
            var n = 0
            while (n < 60 && inj.recPathNow.isEmpty() && seq == liveStatSeq) { kotlinx.coroutines.delay(250); n++ }
            BeaconHub.event("ai_start", buildMap {
                put("tier", tier); put("mode", "shizuku")
                putAll(socProps())
                inj.recPathNow.takeIf { it.isNotEmpty() }?.let { put("recPath", it) }
            })
        }
    }

    /** SoC info (for statistics, to set the default tier): Android 12+ has SOC_MANUFACTURER/SOC_MODEL, otherwise only Build.HARDWARE; also carries CPU core count */
    private fun socProps(): Map<String, Any> = buildMap {
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            android.os.Build.SOC_MODEL.takeIf { it.isNotBlank() && it != android.os.Build.UNKNOWN }?.let { put("soc", it) }
            android.os.Build.SOC_MANUFACTURER.takeIf { it.isNotBlank() && it != android.os.Build.UNKNOWN }?.let { put("socVendor", it) }
        }
        put("hw", android.os.Build.HARDWARE)
        put("cores", Runtime.getRuntime().availableProcessors())
    }

    /**
     * Inference time (for statistics): extract numbers from the shell engine's benchmark summary (bench=) and the most recent run state (eng=).
     * bench looks like "Standard tier: per step 300ms · Feature 68ms · Synthesis 115ms · Initial load est. 61%" or "Power-saving tier (auto): per step 500ms";
     * eng looks like "Feature 70ms / Synthesis 120ms (budget 300ms) · dropped blocks 2". Fields that cannot be found are omitted.
     */
    private fun benchProps(bench: String, eng: String): Map<String, Any> = buildMap {
        fun num(src: String, re: String) = Regex(re).find(src)?.groupValues?.get(1)?.toIntOrNull()
        num(bench, "per step (\\d+)ms")?.let { put("stepMs", it) }
        num(bench, "Feature (\\d+)ms")?.let { put("featMs", it) }
        num(bench, "Synthesis (\\d+)ms")?.let { put("synMs", it) }
        num(bench, "Initial load est\\. (\\d+)%")?.let { put("loadPct", it) }
        if ("auto" in bench) put("autoDown", 1)
        if ("Compat mode" in bench) put("compat", 1)
        num(eng, "Feature (\\d+)ms")?.let { put("featLastMs", it) }
        num(eng, "Synthesis (\\d+)ms")?.let { put("synLastMs", it) }
        num(eng, "dropped blocks (\\d+)")?.let { put("dropped", it) }
    }

    /** ai_stop: duration (seconds), stream-break count (shell state under=, omitted if unavailable); sent only once per run */
    private fun statLiveEnd() {
        val t0 = liveStatAt
        if (t0 == 0L) return
        liveStatAt = 0L; liveStatSeq++
        val inj = com.taocrypt.micmask.inject.MicInjector
        val under = inj.underNow
        val bench = inj.benchNow; val eng = inj.engState
        BeaconHub.event("ai_stop", buildMap {
            put("sec", ((System.currentTimeMillis() - t0) / 1000L).coerceAtLeast(0L))
            if (under >= 0) put("underruns", under)
            putAll(socProps())
            putAll(benchProps(bench, eng))
        })
    }

    @Volatile private var lastStuckMs = 0L
    fun toggleLive() {
        val inj = com.taocrypt.micmask.inject.MicInjector
        // While audio-relay receiving is injecting, the microphone is occupied by it (MicInjector.liveOn is also true) and must not be treated as "conversion stopped"
        if (com.taocrypt.micmask.link.LinkHub.rxInjecting && !_state.value.liveOn) {
            L.w("UI voice-change start refused: Link reception is being injected")
            _state.value = _state.value.copy(toast = tr("Link is injecting received audio; turn off Receive on the Link page first"))
            return
        }
        if (!inj.liveOn && !_state.value.liveOn && speakerMode()) {
            L.w("UI voice-change start refused: Shizuku not authorized / speaker record-convert mode")
            _state.value = _state.value.copy(toast = if (_state.value.liveMode == 2) tr("Virtual Sound Card is unavailable in speaker mode (requires Shizuku)") else tr("Shizuku not authorized — authorize Shizuku in Settings first"))
            return
        }
        if (inj.liveOn || _state.value.liveOn) {
            statLiveEnd()
            stopSoundLocal()
            inj.stopLive(ctx)
            // Inference runs in the shell process and stops with DISARM
            LiveService.stop(ctx)
            _state.value = _state.value.copy(liveOn = false, liveMsg = tr("Stopped"))
            return
        }
        // Beacon blocking announcements (service-stop maintenance, etc.) in effect disallow starting new voice conversion; conversion already running is not interrupted and the blocking dialog appears after stopping
        com.taocrypt.micmask.BeaconHub.blockingNotice()?.let { n ->
            L.i("Blocking announcement #${n.id} in effect, not starting voice change")
            _state.value = _state.value.copy(toast = tr("Temporarily unavailable: {0}", n.title.ifBlank { tr("Announcement") }))
            return
        }
        // alpha.32: this phone's shell lacking audio-routing permission has been remembered (same device + same authorization mode + same version) -> show the explainer directly, do not start injection, log only this one line
        if (inj.shellRouteBlocked(ctx)) {
            L.i("UI voice-change start refused: remembered that this device's system does not allow shell mic injection (${inj.routeGateMode()}), showing the explanation directly")
            _state.value = _state.value.copy(liveMsg = tr("Failed to start: {0}", tr("This phone's system doesn't allow Shizuku / adb to inject into the microphone")), shellNoRouteAsk = true)
            return
        }
        // alpha.32: this device is remembered as a third-party Shizuku-compatible build where autolaunch also fails -> show the explainer directly, do not start injection, log only this one line
        if (inj.shizukuCompatBlocked(ctx)) {
            L.i("UI voice-change start refused: remembered that this device has a third-party Shizuku compatible build installed (auto-start does not help either), showing the explanation directly")
            _state.value = _state.value.copy(liveMsg = tr("Failed to start: {0}", tr("This Shizuku isn't the official one")), shizukuCompatAsk = true)
            return
        }
        // 2.1.1: performance-test thread tuning is still running in the background -> do not compete with benchmarking for the injection process: request stopping tuning and auto-start after the current group finishes
        if (threadTune.deferStart()) {
            L.i("UI voice-change start: thread tuning in progress, finishing the tuning before starting")
            _state.value = _state.value.copy(liveMsg = tr("Ending the background thread search; voice changing will start after the current setting finishes…"))
            return
        }
        val src = if (_state.value.liveAec) android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION else android.media.MediaRecorder.AudioSource.MIC
        // Audio-relay sending uses audio recorded by the app itself: release it first, and after conversion starts take samples from shell
        com.taocrypt.micmask.link.LinkHub.onLiveStarting()
        if (!scopeAuto() && whitelist().isEmpty()) L.i("UI whitelist empty: local preview only (target = self)")
        Thread { runCatching { com.taocrypt.micmask.inject.MicInjector.auditPlayAudio() } }.start()
        com.taocrypt.micmask.inject.MicInjector.modeLabel = listOf(tr("AI Voice"), tr("Basic Voice"), tr("Virtual Sound Card")).getOrNull(_state.value.liveMode)
        if (_state.value.liveMode == 0 && (aiVocoder() == 3 || aiHubNpu()) && npuArch() != null && !npuInstalled()) L.w("UI realtime voice-change start: NPU selected but the NPU components are missing (possibly deleted by a cleaner app), using CPU this time; please re-download under AI page → Advanced")
        L.i("UI realtime voice-change start: mode=${com.taocrypt.micmask.inject.MicInjector.modeLabel} recording=${if (_state.value.liveAec) "call (echo cancellation)" else "raw microphone"} semitones=${_state.value.liveSemis} target=${if (scopeAuto()) "auto-detect" else _state.value.qqInjectTarget}")
        _state.value = _state.value.copy(liveOn = true, liveMsg = tr("Starting…"))
        val cb: (String) -> Unit = { msg ->
            val ended = msg.startsWith("Stopped") || msg.contains("fail", true) || msg.contains("Shizuku") ||
                msg.startsWith("Missing") || msg.startsWith("Not found") || msg.startsWith("Couldn't find")
            _state.value = _state.value.copy(liveOn = inj.liveOn || !ended, liveMsg = msg,
                livePerf = if (ended) "" else inj.perfLine, livePerfDetail = if (ended) "" else inj.perfDetail, livePerfFluent = if (ended) null else inj.perfFluent)
            if (ended && !inj.liveOn) statLiveEnd()
            if (ended && !inj.liveOn && !_state.value.liveAi) LiveService.stop(ctx)
        }
        if (_state.value.liveAi) {
            if (!LiveRvc.modelPresent(ctx)) {
                L.w("AI voice-change start: missing the streaming synthesizer model (no usable voices), not starting")   // round7 N14: log even when start is refused
                _state.value = _state.value.copy(liveOn = false, liveMsg = tr("Missing streaming synthesizer model. Download it on the Models page or import the live model pack first"))
                return
            }
            // alpha.11: check per engine. Voiceprint voices/timbres only need the MeanVC2 realtime bundle (all 5 files present, no HuBERT/RMVPE); RVC voices/timbres only need the RVC base models
            if (!engineModelsOk(liveVoiceMv2(), "Start AI voice change")) return
            LiveService.onStop = { stopAll() }
            L.i("AI voice-change start: post effects=${aiPostFxDesc()}")
            LiveService.start(ctx, liveTarget(), _state.value.liveSemis, src, cb)
            statLiveStart()
        } else {
            LiveService.onStop = { stopAll() }
            // round7 N12: wait until injection truly enters LIVE before attaching the foreground notification. Previously notifyOnly came first and injection failing within milliseconds (target chosen as the system dialer, etc.) ->
            // the service was stopped before startForeground, causing a ForegroundServiceDidNotStartInTimeException crash on Android 12+
            var fgDone = false
            // round7 N13: ordinary conversion semitone 0 with no effects enabled = original audio (users think "no effect"); prompt once at start and log it
            val fxNow = activeFx()
            if (_state.value.liveMode == 1 && _state.value.liveSemis == 0f && fxNow.contentEquals(FxChain.neutral().also { it[FxChain.P_OUT] = fxNow[FxChain.P_OUT] })) {
                L.i("UI normal voice change: semitones 0 and no sound effects on, the output is the original voice")
                _state.value = _state.value.copy(toast = tr("Semitones are 0 and no effects are on: the voice will not change"))
            }
            inj.startLive(ctx, liveTarget(), _state.value.liveSemis,
                src, external = false) { msg ->
                if (!fgDone && inj.liveOn) { fgDone = true; android.os.Handler(android.os.Looper.getMainLooper()).post { LiveService.notifyOnly(ctx) } }
                cb(msg)
            }
        }
        viewModelScope.launch {
            repeat(60) { if (inj.liveOn) { kotlinx.coroutines.delay(600); sendFx(); return@launch }; kotlinx.coroutines.delay(250) }
        }
        if (_state.value.liveMonitor) viewModelScope.launch {
            repeat(60) { if (inj.liveOn) { kotlinx.coroutines.delay(800); inj.setMonitor(true); return@launch }; kotlinx.coroutines.delay(250) }
        }
    }

    /** When the allowlist is empty, use our own package name as a placeholder; conversion is only for on-device preview/monitor playback */
    private fun liveTarget(): String = _state.value.qqInjectTarget.ifBlank { ctx.packageName }


    // ---------------- Custom presets: stored as prefs JSON; shared as text share codes ----------------
    private fun loadUserPresets(mode: Int): List<UserPreset> = runCatching {
        val a = org.json.JSONArray(prefs.getString("user_presets_$mode", "[]"))
        (0 until a.length()).map { UserPreset.fromJson(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())
    private fun saveUserPresets(mode: Int, l: List<UserPreset>) {
        prefs.edit().putString("user_presets_$mode", org.json.JSONArray(l.map { it.toJson() }).toString()).apply()
        _state.value = _state.value.copy(userPresets = _state.value.userPresets + (mode to l))
    }
    /** On a name clash, append a version number automatically: name -> name (2) -> name (3)..., never overwriting an existing preset */
    private fun uniquePresetName(mode: Int, want: String, except: String? = null): String {
        val taken = _state.value.userPresets[mode].orEmpty().map { it.name }.filter { it != except }.toSet()
        if (want !in taken) return want
        val base = Regex("^(.*?) \\((\\d+)\\)$").matchEntire(want)?.groupValues?.get(1) ?: want
        var n = 2
        while ("$base ($n)" in taken) n++
        return "$base ($n)"
    }
    fun saveCurrentPreset(mode: Int, name: String) {
        val st = _state.value
        val p = UserPreset(uniquePresetName(mode, name.trim().ifEmpty { tr("My preset") }), mode, if (mode == 1) st.pitchSemis else 0f, if (mode == 2) st.fxCard else st.fx)
        saveUserPresets(mode, st.userPresets[mode].orEmpty() + p)
        if (mode == 2) _state.value = _state.value.copy(fxCardPreset = p.name) else _state.value = _state.value.copy(fxPreset = p.name)
        _state.value = _state.value.copy(toast = tr("Saved \"{0}\"", p.name))
    }
    fun deleteUserPreset(mode: Int, name: String) = saveUserPresets(mode, _state.value.userPresets[mode].orEmpty().filter { it.name != name })
    fun renameUserPreset(mode: Int, old: String, new: String) {
        if (new.isBlank()) return
        val nm = uniquePresetName(mode, new.trim(), except = old)
        saveUserPresets(mode, _state.value.userPresets[mode].orEmpty().map { if (it.name == old) it.copy(name = nm) else it })
    }
    fun applyUserPreset(p: UserPreset) {
        if (p.mode == 1) setPitchSemis(p.semis)
        applyFxPreset(p.mode, p.name, p.fx.toFloatArray())
    }
    fun sharePreset(p: UserPreset) {
        val code = p.toShareCode()
        val i = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
            .putExtra(android.content.Intent.EXTRA_TEXT, tr("[{0} preset · {1}] Copy all of this, then tap \"Import\" in the app\n{2}", if (p.mode == 2) tr("Sound card scene") else tr("Voice"), p.name, code))
        ctx.startActivity(android.content.Intent.createChooser(i, tr("Share preset")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    /** Share a model repo: system share sheet, text format in RepoShare */
    fun shareRepo(r: RepoEntry) {
        val i = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
            .putExtra(android.content.Intent.EXTRA_TEXT, com.taocrypt.micmask.repo.RepoShare.format(r.name, r.url))
        ctx.startActivity(android.content.Intent.createChooser(i, tr("Share model repository")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    fun copyRepo(r: RepoEntry) {
        ctx.getSystemService(android.content.ClipboardManager::class.java)
            ?.setPrimaryClip(android.content.ClipData.newPlainText("MicMask", com.taocrypt.micmask.repo.RepoShare.format(r.name, r.url)))
        _state.value = _state.value.copy(toast = tr("Copied"))
    }
    /** Read the clipboard when the add-repo dialog opens and decide whether to autofill (rules in RepoShare.clipFill) */
    fun repoClipFill(): com.taocrypt.micmask.repo.RepoShare.Fill {
        val text = runCatching { ctx.getSystemService(android.content.ClipboardManager::class.java)?.primaryClip
            ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString() }.getOrNull()
        return com.taocrypt.micmask.repo.RepoShare.clipFill(text, _state.value.repos.map { it.url })
    }
    /** Import from the clipboard; returns the imported mode (-1 on failure) */
    fun importPresetFromClipboard(): Int {
        val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
        val text = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
        val p0 = UserPreset.fromShareCode(text)
        if (p0 == null) { _state.value = _state.value.copy(toast = tr("No preset share code in the clipboard")); return -1 }
        val p = p0.copy(name = uniquePresetName(p0.mode, p0.name))
        saveUserPresets(p.mode, _state.value.userPresets[p.mode].orEmpty() + p)
        applyUserPreset(p)
        _state.value = _state.value.copy(toast = tr("Imported \"{0}\" to {1}", p.name, if (p.mode == 2) tr("Card") else tr("Basic Voice")))
        return p.mode
    }


    private fun loadFx(key: String): List<Float> {
        val raw = prefs.getString(key, null) ?: return com.taocrypt.micmask.inject.FxChain.neutral().toList()
        val a = raw.split(',').mapNotNull { it.toFloatOrNull() }
        return if (a.size == com.taocrypt.micmask.inject.FxChain.N) a else com.taocrypt.micmask.inject.FxChain.neutral().toList()
    }
    /** Effect parameters to use for the current mode: AI uses "post effects" (none by default = neutral), pitch uses voice parameters, sound card uses rack parameters */
    fun activeFx(st: UiState = _state.value): FloatArray = when (st.liveMode) {
        1 -> st.fx.toFloatArray().also { it[FxChain.P_OUT] += st.pitchGain }
        2 -> st.fxCard.toFloatArray()
        else -> AiPostFx.compose(st.aiPostFx, st.aiGain, st.fx.toFloatArray(), st.fxCard.toFloatArray())
    }
    /** Send effect parameters to the injection process; AI mode also carries the post-effect source (the injection process logs it) */
    private fun sendFx(st: UiState = _state.value) =
        com.taocrypt.micmask.inject.MicInjector.setFx(activeFx(st), if (st.liveMode == 0) st.aiPostFx else -1)
    /** after-211: AI post effects. Source in AiPostFx; takes effect immediately during conversion (only setFx, no model reload) */
    fun setAiPostFx(src: Int) {
        val v = AiPostFx.sanitize(src)
        val st0 = _state.value
        val last = AiPostFx.nextLast(v, st0.aiPostFxLast)
        if (v == st0.aiPostFx && last == st0.aiPostFxLast) return
        _state.value = st0.copy(aiPostFx = v, aiPostFxLast = last)
        prefs.edit().putInt(AiPostFx.KEY, v).putInt(AiPostFx.KEY_LAST, last).apply()
        L.i("UI AI post effects → ${aiPostFxDesc()}")
        val st = _state.value
        if (st.liveOn && st.liveMode == 0) Thread { runCatching { sendFx(st) } }.start()
    }
    /** Floating-window "post" button: cycles post (none) -> normal -> sound card -> post */
    fun toggleAiPostFx() { setAiPostFx(AiPostFx.cycle(_state.value.aiPostFx)) }
    /** For logging: post=... preset=... noise gate=... */
    fun aiPostFxDesc(st: UiState = _state.value): String {
        val src = st.aiPostFx
        if (src == AiPostFx.NONE) return "None"
        val preset = if (src == AiPostFx.CARD) st.fxCardPreset else st.fxPreset
        val g = AiPostFx.gateDb(src, st.fx.toFloatArray(), st.fxCard.toFloatArray())
        return "${AiPostFx.logLabel(src)} preset=$preset noise gate=${if (g == null) "off" else "${g}dB"}"
    }
    /** mode 0=AI 1=normal; dB */
    fun setGain(mode: Int, db: Float) {
        val v = db.coerceIn(GAIN_MIN, GAIN_MAX)
        _state.value = if (mode == 0) _state.value.copy(aiGain = v) else _state.value.copy(pitchGain = v)
        prefs.edit().putFloat(if (mode == 0) "ai_gain" else "pitch_gain", v).apply()
        if (mode == 0) vcfgTouch()
        pushIfActive(mode)
    }
    private fun pushIfActive(mode: Int) {
        val st = _state.value
        // after-211: when AI conversion's post effect points at this page (normal voice/timbre / sound card), changing this page's parameters also applies to AI output immediately (only setFx, no model reload)
        if (st.liveOn && (st.liveMode == mode || AiPostFx.follows(st.liveOn, st.liveMode, st.aiPostFx, mode))) sendFx(st)
    }
    /** mode: 1=pitch 2=sound card */
    fun setFx(mode: Int, i: Int, v: Float) {
        if (mode == 2) { val l = _state.value.fxCard.toMutableList(); l[i] = v
            _state.value = _state.value.copy(fxCard = l, fxCardPreset = "Custom"); prefs.edit().putString("fx_card", l.joinToString(",")).putString("fx_card_preset", "Custom").apply()
        } else { val l = _state.value.fx.toMutableList(); l[i] = v
            _state.value = _state.value.copy(fx = l, fxPreset = "Custom"); prefs.edit().putString("fx", l.joinToString(",")).putString("fx_preset", "Custom").apply() }
        pushIfActive(mode)
    }
    fun applyFxPreset(mode: Int, name: String, values: FloatArray) {
        val l = values.toList()
        if (mode == 2) { _state.value = _state.value.copy(fxCard = l, fxCardPreset = name); prefs.edit().putString("fx_card", l.joinToString(",")).putString("fx_card_preset", name).apply() }
        else { _state.value = _state.value.copy(fx = l, fxPreset = name); prefs.edit().putString("fx", l.joinToString(",")).putString("fx_preset", name).apply() }
        L.i("UI effect preset [$mode] → $name"); pushIfActive(mode)
        BeaconHub.event("preset_apply", mapOf("mode" to mode, "user" to (_state.value.userPresets[mode].orEmpty().any { it.name == name })))
    }
    fun setPitchSemis(v: Float) {
        _state.value = _state.value.copy(pitchSemis = v); prefs.edit().putFloat("pitch_semis", v).apply()
        if (_state.value.liveOn && _state.value.liveMode == 1) setLiveSemis(v)
    }
    /** Older builds stored localized built-in preset names; map them back to the English keys via the zh translation map. */
    private fun normalizeFxPreset(v: String, known: List<String>): String {
        val all = known + "Custom"
        if (v in all) return v
        return all.firstOrNull { I18n.legacyZhValue(it) == v } ?: "Original"
    }

    fun initFx() {
        current = this
        vcfgEnsure()
        val userPresets = mapOf(1 to loadUserPresets(1), 2 to loadUserPresets(2))
        _state.value = _state.value.copy(voiceTab = prefs.getInt("voice_tab", 0), sounds = SoundBoard.list(ctx), sfxTab = prefs.getInt("sfx_tab", 0), gridLayout = prefs.getBoolean("grid_layout", true),
            sfxGain = prefs.getFloat("sfx_gain", 0.8f), sfxLoop = prefs.getBoolean("sfx_loop", false),
            sfxMonFx = prefs.getBoolean("sfx_mon_fx", false), sfxMonLocal = prefs.getBoolean("sfx_mon_local", false), fx = loadFx("fx"),
            fxPreset = normalizeFxPreset(prefs.getString("fx_preset", "Original") ?: "Original", com.taocrypt.micmask.ui2.pitchPresets.map { it.name } + userPresets[1].orEmpty().map { it.name }),
            fxCard = loadFx("fx_card"),
            fxCardPreset = normalizeFxPreset(prefs.getString("fx_card_preset", "Original") ?: "Original", com.taocrypt.micmask.ui2.cardPresets.map { it.first } + userPresets[2].orEmpty().map { it.name }),
            aiPostFx = AiPostFx.sanitize(prefs.getInt(AiPostFx.KEY, AiPostFx.NONE)), aiPostFxLast = AiPostFx.sanitizeLast(prefs.getInt(AiPostFx.KEY_LAST, AiPostFx.NORMAL)),
            userPresets = userPresets,
            pitchSemis = prefs.getFloat("pitch_semis", 0f), aiSemis = prefs.getFloat("ai_semis", 0f),
            aiGain = prefs.getFloat("ai_gain", 0f), pitchGain = prefs.getFloat("pitch_gain", 0f), liveMonitor = prefs.getBoolean("monitor", false), liveMode = prefs.getInt("live_mode", 0),
            aiTier = prefs.getInt("ai_tier", 0), aiGate = migrateGate(),
            aiFeatTh = prefs.getInt("ai_feat_th", 3), aiSynTh = prefs.getInt("ai_syn_th", 4), showLatNum = prefs.getBoolean(KEY_SHOW_LAT_NUM, true))
        syncTune()
    }
    /** alpha.6: default threshold -50 -> -60, ceiling -40. Old default -50 follows along; values above -40 are clamped to -40 (migrated only once) */
    private fun migrateGate(): Float {
        var g = prefs.getFloat("ai_gate", LiveRvc.GATE_DB)
        if (!prefs.getBoolean("ai_gate_v2", false)) {
            val old = g
            if (g == -50f) g = LiveRvc.GATE_DB
            g = g.coerceIn(-80f, LiveRvc.GATE_MAX)
            prefs.edit().putFloat("ai_gate", g).putBoolean("ai_gate_v2", true).apply()
            if (old != g) L.i("Silence threshold migration: ${old}dB → ${g}dB")
        }
        return g.coerceIn(-80f, LiveRvc.GATE_MAX)
    }
    private fun syncTune() {
        val st = _state.value; val inj = com.taocrypt.micmask.inject.MicInjector
        inj.tuneTier = st.aiTier; inj.tuneGate = st.aiGate; inj.tuneFeat = st.aiFeatTh; inj.tuneSyn = st.aiSynTh
        inj.tunePin = prefs.getBoolean("ai_pin", true)
        inj.tuneIdx = aiIndex()
        inj.tuneProtect = aiProtect()
        inj.tuneAdpf = aiAdpfTight()
        inj.tuneSched = com.taocrypt.micmask.RvcSched.pack(aiSchedMode(), aiBacklog(), aiNpuGrey())
        inj.tuneVoc = aiTuneVoc()
        inj.tuneRms = aiRms(); inj.tuneFormant = aiFormant(); inj.tuneFormantAlgo = aiFormantAlgo(); inj.tunePl = aiPhaseLock(); inj.tuneDnIn = aiDnIn(); inj.tuneDnOut = aiDnOut()
        inj.tuneMic = aiMic()
        inj.tuneBtLazy = btLazy()
        inj.tuneFirstSpeechGuard = aiFirstSpeechGuard()
        inj.tuneAec = aecMode()
        inj.tuneCallRecycle = callRecycle()
        syncVp()
    }
    // ---- Voiceprint threshold (Settings page "voiceprint threshold" card): optional, off by default; stacked after the silence threshold, only lets through audio resembling the user themself
    /** Enrollment/download progress text (null = idle), shown on the card */
    val vpProgress = MutableStateFlow<String?>(null)
    @Volatile private var vpJob: kotlinx.coroutines.Job? = null
    @Volatile private var vpCancel = false
    /** Voiceprint mode 0=off 1=voiceprint threshold (CAM++) 2=voiceprint focus (Alkove); off by default. Old versions only had the vp_on switch: on -> threshold */
    fun vpMode(): Int = if (prefs.contains("vp_mode")) prefs.getInt("vp_mode", 0).coerceIn(0, 2) else if (prefs.getBoolean("vp_on", false)) 1 else 0
    private fun saveVpMode(m: Int) { prefs.edit().putInt("vp_mode", m).putBoolean("vp_on", m == 1).apply() }
    fun vpOn(): Boolean = vpMode() == 1
    fun vpThr(): Float = prefs.getFloat("vp_thr", SpeakerGate.DEFAULT_THR)
    fun vpData(): Voiceprint.Data? = Voiceprint.load(ctx)
    fun vpModelReady(): Boolean = Voiceprint.modelReady(ctx)
    fun vpBusy(): Boolean = vpJob?.isActive == true
    /** Sync switch, threshold and voiceprint embedding to the injection process's tune parameters (pass "off" when the model or voiceprint is missing) */
    private fun syncVp() {
        val inj = com.taocrypt.micmask.inject.MicInjector
        val d = if (vpOn()) Voiceprint.load(ctx) else null
        inj.tuneVpOn = vpOn() && d != null && Voiceprint.modelReady(ctx)
        inj.tuneVpThr = vpThr()
        // Also carry the enrolled voiceprint-threshold voiceprint in voiceprint-focus mode (switch still off): when playing out loud with insufficient focus compute, shell may temporarily fall back to the voiceprint threshold
        inj.tuneVpEmb = (d ?: if (vpMode() == 2 && Voiceprint.modelReady(ctx)) Voiceprint.load(ctx) else null)?.emb
        // Voiceprint focus: mutually exclusive with the threshold (only one mode at a time); the voiceprint JSON is carried regardless of mode and shell persists it
        inj.tuneFocus = if (vpMode() == 2 && AlkoveStore.modelsReady(ctx)) 1 else 0
        inj.tuneFocusPrint = AlkoveStore.loadPrint(ctx)
    }
    /** If the model is not downloaded, download it first (foreground service keeps it alive + progress); returns whether usable */
    private suspend fun vpEnsureModel(): Boolean {
        if (Voiceprint.modelReady(ctx)) return true
        com.taocrypt.micmask.repo.DownloadService.start(ctx, tr("Voiceprint model"))
        return try {
            vpProgress.value = tr("Downloading voiceprint model…")
            Voiceprint.download(ctx) { p ->
                vpProgress.value = tr("Downloading voiceprint model {0}%", (p * 100).toInt()); com.taocrypt.micmask.repo.DownloadService.progress(ctx, p, SpeakerEmbedder.MODEL)
            }
            L.i("Voiceprint model downloaded")
            true
        } catch (t: Throwable) {
            L.e("Voiceprint model download failed", t)
            withContext(Dispatchers.Main) { toast(tr("Voiceprint model download failed; the voiceprint gate is unavailable: {0}", t.message ?: t.javaClass.simpleName) + dlNetNote(t)) }
            false
        } finally { com.taocrypt.micmask.repo.DownloadService.stop(ctx); vpProgress.value = null }
    }
    /** If the voiceprint-focus model (three .alk files, about 4.5 MB) is not downloaded, download it first (foreground service keeps it alive + progress); returns whether usable */
    private suspend fun focusEnsureModels(): Boolean {
        if (AlkoveStore.modelsReady(ctx)) return true
        com.taocrypt.micmask.repo.DownloadService.start(ctx, tr("Voice focus models"))
        return try {
            vpProgress.value = tr("Downloading voice focus models…")
            AlkoveStore.download(ctx) { p ->
                vpProgress.value = tr("Downloading voice focus models {0}%", (p * 100).toInt()); com.taocrypt.micmask.repo.DownloadService.progress(ctx, p, "alkove")
            }
            L.i("Voiceprint focus model downloaded")
            true
        } catch (t: Throwable) {
            L.e("Voiceprint focus model download failed", t)
            withContext(Dispatchers.Main) { toast(tr("Voice focus model download failed: {0}", t.message ?: t.javaClass.simpleName) + dlNetNote(t)) }
            false
        } finally { com.taocrypt.micmask.repo.DownloadService.stop(ctx); vpProgress.value = null }
    }
    /**
     * Switch voiceprint mode (Settings page dropdown): 0 off / 1 voiceprint threshold / 2 voiceprint focus, mutually exclusive. Choosing threshold with a missing model downloads first, choosing focus with a missing model downloads first;
     * selecting threshold without an enrolled voiceprint still selects it but is inactive until enrollment (prompt to enroll first); focus without a registered voiceprint runs as nearest-voice. The [done] callback reports the final mode
     */
    fun setVpMode(m: Int, done: (Int) -> Unit) {
        val want = m.coerceIn(0, 2)
        if (want == 0) {
            saveVpMode(0); syncVp(); commitAiTune()
            L.i("UI voiceprint mode → off"); done(0); return
        }
        if (vpBusy()) { done(vpMode()); return }
        vpJob = viewModelScope.launch(Dispatchers.IO) {
            val had = if (want == 1) Voiceprint.modelReady(ctx) else AlkoveStore.modelsReady(ctx)
            val ok = if (want == 1) vpEnsureModel() else focusEnsureModels()
            if (ok) {
                saveVpMode(want); syncVp(); commitAiTune()
                L.i("UI voiceprint mode → " + if (want == 1) "voiceprint gate: threshold=${vpThr()} enrolled=${Voiceprint.load(ctx) != null}" else "voiceprint focus (Alkove) registered=${AlkoveStore.printTime(ctx) != null}")
            }
            withContext(Dispatchers.Main) {
                if (ok && want == 1 && Voiceprint.load(ctx) == null) toast(tr("Please record your voiceprint first; the voiceprint gate takes effect after recording"))
                else if (ok && !had && _state.value.liveOn) toast(tr("Model downloaded; takes effect the next time you start voice changing"))
                done(if (ok) want else vpMode())
            }
        }
    }
    /** Pass threshold (block threshold = pass - 0.07, converted on the shell side): only remember while dragging; on release commitAiTune pushes it to the running engine */
    fun setVpThr(v: Float) {
        prefs.edit().putFloat("vp_thr", v.coerceIn(0.1f, 0.7f)).apply()
        com.taocrypt.micmask.inject.MicInjector.tuneVpThr = vpThr()
    }
    /**
     * Enroll a voiceprint: record [Voiceprint.ENROLL_S] seconds of the user speaking -> average the embeddings and store them in the private directory.
     * 2.1.1-alpha.6: during conversion enroll via the realtime path ([vpEnrollLive], same recording source/device/system processing as scoring, recommended); when not converting still enroll with the in-app body mic
     */
    fun vpEnroll(done: (Boolean) -> Unit) {
        if (vpBusy()) return
        if (_state.value.liveOn) { vpEnrollLive(done); return }
        if (!hasMicPermission()) { toast(tr("Microphone permission is required to record")); done(false); return }
        vpCancel = false
        vpJob = viewModelScope.launch(Dispatchers.IO) {
            val r = runCatching {
                if (!vpEnsureModel()) throw IllegalStateException(tr("The voiceprint model hasn't been downloaded"))
                vpProgress.value = tr("Preparing to record…")
                val x = Voiceprint.record({ vpCancel }) { sec, db ->
                    vpProgress.value = tr("Recording {0}/{1} s · level {2} dB: speak continuously at your normal volume", sec, Voiceprint.ENROLL_S, db.toInt())
                }
                vpProgress.value = tr("Computing voiceprint…")
                Voiceprint.enroll(ctx, x)
            }
            vpProgress.value = null
            r.onSuccess { d -> syncVp(); commitAiTune(); L.i("UI voiceprint enrolled, valid windows=${d.windows} self-consistency=${"%.2f".format(d.consistency)}") }
                .onFailure { L.w("UI voiceprint enrollment failed: ${it.message}") }
            withContext(Dispatchers.Main) {
                r.onSuccess { d -> toast(if (d.consistency < 0.6f) tr("Voiceprint enrolled, but the recording had a lot of noise or other voices; consider re-recording somewhere quiet") else tr("Voiceprint enrolled")) }
                    .onFailure { toast(tr("Enrollment failed: {0}", it.message ?: it.javaClass.simpleName)) }
                done(r.isSuccess)
            }
        }
    }
    fun vpCancelEnroll() { vpCancel = true }

    /** Enroll during conversion: have shell take audio from the realtime path and compute the embedding in shell, save the result on return (prompt to restart conversion when the old injection service does not support it) */
    private fun vpEnrollLive(done: (Boolean) -> Unit) {
        val inj = com.taocrypt.micmask.inject.MicInjector
        vpCancel = false
        vpJob = viewModelScope.launch(Dispatchers.IO) {
            val r = runCatching {
                if (!vpEnsureModel()) throw IllegalStateException(tr("The voiceprint model hasn't been downloaded"))
                var st = inj.vpEnroll(1, Voiceprint.ENROLL_S) ?: throw IllegalStateException(tr("The injection service is too old for enrolling during voice changing: stop voice changing, start it again and retry"))
                if (st.state == 4 && st.err == 2) throw IllegalStateException(tr("The voiceprint model has not reached the voice-changing process yet: stop voice changing, start it again and retry"))
                L.i("UI voiceprint enrollment (during voice change) start")
                while (true) {
                    if (vpCancel) { inj.vpEnroll(0); throw IllegalStateException(tr("Cancelled")) }
                    when (st.state) {
                        1 -> vpProgress.value = tr("Recording {0}/{1} s · level {2} dB: keep talking at your normal volume (during voice changing, via the live path)", st.sec, Voiceprint.ENROLL_S, st.levelDb.toInt())
                        2 -> vpProgress.value = tr("Computing voiceprint…")
                        3 -> break
                        4 -> throw IllegalStateException(when (st.err) {
                            1 -> tr("Voice changing stopped; enrollment interrupted")
                            2 -> tr("The voiceprint model has not reached the voice-changing process yet: stop voice changing, start it again and retry")
                            3 -> tr("Too little usable speech: move closer to the mic, speak continuously at normal volume and record again")
                            5 -> tr("Cancelled")
                            else -> tr("Enrollment failed: {0}", st.detail)
                        })
                        else -> throw IllegalStateException(tr("Enrollment failed: {0}", "state=${st.state}"))
                    }
                    kotlinx.coroutines.delay(300)
                    st = inj.vpEnroll(2) ?: throw IllegalStateException(tr("Voice changing stopped; enrollment interrupted"))
                }
                val e = st.emb ?: throw IllegalStateException(tr("Voiceprint has the wrong size; please enroll again"))
                Voiceprint.saveComputed(ctx, e, st.consistency, st.windows)
            }
            vpProgress.value = null
            r.onSuccess { d -> syncVp(); commitAiTune(); L.i("UI voiceprint enrolled (during voice change), valid windows=${d.windows} self-consistency=${"%.2f".format(d.consistency)}") }
                .onFailure { L.w("UI voiceprint enrollment (during voice change) failed: ${it.message}") }
            withContext(Dispatchers.Main) {
                r.onSuccess { d -> toast(if (d.consistency < 0.6f) tr("Voiceprint enrolled, but the recording had a lot of noise or other voices; consider re-recording somewhere quiet") else tr("Voiceprint enrolled")) }
                    .onFailure { toast(tr("Enrollment failed: {0}", it.message ?: it.javaClass.simpleName)) }
                done(r.isSuccess)
            }
        }
    }
    /**
     * after-211: suggested voiceprint-threshold threshold. [refresh] = while converting, fetch from shell the similarity measured after current-voiceprint enrollment and recompute (called on an IO thread);
     * the computed suggestion is stored in prefs by enrollment time and still shown after conversion stops; invalidated on re-enrollment. Suggestion only, never changes the user's threshold
     */
    fun vpSuggestion(refresh: Boolean): VpSuggest.Result? {
        val d = Voiceprint.load(ctx) ?: return null
        if (refresh && _state.value.liveOn && vpOn()) {
            val sims = com.taocrypt.micmask.inject.MicInjector.vpScores()
            val r = sims?.let { VpSuggest.suggest(it) }
            if (r != null) {
                val old = prefs.getFloat("vp_sug_thr", -1f).takeIf { prefs.getLong("vp_sug_t", 0L) == d.time }
                val oldN = prefs.getInt("vp_sug_n", 0)
                // When a suggestion for the same voiceprint already exists, overwrite only with more samples (a few scores re-accumulated after an engine change / shell restart do not displace the previous one)
                if (old == null || r.n >= oldN) {
                    prefs.edit().putLong("vp_sug_t", d.time).putFloat("vp_sug_thr", r.thr).putFloat("vp_sug_low", r.low)
                        .putFloat("vp_sug_med", r.median).putInt("vp_sug_n", r.n).putInt("vp_sug_clamp", r.clamp).apply()
                    if (old == null || old != r.thr) L.i("UI voiceprint suggested threshold ${"%.2f".format(r.thr)} (measured ${r.n} times P10=${"%.2f".format(r.low)} median=${"%.2f".format(r.median)}, current ${"%.2f".format(vpThr())})")
                }
            }
        }
        if (prefs.getLong("vp_sug_t", 0L) != d.time) return null
        val thr = prefs.getFloat("vp_sug_thr", -1f).takeIf { it > 0f } ?: return null
        return VpSuggest.Result(thr, prefs.getFloat("vp_sug_low", 0f), prefs.getFloat("vp_sug_med", 0f), prefs.getInt("vp_sug_n", 0), prefs.getInt("vp_sug_clamp", 0))
    }
    /** Adopt the suggested threshold in one tap (only changes it when the user taps), pushed to the running engine */
    fun vpApplySuggestion(thr: Float) {
        val old = vpThr()
        setVpThr(thr); commitAiTune()
        L.i("UI voiceprint adopted the suggested threshold ${"%.2f".format(old)} → ${"%.2f".format(vpThr())}")
    }
    /** Delete the enrolled voiceprint (and disable the voiceprint threshold) */
    fun vpDelete() {
        Voiceprint.delete(ctx)
        if (vpMode() == 1) saveVpMode(0)
        syncVp(); commitAiTune()
        L.i("UI voiceprint deleted")
    }
    // ---- Voiceprint focus (Alkove): learn a Timbre voiceprint (about 8 seconds), JSON in the private directory, handed to shell via tune
    fun focusModelsReady(): Boolean = AlkoveStore.modelsReady(ctx)
    fun focusPrintTime(): Long? = AlkoveStore.printTime(ctx)
    /** Register a focus voiceprint. Cannot record during conversion (the microphone is occupied by the injection path) */
    fun focusEnroll(done: (Boolean) -> Unit) {
        if (vpBusy()) return
        if (_state.value.liveOn) { toast(tr("Can't enroll while voice changing is on; stop it first")); done(false); return }
        if (!hasMicPermission()) { toast(tr("Microphone permission is required to record")); done(false); return }
        vpCancel = false
        vpJob = viewModelScope.launch(Dispatchers.IO) {
            val r = runCatching {
                if (!focusEnsureModels()) throw IllegalStateException(tr("Voice focus models are not downloaded yet"))
                vpProgress.value = tr("Preparing to record…")
                AlkoveStore.enroll(ctx, { vpCancel }) { sec, p, db ->
                    vpProgress.value = tr("Recording {0} s · learned {1}% · level {2} dB: keep speaking at your normal volume", sec, (p * 100).toInt(), db.toInt())
                }
            }
            vpProgress.value = null
            r.onSuccess { syncVp(); commitAiTune(); L.i("UI focus voiceprint registered accepted=${it.accepted} rejected=${it.rejected} recording=${it.seconds}s") }
                .onFailure { L.w("UI focus voiceprint registration failed: ${it.message}") }
            withContext(Dispatchers.Main) {
                r.onSuccess { toast(if (it.rejected > it.accepted) tr("Voiceprint registered, but the recording had a lot of noise or other voices; consider re-recording somewhere quiet") else tr("Voiceprint registered")) }
                    .onFailure { toast(tr("Registration failed: {0}", it.message ?: it.javaClass.simpleName)) }
                done(r.isSuccess)
            }
        }
    }
    /** Delete the focus voiceprint (mode unchanged; runs as nearest-voice afterwards) */
    fun focusDelete() {
        AlkoveStore.deletePrint(ctx)
        syncVp(); commitAiTune()
        L.i("UI focus voiceprint deleted (running with the nearest voice)")
    }
    fun aiRms(): Float = prefs.getFloat("ai_rms", 0f)
    fun aiFormant(): Float = prefs.getFloat("ai_formant", 0f)
    /** Formant algorithm (pref ai_formant_algo): 0 = PSOLA (default) 1 = envelope (experimental, LiveRvc.FORMANT_ENV) */
    fun aiFormantAlgo(): Int = prefs.getInt("ai_formant_algo", LiveRvc.FORMANT_PSOLA).coerceIn(0, 1)
    fun setAiFormantAlgo(v: Int) {
        val a = v.coerceIn(0, 1)
        prefs.edit().putInt("ai_formant_algo", a).apply(); vcfgTouch()
        com.taocrypt.micmask.inject.MicInjector.tuneFormantAlgo = a; clipEngine?.formantAlgo = a
        L.i("UI formant algorithm → ${LiveRvc.formantAlgoLabel(a)}")
        commitAiTune()
    }
    fun aiPhaseLock(): Boolean = prefs.getBoolean("ai_phase_lock", false)
    /**
     * First-sentence buffer guard (PR #9, experimental, pref ai_first_speech_guard, off by default): leave enough "feature + synthesis" headroom in the output buffer during silence to reduce the first sentence after silence being swallowed;
     * the cost is slightly higher silence->speech latency (at most about one block). Snapdragon only (not shown / not enabled in shell on non-Snapdragon). Global item, not part of per-voice configuration
     */
    fun aiFirstSpeechGuard(): Boolean = prefs.getBoolean("ai_first_speech_guard", false)
    fun setAiFirstSpeechGuard(on: Boolean) {
        prefs.edit().putBoolean("ai_first_speech_guard", on).apply()
        com.taocrypt.micmask.inject.MicInjector.tuneFirstSpeechGuard = on
        L.i("UI first-sentence buffer guard (experimental) → ${if (on) "on" else "off"}")
        commitAiTune()
    }
    /** Input/output noise reduction (spectral gate): effective immediately, no reload */
    fun aiDnIn(): Boolean = prefs.getBoolean("ai_dn_in", false)
    fun aiDnOut(): Boolean = prefs.getBoolean("ai_dn_out", false)
    fun setAiDnIn(v: Boolean) { prefs.edit().putBoolean("ai_dn_in", v).apply(); com.taocrypt.micmask.inject.MicInjector.tuneDnIn = v; commitAiTune() }
    fun setAiDnOut(v: Boolean) { prefs.edit().putBoolean("ai_dn_out", v).apply(); com.taocrypt.micmask.inject.MicInjector.tuneDnOut = v; commitAiTune() }
    /** Loudness following / formant: no reload; after release commitAiTune pushes to the running engine; phase locking reloads the synthesizer */
    fun setAiRms(v: Float) { prefs.edit().putFloat("ai_rms", v).apply(); vcfgTouch(); com.taocrypt.micmask.inject.MicInjector.tuneRms = v; clipEngine?.rmsFollow = v }
    fun setAiFormant(v: Float) { prefs.edit().putFloat("ai_formant", v).apply(); vcfgTouch(); com.taocrypt.micmask.inject.MicInjector.tuneFormant = v; clipEngine?.formant = v }
    fun setAiPhaseLock(v: Boolean) { prefs.edit().putBoolean("ai_phase_lock", v).apply(); vcfgTouch(); com.taocrypt.micmask.inject.MicInjector.tunePl = v; commitAiTune() }
    /** Vocoder (pref ai_vocoder = auto / ort / neon16 / npu) -> 0 auto 1 ORT full graph 2 NEON fp16 3 Snapdragon NPU */
    fun aiVocoder(): Int = when (prefs.getString("ai_vocoder", "auto")) { "ort" -> 1; "neon16" -> 2; "npu" -> 3; else -> 0 }
    /** Also hand HuBERT (content feature) to the Snapdragon NPU; off by default */
    fun aiHubNpu(): Boolean = prefs.getBoolean("ai_hubert_npu", false)
    fun setAiHubNpu(on: Boolean) {
        if (on == aiHubNpu()) return
        prefs.edit().putBoolean("ai_hubert_npu", on).apply()
        com.taocrypt.micmask.inject.MicInjector.tuneVoc = aiTuneVoc()
        L.i("AI HuBERT NPU → $on")
    }
    /** Value sent to the inference engine: vocoder 0..3, HuBERT on NPU adds 4, pitch via FCPE (and the model is downloaded) adds 8 (LiveRvc.FCPE_FLAG),
     * NEON fused compute (PR #3, experimental, off by default) adds 16 (LiveRvc.FUSED_NEON_FLAG; the PR originally used 8, conflicting with FCPE, changed to 16 when merged) */
    fun aiTuneVoc(): Int {
        val vocoder = aiVocoder()
        val fused = aiFusedNeon() && rvcCanUseNeon(vocoder)
        return vocoder or (if (aiHubNpu()) 4 else 0) or (if (aiF0Fcpe() && FcpeStore.ready(ctx)) LiveRvc.FCPE_FLAG else 0) or
            (if (fused) LiveRvc.FUSED_NEON_FLAG else 0)
    }
    fun aiFusedNeon() = prefs.getBoolean("ai_fused_neon", false)
    fun setAiFusedNeon(on: Boolean) {
        prefs.edit().putBoolean("ai_fused_neon", on).apply()
        com.taocrypt.micmask.inject.MicInjector.tuneVoc = aiTuneVoc()
    }
    // ---- Pitch algorithm (2.1.1-alpha.27): pref ai_f0 = "rmvpe" (default) / "fcpe"
    fun aiF0Fcpe(): Boolean = prefs.getString("ai_f0", "rmvpe") == "fcpe"
    fun fcpeReady(): Boolean = FcpeStore.ready(ctx)
    // ---- MeanVC2 P2 voiceprint extraction (feat/meanvc2): conversion page "More -> extract voiceprint". All in the app process, never touches the injection process
    /** Extracted voiceprint not yet saved */
    class Mv2Extracted(val emb: FloatArray, val voicedMs: Int, val usedMs: Int, val src: String)
    /** Current step description (recording / decoding / downloading / extracting), null = idle */
    val mvxStage = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    /** While recording: milliseconds recorded (-1 = not recording) and level */
    val mvxRecMs = kotlinx.coroutines.flow.MutableStateFlow(-1)
    val mvxRecDb = kotlinx.coroutines.flow.MutableStateFlow(-120f)
    val mvxResult = kotlinx.coroutines.flow.MutableStateFlow<Mv2Extracted?>(null)
    /** User-facing hint (failure reason / too short, please re-record / saved) */
    val mvxMsg = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    @Volatile private var mvxJob: kotlinx.coroutines.Job? = null
    @Volatile private var mvxStopRec = false
    @Volatile private var mvxCancel = false
    fun mvxBusy() = mvxJob?.isActive == true
    fun mvxEncoderReady() = MeanVc2Store.speakerReady(ctx)
    fun mvxEncoderMb() = MeanVc2Store.speakerSizeMb(ctx)
    /** First-use dialog: the user has ticked "the voice owner's consent obtained" and confirmed the license explanation */
    fun mvxConsented() = prefs.getBoolean("mv2_spk_consent", false)
    private fun mvxLive() = com.taocrypt.micmask.inject.MicInjector.liveOn || _state.value.liveOn
    private fun mvxRepos() = _state.value.repos.filter { it.on }.map { it.url }
    /** Actual encoder size shown in the first-use dialog (bytes, from the repo's meanvc2/hashes.json); callback on the main thread, error text if unavailable */
    fun mvxSpeakerBytes(done: (Long?, String?) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val r = runCatching { MeanVc2Store.speakerBytes(mvxRepos()) }
            r.exceptionOrNull()?.let { L.w("Extract voiceprint: failed to get the encoder size: ${it.message}") }
            kotlinx.coroutines.withContext(Dispatchers.Main) { done(r.getOrNull(), r.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }) }
        }
    }
    /** First-use dialog confirmed: remember consent and download the speaker encoder from enabled repos (usable immediately if already downloaded) */
    fun mvxAcceptAndDownload() {
        prefs.edit().putBoolean("mv2_spk_consent", true).apply()
        L.i("Extract voiceprint: user confirmed the encoder license (CC BY-SA 3.0) and checked that voice-owner consent was obtained")
        if (mvxEncoderReady() || mvxBusy()) return
        if (noRepoBlock("Speaker encoder", com.taocrypt.micmask.repo.DownloadNetHint.IMPORT_MV2_SPEAKER) { mvxAcceptAndDownload() }) return
        mvxCancel = false; mvxMsg.value = null
        mvxJob = viewModelScope.launch(Dispatchers.IO) {
            com.taocrypt.micmask.repo.DownloadService.start(ctx, tr("Speaker encoder"), com.taocrypt.micmask.repo.DownloadNetHint.TOPIC_MV2)
            try {
                mvxStage.value = tr("Preparing download…")
                MeanVc2Store.downloadSpeaker(ctx, mvxRepos()) { p, f ->
                    if (mvxCancel) throw java.util.concurrent.CancellationException(tr("Cancelled"))
                    mvxStage.value = tr("Downloading speaker encoder {0}%", (p * 100).toInt()); com.taocrypt.micmask.repo.DownloadService.progress(ctx, p, f)
                }
                L.i("Extract voiceprint: speaker encoder ready, ${MeanVc2Store.speakerSizeMb(ctx)}MB")
                mvxMsg.value = tr("Speaker encoder downloaded. You can now record or pick audio")
            } catch (t: Throwable) {
                if (t is java.util.concurrent.CancellationException) { L.i("Extract voiceprint: encoder download canceled (downloaded parts kept, will resume next time)"); mvxMsg.value = tr("Download canceled. It will resume next time") }
                else { L.e("Extract voiceprint: encoder download failed", t); mvxMsg.value = tr("Failed: {0}", t.message ?: t.javaClass.simpleName) + dlNetNote(t)
                    com.taocrypt.micmask.repo.DownloadNetHint.failedWithImport(com.taocrypt.micmask.repo.DownloadNetHint.IMPORT_MV2_SPEAKER) }
            } finally { com.taocrypt.micmask.repo.DownloadService.stop(ctx); mvxStage.value = null }
        }
    }
    fun mvxDeleteEncoder() {
        if (mvxBusy()) { toast(tr("Extracting a voice; delete it after it finishes")); return }
        val mb = MeanVc2Store.speakerSizeMb(ctx)
        MeanVc2Store.deleteSpeaker(ctx)
        L.i("Extract voiceprint: deleted the speaker encoder (${mb}MB)")
        toast(tr("Speaker encoder deleted ({0} MB)", mb))
    }
    // ---- MeanVC2 realtime bundle (fbank/asr/gtm/dit/vocos) download and deletion: originally under "Settings -> Experimental: MeanVC2 benchmark", moved to the bottom of the "extract voice" page after benchmark deletion
    fun mv2ModelReady() = MeanVc2Store.ready(ctx)
    /** Files missing locally from the realtime bundle (same criterion as ModelStore.locate: exists and > 1 KB) */
    fun mv2MissingFiles(): List<String> = MeanVc2Stream.FILES.values.filter { f -> java.io.File(MeanVc2Store.dir(ctx), f).let { !(it.isFile && it.length() > 1024) } }
    /** Whether the base models the current engine needs are complete; if not, show the matching dialog (MeanVC2 bundle / RVC base models), log, reset liveOn, return false */
    private fun engineModelsOk(mv2: Boolean, why: String, start: Boolean = true): Boolean {
        if (mv2) {
            val miss = mv2MissingFiles()
            if (miss.isEmpty()) return true
            L.w("$why: voiceprint voice, the MeanVC2 realtime set is missing ${miss.joinToString()}")
            _state.value = if (start) _state.value.copy(liveOn = false, liveMsg = tr("MeanVC2 real-time kit missing: {0}", miss.joinToString("、")), mv2MissDialog = miss)
                else _state.value.copy(mv2MissDialog = miss)
        } else {
            if (!baseMissing()) return true
            L.w("$why: RVC voice, missing base models ${baseMissingFiles().joinToString()}")
            _state.value = if (start) _state.value.copy(liveOn = false, liveMsg = tr("Base models missing: add the official model repository and download any voice first"), baseMissDialog = true)
                else _state.value.copy(baseMissDialog = true)
        }
        return false
    }
    fun dismissMv2Miss() { _state.value = _state.value.copy(mv2MissDialog = emptyList()) }
    fun mv2ModelBytes() = MeanVc2Store.sizeBytes(ctx)
    /** Download the realtime bundle from enabled repos (no-op if already downloaded); progress in the extraction page's step line, cancellable (downloaded shards kept, resumed next time) */
    fun mv2ModelDownload() {
        if (MeanVc2Store.ready(ctx) || mvxBusy()) return
        if (noRepoBlock("MeanVC2 model", com.taocrypt.micmask.repo.DownloadNetHint.IMPORT_MV2) { mv2ModelDownload() }) return
        mvxCancel = false; mvxMsg.value = null
        mvxJob = viewModelScope.launch(Dispatchers.IO) {
            com.taocrypt.micmask.repo.DownloadService.start(ctx, tr("MeanVC2 models"), com.taocrypt.micmask.repo.DownloadNetHint.TOPIC_MV2)
            try {
                mvxStage.value = tr("Preparing download…")
                MeanVc2Store.download(ctx, mvxRepos()) { p, f ->
                    if (mvxCancel) throw java.util.concurrent.CancellationException(tr("Cancelled"))
                    mvxStage.value = tr("Downloading MeanVC2 models {0}%", (p * 100).toInt()); com.taocrypt.micmask.repo.DownloadService.progress(ctx, p, f)
                }
                L.i("MeanVC2 model: manual download complete, ${MeanVc2Store.sizeMb(ctx)}MB")
                mvxMsg.value = tr("MeanVC2 models downloaded")
            } catch (t: Throwable) {
                if (t is java.util.concurrent.CancellationException) { L.i("MeanVC2 model: download canceled (downloaded parts kept, will resume next time)"); mvxMsg.value = tr("Download canceled. It will resume next time") }
                else { L.e("MeanVC2 model: download failed", t); mvxMsg.value = tr("Failed: {0}", t.message ?: t.javaClass.simpleName) + dlNetNote(t)
                    com.taocrypt.micmask.repo.DownloadNetHint.failedWithImport(com.taocrypt.micmask.repo.DownloadNetHint.IMPORT_MV2) }
            } finally { com.taocrypt.micmask.repo.DownloadService.stop(ctx); mvxStage.value = null }
        }
    }
    /**
     * round5: with no enabled model repo, do not download (and do not start the download foreground service); show a "no model repo enabled yet" prompt (open model-repo settings / open the official resources download page (round8); since round9 no more "manual import" button).
     * round6: a repo is enabled but the official repo is not among them (same OfficialRepo.isOfficial criterion as when adding a repo, see RepoGate.check) -> the repo summary may lack base models /
     * MeanVC2 files, so first show a "official model repo not enabled" prompt; after the user taps "download anyway" this process no longer blocks and re-runs [retry].
     * [kind] = DownloadNetHint.IMPORT_* (0 = no manual import); [topic] = DownloadNetHint.TOPIC_* (anchor of the resources download page in the prompt, see ResourcePage.anchors; meanvc2-base when kind is non-zero). Returns true = blocked
     */
    private fun noRepoBlock(what: String, kind: Int = 0, topic: Int = com.taocrypt.micmask.repo.DownloadNetHint.TOPIC_GENERIC, retry: () -> Unit = {}): Boolean {
        val st = com.taocrypt.micmask.repo.RepoGate.check(mvxRepos())
        if (!com.taocrypt.micmask.repo.RepoGate.blocks(st, noOfficialAck)) return false
        if (st == com.taocrypt.micmask.repo.RepoGate.State.NONE) {
            L.w("$what: no enabled model repository, not downloading, prompting to go to the model repository settings / official site resource download page")
            com.taocrypt.micmask.repo.DownloadNetHint.noRepo(kind, topic)
        } else {
            L.w("$what: ${mvxRepos().size} repositories enabled but none of them official (addresses do not contain Taocrypt/MicMask), base models / MeanVC2 files may be missing, prompting first")
            com.taocrypt.micmask.repo.DownloadNetHint.noOfficial(kind, topic) {
                noOfficialAck = true
                L.i("$what: user chose to download anyway on the \"no official repository\" prompt (will not prompt again in this run)")
                retry()
            }
        }
        return true
    }
    /** round6: in this run the user already tapped "download anyway" on the "no official repo" prompt */
    @Volatile private var noOfficialAck = false

    // ---- round5: MeanVC2 manual import (realtime bundle fbank/asr/dit/vocos/gtm, speaker encoder speaker.int8.onnx; may be in one zip)
    /** Cumulative result of this import: validated file names, error text, encoders skipped for lack of license consent */
    private class Mv2Batch { val ok = LinkedHashSet<String>(); val errs = ArrayList<String>(); var spkNoConsent = false }

    /** If it is a MeanVC2 file, import it and return true (the encoder requires license consent, otherwise record the skip); otherwise return false */
    private fun mv2ImportEntry(name: String, input: java.io.InputStream, b: Mv2Batch, tick: (String, Long) -> Unit = { _, _ -> }): Boolean {
        val spec = Mv2Import.identify(name) ?: return false
        if (spec.name != name.substringAfterLast('/')) L.i("MeanVC2 manual import: $name recognized as ${spec.name}")
        if (spec.speaker && !mvxConsented()) { b.spkNoConsent = true; L.w("MeanVC2 manual import: the speaker encoder license has not been accepted yet, skipping $name"); return true }
        val r = runCatching { MeanVc2Store.importOne(ctx, spec, input) { n -> tick(spec.name, n) } }
            .getOrElse { MeanVc2Store.Imported(spec, tr("{0} import failed: {1}", spec.name, it.message ?: it.javaClass.simpleName)) }
        if (r.err == null) b.ok += spec.name else b.errs += r.err
        return true
    }

    /** Import-completion hint: how many passed, which realtime-bundle files are still missing, which one is wrong */
    private fun mv2BatchMsg(b: Mv2Batch): String? {
        if (b.ok.isEmpty() && b.errs.isEmpty() && !b.spkNoConsent) return null
        val miss = runCatching { MeanVc2Store.finishImport(ctx, b.ok) }.getOrElse { L.e("MeanVC2 manual import: cleanup failed", it); emptyList() }
        val parts = ArrayList<String>()
        val streamOk = b.ok.count { it != Mv2Import.SPEAKER.name }
        if (streamOk > 0) parts += if (miss.isEmpty()) tr("MeanVC2 models imported and ready to use") else tr("Imported {0} MeanVC2 model files; still missing {1}", streamOk, miss.joinToString("、"))
        if (Mv2Import.SPEAKER.name in b.ok) parts += tr("Speaker encoder imported; you can now extract voices")
        if (b.spkNoConsent) parts += tr("Speaker encoder not imported: first accept the license notice on the \"Extract voice\" page, then import it")
        if (b.errs.isNotEmpty()) parts += tr("Not imported: {0}", b.errs.joinToString("；"))
        L.i("MeanVC2 manual import: passed ${b.ok.joinToString().ifEmpty { "none" }}; failed ${b.errs.size}; the realtime set is still missing ${miss.joinToString().ifEmpty { "none" }}")
        return parts.joinToString("；")
    }

    /** "Manual import" on the "extract voice" page / download-failure prompt: pick files or a zip (multi-select allowed) */
    fun mv2ImportFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (mvxLive()) { toast(tr("Live voice changing is on; stop it before importing")); return }
        if (mvxBusy() || mvxPreview.value == 1) { toast(tr("Processing, please wait")); return }
        mvxMsg.value = null
        mvxJob = viewModelScope.launch(Dispatchers.IO) {
            val b = Mv2Batch(); var other = 0
            try {
                for (u in uris) {
                    val disp = queryName(u) ?: u.lastPathSegment.orEmpty()
                    mvxStage.value = tr("Importing {0}…", disp)
                    val tick = { nm: String, n: Long -> mvxStage.value = tr("Importing and verifying {0} ({1} MB)…", nm, n shr 20) }
                    if (disp.lowercase().endsWith(".zip")) {
                        ctx.contentResolver.openInputStream(u)!!.use { raw ->
                            java.util.zip.ZipInputStream(raw.buffered(1 shl 20)).use { z ->
                                while (true) { val e = z.nextEntry ?: break; if (!e.isDirectory && !mv2ImportEntry(e.name, z, b, tick)) other++ }
                            }
                        }
                    } else if (Mv2Import.identify(disp) != null) ctx.contentResolver.openInputStream(u)!!.use { mv2ImportEntry(disp, it, b, tick) }
                    else other++
                }
                mvxMsg.value = mv2BatchMsg(b) ?: tr("No MeanVC2 model files found (fbank.onnx, asr.int8.onnx, dit.int8.onnx, vocos.int8.onnx, gtm.onnx, speaker.int8.onnx, or a zip containing them)")
            } catch (t: Throwable) {
                L.e("MeanVC2 manual import failed", t); mvxMsg.value = tr("Import failed: {0}", t.message ?: t.javaClass.simpleName)
            } finally { mvxStage.value = null }
        }
    }
    /** Remember the user's consent to the encoder license (the same dialog as before manual import) */
    fun mvxConsent() {
        prefs.edit().putBoolean("mv2_spk_consent", true).apply()
        L.i("Extract voiceprint: user confirmed the encoder license (CC BY-SA 3.0) and checked that voice-owner consent was obtained (manual import)")
    }

    /** Delete the realtime bundle; do not delete during realtime conversion / extraction or preview generation (the engine is reading these files) */
    fun mv2ModelDelete() {
        if (mvxLive()) { toast(tr("Real-time voice changing is on; stop it before deleting")); return }
        if (mvxBusy() || mvxPreview.value == 1) { toast(tr("Processing, please wait")); return }
        val sz = SizeFmt.of(MeanVc2Store.sizeBytes(ctx))
        MeanVc2Store.delete(ctx)
        File(ctx.cacheDir, "meanvc2-bench.wav").delete()  // Also clear conversion output left by the deleted "MeanVC2 benchmark"
        L.i("MeanVC2 model: deleted the realtime set ($sz)")
        toast(tr("MeanVC2 models deleted ({0})", sz))
    }
    fun mvxCancelJob() { mvxCancel = true; mvxStopRec = true }
    /** Whether extraction can start; returns the reason to show the user when it cannot */
    private fun mvxBlocked(): String? = when {
        mvxLive() -> tr("Real-time voice changing is on; stop it before extracting a voice")
        mvxBusy() -> tr("Processing, please wait")
        !mvxEncoderReady() -> tr("Speaker encoder not downloaded yet")
        else -> null
    }
    /** Record 5-10 seconds of body-mic audio (app-process AudioRecord, not via injection), then extract */
    fun mvxRecord() {
        mvxBlocked()?.let { mvxMsg.value = it; return }
        mvxStopRec = false; mvxCancel = false; mvxMsg.value = null; mvxResult.value = null
        mvxJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                mvxStage.value = tr("Recording…"); mvxRecMs.value = 0
                L.i("Extract voiceprint: start recording (${MeanVc2Speaker.REC_MIN_S}–${MeanVc2Speaker.REC_MAX_S} s, 16 kHz)")
                val x = MeanVc2Speaker.record({ mvxStopRec }) { ms, db -> mvxRecMs.value = ms; mvxRecDb.value = db }
                mvxRecMs.value = -1
                if (mvxCancel) throw java.util.concurrent.CancellationException()
                L.i("Extract voiceprint: recording ended, ${x.size * 1000 / MeanVc2Speaker.SR}ms")
                mvxProcess(x, tr("Record"))
            } catch (t: Throwable) { mvxFail(t) } finally { mvxRecMs.value = -1; mvxStage.value = null }
        }
    }
    /** The user may stop after recording at least [MeanVc2Speaker.REC_MIN_S] seconds */
    fun mvxStopRecord() { if (mvxRecMs.value >= MeanVc2Speaker.REC_MIN_S * 1000) mvxStopRec = true }
    /** Pick an audio file (SAF): decode wav directly, m4a / mp3 etc. via MediaExtractor + MediaCodec, convert to 16 kHz mono, then extract */
    fun mvxPickFile(uri: Uri, srcName: String? = null) {
        mvxBlocked()?.let { mvxMsg.value = it; return }
        mvxStopRec = false; mvxCancel = false; mvxMsg.value = null; mvxResult.value = null
        mvxJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                mvxStage.value = tr("Reading and decoding…")
                // A voiceprint uses at most 20 s of valid speech; decode only the first 60 s of long audio to avoid decoding a whole song into memory
                val d = AudioIo.decodeTo16k(ctx, uri, maxSec = 60)
                L.i("Extract voiceprint: decoding ${d.sourceName}, original sample rate ${d.originRate} → 16k, ${d.samples.size * 1000L / MeanVc2Speaker.SR}ms")
                if (mvxCancel) throw java.util.concurrent.CancellationException()
                mvxProcess(d.samples, srcName ?: d.sourceName)
            } catch (t: Throwable) { mvxFail(t) } finally { mvxStage.value = null }
        }
    }
    private fun mvxFail(t: Throwable) {
        if (t is java.util.concurrent.CancellationException) { L.i("Extract voiceprint: canceled"); mvxMsg.value = tr("Cancelled"); return }
        L.e("Extract voiceprint failed", t)
        mvxMsg.value = tr("Failed: {0}", t.message ?: t.javaClass.simpleName)
    }
    /** 16 kHz mono -> trim leading/trailing silence -> at least 3 s of valid speech -> load the encoder and run once -> release immediately */
    private fun mvxProcess(x16: FloatArray, src: String) {
        val tr0 = MeanVc2Speaker.trim(x16)
        L.i("Extract voiceprint: silence trimming, head ${tr0.headMs}ms tail ${tr0.tailMs}ms, remaining ${tr0.wav.size * 1000L / MeanVc2Speaker.SR}ms, valid speech ${tr0.voicedMs}ms")
        if (tr0.voicedMs < MeanVc2Speaker.MIN_VOICED_MS) {
            mvxMsg.value = tr("Only {0} s of speech found; at least 3 s is needed. Move closer to the mic, speak continuously at a normal volume and record again", "%.1f".format(tr0.voicedMs / 1000f))
            return
        }
        val wav = if (tr0.wav.size > MeanVc2Speaker.SR * MeanVc2Speaker.MAX_INPUT_S) tr0.wav.copyOf(MeanVc2Speaker.SR * MeanVc2Speaker.MAX_INPUT_S) else tr0.wav
        if (mvxLive()) throw IllegalStateException(tr("Real-time voice changing is on; stop it before extracting a voice"))
        val f = MeanVc2Store.speakerFile(ctx) ?: throw IllegalStateException(tr("Speaker encoder not downloaded yet"))
        mvxStage.value = tr("Loading speaker encoder…")
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        val emb = MeanVc2Speaker.load(f, threads).use { enc ->
            L.i("Extract voiceprint: encoder loaded, ${enc.loadMs}ms (threads $threads)")
            if (mvxCancel) throw java.util.concurrent.CancellationException()
            mvxStage.value = tr("Extracting voice…")
            val t0 = System.nanoTime()
            enc.embed(wav).also { L.i("Extract voiceprint: encoding ${wav.size * 1000L / MeanVc2Speaker.SR}ms of audio took ${(System.nanoTime() - t0) / 1_000_000}ms, norm ${"%.3f".format(kotlin.math.sqrt(it.sumOf { v -> v.toDouble() * v }))}") }
        }
        L.i("Extract voiceprint: encoder released")
        mvxResult.value = Mv2Extracted(emb, tr0.voicedMs, wav.size * 1000 / MeanVc2Speaker.SR, src)
    }
    /** Handed back by quick recording (floating window): extract voice / add sound pack to the "quick recordings" group / import local audio / pending file for file voice conversion (round5) */
    private fun onQuickRec(r: QuickRec.Result) {
        val u = Uri.fromFile(r.file)
        L.i("Quick record: processed ${r.target} ${r.file.name} ${r.ms}ms, source ${if (r.src == 1) "other apps' audio" else "microphone"}")
        when (r.target) {
            QuickRec.TARGET_MV2 -> mvxPickFile(u, tr("Floating recorder"))
            QuickRec.TARGET_SFX -> importToGroup(listOf(u), tr("Quick recording"))
            QuickRec.TARGET_LOCAL -> importSounds(listOf(u), fx = false)
            QuickRec.TARGET_FILE -> {
                if (_state.value.busy || _state.value.recording) { _state.value = _state.value.copy(toast = tr("Busy with another task; the floating-window recording wasn't loaded. Try again shortly")); return }
                pickAudio(u)
            }
            else -> L.w("Quick record: unknown caller ${r.target}")
        }
    }
    fun mvxDiscard() { mvxPreviewStop(); mvxResult.value = null; mvxMsg.value = null }
    // ---- P3 preview: built-in male voice first ~6 s + 0.5 s silence, non-realtime-convert once in the app process with the just-extracted voiceprint, then play */
    /** Preview state: 0 idle, 1 generating (including downloading MeanVC2 models), 2 playing */
    val mvxPreview = kotlinx.coroutines.flow.MutableStateFlow(0)
    @Volatile private var mvxPrevFor: Mv2Extracted? = null
    private fun mvxPrevFile() = File(ctx.cacheDir, "meanvc2-preview.wav")
    fun mvxPreviewStop() {
        VoicePreviewPlayer.stop()
        if (mvxPreview.value == 2) mvxPreview.value = 0
    }
    fun mvxPreviewToggle() {
        when (mvxPreview.value) {
            1 -> return
            2 -> { mvxPreviewStop(); return }
        }
        val r = mvxResult.value ?: return
        if (mvxLive()) { mvxMsg.value = tr("Real-time voice changing is on and a preview would compete for the CPU; stop it first"); return }
        if (!MeanVc2Store.ready(ctx) && noRepoBlock("Preview (MeanVC2 model)", com.taocrypt.micmask.repo.DownloadNetHint.IMPORT_MV2) { mvxPreviewToggle() }) return
        if (mvxBusy()) { mvxMsg.value = tr("Processing, please wait"); return }
        mvxPreview.value = 1; mvxMsg.value = null
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val f = mvxPrevFile()
                if (mvxPrevFor !== r || !f.isFile) {
                    if (!MeanVc2Store.ready(ctx)) {
                        com.taocrypt.micmask.repo.DownloadService.start(ctx, tr("MeanVC2 models"), com.taocrypt.micmask.repo.DownloadNetHint.TOPIC_MV2)
                        try {
                            mvxStage.value = tr("Preparing download…")
                            MeanVc2Store.download(ctx, mvxRepos()) { p, fl ->
                                mvxStage.value = tr("Downloading MeanVC2 models {0}%", (p * 100).toInt()); com.taocrypt.micmask.repo.DownloadService.progress(ctx, p, fl)
                            }
                        } finally { com.taocrypt.micmask.repo.DownloadService.stop(ctx); mvxStage.value = null }
                    }
                    mvxStage.value = tr("Generating preview…")
                    val sr = MeanVc2Stream.SR
                    val src0 = MeanVc2Clip.source(ctx)
                    val src = src0.copyOf(minOf(src0.size, sr * 6)) + FloatArray(sr / 2)
                    val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
                    val t0 = System.nanoTime()
                    val out = java.io.ByteArrayOutputStream(src.size * 2)
                    MeanVc2Stream.load(MeanVc2Store.dir(ctx), threads).use { s ->
                        s.setTarget(r.emb)
                        var i = 0
                        while (i < src.size) {
                            if (mvxLive()) throw IllegalStateException(tr("Real-time voice changing is on and a preview would compete for the CPU; stop it first"))
                            val n = minOf(MeanVc2Stream.CHUNK, src.size - i)
                            for (v in s.process(src.copyOfRange(i, i + n))) { val x = (v.coerceIn(-1f, 1f) * 32767).toInt(); out.write(x and 0xff); out.write((x shr 8) and 0xff) }
                            i += n
                        }
                    }
                    MeanVc2Clip.writeWav(f, out.toByteArray())
                    mvxPrevFor = r
                    L.i("Extract voiceprint: preview generated, ${out.size() / 2 * 1000L / sr}ms, took ${(System.nanoTime() - t0) / 1_000_000}ms ($threads threads)")
                }
                kotlinx.coroutines.withContext(Dispatchers.Main) {
                    if (mvxResult.value !== r) { mvxPreview.value = 0; return@withContext }
                    VoicePreviewPlayer.play(f, onEnd = { mvxPreview.value = 0 }, onError = { e -> mvxPreview.value = 0; mvxMsg.value = tr("Couldn't play preview: {0}", e) })
                    mvxPreview.value = 2
                }
            } catch (t: Throwable) {
                L.e("Extract voiceprint: preview failed", t)
                mvxPreview.value = 0; mvxMsg.value = tr("Preview failed: {0}", t.message ?: t.javaClass.simpleName) + dlNetNote(t)
            } finally { mvxStage.value = null; if (mvxPreview.value == 1) mvxPreview.value = 0 }
        }
    }
    /** Save as a voiceprint voice/timbre <voice>_mv2.emb (same format as a test voiceprint), display name = [name]; returns success */
    fun mvxSave(name: String): Boolean {
        val r = mvxResult.value ?: return false
        val nm = name.trim().take(40)
        if (nm.isEmpty()) { mvxMsg.value = tr("Please enter a name"); return false }
        val d = ModelStore.internalDir(ctx).apply { mkdirs() }
        val stamp = java.text.SimpleDateFormat("yyyyMMddHHmmss", java.util.Locale.ROOT).format(java.util.Date())
        var v = "vp$stamp"; var i = 2
        while (ModelStore.isMv2(ctx, v) || ModelStore.voices(ctx).contains(v)) v = "vp${stamp}_${i++}"
        val ok = runCatching {
            writeAtomic(File(d, ModelStore.mv2Emb(v))) { tmp -> tmp.writeText(MeanVc2Speaker.embText(r.emb)) }
            MeanVc2Live.readEmb(File(d, ModelStore.mv2Emb(v)))
        }.onFailure { L.e("Extract voiceprint: save failed", it); mvxMsg.value = tr("Save failed: {0}", it.message) }.isSuccess
        if (!ok) return false
        ModelStore.setVoiceAlias(ctx, v, nm)
        L.i("Extract voiceprint: saved voiceprint voice $v (display name \"$nm\", valid speech ${r.voicedMs}ms, source ${r.src})")
        refreshVoices()
        mvxPreviewStop(); mvxResult.value = null
        mvxMsg.value = tr("Saved as voice \"{0}\". Pick it in the voice list to use MeanVC2 for live voice changing", nm)
        return true
    }
    val fcpeProgress = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    /** Prompt when FCPE is unavailable from the repo: true = no repo added/enabled, false = the repo has no FCPE; null = do not show */
    val fcpeMiss = kotlinx.coroutines.flow.MutableStateFlow<Boolean?>(null)
    fun dismissFcpeMiss() { fcpeMiss.value = null }
    /** Whether any model repo is enabled (check when FCPE is selected; if none, prompt to add one directly instead of showing a download dialog) */
    fun hasRepo(): Boolean = _state.value.repos.any { it.on }
    @Volatile private var fcpeJob: kotlinx.coroutines.Job? = null
    /** Switch pitch algorithm: during conversion only swap the pitch session (stream keeps running); hand a just-downloaded model to the injection process first */
    fun setAiF0(fcpe: Boolean) {
        val k = if (fcpe) "fcpe" else "rmvpe"
        if (k == prefs.getString("ai_f0", "rmvpe")) return
        prefs.edit().putString("ai_f0", k).apply(); vcfgTouch()
        val v = aiTuneVoc()
        com.taocrypt.micmask.inject.MicInjector.tuneVoc = v
        clipEngine?.setVocoder(v)
        L.i("AI pitch algorithm → $k${if (fcpe && !FcpeStore.ready(ctx)) " (model not downloaded, still using RMVPE)" else ""}")
        if (_state.value.liveOn && _state.value.liveMode == 0) Thread {
            val inj = com.taocrypt.micmask.inject.MicInjector
            if (fcpe) inj.sendLiveModels(ctx, ModelStore.liveNames(ctx))?.let { L.w("Failed to hand the FCPE model to the injection process: $it") }
            inj.pushTune()
        }.start()
    }
    /**
     * Download the FCPE model (about 15 MB, foreground service keeps it alive) from added model repos; [onDone] reports success on the main thread.
     * Use the already-fetched repo list; if it lacks FCPE, fetch again (the list may predate a repo update); if the repo has none, show a "FCPE model still missing" prompt and keep using RMVPE.
     */
    fun fcpeDownload(onDone: (Boolean) -> Unit) {
        if (fcpeJob?.isActive == true) return
        if (noRepoBlock("FCPE pitch model", topic = com.taocrypt.micmask.repo.DownloadNetHint.TOPIC_FCPE) { fcpeDownload(onDone) }) { onDone(false); return }
        fcpeJob = viewModelScope.launch(Dispatchers.IO) {
            com.taocrypt.micmask.repo.DownloadService.start(ctx, tr("FCPE pitch model"), com.taocrypt.micmask.repo.DownloadNetHint.TOPIC_FCPE)
            val ok = try {
                fcpeProgress.value = tr("Preparing download…")
                val urls = _state.value.repos.filter { it.on }.map { it.url }
                val man = when {
                    urls.isEmpty() -> null
                    repoManifest?.pitch?.any { it.name == FcpeStore.FILE } == true -> repoManifest
                    else -> com.taocrypt.micmask.repo.ModelRepo.fetchAll(urls).also { m ->
                        if (m.errors.isEmpty()) repoManifest = m
                        if (m.pitch.none { it.name == FcpeStore.FILE } && m.errors.isNotEmpty())
                            throw java.io.IOException(tr("Some repositories failed: ") + m.errors.joinToString("；"))
                    }
                }
                FcpeStore.download(ctx, man) { p ->
                    fcpeProgress.value = tr("Downloading {0}%", (p * 100).toInt()); com.taocrypt.micmask.repo.DownloadService.progress(ctx, p, FcpeStore.FILE)
                }
                L.i("FCPE pitch model downloaded"); fcpeProgress.value = null; true
            } catch (t: FcpeStore.Missing) {
                L.w("FCPE pitch model: ${t.message}, still using RMVPE")
                fcpeProgress.value = null; fcpeMiss.value = t.noRepo; false
            } catch (t: Throwable) {
                L.e("FCPE pitch model download failed", t)
                fcpeProgress.value = tr("Download failed: {0}", t.message ?: t.javaClass.simpleName) + dlNetNote(t); false
            } finally { com.taocrypt.micmask.repo.DownloadService.stop(ctx) }
            withContext(Dispatchers.Main) { onDone(ok) }
        }
    }
    fun fcpeDelete() {
        if (aiF0Fcpe()) setAiF0(false)
        FcpeStore.delete(ctx); fcpeProgress.value = null
        L.i("FCPE pitch model deleted")
    }
    // ---- Silence-segment protection (realtime, 2.1.1-alpha.27): pref ai_protect, 0..0.5, 0.5 = off; stored separately from file conversion's protect
    fun aiProtect(): Float = prefs.getFloat("ai_protect", 0.33f).coerceIn(0f, 0.5f)
    /** No model reload: update the field while dragging, commitAiTune pushes to the running engine on release */
    fun setAiProtect(v: Float) {
        val n = v.coerceIn(0f, 0.5f)
        prefs.edit().putFloat("ai_protect", n).apply(); vcfgTouch()
        com.taocrypt.micmask.inject.MicInjector.tuneProtect = n
        clipEngine?.protect = n
    }
    /** Change vocoder: push to the injection process while running (reloads the synthesizer, ~1-3 s pause; first NEON use also splits the model) */
    fun setAiVocoder(v: Int) {
        val k = when (v) { 1 -> "ort"; 2 -> "neon16"; 3 -> "npu"; else -> "auto" }
        if (k == prefs.getString("ai_vocoder", "auto")) return
        prefs.edit().putString("ai_vocoder", k).apply()
        com.taocrypt.micmask.inject.MicInjector.tuneVoc = aiTuneVoc()
        L.i("AI vocoder → $k")
    }
    // ---- Snapdragon NPU components (QNN, downloaded on demand from the official Maven repo)
    /** null = this device is not a known Snapdragon; otherwise the HTP architecture */
    fun npuArch(): String? = QnnPack.deviceArch()
    /** MediaTek NPU vocoder (LiteRT, testing): no component download needed, shown on MediaTek + Android 12 or later */
    fun mtkNpu(): Boolean = runCatching { com.taocrypt.micmask.MtkVocoder.supported }.getOrDefault(false)
    /** In system-permission mode the injection service runs in the app process, so the app-internal fallback directory counts (the Shizuku / ROOT shell process cannot read it) */
    private fun npuDirs(arch: String) = QnnPack.appDirs(ctx, arch, allowInternal = com.taocrypt.micmask.inject.MicInjector.privMode)
    /** Check fresh every time (the UI returns to "not downloaded" after external/cleaner software deletes the external / fallback directory) */
    fun npuInstalled(): Boolean = npuArch()?.let { QnnPack.installedDir(npuDirs(it), it) != null } ?: false
    val npuProgress = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    @Volatile private var npuJob: kotlinx.coroutines.Job? = null
    fun npuDownload(onDone: (Boolean) -> Unit) {
        val arch = npuArch() ?: return onDone(false)
        if (npuJob?.isActive == true) return
        npuJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val primary = QnnPack.appDir(ctx, arch)
            val fallback = if (com.taocrypt.micmask.inject.MicInjector.privMode) QnnPack.fallbackDir(ctx.filesDir, arch) else null
            val ok = runCatching {
                val dir = QnnPack.download(primary, arch, fallback = fallback, recreate = { ctx.getExternalFilesDir(null) }, storageState = { android.os.Environment.getExternalStorageState() }) { p ->
                    npuProgress.value = tr("Downloading {0}% ({1} / {2} MB, {3})", (p.done * 100 / maxOf(1, p.total)).toInt(), p.done shr 20, p.total shr 20, p.mirror)
                }
                // Directory deleted externally after download finished (cleaner software, etc.): not a success
                if (!QnnPack.installed(dir, arch)) throw QnnPack.DirUnavailable(dir, gone = true)
            }.onFailure {
                L.e("NPU component download failed", it)
                npuProgress.value = if (it is QnnPack.DirUnavailable) npuDirMsg(it) else tr("Download failed: {0}", it.message ?: it.javaClass.simpleName) + dlNetNote(it)
            }.isSuccess
            if (ok) { npuProgress.value = null; L.i("NPU component downloaded ($arch)") }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { onDone(ok) }
        }
    }
    private fun npuDirMsg(e: QnnPack.DirUnavailable) =
        if (e.gone) tr("The NPU component folder was deleted during download: {0} (possibly by a cleaner app). Please download again.", e.dir.path)
        else tr("Can't create the NPU component folder: {0} (it may have been removed by a cleaner app, or permission is denied). Please restart the app and try again.", e.dir.path) +
            (e.why?.let { "\n" + tr("System reason: {0}", it) } ?: "") +
            (if (!com.taocrypt.micmask.inject.MicInjector.privMode) "\n" + tr("The injector process can only read the external Android/data folder, so the components can't be stored inside the app instead; please restart the phone and download again") else "")
    fun npuCancel() { QnnPack.cancel = true }
    fun npuBusy(): Boolean = npuJob?.isActive == true
    /** Delete NPU components: if a download is still running, cancel it and wait for it to finish before deleting (otherwise the download thread writes into the just-deleted directory and reports ENOENT) */
    fun npuDelete() {
        val arch = npuArch() ?: return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val j = npuJob
            if (j?.isActive == true) {
                L.i("NPU component: canceling the in-progress download before deleting")
                QnnPack.cancel = true
                j.join()
            }
            val dirs = QnnPack.appDirs(ctx, arch, allowInternal = true)   // Delete both places (the fallback directory may have been installed under an earlier system-permission mode)
            val ok = QnnPack.deleteAll(dirs)
            L.i("NPU component: deleted ${dirs.joinToString { it.path }} (success=$ok)")
            npuProgress.value = null
        }
    }

    /** Whether this CPU supports the NEON fp16 vocoder (ARMv8.2 asimdhp) */
    fun neonVocoderSupported(): Boolean = NeonVocoder.fp16Supported()
    fun aiIndex(): Float = prefs.getFloat("ai_index", 0.3f)
    /** Retrieval ratio: no model reload; pushed to the running engine on release */
    fun setAiIndex(v: Float) {
        prefs.edit().putFloat("ai_index", v).apply(); vcfgTouch()
        com.taocrypt.micmask.inject.MicInjector.tuneIdx = v
        clipEngine?.indexRate = v
    }
    /** Cap on retained retrieval entries when importing .index: 10k (default) / 30k / all (Int.MAX_VALUE, auto-limited by memory); only affects later imports */
    fun indexCap(): Int = IndexConvert.cap(ctx)
    fun setIndexCap(v: Int) {
        val n = if (v in IndexConvert.CAPS) v else IndexConvert.CAP_DEFAULT
        prefs.edit().putInt(IndexConvert.CAP_KEY, n).apply()
        L.i("Search result cap → ${if (n == Int.MAX_VALUE) "all (up to about ${IndexConvert.maxKeepV2()} v2 entries on this device)" else "$n"}, takes effect after re-importing the .index")
    }
    fun indexCapMaxV2(): Int = IndexConvert.maxKeepV2()
    /** The current voice/timbre is a MeanVC2 voiceprint voice/timbre (P3: the UI hides RVC-only items based on this) */
    fun liveVoiceMv2(): Boolean = ModelStore.currentVoice(ctx)?.let { ModelStore.isMv2(ctx, it) } == true
    fun voiceHasIndex(): Boolean = ModelStore.currentVoice(ctx)?.let { ModelStore.hasIndex(ctx, it) } == true
    /** AI realtime advanced parameters; pushed to the injection process while running (tier/thread changes reload the model, ~1-3 s pause) */
    fun setAiTune(tier: Int = _state.value.aiTier, gate: Float = _state.value.aiGate, feat: Int = _state.value.aiFeatTh, syn: Int = _state.value.aiSynTh) {
        val st = _state.value
        if (tier == st.aiTier && gate == st.aiGate && feat == st.aiFeatTh && syn == st.aiSynTh) return
        _state.value = st.copy(aiTier = tier, aiGate = gate, aiFeatTh = feat, aiSynTh = syn)
        prefs.edit().putInt("ai_tier", tier).putFloat("ai_gate", gate).putInt("ai_feat_th", feat).putInt("ai_syn_th", syn).apply()
        syncTune()
        L.i("AI advanced parameters: tier=$tier threshold=${gate}dB threads=$feat/$syn")
    }
    /** Pushed to the running engine after slider release / option tap */
    /** round7 R1: 800 ms debounce. Rapid tier taps / rapid thread-slider drags push only the last one, avoiding continuous model reloads in the injection process within 1-2 s */
    @Volatile private var tuneJob: kotlinx.coroutines.Job? = null
    fun commitAiTune() {
        if (!(_state.value.liveOn && _state.value.liveMode == 0)) return
        tuneJob?.cancel()
        tuneJob = viewModelScope.launch {
            kotlinx.coroutines.delay(800)
            if (_state.value.liveOn && _state.value.liveMode == 0) Thread { com.taocrypt.micmask.inject.MicInjector.pushTune() }.start()
        }
    }
    /** Software echo cancellation (WebRTC AEC3) 0=off 1=on; off by default. Changes during conversion are pushed to shell immediately (effective for AI / normal conversion) */
    /** Auto-retake during calls (on by default): if the target app's recording is not seen promptly after entering a call, withdraw injection to let it open the mic first, then take over */
    fun callRecycle(): Boolean = prefs.getBoolean("call_recycle", true)
    fun setCallRecycle(on: Boolean) {
        prefs.edit().putBoolean("call_recycle", on).apply()
        com.taocrypt.micmask.inject.MicInjector.tuneCallRecycle = on
        L.i("UI call takeover → ${if (on) "on" else "off"}")
        if (_state.value.liveOn) Thread { com.taocrypt.micmask.inject.MicInjector.pushTune() }.start()
    }
    fun aecMode(): Int = prefs.getInt("aec_mode", 0)
    fun setAecMode(v: Int) {
        val n = v.coerceIn(0, 1)
        prefs.edit().putInt("aec_mode", n).apply()
        com.taocrypt.micmask.inject.MicInjector.tuneAec = n
        L.i("UI software echo cancellation → ${if (n != 0) "on" else "off"}")
        if (_state.value.liveOn && _state.value.liveMode == 0) commitAiTune()
        else if (_state.value.liveOn) Thread { com.taocrypt.micmask.inject.MicInjector.pushTune() }.start()
    }
    /** Input microphone 0=auto 1=body mic 2=headset mic 3=Bluetooth headset (phone15); changes during conversion are pushed to shell immediately (effective at the next 1 s reselection) */
    fun aiMic(): Int = prefs.getInt("ai_mic", 0).coerceIn(0, 3)
    fun setAiMic(v: Int) {
        val n = v.coerceIn(0, 3)
        prefs.edit().putInt("ai_mic", n).apply()
        com.taocrypt.micmask.inject.MicInjector.tuneMic = n
        L.i("Input microphone → ${listOf("auto", "body mic", "headset mic", "Bluetooth headset")[n]}" + if (n == 3) " (connected Bluetooth headset mic: ${btInputNames().ifEmpty { "none" }})" else "")
        // round7 N9: also send while the injection process runs only for audio relay (receiving injection / sending sample fetch); audio-relay sending recorded by the app itself takes effect next mic-open
        if (_state.value.liveOn) Thread { com.taocrypt.micmask.inject.MicInjector.pushTune() }.start()
        else Thread { com.taocrypt.micmask.inject.MicInjector.pushTuneIfAlive() }.start()
    }
    /**
     * 2.1.4-alpha.2: on-demand occupation (open the Bluetooth call path only while the target app records, release 3 s after recording stops, body mic covers the start of mic-open). Off by default:
     * press-and-talk must rebuild the path each time, the first 0.5-1.5 s is body-mic audio, and some headsets play a tone / briefly drop media audio when switching
     */
    fun btLazy(): Boolean = prefs.getBoolean("bt_lazy", false)
    fun setBtLazy(v: Boolean) {
        prefs.edit().putBoolean("bt_lazy", v).apply()
        com.taocrypt.micmask.inject.MicInjector.tuneBtLazy = v
        L.i("On-demand occupation → ${if (v) "on" else "off"}")
        if (_state.value.liveOn) Thread { com.taocrypt.micmask.inject.MicInjector.pushTune() }.start()
        else Thread { com.taocrypt.micmask.inject.MicInjector.pushTuneIfAlive() }.start()
    }
    /** 2.1.4-alpha.2 B1: whether the one-time explainer for choosing "Bluetooth headset" (call mode -> video/music become mono) has been seen */
    fun btMicHintSeen(): Boolean = prefs.getBoolean("bt_mic_hint_seen", false)
    fun setBtMicHintSeen() { prefs.edit().putBoolean("bt_mic_hint_seen", true).apply() }
    /** Bluetooth headset inputs currently visible (SCO / LE Audio), for the Settings page hint */
    fun btInputNames(): String = runCatching {
        val am = ctx.getSystemService(android.media.AudioManager::class.java)
        am.getDevices(android.media.AudioManager.GET_DEVICES_INPUTS).filter { it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == 26 }
            .joinToString("、") { it.productName.toString().ifBlank { if (it.type == 26) "LE Audio" else "SCO" } }
    }.getOrDefault("")
    fun btConnectGranted(): Boolean = android.os.Build.VERSION.SDK_INT < 31 ||
        ctx.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == android.content.pm.PackageManager.PERMISSION_GRANTED
    fun aiPin(): Boolean = prefs.getBoolean("ai_pin", true)
    // ---- alpha.31 scheduling diagnostics (AI -> Advanced -> Experimental): defaults follow the "actually effective scheduling method" (auto = MediaTek PR #3, others release 27) ----
    /** Scheduling method 0 auto / 1 release-27 scheduling / 2 PR #3 scheduling ([com.taocrypt.micmask.RvcSched]) */
    fun aiSchedMode(): Int = prefs.getInt("ai_sched", com.taocrypt.micmask.RvcSched.AUTO).coerceIn(0, 2)
    /** Actually effective: true = PR #3 scheduling */
    fun aiSchedPr3(): Boolean = com.taocrypt.micmask.RvcSched.usePr3(aiSchedMode(), CpuPin.mediaTek)
    /** Write the scheduling-diagnostic items into the injection parameters (when the scheduling method changes, the ADPF default following it must also be recomputed) */
    private fun syncSched() {
        val inj = com.taocrypt.micmask.inject.MicInjector
        inj.tuneSched = com.taocrypt.micmask.RvcSched.pack(aiSchedMode(), aiBacklog(), aiNpuGrey())
        inj.tuneAdpf = aiAdpfTight()
    }
    fun setAiSchedMode(m: Int) {
        if (m == aiSchedMode()) return
        prefs.edit().apply { if (m == com.taocrypt.micmask.RvcSched.AUTO) remove("ai_sched") else putInt("ai_sched", m) }.apply()
        syncSched(); L.i("Scheduling mode → ${com.taocrypt.micmask.RvcSched.label(m)} (actual ${com.taocrypt.micmask.RvcSched.pathLabel(aiSchedPr3())})")
        commitAiTune()
    }
    /** Input backlog handling 0 off / 1 1.5 blocks / 2 3 blocks (silence first); unset follows the scheduling-path default (PR #3 -> 3 blocks, release 27 -> off) */
    fun aiBacklog(): Int = prefs.getInt("ai_backlog", -1).takeIf { com.taocrypt.micmask.RvcBacklog.valid(it) }
        ?: com.taocrypt.micmask.RvcSched.defaultBacklog(aiSchedPr3())
    fun setAiBacklog(m: Int) {
        if (m == aiBacklog() && prefs.contains("ai_backlog")) return
        prefs.edit().apply { if (m == com.taocrypt.micmask.RvcSched.defaultBacklog(aiSchedPr3())) remove("ai_backlog") else putInt("ai_backlog", m) }.apply()
        syncSched(); L.i("Input backlog handling → ${com.taocrypt.micmask.RvcBacklog.label(m)}")
        commitAiTune()
    }
    /** NPU overload falls back to NEON (rt-overload gray zone): unset follows the scheduling-path default (PR #3 on, release 27 off) */
    fun aiNpuGrey(): Boolean = if (prefs.contains("ai_npu_grey_neon")) prefs.getBoolean("ai_npu_grey_neon", true)
        else com.taocrypt.micmask.RvcSched.defaultNpuGrey(aiSchedPr3())
    fun setAiNpuGrey(on: Boolean) {
        prefs.edit().apply { if (on == com.taocrypt.micmask.RvcSched.defaultNpuGrey(aiSchedPr3())) remove("ai_npu_grey_neon") else putBoolean("ai_npu_grey_neon", on) }.apply()
        syncSched(); L.i("NPU overload fallback to NEON → $on")
        commitAiTune()
    }
    /** Whether the scheduling items under Experimental deviate from defaults ("customized" marker): scheduling method non-auto, or backlog / ADPF / NPU fallback stored differently from the default, or big-core pinning turned off */
    fun aiSchedCustom(): Boolean = aiSchedMode() != com.taocrypt.micmask.RvcSched.AUTO ||
        (prefs.contains("ai_backlog") && aiBacklog() != com.taocrypt.micmask.RvcSched.defaultBacklog(aiSchedPr3())) ||
        (prefs.contains("ai_adpf_tight") && aiAdpfTight() != com.taocrypt.micmask.RvcSched.defaultAdpfTight(aiSchedPr3())) ||
        (prefs.contains("ai_npu_grey_neon") && aiNpuGrey() != com.taocrypt.micmask.RvcSched.defaultNpuGrey(aiSchedPr3())) ||
        !aiPin()
    /** ADPF target tightening (rt-overload): on = block length x 60%, off = whole block (alpha.27 behavior); unset follows the scheduling-path default (alpha.31: PR #3 on, release 27 off). Effective immediately, does not affect the benchmark configuration */
    fun aiAdpfTight(): Boolean = if (prefs.contains("ai_adpf_tight")) prefs.getBoolean("ai_adpf_tight", true)
        else com.taocrypt.micmask.RvcSched.defaultAdpfTight(aiSchedPr3())
    fun setAiAdpfTight(on: Boolean) {
        if (on == aiAdpfTight() && prefs.contains("ai_adpf_tight")) return
        prefs.edit().apply { if (on == com.taocrypt.micmask.RvcSched.defaultAdpfTight(aiSchedPr3())) remove("ai_adpf_tight") else putBoolean("ai_adpf_tight", on) }.apply()
        com.taocrypt.micmask.inject.MicInjector.tuneAdpf = on
        L.i("ADPF target tightening → $on")
        commitAiTune()
    }
    fun setAiPin(on: Boolean) {
        if (on == aiPin()) return
        prefs.edit().putBoolean("ai_pin", on).apply()
        com.taocrypt.micmask.inject.MicInjector.tunePin = on
        L.i("Allow core-assignment comparison during benchmarking → $on")
        commitAiTune()
    }
    /** Self-increments after "restore defaults" on the advanced page; the UI refreshes local switch state from it */
    val aiResetGen = androidx.compose.runtime.mutableIntStateOf(0)
    /**
     * Advanced page "restore defaults" (called after confirmation in the confirmation dialog). Global items restore as usual; the current voice/timbre's voice parameters (formant + algorithm, retrieval, protection, loudness, phase locking, pitch algorithm)
     * go back to factory values and are stored back to the current voice/timbre; other voices' separate configurations are untouched; pitch ai_semis and gain ai_gain are untouched.
     * [clearAllVoices] = also clear every voice/timbre's separate configuration; the current voice/timbre immediately rebuilds its configuration from the restored defaults ("configured" keeps only the current voice/timbre), other voices rebuild on their next switch following "inherit"
     */
    fun resetAiTune(clearAllVoices: Boolean = false) {
        // Global items
        setAiTune(0, LiveRvc.GATE_DB, 3, 4); setAiVocoder(0); setAiHubNpu(false); setAiFusedNeon(false)
        // alpha.31: scheduling-diagnostic items back to "auto + platform defaults" (keys cleared, defaults follow the scheduling path)
        prefs.edit().remove("ai_sched").remove("ai_backlog").remove("ai_adpf_tight").remove("ai_npu_grey_neon").apply()
        syncSched()
        // First-sentence buffer guard (PR #9, experimental): clearing the key = off
        prefs.edit().remove("ai_first_speech_guard").apply(); com.taocrypt.micmask.inject.MicInjector.tuneFirstSpeechGuard = false
        setAiPin(true); setAiMic(0); setIndexCap(IndexConvert.CAP_DEFAULT)
        prefs.edit().putBoolean("ai_dn_in", false).putBoolean("ai_dn_out", false).apply()
        com.taocrypt.micmask.inject.MicInjector.tuneDnIn = false; com.taocrypt.micmask.inject.MicInjector.tuneDnOut = false
        // Current voice/timbre's voice parameters (pure logic in VoiceCfg.resetStore)
        val voice = ModelStore.currentVoice(ctx)
        // Master switch off: restore only this one global set of voice parameters; per-voice configurations are neither read nor written (not cleared, not stored back)
        val on = vcfgEnabled()
        val (store, t) = VoiceCfg.resetIf(on, if (on) vcfgAll() else emptyMap(), voice, vcfgCurrent(), clearAllVoices && on)
        if (on) vcfgSaveAll(store)
        vcfgApply(t)
        L.i(if (on) "UI restore defaults: global advanced parameters + current voice \"${voice ?: "none"}\" voice parameters (${t.logLine()})${if (clearAllVoices) "; cleared the per-voice configs of all voices, the current voice is rebuilt from defaults" else "; other voices untouched"}"
            else "UI restore defaults: global advanced parameters + voice parameters (${t.logLine()}); per-voice configs off, all voices share them, existing per-voice configs kept")
        commitAiTune(); aiResetGen.intValue++
    }

    // ---------------------------------------------------------------- Per-voice/timbre configuration (VoiceCfg)
    /** Current global ai_* values (belonging to the vcfg_active voice/timbre) */
    fun vcfgCurrent(): VoiceTune = VoiceTune(
        semis = prefs.getFloat("ai_semis", 0f), formant = aiFormant(), formantAlgo = aiFormantAlgo(), index = aiIndex(), protect = aiProtect(),
        rms = aiRms(), gain = prefs.getFloat("ai_gain", 0f), f0 = if (aiF0Fcpe()) "fcpe" else "rmvpe", phaseLock = aiPhaseLock()).sane()
    fun vcfgGet(v: String): VoiceTune? = VoiceCfg.decode(prefs.getString(VoiceCfg.key(v), null))
    fun vcfgHas(v: String): Boolean = prefs.contains(VoiceCfg.key(v))
    /** Master switch for per-voice/timbre configuration (off by default, also off for upgraded users) */
    fun vcfgEnabled(): Boolean = prefs.getBoolean(VoiceCfg.KEY_ENABLED, VoiceCfg.ENABLED_DEFAULT)
    /**
     * Toggle the master switch, effective immediately. On: load the current voice/timbre's configuration if present (pushed to the running engine), otherwise take the current global values as its configuration and store them;
     * off: globals keep the values at this moment (i.e. the current voice/timbre's settings before turning off), afterwards all voices/timbres share them; stored per-voice configurations are kept
     */
    fun setVoiceCfgEnabled(on: Boolean) {
        if (on == vcfgEnabled()) return
        if (voiceSwitching) { toast(tr("Switching voices, try again in a moment")); return }
        if (on) {
            val voice = ModelStore.currentVoice(ctx)
            val e = VoiceCfg.enable(vcfgAll(), voice, vcfgCurrent())
            val ed = prefs.edit().putBoolean(VoiceCfg.KEY_ENABLED, true)
            if (e.active != null) ed.putString(VoiceCfg.KEY_ACTIVE, e.active) else ed.remove(VoiceCfg.KEY_ACTIVE)
            if (voice != null && !e.loaded) ed.putString(VoiceCfg.key(voice), VoiceCfg.encode(vcfgCurrent()))
            ed.apply()
            e.apply?.let { vcfgApply(it); vcfgPushLive(); commitAiTune() }
            L.i("Voice config: master switch → on, current voice ${voice ?: "none"}${if (e.loaded) " loading this voice's saved config" else " no config yet, using the current settings and saving them as its config"}: ${vcfgCurrent().logLine()}")
            _state.value = _state.value.copy(voiceCfgOn = true,
                toast = if (e.loaded) tr("Per-voice settings on; loaded this voice's saved settings") else tr("Per-voice settings on; this voice now keeps the current settings as its own"))
        } else {
            prefs.edit().putBoolean(VoiceCfg.KEY_ENABLED, false).apply()
            L.i("Voice config: master switch → off, all voices share this current settings (values of the previous current voice ${prefs.getString(VoiceCfg.KEY_ACTIVE, null) ?: "none"} before turning it off): ${vcfgCurrent().logLine()}; saved per-voice configs kept")
            _state.value = _state.value.copy(voiceCfgOn = false, toast = tr("Per-voice settings off; all voices now share the current settings"))
        }
        vcfgRefreshTags()
    }
    private fun vcfgAll(): Map<String, VoiceTune> = prefs.all.keys.mapNotNull { k -> VoiceCfg.voiceOfKey(k)?.let { v -> vcfgGet(v)?.let { v to it } } }.toMap()
    /** Replace all voice/timbre configurations wholesale from [store] (delete extras, fill missing), and refresh the "configured" labels */
    private fun vcfgSaveAll(store: Map<String, VoiceTune>) {
        val e = prefs.edit()
        prefs.all.keys.filter { k -> VoiceCfg.voiceOfKey(k)?.let { it !in store } == true }.forEach { e.remove(it) }
        for ((v, t) in store) e.putString(VoiceCfg.key(v), VoiceCfg.encode(t))
        e.apply()
        vcfgRefreshTags(store.keys)
    }
    private fun vcfgRefreshTags(keys: Set<String>? = null) {
        val k: Set<String> = if (!vcfgEnabled()) emptySet<String>() else keys ?: prefs.all.keys.mapNotNull { VoiceCfg.voiceOfKey(it) }.toSet()
        if (k != _state.value.voiceCfgs) _state.value = _state.value.copy(voiceCfgs = k)
    }
    /** A voice/timbre parameter changed: sync-update it when the current voice/timbre already has separate configuration (after "clear all voices' separate configurations" the current voice/timbre is rebuilt immediately and still written normally) */
    private fun vcfgTouch() {
        // Master switch off: do not write per-voice configurations (VoiceCfg.touchTarget)
        val v = VoiceCfg.touchTarget(vcfgEnabled(), prefs.getString(VoiceCfg.KEY_ACTIVE, null)) { vcfgHas(it) } ?: return
        prefs.edit().putString(VoiceCfg.key(v), VoiceCfg.encode(vcfgCurrent())).apply()
    }
    /** Write [t] back to global ai_* and apply it to the app-process engine and the injection process's pending parameters (does not push to running shell; see callers) */
    private fun vcfgApply(t: VoiceTune) {
        val x = t.sane()
        prefs.edit().putFloat("ai_semis", x.semis).putFloat("ai_formant", x.formant).putInt("ai_formant_algo", x.formantAlgo)
            .putFloat("ai_index", x.index).putFloat("ai_protect", x.protect).putFloat("ai_rms", x.rms).putFloat("ai_gain", x.gain)
            .putString("ai_f0", x.f0).putBoolean("ai_phase_lock", x.phaseLock).apply()
        val inj = com.taocrypt.micmask.inject.MicInjector
        inj.tuneFormant = x.formant; inj.tuneFormantAlgo = x.formantAlgo; inj.tuneIdx = x.index; inj.tuneProtect = x.protect
        inj.tuneRms = x.rms; inj.tunePl = x.phaseLock; inj.tuneVoc = aiTuneVoc()
        clipEngine?.let { it.formant = x.formant; it.formantAlgo = x.formantAlgo; it.indexRate = x.index; it.protect = x.protect; it.rmsFollow = x.rms; it.setVocoder(aiTuneVoc()) }   // Phase locking is compared and rebuilt when the record-and-convert engine is fetched
        val st = _state.value
        _state.value = st.copy(aiSemis = x.semis, aiGain = x.gain, liveSemis = if (st.liveMode == 0) x.semis else st.liveSemis)
        aiResetGen.intValue++
    }
    /** While running (AI conversion), push the just-written-back voice/timbre parameters to shell: pitch and gain immediate; the rest via TX_LIVE_TUNE (a phase-lock change reloads the synthesizer) */
    private fun vcfgPushLive() {
        val st = _state.value
        if (!(st.liveOn && st.liveMode == 0)) return
        val inj = com.taocrypt.micmask.inject.MicInjector
        Thread {
            runCatching {
                inj.setLiveSemis(st.aiSemis); sendFx(st)
                if (aiF0Fcpe() && FcpeStore.ready(ctx)) inj.sendLiveModels(ctx, ModelStore.liveNames(ctx))?.let { L.w("Voice config: failed to hand the FCPE model to the injection process: $it") }
                inj.pushTune()
            }.onFailure { L.w("Voice config: failed to push to the injection process ${it.message}") }
        }.start()
    }
    /**
     * At startup / when the voice list changes, reconcile: which voice/timbre the global values belong to (vcfg_active).
     * First launch after upgrade (no vcfg_active): the current voice/timbre builds its configuration from the current global values; other voices/timbres are not pre-built.
     * The current voice/timbre changed without going through setLiveVoice (e.g. deleted, fell back to another voice/timbre): handled silently by the switch rules (no prompt, log only).
     */
    private fun vcfgEnsure() {
        if (!vcfgEnabled()) { vcfgRefreshTags(); return }   // Master switch off: neither read nor write per-voice configurations
        val cur = ModelStore.currentVoice(ctx) ?: return
        val active = prefs.getString(VoiceCfg.KEY_ACTIVE, null)
        if (active == null) {
            if (!vcfgHas(cur)) prefs.edit().putString(VoiceCfg.key(cur), VoiceCfg.encode(vcfgCurrent())).apply()
            prefs.edit().putString(VoiceCfg.KEY_ACTIVE, cur).apply()
            L.i("Voice config: first enable, the current voice $cur gets its own config from the current settings (${vcfgCurrent().logLine()})")
            vcfgRefreshTags(); return
        }
        if (active == cur) { vcfgRefreshTags(); return }
        val from = active.takeIf { it in ModelStore.voices(ctx) }
        val r = VoiceCfg.switch(vcfgAll(), from, vcfgCurrent(), cur)
        vcfgSaveAll(r.store); vcfgApply(r.apply)
        prefs.edit().putString(VoiceCfg.KEY_ACTIVE, cur).apply()
        L.i("Voice config: current voice ${active} → $cur (${if (from == null) "the old voice no longer exists" else "not via switching"})${if (r.loaded) " loading this voice's config" else " no own config, keeping the previous voice's"}: ${r.apply.logLine()}")
        vcfgPushLive(); commitAiTune()
    }
    /**
     * On voice/timbre switch: store back the old voice/timbre, load / inherit the new one; returns whether the new voice/timbre's own configuration was loaded. Callers push to the running engine and show a toast.
     * Returns null with the master switch off: global values untouched, per-voice configurations neither read nor written (no prompt)
     */
    private fun vcfgSwitch(from: String, to: String, hot: Boolean): Boolean? {
        if (!vcfgEnabled()) return null
        val active = prefs.getString(VoiceCfg.KEY_ACTIVE, null) ?: from.takeIf { it.isNotBlank() }
        val r = VoiceCfg.switch(vcfgAll(), active?.takeIf { it in ModelStore.voices(ctx) }, vcfgCurrent(), to)
        vcfgSaveAll(r.store); vcfgApply(r.apply)
        prefs.edit().putString(VoiceCfg.KEY_ACTIVE, to).apply()
        L.i("Voice config: $active → $to ${if (r.loaded) " loading this voice's config" else " no own config, keeping the previous voice's"}${if (hot) " (during voice change, pushed to the engine once the new synthesizer is ready)" else ""}: ${r.apply.logLine()}")
        return r.loaded
    }
    private fun vcfgToast(loaded: Boolean) = if (loaded) tr("Loaded this voice's own settings") else tr("This voice has no settings of its own yet; kept the previous voice's settings")
    /** Export: the current voice/timbre stores the global values back first, then fetches */
    private fun vcfgForExport(v: String): VoiceTune? {
        if (!vcfgEnabled()) return null   // Master switch off: do not attach (same as VoiceCfg.exportCfg)
        if (!vcfgHas(v)) return null
        return if (v == prefs.getString(VoiceCfg.KEY_ACTIVE, null)) vcfgCurrent() else vcfgGet(v)
    }
    /** Import complete: configuration carried by the export pack -> store it if absent locally; if present locally and different -> dialog asking "overwrite / keep local" */
    private fun vcfgImportDone() {
        val have = ModelStore.voices(ctx).toSet()
        val ask = ArrayList<String>()
        val on = vcfgEnabled()
        for ((vid, t) in importCfgs) {
            if (vid !in have) continue
            // With the master switch off the global values belong to no voice/timbre; local configuration only looks at stored ones
            val local = if (on && vid == prefs.getString(VoiceCfg.KEY_ACTIVE, null) && vcfgHas(vid)) vcfgCurrent() else vcfgGet(vid)
            when (VoiceCfg.importAction(local, t, on)) {
                VoiceCfg.Import.SAVE -> { vcfgImportSet(vid, t); L.i("Import: voice $vid came with its own config, saved${if (on) "" else " (per-voice configs off, not applied)"} (${t.logLine()})") }
                VoiceCfg.Import.SAME -> L.i("Import: voice $vid's config is the same as this device's")
                VoiceCfg.Import.ASK -> { importCfgPending[vid] = t; ask += vid }
                VoiceCfg.Import.KEEP -> L.i("Import: voice $vid's config differs from the one saved on this device, per-voice configs off, keeping this device's (not applied)")
            }
        }
        importCfgs.clear()
        if (ask.isNotEmpty()) _state.value = _state.value.copy(vcfgImportAsk = (_state.value.vcfgImportAsk + ask).distinct())
        vcfgRefreshTags()
    }
    private fun vcfgImportSet(vid: String, t: VoiceTune) {
        prefs.edit().putString(VoiceCfg.key(vid), VoiceCfg.encode(t.sane())).apply()
        // The imported voice/timbre is the one in use: also swap the global values to the imported configuration and push to the running engine
        // Master switch off: store only, do not apply
        if (VoiceCfg.importApplies(vcfgEnabled(), vid, prefs.getString(VoiceCfg.KEY_ACTIVE, null))) { vcfgApply(t); vcfgPushLive(); commitAiTune() }
    }
    /** Import-configuration conflict dialog: [overwrite] = overwrite local config with the import pack's config */
    fun vcfgImportAnswer(vid: String, overwrite: Boolean) {
        val t = importCfgPending.remove(vid)
        _state.value = _state.value.copy(vcfgImportAsk = _state.value.vcfgImportAsk - vid)
        if (t != null && overwrite) { vcfgImportSet(vid, t); toast(tr("Replaced the settings of \"{0}\" with the imported ones", voiceLabel(vid))) }
        L.i("Import: voice $vid's config ${if (overwrite) "overwritten by the import package" else "kept from this device"}")
        vcfgRefreshTags()
    }
    /** Start/stop by mode; switching to another mode while running stops first, then restarts in the new mode */
    fun startMode(mode: Int) {
        if (com.taocrypt.micmask.link.LinkHub.rxInjecting && !_state.value.liveOn) { _state.value = _state.value.copy(toast = tr("Link is injecting received audio; turn off Receive on the Link page first")); return }
        if (mode == 2 && !com.taocrypt.micmask.inject.MicInjector.liveOn && speakerMode()) { _state.value = _state.value.copy(toast = tr("Virtual Sound Card is unavailable in speaker mode (requires Shizuku)")); return }
        val st = _state.value
        if (st.liveOn) {
            if (st.liveMode == mode) { toggleLive(); return }
            val needRestart = (mode == 0) != (st.liveMode == 0)
            selectMode(mode)
            // after-211: previously waited a fixed 900 ms then toggleLive; if injection had not fully stopped, the second toggleLive took the "stop" branch again -> conversion got turned off. Now wait until it truly stops (at most 3 s)
            if (needRestart) { toggleLive(); viewModelScope.launch {
                var w = 0
                while (com.taocrypt.micmask.inject.MicInjector.liveOn && w < 3000) { kotlinx.coroutines.delay(100); w += 100 }
                kotlinx.coroutines.delay(300)
                if (!_state.value.liveOn && !com.taocrypt.micmask.inject.MicInjector.liveOn) toggleLive()
                else L.w("UI mode switch: the injection process did not stop within ${w} ms, will not auto-restart") } }
            else { com.taocrypt.micmask.inject.MicInjector.setLiveSemis(_state.value.liveSemis); sendFx()
                com.taocrypt.micmask.inject.MicInjector.modeLabel = listOf(tr("AI Voice"), tr("Basic Voice"), tr("Virtual Sound Card")).getOrNull(_state.value.liveMode); LiveService.refresh(ctx) }
            return
        }
        // alpha.32: when this device's shell lacking audio-routing permission is remembered, repeatedly tapping Start in the same mode no longer logs "UI mode ->"; the log keeps only toggleLive's line
        if (st.liveMode == mode && (com.taocrypt.micmask.inject.MicInjector.shellRouteBlocked(ctx) || com.taocrypt.micmask.inject.MicInjector.shizukuCompatBlocked(ctx))) { toggleLive(); return }
        selectMode(mode); toggleLive()
    }
    /** Floating window (normal mode) only switches the mode used for record-and-convert; does not start */
    fun pickMode(mode: Int) { if (!_state.value.liveOn) selectMode(mode.coerceIn(0, 1)) }
    private fun selectMode(mode: Int) {
        val semis = when (mode) { 0 -> prefs.getFloat("ai_semis", 0f); 1 -> _state.value.pitchSemis; else -> 0f }
        _state.value = _state.value.copy(liveMode = mode, liveAi = mode == 0, liveSemis = semis)
        prefs.edit().putInt("live_mode", mode).apply()
        com.taocrypt.micmask.inject.MicInjector.modeLabel = listOf(tr("AI Voice"), tr("Basic Voice"), tr("Virtual Sound Card")).getOrNull(mode)
        L.i("UI mode → ${listOf("AI", "normal", "sound card")[mode]} semitones=$semis")
    }

    fun setVoiceTab(t: Int) { _state.value = _state.value.copy(voiceTab = t); prefs.edit().putInt("voice_tab", t).apply() }

    // ------------------------------------------------ Voice packs
    private var sfxJob: kotlinx.coroutines.Job? = null
    fun refreshSounds() {
        viewModelScope.launch {
            val l = kotlinx.coroutines.withContext(Dispatchers.IO) { SoundBoard.installBuiltins(ctx); SoundBoard.list(ctx) }
            _state.value = _state.value.copy(sounds = l)
        }
    }
    fun setSfxTab(t: Int) { _state.value = _state.value.copy(sfxTab = t, sfxSel = null); prefs.edit().putInt("sfx_tab", t).apply() }
    fun setGridLayout(v: Boolean) { _state.value = _state.value.copy(gridLayout = v); prefs.edit().putBoolean("grid_layout", v).apply() }
    /** fx=true imports an effect pack (only .mim3 recognized); false imports local audio */
    fun importSounds(uris: List<Uri>, fx: Boolean = false) {
        if (uris.isEmpty() || _state.value.sfxBusy.isNotEmpty()) return
        val ok0 = if (fx) uris.filter { SoundBoard.isMim3(ctx, it) } else uris
        val skipped = uris.size - ok0.size
        if (ok0.isEmpty()) { _state.value = _state.value.copy(toast = tr("Sound packs only support .mim3 files")); return }
        viewModelScope.launch {
            var ok = 0; var fail = ""
            ok0.forEachIndexed { i, u ->
                _state.value = _state.value.copy(sfxBusy = tr("Decoding {0}/{1}…", i + 1, ok0.size))
                kotlinx.coroutines.withContext(Dispatchers.IO) { runCatching { if (fx) SoundBoard.importMim3Uri(ctx, u).size else { SoundBoard.importUri(ctx, u, SoundBoard.PACK_LOCAL); 1 } } }
                    .onSuccess { ok += it }.onFailure { L.e("Asset import failed", it); fail = it.message ?: tr("Unknown error") }
            }
            _state.value = _state.value.copy(sfxBusy = "", sounds = SoundBoard.list(ctx),
                toast = tr("Imported {0}", ok) + (if (skipped > 0) tr(", skipped {0} non-.mim3", skipped) else "") + if (fail.isNotEmpty()) tr(", failed: {0}", fail) else "")
        }
    }
    /** In-page preview: via the speaker, not into the microphone; tap the same one again to stop */
    fun previewSound(id: String) {
        if (_state.value.sfxPreview == id) { stopPreview(); return }
        val s = _state.value.sounds.firstOrNull { it.id == id } ?: return
        stopVoicePreview()
        _state.value = _state.value.copy(sfxPreview = id)
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { SoundPreview.play(s.file, _state.value.sfxGain) { if (_state.value.sfxPreview == id) _state.value = _state.value.copy(sfxPreview = null) } }
                .onFailure { L.e("Preview failed", it); _state.value = _state.value.copy(sfxPreview = null, toast = tr("Preview failed")) }
        }
    }
    fun stopPreview() { SoundPreview.stop(); if (_state.value.sfxPreview != null) _state.value = _state.value.copy(sfxPreview = null) }
    /**
     * Repo material download. round6: progress (percentage when size is known, otherwise downloaded MB) shown on the material row and the "import sound pack" button; via the download foreground service (DownloadService,
     * start / stop paired via FgStopGate, so an immediate failure still will not stopService before startForeground); slow / failed downloads show the sound-pack version of "download slow or interrupted?".
     */
    fun downloadRepoSound(r: com.taocrypt.micmask.repo.ModelRepo.RSound) {
        if (_state.value.sfxBusy.isNotEmpty()) return
        _state.value = _state.value.copy(sfxBusy = tr("Downloading {0}…", r.name), sfxDlId = r.id, sfxDlPct = -1)
        com.taocrypt.micmask.repo.DownloadService.start(ctx, tr("Sound pack items"), com.taocrypt.micmask.repo.DownloadNetHint.TOPIC_SFX)
        L.i("Asset download start: ${r.id} (${r.size} B)")
        viewModelScope.launch {
            val res = kotlinx.coroutines.withContext(Dispatchers.IO) {
                try {
                    runCatching { com.taocrypt.micmask.repo.ModelRepo.downloadSound(ctx, r) { n ->
                        val pct = if (r.size > 0) (n * 100 / r.size).toInt().coerceIn(0, 100) else -1
                        val busy = if (pct >= 0) tr("Downloading {0} {1}%", r.name, pct) else tr("Downloading {0} ({1} MB)", r.name, "%.1f".format(n / 1048576f))
                        _state.value = _state.value.copy(sfxBusy = busy, sfxDlPct = pct)
                        com.taocrypt.micmask.repo.DownloadService.progress(ctx, if (pct >= 0) pct / 100f else 0f, r.name)
                    } }
                } finally { com.taocrypt.micmask.repo.DownloadService.stop(ctx) }
            }
            _state.value = _state.value.copy(sfxBusy = "", sfxDlId = null, sfxDlPct = -1, sounds = SoundBoard.list(ctx),
                toast = res.fold({ L.i("Asset download complete: ${r.id}"); tr("Added to sound pack: {0}", r.name) },
                    { L.e("Asset download failed ${r.id}", it); tr("Download failed: {0}", it.message ?: it.javaClass.simpleName) + dlNetNote(it) }))
        }
    }
    /** Custom group: pack multiple audio files into .mim3 (as-is, no transcoding), optionally also import locally */
    fun buildMim3(group: String, author: String, desc: String, items: List<SoundBoard.PackItem>, alsoImport: Boolean) {
        if (_state.value.sfxBusy.isNotEmpty()) return
        if (group.isBlank()) { _state.value = _state.value.copy(toast = tr("Enter a group name first")); return }
        if (items.isEmpty()) { _state.value = _state.value.copy(toast = tr("Select audio first")); return }
        _state.value = _state.value.copy(sfxBusy = tr("Packing…"))
        viewModelScope.launch {
            val r = kotlinx.coroutines.withContext(Dispatchers.IO) { runCatching {
                val path = SoundBoard.buildMim3(ctx, group, author, desc, items)
                var n = 0
                if (alsoImport && android.os.Build.VERSION.SDK_INT >= 29) {
                    val tmp = java.io.File(ctx.cacheDir, "self.mim3")
                    // Re-read the generated file and import it, guaranteeing consistency with what others receive
                    val uri = ctx.contentResolver.query(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf(android.provider.MediaStore.Downloads._ID),
                        android.provider.MediaStore.Downloads.DISPLAY_NAME + "=?", arrayOf(path.substringAfterLast('/')), android.provider.MediaStore.Downloads.DATE_ADDED + " DESC")
                        ?.use { c -> if (c.moveToFirst()) android.content.ContentUris.withAppendedId(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0)) else null }
                    if (uri != null) { ctx.contentResolver.openInputStream(uri)!!.use { i -> tmp.outputStream().use { i.copyTo(it) } }
                        n = SoundBoard.importMim3(ctx, tmp, group).size; tmp.delete() }
                }
                path to n
            } }
            _state.value = _state.value.copy(sfxBusy = "", sounds = SoundBoard.list(ctx), toast = r.fold(
                { (p, n) -> tr("Packed to {0}", p) + if (n > 0) tr(", and imported {0}", n) else "" }, { L.e("mim3 packing failed", it); tr("Packing failed: {0}", it.message) }))
        }
    }
    fun packInfo(group: String) = SoundBoard.packInfo(ctx, group)
    fun fxGroups() = SoundBoard.fxGroups(ctx)
    /** Add a file voice-conversion result to a sound-pack group */
    fun addFileToGroup(f: File, group: String, name: String) {
        val g = SoundBoard.safe(group.ifBlank { tr("My sounds") })
        if (g == SoundBoard.PACK_LOCAL) { _state.value = _state.value.copy(toast = tr("Group name can't be \"Local\"")); return }
        viewModelScope.launch {
            val r = kotlinx.coroutines.withContext(Dispatchers.IO) { runCatching { SoundBoard.importFile(ctx, f, g, SoundBoard.safe(name.ifBlank { f.nameWithoutExtension }.take(40))) } }
            _state.value = _state.value.copy(sounds = SoundBoard.list(ctx),
                toast = r.fold({ tr("Added to \"{0}\"", if (g == SoundBoard.PACK_FX) tr("Preset SFX") else g) }, { L.e("Failed to add to the sound pack", it); tr("Add failed: {0}", it.message) }))
        }
    }
    /** File voice-conversion result: with Shizuku feed the mic, otherwise set as pending sending (handed to the conversion page's floating ball for loudspeaker playback) */
    fun sendOrArm(f: File) {
        if (speakerMode()) { _state.value = _state.value.copy(toast = tr("Shizuku not authorized yet")); requestShizuku(); return } // fork: do not play out loud to feed the mic without authorization; authorize first
        else sendFileToMic(f, f.nameWithoutExtension)
    }

    /** Add a standalone mp3 or other audio file directly to a sound-pack group (a new group is auto-created) */
    fun importToGroup(uris: List<Uri>, group: String) {
        val g = SoundBoard.safe(group.ifBlank { tr("My sounds") })
        if (uris.isEmpty() || _state.value.sfxBusy.isNotEmpty()) return
        if (g == SoundBoard.PACK_LOCAL) { _state.value = _state.value.copy(toast = tr("Group name can't be \"Local\"")); return }
        viewModelScope.launch {
            var ok = 0; var fail = ""
            uris.forEachIndexed { i, u ->
                _state.value = _state.value.copy(sfxBusy = tr("Adding {0}/{1}…", i + 1, uris.size))
                kotlinx.coroutines.withContext(Dispatchers.IO) { runCatching { SoundBoard.importUri(ctx, u, g) } }
                    .onSuccess { ok++ }.onFailure { fail = it.message ?: tr("Decoding failed"); L.e("Failed to add the sound effect", it) }
            }
            _state.value = _state.value.copy(sfxBusy = "", sounds = SoundBoard.list(ctx),
                toast = tr("Added {0} to \"{1}\"", ok, if (g == SoundBoard.PACK_FX) tr("Preset SFX") else g) + if (fail.isNotEmpty()) tr(", {0} failed: {1}", uris.size - ok, fail) else "")
        }
    }
    /** Export one group from a sound pack to .mim3 */
    fun exportGroup(group: String) {
        if (_state.value.sfxBusy.isNotEmpty()) return
        _state.value = _state.value.copy(sfxBusy = tr("Exporting…"))
        viewModelScope.launch {
            val r = kotlinx.coroutines.withContext(Dispatchers.IO) { runCatching { SoundBoard.exportGroup(ctx, group) } }
            _state.value = _state.value.copy(sfxBusy = "", toast = r.fold({ tr("Exported to {0}", it) }, { L.e("mim3 export failed", it); tr("Export failed: {0}", it.message) }))
        }
    }
    /** round11 P1-c: clear source-switch records (learning records where switching sources was all ineffective / source 7 gets preempted) */
    fun clearSwitchRecords() {
        viewModelScope.launch {
            val r = kotlinx.coroutines.withContext(Dispatchers.IO) { runCatching { com.taocrypt.micmask.inject.MicInjector.clearSwitchRecords(ctx) } }
            _state.value = _state.value.copy(toast = r.getOrElse { L.e("Failed to clear the source-switch records", it); tr("Failed: {0}", it.message) })
        }
    }
    /** Fallback: if still converting and unstoppable after exit, end all injection processes (including hung and orphaned ones) and the real microphone is thereby restored */
    fun forceStopInjectors() {
        stopAll()
        _state.value = _state.value.copy(toast = tr("Stopping injector processes…"))
        viewModelScope.launch {
            val r = kotlinx.coroutines.withContext(Dispatchers.IO) { runCatching { com.taocrypt.micmask.inject.MicInjector.forceKillAll(ctx) } }
            _state.value = _state.value.copy(toast = r.getOrElse { L.e("Failed to stop injection", it); tr("Failed: {0}", it.message) })
        }
    }

    /** One-tap restore: change PLAY_AUDIO set to ignore/deny back to allow, and clear leftover injection processes */
    fun repairAudio() {
        if (_state.value.sfxBusy.isNotEmpty()) return
        stopAll()
        _state.value = _state.value.copy(toast = tr("Checking…"))
        viewModelScope.launch {
            val r = kotlinx.coroutines.withContext(Dispatchers.IO) { runCatching { com.taocrypt.micmask.inject.MicInjector.repairAudio(ctx) } }
            _state.value = _state.value.copy(toast = r.getOrElse { L.e("Audio restore failed", it); tr("Restore failed: {0}", it.message) })
        }
    }
    fun soundInstalled(r: com.taocrypt.micmask.repo.ModelRepo.RSound) = _state.value.sounds.any { it.id == r.id }
    private fun presetId(id: String) = _state.value.sounds.firstOrNull { it.id == id }?.let { SoundBoard.isPreset(it) } == true
    fun sfxSelStart(id: String) {
        if (presetId(id)) { _state.value = _state.value.copy(toast = tr("Preset SFX can't be deleted or renamed")); return }
        _state.value = _state.value.copy(sfxSel = (_state.value.sfxSel ?: emptySet()) + id)
    }
    fun sfxSelToggle(id: String) {
        if (presetId(id)) { _state.value = _state.value.copy(toast = tr("Preset SFX can't be deleted or renamed")); return }
        val c = _state.value.sfxSel ?: emptySet(); _state.value = _state.value.copy(sfxSel = if (id in c) c - id else c + id)
    }
    fun sfxSelSet(ids: Set<String>) { _state.value = _state.value.copy(sfxSel = ids.filterNot { presetId(it) }.toSet()) }
    fun sfxRename(id: String) { _state.value = _state.value.copy(sfxRename = id, sfxSel = null) }
    fun sfxRenameDone() { _state.value = _state.value.copy(sfxRename = null) }
    fun sfxSelEnd() { _state.value = _state.value.copy(sfxSel = null) }
    /** Delete multi-selected materials */
    fun deleteSelectedSounds() {
        val ids = _state.value.sfxSel ?: return
        val del = _state.value.sounds.filter { it.id in ids && !SoundBoard.isPreset(it) }
        if (del.any { it.id == _state.value.sfxPlaying }) stopSound()
        if (del.any { it.id == _state.value.sfxPreview }) stopPreview()
        del.forEach { SoundBoard.delete(it) }
        _state.value = _state.value.copy(sfxSel = null, toast = tr("Deleted {0}", del.size))
        L.i("Multi-select delete assets, ${del.size} items")
        refreshSounds()
    }
    /** Delete a whole group */
    fun deleteGroup(pack: String) {
        val del = _state.value.sounds.filter { it.pack == pack && !SoundBoard.isPreset(it) }
        if (del.any { it.id == _state.value.sfxPlaying }) stopSound()
        if (del.any { it.id == _state.value.sfxPreview }) stopPreview()
        del.forEach { SoundBoard.delete(it) }
        if (pack != SoundBoard.PACK_FX) File(SoundBoard.dir(ctx), pack).takeIf { it.isDirectory }?.deleteRecursively()
        _state.value = _state.value.copy(sfxSel = null, toast = tr("Deleted group ({0} items)", del.size))
        L.i("Deleted group $pack, ${del.size} items")
        refreshSounds()
    }
    /** round5: rename a sound-effect group (directory, .pack.json and the "not shown in floating window" switch migrate together) */
    fun renameGroup(from: String, to: String): Boolean {
        val playing = _state.value.sfxPlaying; val prev = _state.value.sfxPreview
        if (playing?.startsWith("$from/") == true) stopSound()
        if (prev?.startsWith("$from/") == true) stopPreview()
        val (name, err) = SoundBoard.renameGroup(ctx, from, to)
        if (err != null || name == null) { _state.value = _state.value.copy(toast = err ?: tr("Rename failed")); return false }
        if (name != from) {
            val off = SfxGroups.renameOff(_state.value.packsOff, from, name)
            prefs.edit().putString("packsOff", off.joinToString("\n")).apply()
            _state.value = _state.value.copy(packsOff = off, toast = tr("Group renamed to \"{0}\"", name))
        }
        refreshSounds()
        return true
    }
    /** round5: move multi-selected sound effects to group [group] (existing group or new name); preset effects untouched, same-name conflicts in the target auto-get a sequence number */
    fun moveSelectedTo(group: String) {
        val ids = _state.value.sfxSel ?: return
        val existing = SoundBoard.fxGroups(ctx)
        val g = if (SfxGroups.dirOf(group) in existing) SfxGroups.dirOf(group) else when (val c = SfxGroups.checkNew(group, existing)) {
            is SfxGroups.Check.Ok -> c.name
            is SfxGroups.Check.Exists -> c.name
            is SfxGroups.Check.Empty -> { _state.value = _state.value.copy(toast = tr("Group name can't be empty")); return }
            else -> { _state.value = _state.value.copy(toast = tr("\"{0}\" is a reserved name; choose another", group.trim())); return }
        }
        val mv = _state.value.sounds.filter { it.id in ids && !SoundBoard.isPreset(it) && SoundBoard.isFx(it) && it.pack != g }
        if (mv.any { it.id == _state.value.sfxPlaying }) stopSound()
        if (mv.any { it.id == _state.value.sfxPreview }) stopPreview()
        var ok = 0
        mv.forEach { s -> runCatching { SoundBoard.moveTo(ctx, s, g) }.onSuccess { if (it != null) ok++ }.onFailure { L.e("Failed to move the sound effect ${s.id}", it) } }
        L.i("Multi-select move sound effects, $ok/${mv.size} → $g")
        _state.value = _state.value.copy(sfxSel = null, toast = tr("Moved {0} to \"{1}\"", ok, if (g == SoundBoard.PACK_FX) tr("Preset SFX") else g))
        refreshSounds()
    }
    fun deleteSound(s: SoundBoard.Sound) { if (_state.value.sfxPlaying == s.id) stopSound(); SoundBoard.delete(s); refreshSounds() }
    fun renameSound(s: SoundBoard.Sound, n: String) { if (!SoundBoard.rename(s, n)) _state.value = _state.value.copy(toast = tr("Name already exists or can't be renamed")); refreshSounds() }
    fun setSfxGain(v: Float) { _state.value = _state.value.copy(sfxGain = v); prefs.edit().putFloat("sfx_gain", v).apply() }
    fun setSfxLoop(v: Boolean) { _state.value = _state.value.copy(sfxLoop = v); prefs.edit().putBoolean("sfx_loop", v).apply() }
    /** Also play out loud while feeding audio: [fx]=true sound-pack page, false local-audio page */
    fun setSfxMonitor(fx: Boolean, v: Boolean) {
        _state.value = if (fx) _state.value.copy(sfxMonFx = v) else _state.value.copy(sfxMonLocal = v)
        prefs.edit().putBoolean(if (fx) "sfx_mon_fx" else "sfx_mon_local", v).apply()
        if (!v && _state.value.sfxPlaying != null && com.taocrypt.micmask.inject.MicInjector.liveOn) SpeakerSfx.stopSfx()
        L.i("UI play through the speaker while sending audio (${if (fx) "sound pack" else "local audio"}) → $v")
    }
    private fun stopSoundLocal() { sfxJob?.cancel(); sfxJob = null; if (_state.value.sfxPlaying != null) _state.value = _state.value.copy(sfxPlaying = null) }
    fun stopSound() { stopSoundLocal(); com.taocrypt.micmask.inject.MicInjector.stopSfx(); SpeakerSfx.stopSfx() }
    /** Tap once to play (tap the same one again to stop). Without conversion, auto-open the mic channel in sound-card mode. */
    /** Long-press a sound effect in the floating window: from the speaker only (not into the microphone); long-press the same one again to stop */
    fun playSoundSpeaker(id: String) {
        if (_state.value.sfxPlaying == id) { stopSound(); return }
        val s = _state.value.sounds.firstOrNull { it.id == id } ?: SoundBoard.find(ctx, id) ?: return
        sfxJob?.cancel()
        _state.value = _state.value.copy(sfxPlaying = id, toast = tr("Speaker: {0}", s.name))
        sfxJob = viewModelScope.launch {
            val n = kotlinx.coroutines.withContext(Dispatchers.IO) { SpeakerSfx.playSfx(s.file, _state.value.sfxGain, _state.value.sfxLoop) }
            if (n <= 0) { _state.value = _state.value.copy(sfxPlaying = null, toast = tr("Playback failed")); return@launch }
            if (!_state.value.sfxLoop) { kotlinx.coroutines.delay(n * 1000L / SoundBoard.SR + 100); if (_state.value.sfxPlaying == id) _state.value = _state.value.copy(sfxPlaying = null) }
        }
    }

    fun playSound(id: String) {
        if (_state.value.sfxPlaying == id) { stopSound(); return }
        val s = _state.value.sounds.firstOrNull { it.id == id } ?: SoundBoard.find(ctx, id) ?: return
        sfxJob?.cancel()
        _state.value = _state.value.copy(sfxPlaying = id)
        sfxJob = viewModelScope.launch {
            val inj = com.taocrypt.micmask.inject.MicInjector
            if (!inj.liveOn && speakerMode()) {
                // Loudspeaker mode: play from the speaker directly
                val n = kotlinx.coroutines.withContext(Dispatchers.IO) { SpeakerSfx.playSfx(s.file, _state.value.sfxGain, _state.value.sfxLoop) }
                if (n <= 0) { _state.value = _state.value.copy(sfxPlaying = null, toast = tr("Playback failed")); return@launch }
                if (!_state.value.sfxLoop) { kotlinx.coroutines.delay(n * 1000L / SoundBoard.SR + 100); if (_state.value.sfxPlaying == id) _state.value = _state.value.copy(sfxPlaying = null) }
                return@launch
            }
            if (!inj.liveOn) {
                if (!_state.value.liveOn) { _state.value = _state.value.copy(toast = tr("Not voice changing; opened the mic channel in Virtual Sound Card mode automatically")); selectMode(2); toggleLive() }
                var w = 0
                while (!inj.liveOn && w < 150) { kotlinx.coroutines.delay(100); w++ }
                if (!inj.liveOn) { _state.value = _state.value.copy(sfxPlaying = null, toast = tr("Mic channel isn't open, playback failed")); return@launch }
                kotlinx.coroutines.delay(300)
            }
            val n = kotlinx.coroutines.withContext(Dispatchers.IO) { inj.playSfx(s.file, _state.value.sfxGain, _state.value.sfxLoop) }
            if (n <= 0) { _state.value = _state.value.copy(sfxPlaying = null, toast = tr("Playback failed")); return@launch }
            // Also play out loud while feeding audio: play a second copy of the same material in the app on the media stream (USAGE_MEDIA, volume follows media volume, via the current output) for oneself to hear.
            // Independent of the injection path (AudioPolicy injection and in-process feeding module alike). Monitor playback since alpha.58 takes only voice, no effects,
            // so with monitor playback on, still play out loud as usual (alpha.4 fix: previously skipped while monitor playback was on, resulting in effects being inaudible in both monitor playback and loudspeaker playback).
            val mon = if (SoundBoard.isFx(s)) _state.value.sfxMonFx else _state.value.sfxMonLocal
            val earMon = _state.value.liveMonitor; val injLive = inj.liveOn
            if (SfxMonitorRule.playLocal(mon, earMon, injLive))
                kotlinx.coroutines.withContext(Dispatchers.IO) { SpeakerSfx.playSfx(s.file, _state.value.sfxGain, _state.value.sfxLoop) }
            L.i("Send to mic ${s.name}: speaker while sending=${if (mon) "on" else "off"} monitor=${if (earMon) "on" else "off"} (monitor without sound effects) → local sound-effect monitoring: ${SfxMonitorRule.localPath(mon, earMon, injLive)}")
            if (!_state.value.sfxLoop) {
                kotlinx.coroutines.delay(n * 1000L / SoundBoard.SR + 100)
                if (_state.value.sfxPlaying == id) _state.value = _state.value.copy(sfxPlaying = null)
            }
        }
    }

    fun setLiveFloat(on: Boolean) {
        if (on && !canFloat()) { _state.value = _state.value.copy(toast = tr("Please grant the \"Display over other apps\" permission first")); requestFloatPermission(); return }
        prefs.edit().putBoolean("lf_on", on).apply()
        LiveFloatService.toggle(ctx, on)
        _state.value = _state.value.copy(liveFloat = on)
    }
    /** Restore the floating-window switch from last time at startup */
    private fun restoreLiveFloat() {
        if (CrashGuard.safeMode) return   // Safe mode does not restore the floating window
        if (prefs.getBoolean("lf_on", false) && !LiveFloatService.running && canFloat()) {
            LiveFloatService.toggle(ctx, true); _state.value = _state.value.copy(liveFloat = true)
            L.i("UI floating window restored")
        }
    }
    fun refreshLiveFloat() { _state.value = _state.value.copy(liveFloat = LiveFloatService.running) }

    fun setLiveMonitor(on: Boolean) {
        _state.value = _state.value.copy(liveMonitor = on)
        prefs.edit().putBoolean("monitor", on).apply()
        com.taocrypt.micmask.inject.MicInjector.setMonitor(on)
        L.i("UI monitor → $on")
    }

    /** Recording preview: record [sec] seconds of conversion output, auto-play it back locally after recording (realtime conversion must be running) */
    private var recJob: kotlinx.coroutines.Job? = null
    /** Hold-to-record: down=true starts; release down=false plays back; cancel=true discards */
    fun holdPreview(down: Boolean, cancel: Boolean = false) {
        val inj = com.taocrypt.micmask.inject.MicInjector
        if (down) {
            if (!inj.liveOn) { _state.value = _state.value.copy(toast = tr("Start voice changing first, then hold to record a preview")); return }
            recJob?.cancel()
            inj.capturePreview(30)
            recJob = viewModelScope.launch {
                var t = 0
                while (t < 30) { _state.value = _state.value.copy(previewPhase = 1, previewLeft = t.coerceAtLeast(1)); kotlinx.coroutines.delay(1000); t++ }
                finishPreview()   // Auto-finish when 30 seconds are full
            }
        } else {
            if (_state.value.previewPhase != 1) return
            recJob?.cancel()
            if (cancel) {
                inj.capturePreview(-1); _state.value = _state.value.copy(previewPhase = 0, previewLeft = 0)
                L.i("UI preview canceled")
            } else recJob = viewModelScope.launch { finishPreview() }
        }
    }

    /** Release: wait for the conversion tail (converting) -> play back (playing, countdown) -> idle */
    private suspend fun finishPreview() {
        _state.value = _state.value.copy(previewPhase = 2, previewLeft = 0)
        val r = withContext(Dispatchers.IO) { com.taocrypt.micmask.inject.MicInjector.capturePreview(0) }
        val tail = r[0]; val dur = r[1]
        L.i("UI preview release-to-play, tail=${tail}ms duration=${dur}ms")
        if (dur <= 0) { _state.value = _state.value.copy(previewPhase = 0, previewLeft = 0, toast = tr("Too short, hold and speak a bit longer")); return }
        if (r.getOrNull(2) == -1) _state.value = _state.value.copy(toast = tr("The preview only plays back what was received, so a few words may be missing. Try recording again."))
        if (tail > 0) kotlinx.coroutines.delay(tail.toLong() + 150)
        var left = dur
        while (left > 0) {
            _state.value = _state.value.copy(previewPhase = 3, previewLeft = (left + 999) / 1000)
            val step = minOf(left, 1000); kotlinx.coroutines.delay(step.toLong()); left -= step
        }
        _state.value = _state.value.copy(previewPhase = 0, previewLeft = 0)
    }

    fun exportLogs() {
        _state.value = _state.value.copy(logMsg = tr("Exporting…"))
        Thread {
            val m = runCatching { tr("Exported to ") + L.exportToDownloads(ctx) }.getOrElse { tr("Export failed: {0}", it.message) }
            _state.value = _state.value.copy(logMsg = m)
        }.start()
    }

    /** Performance test: measure each tier's synthesizer on-device, pick the lowest-latency tier that runs stably, remember the result */
    fun dismissBenchDialog() { _state.value = _state.value.copy(benchDialog = null) }
    fun baseMissing(): Boolean = ModelStore.locate(ctx, ModelStore.HUBERT) == null || ModelStore.locate(ctx, ModelStore.RMVPE) == null
    /** User 12-16 23:59: the "base model still missing" dialog names the specific missing file -- returns the missing files, e.g. "HuBERT (hubert_dyn8.onnx)" */
    fun baseMissingFiles(): List<String> = buildList {
        if (ModelStore.locate(ctx, ModelStore.HUBERT) == null) add("HuBERT（${ModelStore.HUBERT}）")
        if (ModelStore.locate(ctx, ModelStore.RMVPE) == null) add("RMVPE（${ModelStore.RMVPE}）")
    }
    fun dismissBaseDialog() { _state.value = _state.value.copy(baseMissDialog = false) }

    /** fork: first-run wizard -- download required models (ATR I realtime synthesizer + base + sentence-level), then auto-benchmark and adopt the best settings */
    fun downloadEssentialModels() {
        if (_state.value.dlId != null || com.taocrypt.micmask.inject.MicInjector.liveOn) return
        _state.value = _state.value.copy(dlId = "essential", dlProgress = 0f, dlName = "", wizardPhase = 1, wizardError = "")
        com.taocrypt.micmask.repo.DownloadService.start(ctx, tr("Download essential models"), com.taocrypt.micmask.repo.DownloadNetHint.TOPIC_MODEL)
        viewModelScope.launch {
            val r = try {
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    runCatching {
                        val man = repoManifest ?: com.taocrypt.micmask.repo.ModelRepo.fetchAll(_state.value.repos.filter { it.on }.map { it.url }).also { repoManifest = it }
                        val atri = man.models.firstOrNull { it.id == "atri48" } ?: throw IllegalStateException(tr("ATRI voice not found in repository"))
                        com.taocrypt.micmask.repo.ModelRepo.download(ctx, man, atri, false) { p, n -> _state.value = _state.value.copy(dlProgress = p * 0.8f, dlName = n) }
                        com.taocrypt.micmask.repo.ModelRepo.downloadFileModel(ctx, man) { p, n -> _state.value = _state.value.copy(dlProgress = 0.8f + p * 0.2f, dlName = n) }
                    }
                }
            } finally { com.taocrypt.micmask.repo.DownloadService.stop(ctx) }
            _state.value = _state.value.copy(dlId = null, dlName = "")
            r.onFailure { e ->
                L.e("First-run guide download failed", e)
                _state.value = _state.value.copy(wizardPhase = 0, wizardError = tr("Download failed: {0}", e.message) + dlNetNote(e))
                return@launch
            }
            refreshModels()
            if (!_state.value.essentialWizard) return@launch
            _state.value = _state.value.copy(wizardPhase = 2, wizardModelsReady = false)
            beginWizardBench()
        }
    }

    // fork: job probe jalur wizard (Task 20) — hanya menguji ORT/NEON/NPU, bukan kalibrasi penuh.
    private var wizardBenchJob: kotlinx.coroutines.Job? = null
    private var wizardBenchStarted = false

    private fun pathName(code: Int): String = when (code) {
        1 -> "ORT"
        2 -> "NEON"
        3 -> "NPU"
        else -> tr("Auto tier")
    }

    private fun pathMs(code: Int): Int = when (code) {
        1 -> _state.value.wizardPathMsOrt
        2 -> _state.value.wizardPathMsNeon
        3 -> _state.value.wizardPathMsNpu
        else -> -1
    }

    /**
     * fork (Task 20): pengguna memilih jalur vokoder di halaman selesai wizard.
     * Hanya preferensi ai_vocoder yang berubah — tier/utas/backlog/lainnya tetap milik pengguna.
     * Jalur yang dari hasil probe tidak tersedia (ms < 0) tidak bisa dipilih.
     */
    fun applyWizardPath(code: Int) {
        if (code !in 1..3 || pathMs(code) < 0) return
        setAiVocoder(code)
        commitAiTune()
        L.i("fork: wizard memilih jalur ${pathName(code)} (ai_vocoder=${prefs.getString("ai_vocoder", "auto")})")
        _state.value = _state.value.copy(
            wizardPathChoice = code,
            wizardPathNote = tr("Selected path: {0}", pathName(code)),
        )
    }

    fun skipWizardBench() {
        stopWizardBench()
        _state.value = _state.value.copy(
            wizardPhase = 3,
            wizardBenchProgress = 1f,
            wizardBenchStage = tr("Skipped"),
            wizardRecommendedPath = 0,
            wizardPathChoice = 0,
        )
    }

    fun dismissEssentialWizard() {
        stopWizardBench()
        prefs.edit().putBoolean("essential_wizard_done", true).apply()
        _state.value = _state.value.copy(essentialWizard = false, wizardPhase = 0, wizardError = "", wizardBenchProgress = -1f, wizardBenchStage = "", wizardRecommendedPath = 0, wizardPathChoice = 0, wizardPathNote = "")
    }

    fun finishEssentialWizard() {
        stopWizardBench()
        prefs.edit().putBoolean("essential_wizard_done", true).apply()
        _state.value = _state.value.copy(essentialWizard = false, wizardPhase = 0, wizardError = "", wizardBenchProgress = -1f, wizardBenchStage = "", wizardRecommendedPath = 0, wizardPathChoice = 0, wizardPathNote = "", benchDialog = null)
        toast(tr("Essential models ready — you can start voice changing"))
    }

    /** fork: wizard benchmarking-stage entry -- run the existing benchmark (runLiveBench picks calibrateVoice by scheduling internally), switch to the summary when done */
    /** fork: wizard terlihat di fase bench -> mulai bench (sekali saja) */
    fun startWizardBenchIfNeeded() {
        if (wizardBenchStarted || _state.value.liveBenching || _state.value.benchTuning) return
        beginWizardBench()
    }

    /** fork: wizard ditutup/dilewati/selesai -> hentikan bench (loop per-preset + calibrate job + thread tune) */
    fun stopWizardBench() {
        wizardBenchJob?.cancel()
        wizardBenchJob = null
        wizardBenchStarted = false
        threadTune.cancel()
        benchJob?.cancel()
        benchJob = null
        if (_state.value.liveBenching || _state.value.benchTuning) {
            _state.value = _state.value.copy(liveBenching = false, benchTuning = false)
        }
    }

    private fun beginWizardBench() {
        wizardBenchStarted = true
        val dev = DeviceProfile.formatSummary(DeviceProfile.detect(ctx))
        _state.value = _state.value.copy(
            wizardDeviceInfo = dev, wizardBenchProgress = -1f, wizardBenchStage = tr("Preparing benchmark..."), wizardError = "",
            wizardRecommendedPath = 0, wizardPathChoice = 0,
            wizardPathMsOrt = -1, wizardPathMsNeon = -1, wizardPathMsNpu = -1, wizardPathNote = "",
        )
        wizardBenchJob = viewModelScope.launch { runWizardPathProbe() }
    }

    /**
     * fork (Task 20): benchmark wizard hanya menguji tiga jalur vokoder (ORT/NEON/NPU)
     * via liveBench per jalur, lalu menandai rekomendasi tercepat. Pengguna sendiri yang
     * memilih di halaman selesai (applyWizardPath) — tidak ada preset yang diterapkan otomatis.
     * Menggantikan loop kalibrasi per-preset Task 19 yang memakan ±9,5 menit di device nyata
     * dan ketiganya berakhir tanpa pemenang.
     */
    private suspend fun runWizardPathProbe() {
        if (!LiveRvc.modelPresent(ctx)) {
            _state.value = _state.value.copy(
                wizardPhase = 3, wizardBenchProgress = 1f,
                wizardError = tr("Missing live voice model, import it on the Models page first"),
            )
            wizardBenchStarted = false
            return
        }
        val names = ModelStore.liveNames(ctx)
        val results = linkedMapOf<Int, WizardPathProbe.Result>()
        for (code in listOf(1, 2, 3)) {
            if (!_state.value.essentialWizard || _state.value.wizardPhase != 2) return
            _state.value = _state.value.copy(
                wizardBenchProgress = -1f,
                wizardBenchStage = tr("Testing path: {0}", pathName(code)),
            )
            val raw = withContext(Dispatchers.IO) {
                runCatching { com.taocrypt.micmask.inject.MicInjector.liveBench(ctx, names, tier = 0, voc = code) }
                    .getOrElse { "Failed: ${it.message}" }
            }
            if (!_state.value.essentialWizard || _state.value.wizardPhase != 2) return
            val res = WizardPathProbe.parse(raw, code)
            results[code] = res
            L.i("fork: wizard jalur ${pathName(code)} kind=${res.kind} synMs=${res.synMs} avail=${res.available} raw=${raw.take(80)}")
            _state.value = _state.value.copy(
                wizardPathMsOrt = results[1]?.synMs ?: -1,
                wizardPathMsNeon = results[2]?.synMs ?: -1,
                wizardPathMsNpu = results[3]?.synMs ?: -1,
            )
        }
        if (!_state.value.essentialWizard || _state.value.wizardPhase != 2) return
        val rec = WizardPathProbe.recommend(results)
        _state.value = _state.value.copy(
            wizardPhase = 3,
            wizardBenchProgress = 1f,
            wizardBenchStage = tr("Benchmark finished"),
            wizardRecommendedPath = rec,
            // Tidak ada pra-pemilihan: chip hanya terisi setelah pengguna benar-benar mengetuk
            // (applyWizardPath). Sebelumnya diisi rec sehingga chip tampak terpilih padahal
            // preferensi ai_vocoder belum ditulis (laporan pengguna 20 Des).
            wizardPathChoice = 0,
        )
        wizardBenchStarted = false
    }

    fun openEssentialWizard() {
        wizardBenchStarted = false
        val ready = ModelStore.status(ctx).ready && ModelStore.voices(ctx).isNotEmpty()
        val phase = EssentialWizard.initialPhase(ready)
        val dev = DeviceProfile.formatSummary(DeviceProfile.detect(ctx))
        _state.value = _state.value.copy(
            essentialWizard = true,
            wizardPhase = phase,
            wizardError = "",
            wizardModelsReady = ready,
            wizardDeviceInfo = dev,
            wizardBenchProgress = -1f,
            wizardBenchStage = "",
            wizardRecommendedPath = 0,
            wizardPathChoice = 0,
            wizardPathMsOrt = -1,
            wizardPathMsNeon = -1,
            wizardPathMsNpu = -1,
            wizardPathNote = "",
        )
    }
    /** alpha.10: below Android 13 + Magisk Alpha (high boot-hang incidence when flashing modules), add a prominent warning to the module-download prompt */
    val magiskAlphaRisk = androidx.compose.runtime.mutableStateOf(false)
    fun refreshMagiskAlphaRisk() { Thread { val r = runCatching { com.taocrypt.micmask.inject.MicInjector.magiskAlphaRisk(ctx) }.getOrDefault(false); android.os.Handler(android.os.Looper.getMainLooper()).post { magiskAlphaRisk.value = r } }.start() }
    fun dismissShellNoRoute() { _state.value = _state.value.copy(shellNoRouteAsk = false) }
    /** 2.1.4: module self-rescue dialog -- opened manually in Settings (shows current status when there is no self-rescue record) */
    fun showModuleRescue() {
        val r = com.taocrypt.micmask.inject.ModuleRescue.rescue(ctx)
            ?: com.taocrypt.micmask.inject.ModuleRescueInfo.Rescue("", 0L, if (_state.value.moduleMode == "hard") "hard" else "soft", "unknown", "", "")
        _state.value = _state.value.copy(moduleRescue = r)
    }
    /** Close the self-rescue dialog ("keep disabled" / back): mark as read so it does not pop up again next launch */
    fun dismissModuleRescue() {
        com.taocrypt.micmask.inject.ModuleRescue.markSeen(ctx, _state.value.moduleRescue)
        _state.value = _state.value.copy(moduleRescue = null)
    }
    /** Itemized restore (via su): restore only system permission / only in-process audio feeding / all; effective after a phone restart */
    fun restoreModule(kind: com.taocrypt.micmask.inject.ModuleRescueInfo.Kind) {
        com.taocrypt.micmask.inject.ModuleRescue.markSeen(ctx, _state.value.moduleRescue)
        _state.value = _state.value.copy(moduleRescue = null)
        L.i("UI module rescue → restore $kind")
        Thread {
            val (m, out) = com.taocrypt.micmask.inject.ModuleRescue.restore(kind)
            when {
                m != null -> toast(tr("Restored. Takes effect after you reboot the phone"))
                out.contains("MM_NOMOD") -> toast(tr("MicMask module folder not found (it may have been removed)"))
                else -> toast(tr("Restore failed: ROOT permission is needed. You can also re-enable or re-flash the module in Magisk / KernelSU / APatch"))
            }
        }.start()
    }
    fun dismissShizukuCompat() { _state.value = _state.value.copy(shizukuCompatAsk = false) }
    /** Loudspeaker-echo prompt: dismiss; [never] = don't remind again */
    fun echoHintDone(never: Boolean) {
        if (never) { prefs.edit().putBoolean("echo_hint_off", true).apply(); L.i("UI speaker echo hint → do not show again") }
        _state.value = _state.value.copy(echoAsk = false)
    }
    /** Whether it is currently playing out loud (no wired / USB / Bluetooth headset-class output connected) */
    fun speakerOut(): Boolean = runCatching {
        val am = ctx.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
        com.taocrypt.micmask.inject.EchoPolicy.guessFromConnected(am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).map { it.type }) ==
            com.taocrypt.micmask.inject.EchoPolicy.Out.SPEAKER
    }.getOrDefault(false)
    private var monConfirmMs = 0L
    /**
     * User taps the monitor-playback switch: confirm first when playing out loud (monitor playback from the speaker howls / echoes). In-app shows a confirmation dialog;
     * the floating window ([fromFloat]) shows a Toast and only opens when tapped again within 4 seconds. Turning monitor playback off, or wearing a headset, takes effect directly
     */
    fun requestLiveMonitor(on: Boolean, fromFloat: Boolean = false) {
        if (!on || !speakerOut()) { setLiveMonitor(on); return }
        if (!fromFloat) { _state.value = _state.value.copy(monSpeakerAsk = true); return }
        val now = System.currentTimeMillis()
        if (now - monConfirmMs <= 4000L) { monConfirmMs = 0L; L.i("UI monitor: speaker, the floating window opened on second confirmation"); setLiveMonitor(true) }
        else { monConfirmMs = now; toast(tr("On speaker, the monitor can howl and cause echo — headphones recommended. Tap again within 4 seconds to turn it on anyway")) }
    }
    fun monSpeakerDone(open: Boolean) {
        _state.value = _state.value.copy(monSpeakerAsk = false)
        L.i("UI monitor: speaker confirmation → ${if (open) "open anyway" else "cancel"}")
        if (open) setLiveMonitor(true)
    }
    /**
     * After the benchmark-configuration scheme update (2026-12: configuration identity no longer includes app install time, models that normally pin to big cores gain a "pin to big cores by default" baseline and switch schemes),
     * old benchmark configurations in the injection process no longer match the new key and are no longer used; stale "this voice's benchmark result" summaries left in the voice list would mislead, so clear them once at startup and prompt.
     * Old performance-test (non-MediaTek) summaries are unaffected (they do not store benchmark configurations).
     */
    private fun calEpochCleanup() = runCatching {
        if (prefs.getString("cal_epoch", "") == CAL_EPOCH) return@runCatching
        val lp = ctx.getSharedPreferences("live", 0)
        val stale = lp.all.filter { (k, v) ->
            k.startsWith("bench_") && (v as? String)?.let { s ->
                !s.startsWith("Pro tier") && !s.startsWith("Standard tier") && !s.startsWith("Power-saving tier") && !s.startsWith("Compat mode")
            } == true
        }.keys
        if (stale.isNotEmpty()) lp.edit().apply { stale.forEach { remove(it) } }.apply()
        prefs.edit().putString("cal_epoch", CAL_EPOCH).apply()
        if (stale.isNotEmpty()) {
            L.i("Benchmark criteria update ($CAL_EPOCH): old benchmark configs no longer used, cleared the benchmark summaries of ${stale.size} voices")
            _state.value = _state.value.copy(toast = tr("Benchmark rules have been updated and previous benchmark profiles no longer apply (the default big-core pinning is now part of the comparison). Run the benchmark again if needed."))
        }
    }.onFailure { L.w("Benchmark criteria update cleanup failed: ${it.message}") }

    fun calibrateVoice(clear: Boolean) {
        val inj = com.taocrypt.micmask.inject.MicInjector
        val st = _state.value
        if (inj.liveOn || st.liveOn || st.liveBenching || threadTune.isActive) return
        if (!LiveRvc.modelPresent(ctx) || baseMissing()) {
            _state.value = st.copy(benchDialog = tr("Missing live voice model, import it on the Models page first"))
            return
        }
        _state.value = st.copy(liveBenching = true, liveMsg = if (clear) tr("Clearing calibration…") else if (CpuPin.mediaTek && aiSchedPr3()) tr("Calibrating with the built-in speech sample. If interrupted, tap Performance test again within 30 minutes to resume.")
            else tr("Calibrating with the built-in speech sample. If interrupted, tap Experimental CPU/NEON calibration again within 30 minutes to resume."))
        syncTune()
        benchJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val names = ModelStore.liveNames(ctx)
                    if (clear) inj.clearCalibration(ctx, names, st.liveSemis) else inj.calibrate(ctx, names, st.liveSemis)
                }.getOrElse { tr("Failed: {0}", it.message) }
            }
            L.i("RVC-CAL UI voice=${st.liveVoice} clear=$clear $result")
            val summary = result.lineSequence().take(2).joinToString(" ")
            val current = _state.value
            val failed = result.startsWith("Failed") || result.startsWith("Gagal:") || result.startsWith("Failed:")
            if (current.liveVoice == st.liveVoice && !failed) {
                val editor = ctx.getSharedPreferences("live", 0).edit()
                if (clear) editor.remove("bench_${st.liveVoice}") else editor.putString("bench_${st.liveVoice}", summary)
                editor.apply()
            }
            _state.value = current.copy(liveBenching = false, liveMsg = summary, benchDialog = result,
                wizardBenchProgress = 1f, wizardBenchStage = if (failed) summary else tr("Benchmark finished"),
                liveBench = if (current.liveVoice == st.liveVoice) summary else current.liveBench)
        }
    }

    /** 2.1.1: performance-test thread tuning runs in the background (results pop up as soon as the main benchmark finishes); tapping Start conversion during tuning = stop tuning and auto-start after the current group finishes */
    private val threadTune = BenchThreadTune()
    private var benchJob: kotlinx.coroutines.Job? = null

    fun runLiveBench() {
        // On MediaTek with PR #3 scheduling, "performance test" = joint benchmark; after switching to release-27 scheduling it returns to alpha.27's benchmark
        if (CpuPin.mediaTek && aiSchedPr3()) { calibrateVoice(false); return }
        if (com.taocrypt.micmask.inject.MicInjector.liveOn || _state.value.liveBenching || threadTune.isActive) return
        if (!LiveRvc.modelPresent(ctx)) { _state.value = _state.value.copy(liveBench = tr("Missing live voice model, import it on the Models page first")); return }
        _state.value = _state.value.copy(liveBenching = true, liveMsg = tr("Running performance test, about 1–2 minutes…"))
        Thread {
            // Benchmark fully automatically: auto tier, every vocoder method tested, NPU components installed means HuBERT also tries NPU; store the fastest configuration when done
            // Tier / vocoder are temporarily specified for this benchmark only (liveBench parameters), global tune parameters unchanged
            val inj = com.taocrypt.micmask.inject.MicInjector
            val raw = runCatching { inj.liveBench(ctx, ModelStore.liveNames(ctx), tier = 0, voc = if (npuInstalled()) 4 else 0) }.getOrElse { "Failed: ${it.message}" }
            val r = raw.substringBefore('§')
            L.i("UI performance test result: $raw")
            val voice = _state.value.liveVoice
            if (!r.startsWith("Failed")) ctx.getSharedPreferences("live", 0).edit().putString("bench_$voice", r).apply()
            val parts = raw.substringAfter('§', "").split(';').takeIf { it.size >= 2 && !r.startsWith("Failed") }
            if (parts == null) {
                _state.value = _state.value.copy(liveBenching = false, liveBench = r, liveMsg = if (r.startsWith("Failed")) r else tr("Benchmark complete"),
                    wizardBenchProgress = 1f, wizardBenchStage = if (r.startsWith("Failed")) r else tr("Benchmark finished"),
                    benchDialog = if (r.startsWith("Failed")) r else listOf(tr("Benchmark complete"), r).joinToString("\n\n"))
                return@Thread
            }
            val kind = parts[0]; val hub = parts[1]
            // phone15: when NPU/NEON falls back to ORT only because a trial run failed, do not pin ORT as the setting; leave "auto" (re-benchmark on each conversion start and pick the fastest; the failed run does not affect next time)
            val trialFailed = parts.getOrNull(2) == "fail" && kind == "ORT"
            val v = when (kind) { "NEON" -> 2; "NPU" -> 3; else -> if (trialFailed) 0 else 1 }
            if (trialFailed) L.w("UI performance test: split-vocoder trial run error, the vocoder stays at \"auto\" instead of being pinned to the ORT whole graph")
            prefs.edit().putString("ai_vocoder", when (v) { 2 -> "neon16"; 3 -> "npu"; 0 -> "auto"; else -> "ort" }).putBoolean("ai_hubert_npu", hub == "1").apply()
            setAiTune(tier = 0)
            inj.tuneVoc = aiTuneVoc(); commitAiTune()
            val vocLabel = if (trialFailed) tr("Auto (NPU trial failed; not pinned to ORT)") else kind
            val hubLabel = if (hub == "1") "NPU" else "CPU"
            _state.value = _state.value.copy(wizardBenchProgress = 0.55f, wizardBenchStage = tr("Screening done, preparing thread tuning..."))
            // Thread tuning: under the chosen vocoder, try several "feature/synthesis" thread groups and take the group minimizing the slower of the two segments, then minimizing the sum
            val cores = Runtime.getRuntime().availableProcessors()
            fun ms(x: String, k: String) = Regex("$k (\\d+)ms").find(x)?.groupValues?.get(1)?.toIntOrNull()
            // round10 P1 (7 Gen 3): feature / synthesis are benchmarked separately but actually run in parallel. When pinned to big cores, the two segments' combined threads do not exceed the big-core count (4/4 = 8 threads on 4 big cores contending for cores measured 1.7-2x slower);
            // when not pinned or big cores are indistinguishable, the core count is the cap. A current setting already over the cap (manual 4/4 from an old version) is not a candidate
            // Big-core count uses the same criterion as the usual "pin to big cores by default" (RvcDefaultPin.legacyBig), avoiding thread results capped by a different core count
            val nBig = if (aiPin()) CpuPin.legacyBigCores(CpuPin.topology()).size else 0
            val thLim = if (nBig >= 2) nBig else cores
            val curF = _state.value.aiFeatTh; val curS = _state.value.aiSynTh
            val curDefault = curF == LiveRvc.FEAT_THREADS && curS == LiveRvc.SYN_THREADS   // Default 3/4 is serialized / adapted automatically by LiveRvc.effThreads, not counted as over the cap
            val curOk = curDefault || curF + curS <= thLim
            L.i("UI performance test: thread candidate cap, two stages combined ≤ $thLim (${if (nBig >= 2) "pinned to big cores, $nBig big cores" else "cores $cores"}); current $curF/$curS${if (curOk) "" else " over limit, not kept"}")
            val cands = BenchThreadTune.candidates(thLim, curF, curS)
            if (cands.isEmpty() || !threadTune.begin()) {
                // No thread group to try: produce results directly (same as before)
                val applied = tr("Applied automatically: tier auto · vocoder {0} · HuBERT {1} · threads {2}/{3}", vocLabel, hubLabel, curF, curS)
                L.i("UI performance test: $applied (no thread candidates)")
                _state.value = _state.value.copy(liveBenching = false, liveBench = r, liveMsg = applied, benchDialog = listOf(applied, r).joinToString("\n\n"))
                return@Thread
            }
            // Main benchmark complete: pop results immediately, thread tuning continues in the background (previously waited until at most 9 thread groups finished, users complained "half a day to pop up after finishing")
            val head = tr("Applied automatically: tier auto · vocoder {0} · HuBERT {1}", vocLabel, hubLabel)
            val tuningNote = tr("Trying {0} thread settings in the background; the fastest will be applied automatically and you'll be notified. You can close this window. Tapping \"Start\" meanwhile ends the thread search first, then starts voice changing", cands.size)
            val shown = listOf(head, tuningNote, r).joinToString("\n\n")
            _state.value = _state.value.copy(liveBenching = false, benchTuning = true, liveBench = r, liveMsg = tr("Performance test: trying threads…"), benchDialog = shown)
            L.i("UI performance test: $head; background thread tuning, ${cands.size} combos")
            var best = Triple(curF, curS, 0 to 0)
            var applied = ""
            var pending = false
            try {
                // Baseline = the current setting's usual run mode (pinned to big cores when ai_pin is on; default 3/4 serializes by alpha.27 rules when big cores are few, summary carries "- serialized").
                // Per-block time: parallel takes the slower segment, serial takes the sum (RvcDefaultPin.benchCost); previously always counting as parallel made the serial baseline look too fast
                val curSerial = r.contains("· serial")
                best = Triple(curF, curS, if (curOk) (ms(r, "Feature") ?: 9999) to (ms(r, "Synthesis") ?: 9999) else 99999 to 99999)
                var bestCost = if (curOk) RvcDefaultPin.benchCost(best.third.first, best.third.second, curSerial) else 99999
                L.i("UI performance test: baseline $curF/$curS${if (curSerial) " serial" else " parallel"}${if (nBig >= 2) " pinned to big cores" else ""}, ${bestCost}ms per block")
                val tier = _state.value.aiTier; val voc = inj.tuneVoc
                var stopped = false
                for ((idx, pair) in cands.withIndex()) {
                    val (f, s) = pair
                    if (threadTune.shouldStop()) { stopped = true; break }
                    val msg = tr("Performance test: trying threads {0}/{1}…", f, s)
                    val p = 0.55f + 0.45f * (idx.toFloat() / cands.size.coerceAtLeast(1))
                    _state.value = _state.value.copy(liveMsg = msg, wizardBenchProgress = p, wizardBenchStage = msg)
                    // Threads apply only to this benchmark: starting conversion / changing settings mid-tuning will not run with trial threads
                    val x = runCatching { inj.liveBench(ctx, ModelStore.liveNames(ctx), tier = tier, voc = voc, feat = f, syn = s) }.getOrDefault("Failed").substringBefore('§')
                    val a = ms(x, "Feature") ?: continue; val b = ms(x, "Synthesis") ?: continue
                    val cost = RvcDefaultPin.benchCost(a, b, x.contains("· serial"))
                    L.i("UI thread $f/$s: feature ${a}ms synthesis ${b}ms, ${cost}ms per block${if (x.contains("· serial")) " (serial)" else ""}")
                    val (pa, pb) = best.third
                    if (RvcDefaultPin.benchBetter(cost, a + b, bestCost, pa + pb)) { best = Triple(f, s, a to b); bestCost = cost }
                }
                if (stopped || threadTune.shouldStop()) L.i("UI performance test: thread tuning interrupted (voice change started or the UI closed), adopting the fastest measured combo")
                val nowF = _state.value.aiFeatTh; val nowS = _state.value.aiSynTh
                if (BenchThreadTune.userChanged(curF, curS, nowF, nowS)) {
                    // User manually changed threads during tuning: respect the user, do not overwrite
                    applied = tr("You changed the threads manually during the thread search; keeping your setting {0}/{1}", nowF, nowS)
                } else {
                    setAiTune(feat = best.first, syn = best.second)
                    prefs.edit().putInt("ai_feat_th", best.first).putInt("ai_syn_th", best.second).apply()
                    syncTune(); commitAiTune()
                    applied = tr("Applied automatically: tier auto · vocoder {0} · HuBERT {1} · threads {2}/{3}", vocLabel, hubLabel, best.first, best.second)
                }
                L.i("UI performance test: $applied")
            } catch (t: Throwable) {
                L.w("UI performance test: thread tuning error: ${t.message}")
                syncTune()
                applied = tr("Thread search failed; threads stay at {0}/{1}", _state.value.aiFeatTh, _state.value.aiSynTh)
            } finally {
                pending = threadTune.finish()
            }
            val done = tr("Thread search done: {0}", applied)
            val cur = _state.value
            // If the result window is still open, update in place; if closed, tell the user via a hint bar; no second dialog
            val dialogOpen = cur.benchDialog == shown
            _state.value = cur.copy(benchTuning = false, liveMsg = if (pending) cur.liveMsg else applied,
                benchDialog = if (dialogOpen) listOf(applied, r).joinToString("\n\n") else cur.benchDialog,
                toast = if (dialogOpen) cur.toast else done)
            if (pending) viewModelScope.launch(Dispatchers.Main) {
                // "Start" was tapped during tuning: make it up now (if already started via another entry in the meantime, do not switch again, to avoid turning into "stop")
                if (!_state.value.liveOn && !com.taocrypt.micmask.inject.MicInjector.liveOn) { L.i("UI thread tuning finished, resuming the earlier \"start voice change\" action"); toggleLive() }
            }
        }.start()
    }

    // ---------------------------------------------------------------- v2 model repos / voice-timbres management
    private var repoManifest: com.taocrypt.micmask.repo.ModelRepo.Manifest? = null

    // ---- Local voice/timbre ordering: pinned first (by pin order), the rest by post-drag order, newly downloaded last ----
    private fun packsOff(): Set<String> = prefs.getString("packsOff", "")!!.split('\n').filter { it.isNotEmpty() }.toSet()
    fun togglePack(pack: String, on: Boolean) {
        val s = _state.value.packsOff.toMutableSet(); if (on) s.remove(pack) else s.add(pack)
        prefs.edit().putString("packsOff", s.joinToString("\n")).apply()
        _state.value = _state.value.copy(packsOff = s)
        L.i("UI sound pack $pack ${if (on) "enabled" else "disabled"}")
    }
    private fun voicePins(): Set<String> = prefs.getString("voicePins", "")!!.split('\n').filter { it.isNotEmpty() }.toCollection(LinkedHashSet())
    private fun orderVoices(all: List<String>): List<String> {
        val ord = prefs.getString("voiceOrder", "")!!.split('\n').filter { it.isNotEmpty() }
        val pins = voicePins()
        val idx = { v: String -> ord.indexOf(v).let { if (it < 0) Int.MAX_VALUE else it } }
        return all.sortedWith(compareBy<String>({ if (it in pins) 0 else 1 }, { if (it in pins) pins.indexOf(it) else idx(it) }))
    }
    private fun saveVoiceOrder(l: List<String>, pins: Set<String>) {
        prefs.edit().putString("voiceOrder", l.joinToString("\n")).putString("voicePins", pins.joinToString("\n")).apply()
        _state.value = _state.value.copy(liveVoices = orderVoices(l), voicePins = pins)
    }
    fun togglePinVoice(v: String) {
        val p = LinkedHashSet(_state.value.voicePins); if (!p.remove(v)) p.add(v)
        saveVoiceOrder(_state.value.liveVoices, p)
    }
    /** Drag ordering: move only within the same group (pinned group / normal group); across groups the pinned status prevails */
    fun moveVoice(from: Int, to: Int) {
        val l = _state.value.liveVoices.toMutableList()
        if (from !in l.indices || to !in l.indices || from == to) return
        val v = l.removeAt(from); l.add(to, v)
        val pins = _state.value.voicePins
        // Pinned-group order = their order in the list after dragging
        saveVoiceOrder(l, l.filter { it in pins }.toCollection(LinkedHashSet()))
    }

    fun setRepoTab(t: String) { _state.value = _state.value.copy(repoTab = t) }
    fun setRepoQuery(q: String) { _state.value = _state.value.copy(repoQuery = q) }
    fun setRepoFilter(u: String) { _state.value = _state.value.copy(repoFilter = u) }
    fun setRepoUrl(v: String) = setRepos(listOf(RepoEntry(v.trim())))
    /** Save the repo list (drop empties, dedupe by address); the old repoUrl key syncs to the first enabled one so downgrading to old versions still works */
    fun setRepos(list: List<RepoEntry>, refresh: Boolean = false) {
        val l = list.map { it.copy(url = it.url.trim(), name = it.name.trim()) }.filter { it.url.isNotEmpty() }.distinctBy { it.url }
        val arr = org.json.JSONArray(); l.forEach { arr.put(org.json.JSONObject().put("url", it.url).put("name", it.name).put("on", it.on)) }
        val first = l.firstOrNull { it.on }?.url.orEmpty()
        prefs.edit().putString("repos", arr.toString()).putString("repoUrl", first).apply()
        _state.value = _state.value.copy(repos = l, repoUrl = first)
        if (refresh) refreshRepo(com.taocrypt.micmask.repo.RepoRefreshGate.Kind.FORCE)
    }
    /** Add or modify (old is the original address, null means add) */
    fun saveRepo(old: String?, url: String, name: String) {
        val e = RepoEntry(url.trim(), name.trim(), true); val l = _state.value.repos
        setRepos(if (old == null) l + e else l.map { if (it.url == old) e.copy(on = it.on) else it }, refresh = true)
    }
    /** after-211: check the list before adding / modifying a repo; a list already in the list also counts as an error */
    suspend fun checkRepo(old: String?, url: String): com.taocrypt.micmask.repo.ModelRepo.Check {
        val R = com.taocrypt.micmask.repo.ModelRepo
        val mu = R.manifestUrl(url)
        _state.value.repos.firstOrNull { it.url != old && R.manifestUrl(it.url) == mu && mu.isNotEmpty() }?.let {
            return com.taocrypt.micmask.repo.ModelRepo.Check(mu, tr("This repository is already added ({0})", it.label)) }
        val c = kotlinx.coroutines.withContext(Dispatchers.IO) { runCatching { R.check(url) }.getOrElse { com.taocrypt.micmask.repo.ModelRepo.Check(mu, it.message ?: "?") } }
        L.i("Repo check $mu: " + (c.error.ifEmpty { c.summary }) + if (c.warnings.isNotEmpty()) " · ${c.warnings.size} notices" else "")
        return c
    }
    fun removeRepo(url: String) = setRepos(_state.value.repos.filter { it.url != url }, refresh = true)
    fun toggleRepo(url: String, on: Boolean) = setRepos(_state.value.repos.map { if (it.url == url) it.copy(on = on) else it }, refresh = true)
    /** Called when drag ordering ends */
    fun moveRepo(from: Int, to: Int) {
        val l = _state.value.repos.toMutableList()
        if (from !in l.indices || to !in l.indices || from == to) return
        l.add(to, l.removeAt(from)); setRepos(l, refresh = true)
    }

    private val repoGate = com.taocrypt.micmask.repo.RepoRefreshGate()

    /**
     * Fetch the model list. [kind]: MANUAL = user tapped refresh (prompt only within cooldown); AUTO = page auto-refetch (concurrency guard only);
     * FORCE = after adding / editing / toggling / reordering repos (if in progress, refresh once more after it ends). Rules in RepoRefreshGate
     */
    fun refreshRepo(kind: com.taocrypt.micmask.repo.RepoRefreshGate.Kind = com.taocrypt.micmask.repo.RepoRefreshGate.Kind.AUTO) {
        if (_state.value.repos.none { it.on } && !repoGate.running) { refreshRepoNow(); return }
        when (val d = repoGate.request(android.os.SystemClock.elapsedRealtime(), kind)) {
            is com.taocrypt.micmask.repo.RepoRefreshGate.Decision.Cooldown -> _state.value = _state.value.copy(toast = tr("Just refreshed. Try again in {0} s", d.secondsLeft))
            com.taocrypt.micmask.repo.RepoRefreshGate.Decision.Start -> refreshRepoNow()
            else -> {}  // In progress: do not start again (FORCE is queued and refreshes after completion)
        }
    }

    private fun refreshRepoDone() {
        if (repoGate.finish(android.os.SystemClock.elapsedRealtime())) refreshRepo(com.taocrypt.micmask.repo.RepoRefreshGate.Kind.FORCE)
    }

    private fun refreshRepoNow() {
        val urls = _state.value.repos.filter { it.on }.map { it.url }
        if (urls.isEmpty()) {
            repoManifest = null
            stopVoicePreview()
            _state.value = _state.value.copy(repoModels = emptyList(), repoPreviewSource = null, repoSounds = emptyList(), repoTtsSize = 0L, repoOk = false, repoDoneCount = 0, repoMsg = if (_state.value.repos.isEmpty()) tr("No model repository set yet (Settings)") else tr("All model repositories are disabled (Settings)"))
            if (repoGate.running) refreshRepoDone()
            return
        }
        _state.value = _state.value.copy(repoLoading = true, repoOk = false, repoDoneCount = 0, repoMsg = tr("Fetching model list…"))
        viewModelScope.launch {
            val r = kotlinx.coroutines.withContext(Dispatchers.IO) { runCatching { com.taocrypt.micmask.repo.ModelRepo.fetchAll(urls) } }
            r.onSuccess { repoManifest = it; _state.value = _state.value.copy(repoSounds = it.sounds, repoTtsSize = it.ttsSize, repoPreviewSource = it.previewSource) }
            _state.value = _state.value.copy(repoLoading = false,
                repoOk = r.getOrNull()?.let { m -> !(m.errors.isNotEmpty() && m.models.isEmpty()) } ?: false,
                repoModels = r.getOrNull()?.models ?: _state.value.repoModels,
                // With multiple repos, partial failures still show what could be fetched
                repoMsg = r.fold({ m -> when { m.errors.isNotEmpty() && m.models.isEmpty() -> tr("Fetch failed: ") + m.errors.joinToString("；")
                    m.errors.isNotEmpty() -> tr("Some repositories failed: ") + m.errors.joinToString("；"); m.models.isEmpty() -> tr("No models in the repository yet"); else -> "" } },
                    { L.e("Model repository fetch failed", it); tr("Fetch failed: {0}", it.message) }),
                repoDoneCount = r.getOrNull()?.models?.size ?: 0)
            refreshRepoDone()
        }
    }

    // ---- Model-repo voice/timbre preview listening (VoicePreview / VoicePreviewPlayer): download on demand to cacheDir/previews, verify, then play out loud at media volume, not into the conversion path ----
    /** Preview currently playing (VoicePreview.token: "voiceid/male", original audio ".source/male") */
    val prevPlaying = androidx.compose.runtime.mutableStateOf<String?>(null)
    /** Preview currently downloading / preparing */
    val prevLoading = androidx.compose.runtime.mutableStateOf<String?>(null)
    /** Playback progress 0..1 (separate Compose state, does not refresh the whole UiState) */
    val prevProgress = androidx.compose.runtime.mutableFloatStateOf(0f)
    /** Preview material: male = male original material, female = female original material; remember the last choice */
    val prevSrc = androidx.compose.runtime.mutableStateOf(prefs.getString("repoPreviewSrc", null)?.takeIf { it in com.taocrypt.micmask.repo.VoicePreview.KEYS } ?: com.taocrypt.micmask.repo.VoicePreview.MALE)
    private var prevJob: kotlinx.coroutines.Job? = null

    fun setVpSrc(k: String) {
        if (k !in com.taocrypt.micmask.repo.VoicePreview.KEYS || prevSrc.value == k) return
        prevSrc.value = k; prefs.edit().putString("repoPreviewSrc", k).apply()
        stopVoicePreview()
    }

    fun stopVoicePreview() {
        prevJob?.cancel(); prevJob = null
        VoicePreviewPlayer.stop()
        if (prevPlaying.value != null) prevPlaying.value = null
        if (prevLoading.value != null) prevLoading.value = null
        prevProgress.floatValue = 0f
    }

    /** Preview / stop: [m] null plays original audio (previewSource). Tap the same one again = stop; tapping another stops the current one first (only one plays at a time) */
    fun toggleVoicePreview(m: com.taocrypt.micmask.repo.ModelRepo.RModel?, key: String) {
        val VP = com.taocrypt.micmask.repo.VoicePreview
        val token = VP.token(m?.id, key)
        val same = prevPlaying.value == token || prevLoading.value == token
        stopVoicePreview()
        if (same) return
        val clip = (if (m == null) _state.value.repoPreviewSource?.clips?.get(key) else m.preview[key]) ?: return
        stopPreview()   // Also stop the sound-pack page preview, so the two do not sound together
        val dst = VP.cacheFile(java.io.File(ctx.cacheDir, "previews"), m?.id, key)
        prevLoading.value = token
        val what = m?.name?.ifBlank { m.id } ?: tr("Original")
        prevJob = viewModelScope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching { VP.ensure(dst, clip) { _, f -> com.taocrypt.micmask.repo.ModelRepo.downloadPreview(clip, f) } }
            }
            if (prevLoading.value != token) return@launch
            prevLoading.value = null
            r.onFailure {
                if (it is kotlinx.coroutines.CancellationException) return@launch
                L.w("Preview download failed $token: ${it.message}")
                _state.value = _state.value.copy(toast = tr("Preview download failed: {0}", it.message ?: it.javaClass.simpleName)); return@launch
            }
            L.i("Preview $token (${if (r.getOrNull() == true) "cached" else "downloaded"}) ${clip.size}B")
            val ok = runCatching {
                VoicePreviewPlayer.play(dst, onEnd = { if (prevPlaying.value == token) { prevPlaying.value = null; prevProgress.floatValue = 0f } },
                    onError = { e -> L.w("Preview playback error $token: $e"); if (prevPlaying.value == token) { prevPlaying.value = null; prevProgress.floatValue = 0f }
                        _state.value = _state.value.copy(toast = tr("Couldn't play preview: {0}", what)) })
            }.onFailure { L.w("Preview playback failed $token: ${it.message}"); dst.delete(); _state.value = _state.value.copy(toast = tr("Couldn't play preview: {0}", what)) }.isSuccess
            if (!ok) return@launch
            prevPlaying.value = token; prevProgress.floatValue = 0f
            while (prevPlaying.value == token) {
                VoicePreviewPlayer.position()?.let { (p, d) -> prevProgress.floatValue = VP.progress(p, d) }
                kotlinx.coroutines.delay(200)
            }
        }
    }

    fun downloadRepoModel(m: com.taocrypt.micmask.repo.ModelRepo.RModel, onlyMissing: Boolean = false) {
        if (noRepoBlock("Model ${m.id}", topic = com.taocrypt.micmask.repo.DownloadNetHint.TOPIC_MODEL) { downloadRepoModel(m, onlyMissing) }) return
        val man = repoManifest ?: return
        if (_state.value.dlId != null || com.taocrypt.micmask.inject.MicInjector.liveOn) return
        _state.value = _state.value.copy(dlId = m.id, dlProgress = 0f, dlName = "")
        com.taocrypt.micmask.repo.DownloadService.start(ctx, m.name.ifBlank { m.id }, com.taocrypt.micmask.repo.DownloadNetHint.TOPIC_MODEL)
        viewModelScope.launch {
            val r = try { kotlinx.coroutines.withContext(Dispatchers.IO) {
                runCatching { com.taocrypt.micmask.repo.ModelRepo.download(ctx, man, m, onlyMissing) { p, n -> _state.value = _state.value.copy(dlProgress = p, dlName = n); com.taocrypt.micmask.repo.DownloadService.progress(ctx, p, n) } }
            } } finally { com.taocrypt.micmask.repo.DownloadService.stop(ctx) }
            _state.value = _state.value.copy(dlId = null, dlName = "",
                toast = r.fold({ if (onlyMissing) tr("Completed: {0}", m.name) else tr("Downloaded: {0}", m.name) }, { L.e("Model download failed", it); tr("Download failed: {0}", it.message) + dlNetNote(it) }))
            if (r.isSuccess && m.name.isNotBlank()) ModelStore.voices(ctx).firstOrNull { it == m.id }?.let { ModelStore.setVoiceAlias(ctx, it, m.name) }
            refreshModels()
        }
    }

    /** Download file voice-conversion (sentence-level) models from model repos, downloading only what is missing */
    fun downloadFileModel() {
        if (_state.value.dlId != null) return
        if (noRepoBlock("Sentence model", topic = com.taocrypt.micmask.repo.DownloadNetHint.TOPIC_FILE) { downloadFileModel() }) return
        val man = repoManifest
        if (man == null) { refreshRepo(); _state.value = _state.value.copy(toast = tr("Fetching repository manifest, tap again in a moment")); return }
        _state.value = _state.value.copy(dlId = "file", dlProgress = 0f, dlName = "")
        com.taocrypt.micmask.repo.DownloadService.start(ctx, tr("Sentence model"), com.taocrypt.micmask.repo.DownloadNetHint.TOPIC_FILE)
        viewModelScope.launch {
            val r = try { kotlinx.coroutines.withContext(Dispatchers.IO) {
                runCatching { com.taocrypt.micmask.repo.ModelRepo.downloadFileModel(ctx, man) { p, n -> _state.value = _state.value.copy(dlProgress = p, dlName = n); com.taocrypt.micmask.repo.DownloadService.progress(ctx, p, n) } }
            } } finally { com.taocrypt.micmask.repo.DownloadService.stop(ctx) }
            _state.value = _state.value.copy(dlId = null, dlName = "",
                toast = r.fold({ tr("Sentence model ready") }, { L.e("Sentence model download failed", it); tr("Download failed: {0}", it.message) + dlFailNote(it, com.taocrypt.micmask.repo.DownloadNetHint.TOPIC_FILE) }))
            refreshModels()
        }
    }

    /** fork: import a cover song and estimate it (duration + device warnings). Backfill file name/duration first so the UI reacts immediately, then decode in the background. */
    fun pickCoverSong(uri: android.net.Uri) {
        if (_state.value.coverImporting) return
        viewModelScope.launch(Dispatchers.IO) {
            _state.value = _state.value.copy(
                coverImporting = true, coverReady = false,
                coverStage = 0, coverSepProgress = 0f, coverDone = false, coverError = "",
            )
            try {
                val pickedName = AudioIo.displayName(ctx, uri)
                val probed = AudioIo.probeDurationSec(ctx, uri)
                if (probed != null) {
                    _state.value = _state.value.copy(coverName = pickedName, coverDurationSec = probed)
                } else {
                    _state.value = _state.value.copy(coverName = pickedName)
                }
                if (probed != null && probed > 600f) {
                    _state.value = _state.value.copy(
                        coverImporting = false, coverReady = false,
                        coverError = tr("Song too long (max 10 min)"),
                    )
                    return@launch
                }
                val st = CoverAudio.decodeStereo44100(ctx, uri)
                if (st.durationSec > 600f) {
                    _state.value = _state.value.copy(
                        coverImporting = false, coverReady = false,
                        coverName = st.name, coverDurationSec = st.durationSec,
                        coverError = tr("Song too long (max 10 min)"),
                    )
                    return@launch
                }
                val am = ctx.getSystemService(android.app.ActivityManager::class.java)
                val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
                val cores = Runtime.getRuntime().availableProcessors()
                val warn = cores < 8 || mi.totalMem < 6L * 1024 * 1024 * 1024 || st.durationSec > 360f
                coverMixL = st.l; coverMixR = st.r
                coverVocL = null; coverVocR = null; coverConv44 = null
                _state.value = _state.value.copy(
                    coverName = st.name, coverDurationSec = st.durationSec,
                    coverEstSec = st.durationSec * 0.5f, coverWarnLow = warn,
                    coverStage = 0, coverSepProgress = 0f, coverDone = false, coverError = "",
                    coverImporting = false, coverReady = true,
                )
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                L.e("cover import failed", t)
                _state.value = _state.value.copy(
                    coverImporting = false, coverReady = false,
                    coverError = tr("Conversion failed: {0}", t.message),
                )
            }
        }
    }

    fun setCoverGains(vocDb: Float, instDb: Float) {
        _state.value = _state.value.copy(coverVocGainDb = vocDb, coverInstGainDb = instDb)
    }

    fun cancelCover() {
        coverCancel = true
        fileCancel = true
    }

    /** fork: cover full flow -- separation (MDX) -> voice swap (existing sentence-level engine) -> mixing */
    fun startCover() {
        val mixL = coverMixL ?: return
        val mixR = coverMixR ?: return
        if (_state.value.coverStage > 0 || _state.value.busy) return
        viewModelScope.launch(Dispatchers.Default) {
            coverCancel = false
            fileCancel = false
            _state.value = _state.value.copy(coverStage = 1, coverSepProgress = 0f, coverDone = false, coverError = "")
            try {
                if (!_state.value.engineLoaded) {
                    loadEngine()
                    var waited = 0
                    while (!_state.value.engineLoaded && waited < 60_000) {
                        kotlinx.coroutines.delay(500); waited += 500
                    }
                    if (!_state.value.engineLoaded) throw IllegalStateException(tr("Model load failed: {0}", _state.value.error ?: ""))
                }
                val mf = kotlinx.coroutines.withContext(Dispatchers.IO) {
                    CoverModel.ensureDownloaded(ctx) { p -> _state.value = _state.value.copy(coverSepProgress = p * 0.15f) }
                }
                val env = ai.onnxruntime.OrtEnvironment.getEnvironment()
                val sess = env.createSession(mf.absolutePath, ai.onnxruntime.OrtSession.SessionOptions().apply {
                    setOptimizationLevel(ai.onnxruntime.OrtSession.SessionOptions.OptLevel.ALL_OPT)
                })
                val model = MdxSeparator.MdxModel { spec ->
                    val tensor = ai.onnxruntime.OnnxTensor.createTensor(
                        env, java.nio.FloatBuffer.wrap(spec),
                        longArrayOf(1, 4, MdxStft.DIM_F.toLong(), MdxStft.DIM_T.toLong()),
                    )
                    try {
                        sess.run(mapOf("input" to tensor)).use { res ->
                            val out = res[0] as ai.onnxruntime.OnnxTensor
                            val fb = out.floatBuffer
                            FloatArray(fb.remaining()).also { fb.get(it) }
                        }
                    } finally { tensor.close() }
                }
                val t0 = System.currentTimeMillis()
                val (vocL, vocR) = try {
                    MdxSeparator.separateVocals(mixL, mixR, model) { done, total ->
                        if (coverCancel) throw CoverCancelled()
                        if (done == 1) {
                            val est = (System.currentTimeMillis() - t0) * total / 1000f
                            _state.value = _state.value.copy(coverEstSec = est, coverWarnLow = _state.value.coverWarnLow || est > 240f)
                        }
                        _state.value = _state.value.copy(coverSepProgress = 0.15f + 0.55f * done / total)
                    }
                } finally { sess.close() }
                _state.value = _state.value.copy(coverStage = 2, coverSepProgress = 0.7f)
                val mono44 = FloatArray(vocL.size) { (vocL[it] + vocR[it]) * 0.5f }
                val mono16 = micmask.core.Resampler.convert(mono44, 44100, 16000)
                val pre = AudioIo.preprocess16k(mono16, inPlace = false)
                val s = _state.value
                val cfg = micmask.core.RvcConfig(
                    outSampleRate = 40000,
                    pitchShift = s.pitchShift,
                    indexRate = if (s.useIndex) s.indexRate else 0f,
                    protect = s.protect,
                    sid = s.sid,
                    overlapFrames = s.overlap,
                    topK = 8,
                    seed = System.nanoTime(),
                )
                val conv = convertSegmented(pre, cfg)
                if (coverCancel) throw CoverCancelled()
                _state.value = _state.value.copy(coverStage = 3, coverSepProgress = 0.95f)
                coverVocL = vocL; coverVocR = vocR
                coverConv44 = micmask.core.Resampler.convert(conv, 40000, 44100)
                _state.value = _state.value.copy(coverStage = 0, coverDone = true, coverSepProgress = 1f)
                toast(tr("Cover finished"))
            } catch (t: CoverCancelled) {
                L.i("cover canceled")
                _state.value = _state.value.copy(coverStage = 0, coverError = tr("Conversion cancelled"))
            } catch (t: Throwable) {
                L.e("cover failed", t)
                _state.value = _state.value.copy(coverStage = 0, coverError = tr("Conversion failed: {0}", t.message))
            }
        }
    }

    /** fork: export the cover result (WAV lossless / MP3 320k) to the output directory and copy it to Music */
    fun exportCover(mp3: Boolean) {
        val mixL = coverMixL ?: return
        val mixR = coverMixR ?: return
        val vocL = coverVocL ?: return
        val vocR = coverVocR ?: return
        val conv44 = coverConv44 ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val (instL, instR) = MdxSeparator.instrumental(mixL, mixR, vocL, vocR)
                val (l, r) = CoverAudio.mixCover(instL, instR, conv44, conv44, _state.value.coverVocGainDb, _state.value.coverInstGainDb)
                val stamp = java.text.SimpleDateFormat("MMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
                val voice = _state.value.liveVoice.ifBlank { "cover" }
                val f = java.io.File(AudioIo.outputDir(ctx), "cover_${voice}_$stamp." + if (mp3) "mp3" else "wav")
                if (mp3) CoverAudio.encodeMp3(f, l, r) else CoverAudio.writeStereoWav(f, l, r)
                val disp = AudioIo.copyToMusic(ctx, f, if (mp3) "audio/mpeg" else "audio/wav")
                toast(tr("Downloaded: {0}", disp ?: f.name))
            } catch (t: Throwable) {
                L.e("cover export failed", t)
                toast(tr("Download failed: {0}", t.message) + if (mp3) "（" + tr("This phone has no MP3 encoder — use WAV instead") + "）" else "")
            }
        }
    }

    /** Download the full TTS set (models + reference features) from model repos, downloading only what is missing */
    fun downloadTts() {
        if (_state.value.dlId != null) return
        if (noRepoBlock("TTS model", topic = com.taocrypt.micmask.repo.DownloadNetHint.TOPIC_TTS) { downloadTts() }) return
        val man = repoManifest
        if (man == null) { refreshRepo(); _state.value = _state.value.copy(toast = tr("Fetching repository manifest, tap again in a moment")); return }
        _state.value = _state.value.copy(dlId = "tts", dlProgress = 0f, dlName = "")
        com.taocrypt.micmask.repo.DownloadService.start(ctx, tr("TTS models"), com.taocrypt.micmask.repo.DownloadNetHint.TOPIC_TTS)
        viewModelScope.launch {
            val r = try { kotlinx.coroutines.withContext(Dispatchers.IO) {
                runCatching { com.taocrypt.micmask.repo.ModelRepo.downloadTts(man, TtsAssetStore.dir(ctx)) { p, n -> _state.value = _state.value.copy(dlProgress = p, dlName = n); com.taocrypt.micmask.repo.DownloadService.progress(ctx, p, n) } }
            } } finally { com.taocrypt.micmask.repo.DownloadService.stop(ctx) }
            _state.value = _state.value.copy(dlId = null, dlName = "",
                toast = r.fold({ tr("TTS model ready") }, { L.e("TTS download failed", it); tr("TTS download failed: {0}", it.message) + dlFailNote(it, com.taocrypt.micmask.repo.DownloadNetHint.TOPIC_TTS) }))
            refreshTtsModels()
        }
    }

    /** Import TTS files from the phone: a zip (containing tts/ or flat) or multiple files selected directly; refbin goes into ref/ */
    fun importTtsFiles(uris: List<Uri>) {
        if (uris.isEmpty() || _state.value.importing) return
        val names = (TtsAssetStore.MODELS.keys + TtsAssetStore.SHARED_DATA + TtsAssetStore.ASSETS).toSet()
        fun target(n: String): String? = when {
            n in names -> n
            Regex("^ref_[\\w]+\\.(refbin|txt)$").matches(n) -> "ref/$n"
            else -> null
        }
        viewModelScope.launch {
            _state.value = _state.value.copy(importing = true, importDone = 0, importTotal = names.size + 5, importName = tr("Reading…"))
            val res = kotlinx.coroutines.withContext(Dispatchers.IO) {
                runCatching {
                    val dir = TtsAssetStore.dir(ctx)
                    var n = 0
                    fun save(rel: String, input: java.io.InputStream) {
                        _state.value = _state.value.copy(importName = rel)
                        val dst = File(dir, rel).also { it.parentFile?.mkdirs() }
                        val tmp = File(dst.path + ".part")
                        tmp.outputStream().use { input.copyTo(it, 1 shl 20) }
                        dst.delete(); if (!tmp.renameTo(dst)) throw java.io.IOException(tr("Rename failed: {0}", rel))
                        n++; _state.value = _state.value.copy(importDone = n)
                    }
                    for (u in uris) {
                        val base = (queryName(u) ?: u.lastPathSegment.orEmpty()).substringAfterLast('/')
                        if (base.lowercase().endsWith(".zip")) {
                            ctx.contentResolver.openInputStream(u)!!.use { raw ->
                                java.util.zip.ZipInputStream(raw.buffered(1 shl 20)).use { z ->
                                    while (true) { val e = z.nextEntry ?: break
                                        if (!e.isDirectory) target(e.name.substringAfterLast('/'))?.let { save(it, z) } }
                                }
                            }
                        } else target(base)?.let { rel -> ctx.contentResolver.openInputStream(u)!!.use { save(rel, it) } }
                            ?: L.w("TTS import skipped: $base")
                    }
                    n
                }
            }
            _state.value = _state.value.copy(importing = false, importName = "",
                toast = res.fold({ if (it > 0) tr("Imported {0} TTS files", it) else tr("No TTS files found") }, { L.e("TTS import failed", it); tr("TTS import failed: {0}", it.message) }))
            refreshTtsModels()
        }
    }

    fun setTtsAdvanced(v: Boolean) { _state.value = _state.value.copy(ttsAdvanced = v) }

    /** Send TTS results straight to the mic: decode into the local voice pack's "synthesis" group and play (via the realtime channel) */
    fun sendFileToMic(f: File, name: String) {
        viewModelScope.launch {
            val r = kotlinx.coroutines.withContext(Dispatchers.IO) {
                runCatching {
                    val n = SoundBoard.safe("Synthesis·" + name.take(16))
                    SoundBoard.find(ctx, SoundBoard.PACK_LOCAL + "/" + n)?.takeIf { it.file.lastModified() >= f.lastModified() }
                        ?: SoundBoard.find(ctx, SoundBoard.PACK_LOCAL + "/" + n)?.also { SoundBoard.delete(it) }.let { SoundBoard.importFile(ctx, f, SoundBoard.PACK_LOCAL, n) }
                }
            }
            r.onSuccess { s -> _state.value = _state.value.copy(sounds = SoundBoard.list(ctx)); playSound(s.id) }
                .onFailure { L.e("Send to mic failed", it); _state.value = _state.value.copy(toast = tr("Send to mic failed: {0}", it.message)) }
        }
    }

    fun repoInstalled(m: com.taocrypt.micmask.repo.ModelRepo.RModel): Boolean = com.taocrypt.micmask.repo.ModelRepo.installed(ctx, m)
    fun repoMissing(m: com.taocrypt.micmask.repo.ModelRepo.RModel): Int = com.taocrypt.micmask.repo.ModelRepo.missing(ctx, m).size

    fun voiceLabel(v: String): String = ModelStore.voiceLabel(ctx, v)
    /** Only a compatibility-mode model (w-okada original ONNX, whole-segment inference, much slower than the streaming version) */
    fun isCompatVoice(v: String): Boolean = ModelStore.isCompatOnly(ctx, v)
    fun voiceSizeMb(v: String): Float = ModelStore.voiceSize(ctx, v) / 1048576f
    fun voiceSizeBytes(v: String): Long = ModelStore.voiceSize(ctx, v)
    fun voiceIsMv2(v: String): Boolean = ModelStore.isMv2(ctx, v)

    fun renameVoice(v: String, alias: String) {
        ModelStore.setVoiceAlias(ctx, v, alias)
        refreshVoices()
    }

    // ---------------------------------------------------------------- Voice/timbre export (phone15)
    /**
     * An export pack is a zip that "import models" can consume directly: the voice's streaming synthesizer (<voice>_stream[_b50]_<qdq|fp32|d8|compat>.onnx),
     * retrieval index (<voice>_stream_index.bin), readme micmask-voice.json (display name, file list, export version).
     * Optionally carry base models (HuBERT / RMVPE; when this voice's pitch algorithm is FCPE, FCPE is also included, see [VoiceExportBase]; only needed when the importer lacks them).
     * Locally generated caches (QNN contexts *.ctx.onnx, NEON split front-half graphs *.pre.onnx, ORT optimization caches *.ort, benchmark results) and the QNN runtime are never packed:
     * file names match only by VOICE_RE / INDEX_RE exactly, with an additional keyword-based fallback exclusion.
     */
    fun voiceExportFiles(v: String, withBase: Boolean): List<File> {
        val bad = Regex("(?i)(qnn|htp|\\.ctx\\.|\\.pre\\.onnx$|\\.ort$|\\.so$|\\.part$|libQnn|cdsp)")
        val fs = ModelStore.voiceFiles(ctx, v).filter { it.length() > 1024 && !bad.containsMatchIn(it.name) }
            .distinctBy { it.name }.sortedBy { it.name }
        val base = if (withBase) voiceExportBase(v).names.mapNotNull { ModelStore.locate(ctx, it) } else emptyList()
        return fs + base
    }
    /**
     * round7: the pitch algorithm used by this voice/timbre at export time -- when the master switch is on, the voice has separate configuration and is not the currently effective one, take its own configuration, otherwise take the globals (the current voice's configuration is the global values;
     * a voice without separate configuration inherits the globals when switched to)
     */
    fun voiceF0Fcpe(v: String): Boolean {
        val own = if (vcfgEnabled() && vcfgHas(v) && v != prefs.getString(VoiceCfg.KEY_ACTIVE, null)) vcfgGet(v) else null
        return own?.let { it.f0 == "fcpe" } ?: aiF0Fcpe()
    }
    /** round7: base-model file names to pack when exporting a voice/timbre (present locally); when FCPE is selected, HuBERT + FCPE + RMVPE */
    fun voiceExportBase(v: String): VoiceExportBase.Pick =
        VoiceExportBase.pick(voiceF0Fcpe(v), { ModelStore.locate(ctx, it) != null }, ModelStore.HUBERT, ModelStore.RMVPE, ModelStore.FCPE)
    /** Export log: which base models were packed */
    private fun voiceExportBaseLog(v: String, withBase: Boolean): String {
        if (!withBase) return "baseModels=no"
        val p = voiceExportBase(v)
        return "baseModels=[${p.names.joinToString()}] (pitch algorithm ${if (voiceF0Fcpe(v)) "FCPE" else "RMVPE"}" +
            (if (p.fcpeMissing) ", ${ModelStore.FCPE} not on this device, packing only HuBERT / RMVPE" else "") + ")"
    }
    fun voiceExportBytes(v: String, withBase: Boolean): Long = voiceExportFiles(v, withBase).sumOf { it.length() }
    fun voiceExportName(v: String): String {
        val n = voiceLabel(v).replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().take(40).ifEmpty { v }
        return "MicMask-voice-$n.zip"
    }
    private fun writeVoiceZip(os: java.io.OutputStream, v: String, withBase: Boolean, withCfg: Boolean): Int {
        val files = voiceExportFiles(v, withBase)
        // A MeanVC2 voiceprint voice/timbre has only <voice>_mv2.emb (256 numbers) and can also be exported; the importer recognizes it as a voiceprint voice/timbre by file name, no encoder download needed
        if (files.none { ModelStore.VOICE_RE.matches(it.name) || ModelStore.MV2_RE.matches(it.name) }) throw IllegalStateException(tr("This voice has no model files to export"))
        val mv2 = files.any { ModelStore.MV2_RE.matches(it.name) }
        java.util.zip.ZipOutputStream(os.buffered(1 shl 20)).use { z ->
            z.setLevel(java.util.zip.Deflater.BEST_SPEED)
            val man = org.json.JSONObject()
                .put("format", 1).put("voice", v).put("name", voiceLabel(v))
                .apply { if (mv2) put("engine", "meanvc2") }
                .put("app", BuildConfig.VERSION_NAME).put("exportedAt", System.currentTimeMillis())
                .put("files", org.json.JSONArray(files.map { org.json.JSONObject().put("name", it.name).put("size", it.length()) }))
                .put("note", "MicMask voice export pack: in MicMask, go to \"AI Voice Changer › Import model\" and select this zip to import. Please do not distribute unauthorized character/real-person voices.")
            // Per-voice/timbre configuration: config field (format unchanged, ignored by old-version importers)
            val cfg = if (withCfg) vcfgForExport(v) else null
            if (cfg != null) man.put("config", org.json.JSONObject(VoiceCfg.encode(cfg)))
            z.putNextEntry(java.util.zip.ZipEntry(VOICE_MANIFEST)); z.write(man.toString(2).toByteArray(Charsets.UTF_8)); z.closeEntry()
            for (f in files) {
                z.putNextEntry(java.util.zip.ZipEntry(f.name).apply { time = f.lastModified() })
                f.inputStream().use { it.copyTo(z, 1 shl 20) }
                z.closeEntry()
            }
        }
        return files.size
    }
    /** Export to a location chosen by the user via the system file picker (SAF) */
    fun exportVoiceTo(v: String, uri: Uri, withBase: Boolean, withCfg: Boolean = false) {
        _state.value = _state.value.copy(toast = tr("Exporting {0}…", voiceLabel(v)))
        viewModelScope.launch(Dispatchers.IO) {
            val r = runCatching { ctx.contentResolver.openOutputStream(uri, "w")!!.use { writeVoiceZip(it, v, withBase, withCfg) } }
            r.onSuccess { L.i("UI export voice $v → $uri ($it files, ${voiceExportBaseLog(v, withBase)} voice config=${withCfg && vcfgHas(v)})") }.onFailure { L.e("Failed to export voice $v", it) }
            _state.value = _state.value.copy(toast = r.fold({ tr("Exported {0} ({1} files)", voiceLabel(v), it) }, { tr("Export failed: {0}", it.message) }))
        }
    }
    /** Export to cache/voiceshare/ and hand it to system sharing (FileProvider); callback on the main thread, null on failure */
    fun exportVoiceForShare(v: String, withBase: Boolean, withCfg: Boolean = false, done: (File?) -> Unit) {
        _state.value = _state.value.copy(toast = tr("Packing {0}…", voiceLabel(v)))
        viewModelScope.launch(Dispatchers.IO) {
            val r = runCatching {
                val dir = File(ctx.cacheDir, "voiceshare").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
                val f = File(dir, voiceExportName(v))
                f.outputStream().use { writeVoiceZip(it, v, withBase, withCfg) }
                L.i("UI export voice $v for sharing: ${f.name} ${f.length() shr 20}MB (${voiceExportBaseLog(v, withBase)} voice config=${withCfg && vcfgHas(v)})")
                f
            }.onFailure { L.e("Failed to export voice $v", it) }
            r.exceptionOrNull()?.let { e -> _state.value = _state.value.copy(toast = tr("Export failed: {0}", e.message)) }
            kotlinx.coroutines.withContext(Dispatchers.Main) { done(r.getOrNull()) }
        }
    }

    /** Delete file voice-conversion models (synthesizer + retrieval index); release the in-memory engine first */
    fun deleteFileModels() {
        val s = _state.value
        if (s.busy || s.loadingEngine || s.dlId == "file") { _state.value = s.copy(toast = tr("Converting or downloading — delete after it finishes")); return }
        val e = engine; engine = null
        _state.value = s.copy(engineLoaded = false, engineLog = "")
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { e?.close() }
            val b = ModelStore.deleteFileModels(ctx)
            L.i("UI deleted the sentence model, ${b / 1048576}MB")
            withContext(Dispatchers.Main) {
                refreshModels()
                _state.value = _state.value.copy(toast = tr("Deleted file conversion models, freed {0} MB", "%.0f".format(b / 1048576.0)))
            }
        }
    }

    /** Delete text-to-speech models; release the engine first */
    fun deleteTtsModels() {
        val s = _state.value
        if (s.ttsBusy || s.dlId == "tts" || s.importing) { _state.value = s.copy(toast = tr("Synthesizing or downloading — delete after it finishes")); return }
        val e = ttsEngine; ttsEngine = null
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { e?.close() }
            val b = TtsAssetStore.deleteModels(ctx)
            L.i("UI deleted the TTS model, ${b / 1048576}MB")
            withContext(Dispatchers.Main) {
                refreshTtsModels()
                _state.value = _state.value.copy(toast = tr("Deleted TTS models, freed {0} MB", "%.0f".format(b / 1048576.0)))
            }
        }
    }

    fun fileModelBytes() = ModelStore.fileOnlyBytes(ctx)
    fun ttsModelBytes() = TtsAssetStore.modelBytes(ctx)

    fun deleteVoice(v: String) {
        if (com.taocrypt.micmask.inject.MicInjector.liveOn) { _state.value = _state.value.copy(toast = tr("Stop live voice changing before deleting")); return }
        val n = ModelStore.deleteVoice(ctx, v)
        if (vcfgHas(v)) prefs.edit().remove(VoiceCfg.key(v)).apply()
        L.i("UI deleted voice $v ($n files, own config cleared)")
        refreshModels()
        vcfgEnsure()
        _state.value = _state.value.copy(toast = tr("Deleted {0}", ModelStore.voiceLabel(v)))
    }

    /** Allowlist: set of selected entries (stored comma-separated, reusing the injection-target field); since round5 entries are "package@userId", a plain package name in old configs means primary space + all clones (see TargetSpec) */
    fun whitelist(): Set<String> = com.taocrypt.micmask.inject.TargetSpec.tokens(_state.value.qqInjectTarget).toCollection(LinkedHashSet())
    fun setWhitelist(pkgs: Set<String>) = setQqInjectTarget(com.taocrypt.micmask.inject.TargetSpec.format(pkgs))
    /** round5: for the "specified apps" clone column: apps installed under other users (besides the primary space) (blocking, call on a background thread) */
    fun userApps(): List<com.taocrypt.micmask.inject.MicInjector.UserApps> = com.taocrypt.micmask.inject.MicInjector.userApps(ctx)

    /** In-process audio-feeding switch (Settings "run mode"); cannot change during conversion */
    fun setZygMode(on: Boolean) {
        val inj = com.taocrypt.micmask.inject.MicInjector
        if (inj.liveOn || _state.value.liveOn) { toast(tr("Turn off voice changing before switching modes")); return }
        if (on && !inj.zygAvailable()) { toast(inj.zygUnavailableWhy()); return }
        inj.zygMode = on
        prefs.edit().putBoolean("zyg_mode", on).apply()
        _state.value = _state.value.copy(zygMode = on, zygRestart = if (on) _state.value.zygRestart else emptyList())
        L.i("UI in-process audio feed → ${if (on) "on" else "off"} (targets ${inj.zygTargets.size})")
        if (on) checkZygRestart()
    }

    fun zygTargets(): Set<String> = com.taocrypt.micmask.inject.MicInjector.zygTargets

    /** Target apps for in-process audio feeding (allowlist): stored in prefs and immediately written to /dev/micmask/targets.txt (already-running target apps must restart to load it) */
    fun setZygTargets(pkgs: Set<String>) {
        val inj = com.taocrypt.micmask.inject.MicInjector
        // round10: remember when each app was added to the allowlist, to judge "whether the running main process started before being added" (Zygisk reads the allowlist only at fork)
        val m = zygAddedAt(); val now = System.currentTimeMillis()
        (pkgs - m.keys).forEach { m[it] = now }; m.keys.retainAll(pkgs); saveZygAddedAt(m)
        inj.zygTargets = pkgs.toSet()
        prefs.edit().putStringSet("zyg_targets", pkgs.toSet()).apply()
        _state.value = _state.value.copy(zygTargets = pkgs.toSet(), zygRestart = _state.value.zygRestart.filter { it in com.taocrypt.micmask.inject.TargetSpec.pkgs(pkgs) })
        Thread {
            val err = inj.pushZygTargets()
            if (err != null) L.w("In-process audio feed: failed to write the whitelist: $err") else L.i("In-process audio feed whitelist: ${pkgs.sorted().joinToString().ifEmpty { "(empty)" }}")
            checkZygRestart0()
        }.start()
    }

    private fun zygAddedAt(): MutableMap<String, Long> = (prefs.getString("zyg_added", "") ?: "").split('\n').mapNotNull { l ->
        val i = l.lastIndexOf('='); if (i <= 0) null else l.substring(0, i) to (l.substring(i + 1).toLongOrNull() ?: return@mapNotNull null)
    }.toMap(LinkedHashMap())
    private fun saveZygAddedAt(m: Map<String, Long>) { prefs.edit().putString("zyg_added", m.entries.joinToString("\n") { "${it.key}=${it.value}" }).apply() }

    /** round10: check which allowlist targets are running and need a restart (background thread) */
    fun checkZygRestart() { if (_state.value.zygMode && _state.value.zygAvail) Thread { checkZygRestart0() }.start() }
    private fun checkZygRestart0() {
        val inj = com.taocrypt.micmask.inject.MicInjector
        val m = zygAddedAt(); m.keys.retainAll(inj.zygTargets)
        // round5: entries may carry a user (package@userId); processes are looked up by package name, and for the same package the latest added-at time wins
        val byPkg = LinkedHashMap<String, Long>()
        m.forEach { (k, v) -> val p = com.taocrypt.micmask.inject.TargetSpec.pkgOf(k); byPkg[p] = maxOf(byPkg[p] ?: Long.MIN_VALUE, v) }
        val list = runCatching { inj.zygStaleRunning(byPkg) }.getOrDefault(emptyList())
        _state.value = _state.value.copy(zygRestart = list)
    }

    /** round10: restart target apps needing a restart in one tap (root am force-stop; Zygisk loads it after the user reopens) */
    fun restartZygTargets() {
        val pkgs = _state.value.zygRestart
        if (pkgs.isEmpty()) return
        if (_state.value.liveOn) { toast(tr("Stop voice changing first, then restart the target apps")); return }
        Thread {
            val err = com.taocrypt.micmask.inject.MicInjector.forceStopPkgs(pkgs)
            if (err != null) { L.w("In-process audio feed: one-tap restart failed: $err"); toast(tr("Restart failed: {0}", err)) }
            else toast(tr("Stopped {0} apps; in-process feed takes effect once you reopen them", pkgs.size))
            Thread.sleep(800); checkZygRestart0()
        }.start()
    }

    fun refreshVoices() {
        if (!voiceSwitching) vcfgEnsure()
        val v = ModelStore.currentVoice(ctx) ?: ""
        _state.value = _state.value.copy(liveVoices = orderVoices(ModelStore.voices(ctx)), voicePins = voicePins(), packsOff = packsOff(), liveVoice = v,
            voiceCfgs = if (vcfgEnabled()) prefs.all.keys.mapNotNull { VoiceCfg.voiceOfKey(it) }.toSet() else emptySet(), voiceCfgOn = vcfgEnabled(),
            liveBench = ctx.getSharedPreferences("live", 0).getString("bench_$v", "") ?: "")
        // Protocol revision 2 (E8): when the voice/timbre changes, push it to connected devices allowed to switch remotely (do not repeat-push when the current voice/timbre is unchanged)
        com.taocrypt.micmask.link.LinkHub.onLocalVoiceChanged()
    }

    @Volatile private var voiceSwitching = false
    fun setLiveVoice(v: String) {
        if (_state.value.liveBenching || voiceSwitching) return
        if (v == _state.value.liveVoice) return
        if (threadTune.isActive) { _state.value = _state.value.copy(toast = tr("Trying threads in the background (performance test); switch voices after it finishes")); return }
        val inj = com.taocrypt.micmask.inject.MicInjector
        val hot = inj.liveOn && _state.value.liveAi
        val old = _state.value.liveVoice
        val lp = ctx.getSharedPreferences("live", 0)
        lp.edit().putString("voice", v).apply()
        L.i("UI switch voice → $v${if (hot) " (hot switch during voice change)" else ""}")
        // alpha.11: checking base models by the selected voice's engine at selection time (RVC checks HuBERT/RMVPE, voiceprint checks the MeanVC2 realtime bundle); dialog first when missing; does not block switching and blocks again at conversion start
        engineModelsOk(ModelStore.isMv2(ctx, v), "Switch voice → $v", start = false)
        BeaconHub.event("voice_switch", mapOf("hot" to hot, "builtin" to (v == ModelStore.DEFAULT_VOICE)))
        // Per-voice/timbre configuration: store the old voice's current values back to the old voice; load the new voice's configuration if present, else inherit (on hot switch, wait for the new synthesizer to be ready before pushing to the engine)
        val oldCfg = vcfgCurrent()
        val oldActive = prefs.getString(VoiceCfg.KEY_ACTIVE, null)
        val cfgLoaded = vcfgSwitch(old, v, hot)
        // P3 pitch shift is separate per engine: switching RVC <-> voiceprint without a separate configuration on the target voice stores the current values and restores the target engine's last values (voiceprint default 0)
        VoiceCfg.semisSwitch(ModelStore.isMv2(ctx, old), ModelStore.isMv2(ctx, v), cfgLoaded == true, prefs.getFloat("ai_semis", 0f)) { k ->
            if (prefs.contains(k)) prefs.getFloat(k, 0f) else null
        }?.let { sw ->
            prefs.edit().putFloat(sw.saveKey, sw.save).apply()
            L.i("Pitch shift stored per engine: ${sw.saveKey} saved ${sw.save}, switching to the ${if (ModelStore.isMv2(ctx, v)) "voiceprint" else "RVC"} voice restores ${sw.restore}")
            setAiSemis(sw.restore)
        }
        if (!hot) {
            refreshVoices()
            if (cfgLoaded != null) { vcfgPushLive(); commitAiTune(); _state.value = _state.value.copy(toast = vcfgToast(cfgLoaded)) }
            return
        }
        // During conversion: send the new voice's synthesizer to shell, reloading only the synthesizer (HuBERT/RMVPE untouched), the microphone channel is not cut.
        // Since 2.1.1-alpha.10 shell hot-switches: the old voice keeps sounding until the new synthesizer is ready, then crossfades to it (no stream cut); NPU/NEON vocoders swap in afterwards in the background.
        // The status line switches to the new voice/timbre and its benchmark only once the engine truly runs with the new voice/timbre (engine generation gen increments)
        voiceSwitching = true
        val label = ModelStore.voiceLabel(v)
        _state.value = _state.value.copy(voicePending = v, toast = tr("Switching to {0}…", label))
        viewModelScope.launch(Dispatchers.IO) {
            var msg: String? = null
            var loadStarted = false
            try {
                val gen0 = inj.engGenNow()
                val err = inj.sendLiveModels(ctx, ModelStore.liveNames(ctx))
                msg = when {
                    err != null -> tr("Voice switch failed: {0}", err)
                    gen0 < 0 || !inj.reloadLive() -> tr("Voice switch failed: the injector isn't running AI mode — restart voice changing")
                    else -> null
                }
                if (msg == null) {
                    loadStarted = true
                    val t0 = System.currentTimeMillis()
                    _state.value = _state.value.copy(voiceStage = tr("Preparing…"))
                    while (true) {
                        kotlinx.coroutines.delay(200)
                        if (inj.engGenNow() > gen0) break
                        val es = inj.engState
                        val stage = when {
                            es.contains("NPU feature") -> tr("Preparing NPU feature models (about 10–40 s the first time)…")
                            es.contains("benchmark") -> tr("First use, benchmarking…")
                            es.contains("vocoder") -> tr("Preparing vocoder…")
                            es.contains("synthesizer") -> tr("Loading synthesizer…")
                            es.contains("HuBERT") || es.contains("RMVPE") -> tr("Loading feature models…")
                            es.contains("Loading model") -> tr("Loading models…")
                            es.contains("ready") -> tr("Starting…")
                            else -> null
                        }
                        if (stage != null && stage != _state.value.voiceStage) _state.value = _state.value.copy(voiceStage = stage)
                        msg = when {
                            es.startsWith("Failed") -> tr("Voice switch failed: {0}", es.removePrefix("Failed: ").removePrefix("Failed"))
                            !inj.liveOn -> tr("Voice switch failed: voice changing stopped")
                            System.currentTimeMillis() - t0 > 60_000 -> tr("Voice switch timed out. Try restarting voice changing")
                            else -> null
                        }
                        if (msg != null) break
                    }
                }
                L.i("UI hot-switch voice $v result=${msg ?: "success"}")
                if (msg == null) {
                    val b = inj.benchNow
                    if (b.isNotEmpty() && !b.contains("auto") && !b.contains("preparing")) lp.edit().putString("bench_$v", b).apply()
                    _state.value = _state.value.copy(voicePending = "", voiceStage = "")
                    refreshVoices()
                    if (b.isNotEmpty()) _state.value = _state.value.copy(liveBench = b)
                    if (cfgLoaded != null) vcfgPushLive()
                    _state.value = _state.value.copy(toast = tr("Switched to {0}", label) + (if (cfgLoaded != null) "；" + vcfgToast(cfgLoaded) else ""))
                } else {
                    // Switch failed: voice settings revert to the old one; if reloading has not started yet, send the old model back to keep shell and UI consistent
                    lp.edit().putString("voice", old).apply(); if (cfgLoaded != null) vcfgRevert(old, oldActive, oldCfg)
                    if (!loadStarted) runCatching { inj.sendLiveModels(ctx, ModelStore.liveNames(ctx)) }
                    _state.value = _state.value.copy(voicePending = "", voiceStage = "")
                    refreshVoices()
                    _state.value = _state.value.copy(toast = msg)
                }
            } catch (t: Throwable) {
                L.e("UI hot-switch voice error", t)
                lp.edit().putString("voice", old).apply(); if (cfgLoaded != null) vcfgRevert(old, oldActive, oldCfg)
                _state.value = _state.value.copy(voicePending = "", voiceStage = "")
                refreshVoices()
                _state.value = _state.value.copy(toast = tr("Voice switch failed: {0}", t.message ?: t.javaClass.simpleName))
            } finally { voiceSwitching = false }
        }
    }

    /** Hot switch failed: global values revert to the old voice's (shell has not received the new values, no push needed); configuration newly built by inheritance for the new voice is kept (same as the old voice) */
    private fun vcfgRevert(old: String, oldActive: String?, oldCfg: VoiceTune) {
        vcfgApply(oldCfg)
        prefs.edit().putString(VoiceCfg.KEY_ACTIVE, oldActive ?: old).apply()
        L.i("Voice config: hot switch failed, falling back to $old's config")
    }

    fun setLiveAec(on: Boolean) {
        if (com.taocrypt.micmask.inject.MicInjector.liveOn) return
        ctx.getSharedPreferences("live", 0).edit().putBoolean("aec", on).apply()
        _state.value = _state.value.copy(liveAec = on)
    }

    /** Floating-window "noise reduction": switch directly when not converting; restart once after switching the recording source during conversion (the recording source can only be set at startup) */
    fun toggleLiveAecAnywhere() {
        val on = !_state.value.liveAec
        ctx.getSharedPreferences("live", 0).edit().putBoolean("aec", on).apply()
        _state.value = _state.value.copy(liveAec = on)
        L.i("UI noise reduction → $on")
        if (com.taocrypt.micmask.inject.MicInjector.liveOn || _state.value.liveOn) {
            toggleLive()
            viewModelScope.launch { kotlinx.coroutines.delay(900); if (!_state.value.liveOn) toggleLive() }
        }
    }

    fun setLiveAi(on: Boolean) {
        if (com.taocrypt.micmask.inject.MicInjector.liveOn) return
        selectMode(if (on) 0 else 1)
    }

    /** AI-mode pitch offset (male-to-female voices/timbres generally +10~+12) */
    fun setAiSemis(v: Float) {
        val mv2 = ModelStore.currentVoice(ctx)?.let { ModelStore.isMv2(ctx, it) } == true
        prefs.edit().putFloat("ai_semis", v).putFloat(VoiceCfg.semisKey(mv2), v).apply(); vcfgTouch()
        if (_state.value.liveMode == 0) setLiveSemis(v) else _state.value = _state.value.copy()
        _state.value = _state.value.copy(aiSemis = v)
    }

    fun setLiveSemis(v: Float) {
        _state.value = _state.value.copy(liveSemis = v)
        // semis are synced to the shell engine via TX_LIVE_SET
        com.taocrypt.micmask.inject.MicInjector.setLiveSemis(v)
    }

    fun injectSelfTest() {
        if (_state.value.qqSelfTesting) return
        _state.value = _state.value.copy(qqSelfTesting = true, qqSelfTest = tr("Self-test running, about 10 seconds, don't touch the phone…"))
        com.taocrypt.micmask.inject.MicInjector.selfTest(ctx) { r ->
            _state.value = _state.value.copy(qqSelfTesting = false, qqSelfTest = r)
            refreshInjectState()
        }
    }

    /** latency-help: whether the status line shows latency numbers (off = show "smooth / slow", long-press temporarily shows numbers; numbers are still logged) */
    fun setShowLatNum(on: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_LAT_NUM, on).apply()
        _state.value = _state.value.copy(showLatNum = on)
        L.i("UI show the latency value → $on")
    }

    /** latency-help: "latency too high?" self-check (blocks about 0.6 s, call on an IO thread) */
    fun latencyCheck(): Pair<LatencySnapshot, LatencyReport> {
        val bench = _state.value.liveBench
        val backend = Regex("NPU|NEON|ORT|Compat mode").findAll(bench).map { it.value }.distinct().joinToString("+")
        return LatencyProbe.run(ctx, _state.value.aiTier, backend)
    }

    /** dl-net-hint: when a download failure looks like a network problem, append a line to the error text (and pop a network explainer once, only once per download) */
    private fun dlNetNote(t: Throwable?): String =
        if (com.taocrypt.micmask.repo.DownloadNetHint.failed(t)) tr(" (usually a network issue, not the app)") else ""

    /** round6 (item 9): file voice-conversion / TTS model download failures: network problems pop "download slow or interrupted?", other causes (not in repo, verification failure...) pop "model download failed" + Tencent channel explainer (round7: split base/voice tags by the file being downloaded, see DownloadNetHint.refine) */
    private fun dlFailNote(t: Throwable?, topic: Int): String {
        val n = dlNetNote(t)
        if (n.isEmpty() && t !is java.util.concurrent.CancellationException)
            com.taocrypt.micmask.repo.DownloadNetHint.modelFail(t?.message ?: t?.javaClass?.simpleName ?: tr("Unknown error"), topic)
        return n
    }

    /** Whether already on the system battery-optimization allowlist */
    fun batteryWhitelisted(): Boolean = runCatching {
        (ctx.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).isIgnoringBatteryOptimizations(ctx.packageName)
    }.getOrDefault(false)

    /** Settings page "battery allowlist": first join via Shizuku/root as shell; on failure open the system authorization dialog */
    fun addBatteryWhitelist(done: (Boolean) -> Unit) {
        val pkg = ctx.packageName
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val out = runCatching {
                com.taocrypt.micmask.inject.MicInjector.shellCmd("dumpsys deviceidle whitelist +$pkg; cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow")
            }.getOrElse { "ERR ${it.message}" }
            val ok = batteryWhitelisted()
            L.i("UI battery whitelist: ${if (ok) "added" else "not added"} output=${out.replace('\n', ';').take(200)}")
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                if (!ok) runCatching {
                    ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        android.net.Uri.parse("package:$pkg")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }.onFailure { L.w("UI battery whitelist: failed to open the system dialog: ${it.message}") }
                val vivo = android.os.Build.MANUFACTURER.equals("vivo", true) || android.os.Build.MANUFACTURER.equals("iqoo", true)
                toast(if (ok && vivo) tr("Added to battery whitelist. On vivo, also allow high background power use for MicMask in Settings → Battery → Background power management")
                      else if (ok) tr("Added to battery whitelist") else tr("Please allow ignoring battery optimization in the system dialog"))
                done(ok)
            }
        }
    }

    /** Settings page "compatible recording": effective next time conversion starts */
    fun setRecCompat(on: Boolean) {
        prefs.edit().putBoolean("rec_compat", on).apply()
        com.taocrypt.micmask.inject.MicInjector.recCompat = on
        L.i("UI compatible recording → $on")
        if (com.taocrypt.micmask.inject.MicInjector.liveOn) toast(tr("Takes effect after restarting voice changing"))
    }

    fun recCompat(): Boolean = com.taocrypt.micmask.inject.MicInjector.recCompat

    /** Effective scope: auto-detect / manually select target app */
    fun scopeAuto(): Boolean = com.taocrypt.micmask.inject.MicInjector.scopeAuto
    fun setScopeAuto(on: Boolean) {
        prefs.edit().putBoolean("scope_auto", on).apply()
        com.taocrypt.micmask.inject.MicInjector.scopeAuto = on
        L.i("UI scope → ${if (on) "auto-detect" else "manual"}")
    }

    /** Settings page permission mode: true=normal mode (speaker loudspeaker playback/record-and-convert), false=Shizuku realtime injection */
    fun setNormalMode(normal: Boolean) = setPermMode(PermModePolicy.clampMode(if (normal) 2 else 0)) // fork: normal mode removed, always Shizuku after clamping

    /** Run mode: 0=Shizuku, 1=ROOT, 2=normal. After switching, drop the connected injection service; next start launches it in the new mode */
    fun setPermMode(mode: Int) {
        val effMode = PermModePolicy.clampMode(mode) // fork: normal mode removed, mode 2 clamped to Shizuku
        val inj = com.taocrypt.micmask.inject.MicInjector
        if (inj.liveOn || _state.value.liveOn) { toast(tr("Turn off voice changing before switching modes")); return }
        // Switching from system-permission mode back to Shizuku/ROOT/normal: unregister the injection service in this process first (not entered when not in system-permission mode)
        if (inj.privMode) {
            inj.resetBackend()
            inj.privMode = false
            prefs.edit().putBoolean("priv_mode", false).apply()
            _state.value = _state.value.copy(privMode = false)
            L.i("UI closing the system permission mode")
        }
        val normal = false; val root = effMode == 1 // fork: no normal mode
        if (!normal && root != inj.rootMode) inj.resetBackend()
        prefs.edit().putBoolean("force_normal", normal).apply { if (!normal) putBoolean("root_mode", root) }.apply()
        inj.forceNormal = normal
        if (!normal) inj.rootMode = root
        _state.value = _state.value.copy(forceNormal = normal, rootMode = inj.rootMode)
        L.i("UI permission mode → ${listOf("Shizuku", "ROOT", "normal")[effMode]}")
        if (!normal && !inj.shizukuPermitted()) requestShizuku() else refreshInjectState()
    }

    /** System-permission mode switch (shown in the UI only when the app has been granted MODIFY_AUDIO_ROUTING); turning it off returns to the previous Shizuku/ROOT choice */
    fun setPrivMode(on: Boolean) {
        val inj = com.taocrypt.micmask.inject.MicInjector
        if (inj.liveOn || _state.value.liveOn) { toast(tr("Turn off voice changing before switching modes")); return }
        if (on == inj.privMode) return
        if (on && !inj.privGranted(ctx)) { toast(tr("System permission unavailable: make sure the MicMask system permission module is installed and reboot the phone")); return }
        inj.resetBackend()
        inj.privMode = on
        if (on) inj.forceNormal = false
        prefs.edit().putBoolean("priv_mode", on).apply { if (on) putBoolean("force_normal", false) }.apply()
        _state.value = _state.value.copy(privMode = on, forceNormal = inj.forceNormal)
        L.i("UI system permission mode → ${if (on) "on" else "off"}")
        if (!on && !inj.forceNormal && !inj.shizukuPermitted()) requestShizuku() else refreshInjectState()
    }

    /** alpha.10: "Shizuku not installed" dialog */
    val shizukuMissing = androidx.compose.runtime.mutableStateOf(false)
    /** Whether the official Shizuku package is installed (declared in manifest <queries>); when not running, used to distinguish "not installed" from "not started"; third-party builds / Sui running never reach here */
    private fun shizukuInstalled(): Boolean = runCatching {
        ctx.packageManager.getPackageInfo(com.taocrypt.micmask.inject.ShizukuCompatGate.OFFICIAL_PKG, 0); true
    }.getOrDefault(false)

    fun requestShizuku() {
        if (com.taocrypt.micmask.inject.MicInjector.rootMode) {
            com.taocrypt.micmask.inject.MicInjector.requestShizuku { ok ->
                if (!ok) toast(tr("Couldn't get root. Allow MicMask in Magisk / KernelSU / APatch"))
                android.os.Handler(android.os.Looper.getMainLooper()).post { refreshInjectState() }
            }
            return
        }
        if (!com.taocrypt.micmask.inject.MicInjector.shizukuRunning()) {
            // alpha.10 (user 12-15 16:57): when Shizuku is not installed, show a dialog with a resources-page button; when installed but not started, prompt to start the service as before
            if (!shizukuInstalled()) { L.i("Shizuku authorization: no installed Shizuku detected, showing a dialog guiding to the resource page"); shizukuMissing.value = true }
            else toast(tr("Shizuku isn't running. Open Shizuku and start the service first"))
            refreshInjectState(); return
        }
        com.taocrypt.micmask.inject.MicInjector.requestShizuku(ctx) { ok ->
            L.i("Shizuku authorization result: $ok")
            if (!ok) toast(tr("Shizuku permission denied"))
            android.os.Handler(android.os.Looper.getMainLooper()).post { refreshInjectState() }
        }
        refreshInjectState()
    }

    fun setQqInjectMode(v: Boolean) {
        prefs.edit().putBoolean("qqInjectMode", v).apply()
        VoiceSender.applyRoute(
            if (v) VoiceSender.Route.INJECT
            else if (_state.value.qqHeadsetMode) VoiceSender.Route.HEADSET
            else VoiceSender.Route.SPEAKER
        )
        _state.value = _state.value.copy(qqInjectMode = v)
        if (v && !com.taocrypt.micmask.inject.MicInjector.shizukuGranted()) requestShizuku()
        refreshInjectState()
    }

    fun setQqInjectTarget(pkg: String) {
        val p = pkg.trim()
        prefs.edit().putString("qqInjectTarget", p).apply()
        VoiceSender.injectTarget = p
        _state.value = _state.value.copy(qqInjectTarget = p)
        refreshInjectState()
    }

    /** Switch between "headset as virtual mic" / "phone speaker" */
    fun setQqHeadsetMode(v: Boolean) {
        if (!_state.value.qqInjectMode)
            VoiceSender.applyRoute(if (v) VoiceSender.Route.HEADSET else VoiceSender.Route.SPEAKER)
        prefs.edit().putBoolean("qqHeadsetMode", v).apply()
        _state.value = _state.value.copy(qqHeadsetMode = v)
        refreshHeadsetState()
        L.i("QQ relay route = ${if (v) "headset" else "speaker"}, headset=${VoiceSender.hasHeadset(ctx)}")
    }

    /**
     * **Tap once, play once** (main entry, also the floating ball's behavior).
     *
     * Does not depend on the accessibility service. The user taps once before press-and-hold talking in QQ's foreground.
     */
    fun playPendingNow() {
        VoiceSender.playNow(ctx)
        _state.value = _state.value.copy(
            qqPlaying = VoiceSender.isPlaying,
            qqHeadsetOn = VoiceSender.hasHeadset(ctx),
            qqBlockedByHeadset = VoiceSender.lastBlockedByHeadset,
        )
        // Output device name is resolved asynchronously by VoiceSender; sync once more after 800ms (usually resolved by then)
        getApplication<Application>().let { app ->
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                _state.value = _state.value.copy(qqLastOutput = VoiceSender.lastOutputName)
            }, 800)
        }
    }

    /**
     * Loop loudspeaker playback used when accessibility **automatically** triggers (`QQ_LOOP_SEC` seconds, then auto-stop).
     *
     * ⚠️ Manual actions must not use this; use [playPendingNow] (tap once, play once).
     * Kept because on auto-trigger the user has not switched to QQ yet and needs the sound to last a bit longer.
     */
    fun startQqLoop() {
        VoiceSender.playLoop(ctx, QQ_LOOP_SEC)
        _state.value = _state.value.copy(
            qqPlaying = VoiceSender.isPlaying,
            qqLastOutput = VoiceSender.lastOutputName,
            qqHeadsetOn = VoiceSender.hasHeadset(ctx),
            qqHeadsetName = VoiceSender.headsetName(ctx),
        )
    }

    fun stopQqLoop() {
        VoiceSender.stop()
        _state.value = _state.value.copy(qqPlaying = false)
    }

    /** Whether the floating-window permission has been granted */
    fun canFloat(): Boolean = FloatingPlayService.canDraw(ctx)

    /** Open the system "display over other apps" authorization page */
    fun requestFloatPermission() {
        runCatching {
            ctx.startActivity(
                android.content.Intent(
                    android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    android.net.Uri.parse("package:" + ctx.packageName),
                ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure { L.w("Failed to open the floating-window permission page: ${it.message}") }
    }

    /**
     * Toggle the floating mini window.
     *
     * Without permission do not hard-start (the system silently refuses and the user sees no feedback),
     * push the authorization page out directly instead.
     */
    fun setFloating(on: Boolean) {
        if (on && !canFloat()) {
            _state.value = _state.value.copy(toast = tr("Please grant the \"Display over other apps\" permission first"))
            requestFloatPermission()
            return
        }
        FloatingPlayService.toggle(ctx, on)
        _state.value = _state.value.copy(qqFloating = on)
        L.i("Floating mini window = $on")
    }

    /** Refresh when returning from the authorization page (called from onResume) */
    fun refreshFloatingState() {
        _state.value = _state.value.copy(
            qqFloating = FloatingPlayService.running,
            qqPendingName = VoiceSender.pendingFile?.name,
        )
    }
    // ------------------------------------------------ Commonly used voices (LFU favorites)

    /** Re-read the favorites list (at most 10, most-used first) */
    fun refreshLibrary() {
        _state.value = _state.value.copy(library = TtsLibrary.list(ctx))
    }

    /**
     * Mark "used once" -- called on preview and on setting as pending sending.
     *
     * This is the source of LFU counts: eviction takes the lowest count first, so commonly used ones are not cleared.
     */
    fun touchLibrary(e: TtsLibrary.Entry) {
        TtsLibrary.touch(ctx, e)
        refreshLibrary()
    }

    /** Set one favorite as "pending sending"; the floating ball / settings page plays it */
    fun useLibraryAsPending(e: TtsLibrary.Entry) {
        touchLibrary(e)
        armQqPending(e.file)
        _state.value = _state.value.copy(toast = tr("Set as pending: {0}", e.preview))
    }

    fun deleteLibrary(e: TtsLibrary.Entry) {
        TtsLibrary.remove(ctx, e)
        // If the just-deleted entry was exactly the pending one, unbind it too, so a nonexistent file is not played
        if (VoiceSender.pendingFile?.absolutePath == e.file.absolutePath) {
            VoiceSender.clear()
            _state.value = _state.value.copy(qqPendingName = null)
        }
        refreshLibrary()
    }

    fun clearToast() { _state.value = _state.value.copy(toast = null) }
    fun clearError() { _state.value = _state.value.copy(error = null) }

    // ---------------------------------------------------------------- Recording

    /** Whether RECORD_AUDIO is authorized (the UI layer decides from this whether to request permission first or record directly) */
    fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    fun startRecording() {
        val s = _state.value
        if (s.recording) return
        if (!hasMicPermission()) {
            _state.value = s.copy(error = tr("Microphone permission is required to record"))
            return
        }
        val err = recorder.start()
        if (err != null) _state.value = _state.value.copy(error = err)
    }

    /**
     * Stop recording. What was recorded becomes **both** the conversion input and the default synthesis reference audio --
     * the user records their own voice once and both pages can use it directly.
     */
    fun stopRecording() {
        val s = _state.value
        if (!s.recording) return
        val r = recorder.stop()
        if (r == null) {
            _state.value = s.copy(toast = tr("Recording too short (under 0.3 s), discarded"))
            return
        }
        pending16k = r.samples16k
        pendingSrc = null
        val desc = buildString {
            append(tr("Recording %.1f s · %d Hz · resampled to 16 kHz").format(r.seconds, r.originRate))
            if (r.clipped) append(tr(" · peak is high, may clip"))
            if (r.tooQuiet) append(tr(" · almost silent"))
        }
        L.i("Recording → voice-change input: ${r.file.absolutePath}")
        _state.value = s.copy(
            recording = false,
            recFile = r.file,
            recSeconds = r.seconds,
            recCount = s.recCount + 1,
            srcName = r.file.name,
            srcInfo = desc,
            resultFile = null, fileVcStarted = false,
            error = null,
            toast = when {
                r.tooQuiet -> tr("The recording is mostly noise. Check the microphone and record again")
                r.clipped -> tr("Recording done, but it's loud. Try moving away from the mic")
                else -> tr("Recording done, set as voice changing input")
            },
            ttsRefFile = s.ttsRefFile ?: r.file,
            ttsRefName = s.ttsRefName ?: r.file.name,
        )
    }

    fun cancelRecording() {
        recorder.cancel()
        _state.value = _state.value.copy(recording = false, recElapsedMs = 0L, recLevel = 0f)
    }

    /** Set a previously recorded playback asset as the conversion input (not via the recorder, read the wav directly) */
    fun useRecordingAsInput(f: File) {
        _state.value = _state.value.copy(busy = true, stage = tr("Reading recording"), progress = 0.05f, error = null)
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val raw = Wav.read(f)
                val mono16k = if (raw.sampleRate == AudioIo.TARGET_SR) raw.samples
                else micmask.core.Resampler.convert(raw.samples, raw.sampleRate, AudioIo.TARGET_SR)
                AudioIo.preprocess16k(mono16k)
                pending16k = mono16k
                pendingSrc = null
                _state.value = _state.value.copy(
                    busy = false,
                    srcName = f.name,
                    srcInfo = tr("Recording · %.1f s · %d Hz").format(
                        raw.samples.size.toFloat() / raw.sampleRate, raw.sampleRate
                    ),
                    resultFile = null, fileVcStarted = false,
                )
            } catch (t: Throwable) {
                L.e("Failed to read the recording", t)
                _state.value = _state.value.copy(busy = false, error = tr("Failed to read recording: {0}", t.message))
            }
        }
    }

    fun listRecordings(): List<File> = AudioIo.listWavs(ctx, "recordings")

    /** Import audio into recording history via a file picker (decode to 16k wav, store in recordings/) */
    fun importRecordings(uris: List<Uri>) {
        if (uris.isEmpty()) return
        _state.value = _state.value.copy(busy = true, stage = tr("Importing audio"), progress = 0.02f, error = null)
        viewModelScope.launch(Dispatchers.Default) {
            var ok = 0; val fail = mutableListOf<String>()
            uris.forEachIndexed { i, u ->
                val nm = runCatching { AudioIo.displayName(ctx, u) }.getOrDefault("")
                _state.value = _state.value.copy(srcLoading = tr("Importing {0}/{1} · {2}", i + 1, uris.size, nm), progress = i.toFloat() / uris.size)
                runCatching {
                    val d = AudioIo.decodeTo16k(ctx, u)
                    val base = d.sourceName.substringBeforeLast('.').replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").take(40).ifBlank { "audio" }
                    var name = "imp_$base"; var k = 1
                    while (File(AudioIo.recordingsDir(ctx), "$name.wav").exists()) name = "imp_${base}_${++k}"
                    AudioIo.saveLocalWav(ctx, d.samples, 16000, "recordings", name, normalize = false)
                    ok++
                }.onFailure { L.e("Failed to import the recording $u", it); fail += AudioIo.displayName(ctx, u) }
                _state.value = _state.value.copy(progress = (i + 1f) / uris.size)
            }
            L.i("Imported historical recordings $ok/${uris.size}")
            _state.value = _state.value.copy(busy = false, srcLoading = null, recCount = listRecordings().size,
                toast = tr("Imported {0} to recording history", ok) + if (fail.isNotEmpty()) tr(", {0} failed: {1}", fail.size, fail.joinToString("、")) else "")
        }
    }

    /** Delete recording history (multi-select); deleting the current recording falls back to the newest one */
    fun deleteRecordings(files: Collection<File>): Int {
        val n = files.count { it.delete() }
        val all = AudioIo.listWavs(ctx, "recordings")
        val s = _state.value
        _state.value = s.copy(recCount = all.size,
            recFile = s.recFile?.takeIf { it.exists() },
            ttsRefFile = s.ttsRefFile?.takeIf { it.exists() },
            ttsRefName = if (s.ttsRefFile?.exists() == false) null else s.ttsRefName,
            toast = tr("Deleted {0} recordings", n))
        if (_state.value.recFile == null) restoreLastRecording()
        L.i("Deleted $n recordings, ${all.size} remaining")
        return n
    }

    private fun restoreLastRecording() {
        val all = AudioIo.listWavs(ctx, "recordings")
        val latest = all.firstOrNull() ?: return
        _state.value = _state.value.copy(
            recFile = latest,
            recCount = all.size,
            recSeconds = try {
                val d = Wav.read(latest)
                d.samples.size.toFloat() / d.sampleRate
            } catch (_: Throwable) {
                0f
            },
            ttsRefFile = _state.value.ttsRefFile ?: latest,
            ttsRefName = _state.value.ttsRefName ?: latest.name,
        )
    }

    // ---------------------------------------------------------------- Synthesis (GPT-SoVITS)

    fun refreshTtsModels() {
        // On first call, unpack the text frontend bundled in the APK (symbols/syl/charmap/poly/phrases/p2s/
        // bert_vocab) and the 4 reference-feature .refbin files into the working directory. Missing tables -> G2P all UNK;
        // missing refbin -> empty emotion list, synthesis unavailable.
        val unpacked = TtsAssetStore.unpackTextAssets(ctx)
        if (unpacked > 0) L.i("First-time unpacking of TTS text resources, $unpacked files")

        val st = TtsAssetStore.status(ctx)
        val refs = TtsAssetStore.refsReady(ctx)
        _state.value = _state.value.copy(
            ttsDir = TtsAssetStore.dir(ctx).absolutePath,
            ttsModelItems = st.items,
            ttsReady = st.ready && refs.isNotEmpty(),
            ttsMissing = st.missing,
            ttsRefsReady = refs,
            ttsEmotion = _state.value.ttsEmotion.let { e ->
                if (e in refs) e else (refs.firstOrNull() ?: "calm")
            },
        )
        val assetsOk = TtsAssetStore.assetsReady(ctx)
        L.i("refreshTtsModels ready=${st.ready} assets=$assetsOk refs=$refs " +
            "missing=${st.missing} total models ${"%.1f".format(st.totalMb)} MB")
    }

    fun setTtsEmotion(emo: String) {
        if (emo !in RefFeatureStore.EMOTIONS) return
        L.i("TTS emotion switch -> $emo (${RefFeatureStore.LABELS[emo]})")
        _state.value = _state.value.copy(ttsEmotion = emo)
    }

    fun setTtsText(v: String) { _state.value = _state.value.copy(ttsText = v) }
    fun setTtsRefText(v: String) { _state.value = _state.value.copy(ttsRefText = v) }

    fun setTtsLang(v: String) {
        prefs.edit().putString("ttsLang", v).apply()
        _state.value = _state.value.copy(ttsLang = v)
    }

    fun setTtsSpeed(v: Float) {
        prefs.edit().putFloat("ttsSpeed", v).apply()
        _state.value = _state.value.copy(ttsSpeed = v)
    }

    fun setTtsTemperature(v: Float) {
        prefs.edit().putFloat("ttsTemperature", v).apply()
        _state.value = _state.value.copy(ttsTemperature = v)
    }

    fun setTtsTopK(v: Int) {
        prefs.edit().putInt("ttsTopK", v).apply()
        _state.value = _state.value.copy(ttsTopK = v)
    }

    fun setTtsTopP(v: Float) {
        prefs.edit().putFloat("ttsTopP", v).apply()
        _state.value = _state.value.copy(ttsTopP = v)
    }

    fun setTtsRepetition(v: Float) {
        prefs.edit().putFloat("ttsRepetition", v).apply()
        _state.value = _state.value.copy(ttsRepetition = v)
    }

    /** Text-to-speech: restore speaking rate and advanced sampling parameters to defaults (tone untouched) */
    fun resetTtsParams() {
        prefs.edit().remove("ttsSpeed").remove("ttsTemperature").remove("ttsTopK").remove("ttsTopP").remove("ttsRepetition").apply()
        _state.value = _state.value.copy(ttsSpeed = 1.0f, ttsTemperature = 1.0f, ttsTopK = 15, ttsTopP = 1.0f, ttsRepetition = 1.35f)
    }

    /** Use the newest entry in the recording directory as reference audio */
    fun useLatestRecordingAsRef() {
        val f = listRecordings().firstOrNull()
        if (f == null) {
            _state.value = _state.value.copy(error = tr("No recordings yet. Record one on the Voice Changing page first"))
            return
        }
        _state.value = _state.value.copy(ttsRefFile = f, ttsRefName = f.name, toast = tr("Reference audio set to {0}", f.name))
    }

    /** Pick a file as reference audio (copy into the tts_ref directory, unify sample rate to 16k) */
    fun importTtsRef(uri: Uri) {
        _state.value = _state.value.copy(ttsBusy = true, ttsStage = tr("Preparing reference audio"), ttsProgress = 0.1f, error = null)
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val d = AudioIo.decodeTo16k(ctx, uri)
                val name = "ref_" + SimpleDateFormat("MMdd_HHmmss", Locale.US).format(Date())
                val f = AudioIo.saveLocalWav(ctx, d.samples, AudioIo.TARGET_SR, "tts_ref", name, normalize = false)
                _state.value = _state.value.copy(
                    ttsBusy = false, ttsStage = "", ttsProgress = 0f,
                    ttsRefFile = f, ttsRefName = f.name,
                    toast = tr("Reference audio imported (%.1f s)").format(d.samples.size / 16000f),
                )
            } catch (t: Throwable) {
                L.e("Failed to import the reference audio", t)
                _state.value = _state.value.copy(ttsBusy = false, ttsStage = "", error = tr("Failed to import reference audio: {0}", t.message))
            }
        }
    }

    /**
     * Synthesize speech: pre-validation -> run TtsEngine in the background -> write result to disk -> load as "pending sending".
     *
     * Validation order is deliberately before launching the coroutine, because these three are what users hit most easily:
     * (1) no text entered (2) model not ready (3) reference features not placed.
     * Prompting directly is far easier to diagnose than throwing after the coroutine starts.
     *
     * ⚠️ The AR loop takes tens of seconds to two minutes on a real device and **must have a progress callback** (see runSynthesis's
     * onStep). Early versions had no callback, the progress bar stayed stuck at 30%, and users reported exactly "hang/crash".
     */
    fun synthesizeTts() {
        val s = _state.value
        if (s.ttsBusy) return

        if (s.ttsText.isBlank()) {
            _state.value = s.copy(error = tr("Enter the text to synthesize first"))
            return
        }
        if (s.ttsMissing.isNotEmpty()) {
            _state.value = s.copy(
                error = tr("Synthesis model not ready, missing: ") + s.ttsMissing.joinToString("、") +
                    tr("\nPut them in {0}", s.ttsDir)
            )
            return
        }
        if (s.ttsRefsReady.isEmpty()) {
            _state.value = s.copy(
                error = tr("No reference features yet. Put ref_*.refbin into {0}/ref/ and retry", s.ttsDir)
            )
            return
        }

        val emo = s.ttsEmotion
        val text = s.ttsText.trim()
        _state.value = s.copy(
            ttsBusy = true, ttsLog = "", error = null, ttsResultFile = null,
            ttsStage = tr("Loading engine…"), ttsProgress = 0f,
            ttsArSteps = 0, ttsMsPerStep = 0.0, ttsRms = 0f,
        )

        viewModelScope.launch {
            try {
                val out = withContext(Dispatchers.Default) { runSynthesis(text, emo) }
                val (file, info) = out
                // On synthesis success, load as "pending sending" so QQ recording auto-plays it out loud
                armQqPending(file)
                // Also collect into "commonly used voices" favorites: one synthesis takes tens of seconds, and without keeping it one must rerun
                TtsLibrary.add(ctx, file, text, emo)
                refreshLibrary()
                BeaconHub.event("tts", mapOf("sec" to info.seconds.toInt(), "chars" to text.length))
                _state.value = _state.value.copy(
                    ttsBusy = false, ttsResultFile = file, ttsResultSeconds = info.seconds,
                    ttsElapsedMs = info.totalMs, ttsStage = tr("Done"),
                    ttsProgress = 1f, ttsLog = info.log,
                    ttsArSteps = info.steps, ttsMsPerStep = info.msPerStep,
                    ttsRms = info.rms, toast = tr("Synthesis complete (%s)").format(
                        RefFeatureStore.LABELS[emo]?.let { tr(it) } ?: emo),
                )
            } catch (t: Throwable) {
                L.e("Synthesis failed", t)
                // Include the exception class name: G2P-empty, ONNX shape mismatches and OOM are hard to tell apart from the message alone
                val kind = t.javaClass.simpleName
                _state.value = _state.value.copy(
                    ttsBusy = false, ttsStage = tr("Failed"),
                    error = tr("Synthesis failed ({0}): {1}", kind, t.message ?: tr("No details")),
                )
            }
        }
    }

    private class SynthInfo(
        val seconds: Float, val totalMs: Long, val steps: Int,
        val msPerStep: Double, val rms: Float, val log: String,
    )

    /** The actual synthesis flow (background thread): G2P -> BERT -> encoder -> AR -> vits */
    private fun runSynthesis(text: String, emo: String): Pair<File, SynthInfo> {
        val t0 = System.currentTimeMillis()
        val sb = StringBuilder()

        // Load the engine on demand (615 MB model, do not want to slow startup)
        var e = ttsEngine
        if (e == null || !e.loaded) {
            runCatching { e?.close() }
            val ne = TtsEngine(TtsAssetStore.dir(ctx), TtsAssetStore.dir(ctx))
            val info = ne.load(threads = 4)
            sb.append(tr("Engine load: ")).append(info).append('\n')
            L.i("TtsEngine $info")
            if (!ne.loaded) {
                ne.close()
                error(tr("TTS engine failed to load: {0}", info))
            }
            ttsEngine = ne
            e = ne
        }
        _state.value = _state.value.copy(ttsStage = tr("Reading reference features…"), ttsProgress = 0.1f)

        val ref = RefFeatureStore.load(ctx, emo)
            ?: error(tr("Failed to read reference features: ref_{0}.refbin", emo))
        val refText = RefFeatureStore.REF_TEXTS[emo] ?: ""

        _state.value = _state.value.copy(
            ttsStage = tr("Inferring (AR loop)…"), ttsProgress = 0.3f)

        // ⚠️ onStep must be passed: the AR loop takes tens of seconds to two minutes on a real device,
        // without callbacks the progress bar stays at one value and users see "tapped but nothing happened",
        // easily mistaken for "hang / synthesis failure / crash".
        val tAr = System.currentTimeMillis()
        val (audio, tm) = e!!.synthesize(
            text = text,
            refText = refText,
            ref = ref.feat,
            temperature = _state.value.ttsTemperature,
            topK = _state.value.ttsTopK,
            topP = _state.value.ttsTopP,
            repetition = _state.value.ttsRepetition,
            minSteps = 45,
            onStep = { step ->
                // AR length is unknown, use "steps run" for progressive progress (each step advances at most to 90%)
                val p = (0.3f + 0.6f * (1f - kotlin.math.exp(-step / 60f))).coerceAtMost(0.9f)
                // Log one line every 10 steps: when the UI has no progress bar, logcat alone can confirm "alive and running"
                if (step % 10 == 0) {
                    L.i("tts> AR step %d, %.1f s elapsed".format(step, (System.currentTimeMillis() - tAr) / 1000f))
                }
                _state.value = _state.value.copy(
                    ttsStage = tr("Inferring (AR step %d, %.0f s)…").format(
                        step, (System.currentTimeMillis() - tAr) / 1000f),
                    ttsProgress = p,
                    ttsArSteps = step,
                )
            },
        )

        sb.append("G2P %d ms\n".format(tm.g2pMs))
        sb.append("BERT %d ms\n".format(tm.bertMs))
        sb.append("encoder %d ms\n".format(tm.encoderMs))
        sb.append("prefill %d ms\n".format(tm.prefillMs))
        sb.append(tr("AR %d steps %.1f ms/frame total %d ms\n").format(
            tm.arSteps, tm.msPerStep(), tm.arMs))
        sb.append("vits %d ms\n".format(tm.vitsMs))
        sb.append(tr("Total %d ms\n").format(tm.totalMs))

        // Normalize against clipping, then write to disk
        var peak = 0f
        for (v in audio) if (abs(v) > peak) peak = abs(v)
        val gain = if (peak > 0.999f) 0.999f / peak else 1f
        var sq = 0.0
        for (i in audio.indices) {
            audio[i] *= gain
            sq += audio[i].toDouble() * audio[i]
        }
        val rms = Math.sqrt(sq / audio.size).toFloat()
        sb.append(tr("Peak %.4f gain %.3f rms %.5f\n").format(peak, gain, rms))

        if (peak > 0.999f) {
            L.w("Synthesis clipping (peak %.4f), normalized by %.3f".format(peak, gain))
        }

        val stamp = SimpleDateFormat("MMdd_HHmmss", Locale.US).format(Date())
        // saveLocalWav internally normalizes once more (preprocess16k),
        // so pass normalize=false here and control gain oneself, otherwise double scaling masks the true rms.
        val f = AudioIo.saveLocalWav(
            ctx, audio, TtsEngine.SAMPLE_RATE, "tts", "tts_${emo}_$stamp",
            normalize = false,
        )
        sb.append(tr("Output ")).append(f.absolutePath).append('\n')

        val totalMs = System.currentTimeMillis() - t0
        sb.append(tr("Wall clock %d ms").format(totalMs))

        return f to SynthInfo(
            seconds = audio.size.toFloat() / TtsEngine.SAMPLE_RATE,
            totalMs = totalMs, steps = tm.arSteps, msPerStep = tm.msPerStep(),
            rms = rms, log = sb.toString(),
        )
    }

    /** Cancel loading: close the file voice-conversion engine to free memory (not allowed while converting) */
    fun unloadEngine() {
        if (_state.value.busy || _state.value.loadingEngine) { _state.value = _state.value.copy(toast = tr("Converting, release after it finishes")); return }
        val e = engine ?: run { _state.value = _state.value.copy(engineLoaded = false); return }
        engine = null
        _state.value = _state.value.copy(engineLoaded = false, engineLog = "", toast = tr("Model memory released"))
        viewModelScope.launch(Dispatchers.Default) { runCatching { e.close() }.onFailure { L.e("Failed to release the model", it) }; System.gc() }
        L.i("File voice-change model unloaded")
    }

    fun loadEngine() {
        if (_state.value.loadingEngine) return
        _state.value = _state.value.copy(loadingEngine = true, engineLog = "", error = null)
        viewModelScope.launch(Dispatchers.Default) {
            try {
                ModelStore.ensureExtractedFromAssets(ctx)
                val e = engine ?: VcEngine(ModelStore.candidateDirs(ctx)).also { engine = it }
                e.load(
                    withIndex = _state.value.useIndex,
                    threads = _state.value.threads,
                    onLog = { line ->
                        _state.value = _state.value.copy(engineLog = _state.value.engineLog + line + "\n")
                    },
                )
                _state.value = _state.value.copy(
                    loadingEngine = false, engineLoaded = true,
                    engineLog = _state.value.engineLog + tr("Model loaded\n"),
                )
            } catch (t: Throwable) {
                L.e("loadEngine failed", t)
                _state.value = _state.value.copy(
                    loadingEngine = false,
                    error = tr("Model load failed: {0}", t.message),
                )
            }
        }
    }

    // ---------------------------------------------------------------- Input path

    private val audioExts = setOf("wav", "mp3", "m4a", "aac", "flac", "ogg")

    /** Scan audio files in the app private directory (external first), sorted by name */
    fun scanImportableAudio(): List<File> {
        val roots = listOfNotNull(ctx.getExternalFilesDir(null), ctx.filesDir)
        return roots.asSequence()
            .flatMap { d -> d.listFiles()?.asSequence() ?: emptySequence() }
            .filter { it.isFile && it.extension.lowercase() in audioExts }
            .sortedBy { it.name }
            .toList()
    }

    /**
     * File-picker-free import: drop wav/mp3 into the app private directory and load with one tap.
     * Used by both emulator / real-device automation.
     */
    fun importFromDir() {
        val found = scanImportableAudio()
        L.i("importFromDir candidates ${found.size}: " + found.joinToString(", ") { it.name })
        val f = found.firstOrNull()
        if (f == null) {
            val hint = ctx.getExternalFilesDir(null)?.absolutePath ?: ctx.filesDir.absolutePath
            _state.value = _state.value.copy(error = tr("No audio found in the app folder; put wav/mp3 files in {0}", hint))
            return
        }
        pickAudio(Uri.fromFile(f))
    }

    /**
     * Files arriving via share / open-with (round10: the share menu merged into one "Import into MicMask", dispatched by extension inside the app):
     *  .mim3 -> import sound pack; model files (zip / pth / onnx / index / bin) -> model import;
     *  ordinary audio (mp3 / wav / m4a / ogg / flac etc., or MIME starting with audio/) -> dialog choosing "file voice conversion / import local audio / add to sound pack"; others prompt as unrecognizable.
     * toSfx: entry marker of the old .SfxImport alias (deleted), kept for compatibility: when true, audio goes straight into a sound pack without asking.
     * Returns the page to open ("@sfx" = sound-effects page, "file" = file voice conversion), null = do not navigate (including waiting for the user's dialog choice)
     */
    fun handleShared(uris: List<Uri>, toSfx: Boolean = false): String? {
        fun nameOf(u: Uri) = (runCatching { AudioIo.displayName(ctx, u) }.getOrNull() ?: u.lastPathSegment ?: "").lowercase()
        val names = uris.associateWith { nameOf(it) }
        fun ext(u: Uri) = names[u]!!.substringAfterLast('.', "").substringBefore('?')
        val mim3 = uris.filter { ext(it) == "mim3" || SoundBoard.isMim3(ctx, it) }
        val models = (uris - mim3.toSet()).filter { ext(it) in SHARE_MODEL_EXT }
        val audio = (uris - mim3.toSet() - models.toSet()).filter { u ->
            ext(u) in SHARE_AUDIO_EXT || (ext(u) !in SHARE_KNOWN_OTHER && runCatching { ctx.contentResolver.getType(u) }.getOrNull()?.startsWith("audio/") == true)
        }
        val unknown = uris - mim3.toSet() - models.toSet() - audio.toSet()
        L.i("Share import: sound pack ${mim3.size}, models ${models.size}, audio ${audio.size}, unrecognized ${unknown.size} (${names.values.joinToString().take(200)})")
        if (unknown.isNotEmpty()) toast(tr("Unrecognized: {0}. Supported: .mim3 sound packs, model files (zip / pth / onnx / index) and common audio (mp3 / wav / m4a / ogg / flac, etc.)",
            unknown.joinToString("、") { names[it]!!.ifEmpty { it.lastPathSegment ?: "?" } }.take(120)))
        var route: String? = null
        if (mim3.isNotEmpty()) { setSfxTab(0); importSounds(mim3, fx = true); route = "@sfx" }
        if (models.isNotEmpty()) importModelFiles(models)
        if (audio.isNotEmpty()) {
            if (toSfx) { setSfxTab(0); importToGroup(audio, tr("My sounds")); return "@sfx" }
            _state.value = _state.value.copy(shareAudioAsk = audio)
            return null
        }
        return route
    }

    /** round10: ordinary audio shared in; the user chose its destination in a dialog. toFile=true -> file voice conversion (first file only), false -> add to sound pack "my sounds"; returns the page to open */
    fun shareAudioChoose(toFile: Boolean?): String? {
        val audio = _state.value.shareAudioAsk
        _state.value = _state.value.copy(shareAudioAsk = emptyList())
        if (audio.isEmpty() || toFile == null) { if (audio.isNotEmpty()) L.i("Share audio: user canceled"); return null }
        L.i("Share audio ${audio.size} → ${if (toFile) "file voice change" else "added to the sound pack"}")
        if (!toFile) { setSfxTab(0); importToGroup(audio, tr("My sounds")); return "@sfx" }
        if (_state.value.busy) { _state.value = _state.value.copy(toast = tr("Converting; share the audio again when it's done")); return null }
        pickAudio(audio.first())
        if (audio.size > 1) _state.value = _state.value.copy(toast = tr("Only one clip at a time; opened the first one"))
        return "file"
    }

    /** Ordinary audio shared in -> import as "local audio" (2.1.1-alpha.27): copy to the private directory then decode, name from the file name; returns the page to open */
    fun shareAudioToLocal(): String? {
        val audio = _state.value.shareAudioAsk
        _state.value = _state.value.copy(shareAudioAsk = emptyList())
        if (audio.isEmpty()) return null
        if (_state.value.sfxBusy.isNotEmpty()) { _state.value = _state.value.copy(toast = tr("An import is in progress; share again when it finishes")); return null }
        L.i("Share audio ${audio.size} → local audio")
        setSfxTab(1)
        viewModelScope.launch {
            var ok = 0; val fails = ArrayList<String>()
            audio.forEachIndexed { i, u ->
                _state.value = _state.value.copy(sfxBusy = tr("Importing {0}/{1}…", i + 1, audio.size))
                kotlinx.coroutines.withContext(Dispatchers.IO) { runCatching { SoundBoard.importShared(ctx, u, SoundBoard.PACK_LOCAL) } }
                    .onSuccess { ok++ }.onFailure { L.e("Failed to import the share audio to local audio", it); fails += it.message ?: it.javaClass.simpleName }
            }
            _state.value = _state.value.copy(sfxBusy = "", sounds = SoundBoard.list(ctx),
                toast = if (ok == 0) tr("Import failed: {0}", fails.firstOrNull() ?: tr("Unknown error"))
                        else tr("Imported {0} into Local audio", ok) + if (fails.isNotEmpty()) tr(", {0} failed: {1}", fails.size, fails.first()) else "")
        }
        return "@sfx"
    }

    /** QQ / WeChat voice is SILK-encoded (file header #!SILK_V3, WeChat prepends one extra 0x02) and system decoders do not recognize it */
    private fun isSilk(uri: Uri): Boolean = runCatching {
        ctx.contentResolver.openInputStream(uri)?.use { s ->
            val b = ByteArray(12); val n = s.read(b)
            n > 0 && String(b, 0, n, Charsets.ISO_8859_1).contains("#!SILK")
        } ?: false
    }.getOrDefault(false)

    fun pickAudio(uri: Uri) {
        val nm = runCatching { AudioIo.displayName(ctx, uri) }.getOrNull() ?: uri.lastPathSegment ?: ""
        if (isSilk(uri)) {
            L.w("The selection is a SILK voice message (QQ/WeChat), the system cannot decode it: $nm")
            _state.value = _state.value.copy(error = tr("This is a QQ/WeChat SILK voice file, which Android can't decode. Convert it to mp3/wav with a SILK tool first, or use recording/real-time mode."))
            return
        }
        _state.value = _state.value.copy(busy = true, stage = tr("Decoding audio"), progress = 0.02f, error = null, resultFile = null, fileVcStarted = false, srcLoading = nm)
        viewModelScope.launch(Dispatchers.Default) {
            try {
                // Check duration before decoding: whole-segment conversion memory grows linearly with duration; block overlong audio directly instead of waiting in vain for decoding
                AudioIo.probeDurationSec(ctx, uri)?.let { sec ->
                    if (sec > MAX_FILE_SEC) {
                        L.w("File too long, %.0f s (limit %d s), not decoded".format(sec, MAX_FILE_SEC))
                        _state.value = _state.value.copy(busy = false, srcLoading = null, error = tr("Audio too long ({0} s). File conversion is limited to {1} s — trim it first", sec.toInt(), MAX_FILE_SEC))
                        return@launch
                    }
                }
                val d = AudioIo.decodeTo16k(ctx, uri)
                pendingSrc = uri
                pending16k = d.samples
                val sec = d.samples.size / 16000f
                L.i("Decode done: ${d.sourceName}, original ${d.originRate}Hz -> 16k, ${d.samples.size} samples (%.2f s)".format(sec))
                _state.value = _state.value.copy(
                    busy = false, srcLoading = null,
                    srcName = d.sourceName,
                    srcInfo = tr("Original {0} Hz · %.1f s · resampled to 16 kHz", d.originRate).format(sec),
                )
            } catch (t: Throwable) {
                L.e("Audio decode failed", t)
                _state.value = _state.value.copy(busy = false, srcLoading = null, error = tr("Audio decoding failed: {0}", t.message))
            }
        }
    }

    /** Use an already-decoded 16k audio segment (for emulator/testing injection) */
    fun setPreparedAudio(name: String, samples16k: FloatArray) {
        pending16k = samples16k
        _state.value = _state.value.copy(
            srcName = name,
            srcInfo = tr("Injected 16 kHz audio · %.1f s").format(samples16k.size / 16000f),
            resultFile = null, fileVcStarted = false, error = null,
        )
    }

    fun convert() {
        val audio = pending16k
        if (audio == null) {
            _state.value = _state.value.copy(error = tr("Select some audio first"))
            return
        }
        if (!_state.value.engineLoaded) {
            _state.value = _state.value.copy(error = tr("Model not loaded yet, load it on the Models page first"))
            return
        }
        val s = _state.value
        if (s.busy) return
        _state.value = s.copy(busy = true, stage = tr("Preparing"), progress = 0f, error = null, resultFile = null, fileVcStarted = true)
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val cfg = RvcConfig(
                    outSampleRate = 40000,
                    pitchShift = s.pitchShift,
                    indexRate = if (s.useIndex) s.indexRate else 0f,
                    protect = s.protect,
                    sid = s.sid,
                    overlapFrames = s.overlap,
                    topK = 8,
                    seed = System.nanoTime(),
                )
                val t0 = System.currentTimeMillis()
                fileCancel = false
                FileVcService.start(ctx, s.srcName ?: "", { fileCancel = true; FileVcService.update(ctx, tr("Cancelling…"), -1f) })
                val out = try { convertSegmented(audio, cfg) } finally { FileVcService.stop(ctx) }
                val ms = System.currentTimeMillis() - t0
                val stamp = SimpleDateFormat("MMdd_HHmmss", Locale.US).format(Date())
                val base = (s.srcName ?: "audio").substringBeforeLast('.') + "_micmask_$stamp"
                val saved = AudioIo.saveWav(ctx, out, 40000, base)
                AudioIo.pruneOutputs(ctx, MAX_RESULTS).let { if (it > 0) L.i("Result history over $MAX_RESULTS entries, deleted the oldest $it (in-app copies)") }
                val srcSec = audio.size / 16000f
                BeaconHub.event("file_vc", mapOf("sec" to srcSec.toInt(), "ms" to ms))
                L.i("Done: output ${out.size} samples @40k, file ${saved.file.absolutePath}, took ${ms}ms, RTF=${"%.3f".format(ms / 1000.0 / srcSec)}")
                _state.value = _state.value.copy(
                    busy = false, stage = "", progress = 1f,
                    resultFile = saved.file,
                    resultDisplay = saved.displayPath,
                    resultSeconds = out.size / 40000f,
                    elapsedMs = ms,
                    toast = tr("Conversion done (%.2f s of audio took %.1f s, RTF=%.2f)").format(
                        srcSec, ms / 1000.0, ms / 1000.0 / srcSec
                    ),
                )
            } catch (t: FileVcCancelled) {
                L.i("File voice change canceled")
                _state.value = _state.value.copy(busy = false, stage = "", fileVcStarted = false, toast = tr("Conversion cancelled"))
            } catch (t: Throwable) {
                L.e("Conversion failed", t)
                _state.value = _state.value.copy(
                    busy = false, stage = "", fileVcStarted = false,
                    error = tr("Conversion failed: {0}", t.message),
                )
            }
        }
    }

    private class FileVcCancelled : RuntimeException("cancelled")
    @Volatile private var fileCancel = false
    fun cancelFileVc() { if (_state.value.busy && _state.value.fileVcStarted) { fileCancel = true; _state.value = _state.value.copy(stage = tr("Cancelling…")) } }

    /**
     * Long-audio segmentation (borrowed from RVC WebUI / mobile-rvc): about every 30 s, find the quietest 10 ms within +/-5 s and cut there,
     * each segment carries 0.5 s of context on both sides for inference, output is trimmed proportionally then spliced. Memory grows only with a single segment, progress can be shown per segment and cancelled midway.
     */
    private fun convertSegmented(audio: FloatArray, cfg: RvcConfig): FloatArray {
        val sr = 16000
        val cuts = quietCuts(audio, sr)
        val bounds = listOf(0) + cuts + listOf(audio.size)
        val n = bounds.size - 1
        if (n > 1) L.i("File voice change split into $n segments, cut point(s)=${cuts.joinToString { "%.1f".format(it / sr.toFloat()) }}")
        val pad = sr / 2
        val parts = ArrayList<FloatArray>(n)
        for (k in 0 until n) {
            if (fileCancel) throw FileVcCancelled()
            val a = bounds[k]; val b = bounds[k + 1]
            val a0 = maxOf(0, a - pad); val b1 = minOf(audio.size, b + pad)
            val seg = audio.copyOfRange(a0, b1)
            val label = if (n > 1) tr("Segment {0}/{1}", k + 1, n) + " · " else ""
            val out = engine!!.convert(seg, cfg) { stage, pct ->
                if (fileCancel) throw FileVcCancelled()
                val p = (k + pct) / n
                _state.value = _state.value.copy(stage = label + stage, progress = p)
                FileVcService.update(ctx, label + stage, p)
            }
            val ratio = out.size.toDouble() / seg.size
            val s0 = ((a - a0) * ratio).toInt().coerceIn(0, out.size)
            val e0 = (out.size - ((b1 - b) * ratio).toInt()).coerceIn(s0, out.size)
            parts += out.copyOfRange(s0, e0)
        }
        if (parts.size == 1) return parts[0]
        val total = FloatArray(parts.sumOf { it.size }); var o = 0
        for (pt in parts) { System.arraycopy(pt, 0, total, o, pt.size); o += pt.size }
        return total
    }

    /** Within +/-5 s of each ~30 s point, find the position minimizing the absolute-value sum over a 20 ms window (10 ms steps) */
    private fun quietCuts(a: FloatArray, sr: Int, segSec: Int = 30, querySec: Int = 5): List<Int> {
        val seg = segSec * sr; val q = querySec * sr
        if (a.size <= seg + q) return emptyList()
        val pre = DoubleArray(a.size + 1); for (i in a.indices) pre[i + 1] = pre[i] + kotlin.math.abs(a[i])
        val half = sr / 100; val step = sr / 100
        val cuts = ArrayList<Int>(); var last = 0; var pos = seg
        while (pos < a.size - q) {
            val lo = maxOf(pos - q, last + 5 * sr, half); val hi = minOf(pos + q, a.size - sr, a.size - half)
            if (lo >= hi) break
            var best = lo; var bv = Double.MAX_VALUE; var i = lo
            while (i <= hi) { val v = pre[i + half] - pre[i - half]; if (v < bv) { bv = v; best = i }; i += step }
            cuts += best; last = best; pos = best + seg
        }
        return cuts
    }

    // ---------------------------------------------------------------- Result history / export

    fun listResults(): List<File> = AudioIo.listOutputs(ctx)

    /** Pick an entry from history as the current result (can preview, feed the mic, export) */
    fun useResult(f: File) {
        val sec = runCatching { Wav.read(f).let { it.samples.size.toFloat() / it.sampleRate } }.getOrDefault(0f)
        _state.value = _state.value.copy(resultFile = f, resultDisplay = f.name, resultSeconds = sec, elapsedMs = 0L)
    }

    fun deleteResults(fs: Set<File>) {
        fs.forEach { it.delete() }
        if (_state.value.resultFile in fs) _state.value = _state.value.copy(resultFile = null)
        _state.value = _state.value.copy(toast = tr("Deleted {0}", fs.size))
    }

    /** Export: wav as-is, m4a via system AAC encoding; both stored in "Music/MicMask" */
    fun exportResult(f: File, m4a: Boolean) {
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val src = if (m4a) File(AudioIo.outputDir(ctx), f.nameWithoutExtension + ".m4a").also { dst ->
                    if (!dst.exists()) { val t = System.currentTimeMillis(); AudioIo.encodeM4a(f, dst); L.i("Exported m4a ${dst.length() shr 10}KB, took ${System.currentTimeMillis() - t}ms") }
                } else f
                val where = AudioIo.copyToMusic(ctx, src, if (m4a) "audio/mp4" else "audio/wav") ?: src.absolutePath
                _state.value = _state.value.copy(toast = tr("Exported to {0}", where))
            } catch (t: Throwable) {
                L.e("Export failed", t)
                _state.value = _state.value.copy(error = tr("Export failed: {0}", t.message))
            }
        }
    }

    /** System sharing (send to QQ / WeChat etc.) */
    fun shareResult(f: File) {
        runCatching {
            val uri = androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
            val i = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = if (f.extension == "m4a") "audio/mp4" else "audio/wav"
                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            ctx.startActivity(android.content.Intent.createChooser(i, tr("Share")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { L.e("Share failed", it); _state.value = _state.value.copy(error = tr("Share failed: {0}", it.message)) }
    }

    // ---------------------------------------------------------------- Debug path

    /**
     * DEBUG only: headset loopback self-test.
     *
     * Triggered by a `LOOPTEST` file in the external private directory; audio to play is line 2 of `qq_pending.txt`.
     * Results are written to `looptest_result.txt` (Chinese logs garble in PowerShell, hence on disk).
     *
     * Purpose: verify "whether sound played by the headset speaker can be picked back up by the headset mic" --
     * the sole precondition for the Bluetooth-headset-as-virtual-mic approach.
     */
    private fun loopTestIfRequested() {
        if (!BuildConfig.DEBUG) return
        val ext = ctx.getExternalFilesDir(null) ?: return
        if (!File(ext, "LOOPTEST").exists()) return
        L.i("=== LOOPTEST triggered ===")
        viewModelScope.launch(Dispatchers.Default) {
            val out = File(ext, "looptest_result.txt")
            try {
                // Find audio to play: line 2 of qq_pending.txt, or the newest wav in the output directory
                val wav = runCatching {
                    val pf = File(ext, "qq_pending.txt")
                    val lines = if (pf.exists()) pf.readText().split("\n") else emptyList()
                    val p = lines.getOrNull(1)?.trim().orEmpty()
                    if (p.isNotEmpty() && File(p).exists()) File(p) else null
                }.getOrNull() ?: File(ext, "output").listFiles()
                    ?.filter { it.extension == "wav" }
                    ?.maxByOrNull { it.lastModified() }

                if (wav == null) {
                    out.writeText("LOOPTEST failed: no playable wav found (qq_pending.txt line 2 / output directory)")
                    L.w("=== LOOPTEST no audio to play ===")
                    return@launch
                }
                L.i("LOOPTEST playback source = ${wav.absolutePath}")

                val r = HeadsetLoopTest.run(ctx, wav)
                val txt = buildString {
                    appendLine("=== Headset loopback self-test result ===")
                    appendLine("Playback file       : ${wav.name}")
                    appendLine()
                    appendLine("[Group 1: A2DP default path]")
                    appendLine("  Silence baseline  : ${"%.1f".format(r.silentDb)} dBFS")
                    appendLine("  Loopback energy   : ${"%.1f".format(r.loopDb)} dBFS")
                    appendLine("  Loopback gain     : ${"%.1f".format(r.gainDb)} dB")
                    appendLine()
                    appendLine("[Group 2: actively establish SCO]")
                    appendLine("  startBluetoothSco success : ${r.scoStarted}")
                    appendLine("  SCO group gain             : ${r.scoGainDb?.let { "%.1f".format(it) } ?: "not measured" } dB")
                    appendLine("  SCO group output device    : ${r.scoOutputDevice.ifEmpty { "not measured" }}")
                    appendLine()
                    appendLine("[Group 3: speaker → phone built-in mic] (main path after the headset route was disproved)")
                    appendLine("  Silence baseline       : ${"%.1f".format(r.speakerSilentDb)} dBFS")
                    appendLine("  Energy during playback : ${"%.1f".format(r.speakerLoopDb)} dBFS")
                    appendLine("  Speaker gain           : ${"%.1f".format(r.speakerGainDb)} dB")
                    appendLine("  Speaker output device  : ${r.speakerOutputDevice.ifEmpty { "not measured" }}")
                    appendLine("  Speaker verdict        : ${r.speakerVerdict}")
                    appendLine()
                    appendLine("Actual output device : ${r.outputDevice}")
                    appendLine("Actual input device : ${r.inputDevice}")
                    appendLine("Recording source    : ${r.audioSource} (3=VOICE_COMMUNICATION)")
                    appendLine("Recording sample rate : ${r.sampleRate}")
                    appendLine()
                    appendLine("Verdict             : ${r.verdict}")
                    appendLine("Usable              : ${if (r.ok) "yes" else "no"}")
                    appendLine("(Groups 1/2 are the \"Bluetooth headset loopback\", disproved, kept as a control)")
                }
                out.writeText(txt)
                L.i("=== LOOPTEST DONE ===")
                L.i("LOOPTEST verdict: ${r.verdict}")
                L.i("LOOPTEST output=${r.outputDevice} input=${r.inputDevice} gain=${"%.1f".format(r.gainDb)}dB")
            } catch (t: Throwable) {
                out.writeText("LOOPTEST error: ${t.message}\n${t.stackTraceToString()}")
                L.e("=== LOOPTEST FAILED ===", t)
            }
        }
    }

    /**
     * DEBUG only: if an `AUTORUN` file exists in the app external private directory, skip all UI interaction
     * and directly "load model -> import the first audio segment -> convert -> store".
     *
     * For unattended emulator/real-device verification; the file does not exist in release packages, so it never triggers naturally.
     */
    private fun autoRunIfRequested() {
        if (!BuildConfig.DEBUG) return
        val ext = ctx.getExternalFilesDir(null) ?: return
        if (!File(ext, "AUTORUN").exists()) return
        L.i("=== AUTORUN triggered ===")
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val e = engine ?: VcEngine(ModelStore.candidateDirs(ctx)).also { engine = it }
                // Thread count can be overridden by <external dir>/threads.txt (debug use).
                // Background: ORT's INT8-quantized MatMul results vary by tier with the intra_op thread count
                //   (measured on desktop: 4/8 -> one tier, 12 -> another tier, >=16 and default -> bit-identical to the benchmark).
                // The PC benchmark ran with 32 threads, so only >=16 threads can reproduce it bit-for-bit;
                // threads=0 by default means follow ORT's default (the core count on phones), numerically equivalent to the "this-device tier".
                val thrFile = File(ext, "threads.txt")
                val threads = if (thrFile.exists()) {
                    thrFile.readText().trim().toIntOrNull()?.also { L.i("autorun> thread count overridden by threads.txt to $it") } ?: 0
                } else 0
                // Execution provider: <external dir>/ep.txt contains cpu | xnnpack | nnapi (default cpu)
                val epFile = File(ext, "ep.txt")
                val ep = if (epFile.exists()) epFile.readText().trim().lowercase() else "cpu"
                // Operator-level profiling: enabled when <external dir>/profile.txt exists, results written to ort_profile/
                val profDir = if (File(ext, "profile.txt").exists()) File(ext, "ort_profile") else null
                e.load(
                    withIndex = _state.value.useIndex,
                    threads = threads,
                    ep = ep,
                    profileDir = profDir,
                ) { L.i("autorun> $it") }
                // net_g chunk parallelism: <external dir>/parallel.txt contains 1..8 (default 4)
                val parFile = File(ext, "parallel.txt")
                if (parFile.exists()) {
                    val n = parFile.readText().trim().toIntOrNull() ?: 4
                    e.setBlockParallelism(n)
                    L.i("autorun> net_g block parallelism overridden by parallel.txt to $n")
                }
                _state.value = _state.value.copy(engineLoaded = true, engineLog = "Model loaded (autorun)\n")

                // Input, choose one:
                //  A) input16k.f32 exists -> use it directly (raw f32 @16k), to isolate the "frontend resampling" stage,
                //     fully same source as the PC benchmark audio16k.f32;
                //  B) otherwise normal frontend: read 44.1k wav -> resample to 16k -> remove DC -> peak-normalize.
                val inF32 = File(ext, "input16k.f32")
                val samples: FloatArray
                val srcLabel: String
                if (inF32.exists() && inF32.length() > 4096) {
                    val n = (inF32.length() / 4).toInt()
                    samples = Wav.readF32(inF32, n)
                    srcLabel = "input16k.f32(raw,${n} samples)"
                    L.i("autorun> using the raw 16k input, ${n} samples")
                } else {
                    val f = scanImportableAudio().firstOrNull()
                        ?: throw IllegalStateException("No audio file in the app directory")
                    val d = AudioIo.decodeTo16k(ctx, Uri.fromFile(f))
                    samples = d.samples
                    srcLabel = "${f.name}(original ${d.originRate}Hz)"
                    L.i("autorun> audio ${f.name}, original ${d.originRate}Hz -> ${d.samples.size} samples")
                }

                // Write the actual 16k waveform fed into the pipeline to disk, for the PC side to recompute with the same input (isolating frontend differences)
                Wav.writeF32(File(ext, "audio16k_dump.f32"), samples)
                var pk = 1e-9f
                var msum = 0.0
                for (v in samples) { if (abs(v) > pk) pk = abs(v); msum += v }
                L.i("autorun> pipeline input %d samples peak=%.5f mean=%.6f".format(samples.size, pk, msum / samples.size))

                // If a benchmark noise block is provided, reuse it (for strict "same input + same noise" comparison)
                val rndRef = File(ext, "blocks_rnd.f32")
                if (rndRef.exists() && rndRef.length() > 4096) {
                    try {
                        e.installRndFromReference(rndRef)
                    } catch (t: Throwable) {
                        L.e("Failed to load the reference noise, falling back to self-generated noise", t)
                    }
                }

                val cfg = RvcConfig(
                    outSampleRate = 40000,
                    pitchShift = _state.value.pitchShift,
                    indexRate = if (_state.value.useIndex) _state.value.indexRate else 0f,
                    protect = _state.value.protect,
                    sid = _state.value.sid,
                    overlapFrames = _state.value.overlap,
                    topK = 8,
                    seed = 12345L,
                )
                val t0 = System.currentTimeMillis()
                val out = e.convertWithDebugDump(samples, cfg, File(ext, "dbg"))
                val ms = System.currentTimeMillis() - t0
                L.i("Stage timings (ms): " + e.timings().entries.joinToString(", ") { "${it.key}=${it.value}" })
                // Raw f32 output (not 16-bit quantized), compared directly with out_40000.f32
                Wav.writeF32(File(ext, "out_40000_dump.f32"), out)
                val saved = AudioIo.saveWav(ctx, out, 40000, "autorun_40000")
                val srcSec = samples.size / 16000f
                L.i("=== AUTORUN DONE === [$srcLabel] output ${out.size} samples @40k -> ${saved.file.absolutePath}, took ${ms}ms RTF=${"%.3f".format(ms / 1000.0 / srcSec)}")
                _state.value = _state.value.copy(
                    engineLoaded = true, busy = false,
                    srcName = srcLabel,
                    resultFile = saved.file,
                    resultDisplay = saved.displayPath,
                    resultSeconds = out.size / 40000f,
                    elapsedMs = ms,
                )
                if (profDir != null) {
                    // Release the net_g session, forcing ONNX Runtime to flush operator-level profile to disk
                    e.flushProfileAndUnload()
                    L.i("profile flushed -> ${profDir.absolutePath}")
                }
            } catch (t: Throwable) {
                L.e("=== AUTORUN FAILED ===", t)
                _state.value = _state.value.copy(error = "autorun failed: ${t.message}")
            }
        }
    }

    /**
     * TTS unattended path (debug use).
     *
     * `adb shell input text` cannot input Chinese on a real device, so synthesis verification is file-driven:
     * ```
     * <external dir>/TTSAUTORUN      triggers when present (content ignored)
     * <external dir>/tts_text.txt    text to synthesize (UTF-8)
     * <external dir>/tts_emo.txt     optional, joy|sad|angry|calm
     * <external dir>/tts_seed.txt    optional, sampling seed (default 11)
     * ```
     * Result wav lands in `<external dir>/output/`.
     */
    /**
     * TTS unattended path (debug packages only).
     *
     * `adb shell input text` cannot input Chinese on a real device, so synthesis verification is file-driven:
     * ```
     * <external dir>/TTSAUTORUN      triggers when present (content ignored)
     * <external dir>/tts_text.txt    text to synthesize (UTF-8)
     * <external dir>/tts_emo.txt     optional, joy|sad|angry|calm (default calm)
     * <external dir>/tts_seed.txt    optional, sampling seed (default 11)
     * <external dir>/tts_threads.txt optional, ORT thread count (default 4)
     * ```
     * Result wav lands in `<external dir>/output/tts/`.
     */
    private fun ttsAutoRunIfRequested() {
        if (!BuildConfig.DEBUG) return
        val ext = ctx.getExternalFilesDir(null) ?: return
        if (!File(ext, "TTSAUTORUN").exists()) return
        val textFile = File(ext, "tts_text.txt")
        if (!textFile.exists()) { L.w("TTSAUTORUN present but tts_text.txt is missing"); return }
        L.i("=== TTSAUTORUN triggered ===")
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val text = textFile.readText(Charsets.UTF_8).trim()
                val emo = File(ext, "tts_emo.txt").let {
                    if (it.exists()) it.readText().trim().lowercase() else "calm"
                }
                val seed = File(ext, "tts_seed.txt").let {
                    if (it.exists()) it.readText().trim().toLongOrNull() ?: 11L else 11L
                }
                val thr = File(ext, "tts_threads.txt").let {
                    if (it.exists()) it.readText().trim().toIntOrNull() ?: 4 else 4
                }
                L.i("tts-autorun> text=\"$text\" emo=$emo seed=$seed threads=$thr")

                // Diagnostic switch: writing tts_uipath.txt=1 takes the **full UI path** (synthesizeTts),
                // to tell apart "engine problems" from "UI orchestration-layer problems".
                // Users report "synthesis failed/crashed" but AUTORUN calling the engine directly works -- the difference must be in the orchestration layer.
                if (File(ext, "tts_uipath.txt").let { it.exists() && it.readText().trim() == "1" }) {
                    L.i("tts-autorun> using the UI path (synthesizeTts)")
                    _state.value = _state.value.copy(
                        ttsText = text,
                        ttsEmotion = if (emo in RefFeatureStore.EMOTIONS) emo else "calm",
                    )
                    withContext(Dispatchers.Main) { synthesizeTts() }
                    return@launch
                }

                // 1) Load the engine (assetsDir == modelDir: text tables and models in the same directory)
                val dir = TtsAssetStore.dir(ctx)
                val e = TtsEngine(dir, dir)
                L.i("tts-autorun> " + e.load(thr))

                // 2) Reference features
                val loaded = RefFeatureStore.load(ctx, emo)
                    ?: throw IllegalStateException("Missing ref_$emo.refbin")
                val ref = loaded.feat
                L.i("tts-autorun> ref $emo sslLen=${ref.sslLen} prompt=${ref.prompt.size} refer=${ref.refer.size}")

                // 3) Synthesize
                val refText = RefFeatureStore.REF_TEXTS[emo] ?: ""
                val t0 = System.currentTimeMillis()
                val (audio, tm) = e.synthesize(
                    text = text,
                    refText = refText,
                    ref = ref,
                    temperature = _state.value.ttsTemperature,
                    topK = _state.value.ttsTopK,
                    topP = _state.value.ttsTopP,
                    repetition = _state.value.ttsRepetition,
                    minSteps = 45,
                    seed = seed,
                    noiseSeed = seed,
                )
                val ms = System.currentTimeMillis() - t0

                var peak = 0f
                var sum = 0.0
                for (v in audio) {
                    val a = kotlin.math.abs(v)
                    if (a > peak) peak = a
                    sum += v.toDouble() * v
                }
                val rms = kotlin.math.sqrt(sum / audio.size.coerceAtLeast(1)).toFloat()

                val savedFile = AudioIo.saveLocalWav(
                    ctx, audio, TtsEngine.SAMPLE_RATE, "tts", "tts_${emo}_aut$seed", normalize = false
                )
                L.i("tts-autorun> elapsed g2p=${tm.g2pMs} bert=${tm.bertMs} encoder=${tm.encoderMs} " +
                    "prefill=${tm.prefillMs} ar=${tm.arMs}(${tm.arSteps} steps, ${"%.2f".format(tm.msPerStep())}ms/step) " +
                    "vits=${tm.vitsMs} total=${ms}ms")
                L.i("tts-autorun> audio ${audio.size} samples @32k = ${"%.2f".format(audio.size / 32000f)}s " +
                    "peak=${"%.4f".format(peak)} rms=${"%.5f".format(rms)}")
                L.i("=== TTSAUTORUN DONE === ${savedFile.absolutePath}")

                // ttsEmotion must be synced, otherwise the result card shows the previous (or default) emotion name,
                // producing mismatches like "the file is sad but shows calm".
                _state.value = _state.value.copy(
                    ttsBusy = false,
                    ttsEmotion = if (emo in RefFeatureStore.EMOTIONS) emo else "calm",
                    ttsArSteps = tm.arSteps,
                    ttsMsPerStep = tm.msPerStep(),
                    ttsRms = rms,
                    ttsResultFile = savedFile,
                    ttsResultSeconds = audio.size / 32000f,
                    ttsElapsedMs = ms,
                )
            } catch (t: Throwable) {
                L.e("=== TTSAUTORUN FAILED ===", t)
                _state.value = _state.value.copy(error = "tts autorun failed: ${t.message}")
            }
        }
    }

    override fun onCleared() {
        if (current === this) current = null
        stopVoicePreview()
        threadTune.cancel()
        super.onCleared()
        recorder.release()
        engine?.close()
        engine = null
    }

    @Suppress("unused")
    private suspend fun unusedWithContext() = withContext(Dispatchers.Default) { Unit }
}

/** Model repo: address, remark name (shows the address when empty), whether enabled */
data class RepoEntry(val url: String, val name: String = "", val on: Boolean = true) {
    val label: String get() = name.ifBlank { url.substringAfter("://").removeSuffix("/") }
}
