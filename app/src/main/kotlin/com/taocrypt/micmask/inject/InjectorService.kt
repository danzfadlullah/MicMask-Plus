package com.taocrypt.micmask.inject

import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Binder
import android.os.Build
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Log
import java.io.FileInputStream
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.FutureTask
import java.util.concurrent.ExecutionException
import java.io.File
import com.taocrypt.micmask.RvcTuner
import com.taocrypt.micmask.RvcProfile
import com.taocrypt.micmask.LiveRvc
import com.taocrypt.micmask.CpuPin
import com.taocrypt.micmask.BuildConfig

/**
 * Microphone injection service running in the **shell (uid 2000) process started by Shizuku**.
 *
 * Principle (matching the reverse-engineering findings for GameMicLab / MeKit):
 *  1. AudioMixingRule: setTargetMixRole(MIX_ROLE_INJECTOR) + addMixRule(RULE_MATCH_UID, target uid)
 *  2. AudioMix: ROUTE_FLAG_LOOP_BACK + 48k/PCM16/stereo
 *  3. AudioManager.registerAudioPolicy(policy)   —— needs MODIFY_AUDIO_ROUTING, which shell has by default
 *  4. AudioPolicy.createAudioTrackSource(mix)    —— the PCM written to this AudioTrack is what the target App records
 *
 * Flow: the App first LOADs a 48k stereo PCM16 clip, then ARMs. After ARM, the target App's microphone is taken over (it hears only what we write);
 * when recording by the target App is detected (its uid appears in getActiveRecordingConfigurations), playback of the clip begins,
 * and after it finishes, silence keeps being written until the target App stops recording or times out, then the policy is unregistered automatically and the real microphone is restored.
 *
 * Everything uses reflection: all of these are @SystemApi and not present in the public android.jar.
 */
class InjectorService : Binder {

    private val ctx: Context?

    constructor() : super() { ctx = null; guardStart(null) }
    constructor(context: Context) : super() { ctx = context; guardStart(context.packageName) }
    /**
     * System-permission mode ([inApp]=true): the App is already a priv-app with MODIFY_AUDIO_ROUTING, so the service is instantiated directly in the App process.
     * Differences from the shell process are only: model directory moves to the App's private directory, no System.exit, App logging is not taken over, and local monitoring does not set itself as the target.
     * Shizuku / ROOT mode uses the two constructors above with inApp=false; behavior is unchanged.
     */
    constructor(context: Context, inApp: Boolean) : super() {
        ctx = context; this.inApp = inApp
        if (inApp) { ShellAudioRecord.pkgOverride = context.packageName; runCatching { java.io.File(MODEL_DIR).mkdirs() } }
    }
    @Volatile private var inApp = false

    private val fx = FxChain(SR)
    @Volatile private var fxLast: FloatArray? = null
    /** after-211: AI post-processing source brought by the App's most recent TX_LIVE_FX (-1 = non-AI mode, -2 = not received / legacy App) */
    @Volatile private var fxPostSrc = -2
    private fun postFxLabel(v: Int) = when (v) { 0 -> "None"; 1 -> "Basic Voice"; 2 -> "Card"; -1 -> "Non-AI mode"; else -> "Not received" }
    private val fxBuf = FloatArray(SR / 100)
    @Volatile private var sfx: ShortArray? = null
    @Volatile private var sfxPos = 0
    @Volatile private var sfxGain = 1f
    @Volatile private var sfxLoop = false
    /** round5: temporary microphone mute (floating-window toggle); muteG = current voice gain (ramps to 0 / 1 to avoid pops) */
    @Volatile private var micMuted = false
    private var muteG = 1f
    private fun setMicMute(on: Boolean, why: String) {
        if (on == micMuted) return
        micMuted = on
        slog('I', "Mic temp mute → ${if (on) "on (voice zeroed; SFX / local audio still sent)" else "off"} ($why)")
    }
    /** Zero the voice (called before the effect chain): target gain 0 / 1, ramping 1/240 per sample (5 ms) */
    private var zeroBuf = ShortArray(0)
    private fun muteZeros(n: Int): ShortArray { if (zeroBuf.size < n) zeroBuf = ShortArray(n); return zeroBuf }
    private fun applyMicMute(buf: FloatArray, n: Int) {
        val target = if (micMuted) 0f else 1f
        var g = muteG
        if (g == target && target == 1f) return
        if (g == target) { java.util.Arrays.fill(buf, 0, n, 0f); return }
        val step = 1f / 240f
        for (i in 0 until n) {
            g = if (g < target) minOf(target, g + step) else maxOf(target, g - step)
            buf[i] *= g
        }
        muteG = g
    }
    /** Voice-packet mix: layered in after the effect chain (music / sound effects do not get the voice-change effects), soft-limited to prevent clipping */
    private fun mixSfx(buf: FloatArray, n: Int) {
        val a = sfx ?: return
        var p = sfxPos
        val g = sfxGain / 32768f
        for (i in 0 until n) {
            if (p >= a.size) { if (sfxLoop) p = 0 else { sfx = null; break } }
            val y = buf[i] + a[p++] * g
            buf[i] = if (y > 0.95f) 0.95f + (y - 0.95f) / (1f + (y - 0.95f) * 20f) else if (y < -0.95f) -0.95f + (y + 0.95f) / (1f - (y + 0.95f) * 20f) else y
        }
        sfxPos = p
    }

    companion object {
        const val TAG = "MicMaskInjector"
        const val TX_PING = 1
        /** Build identity: versionCode + CI commit / run number (reported via TX_GUARD op 5 for comparison by the App; a legacy injection process does not know op 5 → empty reply → treated as mismatched) */
        val BUILD_ID: String = "${com.taocrypt.micmask.BuildConfig.VERSION_CODE}/${com.taocrypt.micmask.BuildConfig.BUILD_STAMP}"
        const val TX_LOAD = 2
        const val TX_ARM = 3
        const val TX_PLAY_NOW = 4
        const val TX_DISARM = 5
        const val TX_STATUS = 6
        /** Live voice change: uids[], semitones(float), source(int) */
        const val TX_LIVE_START = 8
        const val TX_LIVE_SET = 9
        /** External-processing mode: the App pulls real-mic PCM (48k mono s16le) / pushes processed PCM back */
        const val TX_LIVE_PULL = 10
        const val TX_LIVE_PUSH = 11
        /** Fetch shell-side logs: sinceSeq(long) → nextSeq(long), lines(String[]) */
        const val TX_LOG_DUMP = 12
        /** Transfer models: int n, n × (String name, FileDescriptor); mmap on the shell side, no copying */
        const val TX_LIVE_MODELS = 13
        /** Performance test: re-benchmark and re-tier, returns a summary (blocking, about 10~20 s) */
        const val TX_LIVE_BENCH = 14
        /** Transaction code for Shizuku IUserService.destroy */
        /** Monitor-back / live listening: also play the voice-changed audio to the local headphones (int on) */
        const val TX_LIVE_MONITOR = 17
        /** Preview recording: record N seconds of the voice-change result (int sec), play it back locally when done */
        const val TX_LIVE_CAPTURE = 18
        /** Effect-chain parameters: int n, n×float (FxChain.P_*) */
        const val TX_LIVE_FX = 19
        /** Performance info: returns cpu%(float) cpuTemp(float, -1=unknown) selfRssMb(int) underruns(long) */
        const val TX_SYS_STAT = 20
        /** Voice packet: fd(48k mono s16le) + gain + loop; 22 stops */
        const val TX_SFX_PLAY = 21
        const val TX_SFX_STOP = 22
        /** Output status: milliseconds since the last voice output (-1=never), output buffer milliseconds */
        const val TX_OUT_STATE = 23
        /** Live AI advanced parameters: tier(int) gateDb(float) featThreads(int) synThreads(int) … (see readTune; may be followed by voiceprint threshold on(int) thr(float) n(int) n×float, then optionally software echo cancellation aecMode(int 0=off 1=on), then optionally voiceprint focusing focus(int 0=off 1=on) printJson(String, may be null)) */
        const val TX_LIVE_TUNE = 24
        /** Switch voice/timbre mid-session: the new synthesizer has already been delivered via TX_LIVE_MODELS; hot-swap inference: the old voice keeps sounding until the new synthesizer is ready, then crossfade over; fall back to stop-and-reload only if hot-swapping is impossible (2.1.1-alpha.10) */
        const val TX_LIVE_RELOAD = 25
        /**
         * Enroll a voiceprint threshold during a voice-change session (2.1.1-alpha.6): capture the user's own voice from the live pipeline (same recording source / device / system AEC·NS as scoring) and compute the embedding in shell.
         * Request op(int): 1 = start (followed by secs(int)), 0 = cancel, 2 = query. Reply: magic(int=[VP_ENROLL_MAGIC]) state(int) sec(int) levelDb(float) err(int) detail(String);
         * when state=3 (done), followed by consistency(float) windows(int) n(int) n×float. state: 0 idle, 1 recording, 2 computing, 3 done, 4 failed;
         * err: 0 none, 1 not in a voice-change session, 2 voiceprint model not delivered, 3 too little valid speech, 4 computation error, 5 cancelled
         */
        const val TX_VP_ENROLL = 26
        const val VP_ENROLL_MAGIC = 0x56504531
        /** TX_VP_ENROLL op=3 (after-211): similarity-list marker at the end of the reply; a legacy shell does not recognize op=3, treats it as a query, and does not write this part */
        const val VP_SCORES_MAGIC = 0x56505331
        /**
         * Audio link (2.1.1-alpha.11): op(int) 1 = receive-mode toggle on(int) (set before TX_LIVE_START; affects pre-buffering and backlog trimming);
         * 2 = send-tap toggle on(int) (copies tapBuf before it is written to the injection track into linkRing); 3 = pull tap PCM max(int) → byte[] (48k mono s16le).
         * The reply writes [LINK_MAGIC] first; the App uses it to judge shell support (a legacy service does not recognize this transaction code and replies empty).
         */
        const val TX_LINK = 27
        const val LINK_MAGIC = 0x4C4E4B31
        /**
         * Audio supply mode (2.1.1-alpha.16, in-process supply): replies [SINK_MAGIC] (a legacy service does not recognize this transaction code and cannot reply that; the App then falls back to AudioPolicy).
         * op(int) 1 = select: want(int) (0 = AudioPolicy injection, 1 = in-process supply /dev/micmask) + allowlist(String?, when non-null also writes targets.txt)
         *             → replies ok(int) (1 = the next live voice-change session uses the shared channel) + detail(String?, failure reason)
         *         2 = write allowlist String → replies err(String?)
         *         3 = read consumer status → replies String (one target process per line)
         */
        const val TX_SINK = 28
        const val SINK_MAGIC = 0x534E4B31
        /**
         * Injection-process watchdog (2.1.1 exitstuck): op(int)
         *  1 = HELLO: appPid(int) + appToken(StrongBinder) → replies [GUARD_MAGIC] pid(int). The service records the App's main process, links the token to death,
         *      after which, when the App process disappears / the binder dies / no heartbeat continues (any transaction from the App counts as a heartbeat), it automatically unregisters injection, restores, and kills itself;
         *  2 = EXIT: why(String) → replies [GUARD_MAGIC] pid(int), then unregisters injection, restores, and ends this process (used by "stop injection");
         *  3 = PID → replies [GUARD_MAGIC] pid(int);
         *  4 = clear source-switch records (round11): deletes tgt_silence_fail.txt and voip_silence.txt and clears in-memory records → replies [GUARD_MAGIC] pid(int) + result(String).
         * A legacy service does not recognize this transaction code and replies empty; the App treats a wrong magic as a legacy version.
         */
        const val TX_GUARD = 29
        /** Offline voice benchmarking; runs only when there is no live audio session. */
        const val TX_RVC_CALIBRATE = 30
        /**
         * Temporary microphone mute (round5, floating-window toggle): op(int) 1 = set on(int); 0 = query → replies [MUTE_MAGIC] muted(int).
         * Only zeros the captured voice (before the effect chain, 5 ms ramp); the injection channel keeps running, sound-effect packets / local audio still mix in; injection rules are not rebuilt. Stopping voice change (DISARM) auto-resets it.
         * A legacy service does not recognize this transaction code → empty reply; if the App cannot read the magic it reports "injection service version too old".
         */
        const val TX_MIC_MUTE = 31
        const val MUTE_MAGIC = 0x4D555431
        /**
         * "Specified app" per-user filtering (round5): sent before TX_LIVE_START / TX_ARM; affects only the next arm.
         * Request n(int) + n × (appId(int) cnt(int) cnt × userId(int)); cnt = -1 means no user restriction for that package (legacy pure-package-name config: primary space + all clones).
         * appIds not listed are also treated as unrestricted. Reply [TARGET_USERS_MAGIC].
         */
        const val TX_TARGET_USERS = 32
        const val TARGET_USERS_MAGIC = 0x54555331
        /** List installed apps of each user other than the primary space (round5, "specified app" clone listing): reply [USER_APPS_MAGIC] n(int) + n × (userId(int) flags(int) type(String) name(String) pkgCount(int) pkgs…) */
        const val TX_USER_APPS = 33
        const val USER_APPS_MAGIC = 0x55415031
        /** round10: prefix of the status-line hint "these targets did not connect to in-process supply" (MicInjector on the App side translates by prefix) */
        const val ZYG_HINT_PREFIX = "In-process feed not connected: "
        const val GUARD_MAGIC = 0x47524431
        /** While injecting (injection registered), no transaction from the App for this long continuously → start judging (from round10: while the App process is alive / token unbroken, only log and do not withdraw; see guardLoop) */
        const val GUARD_BEAT_ARMED_MS = 20_000L
        /** round10 P0: while injecting, the App process is alive but has sent no transaction for this long and there is no target recording within [GUARD_STUCK_NOREC_MS] → treat the App as stuck and withdraw injection (not when freeze is confirmed) */
        const val GUARD_BEAT_STUCK_MS = 30 * 60_000L
        const val GUARD_STUCK_NOREC_MS = 10 * 60_000L
        /** Idle for this long with no App transaction and the App process not frozen → treat as an orphan process and exit (while connected, the App pulls logs every second, so this does not trigger) */
        const val GUARD_BEAT_IDLE_MS = 180_000L
        /** A single live voice-change write to the injection track waits at most this long (alpha.4 on Xiaomi measured normal blocking writes p50≈45ms, occasional ≤ 340ms) */
        const val WRITE_WAIT_MS = 400L
        /** After being judged stuck, each write waits only this long; the main loop keeps running at the microphone cadence */
        const val STALL_WAIT_MS = 5L
        /** High bit of TX_LIVE_START source: force compatible recording */
        const val REC_COMPAT_FLAG = 0x10000
        const val TX_DESTROY = 16777115

        /** AudioAttributes.USAGE_VIRTUAL_SOURCE (hidden constant) */
        const val USAGE_VIRTUAL_SOURCE = 15
        const val SR = 48000
        const val FRAME_BYTES = 4 // Stereo 16-bit
        /** Monitor-back target queue (ms): covers the 20~40 ms jitter of injection writes without noticeably adding monitor latency (2.1.1-alpha.7) */
        const val MON_TARGET_MS = 40
        /** AEC reference lead (ms): take the playback position at "recording time + this much" by timestamp so the reference is slightly ahead of the echo (AEC3 can only cancel echoes later than the reference), absorbing small timestamp / recording-time errors */
        const val AEC_REF_LEAD_MS = 20
        /** Write 10ms each time */
        const val CHUNK_BYTES = SR / 100 * FRAME_BYTES
        /** After the target starts recording, pad a short stretch of silence before playing (QQ often drops a bit at the start) */
        const val LEAD_SILENCE_MS = 150
        /** Seconds to wait for the target app to open its mic after entering call mode; only past this is injection withdrawn and taken over again (2 s in alpha.3; changed to 5/10 s in alpha.9, back to 2 s in alpha.10) */
        const val CALL_WAIT_S = 2
        /**
         * phone15: upper limit (seconds) to wait for a "self-opening-mic" target (push-to-talk apps such as Douyin) to open its mic itself after entering call mode. These apps do not need us to withdraw injection first;
         * withdrawing would instead record the original voice during the segment where it opens its mic (old-dy log: withdrew for 1.0–1.7 s, during which Douyin had already opened its mic)
         */
        const val CALL_WAIT_SELF_S = 5
        /** round7 N4: opening accessibility-recording level-check window (seconds with signal), low threshold, auto-gain target */
        const val PRE_LVL_SECS = 5
        const val PRE_LOW_DB = -40f
        const val PRE_AGC_TARGET_DB = -30f
        /** Apps known to open their mic themselves (push-to-talk): do not withdraw injection on first entry; the rest is learned at runtime (see selfOpeners) */
        val SELF_OPEN_SEED = setOf("com.ss.android.ugc.aweme", "com.ss.android.ugc.aweme.lite", "com.ss.android.ugc.live")
    }

    // ------------------------------------------------------------ state

    @Volatile private var pcm: ByteArray = ByteArray(0)
    @Volatile private var policy: Any? = null
    @Volatile private var track: AudioTrack? = null
    /** In-process supply: the App selected the shared channel via TX_SINK (actually opened only when a live voice-change session starts) */
    @Volatile private var sinkWant = 0
    /** This live voice-change session is using the shared channel (no AudioPolicy registration, no injection track) */
    @Volatile private var shmActive = false
    @Volatile private var worker: Thread? = null
    @Volatile private var running = false
    @Volatile private var targetUids = IntArray(0)
    /** "Specified app" targets' appId → package name (including clones: the same package has the same appId under every user); used to look up a newly discovered clone uid during recording and to reverse-lookup package names from clone uids */
    @Volatile private var targetAppPkgs: Map<Int, String> = emptyMap()
    /** Number of clone uids discovered only during recording in this voice-change session and added to the rules (cap CloneUids.MAX_RUNTIME_ADDS) */
    @Volatile private var cloneAdds = 0
    @Volatile private var cloneChkNs = 0L
    @Volatile private var baseRecCount = 0
    @Volatile private var trigger = ""
    @Volatile private var autoStart = true
    @Volatile private var timeoutMs = 60_000L
    @Volatile private var playPos = -1          // -1 = not started; >=0 = playing; == size = finished
    @Volatile private var phase = "IDLE"        // IDLE / WAITING / PLAYING / TAIL
    @Volatile private var lastError = ""
    @Volatile private var targetSeenRecording = false
    /** Auto-detect scope: do not match by uid; take over all apps by recording source (excluding shell and MicMask itself) */
    @Volatile private var scopeAll = false
    /** Auto scope but the system does not support exclusion rules: shell instead records with VOICE_PERFORMANCE, avoiding recording its own injected audio */
    @Volatile private var autoNoExclude = false
    @Volatile private var callingUidNow = -1
    @Volatile private var callerUid = -1

    private val shellCtx: Context? by lazy { ctx?.let { ShellContext(it) } }
    private val am: AudioManager? by lazy {
        val c = shellCtx ?: return@lazy null
        // Build AudioManager with a shell-package Context to avoid carrying com.taocrypt.micmask's package name, which would not match uid 2000
        runCatching {
            AudioManager::class.java.getConstructor(Context::class.java).newInstance(c)
        }.getOrElse { c.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }
    }

    // ------------------------------------------------------------ Binder

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        // ⚠️ Must clear the calling identity: otherwise checkCallingOrSelfPermission inside AudioPolicy checks
        // the App's uid (does not have MODIFY_AUDIO_ROUTING), createAudioTrackSource returns null directly.
        if (code == TX_RVC_CALIBRATE) {
            val appUid = ctx?.applicationInfo?.uid?.takeIf { ctx?.packageName == BuildConfig.APPLICATION_ID }
                ?: runCatching { ctx?.packageManager?.getApplicationInfo(BuildConfig.APPLICATION_ID, 0)?.uid }.getOrNull()
            if (appUid == null || Binder.getCallingUid() != appUid) throw SecurityException("RVC calibration requires the app UID")
        }
        callingUidNow = Binder.getCallingUid()
        // Watchdog heartbeat: any App transaction counts (while connected, the shell-log thread pulls logs once per second); Shizuku's own transactions (uid 2000/0) do not count
        if (if (guardAppUid >= 0) callingUidNow == guardAppUid else callingUidNow >= Process.FIRST_APPLICATION_UID) lastBeatMs = android.os.SystemClock.elapsedRealtime()
        val ident = Binder.clearCallingIdentity()
        try { return transactInner(code, data, reply, flags) } finally { Binder.restoreCallingIdentity(ident) }
    }

    private fun transactInner(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        callerUid = callingUidNow
        when (code) {
            TX_LIVE_MODELS, TX_LIVE_START, TX_ARM, TX_DISARM, TX_LIVE_TUNE, TX_LIVE_RELOAD, TX_DESTROY ->
                calibrationEpoch.incrementAndGet()
        }
        try {
            when (code) {
                TX_DESTROY -> {
                    // System-permission-mode service lives in the App process: stop injection only, do not exit the process
                    if (inApp) { disarm("destroy"); reply?.writeNoException(); return true }
                    // Shizuku destroys the user service (App process gone, etc.): unregister injection and restore first, then SIGKILL ourselves.
                    // No longer using System.exit: it runs atexit / static destructors and can get stuck while ORT thread pools etc. are still running, leaving a half-dead process with injection still in place (exitstuck)
                    guardExit("Shizuku destroyed the user service (TX_DESTROY)")
                    return true
                }
                TX_GUARD -> {
                    val op = data.readInt()
                    reply?.writeNoException()
                    reply?.writeInt(GUARD_MAGIC)
                    reply?.writeInt(Process.myPid())
                    when (op) {
                        1 -> {
                            val pid = data.readInt()
                            val tok = runCatching { data.readStrongBinder() }.getOrNull()
                            if (!inApp) {
                                guardAppUid = callerUid
                                // This process cannot see the App's /proc (e.g. after su drops to 2000 without the readproc group, hidepid=2): do not judge by process existence, rely only on token death and heartbeat
                                val visible = InjectorGuard.appAlive(pid, ctx?.packageName ?: "com.taocrypt.micmask")
                                if (!visible) slog('W', "Watchdog: cannot see App process /proc/$pid (permission or hidepid); falling back to token death and heartbeat only")
                                guardAppPid = if (visible) pid else 0
                                lastBeatMs = android.os.SystemClock.elapsedRealtime()
                                if (tok != null && tok !== guardToken) {
                                    guardToken = tok
                                    runCatching { tok.linkToDeath({ guardExit("The App process is gone (App token binder death, pid=$pid)") }, 0) }
                                        .onFailure { guardExit("The App process is gone (token already invalid at registration, pid=$pid)") }
                                }
                                slog('I', "Watchdog: App pid=$pid uid=$callerUid registered (this injector pid=${Process.myPid()})")
                            }
                        }
                        4 -> reply?.writeString(clearSwitchRecords())
                        5 -> reply?.writeString(BUILD_ID)   // 2.1.4-alpha.9: the App compares build identities; on mismatch (old process still around after an upgrade) this process exits and restarts
                        2 -> {
                            val why = data.readString().orEmpty().ifEmpty { "App request" }
                            if (inApp) disarm("guard-exit: $why")
                            else Thread({ runCatching { Thread.sleep(50) }; guardExit(why) }, "guard-exit").start()   // Send the reply first
                        }
                    }
                    return true
                }
                TX_PING -> {
                    if (Process.myUid() == 0 && !rootProbed) { rootProbed = true; Thread { rootProbe { slog('I', it) } }.start() }
                    reply?.writeNoException()
                    reply?.writeInt(Process.myUid())
                    reply?.writeInt(if (hasRoutingPermission()) 1 else 0)
                    return true
                }
                TX_LOAD -> {
                    val pfd = data.readFileDescriptor()
                    val bytes = pfd?.let { readAll(it) } ?: ByteArray(0)
                    pcm = bytes.copyOf(bytes.size - bytes.size % FRAME_BYTES)
                    slog('I', "LOAD ${pcm.size} bytes (${pcm.size / FRAME_BYTES * 1000L / SR} ms)")
                    reply?.writeNoException()
                    reply?.writeInt(pcm.size)
                    return true
                }
                TX_ARM -> {
                    // round5: read all n uids (previously only 16 were read, and the extras were mistaken for following parameters)
                    val (uids, n) = TargetWire.readUids(ParcelWire(data))
                    if (n > uids.size) slog('W', "Target uid $n items, exceeding the limit ${TargetWire.MAX}, taking over only the first ${uids.size} items")
                    val auto = data.readInt() != 0
                    val tmo = data.readLong()
                    val err = arm(uids, auto, tmo)
                    reply?.writeNoException()
                    reply?.writeString(err)
                    return true
                }
                TX_PLAY_NOW -> {
                    if (running) startPlayback("manual")
                    reply?.writeNoException()
                    reply?.writeInt(if (running) 1 else 0)
                    return true
                }
                TX_DISARM -> {
                    disarm("client")
                    reply?.writeNoException()
                    return true
                }
                TX_LINK -> {
                    reply?.writeNoException()
                    reply?.writeInt(LINK_MAGIC)
                    when (data.readInt()) {
                        1 -> { linkRx = data.readInt() == 1 }
                        2 -> { val on = data.readInt() == 1; linkRing.clear(); if (on != linkTap) slog('I', "Link: send tap ${if (on) "on" else "off"}"); linkTap = on }
                        // 2.1.1-alpha.13: while receiving the audio link, adapt the pre-buffer by link state (20–400 ms, effective only in link-receive mode, applies to the next frame immediately)
                        4 -> { val ms = data.readInt().coerceIn(20, 400); if (linkRx && ms != livePrimeMs) { slog('I', "Link: receive pre-buffer ${livePrimeMs}ms → ${ms}ms (adapts to jitter / transport)"); livePrimeMs = ms }; reply?.writeInt(1) }
                        // 2.1.1-alpha.13: send-tap source: 0 = pre-injection output (voice-changed audio), 1 = real mic (used for link-receive injection, to avoid sending received audio back)
                        5 -> { val m = data.readInt() == 1; if (m != linkTapMic) { linkRing.clear(); slog('I', "Link: send tap source → ${if (m) "real mic (receiving injection, anti-loopback)" else "pre-injection output"}") }; linkTapMic = m; reply?.writeInt(1) }
                        3 -> {
                            val max = data.readInt().coerceIn(0, SR)
                            val tmp = ShortArray(minOf(max, linkRing.size()))
                            val k = linkRing.read(tmp, 0, tmp.size)
                            val bytes = ByteArray(k * 2)
                            for (i in 0 until k) { val v = tmp[i].toInt(); bytes[2 * i] = v.toByte(); bytes[2 * i + 1] = (v shr 8).toByte() }
                            reply?.writeByteArray(bytes)
                        }
                    }
                    return true
                }
                TX_SINK -> {
                    reply?.writeNoException()
                    reply?.writeInt(SINK_MAGIC)
                    when (data.readInt()) {
                        1 -> {
                            val want = data.readInt()
                            val targets = if (data.dataAvail() > 0) data.readString() else null
                            var detail: String? = null
                            if (want == 1) {
                                if (targets != null) ShmSink.writeTargets(targets)?.let { slog('W', "Feed: $it") }
                                // Try opening once first (without starting supply); on failure tell the App to fall back immediately
                                detail = if (!ShmSink.present()) "Shared channel ${ShmSink.PCM} does not exist (module not installed / not restarted / not the new module version)"
                                    else ShmSink.open()?.also { ShmSink.close() } ?: run { ShmSink.setState(false); ShmSink.close(); null }
                                if (detail == null && ShmSink.status().contains("selinux=fail")) detail = "The module's SELinux rules did not take effect (status: selinux=fail)"
                            }
                            sinkWant = if (want == 1 && detail == null) 1 else 0
                            slog(if (detail != null) 'W' else 'I', "Feed mode → " + (if (sinkWant == 1) "in-process feed (module, shared channel ${ShmSink.DIR})" else "AudioPolicy injection") +
                                (detail?.let { "; in-process feed unavailable: $it" } ?: "") + (if (want == 1 && targets != null) "; whitelist ${targets.lines().count { it.isNotBlank() }} items" else "") +
                                (if (sinkWant == 1) "; module status=${ShmSink.status().replace('\n', ' ')} stats header (version|build)=${ShmSink.statHdr().ifEmpty { "not initialized" }}" else ""))
                            reply?.writeInt(sinkWant)
                            reply?.writeString(detail)
                        }
                        2 -> reply?.writeString(ShmSink.writeTargets(data.readString().orEmpty()))
                        3 -> reply?.writeString(if (ShmSink.available()) ShmSink.consumers().joinToString("\n") { it.line() } else "")
                    }
                    return true
                }
                TX_LIVE_START -> {
                    // round5: read all target uids by n (cap TargetWire.MAX), so the following semis / recording source / AI flags are no longer misaligned
                    val head = TargetWire.readLiveHead(ParcelWire(data))
                    val uids = head.uids
                    if (head.uidsSent > uids.size) slog('W', "Target uid ${head.uidsSent} items, exceeding the limit ${TargetWire.MAX}, taking over only the first ${uids.size} items")
                    liveSemis = head.semis
                    val srcRaw = head.source
                    liveSource = srcRaw and 0xffff
                    recCompat = (srcRaw and REC_COMPAT_FLAG) != 0
                    liveExternal = head.external
                    val primeReq = head.primeMs.coerceIn(20, 1500)
                    // Link receive: the source is remote audio, so do not reuse the AI-engine tier's pre-buffer (tierPrimeMs may be 330 ms+ left over from the previous AI voice change)
                    livePrimeMs = if (linkRx) primeReq else maxOf(primeReq, tierPrimeMs)
                    val rvcHere = head.rvcHere
                    liveRvcHere = rvcHere
                    if (data.dataAvail() >= 16) readTune(data)
                    micRing.clear(); outRing.clear()
                    // System-permission mode: real-mic recording is also the App uid, and target=self (local monitoring) would record the injected audio back, so use a nonexistent placeholder uid
                    if (inApp && uids.contains(Process.myUid())) {
                        for (i in uids.indices) if (uids[i] == Process.myUid()) uids[i] = Process.LAST_APPLICATION_UID
                        slog('I', "System-permission mode: target is MicMask itself (local audition), using placeholder uid ${Process.LAST_APPLICATION_UID} to avoid recording the injected voice back")
                    }
                    val err = arm(uids, auto = false, tmo = 0L, live = true)
                    if (err == null && liveExternal && rvcHere) startEngine()
                    reply?.writeNoException()
                    reply?.writeString(err)
                    return true
                }
                TX_LIVE_PULL -> {
                    val max = data.readInt().coerceIn(0, SR * 2)
                    val tmp = ShortArray(max)
                    val k = micRing.read(tmp, 0, max)
                    val bytes = ByteArray(k * 2)
                    for (i in 0 until k) { val v = tmp[i].toInt(); bytes[2 * i] = v.toByte(); bytes[2 * i + 1] = (v shr 8).toByte() }
                    reply?.writeNoException()
                    reply?.writeByteArray(bytes)
                    return true
                }
                TX_LIVE_PUSH -> {
                    val bytes = data.createByteArray() ?: ByteArray(0)
                    val k = bytes.size / 2
                    val tmp = ShortArray(k) { i -> ((bytes[2 * i].toInt() and 0xff) or (bytes[2 * i + 1].toInt() shl 8)).toShort() }
                    outRing.write(tmp, 0, k)
                    reply?.writeNoException()
                    return true
                }
                TX_LIVE_MODELS -> {
                    // round5: confirm the model directory is usable first (on failure report the reason with errno, instead of waiting until open .part fails with ENOENT)
                    checkModelDir("Model transfer")?.let { throw java.io.IOException(ModelDirDiag.TAG + it) }
                    val n = data.readInt().coerceIn(0, 64)
                    val got = ArrayList<String>()
                    // When switching voice/timbre, the whole synthesizer is replaced: tiers left over from the previous voice must not stay in the benchmark
                    val oldSynth = models.filterKeys { it.contains("_stream") }.mapValues { it.value.absolutePath }
                    models.keys.filter { it.contains("_stream") }.forEach { models.remove(it) }
                    // MeanVC2 voiceprint voice (feat/meanvc2): the voiceprint file is valid only for this delivery; back on an RVC voice it is gone → the engine goes RVC
                    val hadMv2 = models.remove(com.taocrypt.micmask.MeanVc2Stream.SHELL_EMB) != null
                    repeat(n) {
                        val name = data.readString() ?: ""
                        val pfd = data.readFileDescriptor()
                        if (pfd != null && name.isNotEmpty()) {
                            // Shell cannot read the App's private directory (reopening via /proc/self/fd is also denied by SELinux), so copy into shell's own directory
                            pfd.use { p ->
                                val size = p.statSize
                                val ch = FileInputStream(p.fileDescriptor).channel
                                // Synthesizers are stored per content in their own directory (s_<sampled checksum>), one per voice/timbre, mtimes unchanged:
                                // both the .ort cache and benchmark results can be reused across voices (previously all voices shared one filename, and a single switch invalidated and rebuilt everything)
                                val dir = if (name.contains("_stream")) java.io.File(MODEL_DIR, "s_" + java.lang.Long.toHexString(sampleCrc(ch, size)) + "_" + size) else java.io.File(MODEL_DIR)
                                val dst = java.io.File(dir, name)
                                // 2.1.4-alpha.9 standard names atri48_stream_* → micmask_stream_*: if an old-name file exists in the same-content directory, rename it and keep using it (no re-copy, mtime unchanged, benchmark config migrates)
                                if (com.taocrypt.micmask.SynthNames.adoptLegacy(dir, name, size))
                                    slog('I', "Synthesizer renamed: ${com.taocrypt.micmask.SynthNames.legacyName(name)} → $name (${dir.name}, reusing existing files, no re-copy)")
                                val same = dst.length() == size && (name.contains("_stream") ||
                                    sampleCrc(ch, size) == dst.takeIf { it.exists() }?.let { f -> java.io.RandomAccessFile(f, "r").use { sampleCrc(it.channel, size) } })
                                if (!same) {
                                    if (!dir.mkdirs() && !dir.isDirectory) throw java.io.IOException(ModelDirDiag.TAG + "${dir.path}: cannot create subdirectory (" + ModelDirDiag.kindName(pathKind(dir.path).first) + ")")
                                    val t0 = System.currentTimeMillis()
                                    val tmpF = java.io.File(dir, "$name.part")
                                    ch.position(0)
                                    FileInputStream(p.fileDescriptor).use { i -> java.io.FileOutputStream(tmpF).use { o -> i.channel.position(0); i.copyTo(o, 1 shl 20) } }
                                    if (!tmpF.renameTo(dst)) throw java.io.IOException("rename $name")
                                    slog('I', "Copying model $name ${size shr 20}MB in ${System.currentTimeMillis() - t0}ms")
                                    // Rebuild the whole engine only when base models (HuBERT/RMVPE) content changes
                                    if (!name.contains("_stream") && name != com.taocrypt.micmask.MeanVc2Stream.SHELL_EMB && synchronized(loadedNames) { name in loadedNames }) rebuildEngine = true
                                }
                                if (dir.name.startsWith("s_")) dir.setLastModified(System.currentTimeMillis())
                                models[name] = dst
                            }
                            got += name
                        }
                    }
                    // Synthesizer changed (different file, same name or not, streaming↔compatible): mark it so the old synthesizer session is dropped before the next inference start
                    val newSynth = models.filterKeys { it.contains("_stream") }.mapValues { it.value.absolutePath }
                    val hasMv2 = models.containsKey(com.taocrypt.micmask.MeanVc2Stream.SHELL_EMB)
                    if ((newSynth != oldSynth || hadMv2 || hasMv2) && engine != null) synthDirty = true
                    if (hadMv2 != hasMv2) slog('I', "Voice engine → ${if (hasMv2) "MeanVC2 voiceprint" else "RVC"}")
                    else if (hadMv2 && hasMv2) slog('I', "Voiceprint→voiceprint: hot-swappable (only the target voiceprint changes, model not reloaded)")
                    if (newSynth != oldSynth) clearSessionTier("Voice changed")
                    pruneSynthDirs()
                    slog('I', "Received models ${got.joinToString()}")
                    reply?.writeNoException()
                    reply?.writeString(null)
                    return true
                }
                TX_LIVE_BENCH -> {
                    val retune = data.dataAvail() >= 16 && readTune(data)
                    // round7 N2: performance tests and inference start / reload are serialized (engineLock). Previously load ran directly on a binder thread, concurrent with engine-start,
                    // and when benchmarking 6 thread / vocoder combinations in a row, new engines were built while large arrays of the old engine (retrieval index, vocoder split) were still referenced, exhausting the injection process's Java heap
                    val my = startSeq.incrementAndGet()
                    val r = withEngineLock("Benchmark") {
                        val liveAi = running && liveExternal && liveRvcHere
                        if (retune || profileKey != null || safeKey != null || rebuildEngine) retireEngine()   // Threads/tier changed: rebuild together with the feature model at the new thread count
                        else engine?.stop()
                        System.gc()
                        slog('I', "Performance test started: heap ${heapLine()}${if (liveAi) " (AI voice changing: inference restarts after the test)" else ""}")
                        val res = try {
                            val e = ensureEngine()
                            synthDirty = false
                            e.load({ msg -> engineState = msg; engineProgress() }, force = true)
                            engineState = ""
                            e.benchSummary + (if (e.benchCfg.isNotEmpty()) "§" + e.benchCfg else "")
                        } catch (oom: OutOfMemoryError) {
                            engine?.let { e -> engine = null; runCatching { e.release() } }; engineState = ""
                            System.gc()
                            slog('E', "Performance test failed: injector out of memory (heap ${heapLine()}), inference engine released")
                            "Failed: out of memory, models released (stop voice changing, then use Settings > Stop injection and retry)"
                        } catch (t: Throwable) { slog('E', "Performance test failed", t); "Failed: " + describe(t) }
                        slog('I', "Performance test finished: heap ${heapLine()}")
                        if (liveAi && running && my == startSeq.get()) coldStart(my)
                        res
                    }
                    reply?.writeNoException()
                    reply?.writeString(r)
                    return true
                }
                TX_MIC_MUTE -> {
                    val op = data.readInt()
                    if (op == 1) setMicMute(data.readInt() == 1, "App")
                    reply?.writeNoException()
                    reply?.writeInt(MUTE_MAGIC)
                    reply?.writeInt(if (micMuted) 1 else 0)
                    return true
                }
                TX_TARGET_USERS -> {
                    val n = data.readInt().coerceIn(0, 256)
                    val m = HashMap<Int, Set<Int>?>()
                    repeat(n) {
                        val aid = data.readInt(); val c = data.readInt()
                        m[aid] = if (c < 0) null else (0 until c.coerceAtMost(64)).map { data.readInt() }.toSet()
                    }
                    pendingUserFilter = m
                    reply?.writeNoException()
                    reply?.writeInt(TARGET_USERS_MAGIC)
                    return true
                }
                TX_USER_APPS -> {
                    val me = data.readInt()
                    val list = runCatching { userApps(me) }.getOrElse { slog('W', "Failed to list clone apps: ${describe(it)}"); emptyList() }
                    reply?.writeNoException()
                    reply?.writeInt(USER_APPS_MAGIC)
                    reply?.writeInt(list.size)
                    list.forEach { u -> reply?.writeInt(u.id); reply?.writeInt(u.flags); reply?.writeString(u.type); reply?.writeString(u.name); reply?.writeInt(u.pkgs.size); u.pkgs.forEach { reply?.writeString(it) } }
                    return true
                }
                TX_RVC_CALIBRATE -> {
                    val epoch = calibrationEpoch.incrementAndGet()
                    val clear = data.readInt() == 1
                    val semitones = data.readFloat()
                    val result = runCatching {
                        require(semitones.isFinite())
                        fun checkIdle() = check(!running && epoch == calibrationEpoch.get()) { "Calibration unavailable or session changed" }
                        synchronized(engineLock) { checkIdle(); readTune(data) }
                        // Warmups can change the caller's affinity. A Binder worker must never inherit a trial mask.
                        val task = FutureTask {
                            synchronized(engineLock) { checkIdle(); calibrate(clear, epoch, semitones) }
                        }
                        Thread(task, "rvc-calibration").start()
                        try { task.get() } catch (ex: InterruptedException) {
                            calibrationEpoch.compareAndSet(epoch, epoch + 1)
                            Thread.currentThread().interrupt()
                            throw ex
                        } catch (ex: ExecutionException) { throw ex.cause ?: ex }
                    }.getOrElse { "Failed: " + describe(it) }
                    slog('I', result)
                    reply?.writeNoException()
                    reply?.writeString(result)
                    return true
                }
                TX_LOG_DUMP -> {
                    val since = data.readLong()
                    val (next, lines) = logSince(since)
                    reply?.writeNoException()
                    reply?.writeLong(next)
                    reply?.writeStringArray(lines)
                    return true
                }
                TX_LIVE_MONITOR -> {
                    setMonitor(data.readInt() == 1)
                    reply?.writeNoException()
                    return true
                }
                TX_LIVE_CAPTURE -> {
                    val result = previewCommand(data.readInt())
                    reply?.writeNoException()
                    for (value in result) reply?.writeInt(value)
                    return true
                }
                TX_LIVE_FX -> {
                    val n = data.readInt().coerceIn(0, 64)
                    val a = FloatArray(n) { data.readFloat() }
                    fx.set(a); fxLast = a
                    // after-211: AI post-processing source appended by the App (legacy App does not send it → -2); log one line when it changes
                    val pf = if (data.dataAvail() >= 4) data.readInt() else -2
                    if (pf != fxPostSrc) {
                        fxPostSrc = pf
                        if (pf in 0..2) slog('I', "Post-FX (AI) → ${postFxLabel(pf)}" + if (pf != 0 && a.size > FxChain.P_GATE) {
                            val g = a[FxChain.P_GATE]; " noise gate=${if (g > -79f) "${g}dB (may clip word tails)" else "off"} output=${if (a.size > FxChain.P_OUT) "%.1f".format(a[FxChain.P_OUT]) else "?"}dB" } else "")
                    }
                    reply?.writeNoException()
                    return true
                }
                TX_VP_ENROLL -> {
                    val op = data.readInt()
                    when (op) {
                        1 -> vpEnrollStart(if (data.dataAvail() >= 4) data.readInt() else com.taocrypt.micmask.Voiceprint.ENROLL_S)
                        0 -> vpEnrollCancel()
                    }
                    reply?.writeNoException()
                    reply?.writeInt(VP_ENROLL_MAGIC)
                    val st = vpEnState
                    reply?.writeInt(st); reply?.writeInt(vpEnPos / SR); reply?.writeFloat(vpEnLevel); reply?.writeInt(vpEnErr); reply?.writeString(vpEnDetail)
                    if (st == 3) {
                        val e = vpEnEmb ?: FloatArray(0)
                        reply?.writeFloat(vpEnCons); reply?.writeInt(vpEnWin); reply?.writeInt(e.size); e.forEach { reply?.writeFloat(it) }
                    }
                    // after-211 op=3: followed by [VP_SCORES_MAGIC] n(int) n×float = similarities measured live after the current voiceprint enrollment (the App computes a suggested threshold)
                    if (op == 3) {
                        val sims = com.taocrypt.micmask.SpeakerGate.calibNow()
                        reply?.writeInt(VP_SCORES_MAGIC); reply?.writeInt(sims.size); sims.forEach { reply?.writeFloat(it) }
                    }
                    return true
                }
                TX_LIVE_RELOAD -> {
                    val ok = running && liveExternal && engine != null
                    slog('I', "Voice change during change: ${if (ok) "hot swap (old voice keeps sounding, crossfades to the new synthesizer when ready)" else "not in AI voice changing, ignored"}")
                    if (ok) hotSwapEngine()
                    reply?.writeNoException()
                    reply?.writeInt(if (ok) 1 else 0)
                    return true
                }
                TX_LIVE_TUNE -> {
                    val reload = readTune(data)
                    if (reload && engine != null) {
                        slog('I', "Advanced parameters changed, reloading model")
                        val wasRunning = running && liveExternal
                        val old = engine
                        val my = startSeq.incrementAndGet()
                        Thread({
                            // exitstuck: serialized with engine-start (engineLock). Previously no lock here: while a previous reload was still loading / benchmarking the same engine,
                            // a second parameter change (dragging a thread slider fires repeatedly) released it, closing the ORT session in the hands of a still-running thread (inferred cause of the injection process death after the 23:48:59 log)
                            withEngineLock("Model reload") {
                                if (engine === old) {
                                    try { retireEngine() } catch (e: Exception) {
                                        engineState = "Failed to release the old engine"
                                        slog('E', engineState, e)
                                        return@withEngineLock
                                    }
                                }
                                when {
                                    !wasRunning -> {}
                                    !running -> slog('I', "Reload model: voice changing stopped, inference not restarted")
                                    my != startSeq.get() -> slog('I', "Reload model: superseded by a newer adjustment")
                                    else -> coldStart(my)
                                }
                            }
                        }, "engine-retune").start()
                    }
                    reply?.writeNoException()
                    return true
                }
                TX_LIVE_SET -> {
                    liveSemis = data.readFloat()
                    engine?.semis = liveSemis
                    reply?.writeNoException()
                    return true
                }
                TX_SFX_PLAY -> {
                    val pfd = data.readFileDescriptor()
                    val gain = data.readFloat().coerceIn(0f, 2f)
                    val loop = data.readInt() == 1
                    val bytes = pfd?.let { readAll(it) } ?: ByteArray(0)
                    val n = bytes.size / 2
                    val a = ShortArray(n) { i -> ((bytes[2 * i].toInt() and 0xff) or (bytes[2 * i + 1].toInt() shl 8)).toShort() }
                    sfxPos = 0; sfxGain = gain; sfxLoop = loop; sfx = if (n > 0) a else null
                    slog('I', "Voice pack playback ${n * 1000L / SR}ms volume=$gain loop=$loop injecting=$running")
                    reply?.writeNoException()
                    reply?.writeInt(n)
                    return true
                }
                TX_SFX_STOP -> {
                    sfx = null
                    reply?.writeNoException()
                    return true
                }
                TX_OUT_STATE -> {
                    reply?.writeNoException()
                    val t = lastVoicedNs
                    reply?.writeInt(if (t == 0L) -1 else ((System.nanoTime() - t) / 1_000_000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                    reply?.writeInt(outRing.size() * 1000 / SR)
                    return true
                }
                TX_SYS_STAT -> {
                    reply?.writeNoException()
                    reply?.writeFloat(cpuPct()); reply?.writeFloat(cpuTemp())
                    reply?.writeInt(selfRssMb()); reply?.writeLong(underruns)
                    return true
                }
                TX_STATUS -> {
                    reply?.writeNoException()
                    reply?.writeString(status())
                    return true
                }
            }
        } catch (t: Throwable) {
            slog('E', "transact $code failed", t)
            lastError = describe(t)
            reply?.writeNoException()
            reply?.writeString("ERROR|$lastError")
            return true
        }
        return super.onTransact(code, data, reply, flags)
    }

    // ------------------------------------------------------------ core

    private fun hasRoutingPermission(): Boolean {
        val c = ctx ?: return false
        return c.checkPermission(
            "android.permission.MODIFY_AUDIO_ROUTING", Process.myPid(), Process.myUid()
        ) == 0
    }

    @Synchronized
    private fun arm(uids: IntArray, auto: Boolean, tmo: Long, live: Boolean = false): String? {
        disarm("re-arm")
        // round7 N12: system apps (system telephony com.android.phone uid 1001, etc.) cannot be taken over by injection; give a plain-language hint (already filtered on the App side)
        if (uids.any { CloneUids.appId(it) < 10000 }) return "Target includes system apps (uid ${uids.filter { CloneUids.appId(it) < 10000 }.joinToString()}, e.g. the system phone dialer); they cannot be voice-changed: only internet voice in apps like WeChat, QQ and games is supported"
        if (Build.VERSION.SDK_INT < 29) return "Android 10 or above is required"
        // In-process supply: no AudioPolicy registration, so MODIFY_AUDIO_ROUTING is not needed; if the shared channel cannot open, fall back to AudioPolicy (reason written to the log)
        var shm = false
        if (live && sinkWant == 1) {
            val e = ShmSink.open()
            if (e == null) { shm = true; ShmSink.setState(true) }
            else slog('W', "Cannot open in-process feed ($e); falling back to AudioPolicy injection this time")
        }
        if (!shm && !hasRoutingPermission()) return "The shell on this ROM does not have the MODIFY_AUDIO_ROUTING permission"
        val c = shellCtx ?: return "The service did not get a Context (Shizuku version too old?)"
        val audioManager = am ?: return "AudioManager unavailable"
        // round5: user filter sent by the App before this arm (per-user selection); not sent = unrestricted (legacy App / legacy config)
        targetUserFilter = pendingUserFilter ?: emptyMap(); pendingUserFilter = null
        // Specified app: also add the target package's uids under clone users (MIUI dual-app 999, clone profiles, etc.) to the rules (only users that were ticked)
        @Suppress("NAME_SHADOWING") val uids = expandCloneUids(uids)

        armGen++; cycling = false
        if (shm) {
            shmActive = true
            scopeAll = uids.isEmpty(); autoNoExclude = false
            // priv-app host: real-mic recording first declares privacy-sensitive (concurrent recording by the target app being silenced is harmless; it reads shared audio), and switches to non-privacy when silenced
            ShellAudioRecord.privacySensitive = inApp
            shmSeen.clear(); shmIdleSec = 0; shmIdleWarned = false
            slog('I', "Feed mode: in-process feed (module). AudioPolicy not registered; target apps must be in the module whitelist and started after it takes effect" +
                (if (inApp) "; real mic uses privacy-sensitive recording (switched to non-privacy when muted)" else ""))
        } else {
            ShellAudioRecord.privacySensitive = false
            buildAndRegister(uids, c, audioManager)?.let { return it }
        }

        targetUids = uids
        baseRecCount = recCount()
        trigger = ""
        autoStart = auto
        timeoutMs = if (tmo > 0) tmo else 60_000L
        playPos = -1
        targetSeenRecording = false
        phase = "WAITING"
        lastError = ""
        running = true
        if (live) phase = "LIVE"
        worker = Thread({ if (live) liveLoop() else loop() }, "micmask-inject-pcm").apply { isDaemon = true; start() }
        slog('I', "ARMED uids=${uids.joinToString()} baseRec=$baseRecCount auto=$auto pcm=${pcm.size}")
        return null
    }

    /** Build AudioPolicy + mix, register it, and build the injection track; returns null on success. Shared by arm and "re-takeover after call start" */
    private fun buildAndRegister(uids: IntArray, c: Context, audioManager: AudioManager): String? {
        try {
            val ruleCls = Class.forName("android.media.audiopolicy.AudioMixingRule")
            val ruleB = Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder")
            val mixCls = Class.forName("android.media.audiopolicy.AudioMix")
            val mixB = Class.forName("android.media.audiopolicy.AudioMix\$Builder")
            val polCls = Class.forName("android.media.audiopolicy.AudioPolicy")
            val polB = Class.forName("android.media.audiopolicy.AudioPolicy\$Builder")
            val I = Integer.TYPE

            val rb = ruleB.getConstructor().newInstance()
            // New systems: setTargetMixRole(MIX_ROLE_INJECTOR); legacy systems fall back to setTargetMixType(MIX_TYPE_RECORDERS)
            val roleOk = runCatching {
                ruleB.getMethod("setTargetMixRole", I)
                    .invoke(rb, ruleCls.getField("MIX_ROLE_INJECTOR").getInt(null))
            }.isSuccess
            if (!roleOk) {
                ruleB.getMethod("setTargetMixType", I)
                    .invoke(rb, mixCls.getField("MIX_TYPE_RECORDERS").getInt(null))
            }
            val ruleUid = ruleCls.getField("RULE_MATCH_UID").getInt(null)
            scopeAll = uids.isEmpty()
            autoNoExclude = false
            val rule: Any
            if (!scopeAll) {
                for (u in uids) ruleB.getMethod("addMixRule", I, Any::class.java).invoke(rb, ruleUid, Integer.valueOf(u))
                rule = ruleB.getMethod("build").invoke(rb)
            } else {
                // Auto-detect: take over by recording source (MIC / CAMCORDER / VOICE_RECOGNITION / VOICE_COMMUNICATION / UNPROCESSED)
                val rulePreset = ruleCls.getField("RULE_MATCH_ATTRIBUTE_CAPTURE_PRESET").getInt(null)
                val aab = Class.forName("android.media.AudioAttributes\$Builder")
                // 0 DEFAULT and 10 VOICE_PERFORMANCE are also taken over (same as SRVR); our own recording is excluded by uid below
                for (p in intArrayOf(0, 1, 5, 6, 7, 9, 10)) {
                    val b = aab.getConstructor().newInstance()
                    aab.getMethod("setCapturePreset", I).invoke(b, p)
                    val attr = aab.getMethod("build").invoke(b)
                    ruleB.getMethod("addMixRule", I, Any::class.java).invoke(rb, rulePreset, attr)
                }
                // Exclude shell (our own real-mic recording) and the MicMask App, otherwise the injected audio would be recorded back
                val ex = runCatching {
                    for (u in listOf(Process.myUid(), ShellAudioRecord.REC_UID, callerUid).filter { it >= 0 }.distinct())
                        ruleB.getMethod("excludeMixRule", I, Any::class.java).invoke(rb, ruleUid, Integer.valueOf(u))
                }
                val built = if (ex.isSuccess) runCatching { ruleB.getMethod("build").invoke(rb) }.getOrNull() else null
                if (built == null) autoNoExclude = true
                rule = built ?: buildPresetRuleNoExclude(ruleB, ruleCls, mixCls)
                slog('I', "Auto-detect scope: exclusion rule=${if (autoNoExclude) "unsupported (shell uses VOICE_PERFORMANCE recording instead)" else "excluded uid ${Process.myUid()},${ShellAudioRecord.REC_UID},$callerUid"}")
            }

            val fmt = AudioFormat.Builder()
                .setSampleRate(SR)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .build()
            val mb = mixB.getConstructor(ruleCls).newInstance(rule)
            mixB.getMethod("setRouteFlags", I).invoke(mb, mixCls.getField("ROUTE_FLAG_LOOP_BACK").getInt(null))
            mixB.getMethod("setFormat", AudioFormat::class.java).invoke(mb, fmt)
            val mix = mixB.getMethod("build").invoke(mb)

            val pb = polB.getConstructor(Context::class.java).newInstance(c)
            polB.getMethod("addMix", mixCls).invoke(pb, mix)
            val pol = polB.getMethod("build").invoke(pb)

            val rc = AudioManager::class.java.getMethod("registerAudioPolicy", polCls)
                .invoke(audioManager, pol) as Int
            if (rc != 0) return "registerAudioPolicy returned $rc"
            policy = pol
            mixObj = mix

            val t = newInjectTrack(pol, mix)
            if (t == null || t.state != AudioTrack.STATE_INITIALIZED) {
                runCatching { t?.release() }
                unregister()
                return lastTrackErr.ifEmpty { "Injection channel not initialized (state=${t?.state})" }
            }
            t.play()
            track = t
        } catch (t: Throwable) {
            unregister()
            lastError = describe(t)
            slog('E', "arm failed", t)
            dumpAudioDiag()
            return lastError
        }

        return null
    }

    /** Recording-source rule without exclusion rules (when the system does not support excludeMixRule) */
    private fun buildPresetRuleNoExclude(ruleB: Class<*>, ruleCls: Class<*>, mixCls: Class<*>): Any {
        val I = Integer.TYPE
        val rb = ruleB.getConstructor().newInstance()
        val roleOk = runCatching { ruleB.getMethod("setTargetMixRole", I).invoke(rb, ruleCls.getField("MIX_ROLE_INJECTOR").getInt(null)) }.isSuccess
        if (!roleOk) ruleB.getMethod("setTargetMixType", I).invoke(rb, mixCls.getField("MIX_TYPE_RECORDERS").getInt(null))
        val rulePreset = ruleCls.getField("RULE_MATCH_ATTRIBUTE_CAPTURE_PRESET").getInt(null)
        val aab = Class.forName("android.media.AudioAttributes\$Builder")
        for (p in intArrayOf(0, 1, 5, 6, 7, 9)) {
            val b = aab.getConstructor().newInstance()
            aab.getMethod("setCapturePreset", I).invoke(b, p)
            ruleB.getMethod("addMixRule", I, Any::class.java).invoke(rb, rulePreset, aab.getMethod("build").invoke(b))
        }
        return ruleB.getMethod("build").invoke(rb)
    }

    private fun startPlayback(why: String) {
        if (playPos < 0) {
            playPos = 0
            phase = "PLAYING"
            slog('I', "Injection started ($why)")
        }
    }

    private fun loop() {
        // ⚠️ Never write pure 0: WeChat treats all-zero data as "microphone disabled / recording error" and aborts directly.
        // Use ±3 LSB white noise (about -80 dBFS, inaudible) as comfort noise underneath.
        val rnd = java.util.Random()
        val noise = ByteArray(SR * FRAME_BYTES) // 1 second, looped
        run {
            var i = 0
            while (i < noise.size) {
                val v = rnd.nextInt(7) - 3
                noise[i] = (v and 0xff).toByte(); noise[i + 1] = ((v shr 8) and 0xff).toByte()
                noise[i + 2] = noise[i]; noise[i + 3] = noise[i + 1]
                i += FRAME_BYTES
            }
        }
        var noisePos = 0
        val armedAt = System.currentTimeMillis()
        var lastPoll = 0L
        var recording = false
        var leadLeft = 0
        var finishedAt = 0L
        try {
            while (running) {
                val now = System.currentTimeMillis()
                if (now - lastPoll >= 80) {
                    lastPoll = now
                    runCatching { cloneCheck() }
                    val was = recording
                    recording = isTargetRecording()
                    if (recording) targetSeenRecording = true
                    if (recording && !was && autoStart && playPos < 0) {
                        leadLeft = LEAD_SILENCE_MS / 10
                        phase = "LEAD"
                    }
                    // Target stopped recording (user released to send) and we have already played through → wrap up and restore the real microphone
                    if (!recording && was && playPos >= 0) {
                        slog('I', "Target stopped recording, ending injection")
                        break
                    }
                }
                if ((now - armedAt > timeoutMs && !recording) || now - armedAt > 300_000L) {
                    slog('I', "Timed out after ${timeoutMs}ms, ending injection")
                    break
                }
                if (phase == "LEAD") {
                    if (leadLeft-- <= 0) startPlayback("Target started recording")
                }

                val t = track ?: break
                val data = pcm
                val pos = playPos
                if (pos in 0 until data.size) {
                    val n = minOf(CHUNK_BYTES, data.size - pos)
                    val w = t.write(data, pos, n)
                    if (w < 0) { lastError = "AudioTrack.write=$w"; break }
                    playPos = pos + w
                    if (playPos >= data.size) {
                        phase = "TAIL"
                        finishedAt = System.currentTimeMillis()
                    }
                } else {
                    if (noisePos + CHUNK_BYTES > noise.size) noisePos = 0
                    t.write(noise, noisePos, CHUNK_BYTES)
                    noisePos += CHUNK_BYTES
                    // Manual mode / target not recording at all: wrap up ourselves 1.5 seconds after playback finishes
                    if (phase == "TAIL" && !recording && now - finishedAt > 1500) break
                }
            }
        } catch (t: Throwable) {
            lastError = describe(t)
            slog('E', "loop", t)
        }
        if (running) disarm("loop-end")
    }

    // ------------------------------------------------------------ shell-side logs

    private val logRing = ArrayDeque<Pair<Long, String>>()
    private var logSeq = 0L
    private val logFmt = java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US)

    private var a11yFailed = false
    private var a11yPrevSrc = -1
    private var a11yFloor = -60f
    private var a11yPeak = -200f
    private var a11yChkSec = -1
    private var tgtSilSec = 0
    private var a11yIdle = 0
    /** Raw microphone level peaks per second over the last 3 s (from alpha.18: per-second maximum; before, a snapshot of one 10 ms frame per second, and with source 7 noise suppression outputting all-zero between words the snapshot was often -120 dB) */
    private val lvlHist = ArrayDeque<Float>()

    // ---- alpha.18 (recsilent): local recording leaking into the injection channel / switching source when the target is silenced by the system
    /** Watchdog → main loop: local recording was routed into the injection channel (REMOTE_SUBMIX); ask the main loop to rebuild only the local recording and switch source (non-0 = request time, value is the reason code 1=measured channel leak 2=preventive) */
    @Volatile private var ownLoopReq = 0
    @Volatile private var ownLoopTries = 0
    @Volatile private var ownLoopLastNs = 0L
    /** Confirmed for this voice-change session: when local recording uses source 7 it shares one call input with the target's source 7 and is routed into the injection channel together → local recording no longer uses source 7 */
    @Volatile private var avoidVoip = false
    /** round7 N5: local recording sources already tried when the leak was not source 7 / all tried and still leaking (hand over to policy re-registration) */
    private val micShareTried = java.util.Collections.synchronizedSet(LinkedHashSet<Int>())
    @Volatile private var micShareGaveUp = false
    /** This leak was measured locally before (persisted voip_share.txt): when the target opens its mic on source 7, switch the local side off source 7 in advance */
    @Volatile private var voipShareLearned: Boolean? = null
    private fun voipShareKnown(): Boolean = voipShareLearned ?: runCatching { java.io.File(MODEL_DIR, "voip_share.txt").exists() }.getOrDefault(false).also { voipShareLearned = it }
    private fun learnVoipShare(why: String) {
        if (voipShareKnown()) return
        voipShareLearned = true
        runCatching { java.io.File(MODEL_DIR, "voip_share.txt").writeText("${Build.MANUFACTURER}/${Build.MODEL} sdk=${Build.VERSION.SDK_INT} $why\n") }
        slog('I', "Source switch: remembered that on this device \"both call recordings (source 7) share an input and are routed into the injection channel together\" ($why); in future, when the target opens the mic on source 7, this device will switch away from source 7 in advance (use recording source ${avoidSrc()})")
    }
    /**
     * round10 P1 (OnePlus Ace6T): when local source 7 and the target's source 7 record at the same time, the local side is silenced by the system (the target preempts it). Measured in this voice-change session → [avoidVoip];
     * after persisting voip_silence.txt, later when loudspeaker-call fallback / an undecidable plan falls back, if the target is also on source 7, do not return to source 7.
     */
    @Volatile private var voipSilenceLearned: Boolean? = null
    private fun voipSilenceKnown(): Boolean = voipSilenceLearned ?: runCatching { java.io.File(MODEL_DIR, "voip_silence.txt").exists() }.getOrDefault(false).also { voipSilenceLearned = it }
    private fun learnVoipSilence(why: String) {
        if (voipSilenceKnown()) return
        voipSilenceLearned = true
        runCatching { java.io.File(MODEL_DIR, "voip_silence.txt").writeText("${Build.MANUFACTURER}/${Build.MODEL} sdk=${Build.VERSION.SDK_INT} $why\n") }
        slog('I', "Source switch: remembered that on this device \"local source 7 gets preemptively muted by the target's source 7\" ($why); in future, when the target uses source 7, this device will no longer fall back to source 7 (use recording source ${avoidSrc()})")
    }
    /** round10: local source 7 is confirmed to conflict with the target's source 7 (shared-input leak / preempted and silenced), measured this session or from the persisted record */
    private fun voip7Conflict(): Boolean = avoidVoip || voipShareKnown() || voipSilenceKnown()
    /** Software auto-gain (used when switched to a low-gain recording source) */
    private val agc = SoftAgc()

    // ---- round8 (alpha.20): vivo-specific source-switch / re-takeover fixes (non-vivo keeps alpha.19 behavior)
    /** vivo / iQOO models (Build.MANUFACTURER / BRAND). The round8 recorder / Douyin fixes apply only on these models */
    private val vivoDev: Boolean = Build.MANUFACTURER.equals("vivo", true) || Build.BRAND.equals("vivo", true) || Build.BRAND.equals("iqoo", true) ||
        Build.MANUFACTURER.contains("vivo", true) || Build.BRAND.contains("iqoo", true)
    /** round8 P0-a: time of the most recent "rebuild local recording only" (source switch, no policy re-registration); if the target moves to the real mic within 2 s after it, re-take over immediately (not limited to calls) */
    @Volatile private var ownOnlyNs = 0L
    /**
     * round16 item 11 (vivo, douyin-retest 21:54:56): when local source 7 and target source 7 share one call input (VOIP_TX), after switching the local source 7 away,
     * the target still hangs on that shared input and the system reports device 25 (injection channel), yet Douyin records the original voice for the whole clip → inferred that the device number is untrustworthy (the shared input is in fact still on the body mic).
     * Before alpha.18, "re-registering the injection policy" made the target reopen onto the injection channel (measured in old-dy at 18:03:04). So after a local source-switch rebuild,
     * if the target is still recording, re-register the policy once (quick re-takeover: build new first, then remove old). Non-0 = time the local source-switch rebuild completed
     */
    @Volatile private var shareRetakeNs = 0L
    /** round16 P1-c: target uids already given a mic-stop diagnosis in this voice-change session (liveLoop thread) */
    private val p1cDone = HashSet<Int>()
    @Volatile private var ownOnlyTgDev = ""
    @Volatile private var ownOnlyLogged = false
    /** round8 P1-b: time of the most recent recording rebuild; stream breaks within 1.5 s after it do not count toward automatic downgrading */
    @Volatile private var lastRecRebuildNs = 0L
    /** Device summary of target recording (not us, not a carrier-call recording), for "target device X → Y after source switch" logs */
    private fun tgDevs(): String = runCatching {
        val list = am?.activeRecordingConfigurations ?: return ""
        val gu = android.media.AudioRecordingConfiguration::class.java.getMethod("getClientUid")
        list.filter { val u = gu.invoke(it) as Int; u >= 10000 && u != callerUid && u != Process.myUid() && u != ShellAudioRecord.REC_UID && !telephonyRec(it) }
            .joinToString(",") { "${gu.invoke(it)}:${runCatching { it.audioDevice?.type }.getOrNull()}" }
    }.getOrDefault("")
    /** round8 P0-b: target uid currently silenced by the system (same criteria as targetSilenced) */
    private fun silencedTargetUids(): Set<Int> = if (shmActive) emptySet() else runCatching {
        val list = am?.activeRecordingConfigurations ?: return emptySet()
        val c = android.media.AudioRecordingConfiguration::class.java
        val gu = c.getMethod("getClientUid"); val gs = c.getMethod("isClientSilenced")
        list.filter { val u = gu.invoke(it) as Int; u >= 10000 && u != callerUid && u != Process.myUid() && u != ShellAudioRecord.REC_UID && gs.invoke(it) == true && !telephonyRec(it) }
            .map { gu.invoke(it) as Int }.toSet()
    }.getOrDefault(emptySet())
    /** Target uids currently recording */
    private fun recordingTargetUids(): Set<Int> = recordingTargets().map { it.first }.toSet()
    /**
     * round8 P1-a: what to switch to when avoiding source 7. vivo: prefer UNPROCESSED(9) (when the system declares support), else VOICE_RECOGNITION(6);
     * both differ from the target's commonly used src 1 and will not share an input with the recorder / Douyin again; if the target happens to use that source too, switch to the other one, and use 1 only as a last resort.
     * Non-vivo: keep MIC(1) from alpha.18/19.
     */
    private fun avoidSrc(): Int {
        if (!vivoDev) return android.media.MediaRecorder.AudioSource.MIC
        val tg = targetSources()
        val unp = Build.VERSION.SDK_INT >= 24 && runCatching { am?.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true" }.getOrDefault(false)
        val order = (if (unp) listOf(9, 6) else listOf(6)) + 1
        return order.firstOrNull { it !in tg } ?: order.first()
    }
    /** Enable auto-gain when switched to a low-gain recording source (9 / 6) (vivo V2329A measured: source 9 peaks -57~-76 dB, source 6 -59~-64 dB, below the AI silence threshold) */
    private fun agcFor(src: Int, refDb: Float) {
        if (src != 9 && src != 6) return
        // round9 (alpha.21): source 9 initial +12 → +20 dB; target peaks at least -36 dB (normal speech on source 7 is -34~-37 dB).
        // alpha.20 Douyin D2: the target came from low-level history before the source switch (about -45 dB), gain only reached +2~+5 dB, input -59~-63 dB pressed against the AI silence threshold of -60 dB and was skipped
        val g0 = 20f
        val ref = maxOf(refDb, AGC_MIN_TARGET_DB)
        agc.start(ref, g0)
        slog('I', "Auto gain: on (switched to recording source $src), target speech peak ${"%.0f".format(agc.targetDb)}dB (reference ${"%.0f".format(refDb)}dB, lower bound ${"%.0f".format(AGC_MIN_TARGET_DB)}dB), initial +${"%.0f".format(minOf(g0, agc.maxGainDb))}dB (upper bound +${"%.0f".format(agc.maxGainDb)} dB${if (agc.maxGainDb < EchoPolicy.AGC_MAX_DEFAULT_DB) ", loudspeaker limit" else ""})")
    }
    private val AGC_MIN_TARGET_DB = -36f
    // ---- round9 (alpha.21, vivo): targets known to "definitely be silenced by the system when local recording is on" are no longer source-switched
    /** vivo system Recorder: V2329A (OriginOS, Android 14) measured silenced under every local recording source / accessibility combination; normal only when local recording is off (rec2-triage) */
    private val VIVO_SYS_RECORDER = "com.android.bbksoundrecorder"
    /** "All ineffective" persistence: one "package name + system fingerprint" per line, recognizing only this device's current Build.FINGERPRINT (re-judged after a system upgrade) */
    private val tsFailFile get() = java.io.File(MODEL_DIR, "tgt_silence_fail.txt")
    private val tsFailPkgs: MutableSet<String> by lazy {
        java.util.Collections.synchronizedSet(HashSet<String>().apply {
            runCatching { if (tsFailFile.isFile) tsFailFile.readLines().forEach { l -> val a = l.trim().split(' '); if (a.size >= 2 && a[1] == Build.FINGERPRINT) add(a[0]) } }
        })
    }
    private fun silenceHopeless(pkg: String): Boolean = vivoDev && pkg.isNotEmpty() && (pkg == VIVO_SYS_RECORDER || pkg in tsFailPkgs)
    private fun tsFailSave(pkgs: Collection<String>, why: String) {
        val add = pkgs.filter { it.isNotEmpty() && it != VIVO_SYS_RECORDER && it !in tsFailPkgs }
        if (add.isEmpty()) return
        tsFailPkgs += add
        runCatching { tsFailFile.writeText(tsFailPkgs.sorted().joinToString("") { "$it ${Build.FINGERPRINT}\n" }) }
            .onFailure { slog('W', "Source switch: failed to record \"all ineffective\" result: ${describe(it)}") }
        slog('I', "Source switch: remembered ${add.joinToString(",")} on this device (${Build.FINGERPRINT}) source switching was all ineffective when opening the mic ($why); in future it will not switch sources when muted, prompting Link instead")
    }
    private fun tsFailForget(pkg: String, why: String) {
        if (pkg !in tsFailPkgs) return
        tsFailPkgs -= pkg
        runCatching { tsFailFile.writeText(tsFailPkgs.sorted().joinToString("") { "$it ${Build.FINGERPRINT}\n" }) }
        slog('I', "Source switch: $pkg is no longer muted by the system when this device opens the mic ($why), removed from the \"all ineffective\" record")
    }
    /**
     * round11 P1-c: Settings "clear source-switch records". Deletes the two learned records "all source switches ineffective" (tgt_silence_fail.txt) and "local source 7 gets preempted and silenced by the target" (voip_silence.txt),
     * and clears the in-memory records too (conflicts already confirmed in the current voice-change session, avoidVoip, are untouched). One-line result returned to the App.
     */
    private fun clearSwitchRecords(): String {
        val names = listOf("tgt_silence_fail.txt", "voip_silence.txt")
        val gone = names.filter { n -> val f = java.io.File(MODEL_DIR, n); f.exists() && f.delete() }
        tsFailPkgs.clear(); voipSilenceLearned = false
        val msg = if (gone.isEmpty()) "No source-switch records" else "Deleted ${gone.joinToString(", ")}"
        slog('I', "Source switch: user cleared source-switch records ($MODEL_DIR): $msg")
        return msg
    }
    /** Target uid → package name (recording sessions first, then PackageManager, finally clone identification by appId) */
    private fun pkgOfUid(u: Int): String = recordingTargets().firstOrNull { it.first == u }?.second?.takeIf { it.isNotEmpty() }
        ?: runCatching { shellCtx?.packageManager?.getNameForUid(u)?.substringBefore(':') }.getOrNull()?.takeIf { it.isNotEmpty() }
        ?: targetAppPkgs[CloneUids.appId(u)].orEmpty()

    // ---- round5: "specified app" per-user selection
    /** User filter sent by the App before the next arm (appId → allowed userIds; null = unrestricted) */
    @Volatile private var pendingUserFilter: Map<Int, Set<Int>?>? = null
    /** User filter effective for this voice-change session (taken from pendingUserFilter at arm time; not received = empty table = all unrestricted, same as legacy Apps) */
    @Volatile private var targetUserFilter: Map<Int, Set<Int>?> = emptyMap()

    class UserApps(val id: Int, val flags: Int, val type: String, val name: String, val pkgs: List<String>)

    /**
     * List installed apps of every user other than [me] (the App's user), for the "specified app" clone listing.
     * Users: UserManager.getUsers (hidden API; shell / root have MANAGE_USERS) → `pm list users` if that fails;
     * Apps: PackageManager.getInstalledPackagesAsUser (hidden API; needs INTERACT_ACROSS_USERS) → `pm list packages --user N` if that fails.
     */
    private fun userApps(me: Int): List<UserApps> {
        val c = shellCtx ?: ctx ?: return emptyList()
        val infos = LinkedHashMap<Int, Triple<Int, String, String>>()   // id → (flags, type, name)
        runCatching {
            val um = c.getSystemService(Context.USER_SERVICE) as android.os.UserManager
            (android.os.UserManager::class.java.getMethod("getUsers").invoke(um) as List<*>).forEach { ui ->
                if (ui == null) return@forEach
                val k = ui.javaClass
                val id = k.getField("id").getInt(ui)
                val flags = runCatching { k.getField("flags").getInt(ui) }.getOrDefault(0)
                val type = runCatching { k.getField("userType").get(ui) as? String }.getOrNull().orEmpty()
                val name = runCatching { k.getField("name").get(ui) as? String }.getOrNull().orEmpty()
                infos[id] = Triple(flags, type, name)
            }
        }
        val me0 = Process.myUid()
        if (infos.size <= 1 && (me0 == 0 || me0 == 2000)) runCatching {
            val p = ProcessBuilder("pm", "list", "users").redirectErrorStream(true).start()
            val txt = p.inputStream.bufferedReader().readText(); p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)
            CloneUids.parsePmUserInfos(txt).forEach { (id, name, flags) -> if (id !in infos) infos[id] = Triple(flags, "", name) }
        }
        if (infos.isEmpty()) runCatching { listUserIds(c).first.forEach { infos[it] = Triple(0, "", "") } }
        val out = ArrayList<UserApps>()
        val PM = android.content.pm.PackageManager::class.java
        for ((id, inf) in infos) {
            if (id == me) continue
            val pk = runCatching {
                @Suppress("UNCHECKED_CAST")
                (PM.getMethod("getInstalledPackagesAsUser", Integer.TYPE, Integer.TYPE).invoke(c.packageManager, 0, id) as List<android.content.pm.PackageInfo>).map { it.packageName }
            }.getOrNull() ?: if (me0 == 0 || me0 == 2000) runCatching {
                val p = ProcessBuilder("pm", "list", "packages", "--user", id.toString()).redirectErrorStream(true).start()
                val txt = p.inputStream.bufferedReader().readText(); p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)
                txt.lineSequence().filter { it.startsWith("package:") }.map { it.removePrefix("package:").trim() }.toList()
            }.getOrNull() else null
            out += UserApps(id, inf.first, inf.second, inf.third, pk.orEmpty())
        }
        slog('I', "Clone apps: " + out.joinToString("; ") { "user ${it.id} (${it.name.ifEmpty { "?" }} type=${it.type.ifEmpty { "-" }} flags=0x${Integer.toHexString(it.flags)})${it.pkgs.size} items" }.ifEmpty { "no users besides the main profile" })
        return out
    }

    // ---- specified-app coverage of app clones (12-15): AudioMixingRule matches exactly by uid, and the same package under a clone user is a different uid
    /** Our own uids (injection process / recording identity / MicMask App), excluded when judging clones */
    private fun selfUids(): Set<Int> = setOf(Process.myUid(), ShellAudioRecord.REC_UID, callerUid).filter { it >= 0 }.toSet()

    /**
     * All user ids on this device (including MIUI dual-app 999, clone profiles, work profiles, etc.). Try in order: UserManager.getUserHandles / getUsers (hidden API,
     * shell / root have MANAGE_USERS) → getUserProfiles (public API, same profile group) → when both yield only the primary user, run `pm list users` under shell / root.
     * Return value and how it was obtained (for logging).
     */
    private fun listUserIds(c: Context): Pair<List<Int>, String> {
        val out = LinkedHashSet<Int>(); val how = ArrayList<String>()
        val um = runCatching { c.getSystemService(Context.USER_SERVICE) as? android.os.UserManager }.getOrNull()
        if (um != null) {
            runCatching {
                @Suppress("UNCHECKED_CAST")
                val l = android.os.UserManager::class.java.getMethod("getUserHandles", java.lang.Boolean.TYPE).invoke(um, true) as List<android.os.UserHandle>
                l.forEach { out += it.hashCode() }   // UserHandle.hashCode() == getIdentifier()
                if (l.isNotEmpty()) how += "getUserHandles"
            }
            if (out.size <= 1) runCatching {
                val l = android.os.UserManager::class.java.getMethod("getUsers").invoke(um) as List<*>
                l.forEach { ui -> ui?.javaClass?.getField("id")?.getInt(ui)?.let { out += it } }
                if (l.isNotEmpty()) how += "getUsers"
            }
            runCatching {
                val l = um.userProfiles
                val n = out.size
                l.forEach { out += it.hashCode() }
                if (out.size > n || how.isEmpty()) how += "getUserProfiles"
            }
        }
        val me = Process.myUid()
        if (out.size <= 1 && (me == 0 || me == 2000)) runCatching {
            val p = ProcessBuilder("pm", "list", "users").redirectErrorStream(true).start()
            val txt = p.inputStream.bufferedReader().readText()
            p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)
            val l = CloneUids.parsePmUsers(txt)
            if (l.isNotEmpty()) { out += l; how += "pm list users" }
        }
        if (out.isEmpty()) out += CloneUids.userId(callerUid.coerceAtLeast(0))
        return out.toList() to how.joinToString("+").ifEmpty { "none" }
    }

    /** Uid of package [pkg] under user [userId]; null when not installed / not found. [why] records the reason when not found (for logging) */
    private fun uidInUser(c: Context, pkg: String, userId: Int, appId: Int, why: MutableList<String>): Int? {
        val pm = c.packageManager
        val PM = android.content.pm.PackageManager::class.java
        val r = runCatching {
            runCatching { PM.getMethod("getPackageUidAsUser", String::class.java, Integer.TYPE, Integer.TYPE).invoke(pm, pkg, 0, userId) as Int }
                .getOrElse { e -> if (e is NoSuchMethodException) PM.getMethod("getPackageUidAsUser", String::class.java, Integer.TYPE).invoke(pm, pkg, userId) as Int else throw e }
        }
        r.getOrNull()?.let { return it }
        val e = r.exceptionOrNull().let { if (it is java.lang.reflect.InvocationTargetException) it.targetException ?: it else it }
        if (e is android.content.pm.PackageManager.NameNotFoundException) return null   // Not installed under this user
        // No cross-user permission (a priv-app in system-permission mode lacks INTERACT_ACROSS_USERS): confirm installation in the same profile group via LauncherApps
        val ok = runCatching {
            val la = c.getSystemService(Context.LAUNCHER_APPS_SERVICE) as android.content.pm.LauncherApps
            la.isPackageEnabled(pkg, android.os.UserHandle.getUserHandleForUid(CloneUids.uidOf(userId, appId)))
        }
        if (ok.getOrNull() == true) return CloneUids.uidOf(userId, appId)
        why += "user $userId: ${e?.javaClass?.simpleName ?: "?"}${if (ok.isFailure) "/LauncherApps ${ok.exceptionOrNull()?.javaClass?.simpleName}" else ""}"
        return null
    }

    /**
     * "Specified app": add every target package's uids under all users (only users where it is actually installed), logging per package "injection target: package name → uid a,b".
     * Auto-detect scope (empty uids) is returned unchanged. MicMask itself / the local-monitoring placeholder uid are not expanded.
     */
    private fun expandCloneUids(uids: IntArray): IntArray {
        cloneAdds = 0; cloneChkNs = 0L
        if (uids.isEmpty()) { targetAppPkgs = emptyMap(); return uids }
        val c = shellCtx ?: ctx ?: run { targetAppPkgs = emptyMap(); return uids }
        val t0 = System.nanoTime()
        val self = selfUids().map { CloneUids.appId(it) }.toSet()
        val (users, how) = runCatching { listUserIds(c) }.getOrElse { listOf(0) to "failed: ${describe(it)}" }
        val pkgs = HashMap<Int, String>()
        val all = ArrayList<Int>(); uids.forEach { all += it }
        val lines = ArrayList<String>(); val why = ArrayList<String>()
        for (u in uids) {
            val aid = CloneUids.appId(u)
            if (!CloneUids.isAppUid(u) || aid in self || u == Process.LAST_APPLICATION_UID) { lines += "uid $u (not expanded)"; continue }
            val names = runCatching { c.packageManager.getPackagesForUid(u)?.toList() }.getOrNull().orEmpty()
            val pkg = names.firstOrNull()
            if (pkg == null) { lines += "uid $u (package name not found, not expanded)"; continue }
            pkgs[aid] = pkg
            val mine = LinkedHashSet<Int>(); mine += u
            val allow = targetUserFilter[aid]
            for (usr in users) {
                if (usr == CloneUids.userId(u)) continue
                if (allow != null && usr !in allow) continue   // round5: users that were not ticked are not added
                val x = runCatching { uidInUser(c, pkg, usr, aid, why) }.getOrNull() ?: continue
                if (CloneUids.appId(x) == aid) mine += x   // Different appId = something else, do not add
            }
            all += mine
            lines += CloneUids.line(if (names.size > 1) "$pkg (shared uid: ${names.joinToString("/")})" else pkg, mine) +
                (if (allow != null) " (only users ${allow.sorted().joinToString(",")})" else " (all users)")
        }
        targetAppPkgs = pkgs
        val res = CloneUids.merge(uids, all)
        slog('I', "Injection targets: " + lines.joinToString("; ") + " (users ${users.joinToString(",")}, from $how, ${(System.nanoTime() - t0) / 1_000_000}ms)" +
            (if (why.isNotEmpty()) "; not found: ${why.take(4).joinToString(", ")}" else ""))
        return res
    }

    /**
     * Clone uid discovered while recording (clone user created after the voice-change session started, or a user not enumerated at start): same appId as a target, uid not in the rules →
     * add it to targetUids and quickly re-take over once while AudioPolicy injection is active (build the new policy first, then remove the old). Checked at most once per 600 ms, at most 8 additions per voice-change session.
     */
    private fun cloneCheck() {
        if (scopeAll || !running || cycling) return
        val ids = targetAppPkgs
        if (ids.isEmpty() || cloneAdds >= CloneUids.MAX_RUNTIME_ADDS) return
        val now = System.nanoTime()
        if (now - cloneChkNs < 600_000_000L) return
        cloneChkNs = now
        val list = runCatching { am?.activeRecordingConfigurations }.getOrNull() ?: return
        val gu = runCatching { android.media.AudioRecordingConfiguration::class.java.getMethod("getClientUid") }.getOrNull() ?: return
        val self = selfUids()
        val cur = targetUids
        val found = list.mapNotNull { runCatching { gu.invoke(it) as Int }.getOrNull() }
            .filter { CloneUids.isNewClone(it, cur, ids.keys, self) && CloneUids.allowed(it, targetUserFilter) }.distinct()
        if (found.isEmpty()) return
        val add = found.take(CloneUids.MAX_RUNTIME_ADDS - cloneAdds)
        cloneAdds += add.size
        targetUids = CloneUids.merge(cur, add)
        val desc = add.joinToString(", ") { "${ids[CloneUids.appId(it)]}(uid $it, user ${CloneUids.userId(it)})" }
        if (shmActive || policy == null) {
            slog('I', "Injection targets: found clone during recording $desc, added to targets (${if (shmActive) "in-process feed, no re-registration needed" else "policy not registered"}); target uids ${targetUids.joinToString(",")}")
            return
        }
        slog('I', "Injection targets: found clone during recording $desc, added to injection rules; target uids ${targetUids.joinToString(",")}")
        quickRetake("Clone uid added to the injection rules ${recDetail()}")
    }
    /** Audio mode name (for logging) */
    private fun modeName(m: Int): String = when (m) { 0 -> "0 Normal"; 1 -> "1 Ringtone"; 2 -> "2 Call"; 3 -> "3 VoIP call"; 4 -> "4 Call recording"; 5 -> "5 Call transcription"; -9 -> "?"; else -> "$m" }
    /** Whether local recording is currently silenced by the system */
    private fun ownSilenced(r: android.media.AudioRecord?): Boolean? = if (r == null || Build.VERSION.SDK_INT < 29) null else runCatching {
        val sid = r.audioSessionId
        am?.activeRecordingConfigurations?.firstOrNull { it.clientAudioSessionId == sid }?.isClientSilenced
    }.getOrNull()
    /** Scene snapshot for source-switch logs: local/target silenced state, audio mode, all recording sessions */
    private fun swCtx(r: android.media.AudioRecord?): String =
        "local muted=${ownSilenced(r)} target muted=${targetSilenced()} audio mode=${modeName(runCatching { am?.mode ?: -9 }.getOrDefault(-9))} local device=${runCatching { r?.routedDevice?.type }.getOrNull()} ${recDetail()}"
    /** Recording sources of the target app (deduplicated); empty when unseen */
    /**
     * round7 N8: carrier-call recording (sources 2/3/4 VOICE_UPLINK/DOWNLINK/CALL, or device TYPE_TELEPHONY=18, e.g. a Xiaomi recorder recording a phone call).
     * It goes over the baseband and AudioPolicy injection cannot take it over, so it is not a voice-change target (triggers no mic-open detection / call takeover / source switch)
     */
    private fun telephonyRec(r: android.media.AudioRecordingConfiguration): Boolean =
        r.clientAudioSource in 2..4 || runCatching { r.audioDevice?.type == 18 }.getOrDefault(false)

    private fun targetSources(): Set<Int> = runCatching {
        val list = am?.activeRecordingConfigurations ?: return emptySet()
        val gu = android.media.AudioRecordingConfiguration::class.java.getMethod("getClientUid")
        list.filter { val u = gu.invoke(it) as Int; u >= 10000 && u != callerUid && u != Process.myUid() && u != ShellAudioRecord.REC_UID && (scopeAll || u in targetUids) && !telephonyRec(it) }
            .map { it.clientAudioSource }.toSet()
    }.getOrDefault(emptySet())
    @Volatile private var a11yKickLastNs = 0L
    @Volatile private var a11yKicks = 0
    /**
     * After registering an accessibility uid, redo a "concurrent-recording arbitration recalculation" once: AOSP 14's setA11yServicesUids only changes the list and does not trigger updateUidStates_l,
     * and the system (AccessibilityManagerService) overwrites it with its own list when changing accessibility state. Recalculation happens only on recording start/stop, uid-state changes, and call-mode changes,
     * so after re-registering, open a very short recording and stop it again to make the system recalculate against the new list (inferred, unverified on vivo). At most once per 2 s.
     */
    private fun a11yKick(src: Int) {
        val now = System.nanoTime()
        if (now - a11yKickLastNs < 2_000_000_000L) return
        a11yKickLastNs = now; a11yKicks++
        runCatching {
            val res = ShellAudioRecord.create(src, SR, SR / 50 * 2 * 2, shellCtx, false) { _, _ -> }
            val r = res.rec ?: return
            try { r.startRecording(); Thread.sleep(40); r.stop() } finally { r.release() }
        }.onFailure { if (a11yKicks <= 1) slog('W', "Source switch: extra arbitration recompute failed: ${describe(it)}") }
        if (a11yKicks <= 3) slog('I', "Source switch: extra arbitration recompute after re-registering accessibility uid (very short recording toggle, attempt $a11yKicks times)${recDetail()}")
    }

    /** Some other app (not ourselves) has a recording silenced by the system */
    private fun targetSilenced(): Boolean = if (shmActive) false else runCatching {
        val list = am?.activeRecordingConfigurations ?: return false
        val c = android.media.AudioRecordingConfiguration::class.java
        val gu = c.getMethod("getClientUid"); val gs = c.getMethod("isClientSilenced")
        list.any { val u = gu.invoke(it) as Int; u >= 10000 && u != callerUid && u != Process.myUid() && u != ShellAudioRecord.REC_UID && gs.invoke(it) == true && !telephonyRec(it) }
    }.getOrDefault(false)

    /** Some other app (uid≥10000, not ourselves) is recording */
    private fun appRecording(): Boolean = runCatching {
        val list = am?.activeRecordingConfigurations ?: return false
        val gu = android.media.AudioRecordingConfiguration::class.java.getMethod("getClientUid")
        list.any { val u = gu.invoke(it) as Int; u >= 10000 && u != callerUid && u != Process.myUid() && u != ShellAudioRecord.REC_UID && !telephonyRec(it) }
    }.getOrDefault(false)

    /** Returns the package name when the foreground app is a voice-change target, otherwise null. Manual targets: uid in the target list; auto-detect: third-party apps (not MicMask, not the system UI / permission dialog / launcher) */
    private fun fgTarget(): String? = runCatching {
        val pkg = fgPkg().takeIf { it != "?" && it.isNotBlank() } ?: return null
        val uid = runCatching { shellCtx?.packageManager?.getApplicationInfo(pkg, 0)?.uid }.getOrNull() ?: return null
        if (uid < 10000 || uid == callerUid || uid == Process.myUid() || uid == ShellAudioRecord.REC_UID || pkg == ctx?.packageName) return null
        if (!scopeAll) return if (uid in targetUids) pkg else null
        val p = pkg.lowercase()
        if (p.contains("systemui") || p.contains("permissioncontroller") || p.contains("packageinstaller") || p.contains("launcher")) null else pkg
    }.getOrNull()

    @Volatile private var a11yThread: Thread? = null
    @Volatile private var a11yOn = false
    private var a11yLast = ""

    /** Uids of system-enabled accessibility services (AccessibilityManagerService registers only these too) */
    private fun sysA11yUids(): List<Int> = runCatching {
        val c = shellCtx ?: return emptyList()
        val v = android.provider.Settings.Secure.getString(c.contentResolver, "enabled_accessibility_services") ?: ""
        v.split(':').mapNotNull { it.substringBefore('/').takeIf { p -> p.isNotBlank() } }.distinct()
            .mapNotNull { p -> runCatching { c.packageManager.getPackageUid(p, 0) }.getOrNull() ?: runCatching { c.packageManager.getApplicationInfo(p, 0).uid }.getOrNull() }
    }.getOrDefault(emptyList())

    /** Call AudioSystem.setA11yServicesUids (hidden API) to add/remove ourselves in the accessibility uid list; the system overwrites it when accessibility settings change, so re-register periodically */
    private fun a11yBoost(on: Boolean, quiet: Boolean = false): Boolean = runCatching {
        if (Build.VERSION.SDK_INT < 29) return false
        val mine = listOf(Process.myUid(), ShellAudioRecord.REC_UID).distinct()
        val uids = (sysA11yUids() + if (on) mine else emptyList()).distinct()
        val key = uids.joinToString(",")
        if (quiet && key == a11yLast) {
            // Re-register even when the list is unchanged: the system may have just overwritten it
        }
        val m = Class.forName("android.media.AudioSystem").getDeclaredMethod("setA11yServicesUids", IntArray::class.java)
        m.isAccessible = true
        val r = m.invoke(null, uids.toIntArray())
        a11yOn = on
        if (!quiet || key != a11yLast) slog('I', "Accessibility uid ${if (on) "registered" else "restored"} [$key] → $r")
        a11yLast = key
        (r as? Int ?: 0) == 0
    }.getOrElse { if (!quiet) slog('W', "Failed to register accessibility uid: ${describe(it)}"); false }

    @Volatile private var rootProbed = false
    /** Root debugging: print identity and available root options, scouting for direct root-mode support later (without going through Shizuku) */
    private fun rootProbe(out: (String) -> Unit) {
        fun sh(c: String) = runCatching {
            val p = ProcessBuilder("timeout", "4", "sh", "-c", c).redirectErrorStream(true).start()
            p.inputStream.bufferedReader().readText().trim().take(300).also { p.waitFor() }
        }.getOrElse { "ERR ${it.message}" }
        fun f(path: String) = java.io.File(path).exists()
        out("ROOT recording identity uid=${ShellAudioRecord.REC_UID} (MICMASK_ROOT_ID=${System.getenv("MICMASK_ROOT_ID")})")
        out("ROOT id: ${sh("id")}")
        out("ROOT selinux: ${sh("cat /proc/self/attr/current; echo; getenforce")}")
        out("ROOT methods: magisk=${f("/data/adb/magisk")} ksu=${f("/data/adb/ksu")} apatch=${f("/data/adb/ap")} su=${sh("command -v su")}")
        out("ROOT su version: ${sh("su -v 2>&1; su -V 2>&1")}")
        out("ROOT su switch to shell: ${sh("su 2000 -c id 2>&1 || su shell -c id 2>&1")}")
        out("ROOT shizuku process: ${sh("ps -A -o USER,PID,NAME 2>/dev/null | grep -i shizuku")}")
        out("ROOT audio policy: ${sh("dumpsys media.audio_policy 2>/dev/null | grep -iE 'silenc|Capture|uid 10' | head -15")}")
    }

    /**
     * Background diagnostics (once per 10 s): cgroup, current big-core frequency/cap, temperature, whether the App is on the battery whitelist, foreground app. Unreadable items are written as ?.
     * 2.1.1-alpha.6: shell cannot read /sys/class/thermal (alpha.4 was all ?), temperature tries in order: thermal zone → system temperature service (binder,
     * IThermalService.getCurrentTemperatures) → /sys/class/power_supply/battery/temp → dumpsys thermalservice (at most once per 60 s, result cached).
     * Whitelist status is checked once per 60 s. All binder / small-file reads; dumpsys is used only when the first three all fail
     */
    private fun bgDiag(): String {
        fun rd(path: String) = runCatching { java.io.File(path).readText().trim() }.getOrNull()
        val cg = rd("/proc/self/cgroup")?.lines()?.filter { it.isNotBlank() }?.joinToString(";") { it.substringAfter(':') } ?: "?"
        val big = com.taocrypt.micmask.CpuPin.bigCores()
        val cores = (if (big.isEmpty()) (0 until Runtime.getRuntime().availableProcessors()).toList() else big.sorted())
        val freq = cores.joinToString(" ") { c ->
            val cur = rd("/sys/devices/system/cpu/cpu$c/cpufreq/scaling_cur_freq")?.toLongOrNull()?.div(1000)
            val mx = rd("/sys/devices/system/cpu/cpu$c/cpufreq/scaling_max_freq")?.toLongOrNull()?.div(1000)
            "cpu$c=${cur ?: "?"}/${mx ?: "?"}"
        }
        return "cgroup=$cg | freq MHz (now/limit) $freq | temp ${diagTemp()} | thermal status ${thermalStatus()} | App battery whitelist ${appWhitelisted()} | foreground ${fgPkg()}"
    }

    private val diagBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    /** Run background diagnostics on a separate thread (skip if the previous run has not finished), not occupying the real-time mic-reading thread; run duration appended at the end of the line */
    private fun diagAsync() {
        if (!diagBusy.compareAndSet(false, true)) return
        Thread({
            try { val t0 = System.nanoTime(); val d = bgDiag(); slog('I', "Background diag: $d | diag took ${(System.nanoTime() - t0) / 1_000_000}ms") }
            catch (_: Throwable) {} finally { diagBusy.set(false) }
        }, "micmask-diag").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
    }

    private var tempSrcBad = 0          // Bits: 1 zone 2 hal 4 battery
    private var zoneMiss = 0
    private var dumpTempT = 0L
    private var dumpTempV = "?"

    private fun diagTemp(): String {
        fun rd(path: String) = runCatching { java.io.File(path).readText().trim() }.getOrNull()
        fun c(v: Float) = if (v > 1000f) v / 1000f else v
        if (tempSrcBad and 1 == 0) {
            val z = zoneTemp()
            if (z != null) return "%.1f°C(%s)".format(z.first, z.second)
            // When thermal zones exist but are all invalid, retry next time (may just be temporarily invalid); give up on zones only after 3 consecutive failures
            if (++zoneMiss >= 3) tempSrcBad = tempSrcBad or 1
        }
        if (tempSrcBad and 2 == 0) {
            val h = halTemps()
            if (h != null) return h
            tempSrcBad = tempSrcBad or 2
        }
        if (tempSrcBad and 4 == 0) {
            val b = rd("/sys/class/power_supply/battery/temp")?.toFloatOrNull()
            if (b != null && b / 10f in -20f..80f) return "Battery %.1f°C(battery)".format(b / 10f)
            tempSrcBad = tempSrcBad or 4
        }
        val now = System.nanoTime()
        if (dumpTempT == 0L || now - dumpTempT > 60_000_000_000L) {
            dumpTempT = now
            dumpTempV = runCatching {
                val p = ProcessBuilder("dumpsys", "thermalservice").redirectErrorStream(true).start()
                val lines = p.inputStream.bufferedReader().useLines { it.take(200).toList() }
                p.waitFor()
                val re = Regex("mValue=([0-9.]+), mType=(\\d+), mName=([^,]+)")
                val ts = lines.dropWhile { !it.contains("Current temperatures from HAL") }.drop(1).takeWhile { it.contains("Temperature{") }
                    .mapNotNull { re.find(it)?.destructured?.let { (v, t, n) -> Triple(v.toFloat(), t.toInt(), n.trim()) } }
                fmtTemps(ts) ?: "?"
            }.getOrDefault("?") + "(dumpsys)"
        }
        return dumpTempV
    }

    /** Type: 0 CPU 1 GPU 2 battery 3 skin (android.os.Temperature) */
    private fun fmtTemps(ts: List<Triple<Float, Int, String>>): String? {
        if (ts.isEmpty()) return null
        val ok = ts.filter { tempValid(it.third, it.first) }
        fun mx(type: Int) = ok.filter { it.second == type }.maxByOrNull { it.first }
        val parts = listOfNotNull(mx(0)?.let { "CPU %.1f(%s)".format(it.first, it.third) }, mx(3)?.let { "Skin %.1f(%s)".format(it.first, it.third) }, mx(2)?.let { "Battery %.1f(%s)".format(it.first, it.third) })
        return if (parts.isEmpty()) ok.maxByOrNull { it.first }?.let { "%.1f°C(%s)".format(it.first, it.third) } else parts.joinToString(" ") + "°C"
    }

    private var thermalSvc: Any? = null
    /** System temperature service (hidden API IThermalService; shell has DEVICE_POWER); returns null when unavailable */
    private fun halTemps(): String? = runCatching {
        val svc = thermalSvc ?: run {
            val b = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "thermalservice") as android.os.IBinder
            Class.forName("android.os.IThermalService\$Stub").getMethod("asInterface", android.os.IBinder::class.java).invoke(null, b)
        }.also { thermalSvc = it }
        @Suppress("UNCHECKED_CAST")
        val arr = svc!!.javaClass.getMethod("getCurrentTemperatures").invoke(svc) as Array<Any>
        val tc = Class.forName("android.os.Temperature")
        val ts = arr.map { t -> Triple((tc.getMethod("getValue").invoke(t) as Float), (tc.getMethod("getType").invoke(t) as Int), (tc.getMethod("getName").invoke(t) as String)) }
        fmtTemps(ts)
    }.getOrNull()

    private fun thermalStatus(): String = runCatching {
        if (Build.VERSION.SDK_INT < 29) return@runCatching "?"
        val pm = shellCtx?.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager ?: return@runCatching "?"
        val st = pm.currentThermalStatus
        val hr = if (Build.VERSION.SDK_INT >= 30) runCatching { pm.getThermalHeadroom(10) }.getOrDefault(Float.NaN) else Float.NaN
        "$st" + if (hr.isNaN()) "" else " headroom%.2f".format(hr)
    }.getOrDefault("?")

    private var wlT = 0L
    private var wlV = "?"
    /** Whether the App (not the shell process) is on the battery-optimization whitelist; checked once per 60 s */
    private fun appWhitelisted(): String {
        val now = System.nanoTime()
        if (wlT != 0L && now - wlT < 60_000_000_000L) return wlV
        wlT = now
        wlV = runCatching {
            val pkg = ctx?.packageName ?: return@runCatching "?"
            val pm = (shellCtx ?: ctx)?.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager ?: return@runCatching "?"
            if (pm.isIgnoringBatteryOptimizations(pkg)) "yes" else "no"
        }.getOrDefault("?")
        return wlV
    }

    /** Foreground app package name: ActivityTaskManager hidden interface (API 31+ getFocusedRootTaskInfo / older getFocusedStackInfo) → fall back to the foreground process list */
    private fun fgPkg(): String {
        runCatching {
            val atm = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)!!
            val info = runCatching { atm.javaClass.getMethod("getFocusedRootTaskInfo").invoke(atm) }.getOrNull()
                ?: runCatching { atm.javaClass.getMethod("getFocusedStackInfo").invoke(atm) }.getOrNull()
            val cn = info?.let { i -> runCatching { i.javaClass.getField("topActivity").get(i) }.getOrNull() } as? android.content.ComponentName
            if (cn != null) return cn.packageName
        }
        return runCatching {
            val am2 = (shellCtx ?: ctx)?.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager ?: return@runCatching "?"
            am2.runningAppProcesses?.firstOrNull { it.importance == android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND && it.pid != Process.myPid() }
                ?.let { it.pkgList?.firstOrNull() ?: it.processName } ?: "?"
        }.getOrDefault("?")
    }

    // ------------------------------------------------------------ watchdog (2.1.1 exitstuck)

    @Volatile private var guardAppPid = -1
    @Volatile private var guardAppUid = -1
    @Volatile private var guardToken: android.os.IBinder? = null
    @Volatile private var lastBeatMs = android.os.SystemClock.elapsedRealtime()
    private val guardExiting = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Called at injection-process start (in the constructor) for shell / root injection processes: singleton (clear older injection processes), restore accessibility uids a previous process may have left behind, start the watchdog thread.
     * Not called in system-permission mode (service lives in the App process).
     */
    private fun guardStart(pkg0: String?) {
        val pkg = pkg0 ?: "com.taocrypt.micmask"
        slog('I', "Injector started: pid=${Process.myPid()} uid=${Process.myUid()}")
        // callfail diagnostics: register this process (deleted on clean self-exit), land stdout/stderr in a file, land Java uncaught exceptions in a file
        checkModelDir("Injector start")
        InjectorGuard.markStart()
        slog('I', "Injector stdio: ${InjectorGuard.redirectStdio()}")
        installCrashHandler()
        if (!InjectorGuard.acquire(pkg) { lv, m -> slog(lv, m) }) {
            // A newer injection process exists: this process has not registered any injection yet, end directly
            InjectorGuard.markCleanExit()
            Process.killProcess(Process.myPid())
        }
        // If the previous injection process vanished without self-cleanup (crash / killed), grab its shell-side logcat (background thread, does not slow startup)
        Thread({ runCatching { InjectorGuard.capturePrevious { lv, m -> slog(lv, m) } }.onFailure { slog('W', "Failed to capture previous injector log: ${describe(it)}") } },
            "injector-postmortem").apply { isDaemon = true; start() }
        // If the previous injection process was SIGKILLed / crashed, the accessibility uid it registered stays in audioserver (AudioPolicy is unregistered by the system when the process dies; this one is not).
        // Without a Context the system's accessibility service list cannot be read, so leave it alone (otherwise real accessibility services would also be cleared)
        if (pkg0 != null) runCatching { a11yBoost(false) }
        liftHeapLimit()
        Thread({ guardLoop(pkg) }, "injector-guard").apply { isDaemon = true; start() }
    }

    /**
     * callfail: Java uncaught exceptions in the injection process (Shizuku user service / auto-start) land in a file first (the App imports them later), then go through guardExit to unregister injection and end.
     * The auto-start path ShellMain already installed a handler (it also calls guardExit); chain ahead of it here. Native crashes (SIGSEGV etc.) never reach here and rely on logcat capture at the next start.
     */
    private fun installCrashHandler() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val sw = java.io.StringWriter(); e.printStackTrace(java.io.PrintWriter(sw))
                InjectorGuard.writeJavaCrash(t.name, sw.toString())
                slog('E', "Injector uncaught exception (thread ${t.name})", e)
                System.err.println("MicMask injector uncaught in ${t.name}: $sw"); System.err.flush()
            }
            if (!guardExiting.get()) guardExit("Uncaught exception (thread ${t.name}): ${describe(e)}")
            prev?.uncaughtException(t, e)
        }
    }

    /**
     * round7 N2: injection processes started by app_process inherit dalvik.vm.heapgrowthlimit (mostly 256 MB). On vivo V2425A, after importing multiple voices + a performance test,
     * the Java heap filled to the top (target footprint 268435456 = growth limit) and PhaseLock / vocoder splitting / retrieval index / finally liveLoop all OOMed, stopping voice change.
     * Lift the growth limit as for largeHeap apps, relaxing the cap to dalvik.vm.heapsize (mostly 512 MB).
     */
    private fun liftHeapLimit() {
        val before = Runtime.getRuntime().maxMemory() shr 20
        val r = runCatching {
            hiddenApiOnce
            val vm = Class.forName("dalvik.system.VMRuntime")
            val rt = vm.getMethod("getRuntime").invoke(null)
            vm.getMethod("clearGrowthLimit").invoke(rt)
        }
        slog('I', "Java heap limit: ${before}MB → ${Runtime.getRuntime().maxMemory() shr 20}MB" + (r.exceptionOrNull()?.let { " (failed to lift growth limit: ${describe(it)})" } ?: " (growth limit lifted)"))
    }

    /** Current Java heap usage (for logging): used / cap in MB */
    private fun heapLine(): String = Runtime.getRuntime().let { "${(it.totalMemory() - it.freeMemory()) shr 20}/${it.maxMemory() shr 20}MB" }

    private fun guardLoop(pkg: String) {
        var frozenLogged = false
        var beatWarned = false
        var aliveLogged = false
        var maxIdle = 0L
        var lastTgtRecMs = android.os.SystemClock.elapsedRealtime()
        var lastRecPollMs = 0L
        while (!guardExiting.get()) {
            try { Thread.sleep(500) } catch (_: InterruptedException) { return }
            try {
                InjectorGuard.stopRequested()?.let { guardExit(it); return }
                val pid = guardAppPid
                if (pid < 0) continue   // App not registered yet (legacy App / just connected): answer stop requests only
                if (pid > 0 && !InjectorGuard.appAlive(pid, pkg)) { guardExit("The App process is gone (pid=$pid; possibly one-tap cleanup / force-stopped / crashed)"); return }
                val now = android.os.SystemClock.elapsedRealtime()
                val idle = now - lastBeatMs
                val armed = running || policy != null || shmActive
                if (idle < GUARD_BEAT_ARMED_MS) {
                    // round10 P0: App transaction resumed (mostly unfreeze / return to foreground) → log one line, for comparison against "how long frozen in the background"
                    if (aliveLogged || frozenLogged) slog('I', "Watchdog: App resumed transactions (previously idle ~${maxIdle / 1000}s with no transactions), injection kept throughout")
                    beatWarned = false; frozenLogged = false; aliveLogged = false; maxIdle = 0L; lastTgtRecMs = now; continue
                }
                maxIdle = idle
                val frozenWhy = if (pid > 0) InjectorGuard.appFrozenWhy(pid, guardAppUid) else null
                val frozen = frozenWhy != null
                if (frozen && !armed) {
                    if (!frozenLogged) { frozenLogged = true; slog('I', "Watchdog: App has had no transactions for ${idle / 1000}s, but it is frozen by the system ($frozenWhy); not handling yet") }
                    continue
                }
                if (armed) {
                    // round10 P0 (alpha.19 regression fix): vivo / Xiaomi etc. freeze backgrounded Apps wholesale (detection may not be readable), heartbeat stops but the process lives on.
                    // As long as the App process still exists (/proc visible and process name matches) or the token binder has not died, only log and keep injecting; a truly gone App is handled by appAlive / token death / stop requests.
                    val tok = guardToken
                    val tokAlive = tok?.isBinderAlive == true
                    if (pid == 0 && tok == null) {
                        // round11: /proc invisible and no token (legacy App / HELLO token read failed): cannot tell whether the App exists, only log and do not withdraw;
                        // App exit is still handled by stop requests (a legacy App sends no token, so there is no token-death callback)
                        if (!aliveLogged) {
                            aliveLogged = true
                            slog('W', "Watchdog: while injecting, App has ${idle / 1000}s had no transactions, App process not visible (/proc invisible) and no token, cannot confirm App state; log only, injection continues")
                        }
                        continue
                    }
                    val appStillThere = pid > 0 || tokAlive
                    if (appStillThere) {
                        if (!aliveLogged) {
                            aliveLogged = true
                            slog('I', "Watchdog: while injecting, App has ${idle / 1000}s had no transactions, but the App process is still alive (" +
                                (if (pid > 0) "pid=$pid" else "/proc invisible, token not dead") + "; freeze check: " + (frozenWhy ?: "none detected, inferred frozen by the system in the background") + "), injection continues")
                        }
                        if (now - lastRecPollMs >= 5000) { lastRecPollMs = now; if (runCatching { recCount() }.getOrDefault(0) > 0) lastTgtRecMs = now }
                        // Fallback: the App is alive yet unmanaged for a long time (truly stuck) — no transactions for ≥ 30 min, no target recording in the last 10 min, and not confirmed frozen.
                        // round11: effective only when /proc is visible (pid > 0); when /proc is invisible (hidepid, e.g. OPPO PKC110) only token death counts, and at the deadline only log
                        if (pid == 0 && !beatWarned && idle >= GUARD_BEAT_STUCK_MS && now - lastTgtRecMs >= GUARD_STUCK_NOREC_MS) {
                            beatWarned = true
                            slog('W', "Watchdog: while injecting, App has ${idle / 1000}s had no transactions and ${(now - lastTgtRecMs) / 1000}s had no target recording, but the App process is not visible and the token is alive; log only, injection continues (restore the real mic only when the token dies or a stop is requested)")
                        }
                        if (pid > 0 && !frozen && !beatWarned && idle >= GUARD_BEAT_STUCK_MS && now - lastTgtRecMs >= GUARD_STUCK_NOREC_MS) {
                            beatWarned = true
                            slog('W', "Watchdog: while injecting, App has ${idle / 1000}s had no transactions at all and ${(now - lastTgtRecMs) / 1000}s had no target recording (App may be stuck); withdrawing injection, restoring the real mic")
                            InjectorGuard.record("App had no transactions for ${idle / 1000}s and no target recording for a long time (pid=$pid); injection withdrawn")
                            guardCleanup("App unresponsive for a long time")
                        }
                        continue
                    }
                    if (!beatWarned) {
                        // App process invisible and token broken (the death callback missed it): the App is gone, withdraw injection
                        beatWarned = true
                        slog('W', "Watchdog: while injecting, App has ${idle / 1000}s had no transactions at all, App process not visible and token dead; withdrawing injection, restoring the real mic")
                        InjectorGuard.record("Heartbeat timeout ${idle / 1000}s (App process not visible, token dead); injection withdrawn")
                        guardCleanup("App token dead")
                    }
                } else if (idle >= GUARD_BEAT_IDLE_MS) {
                    guardExit("Idle and the App has had no transactions for ${idle / 1000}s (orphan injector process)"); return
                }
            } catch (t: Throwable) { slog('W', "Watchdog error: ${describe(t)}") }
        }
    }

    /** Unregister injection, restore accessibility uids / Bluetooth communication device; if disarm is stuck (lock held), unregister the policy directly after 1.5 s */
    private fun guardCleanup(why: String) {
        val t = Thread({ runCatching { disarm("guard: $why") } }, "guard-disarm").apply { isDaemon = true; start() }
        runCatching { t.join(1500) }
        if (t.isAlive) {
            slog('W', "Watchdog: disarm did not finish within 1.5 s ($why); unregistering the injection policy directly")
            running = false
            runCatching { track?.stop() }; runCatching { track?.release() }
            runCatching { if (shmActive) { ShmSink.close(); shmActive = false } }
            runCatching { unregister() }
        }
        runCatching { if (a11yOn) a11yBoost(false) }
        runCatching { btRestore("Watchdog: $why") }
    }

    /**
     * Injection process self-cleans and ends: unregister AudioPolicy, restore, then SIGKILL ourselves (avoid System.exit's atexit / static destructors, keeping out of the ORT thread pool).
     * The App may already be gone; cleanup records also land in a file ([InjectorGuard.LOG]) for the App to import at its next start / connection.
     */
    fun guardExit(why: String) {
        if (inApp) { runCatching { disarm("guard: $why") }; return }
        if (!guardExiting.compareAndSet(false, true)) return
        val armed = running || policy != null || shmActive
        slog('W', "Injector self-cleanup and exit: pid=${Process.myPid()} reason=$why injecting=$armed")
        InjectorGuard.record("Self-cleanup and exit: $why; injecting=$armed before exit")
        guardCleanup(why)
        runCatching { engine?.stop() }
        // mtknpu5: being ended here while compiling a Dimensity / Snapdragon NPU model (App exit / swiped away) does not count as a compile crash
        runCatching { com.taocrypt.micmask.MtkVocoder.clearRunningMarks("Injector self-cleanup: $why") }
        InjectorGuard.record("Injection unregistered and restored; ending the process")
        InjectorGuard.markCleanExit()
        System.out.flush()
        Process.killProcess(Process.myPid())
    }

    private fun slog(level: Char, msg: String, t: Throwable? = null) {
        if (lockHolder === Thread.currentThread()) lockProgressNs = System.nanoTime()   // round7 R1: a lock-holding thread with log output = making progress
        when (level) { 'E' -> Log.e(TAG, msg, t); 'W' -> Log.w(TAG, msg, t); else -> Log.i(TAG, msg) }
        val line = synchronized(logFmt) { logFmt.format(java.util.Date()) } + " $level [shell/${Thread.currentThread().name}] " + msg +
            (if (t != null) "\n" + Log.getStackTraceString(t) else "")
        synchronized(logRing) {
            logRing.addLast(++logSeq to line)
            while (logRing.size > 2000) logRing.removeFirst()
        }
    }


    private fun logSince(since: Long): Pair<Long, Array<String>> = synchronized(logRing) {
        val out = logRing.filter { it.first > since }.take(500)
        (out.lastOrNull()?.first ?: maxOf(since, logSeq - logRing.size)) to out.map { it.second }.toTypedArray()
    }

    // ------------------------------------------------------------ in-shell inference (unaffected by App background freezing / frequency reduction)

    /** Shell process: /data/local/tmp/micmask-models; system-permission mode (App process) cannot write there, so use the App's no_backup directory instead */
    private val MODEL_DIR: String get() =
        if (inApp && ctx != null) java.io.File(ctx.noBackupFilesDir, "injector-models").absolutePath else "/data/local/tmp/micmask-models"
    // ---- round5: model-directory self-check (12-10 vivo V2307A: directory cannot be created, ENOENT only reported when transferring models)
    @Volatile private var modelDirErr: String? = null

    /** lstat to see what the path is: type + symlink target / error name */
    private fun pathKind(p: String): Pair<ModelDirDiag.Kind, String?> = try {
        val m = android.system.Os.lstat(p).st_mode
        when {
            android.system.OsConstants.S_ISDIR(m) -> ModelDirDiag.Kind.DIR to null
            android.system.OsConstants.S_ISLNK(m) -> {
                val t = runCatching { android.system.Os.readlink(p) }.getOrNull()
                (if (java.io.File(p).exists()) ModelDirDiag.Kind.LINK_OK else ModelDirDiag.Kind.LINK_DANGLING) to t
            }
            android.system.OsConstants.S_ISREG(m) -> ModelDirDiag.Kind.FILE to null
            else -> ModelDirDiag.Kind.OTHER to null
        }
    } catch (e: android.system.ErrnoException) {
        if (e.errno == android.system.OsConstants.ENOENT) ModelDirDiag.Kind.MISSING to null
        else ModelDirDiag.Kind.UNKNOWN to (android.system.OsConstants.errnoName(e.errno) ?: "errno ${e.errno}")
    }

    private fun errnoOf(t: Throwable): String = (generateSequence(t) { it.cause }.firstOrNull { it is android.system.ErrnoException } as? android.system.ErrnoException)
        ?.let { android.system.OsConstants.errnoName(it.errno) ?: "errno ${it.errno}" } ?: "${t.javaClass.simpleName}: ${t.message}"

    /** A file can really be created in the directory (canWrite is unreliable for shell, so actually write one) */
    private fun dirWritable(p: String): String? = try {
        val f = java.io.File(p, ".mm_wtest_${Process.myPid()}")
        java.io.FileOutputStream(f).use { it.write(1) }; f.delete(); null
    } catch (t: Throwable) { errnoOf(t) }

    /**
     * Check / repair shell's model directory: create it if missing; delete and recreate broken symlinks and regular files; when it cannot be created / written, return a description carrying errno and path type (also written to the log).
     * System-permission mode (the no_backup directory in the App process) is not checked. The result is stored in [modelDirErr] and reported to the App as mdir= in status.
     */
    private fun checkModelDir(why: String): String? {
        if (inApp) return null
        val path = MODEL_DIR
        val (k, link) = pathKind(path)
        val parent = pathKind("/data/local/tmp").first
        val wErr = if (k == ModelDirDiag.Kind.DIR || k == ModelDirDiag.Kind.LINK_OK) dirWritable(path) else null
        var err: String? = null
        when (ModelDirDiag.action(k, wErr == null)) {
            ModelDirDiag.Action.OK -> {}
            ModelDirDiag.Action.FAIL -> err = ModelDirDiag.detail(path, k, parent, wErr ?: link, Process.myUid(), if (k == ModelDirDiag.Kind.LINK_OK) link else null)
            else -> {
                val remove = ModelDirDiag.action(k, false) == ModelDirDiag.Action.REMOVE_AND_MKDIR
                val e = runCatching {
                    if (remove) android.system.Os.remove(path)
                    android.system.Os.mkdir(path, "771".toInt(8))
                }.exceptionOrNull()?.let { errnoOf(it) } ?: dirWritable(path)
                if (e == null) slog('I', "Model dir: $path ${ModelDirDiag.kindName(k)}${link?.let { " → $it" } ?: ""}, ${if (remove) "deleted and " else ""}recreated ($why)")
                else err = ModelDirDiag.detail(path, k, parent, e, Process.myUid(), link)
            }
        }
        if (err != null) slog('E', "Model dir unavailable ($why): $err")
        else if (modelDirErr != null) slog('I', "Model dir available again ($why)")
        modelDirErr = err
        return err
    }

    /** Sampled fingerprint: read 64KB each at 1/4, 1/2, 3/4 and the end and compute CRC32 (without moving the stream position), to distinguish different same-size models */
    private fun sampleCrc(ch: java.nio.channels.FileChannel, size: Long): Long {
        val crc = java.util.zip.CRC32(); val buf = java.nio.ByteBuffer.allocate(64 * 1024)
        for (pos in longArrayOf(size / 4, size / 2, size * 3 / 4, maxOf(0L, size - buf.capacity()))) {
            buf.clear(); var p = pos
            while (buf.hasRemaining()) { val k = ch.read(buf, p); if (k <= 0) break; p += k }
            buf.flip(); crc.update(buf)
        }
        return crc.value
    }
    private val loadedNames = HashSet<String>()
    /** Synthesizer file changed; dropSynth is required before the next inference start */
    @Volatile private var synthDirty = false
    private val engineLock = Any()
    private val startSeq = AtomicLong()
    private val calibrationEpoch = AtomicLong()
    @Volatile private var calStatus = ""
    @Volatile private var rebuildEngine = false
    @Volatile private var profileKey: String? = null
    @Volatile private var rejectedKey: String? = null
    @Volatile private var safeKey: String? = null
    // ---- round7 R1 fallback: engineLock hold monitoring. Holding the lock beyond [ENGINE_STUCK_MS] with no progress from the holding thread in that time (logs / loading progress)
    // → record the stacks of engine-* and other threads, flag "inference load stuck" (status stuck=1); the App auto-restarts the injection process on this; a legacy App that does not handle it within 15 s self-cleans and exits
    @Volatile private var lockHolder: Thread? = null
    @Volatile private var lockTag = ""
    @Volatile private var lockSinceNs = 0L
    @Volatile private var lockProgressNs = 0L
    @Volatile private var engineStuck = false
    @Volatile private var engineStuckNs = 0L
    @Volatile private var lockWatch: Thread? = null
    private val ENGINE_STUCK_MS = 30_000L

    /** Run [body] holding engineLock, registering the holding thread / start time for stuck monitoring */
    private inline fun <T> withEngineLock(tag: String, body: () -> T): T = synchronized(engineLock) {
        val now = System.nanoTime()
        lockHolder = Thread.currentThread(); lockTag = tag; lockSinceNs = now; lockProgressNs = now
        ensureLockWatch()
        try { body() } finally { lockSinceNs = 0L; lockHolder = null; lockTag = "" }
    }

    private fun engineProgress() { if (lockHolder === Thread.currentThread()) lockProgressNs = System.nanoTime() }

    private fun ensureLockWatch() {
        if (lockWatch?.isAlive == true) return
        lockWatch = Thread({
            while (true) {
                try { Thread.sleep(1000) } catch (_: InterruptedException) { return@Thread }
                runCatching { lockWatchTick() }
            }
        }, "engine-lock-watch").apply { isDaemon = true; start() }
    }

    private fun lockWatchTick() {
        val since = lockSinceNs
        val now = System.nanoTime()
        if (engineStuck) {
            // Already flagged: the App did not restart us within 15 s (legacy App / App frozen) → this process self-cleans and exits; the next voice-change start will launch a new injection process
            if (!inApp && now - engineStuckNs > 15_000_000_000L) guardExit("Inference load stuck; the App did not restart the injector within 15 s")
            return
        }
        if (since == 0L) return
        val held = (now - since) / 1_000_000; val idle = (now - lockProgressNs) / 1_000_000
        if (held < ENGINE_STUCK_MS || idle < ENGINE_STUCK_MS) return
        engineStuck = true; engineStuckNs = now
        val h = lockHolder
        val sb = StringBuilder()
        runCatching {
            Thread.getAllStackTraces().entries.filter { (t, _) -> t === h || t.name.startsWith("engine-") || t.name == "micmask-inject-pcm" || t.name.contains("live") }
                .take(10).forEach { (t, st) -> sb.append("\n--- ${t.name} (${t.state})${if (t === h) " ← holds the lock" else ""}"); st.take(28).forEach { sb.append("\n    at ").append(it) } }
        }
        slog('E', "Inference load stuck: engineLock held by ${h?.name ?: "?"} ($lockTag) for ${held / 1000}s, ${idle / 1000}s with no progress, heap ${heapLine()}; marked stuck, asking the App to restart the injector. Stack: $sb")
        engineState = "Failed: inference load stuck (${held / 1000}s), restarting the injector service"
        InjectorGuard.record("Inference load stuck ${held / 1000}s ($lockTag); marked stuck")
    }

    /**
     * Keep only the synthesizer directories of the 8 most recently used voices (with their .ortcache inside), and clear legacy synthesizers laid flat in the root directory;
     * then scan all s_* directories and caches again, clearing files under the old standard name atri48_stream_* (renamed in 2.1.4-alpha.9, see [com.taocrypt.micmask.SynthNames.pruneLegacy]:
     * delete caches, rename other voices' old-name models to the new name and reuse them; files in use are untouched; idempotent — after clearing, every run is 0 and writes no log). Called after every model delivery.
     */
    private fun pruneSynthDirs() = runCatching {
        val root = java.io.File(MODEL_DIR)
        val inUse = models.values.map { it.parentFile?.absolutePath }.toSet()
        root.listFiles()?.filter { it.isFile && it.name.contains("_stream") }?.forEach { it.delete() }
        root.listFiles()?.filter { it.isDirectory && it.name.startsWith("s_") && it.absolutePath !in inUse }
            ?.sortedByDescending { it.lastModified() }?.drop(7)?.forEach { it.deleteRecursively(); slog('I', "Cleaning old voice cache ${it.name}") }
        java.io.File(root, ".ortcache").listFiles()?.filter { it.name.contains("_stream") }?.forEach { it.delete() }
        val r = com.taocrypt.micmask.SynthNames.pruneLegacy(root, models.values.mapTo(HashSet()) { it.absolutePath })
        if (r.files > 0 || r.renamed > 0) slog('I', "Cleaning legacy-named synthesizers: deleted ${r.files} atri48_stream_* files / caches, freed ${"%.1f".format(java.util.Locale.ROOT, r.bytes / 1048576.0)} MB; renamed legacy models of other voices reused: ${r.renamed} items")
    }.onFailure { slog('W', "Failed to clean synthesizer dir: ${describe(it)}") }
    private val models = java.util.concurrent.ConcurrentHashMap<String, java.io.File>()
    @Volatile private var engine: com.taocrypt.micmask.LiveRvc? = null
    @Volatile private var engineState = ""
    /** +1 every time the engine really comes up (models loaded, inference starting); the App uses this to judge whether a voice/timbre switch took effect */
    @Volatile private var engGen = 0

    @Volatile private var tuneTier = 0
    @Volatile private var tuneGate = com.taocrypt.micmask.LiveRvc.GATE_DB
    @Volatile private var tuneFeat = com.taocrypt.micmask.LiveRvc.FEAT_THREADS
    @Volatile private var tuneSyn = com.taocrypt.micmask.LiveRvc.SYN_THREADS
    @Volatile private var tunePin = true
    /** ADPF target: true = block length × 60% (default, rt-overload), false = whole block; not part of benchmark-config identity, takes effect immediately */
    @Volatile private var tuneAdpf = CpuPin.mediaTek
    /**
     * alpha.31 scheduling diagnostics ([com.taocrypt.micmask.RvcSched], one int at the end of the tune Parcel): scheduling mode (auto / v27 / PR #3),
     * input backlog handling (off / 1.5 blocks / 3 blocks), NPU overload falls back to NEON. Legacy Apps do not send it → auto + platform defaults
     */
    @Volatile private var tuneSchedMode = com.taocrypt.micmask.RvcSched.AUTO
    /** 2.1.4-alpha.2 B2: the Bluetooth mic occupies the call link only while the target is recording (one int after the scheduling diagnostics in the tune Parcel; legacy Apps do not send it → off = always occupied, same as before) */
    @Volatile private var tuneBtLazy = false
    @Volatile private var tuneBacklog = com.taocrypt.micmask.RvcSched.defaultBacklog(CpuPin.mediaTek)
    @Volatile private var tuneNpuGrey = com.taocrypt.micmask.RvcSched.defaultNpuGrey(CpuPin.mediaTek)
    /** Scheduling actually in effect: true = PR #3 scheduling, false = v27 scheduling */
    private val schedPr3 get() = com.taocrypt.micmask.RvcSched.usePr3(tuneSchedMode, CpuPin.mediaTek)
    @Volatile private var tuneIdx = 0.3f
    /** Voiceless-segment protection (RVC protect, 0..0.5, 0.5 = off); appended after call takeover (legacy Apps do not send it → 0.33); takes effect immediately */
    @Volatile private var tuneProtect = 0.33f
    /** Vocoder 0=auto 1=ORT whole graph 2=NEON fp16 (legacy Apps do not send it → auto) */
    @Volatile private var tuneVoc = 0
    @Volatile private var tuneRms = 0f
    @Volatile private var tuneFormant = 0f
    /** Formant algorithm 0 = PSOLA, 1 = envelope (experimental); appended after on-demand occupation (legacy Apps do not send it → PSOLA); takes effect immediately */
    @Volatile private var tuneFormantAlgo = 0
    /** First-sentence buffer protection (PR #9, experimental): appended after the formant algorithm (legacy Apps do not send it → off); Snapdragon only, takes effect immediately */
    @Volatile private var tuneFirstSpeechGuard = false
    private val firstSpeechGuardOn get() = CpuPin.qualcomm && tuneFirstSpeechGuard
    @Volatile private var tunePl = false
    @Volatile private var tuneDnIn = false
    @Volatile private var tuneDnOut = false
    /** Input microphone 0=auto 1=body mic 2=headset mic 3=Bluetooth headset (phone15; legacy Apps do not send it → auto); effective at voice-change start, re-selected every 1 s during a session */
    @Volatile private var tuneMic = 0
    /** Voiceprint threshold: toggle, threshold, enrolled voiceprint embedding (legacy Apps do not send it → off); takes effect immediately */
    @Volatile private var tuneVpOn = false
    @Volatile private var tuneVpThr = com.taocrypt.micmask.SpeakerGate.DEFAULT_THR
    @Volatile private var tuneVpEmb: FloatArray? = null
    /** Software echo cancellation (WebRTC AEC3) 0=off 1=on (legacy Apps do not send it → off); chained after the voiceprint-threshold fields, takes effect immediately during a session */
    @Volatile private var tuneAec = 0
    /** Voiceprint focusing (Alkove) 0=off 1=on (legacy Apps do not send it → off); chained after aecMode, takes effect immediately during a session. Mutually exclusive with the voiceprint threshold: with focusing on, the threshold does not apply */
    @Volatile private var tuneFocus = 0
    /** Auto re-takeover during calls (cyclePolicy) toggle, on by default (legacy Apps do not send it → on) */
    @Volatile private var tuneCallRecycle = true
    /** Voiceprint focusing: shell-side processor (models in MODEL_DIR, voiceprint persisted to MODEL_DIR/alkove/voiceprint.json), retained across engine rebuilds */
    private val focus by lazy { com.taocrypt.micmask.AlkoveFocus(java.io.File(MODEL_DIR)) }
    /** Input device id specified by the current recording (-1 = none specified) */
    @Volatile private var curMicId = -1
    /** Select the device by the "input microphone" setting: 1=body mic, 2=headset mic (fall back to the body mic when none is plugged in), 0=auto, preferring a USB/wired headset mic when present */
    private fun pickMic(warn: Boolean): android.media.AudioDeviceInfo? {
        val mics = am?.getDevices(android.media.AudioManager.GET_DEVICES_INPUTS) ?: return null
        val head = mics.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_USB_HEADSET || it.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET }
        val builtin = mics.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC }
        if (warn && tuneMic == 2 && head == null) slog('W', "Input mic set to headset mic, but no USB/wired headset mic found → using body mic")
        // phone15: Bluetooth headset (SCO / LE Audio). When not connected, fall back to "auto" (wired/USB headset mic first, else body mic); "auto" does not actively select Bluetooth (behavior unchanged)
        // round11 P0: the Bluetooth headset mic in this voice-change session was already judged all-zero and fell back → select by "auto"
        // 2.1.4-alpha.2 B2: with on-demand occupation, while the target has stopped recording (btParked) and while the link is being rebuilt (btPendingNs), select by "auto" and let the body mic cover
        val btHold = btParked || btPendingNs != 0L
        val bt = if (tuneMic == 3 && !btFellBack && !btHold) mics.firstOrNull { it.type in BT_IN_TYPES } else null
        if (warn && tuneMic == 3 && btFellBack) slog('W', "Input mic set to Bluetooth headset, but its mic recorded only all-zero this session; fell back to auto")
        else if (warn && tuneMic == 3 && btHold) slog('I', "Input mic set to Bluetooth headset, on-demand: ${if (btParked) "target not recording, Bluetooth call link released" else "call link being established"}, using auto for now")
        else if (warn && tuneMic == 3 && bt == null) slog('W', "Input mic set to Bluetooth headset, but no Bluetooth headset mic (SCO/LE) found → falling back to auto")
        return when (tuneMic) { 1 -> builtin ?: head; 3 -> bt ?: head ?: builtin; else -> head ?: builtin }
    }
    /** round11 P0: the Bluetooth headset mic in this voice-change session stayed all-zero after a rebuild → fell back to auto (cleared at voice-change start / when the "input microphone" setting changes) */
    @Volatile private var btFellBack = false
    /** Whether the input device specified by the current recording is a Bluetooth headset mic */
    @Volatile private var curMicBt = false
    /** 2.1.4-alpha.2 B2: on-demand occupation — the target stopped recording for ≥3 s and has released the call link (recording falls back to auto); start time of rebuilding the link after the target opens its mic (0 = not rebuilding) */
    @Volatile private var btParked = false
    @Volatile private var btPendingNs = 0L
    /** TYPE_BLUETOOTH_SCO(7)、TYPE_BLE_HEADSET(26，API 31) */
    private val BT_IN_TYPES = setOf(android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO, 26)
    /** Communication device / SCO we opened for Bluetooth input (restored on stop); modified only in shell's liveLoop thread and watchdog thread */
    @Volatile private var btCommSet = false
    @Volatile private var btScoStarted = false
    /**
     * Open the Bluetooth headset's call link (SCO / LE Audio recording has audio only after the communication link is established):
     * API 31+ uses setCommunicationDevice (Bluetooth SCO / BLE headsets), older versions use startBluetoothSco + setBluetoothScoOn. Returns whether it is ready / has been initiated.
     */
    private fun btEnable(): Boolean = runCatching {
        val m = am ?: return false
        if (Build.VERSION.SDK_INT >= 31) {
            val dev = m.availableCommunicationDevices.firstOrNull { it.type in BT_IN_TYPES } ?: run { slog('W', "Bluetooth headset: no available communication device (SCO/LE)"); return false }
            if (m.communicationDevice?.id == dev.id) { slog('I', "Bluetooth headset: communication device already ${dev.type}/${dev.productName}"); return true }
            val ok = m.setCommunicationDevice(dev)
            if (ok) btCommSet = true
            slog(if (ok) 'I' else 'W', "Bluetooth headset: setCommunicationDevice(${dev.type}/${dev.productName}) → $ok")
            ok
        } else {
            @Suppress("DEPRECATION") run { m.startBluetoothSco(); m.isBluetoothScoOn = true }
            btScoStarted = true
            slog('I', "Bluetooth headset: startBluetoothSco (legacy system)")
            true
        }
    }.getOrElse { slog('W', "Bluetooth headset: failed to open call link ${describe(it)}"); false }
    /** Restore: withdraw only what we opened ourselves */
    private fun btRestore(why: String) {
        val m = am ?: return
        if (btCommSet) { runCatching { if (Build.VERSION.SDK_INT >= 31) m.clearCommunicationDevice() }; btCommSet = false; slog('I', "Bluetooth headset: communication device restored ($why)") }
        if (btScoStarted) { @Suppress("DEPRECATION") runCatching { m.isBluetoothScoOn = false; m.stopBluetoothSco() }; btScoStarted = false; slog('I', "Bluetooth headset: SCO stopped ($why)") }
    }
    /** Record the actual recording device and sample rate (SCO devices are often 16k/8k; AudioRecord is built at 48k and the system RecordThread resamples to the pipeline sample rate) */
    private fun logRoute(r: android.media.AudioRecord, tag: String) = runCatching {
        val rd = r.routedDevice
        val rates = rd?.sampleRates?.takeIf { it.isNotEmpty() }?.joinToString("/") ?: "any"
        val warn = r.sampleRate != SR
        slog(if (warn) 'W' else 'I', "$tag actual input ${rd?.type}/${rd?.productName} (id ${rd?.id}, device sample rate $rates) recording sample rate ${r.sampleRate}" +
            (if (warn) " (!= pipeline $SR, needs resampling!)" else " (= pipeline $SR, low-sample-rate devices are resampled by the system)"))
    }
    /** Read advanced parameters and apply them to the live engine; returns whether a reload is needed */
    private fun readTune(d: android.os.Parcel): Boolean {
        val previousSettings = calibrationSettings()
        val previousPin = tunePin
        val previousPr3 = schedPr3
        tuneTier = d.readInt(); tuneGate = d.readFloat(); tuneFeat = d.readInt(); tuneSyn = d.readInt()
        if (d.dataAvail() >= 4) tunePin = d.readInt() != 0
        if (d.dataAvail() >= 4) tuneIdx = d.readFloat()
        if (d.dataAvail() >= 4) tuneVoc = d.readInt()
        if (d.dataAvail() >= 4) tuneRms = d.readFloat()
        if (d.dataAvail() >= 4) tuneFormant = d.readFloat()
        if (d.dataAvail() >= 4) tunePl = d.readInt() != 0
        if (d.dataAvail() >= 4) tuneDnIn = d.readInt() != 0
        if (d.dataAvail() >= 4) tuneDnOut = d.readInt() != 0
        if (d.dataAvail() >= 4) { val m = d.readInt().coerceIn(0, 3); if (m != tuneMic) btFellBack = false; tuneMic = m }
        if (d.dataAvail() >= 12) {
            tuneVpOn = d.readInt() != 0; tuneVpThr = d.readFloat()
            val n = d.readInt()
            tuneVpEmb = if (n in 1..1024 && d.dataAvail() >= n * 4) FloatArray(n) { d.readFloat() } else null
            // Software echo cancellation: appended after the voiceprint threshold (read further only once the voiceprint segment is completely read, to avoid misalignment)
            if ((n == 0 || tuneVpEmb != null) && d.dataAvail() >= 4) {
                val a = d.readInt().coerceIn(0, 1)
                if (a != tuneAec) slog('I', "Software echo cancellation (AEC3) → ${if (a != 0) "on" else "off"}")
                tuneAec = a
                // Voiceprint focusing (Alkove): appended after aecMode
                if (d.dataAvail() >= 4) {
                    tuneFocus = d.readInt().coerceIn(0, 1)
                    val json = if (d.dataAvail() >= 4) d.readString() else null
                    focus.configure(tuneFocus != 0, json, updatePrint = true)
                    slog('I', "Voiceprint focus params: ${if (tuneFocus != 0) "on" else "off"} voiceprint=${if (json.isNullOrEmpty()) "not registered" else "${json.length} bytes"} model=${
                        if (com.taocrypt.micmask.AlkoveStore.FILES.all { java.io.File(MODEL_DIR, it).isFile }) "delivered" else "not delivered"}" +
                        if (tuneFocus != 0 && tuneVpOn) " (mutually exclusive with the voiceprint threshold: threshold inactive this time)" else "")
                    // Auto re-takeover during calls: appended after voiceprint focusing (legacy Apps do not send it → on)
                    if (d.dataAvail() >= 4) {
                        val cr = d.readInt() != 0
                        if (cr != tuneCallRecycle) slog('I', "Call takeover → ${if (cr) "on" else "off"}")
                        tuneCallRecycle = cr
                        // Voiceless-segment protection (2.1.1-alpha.27): appended after call takeover
                        if (d.dataAvail() >= 4) tuneProtect = d.readFloat().let { if (it.isNaN()) 0.33f else it.coerceIn(0f, 0.5f) }
                        // ADPF target (rt-overload): appended after voiceless-segment protection (legacy Apps do not send it → 60% default)
                        if (d.dataAvail() >= 4) tuneAdpf = d.readInt() != 0
                        // alpha.31 scheduling diagnostics: appended after ADPF (legacy Apps do not send it → auto + platform defaults)
                        if (d.dataAvail() >= 4) com.taocrypt.micmask.RvcSched.unpack(d.readInt())?.let { (m, b, g) ->
                            tuneSchedMode = m; tuneBacklog = b; tuneNpuGrey = g
                        }
                        // 2.1.4-alpha.2: on-demand occupation, appended after the scheduling diagnostics (legacy Apps do not send it → off)
                        if (d.dataAvail() >= 4) {
                            val bl = d.readInt() != 0
                            if (bl != tuneBtLazy) slog('I', "On-demand → ${if (bl) "on" else "off"}")
                            tuneBtLazy = bl
                            // Formant algorithm: appended after on-demand occupation (legacy Apps do not send it → PSOLA)
                            if (d.dataAvail() >= 4) {
                                val fa = d.readInt().coerceIn(0, 1)
                                if (fa != tuneFormantAlgo) slog('I', "Formant algorithm → ${com.taocrypt.micmask.LiveRvc.formantAlgoLabel(fa)}")
                                tuneFormantAlgo = fa
                                // First-sentence buffer protection (PR #9, experimental): appended after the formant algorithm (legacy Apps do not send it → off)
                                val fg = d.dataAvail() >= 4 && d.readInt() != 0
                                if (fg != tuneFirstSpeechGuard) slog('I', "First-sentence buffer guard → ${if (fg) "on" else "off"}${if (fg && !CpuPin.qualcomm) " (not Snapdragon, inactive)" else ""}")
                                tuneFirstSpeechGuard = fg
                            }
                        }
                    }
                }
            }
            slog('I', "Voiceprint threshold params: ${if (tuneVpOn) "on" else "off"} pass threshold=$tuneVpThr block threshold=${"%.2f".format(com.taocrypt.micmask.VpDecision.thresholds(tuneVpThr).second)} voiceprint=${tuneVpEmb?.size ?: 0}-dim model=${if (models.containsKey(com.taocrypt.micmask.SpeakerEmbedder.MODEL)) "delivered" else "not delivered"}")
        }
        engine?.voiceprint(vpEffective(), tuneVpThr, tuneVpEmb)
        val plChanged = engine?.let { it.phaseLock != tunePl } ?: false
        engine?.let { it.rmsFollow = tuneRms; it.formant = tuneFormant; it.formantAlgo = tuneFormantAlgo; it.phaseLock = tunePl; it.denoiseIn = tuneDnIn; it.denoiseOut = tuneDnOut; it.protectFirstSpeech = firstSpeechGuardOn }
        slog('I', "Voice params: loudness follow=$tuneRms formant=$tuneFormant formant algo=${com.taocrypt.micmask.LiveRvc.formantAlgoLabel(tuneFormantAlgo)} phase lock=$tunePl input denoise=$tuneDnIn output denoise=$tuneDnOut post-FX=${postFxLabel(fxPostSrc)}" +
            if (CpuPin.qualcomm) " first-sentence buffer guard=${if (tuneFirstSpeechGuard) "on" else "off"}" else "")
        engine?.indexRate = tuneIdx; engine?.protect = tuneProtect; engine?.adpfTight = tuneAdpf
        engine?.backlogMode = tuneBacklog; engine?.npuGreyNeon = tuneNpuGrey
        // Vocoder: look at the low 2 bits only (4 = HuBERT NPU, 8 = pitch FCPE, 16 = NEON combined computation)
        slog('I', "Advanced params: tier=${listOf("Auto", "Standard", "Power-saving", "Advanced 0.25s").getOrElse(tuneTier) { "?" }} silence threshold=${tuneGate}dB threads=$tuneFeat/$tuneSyn pin big cores=$tunePin retrieval=$tuneIdx silence protection=${if (tuneProtect >= 0.5f) "off" else "%.2f".format(tuneProtect)} vocoder=${listOf("Auto", "ORT", "NEON fp16", "NPU").getOrElse(tuneVoc and 3) { "?" }}${if (tuneVoc and 4 != 0) " HuBERT=NPU" else ""} pitch=${if (tuneVoc and LiveRvc.FCPE_FLAG != 0) "FCPE" else "RMVPE"} request merge=${(tuneVoc and LiveRvc.FUSED_NEON_FLAG) != 0} ADPF target=${com.taocrypt.micmask.RvcAdpf.label(tuneAdpf)} scheduling=${com.taocrypt.micmask.RvcSched.label(tuneSchedMode)}→${com.taocrypt.micmask.RvcSched.pathLabel(schedPr3)} backlog=${com.taocrypt.micmask.RvcBacklog.label(tuneBacklog)} NPU fallback NEON=$tuneNpuGrey")
        val measured = profileKey != null || safeKey != null
        val e = engine
        // The pitch algorithm (alpha.27) is not part of the benchmark configuration: hot-swap it directly into the engine at any time, no rebuild triggered
        e?.setPitch(tuneVoc and LiveRvc.FCPE_FLAG != 0)
        val vocChanged = !measured && e?.setVocoder(tuneVoc) == true
        val threadsChanged = !measured && e?.tune(tuneTier, tuneGate, tuneFeat, tuneSyn) == true
        // With a benchmark configuration, tier / threads are decided by the configuration (changes go through rebuild below); the silence threshold still takes effect immediately
        if (measured) e?.setGate(tuneGate)
        if (plChanged) synthDirty = true
        // Scheduling mode changed: the engine's scheduling path (core pinning, in-flight rules, whether to read the benchmark configuration) is fixed when the engine is built, so a rebuild is required
        if (previousPr3 != schedPr3) slog('I', "Scheduling → ${com.taocrypt.micmask.RvcSched.pathLabel(schedPr3)} (engine will be rebuilt)")
        if (previousPin != tunePin || previousPr3 != schedPr3 || vocChanged || threadsChanged ||
            (measured && previousSettings != calibrationSettings())) rebuildEngine = true
        return rebuildEngine
    }

    /** Identity of the benchmark configuration (see [com.taocrypt.micmask.RvcCalSettings] for what is included / excluded; model-file identity is in cacheKey) */
    private fun calibrationSettings() = com.taocrypt.micmask.RvcCalSettings.of(tuneTier, tuneFeat, tuneSyn, tunePin, tuneIdx, tuneVoc)

    /** The usual "pin to big cores by default" decision when there is no benchmark configuration (computed once per switch state: reads /proc/cpuinfo and cpufreq) */
    private var defaultPinMemo: Pair<Pair<Boolean, Boolean>, com.taocrypt.micmask.RvcDefaultPin.Plan>? = null
    private fun defaultPinPlan(): com.taocrypt.micmask.RvcDefaultPin.Plan {
        val k = tunePin to schedPr3
        return defaultPinMemo?.takeIf { it.first == k }?.second ?: com.taocrypt.micmask.RvcDefaultPin.plan(schedPr3, false, tunePin,
            Process.myUid() == 2000, com.taocrypt.micmask.NeonVocoder.available()) { CpuPin.legacyBigCores(CpuPin.topology()) }
            .also { defaultPinMemo = k to it }
    }
    /** Benchmark criteria: models that normally pin to big cores use the new criteria (legacy configurations were never compared against default big-core pinning, so discard and re-measure); everything else unchanged */
    private fun calLogic() = com.taocrypt.micmask.RvcTuner.calLogic(defaultPinPlan().pinned)

    private fun calibrate(clear: Boolean, epoch: Long, semitones: Float): String {
        val snapshot = models.toMap()
        val topology = CpuPin.topology()
        val key = RvcTuner.cacheKey(snapshot, topology, calibrationSettings() + "|pitch=$semitones", calLogic())
        val dir = File(MODEL_DIR)
        if (clear) {
            RvcTuner.forget(dir, key)
            if (rejectedKey == key) rejectedKey = null
            if (profileKey == key || safeKey == key) retireEngine()
            return "Cleared the benchmark config for the current voice and settings; the normal config will be used on next start"
        }
        val cancelled = { running || epoch != calibrationEpoch.get() }
        // Keep at most one model set resident while comparing the candidates.
        retireEngine()
        slog('I', "RVC-CAL begin semitones=$semitones key=$key")
        val log = { line: String -> slog('I', line) }
        val progress = com.taocrypt.micmask.RvcProfileCache.progress(dir, key, semitones, log)
        // "Pin to big cores by default" baseline: non-Dimensity devices with the switch on normally pin to big cores, so benchmarking must compare under the same conditions (null for Dimensity / no pinning)
        val basePlan = defaultPinPlan()
        val defaultPin = com.taocrypt.micmask.RvcDefaultPin.calBaseline(basePlan, topology.fast, tuneFeat, tuneSyn, LiveRvc.FEAT_THREADS, LiveRvc.SYN_THREADS)
        slog('I', "RVC-CAL default big-core pinning baseline: " + when {
            defaultPin != null -> "cpu ${basePlan.cores.joinToString(",")} threads ${defaultPin.feat}/${defaultPin.syn}${if (defaultPin.serial) " serial" else " parallel"}, included in comparison"
            basePlan.pinned -> "Big cores ${basePlan.cores} differ from the faster calibration cores ${topology.fast}, cannot be reproduced exactly, skipping"
            else -> "none (${basePlan.reason})"
        })
        calStatus = com.taocrypt.micmask.BenchmarkProgress.encode("anchors", 0, 1)
        val result = try {
            RvcTuner.benchmark(snapshot, topology, tunePin, {
                newEngine { n -> snapshot[n] }.also { it.semis = semitones }
            }, cancelled, log, progress, defaultPin) { phase, done, total ->
                calStatus = com.taocrypt.micmask.BenchmarkProgress.encode(phase, done, total)
            }
        } finally {
            calStatus = ""
        }
        check(!cancelled() && key == RvcTuner.cacheKey(models, CpuPin.topology(), calibrationSettings() + "|pitch=$semitones", calLogic())) { "Model, settings or runtime state changed; calibration discarded" }
        result.winner?.let {
            RvcTuner.writeCache(dir, key, it)
            rejectedKey = null
        }
        progress.finish()
        return result.report
    }

    /** after-211: record of successful tier downgrades in this voice-change session ([LiveRvc.sessionTier]); cleared on stop / voice switch */
    @Volatile private var sessionTier: com.taocrypt.micmask.RvcSessionTier? = null

    private fun clearSessionTier(why: String) {
        val st = sessionTier ?: return
        sessionTier = null
        engine?.sessionTier = null
        slog('I', "RVC_TIER_SESSION action=CLEAR reason=$why from=${st.from} to=${st.to}")
    }

    private fun retireEngine() {
        engine?.let { old ->
            rebuildEngine = true
            old.onProfileFailure = null
            old.release()
        }
        engine = null
        profileKey = null
        safeKey = null
        rebuildEngine = false
    }

    private fun newEngine(resolve: (String) -> File?): LiveRvc {
        runCatching { com.taocrypt.micmask.sweepAtomicLeftovers(File(MODEL_DIR)) }
        if (!inApp) com.taocrypt.micmask.L.sink = { lv, m -> slog(lv, m) }   // Inside the App process, L already writes to the App log, so do not take over
        return LiveRvc { n -> resolve(n)?.takeIf(File::isFile) }.also {
            it.tune(tuneTier, tuneGate, tuneFeat, tuneSyn)
            it.pinBig = tunePin; it.indexRate = tuneIdx; it.protect = tuneProtect; it.adpfTight = tuneAdpf; it.setVocoder(tuneVoc)
            it.schedPr3 = schedPr3; it.backlogMode = tuneBacklog; it.npuGreyNeon = tuneNpuGrey
            it.rmsFollow = tuneRms; it.formant = tuneFormant; it.formantAlgo = tuneFormantAlgo; it.phaseLock = tunePl; it.denoiseIn = tuneDnIn; it.denoiseOut = tuneDnOut
            it.voiceprint(vpEffective(), tuneVpThr, tuneVpEmb)
            it.focus = focus
            // after-211: the downgrade record of this voice-change session survives engine rebuilds (reuse the downgraded block length after a parameter-change reload), cleared when voice change stops
            it.sessionTier = sessionTier
            val owner = it
            it.onTierKept = { st ->
                if (running && engine === owner) {
                    sessionTier = st
                    slog('I', "RVC_TIER_SESSION action=REMEMBER from=${st.from} to=${st.to} toMs=${st.toBlockMs} (reused directly for param-change reloads within this voice-change session; cleared when voice changing stops)")
                }
            }
            it.hintCtx = { shellCtx }
            it.qnnDirProvider = { if (inApp) com.taocrypt.micmask.QnnPack.shellDir(ctx?.packageName, MODEL_DIR, ctx?.filesDir) else com.taocrypt.micmask.QnnPack.shellDir(ctx?.packageName) }
        }
    }

    @Synchronized private fun ensureEngine(): LiveRvc =
        engine ?: newEngine { n -> models[n]?.also { synchronized(loadedNames) { loadedNames += n } } }.also {
            it.pickCache = File(MODEL_DIR, "pick.txt")
            it.onConfig = { blockMs -> tierPrimeMs = blockMs + 80; livePrimeMs = tierPrimeMs
                slog('I', if (it.mv2Active) "MeanVC2 start pre-buffer → ${livePrimeMs}ms (buffer this much at session start and after underruns before sounding; the lower bound does not drop when there are no underruns)" else "Pre-buffer follows tier → ${livePrimeMs}ms") }
            engine = it
        }

    private fun startEngine() {
        if (!inApp) com.taocrypt.micmask.L.sink = { lv, m -> slog(lv, m) }   // Inside the App process, L already writes to the App log, so do not take over
        engine?.stop()
        val my = startSeq.incrementAndGet()
        Thread({
            // Serialized: finish the previous start (e.g. another voice was switched to while models were still loading) before beginning, so two threads do not load the same engine at once
            withEngineLock("Start inference") {
                if (my != startSeq.get()) return@withEngineLock
                coldStart(my)
            }
        }, "engine-start").start()
    }

    /**
     * Switch voice/timbre mid-session (2.1.1-alpha.10): inference keeps running; the old voice keeps sounding until the new synthesizer is ready (see LiveRvc.hotSwap), and the output buffer is not drained.
     * When hot-switching is impossible (engine not running, incompatible dimensions, etc.), fall back to the old "stop → reload → restart".
     */
    private fun hotSwapEngine() {
        if (!inApp) com.taocrypt.micmask.L.sink = { lv, m -> slog(lv, m) }
        val my = startSeq.incrementAndGet()
        Thread({
            withEngineLock("Hot-swap voice") {
                if (my != startSeq.get()) return@withEngineLock
                val e = engine
                if (!running) return@withEngineLock
                val why = if (e == null || !e.isRunning || engineState != "Running") "Inference is not running"
                    else if (rebuildEngine) "The voice or benchmark config needs a reload"
                    // P3: voiceprint → voiceprint only swaps the target voiceprint, unrelated to the RVC benchmark configuration, so hotSwapProfileBlocker is not consulted
                    else (if (e.mv2Active && e.mv2Voice) null else hotSwapProfileBlocker()) ?: try {
                        runCatching { android.os.Process.setThreadPriority(-16) }
                        if (profileKey != null) slog('I', "Hot-swap voice: reusing the current calibration profile (the new voice has none of its own or the same one)")
                        e.hotSwap({ msg -> engineState = msg; engineProgress() },
                            onLive = { engineState = "Running"; engGen++; slog('I', "Hot-swap voice: new voice sounding (engine generation $engGen)") },
                            stale = { my != startSeq.get() || !running })
                    } catch (t: Throwable) { slog('E', "Hot-swap voice error", t); describe(t) }
                if (why == null) { synthDirty = false; return@withEngineLock }
                if (why.isEmpty()) { if (running && e?.isRunning == true) engineState = "Running"; return@withEngineLock }   // Superseded by a newer switch: the old voice is still running
                if (my != startSeq.get() || !running) return@withEngineLock
                slog('W', "Hot-swap voice unavailable ($why); stopping and reloading instead: this stretch of output is smooth-filled with silence")
                engine?.stop()
                coldStart(my)
            }
        }, "engine-start").start()
    }

    /**
     * Hot-switch voices even with a benchmark configuration (sidefx fix; PR #3 originally always stopped and reloaded): a new voice without its own benchmark configuration → reuse the current engine's configuration (or unbenchmarked parameters) without stopping the stream;
     * a new voice with a configuration matching the running parameters (synthesizer slot / block length / backend / threads / serialization / core allocation) → also hot-switch; only a mismatch stops and reloads with the new configuration.
     * Returning null = hot-switch is possible. After a hot-switch, profileKey still points at the original configuration: on a runtime error the original configuration is disabled, and the next start re-matches against the new voice.
     */
    private fun hotSwapProfileBlocker(): String? {
        val next = measuredProfile(calibrationKey())?.second ?: return null
        val cur = profileKey?.let { RvcTuner.readCache(File(MODEL_DIR), it) } ?: return "The new voice has its own benchmark config; reloading with it"
        return if (next.copy(startupHoldMs = null) == cur.copy(startupHoldMs = null)) null else "The new voice's benchmark config differs from the current one; reloading with it"
    }

    private fun calibrationKey(semitones: Float = liveSemis): String? {
        // v27 scheduling: does not read or use PR #3 benchmark configurations (alpha.27 has no such thing)
        if (!schedPr3) return null
        val settings = calibrationSettings() + "|pitch=$semitones"
        return runCatching { RvcTuner.cacheKey(models, CpuPin.topology(), settings, calLogic()) }
            .onFailure { slog('W', "Calibration cache unavailable: ${describe(it)}") }.getOrNull()
            ?.also { migrateLegacyProfile(it, settings) }
    }

    private fun measuredProfile(key: String?): Pair<String, RvcProfile>? =
        key?.takeUnless { it == rejectedKey }?.let { k -> RvcTuner.readCache(File(MODEL_DIR), k)?.let { k to it } }

    /** Benchmark-configuration keys already attempted for migration (each key computes its legacy key only once) */
    private val legacyTried = java.util.Collections.synchronizedSet(HashSet<String>())

    /**
     * 2.1.4-alpha.9 synthesizer standard name changed to micmask_stream_*: benchmark-configuration keys contain model names and paths, so renaming changes the key.
     * When the new key has no configuration, compute the old key from the old name (atri48_stream_*, same directory, same size, same mtime — renamed and reused when the new name arrived),
     * and if a configuration exists, replace the synthesizer name inside it with the new name, write it under the new key, and delete the old key, so the user need not re-benchmark.
     */
    private fun migrateLegacyProfile(key: String, settings: String) {
        if (!legacyTried.add(key)) return
        runCatching {
            val dir = File(MODEL_DIR)
            if (RvcTuner.readCache(dir, key) != null || models.keys.none { com.taocrypt.micmask.SynthNames.isCanon(it) }) return
            val old = RvcTuner.cacheKey(models, CpuPin.topology(), settings, calLogic(), com.taocrypt.micmask.SynthNames::legacyName)
            val p = RvcTuner.readCache(dir, old) ?: return
            val np = p.copy(model = com.taocrypt.micmask.SynthNames.fromLegacy(p.model))
            RvcTuner.writeCache(dir, key, np)
            RvcTuner.forget(dir, old)
            slog('I', "Calibration profile reused: synthesizer renamed ${p.model} → ${np.model}, migrated to the new profile key")
        }.onFailure { slog('W', "Failed to migrate legacy calibration profile: ${describe(it)}") }
    }

    private fun safeEngine(key: String): LiveRvc {
        safeKey = key
        return ensureEngine().apply { pinBig = false; setVocoder(1 or (tuneVoc and LiveRvc.FCPE_FLAG)) }
    }

    private fun rejectProfile(key: String, reason: String) {
        rejectedKey = key
        runCatching { RvcTuner.forget(File(MODEL_DIR), key) }.onFailure { slog('W', "Failed to clear calibration cache: ${describe(it)}") }
        slog('W', "Calibration profile disabled, falling back to system scheduling and ORT whole-graph: $reason")
    }

    private fun loadEngine(semitones: Float, current: () -> Boolean): LiveRvc {
        if (engine == null) { profileKey = null; safeKey = null }
        val key = calibrationKey(semitones)
        val measured = measuredProfile(key)
        val safe = key?.takeIf { it == rejectedKey }
        if (rebuildEngine || profileKey != measured?.first || safeKey != safe) retireEngine()
        var e = if (safe != null) safeEngine(safe) else ensureEngine()
        if (synthDirty) { synthDirty = false; e.dropSynth() }
        engineState = "Loading model"
        val progress = { msg: String ->
            if (!current()) throw java.util.concurrent.CancellationException("Voice-change session changed")
            engineState = msg
            engineProgress()
        }
        try {
            if (measured != null && profileKey == null) {
                val (key, profile) = measured
                val owner = e
                e.configureTrial(profile)
                profileKey = key
                e.onProfileFailure = { reason ->
                    Thread({
                        synchronized(engineLock) {
                            if (engine === owner && profileKey == key) {
                                rejectProfile(key, reason)
                                rebuildEngine = true
                                if (running && liveRvcHere) startEngine()
                            }
                        }
                    }, "rvc-fallback").start()
                }
            }
            e.semis = semitones
            e.load(progress)
        } catch (t: Throwable) {
            if (!current() || t is java.util.concurrent.CancellationException) {
                rebuildEngine = true
                throw t
            }
            if (measured == null || (t !is Exception && t !is LinkageError)) throw t
            rejectProfile(measured.first, describe(t))
            retireEngine()
            check(current()) { "Voice-change session changed" }
            e = safeEngine(measured.first)
            e.semis = semitones
            e.load(progress)
        }
        return e
    }

    /** Cold-start inference (called holding engineLock): load models → start; drop the old synthesizer first when switching voices */
    /** 2.1.4-alpha.1: the session (armGen) of the previous RVC_START_FLUSH, distinguishing this session's first engine start from reloads after parameter changes / fallbacks */
    private var flushSession = -1L

    private fun coldStart(my: Long) {
        val setupT0 = System.nanoTime()
        try {
            runCatching { android.os.Process.setThreadPriority(-16) }
            val e = loadEngine(liveSemis) { my == startSeq.get() && running }
            val traceStartup = CpuPin.qualcomm
            val loadedNs = if (traceStartup) System.nanoTime() else 0L
            val generation = engGen + 1
            e.io = object : LiveRvc.BufferedIo {
                private var traceFirstWrite = traceStartup
                private val session = armGen
                private val adaptiveRvcInput = schedPr3 || profileKey != null
                override fun queuedInputSamples() = micRing.size()
                override fun overwrittenInputSamples() = micRing.overwrittenSamples
                override fun silencePaceCredit(blockSamples: Int) = outRing.silencePaceCredit(micRing.size(), blockSamples)
                override fun firstSpeechOutputSamples(): Int? {
                    if (!running || session != armGen) return null
                    val out = outRing.stats()
                    // Before the first read, keep the normal prebuffering.
                    return out.queued.takeIf { out.written > out.overwritten + out.trimmed + out.queued }
                }
                // Input queue cap (rt-overload, LiveRvc / RvcInputCap): drop only audio in this session's micRing that has not been taken yet
                override fun dropQueuedInput(keepHead: Int, drop: Int, fade: Int) =
                    synchronized(micRing) { if (running && session == armGen) micRing.spliceOut(keepHead, drop, fade) else 0 }
                // Input backlog handling (alpha.31, RvcBacklog): first compress inter-sentence silence in the backlog (10 ms frames, segments ≥200 ms, keeping 60 ms at each end)
                override fun compressQueuedSilence(keepHead: Int, want: Int, thresholdDb: Float, fade: Int) =
                    synchronized(micRing) {
                        if (running && session == armGen) micRing.compressSilence(keepHead, want, SR * com.taocrypt.micmask.RvcBacklog.FRAME_MS / 1000, thresholdDb,
                            SR * com.taocrypt.micmask.RvcBacklog.MIN_RUN_MS / 1000, SR * com.taocrypt.micmask.RvcBacklog.KEEP_MS / 1000, fade) else 0
                    }
                override fun pull(max: Int): ShortArray {
                    var silence = 0
                    val pcm = micRing.pullForSession(max) {
                        val current = running && session == armGen
                        if (current && adaptiveRvcInput && max == e.BLOCK_S && capturePreview == null &&
                            !focus.enabled && !focus.pending() && micRing.size() >= LiveRvc.WIN48 + max) {
                            // Keep an entire zero context before the next word, even for a one-LSB onset.
                            silence = micRing.trimSilentPrefix(LiveRvc.WIN48, max, max, retainZeros = LiveRvc.WIN48)
                        }
                        current
                    }
                    if (silence > 0) slog('I', "RVC_CAPTURE_SILENCE session=$session trimmedSamples=$silence keepContextSamples=${LiveRvc.WIN48}")
                    return pcm
                }
                override fun push(pcm: ShortArray) {
                    val firstPcmNs = synchronized(outRing) {
                        if (!running || session != armGen) return
                        outRing.write(pcm, 0, pcm.size)
                        if (traceFirstWrite && pcm.isNotEmpty()) {
                            traceFirstWrite = false
                            System.nanoTime()
                        } else 0L
                    }
                    if (firstPcmNs != 0L) {
                        slog('I', "RVC_START_PCM session=$session gen=$generation atMs=${firstPcmNs / 1_000_000} " +
                            "sinceLoadMs=${(firstPcmNs - loadedNs) / 1_000_000} pcmMs=${pcm.size * 1000 / SR}")
                    }
                }
            }
            if (!running) { engineState = ""; return }
            if (my != startSeq.get()) { slog('I', "Inference start superseded by a newer switch"); return }
            // 2.1.2-alpha.5: discard audio recorded while models load (up to a 3 s cap on slow devices), so opening backlog does not drag the whole session's latency later
            // (Issue #4: on Dimensity 7050 the input queue hits the 3 s mark right at the start). Cold start only; hot voice-switches do not pass here.
            // alpha.6: discard everything, no longer keep 1 s. The engine sounds every sample in micRing as new input (LiveRvc maintains context itself),
            // so the 1.02 s kept by alpha.5 became 1 s extra in outBuf (Xiaomi 25102RKBEC 11:34:08 outBuf 1090–1420ms, continuous speech with no silent segment, trimmed only after 10 s),
            // while reopening micRing without reloading models is empty anyway, so "stop and restart / switch models a few times" actually ends up lower
            // 2.1.4-alpha.1: log one line every time (including 0 ms), with session / first-or-reload / load time / block length; behavior unchanged (discard all for both first start and reload)
            synchronized(micRing) {
                val stale = micRing.size()
                val first = flushSession != armGen.toLong()
                // alpha.8 (ph-1645 Xiaomi MT6991 "loss at the front"): on a session's first cold start, if there is speech in the last ≤1 s during loading, keep it (from the first speech frame),
                // if it is all quiet (peaks below the silence threshold +6 dB) discard all as before; reloads / parameter changes still discard all (alpha.6's reason: keeping 1 s adds 1 s to the whole session's latency)
                val keepMax = if (first) minOf(stale, SR) else 0
                var d = if (running && stale - keepMax > 0) micRing.spliceOut(0, stale - keepMax, 0) else 0
                var kept = 0
                if (running && keepMax > 0) {
                    val peak = (32767.0 * Math.pow(10.0, (tuneGate + 6f) / 20.0)).toInt().coerceIn(1, 32767)
                    d += micRing.trimQuietPrefix(0, keepMax, SR / 100, peak)
                    kept = micRing.size()
                }
                flushSession = armGen.toLong()
                val now = System.nanoTime()
                val stages = if (traceStartup) "gen=$generation loadEngineMs=${(loadedNs - setupT0) / 1_000_000} atMs=${now / 1_000_000} firstSpeechGuard=${if (tuneFirstSpeechGuard) 1 else 0} " else ""
                slog('I', "RVC_START_FLUSH session=$armGen first=${if (first) 1 else 0} setupMs=${(now - setupT0) / 1_000_000} $stages" +
                    "inputBeforeMs=${stale * 1000 / SR} droppedMs=${d * 1000 / SR} blockMs=${e.BLOCK_S * 1000 / SR} keptMs=${kept * 1000 / SR} discarded recording during load ${d * 1000 / SR}ms" + (if (kept > 0) ", kept the last ${kept * 1000 / SR}ms of speech" else ""))
            }
            previewOrigin = PreviewOrigin(armGen, engGen + 1, micRing.stats(), outRing.writtenSamples)
            e.protectFirstSpeech = firstSpeechGuardOn
            e.start()
            engineState = "Running"
            engGen++
            slog('I', "Shell inference started (in-process, not via the App)")
        } catch (t: Throwable) {
            if (my != startSeq.get()) { slog('W', "Stale inference start failed (superseded by a newer switch): ${describe(t)}"); return }
            engineState = "Failed: " + describe(t)
            slog('E', "Shell inference failed to start", t)
        }
    }

    // ------------------------------------------------------------ live voice change

    @Volatile private var liveSemis = 0f
    @Volatile private var liveSource = 1 // MediaRecorder.AudioSource.MIC
    /** Force the native_setup fallback recording path (App setting "compatible recording", passed via the high bits of TX_LIVE_START source) */
    @Volatile private var recCompat = false
    @Volatile private var recPath = ""
    /** Microphone health hint (empty = healthy): no data received / pure silence / silenced by the system; shown in the App status line */
    @Volatile private var micHint = ""
    /** round9 UI hint strings verbatim (MicInjector status-line tr, see en.json) */
    private val HINT_SYS_REC = "This phone's system recorder is muted by the system while MicMask uses the mic; use Link instead (PC sends the changed voice, phone only receives and injects)"
    private val HINT_HOPELESS = "This app is muted by the system while MicMask uses the mic (switching recording methods doesn't help); use Link instead (PC sends the changed voice, phone only receives and injects)"
    @Volatile private var lastReadNs = 0L
    @Volatile private var curRec: android.media.AudioRecord? = null
    @Volatile private var mixObj: Any? = null
    private var recRebuilds = 0
    private var aec: android.media.audiofx.AcousticEchoCanceler? = null
    private var ns: android.media.audiofx.NoiseSuppressor? = null
    /** Whether system AEC was really created and enabled (read once when recording is built; cleared on release). Recording source 7 bypasses software AEC3 only when this is true */
    @Volatile private var sysAecOn = false
    /** "System echo cancellation did not take effect, switched to software echo cancellation" has been logged for this recording */
    private var sysAecWarned = false
    @Volatile private var liveExternal = false
    @Volatile private var livePrimeMs = 100
    /** Pre-buffer after the engine tier is fixed; on the second live voice-change start the engine is already up and will not call onConfig again, so it must be reused (1.23 log: continuous stream breaks after falling back to 380ms) */
    @Volatile private var tierPrimeMs = 0
    /** after-211: AI live (non-PR #3 player) pre-buffer adaptation — shrink by 60 ms after 20 s without a stream break, restore 120 ms on a break; floor max(220, block length×0.6) */
    private var primeAdaptNs = 0L
    /** after-alpha.4: target floor for slow shrink-back through silent segments (the sawtooth low point of the output buffer) */
    private val SLOW_VALLEY_MS = 150
    private val micRing = ShortRing(SR * 3)
    private val outRing = ShortRing(SR * 3)
    /** Link-receive mode: outRing holds remote audio (pushed packet by packet by the App via TX_LIVE_PUSH); backlog trimming uses tighter thresholds for drift correction */
    @Volatile private var linkRx = false
    /** Link-send tap: copy tapBuf (the audio the target App actually hears) for the App to pull and send out; buffers at most 0.5 s, dropping the oldest while the App is frozen */
    @Volatile private var linkTap = false
    @Volatile private var linkTapMic = false
    private val linkRing = ShortRing(SR / 2)
    /** Whether this TX_LIVE_START runs RVC in shell (false for link receive); the engine object survives across sessions, so engine != null cannot be used to judge */
    @Volatile private var liveRvcHere = false
    /**
     * 2.1.1-alpha.14: link "receive-only" — external mode + receive injection, without "send tap = real mic" (the local mic is not being sent to the peer in the same session).
     * In this case shell does not open local recording: as soon as shell (uid 2000) records it joins Android's concurrent-recording arbitration and the system silences the target app
     * (ph-000008 measured on vivo Recorder com.android.bbksoundrecorder src=1 muted=true, the peer receives nothing); the injection loop is then driven by the monotonic clock instead.
     * Bidirectional (receive injection + send tap = real mic) still needs local recording, with arbitration as usual and the accessibility fallback retained.
     */
    private fun linkRxOnly(): Boolean = liveExternal && linkRx && !liveRvcHere && !(linkTap && linkTapMic)
    /** Time the target opened its mic (other-app recording count 0 → ≥1), set by the watchdog thread and taken by liveLoop; 0 = none (2.1.1: old backlog trimming at push-to-talk starts) */
    private val tgtOpenNs = java.util.concurrent.atomic.AtomicLong(0L)
    /** 2.1.4-alpha.2 A1: target mic-open time (set by the watchdog; within [TargetOpenRules.SIL_FAST_WINDOW_MS] after opening, check whether the local side was silenced; 0 = not in a mic-open window) */
    @Volatile private var tgtOpenAtNs = 0L
    /** A1: the watchdog finds "target silenced immediately upon opening its mic" → the mic-reading thread immediately runs the per-second check once and treats it as silenced for 2 s; value = milliseconds from mic-open to discovery, -1 = none */
    @Volatile private var silFastAgeMs = -1L
    /** Most recent time voice appeared in external (AI) output; peaks above about -30 dBFS count as voiced */
    @Volatile private var lastVoicedNs = 0L
    private val VOICED_PEAK = 1000
    /** after-211: peak ceiling treated as "quiet" during backlog trimming (about -40 dBFS, far below the voiced threshold VOICED_PEAK ≈ -30 dBFS) */
    private val QUIET_TRIM_PEAK = 330
    @Volatile private var underruns = 0L
    // ---- 2.1.4-alpha.2 (Kuaishou dropped syllables F1): target recording-window summary (read/written only in the watchdog thread; slowApps is thread-safe, read by the status line)
    private val slowApps = SlowAppTracker()
    private var twStartNs = 0L; private var twPkg = ""; private var twUnder0 = 0L
    private var twEng: com.taocrypt.micmask.LiveRvc? = null
    private val twMhz = ArrayList<Int>(); private val twRatio = ArrayList<Float>(); private val twFg = ArrayList<String>()
    private var twTick = 0
    /** Target opened its mic: record the window start so the inference engine starts counting this window's blocks separately */
    private fun twBegin() {
        twStartNs = System.nanoTime(); twUnder0 = underruns; twMhz.clear(); twRatio.clear(); twFg.clear(); twTick = 0
        twPkg = recordingTargets().map { it.second }.firstOrNull { it.isNotEmpty() } ?: ""
        twEng = engine?.takeIf { liveExternal && liveRvcHere && engineState == "Running" }
        twEng?.targetWindowBegin()
    }
    /** While the target is recording, every 1 s: current big-core frequency, foreground app */
    private fun twSample() {
        if (twStartNs == 0L) return
        com.taocrypt.micmask.CpuFreq.bigNow()?.let { (m, r) -> twMhz += m; twRatio += r }
        if (twFg.size < 120) twFg += fgPkg()
        if (twPkg.isEmpty()) twPkg = recordingTargets().map { it.second }.firstOrNull { it.isNotEmpty() } ?: ""
    }
    /** Target stopped recording: write one window-summary line, update the "an app drops many blocks and is frequency-limited" hint */
    private fun twEnd() {
        val st = twStartNs; twStartNs = 0L
        val eng = twEng; twEng = null
        if (st == 0L || eng == null) return
        val a = eng.takeIf { it === engine }?.targetWindowEnd()
        if (a == null) { slog('I', "Target window summary: ${twPkg.ifEmpty { "?" }} inference engine reloaded / changed within the window, not counted"); return }
        if (twMhz.isEmpty()) com.taocrypt.micmask.CpuFreq.bigNow()?.let { (m, r) -> twMhz += m; twRatio += r }
        val w = TargetWindow(pkg = twPkg, durMs = (System.nanoTime() - st) / 1_000_000, blocks = a[0], drops = a[1], gated = a[2],
            under = underruns - twUnder0, featP50 = a[3], synP50 = a[4], blockMs = a[5].toInt(),
            bigMhz = SlowAppTracker.median(twMhz), bigRatio = SlowAppTracker.medianF(twRatio),
            fg = SlowAppTracker.mode(twFg.ifEmpty { listOf(fgPkg()) }), sched27 = eng.sched27)
        val was = slowApps.latest()?.pkg
        val slow = slowApps.update(w)
        slog('I', "Target window summary: ${w.pkg.ifEmpty { "?" }} duration ${"%.1f".format(w.durMs / 1000f)}s inference blocks ${w.blocks} dropped blocks ${w.drops} (${w.dropPct}%) silence-gated blocks ${w.gated} underruns ${w.under} " +
            "feature/synthesis p50 ${w.featP50}/${w.synP50}ms block size ${w.blockMs}ms big cores ${if (w.bigMhz < 0) "?" else "${w.bigMhz}MHz"} (% of peak ${if (w.bigRatio < 0f) "?" else "${(w.bigRatio * 100).toInt()}%"}, median of ${twMhz.size} samples)" +
            " foreground ${w.fg} scheduling ${if (w.sched27) "v27" else "PR #3/calibration profile"} backlog handling ${com.taocrypt.micmask.RvcBacklog.label(tuneBacklog)}" +
            when {
                slow -> " → many dropped blocks and big cores throttled (≤ ${(SlowAppTracker.SLOW_FREQ_RATIO * 100).toInt()}%); hint: set scheduling to auto, backlog 3 blocks, enable performance mode"
                was == w.pkg && slowApps.latest()?.pkg != w.pkg -> " → normal this time, clearing the throttling hint"
                else -> ""
            })
    }
    @Volatile private var liveLevelDb = -120f
    @Volatile private var liveFrames = 0L

    // ------------------------------------------------------------ enroll a voiceprint threshold during a voice-change session (2.1.1-alpha.6)
    /** 0 idle, 1 recording, 2 computing, 3 done, 4 failed (see TX_VP_ENROLL) */
    @Volatile private var vpEnState = 0
    @Volatile private var vpEnErr = 0
    @Volatile private var vpEnDetail = ""
    @Volatile private var vpEnBuf: FloatArray? = null
    @Volatile private var vpEnPos = 0
    @Volatile private var vpEnLevel = -120f
    @Volatile private var vpEnEmb: FloatArray? = null
    @Volatile private var vpEnCons = 0f
    @Volatile private var vpEnWin = 0
    private var vpEnE2 = 0.0; private var vpEnN = 0

    private fun vpEnrollFail(err: Int, detail: String) {
        vpEnBuf = null; vpEnErr = err; vpEnDetail = detail; vpEnState = 4
        slog('W', "Voiceprint enrollment (during voice change) failed: err=$err $detail")
    }

    private fun vpEnrollStart(secs: Int) {
        if (vpEnState == 1 || vpEnState == 2) return
        vpEnEmb = null; vpEnErr = 0; vpEnDetail = ""; vpEnLevel = -120f; vpEnE2 = 0.0; vpEnN = 0
        if (!running || phase != "LIVE") { vpEnrollFail(1, ""); return }
        if (models[com.taocrypt.micmask.SpeakerEmbedder.MODEL]?.isFile != true) { vpEnrollFail(2, ""); return }
        val n = SR * secs.coerceIn(5, 20)
        vpEnPos = 0; vpEnBuf = FloatArray(n); vpEnState = 1
        slog('I', "Voiceprint enrollment (during voice change): started, taking ${n / SR}s from the live chain (recording source=$liveSource path=$recPath system AEC=${aec?.enabled} system NS=${ns?.enabled} software AEC=${tuneAec != 0})")
    }

    private fun vpEnrollCancel() {
        if (vpEnState == 1 || vpEnState == 2) { vpEnBuf = null; vpEnErr = 5; vpEnDetail = ""; vpEnState = 4; slog('I', "Voiceprint enrollment (during voice change): cancelled") }
    }

    /** Recording thread: collect the audio fed into inference (after AEC, before focusing / denoising / thresholding; same source as scoring) into the enrollment buffer */
    private fun vpEnrollFeed(x: ShortArray, n: Int) {
        val b = vpEnBuf ?: return
        if (vpEnState != 1) return
        val p = vpEnPos
        val k = minOf(n, b.size - p)
        for (i in 0 until k) { val v = x[i] / 32768f; b[p + i] = v; vpEnE2 += v.toDouble() * v }
        vpEnN += k
        vpEnPos = p + k
        if (vpEnN >= SR / 5) { vpEnLevel = (10 * Math.log10(vpEnE2 / vpEnN + 1e-12)).toFloat(); vpEnE2 = 0.0; vpEnN = 0 }
        if (vpEnPos >= b.size) {
            vpEnState = 2
            Thread({ vpEnrollCompute(b) }, "vp-enroll").apply { isDaemon = true; start() }
        }
    }

    private fun vpEnrollCompute(x: FloatArray) {
        try {
            val f = models[com.taocrypt.micmask.SpeakerEmbedder.MODEL]
            if (f == null || !f.isFile) { vpEnrollFail(2, ""); return }
            val t0 = System.nanoTime()
            val embs = com.taocrypt.micmask.SpeakerEmbedder(f, 1).use { e ->
                com.taocrypt.micmask.SpeakerGate.enrollEmbeddings(e, x, com.taocrypt.micmask.Voiceprint.ENROLL_FLOOR_DB)
            }
            if (vpEnState != 2) return   // Cancelled during computation
            slog('I', "Voiceprint enrollment (during voice change): valid windows ${embs.size}, took ${(System.nanoTime() - t0) / 1_000_000}ms")
            if (embs.size < com.taocrypt.micmask.Voiceprint.MIN_WINDOWS) { vpEnrollFail(3, "${embs.size}"); return }
            val (ref, cons) = com.taocrypt.micmask.SpeakerGate.meanRef(embs)
            vpEnEmb = ref; vpEnCons = cons; vpEnWin = embs.size; vpEnBuf = null; vpEnState = 3
            slog('I', "Voiceprint enrollment (during voice change): done, consistency ${"%.2f".format(cons)}, waiting for the App to fetch and save")
        } catch (t: Throwable) {
            slog('E', "Voiceprint enrollment (during voice change) computation error", t)
            vpEnrollFail(4, describe(t))
        }
    }

    // ------------------------------------------------------------ monitor-back / preview recording
    @Volatile private var monTrack: AudioTrack? = null
    private val capLock = Any()
    @Volatile private var capturePreview: PreviewCapture? = null
    @Volatile private var previewOrigin: PreviewOrigin? = null

    private fun pendingAtMixer(mic: ShortRing.Stats, out: ShortRing.Stats): Long {
        val origin = previewOrigin ?: return -1
        if (!liveRvcHere || linkRx || origin.session != armGen || origin.generation != engGen ||
            engineState != "Running" || focus.enabled || focus.pending()) return -1
        return origin.pendingAtMixer(mic, out)
    }

    /** Only the background release request waits. Capture and playback use their own workers. */
    private fun previewCommand(sec: Int): IntArray {
        val empty = intArrayOf(0, 0, 0)
        if (sec != 0) {
            val next = if (sec > 0) {
                val tail = if (liveRvcHere) micRing.capacity + outRing.capacity + LiveRvc.WIN48 else 2 * SR
                PreviewCapture(sec.coerceAtMost(30) * SR, tail, micRing.overwrittenSamples, outRing.overwrittenSamples)
            } else null
            synchronized(capLock) {
                capturePreview?.finish("cancelled")
                capturePreview = next
            }
            slog('I', "Record preview cmd=$sec")
            return empty
        }
        val c = synchronized(capLock) {
            val recording = capturePreview ?: return empty
            if (recording.end != null) return@synchronized recording
            if (recording.length <= SR / 5) {
                recording.finish("cancelled"); capturePreview = null; return empty
            }
            val mic = micRing.stats()
            val origin = previewOrigin?.takeIf { liveRvcHere && !linkRx && it.session == armGen && it.generation == engGen &&
                engineState == "Running" && !focus.enabled && !focus.pending() }
            val fallback = (livePrimeMs * 2 + 100).coerceIn(250, 1500) * SR / 1000
            val estimate = if (liveRvcHere) maxOf(fallback, mic.queued + outRing.size() + (engine?.BLOCK_S ?: 0)) else fallback
            // Include the local capture hop that can still be in read()/AEC when the button is released.
            val target = origin?.target(mic, LiveRvc.XF_FR * LiveRvc.UPP + SR / 100) ?: 0L
            recording.release(origin, target, estimate)
            slog('I', "RVC_PREVIEW release gen=$engGen targetOutputSamples=$target maxTailSamples=${recording.maxTail}")
            recording
        }
        if (!c.finished.await(c.maxTail * 1000L / SR + 1000L, java.util.concurrent.TimeUnit.MILLISECONDS)) {
            val partial = synchronized(capLock) {
                if (capturePreview === c && c.finish("clockTimeout")) { capturePreview = null; true } else false
            }
            if (partial) finishPreview(c)
        }
        if (c.end == "cancelled") return empty
        synchronized(capLock) { if (capturePreview === c) capturePreview = null }
        val partial = c.end != "outputPosition" && c.end != "estimated"
        return intArrayOf(0, c.length * 1000 / SR, if (partial) -1 else 0)
    }

    private fun finishPreview(c: PreviewCapture) {
        val tailMs = if (c.releaseAt < 0) 0 else (c.length - c.releaseAt) * 1000 / SR
        slog('I', "RVC_PREVIEW end=${c.end} tailMs=$tailMs capturedSamples=${c.length}")
        playPreview(c.pcm, c.length)
    }

    private fun newMediaTrack(bufMs: Int): AudioTrack {
        val attrs = android.media.AudioAttributes.Builder()
            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build()
        val fmt = AudioFormat.Builder().setSampleRate(SR).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
        val min = AudioTrack.getMinBufferSize(SR, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val b = AudioTrack.Builder().setAudioAttributes(attrs).setAudioFormat(fmt)
            .setBufferSizeInBytes(maxOf(min, SR * bufMs / 1000 * 2))
        if (Build.VERSION.SDK_INT >= 26) b.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        // Android 17: building an AudioTrack in the shell process without a Context throws Cannot create AudioTrack (measured on Redmi 24117RK2CC), so pass shellCtx
        if (Build.VERSION.SDK_INT >= 34) shellCtx?.let { c ->
            runCatching { AudioTrack.Builder::class.java.getMethod("setContext", Context::class.java).invoke(b, c) }
        }
        return b.build()
    }

    // ------------------------------------------------------------ loudspeaker echo (mutual echo: loudspeaker → the peer's voice is picked up by the mic, voice-changed and sent back)
    /** Current output device (updated only in liveLoop's per-second stats, for logging) */
    private var outNow = EchoPolicy.Out.UNKNOWN
    private var outLogged = false
    /** "Loudspeaker-echo risk" judged for this voice-change session (the App hints at most once per voice-change session) */
    @Volatile private var echoFlag = false
    private val echoHint = EchoHint()
    private val focusFb = FocusGateFallback()
    /** Loudspeaker with insufficient focusing compute → temporarily use the voiceprint threshold instead */
    @Volatile private var focusFbOn = false
    /** Whether the voiceprint threshold is actually in effect: the user enabled the threshold (and did not enable focusing), or the loudspeaker fallback switched to it temporarily */
    private fun vpEffective(): Boolean = (tuneVpOn && tuneFocus == 0) || focusFbOn

    /** On every (re-)entry into the live loop: clear the previous round's output-device record, hint, and focusing fallback, and reset the auto-gain cap to the default */
    private fun echoReset() {
        outNow = EchoPolicy.Out.UNKNOWN; outLogged = false; echoFlag = false; echoHint.reset()
        if (focusFbOn) { focusFbOn = false; focus.yieldToGate = false; engine?.voiceprint(vpEffective(), tuneVpThr, tuneVpEmb) }
        focusFb.reset()
        agc.maxGainDb = EchoPolicy.AGC_MAX_DEFAULT_DB
    }

    /**
     * Output device: with monitor-back on, read the actual route of the monitor-back AudioTrack; in network-call mode (API 31+) read the communication device;
     * otherwise infer from connected output devices (Bluetooth > USB > wired > loudspeaker). Returns (type, how obtained)
     */
    private fun outDevice(): Pair<EchoPolicy.Out, String> = runCatching {
        val m = am ?: return@runCatching EchoPolicy.Out.UNKNOWN to "No AudioManager"
        val mt = monTrack
        if (mt != null && Build.VERSION.SDK_INT >= 24) mt.routedDevice?.let { return@runCatching EchoPolicy.outKind(it.type) to "Earcback actual route ${it.type}" }
        if (Build.VERSION.SDK_INT >= 31 && m.mode == android.media.AudioManager.MODE_IN_COMMUNICATION)
            m.communicationDevice?.let { return@runCatching EchoPolicy.outKind(it.type) to "Call device ${it.type}" }
        val types = m.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).map { it.type }
        EchoPolicy.guessFromConnected(types) to "Inferred from connected devices ${types.joinToString(",")}"
    }.getOrElse { EchoPolicy.Out.UNKNOWN to "Read failed ${it.javaClass.simpleName}" }

    /** Other apps currently playing (excluding ourselves / the MicMask App / the system) */
    private fun otherPlayers(): List<Int> = runCatching {
        val m = am ?: return@runCatching emptyList<Int>()
        val pc = android.media.AudioPlaybackConfiguration::class.java
        val gu = pc.getMethod("getClientUid"); val gs = pc.getMethod("getPlayerState")
        val mine = setOf(Process.myUid(), ShellAudioRecord.REC_UID, callerUid)
        m.activePlaybackConfigurations.mapNotNull { c ->
            val u = gu.invoke(c) as Int; val st = gs.invoke(c) as Int
            if (EchoPolicy.isOtherPlayer(u, st, mine)) u else null
        }.distinct()
    }.getOrDefault(emptyList())

    /** Every second (in liveLoop's per-second stats): output-device log, loudspeaker auto-gain cap, loudspeaker-echo hint, focusing fallback */
    private fun echoTick(micOn: Boolean, tgtRec: Int) {
        val (out, how) = outDevice()
        if (!outLogged) { outLogged = true; outNow = out; slog('I', "Output device (start): ${out.label} ($how)") }
        else if (out != outNow) { slog('I', "Output device changed: ${outNow.label} → ${out.label} ($how)"); outNow = out }
        val speaker = out == EchoPolicy.Out.SPEAKER
        // P2: loudspeaker auto-gain cap +6 dB (echo would be amplified together with the voice); other outputs restore +30 dB
        val cap = EchoPolicy.agcMaxDb(out)
        if (agc.maxGainDb != cap) {
            val was = agc.maxGainDb
            agc.maxGainDb = cap
            slog('I', "Auto-gain cap +${"%.0f".format(was)} → +${"%.0f".format(cap)} dB (${if (speaker) "loudspeaker: echo is amplified together with speech" else "not loudspeaker, restored"}; auto gain now ${if (agc.enabled) "on" else "off"})")
        }
        if (!micOn) return
        // P0: loudspeaker + target continuously recording + another app playing → hint once per voice-change session (App dialog / Toast)
        val others = if (speaker && tgtRec > 0 && !echoHint.fired) otherPlayers() else emptyList()
        if (echoHint.step(speaker, tgtRec > 0, others.isNotEmpty())) {
            echoFlag = true
            slog('W', "Loudspeaker echo risk: output=speaker, target app recording continuously for ≥${EchoPolicy.HINT_SUSTAIN_S}s, other apps playing (uid ${others.joinToString(",")})→ " +
                "the other party's voice will be picked up by the mic, voice-changed and sent back; suggest headphones (at most once per voice-change session)")
        }
        // P1: loudspeaker voiceprint focusing repeatedly degrades due to insufficient compute → use the voiceprint threshold if an enrolled voiceprint exists
        val focusOn = tuneFocus != 0 && liveExternal
        val gateReady = tuneVpEmb != null && models[com.taocrypt.micmask.SpeakerEmbedder.MODEL]?.isFile == true
        when (focusFb.step(speaker, focusOn, focus.perfDrops, gateReady)) {
            FocusGateFallback.Act.TO_GATE -> {
                focusFbOn = true; focus.yieldToGate = true
                engine?.voiceprint(vpEffective(), tuneVpThr, tuneVpEmb)
                slog('W', "On loudspeaker, voiceprint focus has ${focus.perfDrops} times degraded for insufficient compute (nearby speech / bypass); the other party's voice on the speaker may be let through as nearby speech → " +
                    "Using the voiceprint threshold this time (voices unlike the owner are attenuated by ${com.taocrypt.micmask.SpeakerGate.ATTEN_DB.toInt()} dB, pass threshold ${"%.2f".format(tuneVpThr)}), focus paused to save compute")
            }
            FocusGateFallback.Act.NO_PRINT -> slog('I', "On loudspeaker, voiceprint focus has ${focus.perfDrops} times degraded for insufficient compute; no voiceprint enrolled for the threshold yet, keeping the current behavior (after enrollment the threshold will be used automatically next time)")
            FocusGateFallback.Act.RESTORE -> {
                focusFbOn = false; focus.yieldToGate = false
                engine?.voiceprint(vpEffective(), tuneVpThr, tuneVpEmb)
                slog('I', "${if (!speaker) "no longer on loudspeaker" else "voiceprint focus turned off"} → voiceprint focus restored, voiceprint threshold restored to settings (${if (vpEffective()) "on" else "off"})")
            }
            FocusGateFallback.Act.NONE -> if (focusFbOn && !focus.yieldToGate) focus.yieldToGate = true   // Cleared by focus.reset when the engine is rebuilt
        }
    }


    private fun setMonitor(on: Boolean) {
        if (on) {
            if (monTrack != null) return
            // 2.1.1-alpha.7: capacity 60 → 100 ms (cap only; actual queuing held by MonQueue at about 40 ms), leaving headroom for writer jitter and reducing dropped writes
            runCatching { newMediaTrack(100).also { it.play(); monTrack = it } }
                .onSuccess { slog('I', "Monitor on (headphones recommended; loudspeaker will feedback)") }
                .onFailure { slog('E', "Failed to enable monitor", it) }
        } else {
            val t = monTrack ?: return
            monTrack = null
            runCatching { t.stop() }; runCatching { t.release() }
            slog('I', "Monitor off")
        }
    }

    private val monBuf = ShortArray(SR / 100)

    // ------------------------------------------------------------ software echo cancellation (AEC3, phase 1: reference = this process's monitor-back / preview recording)
    /**
     * 2.1.1-alpha.7: all samples written to monTrack for monitor-back (including pre-filled silence) are recorded in write order; when AEC takes a reference it takes, by monTrack's playhead,
     * "the 10 ms just played out", no longer "the 10 ms just written" (written and read on the liveLoop thread)
     */
    private val aecAlign = com.taocrypt.micmask.PlayoutAligner(SR * 2)
    /** Monitor-back queue stabilizer (pre-fills silence after start/underrun, writes less when the backlog stays excessive); liveLoop thread */
    private val monQ = com.taocrypt.micmask.MonQueue(SR, MON_TARGET_MS)
    /** The monTrack most recently written by the tap (when it changes, reset alignment and queuing) */
    private var monSeen: AudioTrack? = null
    private var monUnderLast = -1
    private val monZeros = ShortArray(SR / 10)
    /** AEC fallback half-duplex ducking; liveLoop thread */
    private val aecDuck = com.taocrypt.micmask.AecDuck()
    /** round16: reference pre-delay (when loudspeaker playback has unreported output delay, push the reference back by AEC3's estimated delay); liveLoop thread */
    private val aecPre = com.taocrypt.micmask.AecPreDelay()
    private var aecPreSeq = -1

    /**
     * Whether the fallback applies: loudspeaker playback (monitor-back AudioTrack actually routed to loudspeaker/earpiece; when the route is unavailable, look for a headset),
     * or playing a preview recording without headphones on. [headset] = whether a headset-class output is currently connected
     */
    private fun aecOnSpeaker(headset: Boolean): Boolean {
        val mt = monTrack
        if (mt != null) {
            val d = if (Build.VERSION.SDK_INT >= 24) runCatching { mt.routedDevice }.getOrNull() else null
            if (d != null) return d.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER ||
                d.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE || d.type == 24 /* TYPE_BUILTIN_SPEAKER_SAFE（API 30） */
            return !headset
        }
        return previewPlaying && !headset
    }

    /** Frames the monitor-back AudioTrack has played so far (playhead, unsigned 32-bit); -1 when unavailable */
    private fun monHead(t: AudioTrack): Long = runCatching { t.playbackHeadPosition.toLong() and 0xffffffffL }.getOrDefault(-1L)
    /** Samples written by preview-recording playback (written by the preview thread, read by liveLoop) */
    private val aecPrevRef = ShortRing(SR)
    @Volatile private var previewPlaying = false
    /** Used only in the liveLoop thread */
    private var softAec: com.taocrypt.micmask.SoftAec? = null
    /** Monitor-back / preview recording takes voice only (before sound effects are mixed in); sound effects enter only the microphone; long-press the floating window for loudspeaker playback of sound effects locally */
    private fun voiceTap(buf: FloatArray, n: Int) {
        for (i in 0 until n) monBuf[i] = (buf[i] * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        tap(monBuf, n)
    }

    /** Output one AEC stats line (AEC3 metrics + reference-chain counters) and clear the counters; called from the liveLoop thread */
    private fun aecReport(tag: String) {
        val r = softAec?.report() ?: return
        val mt = monTrack
        val ur = if (mt != null && Build.VERSION.SDK_INT >= 24) runCatching { mt.underrunCount }.getOrDefault(-1) else -1
        val dUr = if (ur >= 0 && aecMonUnderBase >= 0) ur - aecMonUnderBase else -1
        if (ur >= 0) aecMonUnderBase = ur
        fun ms(x: Long) = x * 1000 / SR
        val q = monQ
        val qs = if (q.qN > 0) "${ms(q.qSum / q.qN)}/${ms(q.qMin)}/${ms(q.qMax)}" else "?"
        val alignQ = if (aecAlignN > 0) "${ms(aecAlignSum / aecAlignN)}ms（${ms(aecAlignMin)}~${ms(aecAlignMax)}）" else "?"
        val d = aecDuck
        val duck = when {
            !aecDuckAllowed -> "N/A (${if (monTrack == null && !previewPlaying) "no speaker output" else "headset"})"
            d.engaged -> "Engaged"
            else -> "Not engaged"
        } + (if (d.engages > 0) " engaged ${d.engages} times this stretch" else "") +
            (if (d.engaged || d.duckFrames > 0 || d.nearCount > 0) " ducked ${d.duckFrames * 10}ms amount avg -${if (d.duckFrames > 0) "%.1f".format(d.duckDbSum / d.duckFrames) else "0"} dB deepest -${"%.0f".format(d.maxDuck)} dB (cap ${"%.0f".format(d.maxDuckDb)})" +
                " near-end decisions ${d.nearCount} times not ducked ${d.spareFrames * 10}ms echo lag≈${d.lag * 10}ms correlation ${"%.2f".format(d.corr)} coupling ${if (d.couplingDb.isNaN()) "?" else "%.0f".format(d.couplingDb)}dB" else "")
        // Since alpha.7: playback-position source, getTimestamp output delay (write → loudspeaker output) and extra HAL/DSP delay beyond playbackHeadPosition
        val srcS = when {
            aecTsFrames > 0 && aecHeadFrames == 0 -> "timestamp"
            aecTsFrames > 0 -> "timestamp (${aecHeadFrames * 10}ms fallback to playhead)"
            aecHeadFrames > 0 -> "playhead (timestamp unavailable)"
            else -> if (aecHeadOk) "?" else "none (fallback to writes)"
        }
        val tsLat = if (aecTsLatN > 0) "${ms(aecTsLatSum / aecTsLatN)}/${ms(aecTsLatMin)}/${ms(aecTsLatMax)}ms (${ms(aecTsDiffSum / aecTsLatN)}ms more than playhead)" else "?"
        val capS = when {
            aecCapTsFrames > 0 && aecCapEstFrames == 0 -> "recording timestamp"
            aecCapTsFrames > 0 -> "recording timestamp (${aecCapEstFrames * 10}ms estimated)"
            else -> "estimated"
        }
        slog('I', "AEC${if (tag.isEmpty()) "" else " ($tag)"}: $r | reference alignment: output position=$srcS getTimestamp output latency avg/min/max $tsLat recording timestamp=$capS ahead by ${AEC_REF_LEAD_MS}ms " +
            "queue compensation $alignQ nudges ${aecAlign.nudges} times resyncs ${aecAlign.resyncs} times silence-filled ${ms(aecAlign.zeroed)}ms " +
            "unwritten zero-fill ${ms(aecAlign.missing)}ms pre-delay ${aecPre.preMs}ms (adjusted ${aecPre.changes} times) | monitor: queue avg/min/max $qs ms (target $MON_TARGET_MS) prefills ${q.prefills} times ${ms(q.prefillSamples)}ms waited-for-playhead underwrites ${ms(q.waitTrimmed)}ms " +
            "trimmed ${ms(q.trimmedSamples)}ms underruns ${if (dUr >= 0) "$dUr" else "?"} times dropped writes $aecMonPartial times ${ms(aecMonDrop)}ms | fallback: $duck | output backlog ${ms(outRing.size().toLong())}ms")
        aecMonDrop = 0L; aecMonPartial = 0
        aecAlign.clearCounters(); q.clearStats(); d.clearStats(); aecPre.clearCounters()
        aecAlignSum = 0L; aecAlignN = 0; aecAlignMin = Long.MAX_VALUE; aecAlignMax = 0L
        aecTsFrames = 0; aecHeadFrames = 0; aecCapTsFrames = 0; aecCapEstFrames = 0
        aecTsLatSum = 0L; aecTsLatN = 0; aecTsLatMin = Long.MAX_VALUE; aecTsLatMax = 0L; aecTsDiffSum = 0L
    }

    // AEC reference-chain stats (read/written by the liveLoop thread; cleared after outputting the AEC stats line)
    /** Samples of monitor-back non-blocking writes that did not land and were dropped (these samples were not played out and do not enter the reference) */
    private var aecMonDrop = 0L
    private var aecMonPartial = 0
    /** Reference alignment: per-frame "queue compensation" (samples the reference start lags the end of writes) cumulative / min / max */
    private var aecAlignSum = 0L
    private var aecAlignN = 0
    private var aecAlignMin = Long.MAX_VALUE
    private var aecAlignMax = 0L
    /** Whether the latest frame could obtain the monitor-back playhead */
    private var aecHeadOk = true
    /** Playback position: frames using timestamps / falling back to the playhead; recording time: frames using AudioRecord timestamps / estimates */
    private var aecTsFrames = 0
    private var aecHeadFrames = 0
    private var aecCapTsFrames = 0
    private var aecCapEstFrames = 0
    /** getTimestamp output delay (already written − current playback position, in samples) cumulative/min/max, and cumulative "playhead − timestamp playback position" */
    private var aecTsLatSum = 0L
    private var aecTsLatN = 0
    private var aecTsLatMin = Long.MAX_VALUE
    private var aecTsLatMax = 0L
    private var aecTsDiffSum = 0L
    /** Most recent getTimestamp of the monitor-back AudioTrack (framePosition / nanoTime, -1 = none); read/written by the liveLoop thread, cleared when monTrack changes */
    private val monTs = android.media.AudioTimestamp()
    private var monTsFrame = -1L
    private var monTsNs = 0L
    private var monTsPoll = 0
    /** Whether the fallback applies (AEC on + loudspeaker): evaluated once per second by liveLoop */
    private var aecDuckAllowed = false
    /** Monitor-back AudioTrack underrun count (system cumulative value, differenced when reporting) */
    private var aecMonUnderBase = -1

    /** Every 10 ms frame of voice-change output passes here: monitor-back + preview recording */
    private fun tap(mono: ShortArray, n: Int) {
        monTrack?.let { t ->
            if (t !== monSeen) {
                monSeen = t; aecAlign.reset(); monQ.reset(); monTsFrame = -1L; monTsPoll = 0
                monUnderLast = if (Build.VERSION.SDK_INT >= 24) runCatching { t.underrunCount }.getOrDefault(-1) else -1
            }
            // 2.1.1-alpha.7: monitor-back queue stabilization — pre-fill 40 ms of silence on the first write, top up 40 ms after an underrun; when a whole second runs more than 25 ms over, write a few ms less to pull it back.
            // Previously the queue hovered at 0~10 ms and any writer jitter (injection writes take 20~40 ms singly, mic reads occasionally 80 ms) caused underruns; on alpha.6 hardware, 20~53 underruns every 3 s
            val head = monHead(t)
            val queued = if (head >= 0) (aecAlign.written - head).coerceAtLeast(0L) else -1L
            val ur = if (Build.VERSION.SDK_INT >= 24) runCatching { t.underrunCount }.getOrDefault(-1) else -1
            val underran = ur >= 0 && monUnderLast >= 0 && ur > monUnderLast
            if (ur >= 0) monUnderLast = ur
            // round16: while the playhead has not moved yet (new AudioTrack, first tens of ms), do not pre-fill and write in limited amounts; pre-fill only once it moves; queuing within 300 ms of start is excluded from stats
            monQ.plan(queued, underran, n, headMoving = head > 0)
            var pre = monQ.prefill
            while (pre > 0) {
                val zw = t.write(monZeros, 0, minOf(pre, monZeros.size), AudioTrack.WRITE_NON_BLOCKING)
                if (zw <= 0) break
                aecAlign.writeZeros(zw); pre -= zw
            }
            val off = monQ.skip.coerceIn(0, n)
            val w = t.write(mono, off, n - off, AudioTrack.WRITE_NON_BLOCKING)
            if (w < 0) setMonitor(false)
            else {
                // 2.1.1-alpha.6: the software AEC reference records only samples actually written into monitor-back (when the buffer is full, samples that did not land were never played out; recording n of them as before progressively misaligned the reference from actual playback)
                if (w < n - off) { aecMonDrop += (n - off - w).toLong(); aecMonPartial++ }
                // Recorded whether or not AEC is on (this records the AudioTrack's frame numbers, which queuing and alignment rely on)
                if (w > 0) aecAlign.write(mono, off, w)
            }
        }
        val done = synchronized(capLock) {
            val c = capturePreview ?: return@synchronized null
            val output = outRing.stats()
            val playedPosition = output.written - output.queued
            if (c.append(mono, n, engGen, playedPosition, micRing.overwrittenSamples, outRing.overwrittenSamples)) {
                // A suspended UI may send "release" after the sample limit played the preview.
                if (c.releaseAt >= 0) capturePreview = null
                c
            } else null
        }
        done?.let { finishPreview(it) }
    }

    private fun playPreview(pcm: ShortArray, count: Int) {
        Thread({
            var track: AudioTrack? = null
            try {
                slog('I', "Preview recording playback started, ${count * 1000 / SR}ms")
                val t = newMediaTrack(200).also { track = it }
                t.play()
                aecPrevRef.clear(); previewPlaying = true
                var o = 0
                while (o < count) {
                    val w = t.write(pcm, o, minOf(4800, count - o)); if (w <= 0) break
                    if (tuneAec != 0) aecPrevRef.write(pcm, o, w)   // Software AEC reference: preview playback (in the same shell process)
                    o += w
                }
                var head = monHead(t)
                val deadline = android.os.SystemClock.elapsedRealtime() + t.bufferSizeInFrames * 1000L / SR + 1000L
                while (head in 0 until o.toLong() && android.os.SystemClock.elapsedRealtime() < deadline) {
                    Thread.sleep(10); head = monHead(t)
                }
                if (head < 0L) Thread.sleep(t.bufferSizeInFrames * 1000L / SR + 10L)
                if (o != count || head < o) slog('W', "Audition playhead did not confirm all samples head=$head written=$o captured=$count")
            } catch (t: Throwable) { slog('E', "Preview playback failed", t) }
            finally { runCatching { track?.stop() }; runCatching { track?.release() }; previewPlaying = false; aecPrevRef.clear() }
        }, "preview").start()
    }

    /**
     * Live pipeline: record the real mic in the shell (uid 2000) process → pitch-shift → write into the injection channel.
     * A non-App uid is unaffected by the "background App recording is silenced" policy (inferred), so here the real mic is still captured while QQ/WeChat record in the foreground.
     */
    /** liveLoop0 exited on Java-heap exhaustion and needs to release caches and reopen (without disarm) */
    @Volatile private var oomRestart = false

    /**
     * round7 N2: live voice-change main-loop shell. When the main loop OOMs (vivo V2425A: with the heap topped out liveLoop cannot allocate even 16 bytes and voice change silently stops),
     * first drop the inference engine's large caches (retrieval index, etc.) and GC, then reopen the recording / injection loop once; stop only if the second attempt also OOMs, with an explicit hint.
     */
    private fun liveLoop() {
        var oomTries = 0
        while (true) {
            oomRestart = false
            liveLoop0()
            if (!oomRestart) return
            if (!running) return
            oomTries++
            val freed = engine?.trimMemory().orEmpty()
            System.gc()
            if (oomTries > 1) {
                lastError = "Out of memory in the injector process; voice changing stopped: tap \"Stop injection\" in Settings, then start again"
                micHint = lastError
                slog('E', "Live voice-change main loop ran out of memory for the time(s): $oomTries (heap ${heapLine()}), stopping voice change")
                disarm("live-oom")
                return
            }
            slog('W', "Live voice-change main loop out of memory: released inference cache (${freed.ifEmpty { "none" }}), heap ${heapLine()}, reopening recording / injection loop")
        }
    }

    private fun liveLoop0() {
        val c = shellCtx
        var rec: android.media.AudioRecord? = null
        var watchdog: Thread? = null
        try {
            resetLiveWrite()
            avoidVoip = false; ownLoopReq = 0; ownLoopTries = 0; ownLoopLastNs = 0L; micShareTried.clear(); micShareGaveUp = false; shareRetakeNs = 0L; p1cDone.clear()
            val minBuf = android.media.AudioRecord.getMinBufferSize(SR,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val bufBytes = maxOf(minBuf, SR / 50 * 2 * 2)
            val log: (Char, String) -> Unit = { lv, m -> slog(lv, m) }
            /** Build recording + AEC/NS and start; returns null on failure (lastError already written) */
            fun openRec(): android.media.AudioRecord? {
                // Standard Builder → fall back to native_setup on failure (some ROMs such as vivo changed the constructor); recCompat = force the fallback, for testing
                // Auto scope and unable to exclude ourselves: shell records the real mic with VOICE_PERFORMANCE, which is not in the takeover list
                if (scopeAll && autoNoExclude && Build.VERSION.SDK_INT >= 29 && liveSource != 10) { slog('I', "Recording source changed to VOICE_PERFORMANCE (avoid recording the injected voice)"); liveSource = 10 }
                // alpha.18: this voice-change session has confirmed source 7 shares an input with the target and leaks into the injection channel → no fallback/restore returns to source 7
                if (avoidVoip && liveSource == android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION) {
                    // round8 P1-a: vivo no longer always switches to src 1 (sharing an input with the recorder / Douyin's usual src 1 would leak again), preferring 9 then 6
                    val a = avoidSrc()
                    slog('I', "Source switch [avoid call source]: confirmed this device's source 7 conflicts with the target (routed into the injection channel / preemptively muted), switching to recording source $a (${if (a == 1) "raw mic" else if (a == 9) "unprocessed recording" else "voice recognition source"}, body mic pinned)")
                    liveSource = a
                    if (a != 1 && !agc.enabled) agcFor(a, lvlHist.maxOrNull()?.takeIf { it > -60f } ?: -32f)
                }
                var res = ShellAudioRecord.create(liveSource, SR, bufBytes, c, recCompat, log)
                if (res.rec == null && !(scopeAll && autoNoExclude) && liveSource != android.media.MediaRecorder.AudioSource.MIC) {
                    slog('W', "Recording source $liveSource init failed, falling back to MIC")
                    liveSource = android.media.MediaRecorder.AudioSource.MIC
                    res = ShellAudioRecord.create(liveSource, SR, bufBytes, c, recCompat, log)
                }
                // alpha.10 (user screenshot 12-15: src 6 / src 1 both conventional and native_setup returned -20, then DISARM immediately):
                // the microphone is often briefly held exclusively by a just-switched-away App (Douyin, screen recording, calls), or privacy-sensitive recordings are mutually exclusive → retry after a while, flipping the privacy-sensitive flag from the 2nd attempt
                if (res.rec == null) {
                    val firstSrc = liveSource
                    val oldPs = ShellAudioRecord.privacySensitive
                    for ((i, wait) in longArrayOf(300L, 800L, 1500L).withIndex()) {
                        if (!running) break
                        try { Thread.sleep(wait) } catch (_: InterruptedException) { break }
                        if (i >= 1 && Build.VERSION.SDK_INT >= 30) ShellAudioRecord.privacySensitive = !oldPs
                        slog('W', "Recording creation failed, retrying after ${wait}ms (attempt ${i + 1}/3, source $firstSrc, privacy-sensitive=${ShellAudioRecord.privacySensitive})")
                        res = ShellAudioRecord.create(firstSrc, SR, bufBytes, c, recCompat, log)
                        if (res.rec == null && firstSrc != android.media.MediaRecorder.AudioSource.MIC && !(scopeAll && autoNoExclude))
                            res = ShellAudioRecord.create(android.media.MediaRecorder.AudioSource.MIC, SR, bufBytes, c, recCompat, log)
                                .also { if (it.rec != null) liveSource = android.media.MediaRecorder.AudioSource.MIC }
                        else if (res.rec != null) liveSource = firstSrc
                        if (res.rec != null) { slog('I', "Recording retry succeeded (attempt ${i + 1}, source $liveSource)"); break }
                    }
                    if (res.rec == null) ShellAudioRecord.privacySensitive = oldPs
                }
                recPath = res.path
                val r = res.rec
                if (r == null || r.state != android.media.AudioRecord.STATE_INITIALIZED) {
                    runCatching { r?.release() }
                    lastError = if (res.error.contains("-20") || res.error.contains("Cannot create AudioRecord"))
                        "Cannot open the microphone: the system refused to create the recording (${res.error}). Common causes: another app is using the microphone (a call, screen recording, live stream or voice input), or the Shizuku authorization expired. Close the app holding the microphone, reactivate Shizuku and try again; if it still fails, export the logs and report it."
                    else "Shell recording initialization failed (${res.error})"
                    return null
                }
                slog('I', "LIVE recording path=${res.path} forced compat=$recCompat sdk=${Build.VERSION.SDK_INT} ${Build.MANUFACTURER}/${Build.MODEL}")
                // Echo cancellation / noise suppression: loudspeaker audio is recorded by the real mic, so remove it with the system AEC (mostly Qualcomm hardware)
                val sid = r.audioSessionId
                runCatching { aec?.release() }; runCatching { ns?.release() }
                aec = if (android.media.audiofx.AcousticEchoCanceler.isAvailable())
                    runCatching { android.media.audiofx.AcousticEchoCanceler.create(sid)?.apply { enabled = true } }.getOrNull() else null
                ns = if (android.media.audiofx.NoiseSuppressor.isAvailable())
                    runCatching { android.media.audiofx.NoiseSuppressor.create(sid)?.apply { enabled = true } }.getOrNull() else null
                slog('I', "LIVE echo cancellation available=${android.media.audiofx.AcousticEchoCanceler.isAvailable()} enabled=${aec?.enabled} system noise suppression enabled=${ns?.enabled} (recording source=$liveSource)")
                // Mutual echo (vivo A16): when system AEC creation fails (status -1, already-enabled=null), source 7 must not count as "already has system echo cancellation"
                sysAecOn = aec?.let { e -> runCatching { e.enabled }.getOrDefault(false) } == true
                sysAecWarned = false
                // Specified real mic: Xiaomi A13 measured its own recording routed to the injection channel (device 25 remote submix), recording silence and competing with the target app for the channel
                runCatching {
                    slog('I', "Input mic selection=${listOf("Auto", "body mic", "headset mic", "Bluetooth headset").getOrElse(tuneMic) { "?" }}")
                    val want = pickMic(true)
                    curMicId = want?.id ?: -1
                    curMicBt = want != null && want.type in BT_IN_TYPES
                    if (curMicBt) btEnable()
                    // 2.1.4-alpha.2 B3: no Bluetooth mic was specified this time (no Bluetooth headset mic found, fell back to auto / input channel changed), but the call link opened earlier for Bluetooth is still open → withdraw it,
                    // so the headset does not stay in call mode (mono) while recording actually uses the body mic (22:33:11 log). Do not withdraw while the link is being rebuilt (B2)
                    else if ((btCommSet || btScoStarted) && btPendingNs == 0L)
                        btRestore(if (tuneMic == 3) (if (btParked) "On-demand claim: target is not recording" else "No Bluetooth headset mic found; fell back to auto") else "Input channel is not a Bluetooth headset")
                    if (want != null) slog('I', "LIVE preferred input device ${want.type}/${want.productName} → ${r.setPreferredDevice(want)}")
                }
                r.startRecording()
                if (tuneMic == 3) Thread({ runCatching { Thread.sleep(600) }; if (curRec === r || curRec == null) logRoute(r, "Bluetooth headset: ") }, "bt-route").apply { isDaemon = true; start() }
                lastReadNs = System.nanoTime()
                val rd = runCatching { r.routedDevice }.getOrNull()
                slog(if (rd?.type == android.media.AudioDeviceInfo.TYPE_REMOTE_SUBMIX) 'W' else 'I', "LIVE started: src=$liveSource semis=$liveSemis dev=${rd?.type}/${rd?.productName}" +
                    (if (rd?.type == android.media.AudioDeviceInfo.TYPE_REMOTE_SUBMIX) " (recorded the injection channel!)" else ""))
                return r
            }
            // Concurrent-recording arbitration: the system only allows the "topmost / most recently started" stream; whoever of us and the foreground TT opens later wins (realme uid 2000 measured).
            // Register ourselves as an accessibility uid (excluded from arbitration) + VOICE_RECOGNITION only when the target app is silenced; registering from the start on vivo records silence (test9 measured)
            a11yFailed = false; a11yPrevSrc = -1; a11yIdle = 0
            // alpha.6: on non-vivo models, register the accessibility uid + recording source 6 from the start. Waiting until the target app is silenced takes 0.2–1.3 s to switch,
            // and short WeChat voice messages are simply too late (M332BF log); source 6 measured usable on realme test9 and Xiaomi 2604FRK1EC. Registering from the start on vivo records silence, so delayed switching remains there
            // alpha.7: choose by scene — on loudspeaker during a call (mode=IN_COMMUNICATION/IN_CALL, no headset) source 6 has no echo cancellation and easily howls,
            // so keep the original recording source then (mostly call source 7 with AEC) and use the old delayed switch once silenced; switch back to source 6 after the call ends or a headset is plugged in
            val isVivo = Build.MANUFACTURER.equals("vivo", true) || Build.BRAND.equals("vivo", true) || Build.BRAND.equals("iqoo", true)
            val preOk = !isVivo && Build.VERSION.SDK_INT >= 29 && liveSource != 10 && !(scopeAll && autoNoExclude)
            fun headsetOut(): Boolean = runCatching {
                val t = setOf(android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET, android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                    android.media.AudioDeviceInfo.TYPE_USB_HEADSET, android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                    android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, 26 /* TYPE_BLE_HEADSET（API 31） */)
                (am ?: return@runCatching false).getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).any { it.type in t }
            }.getOrDefault(false)
            // round7 N8: look at network calls only (mode 3). Carrier calls (mode 2) do not switch recording source (with a Xiaomi recorder recording calls, switching sources back and forth interferes with call recording)
            fun echoRisk(): Boolean = runCatching {
                val m = am?.mode
                m == android.media.AudioManager.MODE_IN_COMMUNICATION && !headsetOut()
            }.getOrDefault(false)
            var preOn = false; var preRevoked = false; var riskSec = 0; var safeSec = 0
            /** round10: when a loudspeaker-call fallback switched away from source 7 to avoid it, remember the user's original recording source so that returning to accessibility recording still treats it as "the original source" */
            var preOrigSrc = -1
            /** round10: most recent time the target was seen recording (debounce for switching back to accessibility recording) */
            var tgtRecLastNs = 0L
            // round7 N4: opening level check for accessibility recording (source 6). On Xiaomi etc. source 6 gain is very low (block-level p90 only -43~-46 dB, source 7 is -19~-22),
            // and most speech falls below the AI silence threshold (-60 dB) and is skipped as silence. If the peak within the first voiced 5 s after opening is below -40 dB → enable auto-gain (adaptive, cap +30 dB, with a noise gate)
            var preChkSec = -1; var prePeak = -200f; var preAgc = false
            /** At opening (or after a call ends), switch to accessibility recording + source 6 without rebuilding the recording (caller's job) */
            fun preEnable(why: String): Boolean {
                if (!a11yBoost(true)) return false
                a11yPrevSrc = if (preOrigSrc >= 0) preOrigSrc else liveSource
                preOrigSrc = -1
                slog('I', "$why: recording source $liveSource → 6 (accessibility recording)")
                liveSource = 6; a11yChkSec = -1; preOn = true; preRevoked = false
                preChkSec = 0; prePeak = -200f
                a11yThread?.interrupt()
                a11yThread = Thread({ try { while (true) { Thread.sleep(3000); a11yBoost(true, quiet = true) } } catch (_: InterruptedException) {} }, "a11y-keep").apply { isDaemon = true; start() }
                return true
            }
            /** Open local recording (at opening, or when the link goes from receive-only to bidirectional): includes opening accessibility pre-registration; returns false on failure (lastError already written) */
            fun startMic(): Boolean {
                if (preOk && !preOn && !preRevoked) {
                    if (echoRisk()) { preRevoked = true; slog('I', "On loudspeaker and in a call, keeping recording source $liveSource (echo cancellation); switch to accessibility recording only if muted") }
                    else preEnable("Using accessibility recording from the start (non-vivo, ${if (headsetOut()) "headset in use" else "not in a call"})")
                }
                val r = openRec() ?: return false
                rec = r; curRec = r
                return true
            }
            /** Close local recording (link goes from bidirectional back to receive-only): withdraw accessibility registration, restore the recording source, release recording and system AEC/NS */
            fun stopMic(why: String) {
                curRec = null
                a11yThread?.interrupt(); a11yThread = null
                if (a11yOn) a11yBoost(false)
                if (a11yPrevSrc >= 0) liveSource = a11yPrevSrc
                a11yPrevSrc = -1; a11yFailed = false; a11yChkSec = -1; a11yIdle = 0; tgtSilSec = 0
                preOn = false; preRevoked = false; riskSec = 0; safeSec = 0; preChkSec = -1; preAgc = false
                runCatching { rec?.stop() }; runCatching { rec?.release() }; rec = null
                runCatching { aec?.release() }; runCatching { ns?.release() }; aec = null; ns = null; sysAecOn = false
                micHint = ""; agc.stop()
                slog('I', "Link: $why, closing the local mic (avoid the system muting the target app)")
            }
            micHint = ""; recRebuilds = 0; btFellBack = false; btParked = false; btPendingNs = 0L
            tgtOpenAtNs = 0L; silFastAgeMs = -1L; twStartNs = 0L; twEng = null
            echoReset()
            // Link receive-only: do not open the local mic; the injection loop is driven by the monotonic clock, one 10 ms frame at a time
            var noMicSince = 0L
            var biWarned = false; var biSilSec = 0
            if (linkRxOnly()) {
                slog('I', "Link: receive-only, local mic not opened (avoid the system muting the target app), injection driven by the monotonic clock at 10 ms/frame")
            } else {
                if (liveExternal && linkRx) slog('W', "Link: bidirectional (receive injection + send local mic), local mic required; the system may mute the target app due to concurrent-recording arbitration, keeping the accessibility fallback")
                if (!startMic()) return
            }
            // Watchdog: if no microphone data is read for 0.6 s (dead stream, route switch, audio-service restart), stop the current recording and let the main loop rebuild it
            tgtOpenNs.set(0L)
            watchdog = Thread({
                var micChk = 0
                var tgtPrev = -1
                var btIdleSince = 0L
                while (running) {
                    runCatching { Thread.sleep(200) }
                    // Specified app: a target clone uid appears while recording (not yet in the rules) → add it to the rules, before counting recordings, so this round already counts it as the target
                    runCatching { cloneCheck() }.onFailure { slog('W', "Clone check failed: ${describe(it)}") }
                    // Target mic-open detection (AI external mode only): placed in the watchdog thread (once per 200 ms), no binder calls inside the mic-read/write main loop.
                    // The first time only records a baseline: the target already recording at voice-change start does not count as opening its mic
                    val rc = recCount()
                    tgtRecNow = rc
                    // alpha.8: tell the engine the target recording state (backlog handling does not drop speech segments while the target is not recording / within 2 s of opening); link sending ignores this
                    if (liveExternal && !linkTap) engine?.noteTargetRec(rc)
                    if (liveExternal) {
                        if (tgtPrev == 0 && rc > 0) tgtOpenNs.set(System.nanoTime())
                    }
                    // phone15: target opened its mic (0 → ≥1) → reset the quick re-takeover count; a mic opened by the target itself in call mode → learn "opens its mic itself"
                    if (tgtPrev == 0 && rc > 0) {
                        retakeCount = 0; ownLoopTries = 0
                        tgtOpenAtNs = System.nanoTime()
                        runCatching { twBegin() }
                        val m0 = runCatching { am?.mode ?: -9 }.getOrDefault(-9)
                        if ((m0 == AudioManager.MODE_IN_COMMUNICATION || m0 == AudioManager.MODE_IN_CALL) && policy != null && !cycling) noteSelfOpen("Mic opened during a call without withdrawing injection", learn = true)
                    }
                    // 2.1.4-alpha.2 F1: target stopped recording → write a window summary; while recording, sample big-core frequency / foreground app every 1 s
                    if (tgtPrev > 0 && rc == 0) runCatching { twEnd() }
                    else if (rc > 0 && ++twTick >= 5) { twTick = 0; runCatching { twSample() } }
                    tgtPrev = rc
                    // 2.1.4-alpha.2 A1: local recording silenced by the system within 2 s of the target opening its mic → do not wait for the per-second count to reach 2 s, notify the mic-reading thread to handle it immediately (same branch set as the per-second check: in-process supply goes non-privacy → switch to accessibility → rebuild).
                    // The watchdog already has to inspect recording sessions every 200 ms here, so one extra local-silence check; do not report while rebuilding (curRec=null) or within 1 s of a rebuild (including ones triggered by this watchdog's read errors)
                    val openAt = tgtOpenAtNs
                    if (openAt != 0L && Build.VERSION.SDK_INT >= 29) {
                        val nowO = System.nanoTime()
                        val age = (nowO - openAt) / 1_000_000
                        val r0 = curRec
                        if (age > TargetOpenRules.SIL_FAST_WINDOW_MS || rc <= 0) tgtOpenAtNs = 0L
                        else if (r0 != null && silFastAgeMs < 0) {
                            val silNow = runCatching {
                                val sid = r0.audioSessionId
                                am?.activeRecordingConfigurations?.firstOrNull { it.clientAudioSessionId == sid }?.isClientSilenced == true
                            }.getOrDefault(false)
                            val sinceRb = if (lastRecRebuildNs == 0L) Long.MAX_VALUE else (nowO - lastRecRebuildNs) / 1_000_000
                            if (TargetOpenRules.fastSilence(age, silNow, sinceRb)) { silFastAgeMs = age; tgtOpenAtNs = 0L }
                        }
                    }
                    // phone15: injection channel-leak detection (check the route every 200 ms while the target is recording; on anomaly, quickly re-take over)
                    if (rc > 0) {
                        val m1 = runCatching { am?.mode ?: -9 }.getOrDefault(-9)
                        // round7 N8: carrier calls (mode 2) go over the baseband; no channel-leak detection / quick re-takeover
                        if (m1 != AudioManager.MODE_IN_CALL) routeCheck(m1 == AudioManager.MODE_IN_COMMUNICATION, curRec)
                    }
                    val r = curRec ?: continue
                    // 2.1.4-alpha.2 B2: on-demand occupation. Target stops recording for 3 s → release the call link (headset returns to media mode, video / music regain stereo), recording falls back to the body mic;
                    // target opens its mic → reopen the call link immediately; during link building (0.3–1 s) keep covering with the body mic, and switch to the Bluetooth mic only once the communication device is Bluetooth and 0.5 s have passed (wait at most 1.5 s).
                    // No recording rebuild (only the preferred device changes, as with mid-session headset plugging), so it cannot stack with A1's mic-open-silence rebuild / watchdog rebuilds
                    if (tuneBtLazy && tuneMic == 3 && !btFellBack) {
                        val nowB = System.nanoTime()
                        if (rc > 0) btIdleSince = 0L else if (btIdleSince == 0L) btIdleSince = nowB
                        val idleMs = if (btIdleSince == 0L) 0L else (nowB - btIdleSince) / 1_000_000
                        if (curMicBt && TargetOpenRules.btShouldPark(true, true, btFellBack, rc, idleMs, btParked)) {
                            btParked = true; btPendingNs = 0L
                            runCatching {
                                btRestore("On-demand claim: target stopped recording ${idleMs}ms ago")
                                val alt = pickMic(false)
                                if (alt != null) {
                                    curMicId = alt.id; curMicBt = false
                                    slog('I', "On-demand: target stopped recording ${idleMs}ms ago, releasing the Bluetooth call link, recording falling back to ${alt.type}/${alt.productName} ${r.setPreferredDevice(alt)} (headset back to media mode, video/music stereo restored)")
                                }
                            }
                        }
                        if (btParked && rc > 0 && btPendingNs == 0L) {
                            btPendingNs = nowB
                            val ok = btEnable()
                            slog('I', "On-demand: target opened the mic, reopening the Bluetooth call link (${if (ok) "initiated" else "failed, left to the per-second reselection"}); body mic covers during link setup")
                            if (!ok) { btParked = false; btPendingNs = 0L }
                        }
                        val pend = btPendingNs
                        if (pend != 0L) {
                            val el = (nowB - pend) / 1_000_000
                            val commBt = Build.VERSION.SDK_INT < 31 || runCatching { am?.communicationDevice?.type in BT_IN_TYPES }.getOrDefault(false)
                            if (TargetOpenRules.btSwitchNow(el, commBt)) {
                                btParked = false; btPendingNs = 0L
                                runCatching {
                                    val bt = pickMic(false)
                                    if (bt != null && bt.type in BT_IN_TYPES) {
                                        curMicId = bt.id; curMicBt = true
                                        slog('I', "On-demand: call link ${if (commBt) "ready" else "wait timed out"} (after mic open ${el}ms), recording switched to Bluetooth mic ${bt.productName} ${r.setPreferredDevice(bt)}")
                                        Thread({ runCatching { Thread.sleep(600) }; logRoute(r, "Bluetooth headset: ") }, "bt-route").apply { isDaemon = true; start() }
                                    } else slog('W', "On-demand: reopened the call link but found no Bluetooth headset mic, continuing with ${bt?.type}/${bt?.productName}")
                                }
                            }
                        }
                    } else if (btParked || btPendingNs != 0L) {
                        // Toggle off / input channel changed / already fell back: clear the on-demand state and hand over to the per-1 s re-selection below
                        btParked = false; btPendingNs = 0L; btIdleSince = 0L
                    }
                    // Mid-session headset plugging: re-select by the "input microphone" setting every 1 s and change the recording's preferred device when it changes (no recording rebuild)
                    if (++micChk >= 5) {
                        micChk = 0
                        runCatching {
                            val want = pickMic(false)
                            val id = want?.id ?: -1
                            if (id != curMicId && want != null) {
                                val wasBt = btCommSet || btScoStarted
                                val isBt = want.type in BT_IN_TYPES
                                // phone15: Bluetooth headset disconnected → fall back to auto and hint; reconnected → reopen the call link and switch back to Bluetooth
                                if (wasBt && !isBt) {
                                    if (tuneMic == 3 && !btFellBack) {
                                        btRestore("Bluetooth headset disconnected")
                                        micHint = "Bluetooth headset disconnected; input fell back to auto"
                                        slog('W', "Bluetooth headset disconnected → input falling back to auto (${want.type}/${want.productName})")
                                    } else btRestore("Input channel changed to ${listOf("Auto", "body mic", "headset mic").getOrElse(tuneMic) { "?" }}")
                                }
                                if (isBt) { btEnable(); if (micHint.startsWith("Bluetooth headset disconnected")) micHint = "" }
                                curMicId = id; curMicBt = isBt
                                slog('I', "Input device changed → ${want.type}/${want.productName} ${r.setPreferredDevice(want)}")
                                if (isBt) Thread({ runCatching { Thread.sleep(600) }; logRoute(r, "Bluetooth headset: ") }, "bt-route").apply { isDaemon = true; start() }
                            }
                        }
                    }
                    val nowW = System.nanoTime()
                    // 2.1.1-alpha.6: unreadable ≠ unwritable. While an injection write (or injection-track rebuild) is stuck, the main loop never read the mic at all,
                    // so stopping the recording here is useless (alpha.4 after entering a game writeMax=38897ms, the watchdog false-reported 64 times): log once only, do not stop/rebuild the recording
                    val wb = outBusySinceNs
                    if (wb != 0L && nowW - wb > 500_000_000L && rc == 0) {
                        lastReadNs = nowW   // round7 N11: target not recording and injection not taken is normal idle: do not report stuck, do not stop the recording
                    } else if (wb != 0L && nowW - wb > 500_000_000L) {
                        if (!wdWriteLogged) {
                            wdWriteLogged = true
                            slog('W', "Watchdog: injection write stuck for ${(nowW - wb) / 1_000_000}ms (not a mic problem; not stopping/rebuilding recording)${audioSnapshot()}")
                        }
                        lastReadNs = nowW
                    } else if (nowW - lastReadNs > 600_000_000L) {
                        wdWriteLogged = false
                        micHint = "No microphone data, rebuilding the recorder"
                        slog('W', "No mic data for 0.6 s, stopping the current recording to rebuild")
                        lastReadNs = System.nanoTime()
                        runCatching { r.stop() }
                    } else if (wb == 0L) wdWriteLogged = false
                }
            }, "micmask-mic-watchdog").apply { isDaemon = true; start() }
            var rebuildWindow = System.currentTimeMillis()
            var swRebuilds = 0
            /**
             * Rebuild recording: microphone-failure cases (read errors, digital silence, etc.) at most 9 times per minute; voice change ends only past that.
             * round8 P1-b: source-switch rebuilds with [count]=false (target silenced → switch plan, channel leak → switch source, local pure silence → switch source, etc.) do not count toward this cap,
             * with a separate 1-minute / 30-times safeguard against source-switch logic itself running away
             */
            fun rebuildRec(why: String, count: Boolean = true): Boolean {
                val now = System.currentTimeMillis()
                if (now - rebuildWindow > 60_000L) { rebuildWindow = now; recRebuilds = 0; swRebuilds = 0 }
                if (count) { if (++recRebuilds > 9) { lastError = "The microphone failed repeatedly ($why); stopped"; return false } }
                else if (++swRebuilds > 30) { lastError = "The recording method was switched repeatedly ($why); stopped"; return false }
                slog('W', "Rebuilding recording ($why)" + if (count) "attempt $recRebuilds times" else " (source switch, not counted toward the failure cap; source switches this minute: attempt $swRebuilds times)")
                // alpha.18: during a rebuild (stop old recording + 150 ms + open new recording, about 200–400 ms) the main loop does not write the injection track and the target side sees a stream break / timestamp jump.
                // Start a bridge thread that keeps writing at a 10 ms cadence: in AI external mode take already-changed audio from the output buffer first, and top up with ±2 LSB dither when unavailable (never write pure 0; WeChat judges that a recording anomaly)
                val bridgeStop = java.util.concurrent.atomic.AtomicBoolean(false)
                val bridgeN = java.util.concurrent.atomic.AtomicInteger(0); val bridgeVoiced = java.util.concurrent.atomic.AtomicInteger(0)
                val bridge = if (rec == null || !running) null else Thread({
                    val n = SR / 100
                    val mono = ShortArray(n); val bytes = ByteArray(n * FRAME_BYTES); val rr = java.util.Random()
                    var next = System.nanoTime()
                    while (!bridgeStop.get() && running) {
                        val k = if (liveExternal) outRing.read(mono, 0, n) else 0
                        if (k > 0) bridgeVoiced.addAndGet(k)
                        for (i in k until n) mono[i] = (rr.nextInt(5) - 2).toShort()
                        for (i in 0 until n) {
                            val v = mono[i].toInt(); val o = i * FRAME_BYTES
                            val lo = (v and 0xff).toByte(); val hi = ((v shr 8) and 0xff).toByte()
                            bytes[o] = lo; bytes[o + 1] = hi; bytes[o + 2] = lo; bytes[o + 3] = hi
                        }
                        if (!writeOutLive(bytes, mono)) break
                        bridgeN.incrementAndGet()
                        next += 10_000_000L
                        val d = next - System.nanoTime()
                        if (d > 0) java.util.concurrent.locks.LockSupport.parkNanos(d) else if (d < -100_000_000L) next = System.nanoTime()
                    }
                }, "micmask-rec-bridge").apply { isDaemon = true; start() }
                val tb0 = System.nanoTime()
                try {
                    curRec = null
                    runCatching { rec?.stop() }; runCatching { rec?.release() }
                    rec = null
                    runCatching { Thread.sleep(150) }
                    if (!running) return false
                    rec = openRec() ?: return false
                    curRec = rec
                } finally {
                    bridgeStop.set(true); runCatching { bridge?.join(1000) }; if (bridge?.isAlive == true) slog('W', "Rebuilding recording: bridge write did not exit within 1 s (injection write stuck?)")
                    if (bridge != null) slog('I', "During recording rebuild, bridge wrote ${bridgeN.get() * 10}ms (of which voice-changed ${bridgeVoiced.get() * 1000 / SR}ms, rest dither-filled), rebuild took ${(System.nanoTime() - tb0) / 1_000_000}ms")
                }
                lastReadNs = System.nanoTime()
                lastRecRebuildNs = System.nanoTime()
                return true
            }
            var zeroFrames = 0
            // round11 P0: Bluetooth headset mic all-zero verdict (0 = observing, 1 = already rebuilt once, 2 = done: voiced / already fell back)
            var btStage = 0; var btWin = 0; var btNz = 0; var btPrevSrc = -1
            // alpha.6: the recorded audio stays flat digital silence (vivo V2148A 2.0.0: shell recording source 7 held at -87 dB continuously for over ten minutes, unchanged by speech) → switch recording sources in turn.
            // Criterion: continuous 10 s with maximum level < -84 dB and fluctuation ≤ 1.5 dB; real noise floors fluctuate (Xiaomi source 7 at silence bounces -80~-85)
            // Pure 0 (-120 dB) does not count: call noise suppression outputs all-zero when nobody speaks (2410DPN6CC), which is governed by the system-silenced detection
            var stuckSec = 0; var stuckMax = -200f; var stuckMin = 0f; val stuckTried = LinkedHashSet<Int>(); var stuckOrig = -1; var stuckGaveUp = false
            var stuckT = System.nanoTime()
            var lastTgtSil: Boolean? = null
            // System-silenced detection (checked in both AI and normal modes): silenced continuously for 2 s and the current source is not the raw mic → rebuild once with the raw mic
            var silChkT = System.nanoTime(); var silSec = 0
            var diagSec = 0
            var callSec = 0; var callCycled = false; var callOffSec = 0; var lastMode = -99
            // 0 DEFAULT、1 MIC、5 CAMCORDER、6 VOICE_RECOGNITION、9 UNPROCESSED、10 VOICE_PERFORMANCE
            val silOrder = intArrayOf(1, 6, 5, 9, 10, 0); var silTry = 0; val silTried = LinkedHashSet<Int>(); var silGood = true
            // ---- alpha.18: when the target is silenced by the system, switch sources by plan (replacing "switch to accessibility source 6, fall back to source 7 when the level is low")
            // vivo V2329A measured (rec-silent2 / douyin-silent): with local source 7 the system Recorder (src 1) is silenced as soon as it starts recording; after switching to source 6 + accessibility the target is still silenced within 4 s,
            // and source 6 block levels are only -59~-64 dB (source 7 is -34~-37 dB), skipped wholesale by the AI silence threshold (-60 dB); the old logic then "fell back to source 7" and the target stayed silenced.
            // Now: try the plan table one by one, watching 3 s per plan for "whether the target is unsilenced", compensating low levels with auto-gain instead of falling back for low level; if local recording catches pure silence / gets silenced, move to the next plan immediately;
            // only when all plans fail, fall back to the original recording source and hint. A successful plan is persisted and used directly the next time the target opens its mic on a non-call source (prevention, saving the 2 s of silence)
            val tsPlans = arrayOf(intArrayOf(1, 1), intArrayOf(6, 1), intArrayOf(9, 1), intArrayOf(1, 0))
            val tsNames = arrayOf("raw mic + accessibility registration", "accessibility recording (speech recognition source)", "unprocessed mic + accessibility registration", "raw mic")
            // UI hint strings verbatim (for i18n_check, see the MicInjector status line)
            val tsHints = arrayOf("Target app was muted by the system; switched to: raw mic + accessibility registration", "Target app was muted by the system; switched to: accessibility recording",
                "Target app was muted by the system; switched to: unprocessed mic + accessibility registration", "Target app was muted by the system; switched to: raw mic")
            var tsPlan = -1; var tsChk = -1; val tsTried = LinkedHashSet<Int>(); var tsGaveUp = false
            // round8 P0-b (vivo): "all ineffective" is recorded per app (uid), re-judged on stop / app switch; non-vivo still uses tsGaveUp for the whole voice-change session
            val tsGaveUpUids = HashSet<Int>(); var tgIdleSec = 0
            // round8 (vivo, non-call): a silenced target first follows the 2.1.0 approach (accessibility uid + source 6, falling back when the 3 s level drops more than 15 dB from before),
            // and only after that step fails does it enter the alpha.18 source-switch plan table. legacyOn = in the 2.1.0 judgment window; legacyDone = already gone through this round
            var legacyOn = false; var legacyDone = false; var legacyPrev = -1
            // vivo plan order: try only sources different from the target's usual src 1 (9, 6). round9 (alpha.21) removed the two src 1 plans:
            // src 1 shares an input with the Recorder / Douyin, and the alpha.20 Recorder plan table left the local side on source 1 → Douyin D1 leaked at the start and was moved to the real mic
            val tsOrder = if (vivoDev) intArrayOf(2, 1) else intArrayOf(0, 1, 2, 3)
            var tsRef = -32f; var tsOrig = -1; var tsOwnPk = -200f; var tsZero = 0; var tsIdle = 0
            var ownDeadSec = 0; var ownDeadSwitches = 0; var tsAppRec = false
            val tsFailOk = HashMap<String, Int>()
            val tsLearnFile = java.io.File(MODEL_DIR, "tgt_silence_plan.txt")
            var tsLearned = runCatching { tsLearnFile.readText().trim().substringBefore(' ').toInt() }.getOrDefault(-1).takeIf { it in tsPlans.indices } ?: -1
            agc.stop()
            fun tsKeep(on: Boolean) {
                a11yThread?.interrupt(); a11yThread = null
                if (!on) return
                // The accessibility list gets overwritten by the system: re-register every 1 s; while the target is still silenced, redo the arbitration recalculation once (≤ once per 2 s)
                a11yThread = Thread({ try { while (true) { Thread.sleep(1000); a11yBoost(true, quiet = true); if (targetSilenced()) a11yKick(liveSource) } } catch (_: InterruptedException) {} }, "a11y-keep").apply { isDaemon = true; start() }
            }
            /** Switch to plan idx: 1 = rebuilt, 0 = plan unavailable (no switch), -1 = rebuild failed (end voice change) */
            fun tsSwitch(idx: Int, why: String): Int {
                val pl = tsPlans[idx]; val old = liveSource
                tsTried += idx
                if (pl[1] == 1) { if (!a11yBoost(true)) { slog('W', "Source switch [$why]: plan \"${tsNames[idx]}\" failed to register accessibility uid, skipping"); return 0 } }
                else if (a11yOn) a11yBoost(false)
                tsKeep(pl[1] == 1)
                if (tsOrig < 0) { tsOrig = if (legacyPrev >= 0) legacyPrev else old; a11yPrevSrc = tsOrig; tsRef = lvlHist.maxOrNull()?.takeIf { it > -60f } ?: -32f }
                legacyOn = false
                slog('W', "Source switch [$why]: plan \"${tsNames[idx]}\" recording source $old → ${pl[0]}, accessibility=${pl[1] == 1}, pre-switch speech peak ${"%.0f".format(tsRef)}dB; ${swCtx(rec)}")
                liveSource = pl[0]; tsPlan = idx; tsChk = 0; tsOwnPk = -200f; tsZero = 0; tsIdle = 0
                a11yKicks = 0; a11yKickLastNs = System.nanoTime() - 1_000_000_000L
                val g0 = if (pl[0] == android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION || (vivoDev && pl[0] == android.media.MediaRecorder.AudioSource.UNPROCESSED)) 20f else 6f
                agc.start(if (vivoDev && pl[0] != android.media.MediaRecorder.AudioSource.MIC) maxOf(tsRef, AGC_MIN_TARGET_DB) else tsRef, g0)
                slog('I', "Auto gain: on, target speech peak ${"%.0f".format(agc.targetDb)}dB, initial +${"%.0f".format(minOf(g0, agc.maxGainDb))}dB (upper bound +${"%.0f".format(agc.maxGainDb)} dB${if (agc.maxGainDb < EchoPolicy.AGC_MAX_DEFAULT_DB) ", loudspeaker limit" else ""}, noise gate = noise floor + 10 dB and > -80 dB, at most +6 dB outside the gate)")
                micHint = tsHints[idx]
                return if (rebuildRec("target muted, switch plan", count = false)) 1 else -1
            }
            /** round9 D1 (vivo): target stopped recording and the plan cannot be judged → fall back to the original recording source (round10: only avoidSrc() when the original was source 7 and a conflict is confirmed), withdraw accessibility registration. 1 = rebuilt, 0 = no switch needed, -1 = rebuild failed */
            fun tsRevert(what: String): Int {
                tsKeep(false); if (a11yOn) a11yBoost(false)
                val orig = if (tsOrig >= 0) tsOrig else if (legacyPrev >= 0) legacyPrev else if (a11yPrevSrc >= 0) a11yPrevSrc else liveSource
                // round10 (source-7 rule agreed with the user): when judgment is impossible, no longer always avoid source 7; avoid it only when local source 7 is confirmed to conflict with the target (shared input / preempted and silenced), preserving system echo cancellation for WeChat / QQ calls
                val back = if (orig == android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION && voip7Conflict()) avoidSrc() else orig
                slog('I', "Source switch: target app stopped recording, $what cannot be judged, falling back to the original recording source: $liveSource → $back (original recording source $orig${if (back != orig) ", confirmed source 7 conflicts with the target, switching to a source that avoids source 7" else if (orig == 7) ", no confirmed conflict between source 7 and the target, keeping source 7" else ""}), accessibility registration withdrawn; ${swCtx(rec)}")
                tsPlan = -1; a11yPrevSrc = -1; legacyPrev = -1; tsOrig = -1
                if (micHint.startsWith("Target app was muted by the system; switched to")) micHint = ""
                if (back == 9 || back == 6) { if (back != liveSource || !agc.enabled) agcFor(back, tsRef) } else agc.stop()
                if (back == liveSource) return 0
                liveSource = back
                return if (rebuildRec("plan cannot be judged, falling back to the original recording source", count = false)) 1 else -1
            }
            /**
             * round16 P1-c: when the target is silenced and all source switches are ineffective / known unsolvable, stop the local mic for 1 s for one diagnostic: whether the target becomes unsilenced while the local side is not recording
             * (distinguishing "local recording causes the peer to be silenced by the system (concurrent-recording arbitration)" from "unrelated to local recording"). Once per target app per voice-change session;
             * not during carrier / network calls; the target gets no audio anyway at that moment, and during the mic stop injection keeps writing at the 10 ms cadence (what is left in the changed buffer + dither), with no stream break.
             */
            fun micOffDiag(why: String) {
                val r0 = rec ?: return
                val mode = runCatching { am?.mode ?: -9 }.getOrDefault(-9)
                if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION) { slog('I', "Mic-stop diagnosis [P1-c]: skipped (audio mode $mode, in call)"); return }
                val su = silencedTargetUids().filter { it !in p1cDone }
                if (su.isEmpty()) return
                p1cDone += su
                val pk = su.joinToString(",") { "${pkgOfUid(it)}(uid $it)" }
                val bStop = java.util.concurrent.atomic.AtomicBoolean(false)
                val br = Thread({
                    val n = SR / 100
                    val mono = ShortArray(n); val bytes = ByteArray(n * FRAME_BYTES); val rr = java.util.Random()
                    var next = System.nanoTime()
                    while (!bStop.get() && running) {
                        val k = if (liveExternal) outRing.read(mono, 0, n) else 0
                        for (i in k until n) mono[i] = (rr.nextInt(5) - 2).toShort()
                        for (i in 0 until n) {
                            val v = mono[i].toInt(); val o = i * FRAME_BYTES
                            val lo = (v and 0xff).toByte(); val hi = ((v shr 8) and 0xff).toByte()
                            bytes[o] = lo; bytes[o + 1] = hi; bytes[o + 2] = lo; bytes[o + 3] = hi
                        }
                        if (!writeOutLive(bytes, mono)) break
                        next += 10_000_000L
                        val d = next - System.nanoTime()
                        if (d > 0) java.util.concurrent.locks.LockSupport.parkNanos(d) else if (d < -100_000_000L) next = System.nanoTime()
                    }
                }, "micmask-p1c-bridge").apply { isDaemon = true; start() }
                val t0 = System.nanoTime()
                var freedMs = -1L; var stillRec = true
                curRec = null   // The watchdog does not treat a mic stop as "microphone unreadable"
                val stopped = runCatching { r0.stop() }.isSuccess
                try {
                    while (running && System.nanoTime() - t0 < 1_000_000_000L) {
                        runCatching { Thread.sleep(100) }
                        val nowSil = silencedTargetUids()
                        stillRec = recordingTargetUids().any { it in su }
                        if (su.none { it in nowSil }) { if (freedMs < 0) freedMs = (System.nanoTime() - t0) / 1_000_000 } else freedMs = -1L
                    }
                } finally {
                    val restarted = runCatching { r0.startRecording(); r0.recordingState == android.media.AudioRecord.RECORDSTATE_RECORDING }.getOrDefault(false)
                    bStop.set(true); runCatching { br.join(500) }
                    lastReadNs = System.nanoTime(); if (rec === r0) curRec = r0
                    val verdict = when {
                        !stopped -> "Mic stop failed; inconclusive"
                        !stillRec -> "The target stopped recording during the diagnosis; inconclusive"
                        freedMs >= 0 -> "Target unmuted ${freedMs} ms after the local mic stopped → verdict: the local recording caused the target to be muted by the system (concurrent-recording arbitration); for such apps use Link (PC sends, phone only receives) or in-process feed"
                        else -> "Target still muted 1 s after the local mic stopped → verdict: unrelated to the local recording (the system / vendor recording policy for this app, a privacy toggle, or another app holding the mic)"
                    }
                    slog('W', "Mic-stop diagnosis [P1-c] ($why): target $pk, recording source $liveSource; $verdict; local recording restored=${if (restarted) "succeeded" else "failed, rebuilding"}; ${recDetail()}")
                    if (!restarted) rebuildRec("Failed to restore the local recording after the mic-stop diagnosis", count = false)
                }
            }
            fun tsGiveUp(why: String): Int {
                tsChk = -1
                micOffDiag(why)
                if (vivoDev) {
                    val su = silencedTargetUids()
                    tsGaveUpUids += su; tsGaveUpUids += recordingTargetUids()
                    // round9: apps still silenced when "all ineffective" are persisted by package name + system version; skip the 2.1.0 approach and the plan table directly next time they are silenced
                    tsFailSave(su.map { pkgOfUid(it) }, why)
                } else tsGaveUp = true
                tsKeep(false); if (a11yOn) a11yBoost(false)
                agc.stop()
                var back = if (tsOrig >= 0) tsOrig else liveSource
                // round8 P0-b (vivo): when local source 7 is known to share an input with the target (measured this session or voip_share.txt), do not fall back to source 7; use a source that avoids source 7 instead
                if (vivoDev && back == android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION && (avoidVoip || voipShareKnown())) {
                    back = avoidSrc()
                    slog('I', "Source switch [all ineffective]: this device's source 7 is known to share an input with the target, not falling back to source 7, using recording source $back")
                    agcFor(back, tsRef)
                }
                slog('W', "Source switch [all ineffective]: $why; plans already tried ${tsTried.joinToString(", ") { tsNames[it] }} none lifted the target mute, falling back to recording source $back, ${if (vivoDev) "these apps (uid ${tsGaveUpUids.joinToString(",")}) will no longer auto-switch before they stop recording or the app changes" else "will no longer auto-switch this time"}; ${swCtx(rec)}")
                micHint = "Target app is still muted by the system: none of the recording methods tried could lift it"
                tsPlan = -1; a11yPrevSrc = -1; legacyPrev = -1
                if (back == liveSource) return 0
                liveSource = back
                return if (rebuildRec("all source switches ineffective, falling back to the original recording source", count = false)) 1 else -1
            }
            fun tsNextPlan(why: String): Int {
                for (i in tsOrder) {
                    if (i in tsTried) continue
                    val pl = tsPlans[i]
                    if (pl[0] == liveSource && (pl[1] == 1) == a11yOn) { tsTried += i; continue }
                    val r = tsSwitch(i, why); if (r != 0) return r
                }
                return tsGiveUp(why)
            }
            fun silWho(): String = runCatching {
                am?.activeRecordingConfigurations?.filter { it.clientAudioSessionId != (rec?.audioSessionId ?: -1) }
                    ?.joinToString(" ") { "src=${it.clientAudioSource}" + (runCatching { " uid=" + it.javaClass.getMethod("getClientUid").invoke(it) }.getOrDefault("")) }
            }.getOrNull().orEmpty().ifEmpty { "Unknown app" }
            val shifter = PitchShifter(SR)
            val hop = SR / 100            // 10 ms
            val inBuf = ShortArray(hop)
            // Software AEC: processed results go into aecBuf; detection logic (all-zero / digital silence / silenced / levels) keeps using raw inBuf
            val aecBuf = ShortArray(hop); val aecRef = ShortArray(hop); val aecTmp = ShortArray(hop)
            var aecWhy: String? = "Off"; var aecStatT = System.nanoTime(); var aecRunT = 0L
            aecMonDrop = 0L; aecMonPartial = 0; aecMonUnderBase = -1
            aecAlign.clearCounters(); monQ.clearStats(); aecDuck.reset(); aecDuck.clearStats(); aecPre.reset(); aecPre.clearCounters(); aecPreSeq = -1
            aecAlignSum = 0L; aecAlignN = 0; aecAlignMin = Long.MAX_VALUE; aecAlignMax = 0L
            aecTsFrames = 0; aecHeadFrames = 0; aecCapTsFrames = 0; aecCapEstFrames = 0
            aecTsLatSum = 0L; aecTsLatN = 0; aecTsLatMin = Long.MAX_VALUE; aecTsLatMax = 0L; aecTsDiffSum = 0L
            var duckChkT = 0L
            // Recording time (for AEC reference alignment): prefer AudioRecord.getTimestamp, estimate with CaptureClock by read time when unavailable
            val capClock = com.taocrypt.micmask.CaptureClock()
            val recTs = android.media.AudioTimestamp()
            var recTsOwner: android.media.AudioRecord? = null
            var recRead = 0L; var recTsFrame = -1L; var recTsNs = 0L; var recTsPoll = 0
            val outBytes = ByteArray(hop * FRAME_BYTES)
            val rnd = java.util.Random()
            val ext = ShortArray(hop)
            // De-clicking (2.1.1-alpha.10): on a stream break, ramp linearly to 0 over 5 ms from the last sample (previously a hard cut to 0, a click); cosine fade-in for the first 10 ms when playback restarts
            val declickN = SR / 200
            val rampIn = FloatArray(hop) { i -> (0.5 - 0.5 * Math.cos(Math.PI * (i + 0.5) / hop)).toFloat() }
            var lastExt = 0f; var fadeInNext = false
            // After the target opens its mic and old backlog is trimmed, smoothly bridge the first 5 ms of the next frame from the previous sample (the two segments around the trim point are discontinuous)
            var joinNext = false
            // 2.1.4-alpha.2 A2: when the near 1 s before mic-open is all silent output, mic-open trimming uses aggressive criteria (floor pulled to half the pre-buffer, ≥150 ms);
            // a stream break within 2 s after aggressive trimming → revert to the original criteria for this voice-change session (weak-device protection)
            var openAggrNs = 0L; var openAggrOff = false
            val tapBuf = ShortArray(hop)
            var statT = System.nanoTime(); var rdMax = 0L; var wrMax = 0L; var obMin = Int.MAX_VALUE; var obMax = 0
            var lastUnder = 0L; var lastRec = -1; var liveDrop0 = liveDropSamples
            // Output backlog trimming (alpha.9): minimum output buffer within the current 1 s window / the previous complete window (-1 = no complete window yet)
            var trimWinMin = Int.MAX_VALUE; var trimLastMin = -1; var trimWinT = System.nanoTime()
            var trimZeroLogNs = 0L; var lastQuietTrim = false
            var slowTrimNs = 0L   // after-alpha.4: slow pre-buffer shrink-back through silent segments, at most once per 3 s
            /** after-211: trim pure 0 first; if that cannot move, trim noise-floor segments with 10 ms-frame peaks ≤ -40 dBFS (AI silent blocks are often noise floor, not pure 0) */
            fun trimQuietHead(keep: Int, maxDrop: Int): Int {
                lastQuietTrim = false
                val z = outRing.trimSilentPrefix(keep, maxDrop, hop)
                if (z > 0) return z
                val q = outRing.trimQuietPrefix(keep, maxDrop, hop, QUIET_TRIM_PEAK)
                lastQuietTrim = q > 0
                return q
            }
            val rvcPlayout = RvcPlayout()
            val rvcValley = RvcQueueValley()
            var traceFirstRvcRead = CpuPin.qualcomm && liveRvcHere && !linkRx
            var outTargetLogged = -1   // 2.1.4-alpha.1: last recorded playback target of RVC_OUT_TARGET (sampled)
            var primed = false
            // External mode buffers enough before starting playback: the App pushes one whole block every 300 ms, so the buffer must exceed one block or every block interval breaks
            var prime = SR * livePrimeMs / 1000
            slog('I', "LIVE external mode=${liveExternal} pre-buffer=${livePrimeMs}ms")
            /** Monotonic-clock cadence: the time the next frame (10 ms) should be processed; 0 = not started */
            var clkNext = 0L
            val hopNs = 10_000_000L
            // ---- round7 N6: link-receive measurement + continuous catch-up + stream-break comfort noise
            val rxRate = RxRateTracker(outRing, SR)
            var rxEverPrimed = false
            var rxResync = 0; var rxResyncSec = 0; var rxSkipNs = 0L          // Monotonic-clock "re-start" count / skipped duration (receive-only)
            var rxMinT = System.nanoTime(); var rxMinFrames = 0L; var rxMinDrop0 = liveDropSamples; var rxMinUnder0 = underruns
            var rxMinResync = 0; var rxMinSkipNs = 0L; var rxMinTrimS = 0L; var rxTrimS = 0L
            var cnFloorDb = -60f; var cnLp = 0f; var cnSamples = 0L; var cnRun = 0
            val cnRnd = java.util.Random(11)
            /** round7 N13: per-second stats (shared by AI / normal / link modes): live/s, target recording-count changes, supply state */
            fun secStat(now: Long) {
                val rc = recCount()
                val rs = if (liveExternal && linkRx) rxRate.takeStats() else null
                slog('M', (if (liveExternal) "live/s" else "live/s(normal)") + " mic=${"%.0f".format(liveLevelDb)}dB readMax=${rdMax / 1_000_000}ms writeMax=${wrMax / 1_000_000}ms " +
                    (if (liveExternal) "outBuf=${obMin * 1000 / SR}~${obMax * 1000 / SR}ms underruns+${underruns - lastUnder} micBacklog=${micRing.size() * 1000 / SR}ms " else "halfSemis=$liveSemis ") +
                    "targetRecording=$rc" + (if (rec == null) " localMic=off (receive-only)" else "") +
                    // alpha.18: mic= is a snapshot of this instant's 10 ms (source 7 between-word denoising is often -120), micPk= is the previous full second's raw peak; src= the local recording source; gain= auto-gain (present only when on)
                    (if (rec != null) " micPk=${lvlHist.lastOrNull()?.let { "%.0f".format(it) } ?: "?"}dB src=$liveSource" + (if (agc.enabled) " gain=+${"%.0f".format(agc.gainNowDb())}dB" else "") else "") +
                    // round7 N6: link receive catch-up=speed this second on average (1.000 = no speed change, >1 = chasing backlog), restarts+N = monotonic-clock restarts this second
                    (if (rs != null) " catch-up=${"%.3f".format(rs.first)} start+$rxResyncSec" else "") +
                    (if (liveDropSamples != liveDrop0) " unwritable=${(liveDropSamples - liveDrop0) * 1000 / SR}ms" else ""))
                rxResyncSec = 0; liveDrop0 = liveDropSamples
                if (rc != lastRec) { slog('I', "Target recording count $lastRec → $rc ${recDetail()}"); lastRec = rc }
                echoTick(rec != null, rc)
                if (shmActive) shmReport(rc)
                if (liveRvcHere && !linkRx) {
                    val mic = micRing.stats()
                    val out = outRing.stats()
                    slog('M', "RVC_QUEUE mark=window session=$armGen gen=$engGen engineBuild=${BuildConfig.VERSION_CODE} " +
                        "micQueuedSamples=${mic.queued} outQueuedSamples=${out.queued} micOverwriteSamples=${mic.overwritten} " +
                        "micTrimSamples=${mic.trimmed} outOverwriteSamples=${out.overwritten} outTrimSamples=${out.trimmed} " +
                        "pendingAudioSamples=${pendingAtMixer(mic, out)} underruns=$underruns")
                }
                statT = now; rdMax = 0; wrMax = 0; obMin = Int.MAX_VALUE; obMax = 0; lastUnder = underruns
            }
            while (running) {
                // ---- link: toggle the local mic by "receive-only / bidirectional" (send tap = real mic is opened by the App only after TX_LIVE_START, so follow it inside the loop)
                if (liveExternal && linkRx) {
                    val rxOnly = linkRxOnly()
                    if (rxOnly && rec != null) {
                        // Mic-off debounce 300 ms: when the App stops sending, close the tap first and then change the tap source, so the intermediate state does not toggle recording back and forth
                        val nowS = System.nanoTime()
                        if (noMicSince == 0L) noMicSince = nowS
                        else if (nowS - noMicSince >= 300_000_000L) { stopMic("Receive-only (the send tap is off)"); noMicSince = 0L; clkNext = 0L; biWarned = false; biSilSec = 0 }
                    } else noMicSince = 0L
                    if (!rxOnly && rec == null) {
                        slog('W', "Link: bidirectional (receive injection + send tap=real mic), local mic on; the system may mute the target app due to concurrent-recording arbitration, keeping the accessibility fallback (enabling MicMask accessibility helps)")
                        if (!startMic()) return
                    }
                }
                // ---- alpha.18: watchdog finds local recording leaking into the injection channel (or preventive) → rebuild only the local recording and switch away from source 7, without re-registering the injection policy
                val olr = ownLoopReq
                if (olr != 0) {
                    ownLoopReq = 0
                    if (rec != null && liveSource == android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION) {
                        avoidVoip = true
                        if (olr == 1) learnVoipShare("Measured: when both this device and the target use source 7, the local recording is routed to device 25")
                        slog('W', "Source switch [${if (olr == 1) "leaked into the injection channel" else "preventing channel leak"}]: " +
                            (if (olr == 1) "local recording (source 7) was routed into the injection channel (recording its own output)" else "the target opens the mic on source 7 and this device knows both source-7 streams share an input") +
                            ", rebuilding only the local recording: recording source 7 → ${avoidSrc()} (body mic pinned), injection policy not re-registered (attempt $ownLoopTries); ${swCtx(rec)}")
                        val a = avoidSrc()
                        micHint = if (a == 1) "This phone's recording was routed into the injection channel; switched to the raw mic" else "This phone's recording was routed into the injection channel; switched recording method"
                        liveSource = a
                        if (a != 1 && !agc.enabled) agcFor(a, lvlHist.maxOrNull()?.takeIf { it > -60f } ?: -32f)
                        if (vivoDev) { ownOnlyTgDev = tgDevs(); ownOnlyLogged = false }
                        if (!rebuildRec("local recording leaked into the injection channel", count = false)) return
                        if (vivoDev) { ownOnlyNs = System.nanoTime(); shareRetakeNs = ownOnlyNs }
                        continue
                    }
                    if (rec != null && olr == 3) {
                        micShareTried += liveSource
                        val next = intArrayOf(android.media.MediaRecorder.AudioSource.UNPROCESSED, android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION)
                            .firstOrNull { it != liveSource && it !in micShareTried && !(it == android.media.MediaRecorder.AudioSource.UNPROCESSED && Build.VERSION.SDK_INT < 24) }
                        if (next != null) {
                            slog('W', "Source switch [leaked into injection channel]: local recording (source $liveSource${if (recCompat) ", compat recording" else ""}) was routed into the injection channel (shares an input with the target, recording its own output), " +
                                "Rebuilding only the local recording: recording source $liveSource → $next (body mic pinned), injection policy not re-registered (attempt $ownLoopTries); ${swCtx(rec)}")
                            micHint = "This phone's recording was routed into the injection channel; switched recording method"
                            liveSource = next
                            if (vivoDev) { ownOnlyTgDev = tgDevs(); ownOnlyLogged = false; if (!agc.enabled) agcFor(next, lvlHist.maxOrNull()?.takeIf { it > -60f } ?: -32f) }
                            if (!rebuildRec("local recording leaked into the injection channel (non-call source)", count = false)) return
                            if (vivoDev) ownOnlyNs = System.nanoTime()
                            continue
                        }
                        micShareGaveUp = true
                        slog('W', "Source switch [leaked into injection channel]: tried recording sources ${micShareTried.joinToString(",")} and still leaked, re-registering the injection policy instead; ${swCtx(rec)}")
                    }
                }
                var got = 0
                val tr0 = System.nanoTime()
                var zeroReads = 0
                if (rec == null) {
                    // Local mic off: with no mic reads as cadence, advance one 10 ms frame at a time on the monotonic clock; when lagging more than 100 ms (frozen by the system / a write stuck), restart the clock instead of bursting to catch up
                    java.util.Arrays.fill(inBuf, 0.toShort())
                    val nowC = System.nanoTime()
                    if (clkNext == 0L || nowC - clkNext > 100_000_000L) {
                        if (clkNext != 0L) { rxResync++; rxResyncSec++; rxSkipNs += nowC - clkNext }
                        clkNext = nowC
                    }
                    else if (clkNext > nowC) java.util.concurrent.locks.LockSupport.parkNanos(clkNext - nowC)
                    clkNext += hopNs
                    got = hop
                    lastReadNs = System.nanoTime()
                } else clkNext = 0L
                while (got < hop && running) {
                    val rr = rec ?: break
                    val r = rr.read(inBuf, got, hop - got)
                    if (r < 0 || (r == 0 && ++zeroReads > 3)) {
                        if (!rebuildRec("read=$r")) return
                        got = 0; zeroReads = 0; continue
                    }
                    if (r > 0) { got += r; lastReadNs = System.nanoTime() }
                }
                if (!running) break
                // Recording time: this frame's (end-of-frame) recording time; restart counting when the recording object changes
                val nowRd = System.nanoTime()
                if (rec !== recTsOwner) { recTsOwner = rec; recRead = 0L; recTsFrame = -1L; recTsPoll = 0; capClock.reset() }
                recRead += hop
                val capEst = capClock.frame(nowRd)
                if (tuneAec != 0 && Build.VERSION.SDK_INT >= 24 && recTsPoll-- <= 0) {
                    recTsPoll = 4
                    val rr = rec
                    if (rr != null && runCatching { rr.getTimestamp(recTs, android.media.AudioTimestamp.TIMEBASE_MONOTONIC) }.getOrDefault(-1) == android.media.AudioRecord.SUCCESS) {
                        recTsFrame = recTs.framePosition; recTsNs = recTs.nanoTime
                    }
                }
                val capTs = if (recTsFrame >= 0) recTsNs + (recRead - recTsFrame) * 1_000_000_000L / SR else -1L
                // Sanity: frames already read cannot be later than now, nor earlier than 0.5 s ago (fall back to estimates on dropped frames / dead timestamps)
                val capOk = capTs > 0 && capTs <= nowRd + 2_000_000L && nowRd - capTs < 500_000_000L
                val capNs = if (capOk) capTs else capEst
                // A raw microphone never produces continuous pure digital 0: continuous all-zero for 3 s = silenced by the system or occupied by another recording.
                // Noise-suppression mode (VOICE_COMMUNICATION) outputs all-zero itself when nobody speaks, so do not hint on that basis (alpha101 hardware false alarm)
                var allZero = rec != null && liveSource != android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION
                if (allZero) for (i in 0 until hop) if (inBuf[i].toInt() != 0) { allZero = false; break }
                // round11 P0: "Bluetooth headset" selected and the current recording specifies the Bluetooth mic → handled by the Bluetooth verdict below, no generic pure-silence hint
                val btChk = rec != null && tuneMic == 3 && curMicBt && !btFellBack && btStage < 2
                if (btChk) {
                    var nz = false
                    for (i in 0 until hop) if (inBuf[i].toInt() != 0) { nz = true; break }
                    btWin++; if (nz) btNz++
                    // Judgment windows: non-call source 3 s (all-zero cannot come from denoising); call source 7 outputs all-zero when nobody speaks, so use 10 s and watch the non-zero ratio
                    val win = if (liveSource == android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION) 1000 else 300
                    if (btWin >= win) {
                        val dead = btNz * 100 <= btWin   // Non-zero blocks ≤ 1% (allowing occasional spikes) = all-zero
                        val nzPct = btNz * 100 / btWin
                        btWin = 0; btNz = 0
                        if (!dead) {
                            if (btStage == 1) { btStage = 2; slog('I', "Bluetooth headset mic: audio present after rebuild (recording source $liveSource, nonzero blocks $nzPct%)"); if (micHint.startsWith("Bluetooth headset mic is silent")) micHint = "" }
                            else if (liveSource == android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION) btStage = 2   // Once source 7 is confirmed voiced, never judge again (avoids false positives when nobody speaks)
                        } else if (micHint.startsWith("Mic muted by the system")) {
                            // System-silenced has separate handling and does not count as a Bluetooth-link problem
                        } else if (btStage == 0) {
                            btStage = 1; btPrevSrc = liveSource
                            slog('W', "Bluetooth headset mic: recording source $liveSource recorded all-zero for ${win / 100}s (inferred: the system did not establish a Bluetooth call link), reopening the communication device and rebuilding once with call recording source 7")
                            micHint = "Bluetooth headset mic is silent; rebuilding"
                            btRestore("Bluetooth mic all zeros; rebuilding")
                            liveSource = android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION
                            if (!rebuildRec("Bluetooth mic all zeros", count = false)) return
                            continue
                        } else {
                            btStage = 2; btFellBack = true
                            slog('W', "Bluetooth headset mic: after rebuild (recording source $liveSource) still ${win / 100}s all-zero → this session's voice-change input falls back to auto (body / wired headset mic)")
                            micHint = "Bluetooth headset mic is silent (the system didn't open the call link); switched to the phone mic"
                            btRestore("Bluetooth mic all zeros; fell back to auto")
                            if (btPrevSrc >= 0) liveSource = btPrevSrc
                            if (!rebuildRec("Bluetooth mic all zeros, fell back to auto", count = false)) return
                            continue
                        }
                    }
                } else { btWin = 0; btNz = 0 }
                if (allZero && btChk) zeroFrames = 0
                else if (allZero) { if (++zeroFrames == 300) { micHint = "Captured pure silence (the mic may be muted by the system or in use)"; slog('W', micHint) } }
                else { if (zeroFrames >= 300 || micHint.startsWith("No microphone data")) micHint = ""; zeroFrames = 0 }
                if (rec == null) { stuckT = System.nanoTime(); stuckSec = 0 }
                if (System.nanoTime() - stuckT >= 1_000_000_000L) {
                    stuckT = System.nanoTime()
                    val lv = liveLevelDb
                    if (lv < -84f) {
                        stuckMax = if (stuckSec == 0) lv else maxOf(stuckMax, lv); stuckMin = if (stuckSec == 0) lv else minOf(stuckMin, lv)
                        if (++stuckSec >= 10 && !stuckGaveUp && stuckMax - stuckMin <= 1.5f && stuckMin > -100f && a11yChkSec !in 0..3 && !micHint.startsWith("Mic muted by the system")) {
                            stuckSec = 0
                            if (stuckOrig < 0) stuckOrig = liveSource
                            stuckTried += liveSource
                            val next = intArrayOf(1, 6, 0).firstOrNull { it != liveSource && it !in stuckTried }
                            if (next != null) {
                                slog('W', "Recording source $liveSource was flat digital silence for 10 s in a row (${"%.0f".format(stuckMax)}dB), switching to recording source $next")
                                micHint = "The mic is only picking up silence; switching recording method"
                                liveSource = next
                                if (!rebuildRec("digital silence, switch source")) return
                                continue
                            } else {
                                slog('W', "Recording source ${stuckTried.joinToString(",")} all recorded only digital silence, falling back to recording source $stuckOrig, no more auto-switching")
                                micHint = "The mic is only picking up silence: check the system mic permission/privacy toggle, or change the recording method in Settings"
                                stuckGaveUp = true
                                if (liveSource != stuckOrig) { liveSource = stuckOrig; if (!rebuildRec("digital silence source switch failed")) return; continue }
                            }
                        }
                    } else {
                        if (stuckTried.isNotEmpty() && !stuckGaveUp && lv > -70f) { slog('I', "Recording source $liveSource has audio again (${"%.0f".format(lv)}dB); digital silence before: ${stuckTried.joinToString(",")}"); stuckTried.clear(); stuckOrig = -1; if (micHint.startsWith("The mic is only picking up silence")) micHint = "" }
                        stuckSec = 0
                    }
                }
                // 2.1.4-alpha.2 A1: the watchdog reports "target silenced immediately upon opening its mic" → run the per-second check this frame (only this once in advance; every 1 s as usual afterwards)
                if (silFastAgeMs >= 0 && rec == null) silFastAgeMs = -1L
                if (Build.VERSION.SDK_INT >= 29 && (System.nanoTime() - silChkT >= 1_000_000_000L || silFastAgeMs >= 0)) {
                    silChkT = System.nanoTime()
                    val fastAge = silFastAgeMs; silFastAgeMs = -1L
                    val secPk = agc.takeSecPeak()   // This second's raw (pre-gain) level peak, -200 = nothing read this second
                    val sil = runCatching {
                        val sid = rec?.audioSessionId ?: -1
                        am?.activeRecordingConfigurations?.firstOrNull { it.clientAudioSessionId == sid }?.isClientSilenced == true
                    }.getOrDefault(false)
                    // Diagnostics: every 10 s, record the inference process's cgroup, current big-core frequency, and highest temperature (record only, never change behavior)
                    // alpha.9: on a separate thread. On TB323FU the previous diagnostic (reading over a hundred thermal zones etc.) took 80~120 ms,
                    // and doing it on this thread stalls mic reads, after which catch-up reading eats about ~100 ms of output buffer at once (the 22:11:43 break #1 was diagnostics + backlog trimming stacked together)
                    if (++diagSec >= 10) { diagSec = 0; diagAsync() }
                    // 2.1.1-alpha.3: still no other app recording after entering call mode → withdraw injection and re-take over (once per call)
                    // QQ loudspeaker outgoing call: enters call mode while ringing, briefly leaves and re-enters call mode when answered, and the mic opens only 2–3 s after answering (TB323FU measured). Leaving call mode only zeroes the timer,
                    // and only continuous absence ≥ 3 s counts as the call ending (previously any departure reset "already done for this call", and the mode flicker at answering withdrew again)
                    val mode = runCatching { am?.mode ?: -9 }.getOrDefault(-9)
                    // round7 N8: carrier calls (MODE_IN_CALL=2) go over the baseband and AudioPolicy injection cannot take them over: no call takeover, no recording-source switch, hint only
                    val carrier = mode == android.media.AudioManager.MODE_IN_CALL
                    val inCall = mode == android.media.AudioManager.MODE_IN_COMMUNICATION
                    if (mode != lastMode) {
                        if (lastMode != -99) slog('I', "Audio mode $lastMode → $mode (${if (carrier) "carrier call" else if (inCall) "in call" else "not in call"})${recDetail()}")
                        if (carrier) { slog('W', "Carrier call (audio mode 2): goes over the baseband, voice changing cannot take over; no call takeover or source switching for this call (call recordings etc. are not voice-change targets)"); micHint = "Voice changing is not supported for carrier calls" }
                        else if (lastMode == android.media.AudioManager.MODE_IN_CALL && micHint == "Voice changing is not supported for carrier calls") micHint = ""
                        lastMode = mode
                    }
                    if (carrier) { callSec = 0; callOffSec = 0 }
                    else if (!inCall) { callSec = 0; if (++callOffSec >= 3) callCycled = false }
                    else {
                        callOffSec = 0
                        if (!callCycled) {
                            callSec++
                            if (appRecording()) { callCycled = true; if (callSec > 1) slog('I', "Entered call mode ${callSec}s ago and the target app has opened its mic; no re-takeover needed") }
                            else {
                                // alpha.10: wait changed back to 2 s (alpha.9's 5/10 s lengthened vivo's silence when voice-changing before calling WeChat: WeChat opens its mic only after we withdraw).
                                // TB323FU's problem was the mode flickering at answering and withdrawing again, already fixed by "withdraw once per call + continuous absence ≥ 3 s counts as ended", unrelated to wait length
                                // phone15: foreground is a "self-opening-mic" app (Douyin push-to-talk etc.) → do not withdraw injection first; wait for it to open its mic itself (≤ CALL_WAIT_SELF_S),
                                // and if injection is ineffective after it opens, the quick re-takeover (routeCheck) rescues; withdraw the old way only on timeout without a mic-open
                                val selfPkg = if (callSec >= CALL_WAIT_S) fgSelfOpener() else null
                                val need = if (selfPkg != null) CALL_WAIT_SELF_S else CALL_WAIT_S
                                if (selfPkg != null && callSec == CALL_WAIT_S) slog('I', "Entered call mode $callSec s, foreground $selfPkg will open its mic itself: not withdrawing injection, waiting at most another ${CALL_WAIT_SELF_S - CALL_WAIT_S} s")
                                if (callSec >= need) {
                                    callCycled = true
                                    val why = "Entered call mode $callSec s but the target app has not started recording yet (wait limit ${need} s, ${if (!scopeAll) "manual target" else "auto-detection"})"
                                    if (tuneCallRecycle) cyclePolicy(why)
                                    else slog('W', "$why ${recDetail()}, \"call takeover\" is off, injection not withdrawn")
                                }
                            }
                        }
                    }
                    // Bidirectional with the target app still silenced: hint once (Android concurrent-recording arbitration; the accessibility fallback may not resolve it)
                    if (rec != null && liveExternal && linkRx) {
                        if (targetSilenced()) {
                            if (++biSilSec >= 5 && !biWarned) {
                                biWarned = true
                                slog('W', "Link: in bidirectional mode the target app is still muted by the system for ${biSilSec}s${recDetail()} (Android concurrent-recording arbitration; accessibility fallback=${if (a11yOn) "registered" else if (a11yFailed) "ineffective" else "not in effect"}). If the peer cannot hear you, stop local→peer sending and switch to receive-only, or enable MicMask accessibility")
                            }
                        } else biSilSec = 0
                    }
                    // Receive-only (local mic off): the accessibility fallback / silenced rebuilds below all concern local recording, skip them
                    if (rec != null) { lvlHist.addLast(secPk); while (lvlHist.size > 3) lvlHist.removeFirst() }
                    // round7 N8: during carrier calls, no source switches / rebuilds at all (levels only)
                    if (rec != null && !carrier) {
                        if (preOk && (preOn || preRevoked)) {
                            val risk = echoRisk()
                            if (tgtRecNow > 0) tgtRecLastNs = System.nanoTime()
                            if (risk) { riskSec++; safeSec = 0 } else { safeSec++; riskSec = 0 }
                            if (preOn && a11yOn && riskSec >= 2 && a11yPrevSrc >= 0) {
                                // round10 P1 (OnePlus Ace6T): the target is also on source 7 and local source 7 is confirmed to conflict with it (preempted and silenced / shared input) → do not fall back to source 7, use avoidSrc() instead;
                                // unconfirmed → fall back to source 7 as before (preserving system echo cancellation for WeChat / QQ calls), with the preemption branch below learning after a preemption
                                val tg7 = android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION in targetSources()
                                var back = a11yPrevSrc
                                if (back == android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION && tg7 && voip7Conflict()) {
                                    back = avoidSrc(); preOrigSrc = a11yPrevSrc
                                    slog('W', "Loudspeaker call started, the target also uses recording source 7, and this device has confirmed source 7 gets preempted / shares an input (this time=${avoidVoip} leak record=${voipShareKnown()} mute record=${voipSilenceKnown()}), not falling back to source 7, using recording source $back; ${recDetail()}")
                                } else slog('W', "Loudspeaker call started, falling back to recording source $back (${if (back == 7) "echo cancellation" else "original recording source"}); switch to accessibility recording only if muted (target source 7=$tg7)")
                                a11yThread?.interrupt(); a11yThread = null; a11yBoost(false)
                                liveSource = back; preOn = false; preRevoked = true; a11yFailed = false; a11yChkSec = -1; riskSec = 0
                                if (preAgc) { agc.stop(); preAgc = false; preChkSec = -1; if (micHint.startsWith("Accessibility recording input is low")) micHint = "" }
                                if (!rebuildRec("loudspeaker call, falling back to echo cancellation")) return
                                continue
                            }
                            // round10 P1: debounce — when the target recorded within the last 30 s (game push-to-talk / intermittent free mic), call end must be continuous for 15 s before switching back to accessibility recording, avoiding 2 rebuilds per mic-open
                            val recentTgt = tgtRecLastNs != 0L && System.nanoTime() - tgtRecLastNs < 30_000_000_000L
                            val safeNeed = if (recentTgt) 15 else 3
                            if (preRevoked && !a11yOn && safeSec == 3 && recentTgt) slog('I', "Call ended but the target recorded within the last 30 s; waiting ${safeNeed - 3}s before returning to accessibility recording (debounce)")
                            if (preRevoked && !a11yOn && safeSec >= safeNeed) {
                                safeSec = 0
                                if (preEnable(if (headsetOut()) "Headset in use" else "Call ended")) { if (!rebuildRec("switch back to accessibility recording")) return; continue }
                                else preRevoked = false
                            }
                        }
                        // round7 N4: opening accessibility-recording level check (seconds with signal only: below -100 dB is pure silence / unread, does not count)
                        if (preOn && a11yOn && liveSource == 6 && preChkSec >= 0) {
                            if (tsPlan >= 0 || agc.enabled) preChkSec = -1
                            else if (secPk > -100f) {
                                prePeak = maxOf(prePeak, secPk)
                                if (++preChkSec >= PRE_LVL_SECS) {
                                    preChkSec = -1
                                    if (prePeak < PRE_LOW_DB) {
                                        val g0 = (PRE_AGC_TARGET_DB - prePeak).coerceIn(6f, 24f)
                                        agc.start(PRE_AGC_TARGET_DB, g0); preAgc = true
                                        micHint = "Accessibility recording input is low; auto gain turned on"
                                        slog('W', "Accessibility recording (startup) input too low: first ${PRE_LVL_SECS}s peak ${"%.0f".format(prePeak)}dB < ${"%.0f".format(PRE_LOW_DB)}dB (the AI silence threshold ${"%.0f".format(tuneGate)}dB would swallow most speech), " +
                                            "Enabling auto gain: target ${"%.0f".format(PRE_AGC_TARGET_DB)}dB, initial +${"%.0f".format(minOf(g0, agc.maxGainDb))}dB (upper bound +${"%.0f".format(agc.maxGainDb)} dB${if (agc.maxGainDb < EchoPolicy.AGC_MAX_DEFAULT_DB) ", loudspeaker limit" else ""}, noise gate = noise floor + 10 dB)")
                                    } else slog('I', "Accessibility recording (startup) level normal: first ${PRE_LVL_SECS}s peak ${"%.0f".format(prePeak)}dB")
                                }
                            }
                        }
                        // alpha.6: log one line whenever the target app's silence state changes (previously printed only on recording-count changes, hiding whether WeChat unsilenced after the switch)
                        val ts = targetSilenced()
                        if (lastTgtSil != null && ts != lastTgtSil) slog('I', "Target app muted ${lastTgtSil} → $ts ${recDetail()}")
                        lastTgtSil = ts
                        val tsAppNow = appRecording()
                        // Prevention: a previously measured-working plan, target opens its mic on a non-call source and not in a call → switch directly (saving the 2 s silence detection)
                        // round8: on vivo non-call, do not do this prevention (recording / injection follows the 2.1.0 behavior first; switch plans only when silenced and the 2.1.0 approach fails)
                        if (!vivoDev && tsAppNow && !tsAppRec && !sil && !preOn && !tsGaveUp && tsPlan < 0 && tsLearned >= 0 && liveSource == android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION && !inCall) {
                            val srcs = targetSources()
                            if (srcs.isNotEmpty() && android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION !in srcs) {
                                tsAppRec = true
                                val r = tsSwitch(tsLearned, "Prevention: the target opened its mic on non-call source ${srcs.joinToString(",")}, using the plan that worked last time")
                                if (r < 0) return
                                if (r > 0) continue
                            }
                        }
                        tsAppRec = tsAppNow
                        // round8 P0-b (vivo): target fully stops recording for 2 s → clear the "all ineffective" record; the 2.1.0 approach may be retried (app changed / recording reopened means re-judge)
                        if (vivoDev) {
                            if (!tsAppNow) {
                                if (++tgIdleSec == 2 && (tsGaveUpUids.isNotEmpty() || legacyDone)) {
                                    slog('I', "Source switch: target fully stopped recording, clearing the \"all ineffective\" record (uid ${tsGaveUpUids.joinToString(",")}); judged again next time it opens the mic")
                                    tsGaveUpUids.clear(); legacyDone = false
                                    if (micHint == HINT_SYS_REC || micHint == HINT_HOPELESS) micHint = ""
                                    if (tsPlan < 0 && !a11yOn) tsTried.clear()
                                }
                            } else tgIdleSec = 0
                        }
                        val silUids = if (vivoDev && ts) silencedTargetUids() else emptySet()
                        // round9 (alpha.21, vivo): silenced targets are all known-unsolvable apps (system Recorder / recorded "all ineffective") → skip the 2.1.0 approach and the plan table,
                        // the local side keeps its current recording source, and only hints to use the audio link (computer sends voice-changed audio, phone only receives injection; with the local mic off the Recorder is not silenced)
                        if (vivoDev && silUids.isNotEmpty() && !tsGaveUpUids.containsAll(silUids)) {
                            val sp = silUids.associateWith { pkgOfUid(it) }
                            if (sp.values.all { silenceHopeless(it) }) {
                                tsGaveUpUids += silUids
                                val rec0 = sp.values.all { it == VIVO_SYS_RECORDER }
                                slog('W', "Target app muted by the system${recDetail()}: ${sp.entries.joinToString(",") { "${it.value}(uid ${it.key})" }} ${if (rec0) "is the vivo system recorder" else "recorded as all-source-switches-ineffective"}, cannot be lifted while this device opens the mic; skipping the 2.1.0 method and source-switch plans, keeping recording source $liveSource (accessibility=$a11yOn); use Link instead (PC sends the changed voice, phone only receives and injects)")
                                micHint = if (rec0) HINT_SYS_REC else HINT_HOPELESS
                                tgtSilSec = 0
                                if (tsChk < 0) micOffDiag("Known unsolvable app")
                                if (tsChk >= 0) {
                                    val r = tsGiveUp("The muted app is a known unsolvable one")
                                    micHint = if (rec0) HINT_SYS_REC else HINT_HOPELESS
                                    if (r < 0) return
                                    if (r > 0) continue
                                }
                            }
                        }
                        // round9: an app recorded as "all ineffective" (excluding the system Recorder) goes unsilenced continuously for 3 s while the local mic is on → remove it from the record (system updated / settings changed)
                        if (vivoDev && tsAppNow && tsFailPkgs.isNotEmpty() && rec != null) {
                            val nowSil = if (ts) silencedTargetUids() else emptySet()
                            val ok = recordingTargets().filter { it.first !in nowSil && it.second in tsFailPkgs }.map { it.second }.toSet()
                            tsFailOk.keys.retainAll(ok)
                            for (pk in ok) { val n = (tsFailOk[pk] ?: 0) + 1; tsFailOk[pk] = n; if (n >= 3) { tsFailOk.remove(pk); tsFailForget(pk, "target unmuted for 3 consecutive s") } }
                        } else if (tsFailOk.isNotEmpty()) tsFailOk.clear()
                        val gaveUp = if (vivoDev) silUids.isNotEmpty() && tsGaveUpUids.containsAll(silUids) else tsGaveUp
                        // We are not silenced but the target app is silenced for 2 s → switch sources by the plan table (alpha.18); vivo non-call goes through the 2.1.0 approach first
                        if (!sil && !preOn && !gaveUp && tsChk < 0 && !(legacyOn && a11yChkSec in 0..3) && ts) {
                            if (++tgtSilSec >= 2) {
                                tgtSilSec = 0
                                val tgSrc = targetSources()
                                if (vivoDev && !inCall && android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION !in tgSrc && !legacyDone && !a11yOn && tsPlan < 0) {
                                    // The 2.1.0 approach (InjectorService v2.1.0 lines 1172–1183): register accessibility uid + source 6, judge by level after 3 s
                                    legacyDone = true
                                    a11yFloor = lvlHist.maxOrNull() ?: -60f
                                    if (a11yBoost(true)) {
                                        legacyPrev = liveSource; a11yPrevSrc = liveSource
                                        slog('W', "Target app muted by the system${recDetail()} (vivo, not in a call), switching to accessibility recording the 2.1.0 way: recording source $liveSource → 6, pre-switch input ${"%.0f".format(a11yFloor)}dB")
                                        liveSource = 6; a11yChkSec = 0; a11yPeak = -200f; a11yIdle = 0; legacyOn = true
                                        a11yThread?.interrupt()
                                        a11yThread = Thread({ try { while (true) { Thread.sleep(3000); a11yBoost(true, quiet = true) } } catch (_: InterruptedException) {} }, "a11y-keep").apply { isDaemon = true; start() }
                                        if (!rebuildRec("switch to accessibility recording (2.1.0 method)", count = false)) return
                                        continue
                                    }
                                }
                                // vivo: a newly silenced app (not in the "all ineffective" record) is re-judged, plan table from the top
                                if (vivoDev && tsPlan < 0 && tsTried.containsAll(tsOrder.toList())) tsTried.clear()
                                val r = tsNextPlan(if (tsPlan < 0) "Target muted by the system" else "Target muted again under plan \"${tsNames[tsPlan]}\"")
                                if (r < 0) return
                                if (r > 0) continue
                            }
                        } else tgtSilSec = 0
                        // Plan judgment window: counted only while the target is still recording (once the target stops, the user is not speaking either and neither level nor silence state can be judged)
                        if (tsChk >= 0) {
                            if (!tsAppNow) {
                                if (++tsIdle >= 10) {
                                    tsChk = -1; tsIdle = 0
                                    if (vivoDev) {
                                        // round9 D1 (vivo): when judgment is impossible, no longer keep the plan's recording source (alpha.20 Recorder stayed on source 1, Douyin then opened its mic on source 1 → channel leak, moved to the real mic).
                                        // Fall back to the original recording source (a source avoiding source 7 when the original was source 7), withdraw accessibility registration
                                        val r = tsRevert("plan \"${tsNames[tsPlan]}\"")
                                        if (r < 0) return
                                        if (r > 0) continue
                                    } else slog('I', "Source switch: target app stopped recording, plan \"${tsNames[tsPlan]}\" cannot be judged, keeping it for now")
                                }
                            } else {
                                tsIdle = 0; tsChk++
                                if (secPk > tsOwnPk) tsOwnPk = secPk
                                if (secPk > -199f) { if (secPk <= -100f) tsZero++ else tsZero = 0 }
                                val tsNow = targetSilenced()
                                val r = when {
                                    sil -> tsNextPlan("This device muted by the system under plan \"${tsNames[tsPlan]}\"")
                                    tsZero >= 2 -> tsNextPlan("This device recorded pure silence under plan \"${tsNames[tsPlan]}\" (${"%.0f".format(secPk)}dB)")
                                    !tsNow -> {
                                        slog('I', "Source-switch result [target unmuted]: plan \"${tsNames[tsPlan]}\" recording source $liveSource\", local raw peak ${"%.0f".format(tsOwnPk)}dB, auto gain +${"%.0f".format(agc.gainNowDb())}dB (target ${"%.0f".format(agc.targetDb)}dB); ${swCtx(rec)}")
                                        tsChk = -1
                                        if (tsLearned != tsPlan) { tsLearned = tsPlan; runCatching { tsLearnFile.writeText("$tsPlan ${tsNames[tsPlan]}\n") } }
                                        0
                                    }
                                    tsChk >= 3 -> tsNextPlan("Target still muted 3 s under plan \"${tsNames[tsPlan]}\" (local peak ${"%.0f".format(tsOwnPk)}dB)")
                                    else -> 0
                                }
                                if (r < 0) return
                                if (r > 0) continue
                            }
                        }
                        // Local recording catches pure silence (below -100 dB) while the target is recording: source 7 between-word denoising outputs all-zero anyway, so source 7 counts only outside calls, continuous 5 s; other sources (a raw mic never outputs pure 0) continuous 2 s.
                        // rec-silent2 fell back to source 7 at 23:28:43 and stayed at -120 dB: the target was still silenced then and only silence was sent out → switch source immediately instead of waiting
                        if (tsChk < 0 && tsAppNow && !sil && secPk > -199f) {
                            val v7 = liveSource == android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION
                            // Source 7 counts only after "target silenced" or "a source switch / fallback has happened" (normally a user pausing 5 s also yields all-zero, which must not cost the echo cancellation)
                            if (secPk <= -100f && (!v7 || (!inCall && (ts || tsOrig >= 0)))) ownDeadSec++ else ownDeadSec = 0
                            if (ownDeadSec >= (if (v7) 5 else 2) && ownDeadSwitches < 3) {
                                ownDeadSec = 0; ownDeadSwitches++
                                // round8 P1-a (vivo): source 7 pure silence does not switch to src 1 (shared input with the target), switch to 9 / 6; source 9 pure silence switches to 6
                                val next = if (vivoDev) (if (v7) avoidSrc() else if (liveSource == 9) 6 else 9) else if (v7 || liveSource == 9) 1 else 9
                                slog('W', "Source switch [local pure silence]: recording source $liveSource recorded only ${if (v7) 5 else 2}s at ${"%.0f".format(secPk)}dB while the target was recording, switching to recording source $next and rebuilding (attempt $ownDeadSwitches); ${swCtx(rec)}")
                                micHint = "The mic is only picking up silence; switching recording method"
                                if (v7) avoidVoip = true
                                liveSource = next
                                if (vivoDev && !agc.enabled) agcFor(next, lvlHist.maxOrNull()?.takeIf { it > -60f } ?: -32f)
                                if (!rebuildRec("local pure silence, switch source", count = false)) return
                                continue
                            }
                        } else ownDeadSec = 0
                        // round8 (vivo non-call): judgment of the 2.1.0 approach (verbatim from v2.1.0 lines 1186–1199): 3 s after switching, peak more than 15 dB below before or below -80 dB → fall back to the original recording source
                        if (legacyOn && a11yOn && tsPlan < 0 && a11yChkSec in 0..3) {
                            if (!tsAppNow) {
                                if (++a11yIdle >= 10) {
                                    a11yChkSec = -1; a11yIdle = 0; legacyOn = false
                                    // round9 D1 (vivo): as above, no longer keep source 6 + accessibility
                                    val r = tsRevert("2.1.0 method (source 6)")
                                    if (r < 0) return
                                    if (r > 0) continue
                                }
                            } else {
                                a11yIdle = 0
                                if (a11yChkSec > 0) a11yPeak = maxOf(a11yPeak, secPk)
                                if (++a11yChkSec > 3) {
                                    legacyOn = false; a11yChkSec = -1
                                    if (a11yPeak < a11yFloor - 15f || a11yPeak < -80f) {
                                        slog('W', "Accessibility recording (2.1.0 method) input only ${"%.0f".format(a11yPeak)}dB (pre-switch ${"%.0f".format(a11yFloor)}dB), falling back to recording source $a11yPrevSrc; ${swCtx(rec)}")
                                        a11yThread?.interrupt(); a11yThread = null; a11yBoost(false)
                                        if (a11yPrevSrc >= 0) liveSource = a11yPrevSrc
                                        a11yPrevSrc = -1; legacyPrev = -1
                                        if (!rebuildRec("accessibility recording ineffective (2.1.0 method)", count = false)) return
                                        continue
                                    } else slog('I', "Accessibility recording (2.1.0 method) normal: input ${"%.0f".format(a11yPeak)}dB, target muted=${targetSilenced()}")
                                }
                            }
                        }
                        // Accessibility recording switched to after local preemption (the sil branch below): within the judgment window only watch whether the local side records audio; compensate low levels with auto-gain (since alpha.18, no fallback for low level)
                        if (a11yOn && tsPlan < 0 && !legacyOn && a11yChkSec in 0..3 && !tsAppNow) {
                            if (++a11yIdle >= 10) { slog('I', "Accessibility recording: target app stopped recording, cannot judge, keeping source 6"); a11yChkSec = -1; a11yIdle = 0 }
                        } else if (a11yOn && tsPlan < 0 && !legacyOn && a11yChkSec in 0..3) {
                            a11yIdle = 0
                            if (a11yChkSec > 0) a11yPeak = maxOf(a11yPeak, secPk)
                            if (++a11yChkSec > 3) {
                                if (a11yPeak <= -100f) {
                                    slog('W', "Accessibility recording captured only pure silence (${"%.0f".format(a11yPeak)}dB), falling back to recording source $a11yPrevSrc; ${swCtx(rec)}")
                                    a11yThread?.interrupt(); a11yThread = null; a11yBoost(false); a11yFailed = true; agc.stop()
                                    if (a11yPrevSrc >= 0) liveSource = a11yPrevSrc
                                    if (!rebuildRec("accessibility recording ineffective")) return
                                    continue
                                } else if (a11yPeak < a11yFloor - 10f) {
                                    val g0 = (a11yFloor - a11yPeak).coerceIn(0f, 30f)
                                    agc.start(a11yFloor, g0)
                                    slog('I', "Accessibility recording input too low: ${"%.0f".format(a11yPeak)}dB (pre-switch ${"%.0f".format(a11yFloor)}dB), keeping source 6, enabling auto gain +${"%.0f".format(g0)}dB")
                                    a11yChkSec = -1
                                } else { slog('I', "Accessibility recording normal: input ${"%.0f".format(a11yPeak)}dB"); a11yChkSec = -1 }
                            }
                        }
                        if (sil) {
                            silSec++
                            if (!micHint.startsWith("Mic muted by the system")) { micHint = "Mic muted by the system (another app may be recording)"; slog('W', micHint) }
                            // 2.1.4-alpha.2 A1: the target just opened its mic (within 2 s) and the local side is silenced at once → follow the same branch set below as "silenced for 2 s" (order unchanged), saving about 1–2 s of opening blank
                            if (fastAge >= 0 && silSec < 2) {
                                silSec = 2
                                slog('W', "Target muted right after opening the mic, rebuilding immediately: ${fastAge}ms after mic open, local recording source $liveSource muted by the system (${silWho()}), not waiting for the 2 s count")
                            }
                            if (silSec >= 2 && shmActive && inApp && ShellAudioRecord.privacySensitive) {
                                // In-process supply + priv-app: privacy-sensitive recording still silenced → switch to non-privacy recording, bypassing concurrent arbitration via CAPTURE_AUDIO_OUTPUT (Android 16+ also BYPASS_CONCURRENT_RECORD_AUDIO_RESTRICTION)
                                silSec = 0
                                ShellAudioRecord.privacySensitive = false
                                slog('W', "In-process feed: privacy-sensitive recording muted by the system (${silWho()}), switching to non-privacy recording (CAPTURE_AUDIO_OUTPUT bypasses concurrent-recording arbitration)")
                                if (!rebuildRec("switch to non-privacy recording")) return
                                continue
                            }
                            if (silSec >= 2 && !a11yOn && !a11yFailed && appRecording()) {
                                // Mic taken by another app (WeChat etc.): switch to accessibility recording first so neither side is silenced; if it takes the mic back, the peer gets silenced (shows the microphone in use)
                                silSec = 0
                                a11yFloor = lvlHist.maxOrNull() ?: -60f
                                if (a11yBoost(true)) {
                                    // round10 P1: local source 7 preempted by a target also on source 7 → never fall back to source 7 in this session, and persist it (voip_silence.txt)
                                    if (liveSource == android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION &&
                                        android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION in targetSources()) {
                                        avoidVoip = true
                                        learnVoipSilence("Measured: local source 7 preempted and muted by the target's source 7: ${silWho()}")
                                    }
                                    a11yPrevSrc = if (preOrigSrc >= 0) preOrigSrc else liveSource
                                    preOrigSrc = -1
                                    slog('W', "Recording preempted by another app (${silWho()}), switching to accessibility recording: recording source $liveSource → 6, pre-switch input ${"%.0f".format(a11yFloor)}dB")
                                    liveSource = 6; a11yChkSec = 0; a11yPeak = -200f
                                    a11yThread = Thread({ try { while (true) { Thread.sleep(3000); a11yBoost(true, quiet = true) } } catch (_: InterruptedException) {} }, "a11y-keep").apply { isDaemon = true; start() }
                                    if (!rebuildRec("switch to accessibility recording")) return
                                    micHint = "Mic muted by the system; taking over again"
                                    continue
                                } else a11yFailed = true
                            }
                            if (silSec >= 2) {
                                // Silenced for 2 s: rebuild the recording (after a rebuild shell is the most recently started recording; measured OPPO/OnePlus recover).
                                // Recovered after the last rebuild → rebuild on the same recording source; last rebuild useless → switch to the next recording source (rebuild only after all are tried)
                                silSec = 0
                                var next = liveSource
                                if (liveSource == android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION || !silGood) {
                                    while (silTry < silOrder.size) { val c = silOrder[silTry++]; if (c != liveSource && c !in silTried) { next = c; break } }
                                }
                                silTried += liveSource
                                silGood = false
                                slog('W', "Recording source $liveSource muted by the system (${silWho()}), " + (if (next == liveSource) "rebuild with the original recording source" else "switching to recording source $next and rebuilding"))
                                liveSource = next
                                if (!rebuildRec("muted by the system")) return
                                micHint = "Mic muted by the system; taking over again"
                                continue
                            }
                        } else {
                            if (silTried.isNotEmpty() && !silGood) { silGood = true; slog('I', "Recording source $liveSource was not muted (muted before: ${silTried.joinToString(",")})") }
                            silSec = 0
                            if (micHint.startsWith("Mic muted by the system")) micHint = ""
                        }
                    }
                }
                rdMax = maxOf(rdMax, System.nanoTime() - tr0)
                // ---- software echo cancellation (AEC3): before micRing / denoising / PitchShifter / RVC
                // alpha.18: auto-gain (enabled only after switching to a low-gain recording source; when disabled, only measure the per-second raw level peak). Detection logic above already ran on raw inBuf
                if (rec != null) agc.process(inBuf, hop)
                var mic = inBuf
                if (tuneAec != 0) {
                    if (rec != null && liveSource == android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION && !sysAecOn && !sysAecWarned) {
                        sysAecWarned = true
                        slog('W', "System echo cancellation ineffective, switching to software echo cancellation (recording source 7, system AEC enabled=${aec?.let { e -> runCatching { e.enabled }.getOrNull() }})")
                    }
                    val why = when {
                        rec == null -> "Link receive-only; the local mic is not opened"
                        EchoPolicy.sysAecBypass(liveSource, sysAecOn) -> "Recording source 7 already has system echo cancellation"
                        softAec?.failed != null -> "Error: ${softAec?.failed}"
                        monTrack == null && !previewPlaying -> "No reference signal (earback off, no preview playback)"
                        else -> null
                    }
                    if (why == null) {
                        val sa = softAec ?: com.taocrypt.micmask.SoftAec { lv, m -> slog(lv, m) }.also { softAec = it }
                        // Reference pairs one-to-one with the mic: one reference frame per mic frame read (hop=480).
                        // 2.1.1-alpha.7: the monitor-back reference takes "the 10 ms just played out" by monTrack's playhead (PlayoutAligner); AEC3 only needs to estimate hardware/HAL delay
                        val mt = monTrack
                        if (mt != null && mt === monSeen) {
                            val hd = monHead(mt)
                            aecHeadOk = hd >= 0
                            // Since alpha.7: the playback position prefers AudioTrack.getTimestamp() (including HAL/DSP output delay), extrapolated to this mic frame's recording time + lead;
                            // falling back to playbackHeadPosition when unavailable (only as far as the mixer; AEC3 must estimate DSP delay of about 200 ms itself, in jumps of 20~40 ms)
                            if (monTsPoll-- <= 0) {
                                monTsPoll = 4
                                if (runCatching { mt.getTimestamp(monTs) }.getOrDefault(false)) { monTsFrame = monTs.framePosition; monTsNs = monTs.nanoTime }
                            }
                            if (capOk) aecCapTsFrames++ else aecCapEstFrames++
                            val nowTs = System.nanoTime()
                            val wr = aecAlign.written
                            val tsNow = com.taocrypt.micmask.TrackClock.framesAt(monTsFrame, monTsNs, nowTs, SR, wr)
                            val tsAt = com.taocrypt.micmask.TrackClock.framesAt(monTsFrame, monTsNs, capNs + AEC_REF_LEAD_MS * 1_000_000L, SR, wr)
                            if (tsNow >= 0) {
                                val lat = wr - tsNow
                                aecTsLatSum += lat; aecTsLatN++; aecTsLatMin = minOf(aecTsLatMin, lat); aecTsLatMax = maxOf(aecTsLatMax, lat)
                                if (hd >= 0) aecTsDiffSum += hd - tsNow
                            }
                            // round16: reference pre-delay (0 by default; > 0 only when AEC3's estimated delay stays large and never converges)
                            val preS = aecPre.preMs * SR / 1000L
                            if (tsAt >= 0) { aecTsFrames++; aecAlign.read(aecRef, hop, (tsAt - preS).coerceAtLeast(0L), smooth = true) }
                            else { aecHeadFrames++; aecAlign.read(aecRef, hop, if (hd >= 0) (hd - preS).coerceAtLeast(0L) else hd) }
                            val lq = aecAlign.lastQueue
                            aecAlignSum += lq; aecAlignN++; aecAlignMin = minOf(aecAlignMin, lq); aecAlignMax = maxOf(aecAlignMax, lq)
                        } else java.util.Arrays.fill(aecRef, 0.toShort())
                        if (previewPlaying || aecPrevRef.size() > 0) {
                            val k2 = aecPrevRef.read(aecTmp, 0, hop)
                            for (i in 0 until k2) aecRef[i] = (aecRef[i] + aecTmp[i]).coerceIn(-32768, 32767).toShort()
                        }
                        if (sa.render(aecRef, hop) && sa.process(inBuf, aecBuf)) {
                            mic = aecBuf
                            // ---- fallback (2.1.1-alpha.7, gentler since): AEC on + loudspeaker, ERLE persistently < 3 dB with a voiced reference → trigger;
                            // once triggered, duck at most 8 dB only on echo-dominated frames; near-end speech (mic clearly above expected echo) releases immediately and holds for 0.4 s
                            val nowD = System.nanoTime()
                            if (nowD - duckChkT >= 1_000_000_000L) { duckChkT = nowD; aecDuckAllowed = aecOnSpeaker(headsetOut()) }
                            val refDb = com.taocrypt.micmask.AecDuck.levelDb(aecRef, hop)
                            val micDb = com.taocrypt.micmask.AecDuck.levelDb(inBuf, hop)
                            val erle = sa.lastErle.let { if (it.isNaN()) 99f else it }
                            val g0 = aecDuck.gainDb
                            if (aecDuck.step(refDb, micDb, erle, aecDuckAllowed)) {
                                slog(if (aecDuck.engaged) 'W' else 'I', if (aecDuck.engaged)
                                    "AEC fallback: while the reference has signal, ERLE stays < 3 dB (now ${"%.1f".format(erle)} dB, reference ${"%.0f".format(refDb)} dB); afterwards duck the mic by at most ${"%.0f".format(aecDuck.maxDuckDb)} dB only when the mic clearly follows the loudspeaker output (echo-dominant); not ducked while you speak"
                                    else "AEC fallback: lifted (${if (!aecDuckAllowed) "no longer loudspeaker/off" else "ERLE recovered to ${"%.1f".format(erle)} dB"})")
                            }
                            // round16: reference pre-delay steps by AEC3's fresh reading (counted only on loudspeaker with a voiced reference)
                            if (sa.metricSeq != aecPreSeq) {
                                aecPreSeq = sa.metricSeq
                                if (aecPre.step(sa.lastDelayMs, sa.lastErle, refDb >= -50f, aecDuckAllowed && mt != null))
                                    slog('W', "AEC reference pre-delay → ${aecPre.preMs} ms (${aecPre.lastWhy}; loudspeaker output may have system-unreported delay, the reference is pushed further back by this amount)")
                            }
                            val g1 = aecDuck.gainDb
                            if (g0 < 0f || g1 < 0f) {
                                // Ramp linearly within the frame from the previous frame's gain to this frame's, avoiding clicks
                                val l0 = Math.pow(10.0, g0 / 20.0).toFloat(); val l1 = Math.pow(10.0, g1 / 20.0).toFloat()
                                for (i in 0 until hop) {
                                    val gl = l0 + (l1 - l0) * (i + 1) / hop
                                    aecBuf[i] = (aecBuf[i] * gl).toInt().coerceIn(-32768, 32767).toShort()
                                }
                            }
                        }
                    } else { aecPrevRef.clear(); aecDuck.reset(); aecPre.reset(); aecPreSeq = -1 }
                    val st = why ?: "Working"
                    if (st != aecWhy) {
                        // 2.1.1-alpha.6: when switching from "working" to bypass, output this segment's stats once first (sessions under 10 s previously had no ERL/ERLE at all)
                        if (aecWhy == "Working") aecReport("before bypass")
                        slog('I', if (why == null) "AEC: processing started (reference=${if (monTrack != null) "monitor" else ""}${if (previewPlaying) " preview" else ""})" else "AEC: bypassed ($why)")
                        if (why == null) { aecRunT = System.nanoTime(); aecStatT = aecRunT }
                        aecWhy = st
                    }
                    val nowA = System.nanoTime()
                    // Stats: every 3 s for the first 30 s after processing starts, then every 10 s
                    val every = if (why == null && nowA - aecRunT < 30_000_000_000L) 3_000_000_000L else 10_000_000_000L
                    if (nowA - aecStatT >= every) {
                        aecStatT = nowA
                        if (why == null) aecReport("")
                        else slog('I', "AEC: bypassed ($why)")
                    }
                } else if (aecWhy != "Off") {
                    if (aecWhy == "Working") aecReport("before off")
                    softAec?.release(); softAec = null; aecPrevRef.clear(); aecDuck.reset(); aecPre.reset(); aecPreSeq = -1
                    slog('I', "AEC: off"); aecWhy = "Off"
                }
                if (vpEnState == 1 && rec != null) vpEnrollFeed(mic, hop)
                if (liveExternal) {
                    if (rec != null) micRing.write(mic, 0, hop)
                    var e2 = 0.0
                    for (i in 0 until hop) { val x = inBuf[i] / 32768f; e2 += x * x }
                    liveLevelDb = (10 * Math.log10(e2 / hop + 1e-12)).toFloat()
                    liveFrames++
                    prime = SR * livePrimeMs / 1000
                    // MeanVC2 voiceprint voice (feat/meanvc2): output comes in 0/1/2-block bursts and does not use RVC's RvcPlayout (which targets by block length and benchmark configuration); uses a simple pre-buffer + the adaptation below
                    val mv2Here = liveRvcHere && engine?.mv2Active == true
                    val bufferedAi = liveRvcHere && !linkRx && !mv2Here && (schedPr3 || profileKey != null)
                    val under: Boolean
                    val k: Int
                    if (bufferedAi) {
                        val blockMs = (tierPrimeMs - 80).coerceIn(0, outRing.capacity * 1000 / SR)
                        val before = rvcPlayout.primed
                        val underBefore = rvcPlayout.underruns
                        val owner = engine?.takeIf { rvcPlayout.readSamples == 0L && profileKey != null &&
                            livePrimeMs == tierPrimeMs && !rebuildEngine && !synthDirty && engineState == "Running" }
                        val hold = owner?.measuredStartupHoldMs(blockMs) ?: 0
                        k = rvcPlayout.read(outRing, ext, prime, blockMs * SR / 1000, engGen, hold, nowRd)
                        prime = rvcPlayout.targetSamples
                        if (prime != outTargetLogged) {
                            // 2.1.4-alpha.1: each playback-target change (stream-break padding deepening / settling back down / tier or voice switch) logs one line; change count is bounded by break count, so no log spam
                            if (outTargetLogged >= 0) slog('I', "RVC_OUT_TARGET fromMs=${outTargetLogged * 1000 / SR} toMs=${prime * 1000 / SR} " +
                                "baseMs=${(prime - rvcPlayout.extraSamples) * 1000 / SR} extraMs=${rvcPlayout.extraSamples * 1000 / SR} reason=${rvcPlayout.targetReason}")
                            outTargetLogged = prime
                        }
                        primed = rvcPlayout.primed
                        under = rvcPlayout.underruns != underBefore
                        if (!before && k > 0) fadeInNext = true
                        if (under && rvcPlayout.usedMeasuredStartup) engine?.rejectMeasuredStart()
                    } else {
                        if (!primed && outRing.size() >= prime) { primed = true; fadeInNext = true; if (linkRx) { rxRate.reset(keepDrift = true); rxEverPrimed = true }
                            if (mv2Here) slog('I', "MeanVC2 start: output buffer ${outRing.size() * 1000 / SR}ms (start amount ${prime * 1000 / SR}ms, underruns $underruns times)") }
                        k = if (primed) (if (linkRx) rxRate.read(ext, hop) else outRing.read(ext, 0, hop)) else 0
                        under = primed && k < hop
                        if (under) primed = false
                    }
                    val ob = outRing.size() + (if (linkRx) rxRate.buffered() else 0); obMin = minOf(obMin, ob); obMax = maxOf(obMax, ob)
                    if (traceFirstRvcRead && k > 0) {
                        traceFirstRvcRead = false
                        slog('I', "RVC_START_PLAYOUT session=$armGen atMs=${System.nanoTime() / 1_000_000} " +
                            "primeMs=${prime * 1000 / SR} outRemainingMs=${ob * 1000 / SR} buffered=$bufferedAi")
                    }
                    if (under) { underruns++; val nearRb = System.nanoTime() - lastRecRebuildNs < 1_500_000_000L
                        slog('W', "Underrun#$underruns: output buffer down to ${k * 1000 / SR}ms" + if (nearRb) " (within 1.5 s after a recording rebuild, not counted toward auto downgrading)" else "")
                        if (openAggrNs != 0L && !openAggrOff && nowRd - openAggrNs < TargetOpenRules.QUIET_GUARD_MS * 1_000_000L) {
                            openAggrOff = true
                            slog('W', "Target mic opened: underrun ${(nowRd - openAggrNs) / 1_000_000}ms after aggressive trimming; this session's mic-open trimming reverts to the original method (pre-buffer + headroom)")
                        }
                        // round8 P1-b: stream breaks caused by source switches / recording rebuilds are not insufficient compute and do not count toward downgrading
                        if (!nearRb) engine?.takeIf { engineState == "Running" }?.noteTrouble("output gap") }
                    // after-211: pre-buffer adaptation (Dimensity 0.5 s tier outBuf lingered at 500–1050 ms with 3 whole-segment breaks; the 580 ms pre-buffer is too conservative)
                    if (!bufferedAi && !linkRx && liveRvcHere && tierPrimeMs > 0 && (primed || under)) {
                        // MeanVC2: the floor is the starting-playback amount (300 ms, P1 break fix); at most +120 ms more on a break; steady-segment latency is pressed to the floor by silent-segment "output-buffer shrink-back", not by shrinking the pre-buffer
                        val floor = if (mv2Here) tierPrimeMs else maxOf(220, (tierPrimeMs - 80) * 6 / 10)
                        if (primeAdaptNs == 0L) primeAdaptNs = nowRd
                        if (under && System.nanoTime() - lastRecRebuildNs >= 1_500_000_000L) {
                            val nv = minOf(if (mv2Here) tierPrimeMs + 120 else tierPrimeMs, livePrimeMs + 120)
                            if (nv != livePrimeMs) { slog('I', "Pre-buffer adaptation: underrun, ${livePrimeMs}ms → ${nv}ms"); livePrimeMs = nv }
                            primeAdaptNs = nowRd
                        } else if (nowRd - primeAdaptNs >= 20_000_000_000L) {
                            primeAdaptNs = nowRd
                            val nv = maxOf(floor, livePrimeMs - 60)
                            if (nv < livePrimeMs) { slog('I', "Pre-buffer adaptation: no underruns for 20 s, ${livePrimeMs}ms → ${nv}ms (lower bound ${floor}ms)"); livePrimeMs = nv }
                        }
                    } else if (!primed) primeAdaptNs = 0L
                    // When the backlog exceeds "pre-buffer + one block", drop the old audio back to the pre-buffer: startup backlog does not linger on as latency forever (1.13 measured stable at 0.7~1 s)
                    // alpha104: trim only when the backlog exceeds 1 s and the last 0.5 s of output has no voice; what is trimmed is silence, not half a sentence
                    // alpha.6: threshold lowered from "pre-buffer + 1 s" to "pre-buffer + one block" (at least 250 ms). On OnePlus 0.5 s tier outBuf lingered at 600–1150 ms, never reaching 1580 ms, hanging about half a second extra
                    // alpha.9: previously, exceeding "pre-buffer + one block" trimmed straight to exactly the pre-buffer. Blocks arrive whole, so the buffer sawtooths between "floor ~ floor + one block",
                    // and trimming to the pre-buffer right after a block lands leaves only pre-buffer − block interval (330 − 260 ≈ 70 ms) before the next block; the slightest mic-read pause then breaks the stream (TB323FU 22:11:43).
                    // Now: watch only the "floor" — persistent backlog only when the minimum buffer over a complete 1 s window still exceeds pre-buffer + headroom; trim amount = floor − pre-buffer,
                    // i.e. pull the floor back to the pre-buffer (normally the floor is already below the pre-buffer), keeping at least pre-buffer + headroom after trimming. Headroom = max(120 ms, half a block)
                    // Link receive (remote packets pushed one by one, no "whole blocks"): blocks count as 40 ms and headroom as 30 ms, with no silent-segment requirement — used to absorb clock drift between two devices and post-burst Wi-Fi backlog
                    val blkS = if (linkRx) SR * 40 / 1000 else maxOf(SR / 4, SR * (livePrimeMs - 80).coerceAtLeast(0) / 1000)
                    val trimJit = if (linkRx) SR * 30 / 1000 else maxOf(SR * 120 / 1000, blkS / 2)
                    var obNow = outRing.size()
                    if (primed) trimWinMin = minOf(trimWinMin, obNow) else { trimWinMin = 0; trimLastMin = -1 }
                    if (nowRd - trimWinT >= 1_000_000_000L) {
                        trimWinT = nowRd; trimLastMin = trimWinMin; trimWinMin = Int.MAX_VALUE
                        // round7 N6: adjust the read rate continuously by the near-1 s floor, pulling the floor toward the pre-buffer (replacing one cut per second)
                        if (linkRx && primed && trimLastMin >= 0) rxRate.update(trimLastMin, prime)
                    }
                    val valley = if (bufferedAi) rvcValley.observe(nowRd, obNow, primed) else if (trimLastMin < 0) -1 else minOf(trimLastMin, trimWinMin)
                    // Target opens its mic (push-to-talk / call answered): at this moment outRing holds only pre-press old audio (buffered audio lags now by end-to-end + buffer ≈ 0.6 s or more),
                    // trim the excess at once so the first sentence after the press reaches the peer's recording sooner. Same floor and limit as silent-segment trimming: pull the near-1 s floor back to the pre-buffer, keeping at least pre-buffer + headroom,
                    // regardless of voice and without requiring the floor to exceed headroom; no trim when the floor is not above the pre-buffer. No trim when detection is later than 0.5 s (watchdog stuck) or no complete 1 s stats exist yet, avoiding trimming post-press audio or trimming in an unknown state
                    val firstSpeechReserve = if (firstSpeechGuardOn && liveRvcHere && !linkRx && primed)
                        (engine?.firstSpeechReserveMs ?: 0) * SR / 1000 else 0
                    var joinArm = false
                    val openEv = tgtOpenNs.getAndSet(0L)
                    if (openEv != 0L) {
                        val late = (nowRd - openEv) / 1_000_000
                        // 2.1.4-alpha.2 A2: the near 1 s of output before mic-open is all silence (no voice peaks) and weak-device protection did not trigger this session → aggressive criteria: pull the floor to max(150 ms, half the pre-buffer);
                        // otherwise original criteria (floor back to the pre-buffer, keep at least pre-buffer + headroom). Link receive does not use the aggressive criteria
                        val quietOk = !linkRx && !openAggrOff && System.nanoTime() - lastVoicedNs > TargetOpenRules.QUIET_BEFORE_MS * 1_000_000L
                        val keep = firstSpeechTrimKeep(obNow, valley,
                            TargetOpenRules.openKeep(obNow, valley, prime, trimJit, SR, quietOk), firstSpeechReserve)
                        val qTgt = TargetOpenRules.quietTarget(prime, SR)
                        val rule = if (quietOk) "Aggressive criteria: all silence for the 1 s before mic-open, floor pulled to ${qTgt * 1000 / SR}ms (half the pre-buffer, minimum ${TargetOpenRules.QUIET_KEEP_MIN_MS}ms)"
                            else "Original criteria: pre-buffer ${livePrimeMs}ms + headroom ${trimJit * 1000 / SR}ms" + if (openAggrOff) ", aggressive criteria off this time (weak-device protection)" else ""
                        val why = when {
                            !primed -> "Not sounding yet (pre-buffering), not trimming"
                            late > 500 -> "Detection late by ${late}ms, not trimming (avoid trimming sound after the press)"
                            valley < 0 -> "No complete 1 s buffer statistics yet, not trimming"
                            keep >= obNow -> "Valley of the last 1 s ${valley * 1000 / SR}ms already at the floor; $rule"
                            else -> null
                        }
                        if (why == null) {
                            val removed = if (bufferedAi) trimQuietHead(keep, minOf(blkS, obNow - keep)) else outRing.trimTo(keep, obNow - keep)
                            if (bufferedAi) rvcValley.trimmed(removed)
                            joinArm = removed > 0
                            if (quietOk && removed > 0) openAggrNs = nowRd
                            slog('I', "Target mic opened: trimmed old backlog ${removed * 1000 / SR}ms, remaining ${outRing.size() * 1000 / SR}ms (last-1s valley ${valley * 1000 / SR}ms; $rule)")
                            trimLastMin = -1; trimWinMin = Int.MAX_VALUE; trimWinT = nowRd
                            obNow = if (firstSpeechReserve > 0) outRing.size() else keep
                        } else slog('I', "Target mic opened: trimmed 0ms of old backlog, remaining ${obNow * 1000 / SR}ms ($why)")
                    }
                    // round7 N6: link receive trims only on burst backlog (floor more than 200 ms beyond the pre-buffer); ordinary clock differences / slow consumption are left to continuous catch-up
                    val trimOver = if (linkRx) SR / 5 else trimJit
                    if (!joinArm && obNow > prime + blkS && valley > prime + trimOver && (linkRx || System.nanoTime() - lastVoicedNs > 500_000_000L)) {
                        val keep = firstSpeechTrimKeep(obNow, valley,
                            maxOf(prime + trimJit, obNow - (valley - prime)), firstSpeechReserve)
                        if (keep < obNow) {
                            val removed = if (bufferedAi) trimQuietHead(keep, minOf(blkS, obNow - keep)) else outRing.trimTo(keep, obNow - keep)
                            if (bufferedAi) rvcValley.trimmed(removed)
                            if (linkRx && removed > 0) { joinArm = true; rxTrimS += removed.toLong() }   // Voiced segments are trimmed too: the next frame's first 5 ms bridges smoothly
                            if (bufferedAi && removed > 0 && lastQuietTrim) joinArm = true                 // What is trimmed is noise floor, not pure 0: the next frame bridges smoothly
                            // after-211: when the head is not a quiet segment and cannot be trimmed, log at most one line per 5 s (previously one "dropped 0ms" line per 10 ms flooded the log)
                            if (removed > 0 || nowRd - trimZeroLogNs >= 5_000_000_000L) {
                                if (removed == 0) trimZeroLogNs = nowRd
                                slog('I', (if (linkRx) "Link: receive buffer too high (drift/burst)" else "output backlog too large (silence segment)") + ": last-1s valley ${valley * 1000 / SR}ms > pre-buffer ${livePrimeMs}ms + headroom ${trimJit * 1000 / SR}ms, " +
                                    "dropped ${removed * 1000 / SR}ms${if (bufferedAi && removed > 0 && lastQuietTrim) " (noise-floor segment)" else ""}, remaining ${outRing.size() * 1000 / SR}ms" +
                                    (if (removed == 0) " (starts with speech; wait for a quiet segment to trim, not logged again within 5 s)" else ""))
                            }
                            if (removed > 0) { trimLastMin = -1; trimWinMin = Int.MAX_VALUE; trimWinT = nowRd }
                        }
                    }
                    // after-alpha.4: blocks arrive whole, so the buffer sawtooths between "floor ~ floor + one block". If the moment the opening pre-buffer fills coincides with another block arriving,
                    // the floor gains a whole extra block and stays there, making every start about one block later (vivo V2329A 300 ms tier, pre-buffer 380 ms: same version, some sessions floored at 80–120 ms,
                    // others at 280–410 ms). The trimming above acts only when the floor exceeds the pre-buffer and cannot govern this case. Here, through silent segments, slowly shrink the floor back to SLOW_VALLEY_MS:
                    // act only when the floor is more than 30 ms above it, at most once per 1 s and at most 80 ms each time, never trimming more than floor − target (post-trim floor no lower than the target), quiet segments only.
                    // Target floor 150 ms: a floor of 80–100 ms broke the stream once at a mic-open after 50 s running, so do not shrink lower.
                    // alpha.5 measured (V2329A 11:33): 200 ms target, 60 ms per 3 s with the post-trim buffer required ≥ pre-buffer, recovered only 60–120 ms in a 6–8 s session and the floor stayed at 250–300 ms — too slow
                    else if (!joinArm && !linkRx && primed && valley >= 0 && valley > maxOf(SR * SLOW_VALLEY_MS / 1000, firstSpeechReserve) + SR * 30 / 1000 &&
                        System.nanoTime() - lastVoicedNs > 500_000_000L && nowRd - slowTrimNs >= 1_000_000_000L) {
                        slowTrimNs = nowRd
                        val floor = maxOf(SR * SLOW_VALLEY_MS / 1000, firstSpeechReserve)
                        val keep = obNow - minOf(valley - floor, SR * 80 / 1000)
                        if (keep < obNow) {
                            val removed = if (bufferedAi) trimQuietHead(keep, obNow - keep) else outRing.trimTo(keep, obNow - keep)
                            if (bufferedAi) rvcValley.trimmed(removed)
                            if (bufferedAi && removed > 0 && lastQuietTrim) joinArm = true
                            if (removed > 0) {
                                slog('I', "Output buffer pulled back: last-1s valley ${valley * 1000 / SR}ms above the target ${floor * 1000 / SR}ms (pre-buffer ${livePrimeMs}ms), dropped from the silence segment ${removed * 1000 / SR}ms, remaining ${outRing.size() * 1000 / SR}ms")
                                trimLastMin = -1; trimWinMin = Int.MAX_VALUE; trimWinT = nowRd
                            }
                        }
                    }
                    var pk = 0
                    for (i in 0 until hop) { fxBuf[i] = if (i < k) ext[i] / 32768f else 0f; if (i < k) pk = maxOf(pk, kotlin.math.abs(ext[i].toInt())) }
                    if (fadeInNext && k > 0) { for (i in 0 until k) fxBuf[i] *= rampIn[i]; fadeInNext = false }
                    if (joinNext && k > 0) {
                        val n = minOf(k, declickN)
                        for (j in 0 until n) { val a = (j + 1f) / (n + 1); fxBuf[j] = lastExt * (1f - a) + fxBuf[j] * a }
                        joinNext = false
                    }
                    if (joinArm) joinNext = true
                    if (k < hop) {
                        val a = if (k > 0) fxBuf[k - 1] else lastExt
                        if (a != 0f) { val n = minOf(hop - k, declickN); for (j in 0 until n) fxBuf[k + j] = a * (n - 1 - j) / n }
                    }
                    if (linkRx) {
                        // round7 N6: top up comfort noise on breaks / re-pre-buffering (by the recent received noise floor, -72~-50 dBFS), never pure silence, reducing AGC / denoising flutter in the peer's VoIP
                        if (k == hop) {
                            var e2 = 0.0; for (i in 0 until hop) { val x = ext[i] / 32768.0; e2 += x * x }
                            val db = (10 * Math.log10(e2 / hop + 1e-12)).toFloat()
                            cnFloorDb = if (db < cnFloorDb) maxOf(db, cnFloorDb - 3f) else minOf(db, cnFloorDb + 0.05f)
                            cnRun = 0
                        } else if (rxEverPrimed) {
                            val amp = Math.pow(10.0, cnFloorDb.coerceIn(-72f, -50f) / 20.0).toFloat() * 1.7f
                            for (i in k until hop) {
                                cnLp += 0.35f * ((cnRnd.nextFloat() * 2f - 1f) - cnLp)
                                val fin = if (cnRun < declickN) (cnRun + 1f) / declickN else 1f
                                fxBuf[i] += cnLp * amp * fin; cnRun++
                            }
                            cnSamples += hop - k
                        }
                    }
                    lastExt = fxBuf[hop - 1]
                    if (pk > VOICED_PEAK) lastVoicedNs = System.nanoTime()
                    applyMicMute(fxBuf, hop)
                    fx.process(fxBuf, hop); voiceTap(fxBuf, hop); mixSfx(fxBuf, hop)
                    for (i in 0 until hop) {
                        var v = (fxBuf[i] * 32767f).toInt().coerceIn(-32768, 32767)
                        if (v == 0) v = rnd.nextInt(5) - 2
                        tapBuf[i] = v.toShort()
                        val lo = (v and 0xff).toByte(); val hi = ((v shr 8) and 0xff).toByte()
                        val o = i * FRAME_BYTES
                        outBytes[o] = lo; outBytes[o + 1] = hi; outBytes[o + 2] = lo; outBytes[o + 3] = hi
                    }
                    if (linkTap) linkRing.write(if (linkTapMic && micMuted) muteZeros(hop) else if (linkTapMic) mic else tapBuf, 0, hop)
                    val tw0 = System.nanoTime()
                    if (!writeOutLive(outBytes, tapBuf)) break
                    wrMax = maxOf(wrMax, System.nanoTime() - tw0)
                    val now = System.nanoTime()
                    if (linkRx) rxMinFrames += hop
                    if (now - statT >= 1_000_000_000L) secStat(now)
                    // round7 N6: link-receive consumption-rate measurement once per minute (actually injected writes / wall clock)
                    if (linkRx && now - rxMinT >= 60_000_000_000L) {
                        val wallMs = (now - rxMinT) / 1_000_000
                        val dropMs = (liveDropSamples - rxMinDrop0) * 1000 / SR
                        val wrMs = rxMinFrames * 1000 / SR - dropMs
                        val rs = rxRate
                        slog('I', "Link reception: over the last ${wallMs / 1000}s injection wrote ${wrMs}ms / wall clock ${wallMs}ms = ${"%.3f".format(wrMs.toDouble() / wallMs)}; " +
                            "Monotonic clock re-based ${rxResync - rxMinResync} times, skipped ${(rxSkipNs - rxMinSkipNs) / 1_000_000}ms; unwritable dropped ${dropMs}ms; burst trimming ${(rxTrimS - rxMinTrimS) * 1000 / SR}ms; " +
                            "underruns ${underruns - rxMinUnder0} times, comfort noise ${cnSamples * 1000 / SR}ms; current catch-up ${"%.3f".format(rs.ratio)} (input ${rs.consumedIn * 1000 / SR}ms → output ${rs.produced * 1000 / SR}ms)")
                        rxMinT = now; rxMinFrames = 0; rxMinDrop0 = liveDropSamples; rxMinUnder0 = underruns; rxMinResync = rxResync; rxMinSkipNs = rxSkipNs; rxMinTrimS = rxTrimS; cnSamples = 0
                    }
                    continue
                }
                var e = 0.0
                val ratio = Math.pow(2.0, liveSemis / 12.0).toFloat()
                for (i in 0 until hop) {
                    val x0 = inBuf[i] / 32768f
                    e += x0 * x0   // Levels (for detection) still come from the raw microphone
                    val x = mic[i] / 32768f
                    fxBuf[i] = if (ratio == 1f) x else shifter.process(x, ratio)
                }
                applyMicMute(fxBuf, hop)
                fx.process(fxBuf, hop); voiceTap(fxBuf, hop); mixSfx(fxBuf, hop)
                for (i in 0 until hop) {
                    val y = fxBuf[i]
                    // Faint dither, avoiding whole stretches of pure 0 (WeChat judges that a recording anomaly)
                    var v = (y * 32767f).toInt().coerceIn(-32768, 32767)
                    if (v == 0) v = rnd.nextInt(5) - 2
                    tapBuf[i] = v.toShort()
                    val lo = (v and 0xff).toByte(); val hi = ((v shr 8) and 0xff).toByte()
                    val o = i * FRAME_BYTES
                    outBytes[o] = lo; outBytes[o + 1] = hi; outBytes[o + 2] = lo; outBytes[o + 3] = hi
                }
                if (linkTap) linkRing.write(tapBuf, 0, hop)
                liveLevelDb = (10 * Math.log10(e / hop + 1e-12)).toFloat()
                liveFrames++
                val tw1 = System.nanoTime()
                if (!writeOutLive(outBytes, tapBuf)) break
                wrMax = maxOf(wrMax, System.nanoTime() - tw1)
                // round7 N13: ordinary voice change previously had no per-second stats at all (half-pitch 0 / target mic not open / injection not taken were invisible)
                val nowN = System.nanoTime()
                if (nowN - statT >= 1_000_000_000L) secStat(nowN)
            }
        } catch (t: Throwable) {
            if (t is OutOfMemoryError && running) {
                oomRestart = true
                slog('E', "liveLoop out of memory (heap ${heapLine()}): ${t.message}")
            } else {
                lastError = describe(t)
                slog('E', "liveLoop", t)
            }
        } finally {
            curRec = null
            a11yThread?.interrupt(); a11yThread = null
            if (a11yOn) a11yBoost(false)
            watchdog?.interrupt()
            runCatching { rec?.stop() }
            runCatching { aec?.release() }; runCatching { ns?.release() }; aec = null; ns = null; sysAecOn = false
            if (softAec?.ready == true) runCatching { aecReport("at stop") }
            runCatching { softAec?.release() }; softAec = null; aecPrevRef.clear(); aecDuck.reset()
            runCatching { rec?.release() }
            btRestore("Voice changing stopped")
            if (running && !oomRestart) disarm("live-end")
        }
    }

    // ------------------------------------------------------------ injection track

    /** A method that has built successfully in this process (manual-LL / manual-NO / src), preferred next time */
    @Volatile private var trackWay: String? = null
    @Volatile private var lastTrackErr = ""

    /**
     * Build the injection track. Two methods:
     *  - src: AudioPolicy.createAudioTrackSource(mix). Internally it builds the AudioTrack without a Context,
     *    and on Android 17 (measured on OnePlus PMS110 and Redmi 24117RK2CC) that throws Cannot create AudioTrack in the shell process.
     *  - manual: build by hand following createAudioTrackSource, but with a Context (AudioTrack.Builder.setContext, API 34+):
     *    public setUsage(USAGE_VIRTUAL_SOURCE) + addTag("addr=<mix registration>"), format taken from the mix,
     *    buffer max(minBuf, 2×10ms), LOW_LATENCY first then NONE (idea from SR-Voiceover-Roulette, MIT).
     *    Reflective setSystemUsage(VIRTUAL_SOURCE) reports Invalid system usage 15 on Android 17, so use public setUsage.
     * Android 17+ tries manual before src; 34–36 tries src (original behavior) before manual; older versions have src only.
     */
    private fun newInjectTrack(pol: Any, mix: Any): AudioTrack? {
        lastTrackErr = ""
        val ways = ArrayList<String>()
        val manualOk = Build.VERSION.SDK_INT >= 34
        if (Build.VERSION.SDK_INT >= 37) { if (manualOk) ways += listOf("manual-LL", "manual-NO"); ways += "src" }
        else { ways += "src"; if (manualOk) ways += listOf("manual-LL", "manual-NO") }
        trackWay?.let { w -> if (ways.remove(w)) ways.add(0, w) }
        val errs = ArrayList<String>()
        for (w in ways) {
            val t = runCatching { if (w == "src") srcTrack(pol, mix) else manualTrack(mix, w == "manual-LL") }
                .onFailure { errs += "$w: ${describe(it)}" }.getOrNull()
            if (t != null && t.state == AudioTrack.STATE_INITIALIZED) {
                if (trackWay != w) slog('I', "Injection track creation method: $w" + if (errs.isEmpty()) "" else " (previously failed: ${errs.joinToString("; ")})")
                trackWay = w
                return t
            }
            if (t != null) { errs += "$w: state=${t.state}"; runCatching { t.release() } }
        }
        lastTrackErr = errs.joinToString("；")
        slog('E', "Failed to create injection track: $lastTrackErr")
        return null
    }

    /** getRegistration / setContext go through reflection; open up hidden APIs for safety (the shell process generally does not restrict them anyway) */
    private val hiddenApiOnce by lazy {
        runCatching {
            val vm = Class.forName("dalvik.system.VMRuntime")
            val rt = vm.getMethod("getRuntime").invoke(null)
            vm.getMethod("setHiddenApiExemptions", Array<String>::class.java).invoke(rt, arrayOf("L"))
        }
        Unit
    }

    private fun srcTrack(pol: Any, mix: Any): AudioTrack? {
        val polCls = Class.forName("android.media.audiopolicy.AudioPolicy")
        val mixCls = Class.forName("android.media.audiopolicy.AudioMix")
        return polCls.getMethod("createAudioTrackSource", mixCls).invoke(pol, mix) as AudioTrack?
    }

    private fun manualTrack(mix: Any, lowLatency: Boolean): AudioTrack {
        val c = shellCtx ?: throw IllegalStateException("No Context")
        hiddenApiOnce
        val mixCls = Class.forName("android.media.audiopolicy.AudioMix")
        val reg = mixCls.getMethod("getRegistration").invoke(mix) as String?
        if (reg.isNullOrEmpty()) throw IllegalStateException("No mix registration available")
        val mf = mixCls.getMethod("getFormat").invoke(mix) as AudioFormat
        val ch = if (mf.channelCount == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val tf = AudioFormat.Builder().setSampleRate(mf.sampleRate).setChannelMask(ch).setEncoding(mf.encoding).build()
        val ab = android.media.AudioAttributes.Builder().setUsage(USAGE_VIRTUAL_SOURCE)
        android.media.AudioAttributes.Builder::class.java.getMethod("addTag", String::class.java)
            .invoke(ab, if (reg.startsWith("addr=")) reg else "addr=$reg")
        val minBuf = AudioTrack.getMinBufferSize(tf.sampleRate, ch, tf.encoding)
        val bps = if (tf.encoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
        val buf = maxOf(minBuf, tf.sampleRate / 100 * (if (ch == AudioFormat.CHANNEL_OUT_MONO) 1 else 2) * bps * 2)
        val b = AudioTrack.Builder().setAudioAttributes(ab.build()).setAudioFormat(tf)
            .setBufferSizeInBytes(buf).setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(if (lowLatency) AudioTrack.PERFORMANCE_MODE_LOW_LATENCY else AudioTrack.PERFORMANCE_MODE_NONE)
        AudioTrack.Builder::class.java.getMethod("setContext", Context::class.java).invoke(b, c)
        return b.build()
    }

    // ---- round7 N3: "stuck → rebuild injection track" after a game takeover is done synchronously in the injection thread, and new AudioTrack blocks about 9 s before throwing
    // Cannot create AudioTrack (League of Legends Mobile log: a 10 s break every time). Changed to building the track on a background thread with a 1.5 s limit; on timeout / failure, re-register the injection policy directly.
    // When the foreground is a game, or track building has failed / timed out within 60 s, re-register directly on the first stuck instead of rebuilding the track.
    /** A background injection-track rebuild is in progress: injection writes in this period are dropped directly (voice change does not end) */
    @Volatile private var trackRebuilding = false
    /** +1 per background rebuild; a track that completes late after a timeout abandonment is voided by generation */
    @Volatile private var trackGen = 0
    /** Time of the most recent track-build failure / timeout (0 = none) */
    @Volatile private var trackFailNs = 0L
    private val TRACK_REBUILD_WAIT_MS = 1500L

    /** Whether the foreground app is a game (app category = game, or a known audio-taking-over game package) */
    private fun fgGame(): String? = runCatching {
        val pkg = fgPkg().takeIf { it != "?" && it.isNotBlank() } ?: return null
        if (pkg in KNOWN_GAMES) return pkg
        val ai = shellCtx?.packageManager?.getApplicationInfo(pkg, 0) ?: return null
        @Suppress("DEPRECATION")
        if ((Build.VERSION.SDK_INT >= 26 && ai.category == android.content.pm.ApplicationInfo.CATEGORY_GAME) || (ai.flags and android.content.pm.ApplicationInfo.FLAG_IS_GAME) != 0) pkg else null
    }.getOrNull()
    private val KNOWN_GAMES = setOf("com.tencent.lolm", "com.tencent.tmgp.sgame", "com.tencent.tmgp.pubgmhd", "com.tencent.ig", "com.tencent.tmgp.cf",
        "com.tencent.tmgp.speedmobile", "com.miHoYo.Yuanshen", "com.miHoYo.hkrpg", "com.netease.party", "com.netease.dwrg", "com.tencent.jkchess")

    /**
     * Rebuild the injection track on a background thread, waiting at most [waitMs]: returns true when built; false on failure / timeout (the timed-out attempt, if it completes late, is also voided and released).
     * The caller is in the injection thread; during the wait [trackRebuilding] is true and writes are dropped directly.
     */
    private fun rebuildTrackTimed(waitMs: Long): Boolean {
        val pol = policy ?: return false
        val mix = mixObj ?: return false
        val g = ++trackGen
        trackRebuilding = true
        runCatching { track?.stop() }; runCatching { track?.release() }; track = null
        val done = java.util.concurrent.CountDownLatch(1)
        val ok = java.util.concurrent.atomic.AtomicBoolean(false)
        val t0 = System.nanoTime()
        Thread({
            try {
                val t = runCatching { newInjectTrack(pol, mix) }.getOrNull()
                val late = g != trackGen || !running || policy !== pol
                if (t == null || t.state != AudioTrack.STATE_INITIALIZED || late) {
                    runCatching { t?.release() }
                    if (late && t != null) slog('W', "Injection track created late (${(System.nanoTime() - t0) / 1_000_000}ms, already re-taking over), releasing")
                } else { t.play(); track = t; ok.set(true) }
            } finally { done.countDown() }
        }, "micmask-track-rebuild").apply { isDaemon = true; start() }
        val inTime = runCatching { done.await(waitMs, java.util.concurrent.TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (!inTime) { trackGen++; slog('W', "Injection track rebuild ${waitMs}ms did not finish (system stuck creating the track), giving up waiting") }
        trackRebuilding = false
        if (ok.get()) { slog('W', "Injection track rebuilt (${(System.nanoTime() - t0) / 1_000_000}ms)"); return true }
        trackFailNs = System.nanoTime()
        return false
    }

    /** When the injection track goes invalid (system audio service restart, etc.), rebuild one from the same policy; returns false on failure */
    private fun rebuildTrack(): Boolean = runCatching {
        val pol = policy ?: return false
        val mix = mixObj ?: return false
        runCatching { track?.stop() }; runCatching { track?.release() }
        val t = newInjectTrack(pol, mix)
        if (t == null || t.state != AudioTrack.STATE_INITIALIZED) { runCatching { t?.release() }; track = null; false }
        else { t.play(); track = t; slog('W', "Injection track rebuilt"); true }
    }.getOrElse { slog('W', "Injection track rebuild failed", it); false }

    // ---- phone15: call takeover v2 (Douyin push-to-talk)
    /**
     * Package names of target apps that open their mic themselves (start recording after entering call mode without waiting for us to withdraw injection). Seeds + runtime learning, stored in self_open.txt under the model directory.
     * Learning condition: in call mode, injection policy present, not withdrawing (cycling=false), the target starts recording.
     */
    private val selfOpeners: MutableSet<String> by lazy {
        val f = java.io.File(MODEL_DIR, "self_open.txt")
        java.util.Collections.synchronizedSet(LinkedHashSet<String>(SELF_OPEN_SEED).apply {
            runCatching { if (f.isFile) f.readLines().map { it.trim() }.filter { it.isNotEmpty() && it.length < 200 }.take(50).forEach { add(it) } }
        })
    }
    /** Package name of the target app currently recording (excluding ourselves); empty when unavailable */
    private fun recordingTargets(): List<Pair<Int, String>> = runCatching {
        val list = am?.activeRecordingConfigurations ?: return emptyList()
        val c = android.media.AudioRecordingConfiguration::class.java
        val gu = c.getMethod("getClientUid")
        val pm = shellCtx?.packageManager
        list.mapNotNull { r ->
            val u = gu.invoke(r) as Int
            if (u < 10000 || u == callerUid || u == Process.myUid() || u == ShellAudioRecord.REC_UID || telephonyRec(r)) return@mapNotNull null
            if (!scopeAll && u !in targetUids) return@mapNotNull null
            val pkg = (runCatching { c.getMethod("getClientPackageName").invoke(r) as String? }.getOrNull()) ?: runCatching { pm?.getNameForUid(u) }.getOrNull()
                ?: targetAppPkgs[CloneUids.appId(u)] ?: ""
            u to pkg.substringBefore(':')
        }
    }.getOrDefault(emptyList())
    /** Whether the foreground target is known to open its mic itself (foreground judgment goes through binder, called only when needed) */
    private fun fgSelfOpener(): String? = runCatching { fgTarget()?.takeIf { it in selfOpeners } }.getOrNull()
    /** Record "the target opened its mic itself": with learn=true, add the package name to selfOpeners and persist it */
    private fun noteSelfOpen(why: String, learn: Boolean) {
        if (!learn) return
        for ((_, pkg) in recordingTargets()) {
            if (pkg.isEmpty() || pkg in selfOpeners) continue
            selfOpeners += pkg
            runCatching { java.io.File(MODEL_DIR, "self_open.txt").writeText(selfOpeners.joinToString("\n")) }
            slog('I', "Call takeover: remembered $pkg opens its mic itself after entering a call ($why); will not withdraw injection first in future")
        }
    }

    /**
     * phone15: injection "channel leak" detection + quick re-takeover.
     * old-dy log (vivo V2329A, Douyin src=7): shell also records the real mic with src=7 (call / echo cancellation), and both VOICE_COMMUNICATION streams share one input stream,
     *  - Douyin opens its mic with the injection policy already registered → both streams are routed to the injection channel (device=25 REMOTE_SUBMIX): shell records its own injected output (loopback) and voice change is "ineffective";
     *  - Douyin opens its mic with the policy withdrawn → both are on the body mic (device=15) and Douyin records the original voice; re-registering the policy afterwards → Douyin=25, shell=15, normal (the 18:03:04 case).
     * So: target recording while shell itself is routed into the injection channel, or (in call mode) the target still on the real mic → re-register the policy once immediately (build new first, then remove old,
     * writes switch to the new track midway and only silence — not the original voice — remains in the old channel; fall back to remove-then-build only if building the new one fails). At most 2 times per target mic-open, at least 1.5 s apart.
     * (Inferred: AudioPolicyManager re-evaluates routing of already-recording clients only when policies are registered/unregistered; with a shared same-source input, the later-opened stream decides the whole input's device)
     */
    @Volatile private var retakeCount = 0
    @Volatile private var retakeLastNs = 0L
    private fun routeCheck(inCall: Boolean, ownRec: android.media.AudioRecord?) {
        if (policy == null || cycling || !running) return
        val now = System.nanoTime()
        val all = runCatching { am?.activeRecordingConfigurations }.getOrNull() ?: return
        val tg = runCatching {
            val gu = android.media.AudioRecordingConfiguration::class.java.getMethod("getClientUid")
            all.filter { val u = gu.invoke(it) as Int; u >= 10000 && u != callerUid && u != Process.myUid() && u != ShellAudioRecord.REC_UID && (scopeAll || u in targetUids) && !telephonyRec(it) }
        }.getOrNull() ?: return
        if (tg.isEmpty()) return
        val sub = android.media.AudioDeviceInfo.TYPE_REMOTE_SUBMIX
        val realMic = setOf(android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC, android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET,
            android.media.AudioDeviceInfo.TYPE_USB_HEADSET, android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO, 26)
        // round7 N5: routedDevice may be unavailable on recordings built with "compatible recording" (native_setup) → use the device of this local session from the system recording list
        val ownDev = runCatching { ownRec?.routedDevice?.type }.getOrNull()
            ?: ownRec?.let { r -> runCatching { all.firstOrNull { it.clientAudioSessionId == r.audioSessionId }?.audioDevice?.type }.getOrNull() }
        val tgOnMic = tg.any { runCatching { it.audioDevice?.type }.getOrNull() in realMic }
        // alpha.18: local recording routed into the injection channel = local and target both use source 7 (call), sharing one VOIP_TX input (AOSP 14 AudioPolicyManager::getInputForDevice:
        // when that input configuration cannot open a new stream, reuse the already-recording input), and the whole input's device is decided by the highest-priority client (the target) → injection device 25.
        // Re-registering the policy cannot fix it (old-dy / douyin-silent2 measured: grabbing once per 1.5 s, the target repeatedly re-routed, Douyin recorded 6 s and playback kept only about 2 s),
        // so rebuild only the local recording and switch away from source 7 instead (without touching the injection policy or track); fall back to policy re-registration only when the local side is no longer source 7 yet still leaks (at most 2 times per target mic-open)
        if (ownRec != null && liveSource == android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION && ownLoopReq == 0 &&
            (ownDev == sub || (voipShareKnown() && tg.any { it.clientAudioSource == android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION }))) {
            if (now - ownLoopLastNs >= 1_500_000_000L) {
                ownLoopLastNs = now; ownLoopTries++
                ownLoopReq = if (ownDev == sub) 1 else 2
            }
            return
        }
        // round7 N5: a local side not on source 7 (e.g. vivo + compatible recording + raw mic src=1) can also share an input with the target and be routed into the injection channel together (device 25).
        // First rebuild only the local recording with a different recording source from the target's (9 unprocessed → 6 voice recognition), and fall back to policy re-registration below only if it still leaks after switching
        if (ownRec != null && ownDev == sub && liveSource != android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION && !micShareGaveUp && ownLoopReq == 0) {
            if (now - ownLoopLastNs >= 1_500_000_000L) { ownLoopLastNs = now; ownLoopTries++; ownLoopReq = 3 }
            return
        }
        // round16 item 11 (vivo): 0.3 s after the local side switched away from the shared source 7, the target is still recording → re-register the policy once so the target reopens from the shared call input onto the injection channel.
        // Do not trust the device number the target reports (on a shared input, reporting 25 can still actually be on the body mic; Douyin's first clip was entirely original voice)
        val sr0 = shareRetakeNs
        if (vivoDev && sr0 != 0L && now - sr0 >= 300_000_000L) {
            shareRetakeNs = 0L
            if (now - sr0 <= 3_000_000_000L && retakeCount < 2) {
                retakeCount++; retakeLastNs = now; ownOnlyNs = 0L; ownOnlyLogged = true
                quickRetake("This device has switched away from the shared call input (source 7); the target [${tgDevs()}] is still on that input (the reported device number is unreliable); re-registering the injection policy so the target reopens onto the injection channel (attempt $retakeCount) ${recDetail()}")
                return
            }
        }
        // round8 P0-a (vivo): within 2 s after rebuilding only the local recording (source switch), the target (not silenced) was moved by the system to the real mic → re-take over immediately, not limited to calls
        // (selftest-silent 09:28:31: after the local source 1 → 9 rebuild, Douyin switched from device 25 to 15, audio mode 0, and alpha.19 took over only in calls → recorded the original voice)
        val oo = ownOnlyNs
        if (vivoDev && oo != 0L) {
            if (now - oo > 2_000_000_000L) ownOnlyNs = 0L
            else {
                if (!ownOnlyLogged && now - oo > 300_000_000L) { ownOnlyLogged = true; slog('I', "Target devices after source switch [$ownOnlyTgDev] → [${tgDevs()}] (uid:device, 25=injection channel, 15=body mic)") }
                val gs = android.media.AudioRecordingConfiguration::class.java.getMethod("isClientSilenced")
                val moved = tg.any { runCatching { it.audioDevice?.type }.getOrNull() in realMic && gs.invoke(it) != true }
                if (moved && retakeCount < 2) {
                    ownOnlyNs = 0L; ownOnlyLogged = true
                    retakeCount++; retakeLastNs = now
                    slog('I', "Target devices after source switch [$ownOnlyTgDev] → [${tgDevs()}]")
                    quickRetake("After the local rebuild the target was moved to the real mic (attempt $retakeCount) ${recDetail()}")
                    return
                }
            }
        }
        if (retakeCount >= 2 || now - retakeLastNs < 1_500_000_000L) return
        val why = when {
            ownDev == sub -> "This device's recording was routed into the injection channel (recording its own output); local recording source $liveSource is no longer a call source"
            inCall && tgOnMic -> "In a call, the target app is still on the real mic (not injected)"
            else -> return
        }
        retakeCount++; retakeLastNs = now
        quickRetake("$why ${recDetail()}")
    }
    /** Quick re-takeover: build the new policy + new injection track first and switch writes over, then remove the old policy; fall back to "remove then build" only when the new one cannot be built */
    private fun quickRetake(why: String) {
        if (cycling) return
        val c = shellCtx; val m = am
        if (c == null || m == null || !running) return
        val gen = armGen
        val t0 = System.nanoTime()
        slog('W', "Quick re-takeover: $why")
        val oldPol = policy; val oldTrack = track; val oldMix = mixObj
        policy = null   // A buildAndRegister failure unregisters() the current policy, so detach the old one first to avoid removing the wrong thing
        val err = runCatching { buildAndRegister(targetUids, c, m) }.getOrElse { describe(it) }
        if (err == null && gen == armGen && running) {
            // The new track is already on track; injection writes switch to the new channel immediately, and the old track / old policy are removed afterwards
            runCatching { Thread.sleep(30) }
            runCatching { oldTrack?.stop() }; runCatching { oldTrack?.release() }
            if (oldPol != null) runCatching {
                AudioManager::class.java.getMethod("unregisterAudioPolicy", Class.forName("android.media.audiopolicy.AudioPolicy")).invoke(m, oldPol)
            }.onFailure { slog('W', "Quick re-takeover: failed to withdraw the old policy", it) }
            slog('I', "Quick re-takeover done (create-then-withdraw, ${(System.nanoTime() - t0) / 1_000_000}ms)${recDetail()}")
            return
        }
        // Build-then-remove failing (system forbids duplicate registration of the same policy class, etc.): restore the old one, then go "remove → rebuild immediately"
        slog('W', "Quick re-takeover: create-then-withdraw failed (${err ?: "stopped"}); withdrawing then rebuilding immediately instead")
        if (policy != null && policy !== oldPol) unregister()
        policy = oldPol; track = oldTrack; mixObj = oldMix
        if (!running || gen != armGen) return
        cycling = true
        try {
            runCatching { track?.stop() }; runCatching { track?.release() }; track = null
            unregister()
            var e2: String? = null
            for (i in 0 until 3) {
                if (!running || gen != armGen) return
                e2 = buildAndRegister(targetUids, c, m)
                if (e2 == null) break
                unregister(); Thread.sleep(100)
            }
            if (e2 != null) { slog('E', "Quick re-takeover failed: $e2"); lastError = e2; running = false }
            else slog('I', "Quick re-takeover done (withdraw-then-rebuild, ${(System.nanoTime() - t0) / 1_000_000}ms)${recDetail()}")
        } finally { if (gen == armGen) cycling = false }
    }

    /** Re-taking over after call start (injection policy temporarily withdrawn); injection-track writes in this period are dropped directly */
    @Volatile private var cycling = false
    @Volatile private var armGen = 0

    /**
     * 2.1.1-alpha.3: start voice change before calling WeChat voice, on vivo V2415A WeChat's call recording (source 7) never appears and the peer hears nothing;
     * enabling voice change during a call is taken over within 1 s (measured). So when no other app recording is seen 2 s after entering call mode: withdraw the policy → wait for the peer to open its mic (≤3 s) → re-register.
     * Once per call only; on normal devices target recording appears as usual and this never triggers
     */
    private fun cyclePolicy(why: String? = null) {
        if (shmActive) return   // In-process supply has no policy to withdraw
        if (cycling) return
        cycling = true
        val gen = armGen
        Thread({
            try {
                slog('W', (why ?: "Entered call mode but still no target app recording seen") + " ${recDetail()}, withdrawing injection so the peer opens the mic first, then re-taking over")
                runCatching { track?.stop() }; runCatching { track?.release() }
                track = null
                unregister()
                val t0 = System.nanoTime()
                // phone15: polling 100 → 20 ms, waiting after seeing the peer open its mic 200 → 50 ms: during withdrawal the peer records the original voice, so re-attaching fast matters
                while (running && !appRecording() && System.nanoTime() - t0 < 3_000_000_000L) Thread.sleep(20)
                val seen = appRecording()
                if (seen) noteSelfOpen("Mic opened after withdrawal", learn = false)
                Thread.sleep(50)
                if (!running || gen != armGen) return@Thread
                val c = shellCtx; val m = am
                // alpha.9: registration failure no longer ends voice change immediately; retry 2 times at 0.3 s intervals (audio injected during withdrawal is dropped, so re-attaching fast matters)
                var err: String? = null
                for (i in 0 until 3) {
                    if (!running || gen != armGen) return@Thread
                    err = if (c == null || m == null) "No Context" else buildAndRegister(targetUids, c, m)
                    if (err == null) break
                    slog('W', "Re-takeover attempt ${i + 1} failed: $err")
                    unregister()
                    Thread.sleep(300)
                }
                if (err != null) { slog('E', "Re-takeover failed: $err"); lastError = err; running = false }
                else slog('I', "Re-took over (withdrew for ${(System.nanoTime() - t0) / 1_000_000}ms, ${if (seen) "peer already on mic" else "still no peer recording seen"})${recDetail()}")
            } catch (t: Throwable) { slog('E', "Re-takeover error", t) } finally { if (gen == armGen) cycling = false }
        }, "micmask-recycle").apply { isDaemon = true; start() }
    }

    // ---- in-process supply: check the reader side (target app process) once per second, log connect / disconnect as I, and details every 5 s (M)
    private val shmSeen = HashMap<Int, String>()
    private var shmIdleSec = 0
    private var shmIdleWarned = false
    private var shmTick = 0
    private fun shmReport(targetRecs: Int) = runCatching {
        val cs = ShmSink.consumers()
        val now = cs.filter { it.alive }.associateBy { it.pid }
        for ((pid, c) in now) if (pid !in shmSeen) slog('I', "Feed: ${c.pkg} joined (pid $pid, ${c.stageText()}, hook=${c.hooks()}${if (c.error != 0) ", err=${c.error}" else ""})")
        for ((pid, pkg) in shmSeen) if (pid !in now) slog('I', "Feed: $pkg (pid $pid) has exited")
        shmSeen.clear(); for ((pid, c) in now) shmSeen[pid] = c.pkg
        val reading = cs.any { it.alive && it.lastReadAgoMs in 0..1500 }
        // round10 P1: find targets by uid that are "recording but no process of the same uid reads shared audio" (the case when the main process started before the allowlist took effect), name the package and put it on the UI status line
        val servedUids = cs.filter { it.alive && it.lastReadAgoMs in 0..1500 }.map { it.uid }.toSet()
        val unserved = if (targetRecs > 0) recordingTargets().filter { it.first !in servedUids } else emptyList()
        if (targetRecs > 0 && (!reading || unserved.isNotEmpty())) {
            if (++shmIdleSec >= 5 && !shmIdleWarned) {
                shmIdleWarned = true
                val who = unserved.distinct().joinToString("、") { "${it.second.ifEmpty { "?" }}(uid ${it.first})" }.ifEmpty { "?" }
                slog('W', "Feed: $who is recording but has not read shared audio for ${shmIdleSec}s${recDetail()} — it is not in the module whitelist, started before the whitelist took effect (restart the app: Settings › In-process feed target apps can restart it in one tap), or Zygisk is not in effect; joined processes: " +
                    cs.joinToString("; ") { it.line() }.ifEmpty { "none" })
                val pk = unserved.map { it.second }.filter { it.isNotEmpty() }.distinct()
                if (pk.isNotEmpty()) micHint = ZYG_HINT_PREFIX + pk.joinToString(", ")
            }
        } else {
            shmIdleSec = 0
            if (reading && unserved.isEmpty()) { shmIdleWarned = false; if (micHint.startsWith(ZYG_HINT_PREFIX)) micHint = "" }
        }
        if (++shmTick >= 5) { shmTick = 0; cs.filter { it.alive }.forEach { slog('M', "Feed ${it.line()}") } }
    }.onFailure { slog('W', "Failed to read feed status: ${it.message}") }

    /** Write the injection track; on write failure rebuild once and write again, still failing returns false (ends voice change) */
    private fun writeOut(b: ByteArray): Boolean {
        if (cycling) return true
        var t = track ?: return cycling
        var w = t.write(b, 0, b.size)
        if (w < 0 && cycling) return true
        if (w < 0) {
            slog('W', "AudioTrack.write=$w, trying to rebuild the injection track")
            if (!rebuildTrack()) { lastError = "AudioTrack.write=$w"; return false }
            t = track ?: return false
            w = t.write(b, 0, b.size)
            if (w < 0) { lastError = "AudioTrack.write=$w"; return false }
        }
        return true
    }

    // ---- live voice-change injection writes (2.1.1-alpha.6): non-blocking with timeout; rebuild the injection track when stuck
    /** Non-0 = start time of currently writing the injection track / rebuilding it (the watchdog uses this to distinguish "cannot write" from "cannot read") */
    @Volatile private var outBusySinceNs = 0L
    @Volatile private var wdWriteLogged = false
    /** Hint for the App status line (empty = none): non-empty while the injection channel is stuck */
    @Volatile private var outHint = ""
    /** Whether this voice-change session uses non-blocking writes; fall back to blocking writes (old behavior) when unsupported by the system */
    @Volatile private var nbWrite = true
    private var stallT0 = 0L
    private var stallDropBytes = 0L
    private var stallActT = 0L
    private var stallActs = 0
    private var stallSnapLogged = false

    // ---- round7 N11: while the target is not recording the system pauses consumption of the injection track (on-site uid=2000 usage=15 state=2), previously misjudged as "stuck" and rebuilt once per second
    /** Target recording count updated by the watchdog every 200 ms (-1 = unknown) */
    @Volatile private var tgtRecNow = -1
    /** Idle-discard start time (target not recording, injection not taken) / bytes dropped; 0 = not idle-dropping */
    private var idleT0 = 0L
    private var idleDropBytes = 0L
    /** Start of a continuously-full-write stretch inside a stuck segment (recovery hysteresis: continuously full for ≥ [STALL_RECOVER_NS] counts as recovered) */
    private var stallOkSince = 0L
    private val STALL_RECOVER_NS = 3_000_000_000L
    /** Samples dropped in this voice-change session because they could not be written into the injection track (mono sample count; stuck / idle / rebuilding all count) */
    @Volatile private var liveDropSamples = 0L

    /** Called at every live voice-change start */
    private fun resetLiveWrite() {
        nbWrite = true; stallT0 = 0L; stallDropBytes = 0L; stallActT = 0L; stallActs = 0; stallSnapLogged = false
        outBusySinceNs = 0L; wdWriteLogged = false; outHint = ""
        idleT0 = 0L; idleDropBytes = 0L; stallOkSince = 0L; tgtRecNow = -1
    }

    /**
     * Write the injection track (for live voice change): WRITE_NON_BLOCKING, brief polling when a write cannot finish, waiting at most [WRITE_WAIT_MS] per write;
     * still unfinished → drop the rest of this 10 ms, enter the "stuck" state (each subsequent write waits only [STALL_WAIT_MS], the main loop keeps running at the microphone cadence); any complete write exits the stuck state.
     * Stuck for over 1 s → record audio mode / current playback configurations / foreground app, rebuild the injection track; still stuck 3 s after a rebuild → re-register the injection policy (cyclePolicy);
     * rebuild again every 5 s after that. Log one line when writes recover. Returning false = ends voice change (same as legacy writeOut: write error and rebuild failed).
     * When non-blocking writes are unsupported (ERROR_BAD_VALUE / unsupported mode), this voice-change session falls back to blocking writes.
     */
    private fun writeOutLive(b: ByteArray, mono: ShortArray): Boolean {
        if (shmActive) { ShmSink.write(mono, 0, mono.size); return true }
        if (cycling || trackRebuilding) { liveDropSamples += b.size / FRAME_BYTES; return true }
        if (!nbWrite) {
            outBusySinceNs = System.nanoTime()
            try { return writeOut(b) } finally { outBusySinceNs = 0L }
        }
        var t = track ?: return cycling
        val t0 = System.nanoTime()
        val stalled = stallT0 != 0L
        val idle = tgtRecNow == 0
        // Target opened its mic and was idle-dropping before: the track holds pre-mic-open old audio → clear it before writing (the first sentence carries no old tail)
        if (!idle && idleT0 != 0L) {
            runCatching { t.pause(); t.flush(); t.play() }
            slog('I', "Target mic opened: idle ended (injection channel ${(t0 - idleT0) / 1_000_000}ms was not consumed; discarding ${idleDropBytes / FRAME_BYTES * 1000 / SR}ms, not counted as stuck), stale injection-track data cleared")
            idleT0 = 0L; idleDropBytes = 0L
        }
        val waitNs = (if (stalled || idle) STALL_WAIT_MS else WRITE_WAIT_MS) * 1_000_000L
        var off = 0
        outBusySinceNs = t0
        try {
            while (off < b.size) {
                val w = try { t.write(b, off, b.size - off, AudioTrack.WRITE_NON_BLOCKING) } catch (e: IllegalArgumentException) { AudioTrack.ERROR_BAD_VALUE }
                if (w < 0) {
                    if (cycling) return true
                    if (w == AudioTrack.ERROR_BAD_VALUE && off == 0) {
                        nbWrite = false
                        slog('W', "Injection track does not support non-blocking writes ($w); this voice-change session falls back to blocking writes")
                        return writeOut(b)
                    }
                    slog('W', "AudioTrack.write=$w, trying to rebuild the injection track")
                    if (!rebuildTrack()) { lastError = "AudioTrack.write=$w"; return false }
                    t = track ?: return false
                    continue
                }
                off += w
                if (off >= b.size) break
                if (System.nanoTime() - t0 >= waitNs) break
                java.util.concurrent.locks.LockSupport.parkNanos(1_000_000L)
            }
        } finally { outBusySinceNs = 0L }
        val now = System.nanoTime()
        if (off >= b.size) {
            if (stallT0 != 0L) {
                // Recovery hysteresis: a rebuilt track filling its buffer first would be mistaken for "recovered" (previously always the "1st time", rebuilding once per second); only 3 s of continuously-full writes count
                if (stallOkSince == 0L) stallOkSince = now
                if (now - stallOkSince >= STALL_RECOVER_NS) {
                    slog('I', "Injection write recovered: stuck for ${(stallOkSince - stallT0) / 1_000_000}ms, discarded ${stallDropBytes / FRAME_BYTES * 1000 / SR}ms of audio, handled $stallActs times (3 s of consecutive full writes)")
                    stallT0 = 0L; stallDropBytes = 0L; stallActs = 0; stallActT = 0L; stallSnapLogged = false; outHint = ""; stallOkSince = 0L
                }
            }
            return true
        }
        liveDropSamples += (b.size - off) / FRAME_BYTES
        if (idle) {
            // round7 N11: target not recording → the system not taking injected audio is normal idle: drop silently, do not record stuck, do not rebuild; any previous stuck segment is voided
            if (idleT0 == 0L) idleT0 = t0
            idleDropBytes += (b.size - off).toLong()
            if (stallT0 != 0L) { stallT0 = 0L; stallDropBytes = 0L; stallActs = 0; stallActT = 0L; stallSnapLogged = false; stallOkSince = 0L; outHint = "" }
            return true
        }
        // Not fully written: drop the rest
        stallOkSince = 0L
        if (stallT0 == 0L) stallT0 = t0
        stallDropBytes += (b.size - off).toLong()
        val dur = now - stallT0
        if (dur >= 1_000_000_000L) {
            if (!stallSnapLogged) {
                stallSnapLogged = true
                slog('W', "Injection write stuck for ${dur / 1_000_000}ms (injection track no longer consuming audio, not a mic problem): ${audioSnapshot()}")
            }
            val gap = if (stallActs == 0) 0L else 5_000_000_000L   // round7 N11: two handling attempts within the same stuck segment are at least 5 s apart
            if (now - stallActT >= gap) {
                stallActT = now; stallActs++
                outHint = "The injection channel stopped taking audio (maybe taken over by a game or the system); rebuilding"
                val game = if (stallActs == 1) fgGame() else null
                val recentFail = trackFailNs != 0L && now - trackFailNs < 60_000_000_000L
                if (stallActs == 2) {
                    slog('W', "Injection write stuck for ${dur / 1_000_000}ms, still stuck after rebuilding the injection track → re-registering the injection policy")
                    cyclePolicy("Injection write stuck; re-taking over after withdrawing injection")
                } else if (stallActs == 1 && (game != null || recentFail)) {
                    // round7 N3: game takeover / track building recently failed: rebuilding the track will probably block for a long time and then fail, so re-register directly
                    slog('W', "Injection write stuck for ${dur / 1_000_000}ms → re-registering the injection policy directly (${if (game != null) "foreground is a game $game" else "track creation failed within the last 60 s"}, skipping track rebuild)")
                    stallActs = 2
                    cyclePolicy("Injection write stuck (${if (game != null) "game takeover" else "track creation failed recently"}); re-taking over after withdrawing injection")
                } else {
                    slog('W', "Injection write stuck for ${dur / 1_000_000}ms → rebuilding the injection track (attempt $stallActs, background timeout ${TRACK_REBUILD_WAIT_MS}ms)")
                    outBusySinceNs = now
                    val ok = try { rebuildTrackTimed(TRACK_REBUILD_WAIT_MS) } finally { outBusySinceNs = 0L }
                    if (!ok) { slog('W', "Injection track rebuild failed / timed out → re-registering the injection policy"); cyclePolicy("Injection track rebuild failed; re-taking over after withdrawing injection") }
                }
            }
        }
        return true
    }

    /** Scene snapshot while stuck: audio mode, current playback configurations (usage/uid/state), recording sessions, foreground app */
    private fun audioSnapshot(): String = runCatching {
        val m = am ?: return@runCatching ""
        val mode = runCatching { m.mode }.getOrDefault(-99)
        val pc = android.media.AudioPlaybackConfiguration::class.java
        fun g(o: Any, n: String) = runCatching { pc.getMethod(n).invoke(o) }.getOrNull()
        val plays = runCatching {
            m.activePlaybackConfigurations.take(12).joinToString(prefix = "[", postfix = "]") { c ->
                val a = c.audioAttributes
                "uid=${g(c, "getClientUid")} usage=${a.usage} content=${a.contentType} state=${g(c, "getPlayerState")} type=${g(c, "getPlayerType")}"
            }
        }.getOrDefault("?")
        " mode=$mode plays=$plays recording=${recDetail()} foreground=${fgPkg()} injection=${trackWay ?: "?"}"
    }.getOrDefault("")

    @Synchronized
    private fun disarm(why: String) {
        if (!running && policy == null && !shmActive) return
        running = false
        setMonitor(false)
        synchronized(capLock) { capturePreview?.finish("cancelled"); capturePreview = null; previewOrigin = null }
        sfx = null
        if (micMuted) setMicMute(false, "auto-reset when voice changing stops")
        muteG = 1f
        slog('I', "DISARM ($why)")
        clearSessionTier("Voice changing stopped")
        micHint = ""
        startSeq.incrementAndGet()   // exitstuck: void queued / loading inference starts still pending (stopped during a model reload; even after loading finishes it will not start)
        engine?.stop()
        val w = worker
        worker = null
        if (w != null && w !== Thread.currentThread()) runCatching { w.join(500) }
        runCatching { track?.stop() }
        runCatching { track?.release() }
        track = null
        if (shmActive) { ShmSink.close(); shmActive = false; slog('I', "In-process feed stopped (target app switched back to the real mic)") }
        unregister()
        phase = "IDLE"
    }

    /** On injection failure, write system-audio-related logcat and audio-hardening state into the log (only shell can read audioserver's logs) */
    private var diagDumped = 0
    private fun dumpAudioDiag() {
        if (diagDumped >= 2) return
        diagDumped++
        fun run(vararg cmd: String, max: Int): List<String> = runCatching {
            val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readLines()
            p.waitFor(); out.takeLast(max)
        }.getOrElse { listOf("(${cmd.joinToString(" ")} failed: ${it.message})") }
        val re = Regex("AudioFlinger|AudioPolicy|APM_|AudioTrack|AudioHardening|audio_hw|AudioSystem|MicMask", RegexOption.IGNORE_CASE)
        val lc = run("logcat", "-d", "-v", "threadtime", "-t", "1500", max = 1500).filter { re.containsMatchIn(it) }.takeLast(80)
        slog('W', "System audio diagnostics (on injection failure): sdk=${Build.VERSION.SDK_INT} related logcat ${lc.size} lines\n" + lc.joinToString("\n"))
        if (Build.VERSION.SDK_INT >= 37) {
            val hd = run("sh", "-c", "dumpsys audio | grep -i -m 20 -E 'hardening|AudioHardening'", max = 20)
            slog('W', "Audio hardening status (Android 17):\n" + hd.joinToString("\n"))
        }
    }

    private fun unregister() {
        val p = policy ?: return
        policy = null
        runCatching {
            val polCls = Class.forName("android.media.audiopolicy.AudioPolicy")
            AudioManager::class.java.getMethod("unregisterAudioPolicy", polCls).invoke(am, p)
        }.onFailure { slog('W', "unregisterAudioPolicy failed", it) }
    }

    /** Whether the target uid is recording right now (the shell process can see clientUid) */
    /** Recording count of other apps (excluding shell itself and MicMask; when the system hides uids, everything must be counted) */
    /** All current recording sessions: uid, package name, recording source, whether silenced by the system (for investigating QQ's "microphone has no audio" hint) */
    private fun recDetail(): String = runCatching {
        val list = am?.activeRecordingConfigurations ?: return ""
        val c = android.media.AudioRecordingConfiguration::class.java
        fun g(o: Any, m: String) = runCatching { c.getMethod(m).invoke(o) }.getOrNull()
        val pm = shellCtx?.packageManager
        list.joinToString(prefix = "[", postfix = "]") { r ->
            val uid = g(r, "getClientUid") as? Int ?: -1
            val pkg = g(r, "getClientPackageName") ?: runCatching { pm?.getNameForUid(uid) }.getOrNull()
            "uid=$uid $pkg src=${g(r, "getClientAudioSource")} silenced=${g(r, "isClientSilenced")} device=${(g(r, "getAudioDevice") as? android.media.AudioDeviceInfo)?.type}"
        }
    }.getOrDefault("")

    private fun recCount(): Int = runCatching {
        val list = am?.activeRecordingConfigurations ?: return 0
        val getUid = android.media.AudioRecordingConfiguration::class.java.getMethod("getClientUid")
        // round7 N15: manual targets count only ARMED uids (previously non-target recordings such as input methods also counted as "target recording" and even triggered "target mic-open" backlog trimming); when the system hides uids (-1), count them as before
        list.count { val u = getUid.invoke(it) as Int
            if (u == Process.myUid() || u == ShellAudioRecord.REC_UID || (u == callerUid && u >= 0) || telephonyRec(it)) false
            else if (!scopeAll && u >= 0) u in targetUids else true }
    }.getOrDefault(0)

    /**
     * Whether the target is recording. Prefer recognizing by uid; if the system hides uids (all -1),
     * fall back to: recording-session count increased after ARM, so treat that as the target starting to record.
     */
    private fun isTargetRecording(): Boolean {
        val m = am ?: return false
        return runCatching {
            val list = m.activeRecordingConfigurations
            val getUid = android.media.AudioRecordingConfiguration::class.java.getMethod("getClientUid")
            val us = list.map { getUid.invoke(it) as Int }
            when {
                scopeAll && us.any { it >= 10000 && it != callerUid } -> { trigger = "auto"; true }
                us.any { it in targetUids } -> { trigger = "uid"; true }
                us.none { it >= 10000 } && list.size > baseRecCount -> { trigger = "count"; true }
                else -> false
            }
        }.getOrDefault(false)
    }

    // ---- performance info (readable as shell identity from /proc/stat and thermal; unreadable from the App process on Android 8+) ----
    private var cpuPrevIdle = 0L; private var cpuPrevTotal = 0L
    private fun cpuPct(): Float = runCatching {
        val f = java.io.File("/proc/stat").bufferedReader().use { it.readLine() }.trim().split(Regex("\\s+")).drop(1).map { it.toLong() }
        val idle = f[3] + f.getOrElse(4) { 0 }; val total = f.sum()
        val di = idle - cpuPrevIdle; val dt = total - cpuPrevTotal
        cpuPrevIdle = idle; cpuPrevTotal = total
        if (dt <= 0) -1f else (100f * (dt - di) / dt)
    }.getOrDefault(-1f)
    /** CPU temperature for the floating window: only valid CPU/SoC sensors count (see [zoneTemp]); returns -1 when none */
    private fun cpuTemp(): Float = zoneTemp(cpuOnly = true)?.first ?: -1f

    // ---- temperature validity (2.1.1-alpha.9): TB323FU's thermal zones include cpu-hw-trip-0=105 (trip threshold) and pmih010x-ibat-lvl1=146 (current tier),
    // and taking the maximum over all zones previously bounced between 105/146. Now exclude threshold/tier nodes, accepting only −20~120 °C, and treat long-frozen high values as constants to exclude
    private val tempBadName = Regex("trip|lvl|limit|crit|ibat|vbat|ocp|bcl|thresh|shutdown|cdev", RegexOption.IGNORE_CASE)
    private val tempCpuName = Regex("cpu|soc|tsens|apc|cluster|gold|silver|prime|mtktscpu|aoss", RegexOption.IGNORE_CASE)
    private fun tempValid(name: String, c: Float): Boolean = c >= -20f && c <= 120f && c != 0f && !tempBadName.containsMatchIn(name)
    /** zone path → (last reading, consecutive unchanged count); ≥ 90 °C and completely unchanged 6 times in a row (about 1 minute) → treated as a constant */
    private val zoneSame = HashMap<String, Pair<Float, Int>>()
    /** Read thermal zones: prefer the maximum of CPU/SoC-class zones, else the maximum of other valid nodes (no fallback when cpuOnly); returns (°C, source name), null when no valid value */
    private fun zoneTemp(cpuOnly: Boolean = false): Pair<Float, String>? {
        fun rd(path: String) = runCatching { java.io.File(path).readText().trim() }.getOrNull()
        var cpu: Pair<Float, String>? = null; var other: Pair<Float, String>? = null
        java.io.File("/sys/class/thermal").listFiles { f -> f.name.startsWith("thermal_zone") }.orEmpty().forEach { z ->
            val raw = rd("${z.path}/temp")?.toFloatOrNull() ?: return@forEach
            val c = if (raw > 1000f || raw < -1000f) raw / 1000f else raw
            val name = rd("${z.path}/type") ?: z.name
            if (!tempValid(name, c)) return@forEach
            if (!cpuOnly) synchronized(zoneSame) {
                val prev = zoneSame[z.path]
                val n = if (prev != null && prev.first == c) prev.second + 1 else 0
                zoneSame[z.path] = c to n
                if (c >= 90f && n >= 6) return@forEach
            }
            if (tempCpuName.containsMatchIn(name)) { if (cpu == null || c > cpu!!.first) cpu = c to name }
            else if (other == null || c > other!!.first) other = c to name
        }
        return cpu ?: if (cpuOnly) null else other
    }
    private fun selfRssMb(): Int = runCatching {
        java.io.File("/proc/self/status").readLines().first { it.startsWith("VmRSS") }.filter { it.isDigit() }.toInt() / 1024
    }.getOrDefault(-1)

    private fun status(): String {
        val total = pcm.size
        val pos = playPos.coerceAtLeast(0)
        val mic = micRing.stats()
        val output = outRing.stats()
        return listOf(
            "phase=$phase",
            "uid=${Process.myUid()}/rec${ShellAudioRecord.REC_UID}",
            "perm=${if (hasRoutingPermission()) 1 else 0}",
            "sink=${if (shmActive) "shm" else "policy"}",
            "target=${if (scopeAll) "auto" else targetUids.joinToString(",")}",
            "trig=$trigger",
            "recs=${recCount()}",
            "seenRec=${if (targetSeenRecording) 1 else 0}",
            "pos=$pos",
            "total=$total",
            "live=${"%.0f".format(liveLevelDb)}dB/${liveFrames}",
            "ext=${if (liveExternal) 1 else 0}",
            "outBuf=${outRing.size()}",
            "under=$underruns",
            "eng=${engine?.takeIf { engineState == "Running" }?.stats() ?: engineState}",
            "bench=${engine?.benchSummary ?: ""}",
            "perf=${engine?.takeIf { engineState == "Running" }?.perf() ?: ""}",
            "gen=$engGen",
            "micQueued=${mic.queued}", "micLost=${mic.overwritten}", "pendingAudioSamples=${pendingAtMixer(mic, output)}",
            "engineBuild=${BuildConfig.VERSION_CODE}",
            "stuck=${if (engineStuck) 1 else 0}",
            "recPath=$recPath",
            "mic=$micHint",
            "echo=${if (echoFlag) 1 else 0}",
            "slow=${slowApps.statusValue()}",
            "note=${outHint.ifEmpty { if (tuneFocus != 0 && liveExternal) focus.note else "" }.ifEmpty { engine?.tierNote.orEmpty() }}",
            "muted=${if (micMuted) 1 else 0}",
            "mdir=${modelDirErr.orEmpty().replace('|', '/')}",
            "cal=$calStatus",
            "err=$lastError",
        ).joinToString("|")
    }

    private fun readAll(pfd: ParcelFileDescriptor): ByteArray =
        pfd.use { FileInputStream(it.fileDescriptor).use { s -> s.readBytes() } }

    private fun describe(t: Throwable): String {
        val c = generateSequence(t) { it.cause }.last()
        return "${c.javaClass.simpleName}: ${c.message ?: ""}"
    }

    /** Package name disguised as com.android.shell, matching uid 2000 (same approach as GameMicLab) */
    private class ShellContext(base: Context) : ContextWrapper(base) {
        private val isShell = ShellAudioRecord.REC_UID == 2000
        override fun getPackageName(): String = if (isShell) "com.android.shell" else super.getPackageName()
        override fun getOpPackageName(): String = if (isShell) "com.android.shell" else super.getOpPackageName()
        override fun getAttributionSource(): AttributionSource {
            if (!isShell || Build.VERSION.SDK_INT < 31) return super.getAttributionSource()
            return AttributionSource.Builder(ShellAudioRecord.REC_UID).setPackageName("com.android.shell").build()
        }
        override fun getApplicationContext(): Context = this
    }
}
