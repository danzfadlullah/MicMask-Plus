package com.taocrypt.micmask

/**
 * Per-voice config (draft in 2.1.4-alpha.3): the handful of "voice parameters" each voice remembers separately.
 * Pure logic, no Android dependency, no tr() call; JVM tests in app/src/test/.../VoiceCfgTest.kt.
 *
 * Storage (MainViewModel persists): in the main prefs "micmask", one key per voice [KEY_PREFIX]+voice id = JSON from [encode];
 * [KEY_ACTIVE] records which voice's config the global ai_* keys currently hold. The global ai_* keys remain the copy read at runtime (engine / shell arguments unchanged);
 * on voice switch the global values are first saved back to the old voice, then the new voice's config is written back to the globals.
 * Only the items listed here are stored per voice; profile tier, silence threshold, threads, vocoder, NPU, denoise, core pinning, scheduling diagnostics etc. stay global.
 */
data class VoiceTune(
    /** Pitch shift ai_semis (semitones) */
    val semis: Float = 0f,
    /** Formant ai_formant */
    val formant: Float = 0f,
    /** Formant algorithm ai_formant_algo: 0 PSOLA, 1 envelope (experimental) */
    val formantAlgo: Int = 0,
    /** Retrieval blend ai_index */
    val index: Float = 0.3f,
    /** Unvoiced-segment protection ai_protect (0.5 = off) */
    val protect: Float = 0.33f,
    /** Loudness follow ai_rms */
    val rms: Float = 0f,
    /** Output gain ai_gain (dB) */
    val gain: Float = 0f,
    /** F0 algorithm ai_f0: "rmvpe" / "fcpe" */
    val f0: String = "rmvpe",
    /** Phase lock ai_phase_lock */
    val phaseLock: Boolean = false,
) {
    /** Clamp to valid ranges (imported packs / old data are untrusted) */
    fun sane(): VoiceTune = copy(
        semis = fin(semis, 0f).coerceIn(-24f, 24f), formant = fin(formant, 0f).coerceIn(-6f, 6f), formantAlgo = formantAlgo.coerceIn(0, 1),
        index = fin(index, 0.3f).coerceIn(0f, 1f), protect = fin(protect, 0.33f).coerceIn(0f, 0.5f), rms = fin(rms, 0f).coerceIn(0f, 1f),
        gain = fin(gain, 0f).coerceIn(-24f, 24f), f0 = if (f0 == "fcpe") "fcpe" else "rmvpe")

    /** One-line log representation */
    fun logLine(): String = "pitch=${semis} formant=${formant} formant algo=${if (formantAlgo == 1) "envelope" else "PSOLA"} retrieval=$index " +
        "protection=${if (protect >= 0.5f) "off" else protect.toString()} loudness follow=$rms gain=${gain}dB pitch algo=${if (f0 == "fcpe") "FCPE" else "RMVPE"} phase lock=$phaseLock"

    private fun fin(v: Float, d: Float) = if (v.isNaN() || v.isInfinite()) d else v
}

object VoiceCfg {
    const val KEY_PREFIX = "vcfg:"
    const val KEY_ACTIVE = "vcfg_active"
    /**
     * Master switch (draft in 2.1.4-alpha.5): a boolean key in the main prefs "micmask", default false (also off for upgraded users).
     * Off: back to before per-voice configs -- all voices share the global ai_* set; voice switches neither read nor write per-voice configs and show no prompt; "configured" is not shown;
     * exports do not attach the config; a config carried by an import pack is stored but not applied when this device has none (if one exists locally it is kept, no prompt). Stored per-voice configs are retained, not deleted
     * (deleting a voice still deletes its config with it). On: behaves as in alpha.3/alpha.4.
     */
    const val KEY_ENABLED = "voice_cfg_enabled"
    const val ENABLED_DEFAULT = false
    /** Factory defaults */
    val FACTORY = VoiceTune()

    fun key(voice: String) = KEY_PREFIX + voice
    /** prefs key -> voice id; null if not a voice-config key */
    fun voiceOfKey(k: String): String? = if (k.startsWith(KEY_PREFIX) && k.length > KEY_PREFIX.length) k.substring(KEY_PREFIX.length) else null

    // ---------------------------------------------------------------- encode / decode
    fun encode(t: VoiceTune): String = buildString {
        append('{')
        append("\"v\":1,")
        append("\"semis\":").append(num(t.semis)).append(',')
        append("\"formant\":").append(num(t.formant)).append(',')
        append("\"formantAlgo\":").append(t.formantAlgo).append(',')
        append("\"index\":").append(num(t.index)).append(',')
        append("\"protect\":").append(num(t.protect)).append(',')
        append("\"rms\":").append(num(t.rms)).append(',')
        append("\"gain\":").append(num(t.gain)).append(',')
        append("\"f0\":").append(str(t.f0)).append(',')
        append("\"phaseLock\":").append(t.phaseLock)
        append('}')
    }

    /** Decode one config object (JSON text); missing fields take [base], corrupt data returns null */
    fun decode(s: String?, base: VoiceTune = FACTORY): VoiceTune? {
        if (s.isNullOrBlank()) return null
        val m = runCatching { Json.parse(s) }.getOrNull() as? Map<*, *> ?: return null
        return fromMap(m, base)
    }

    /** Merge: missing fields take base (for old partial data / when a new version adds fields) */
    fun fromMap(m: Map<*, *>, base: VoiceTune = FACTORY): VoiceTune {
        fun f(k: String, d: Float) = (m[k] as? Number)?.toFloat() ?: d
        return VoiceTune(
            semis = f("semis", base.semis), formant = f("formant", base.formant),
            formantAlgo = (m["formantAlgo"] as? Number)?.toInt() ?: base.formantAlgo,
            index = f("index", base.index), protect = f("protect", base.protect), rms = f("rms", base.rms), gain = f("gain", base.gain),
            f0 = (m["f0"] as? String) ?: base.f0, phaseLock = (m["phaseLock"] as? Boolean) ?: base.phaseLock,
        ).sane()
    }

    /** The config field of a voice export pack's manifest (micmask-voice.json); null if absent or corrupt. Old export packs have no such field */
    fun configFromManifest(manifest: String): VoiceTune? {
        val m = runCatching { Json.parse(manifest) }.getOrNull() as? Map<*, *> ?: return null
        val c = m["config"] as? Map<*, *> ?: return null
        return fromMap(c)
    }

    // ---------------------------------------------------------------- switch / reset / clear
    class Switch(
        /** All voice configs after the switch */
        val store: Map<String, VoiceTune>,
        /** Value to write back to globals and apply to the engine */
        val apply: VoiceTune,
        /** true = target voice has its own config, loaded; false = carry over the previous voice's values (also stored as the target's config) */
        val loaded: Boolean,
    )

    /**
     * Switch from [from] (the current global value [cur] belongs to it; null = none / deleted, nothing saved back) to [to]:
     * first save cur back to from; load to's config if it has one, otherwise copy cur as to's config.
     */
    fun switch(store: Map<String, VoiceTune>, from: String?, cur: VoiceTune, to: String): Switch {
        val s = LinkedHashMap(store)
        if (from != null && from != to) s[from] = cur
        val b = s[to]
        if (from == to) { s[to] = cur; return Switch(s, cur, b != null) }
        return if (b != null) Switch(s, b, true) else { s[to] = cur; Switch(s, cur, false) }
    }

    /** Pitch shift kept per engine (feat/meanvc2 P3): last pitch shift of an RVC voice */
    const val KEY_SEMIS_RVC = "ai_semis_rvc"
    /** Last pitch shift of a voiceprint voice (MeanVC2): MeanVC2 is already mapped to the target range, default 0 */
    const val KEY_SEMIS_MV2 = "ai_semis_mv2"
    fun semisKey(mv2: Boolean) = if (mv2) KEY_SEMIS_MV2 else KEY_SEMIS_RVC

    /** Pitch-shift reads/writes for a cross-engine switch: store current [save] to [saveKey], set the global to [restore] */
    data class SemisSwitch(val saveKey: String, val save: Float, val restore: Float)

    /**
     * Pitch-shift rule on voice switch: same engine -> null (untouched); target voice's own config loaded -> null (config wins);
     * otherwise save the current value to the source engine's key and restore the target engine's last value (no record: voiceprint 0, RVC 0). [stored] reads prefs (null if absent).
     */
    fun semisSwitch(fromMv2: Boolean, toMv2: Boolean, targetCfgLoaded: Boolean, cur: Float, stored: (String) -> Float?): SemisSwitch? {
        if (fromMv2 == toMv2 || targetCfgLoaded) return null
        val r = stored(semisKey(toMv2))?.takeIf { !it.isNaN() && !it.isInfinite() }?.coerceIn(-24f, 24f) ?: 0f
        return SemisSwitch(semisKey(fromMv2), cur, r)
    }

    /** Current-voice parameters after reset: formant+algo, retrieval, protection, loudness, phase lock, F0 algo back to factory; pitch and gain unchanged */
    fun reset(cur: VoiceTune): VoiceTune = FACTORY.copy(semis = cur.semis, gain = cur.gain)

    /**
     * Advanced-page "reset to defaults": reset current voice [voice]'s parameters per [reset] and store them back, other voices untouched;
     * [clearAll] = also clear every voice's separate config: after clearing, the current voice immediately gets its own config rebuilt from the same reset defaults ([reset], pitch and gain unchanged),
     * and the "configured" badge stays only on the current voice; with no current voice ([voice] = null) everything is cleared. Returns (new config table, value to write back to globals)
     */
    fun resetStore(store: Map<String, VoiceTune>, voice: String?, cur: VoiceTune, clearAll: Boolean): Pair<Map<String, VoiceTune>, VoiceTune> {
        val t = reset(cur)
        if (clearAll) return (if (voice != null) mapOf(voice to t) else emptyMap()) to t
        val s = LinkedHashMap(store)
        if (voice != null) s[voice] = t
        return s to t
    }

    // ---------------------------------------------------------------- master switch (never touches per-voice configs when off)
    /** Voice switch: off -> null (globals untouched, config table neither read nor written, no prompt); on -> same as [switch] */
    fun switchIf(enabled: Boolean, store: Map<String, VoiceTune>, from: String?, cur: VoiceTune, to: String): Switch? =
        if (enabled) switch(store, from, cur, to) else null

    /** Voice to sync-write back after a voice parameter changed (null = no write): off -> no write; on -> write only if the current voice already has a config */
    fun touchTarget(enabled: Boolean, active: String?, has: (String) -> Boolean): String? =
        if (enabled && active != null && has(active)) active else null

    /** Config attached on export: off -> none attached */
    fun exportCfg(enabled: Boolean, cfg: VoiceTune?): VoiceTune? = if (enabled) cfg else null

    /** Whether an import pack's config applies to globals immediately (the pack is the voice in use): off -> store only, do not apply */
    fun importApplies(enabled: Boolean, vid: String, active: String?): Boolean = enabled && vid == active

    /** Reset to defaults: off -> only reset the global voice parameters per [reset], config table unchanged (no clear, no save-back); on -> same as [resetStore] */
    fun resetIf(enabled: Boolean, store: Map<String, VoiceTune>, voice: String?, cur: VoiceTune, clearAll: Boolean): Pair<Map<String, VoiceTune>, VoiceTune> =
        if (enabled) resetStore(store, voice, cur, clearAll) else store to reset(cur)

    /** What to do after turning the master switch on */
    class Enable(
        /** Config table after enabling (current voice gets one from the current globals if it has none) */
        val store: Map<String, VoiceTune>,
        /** Value to write back to globals; null = globals unchanged (current voice has no config, current globals win) */
        val apply: VoiceTune?,
        /** New vcfg_active (which voice the globals belong to); null = no current voice */
        val active: String?,
        /** true = loaded the current voice's stored config */
        val loaded: Boolean,
    )

    /**
     * Enabling the master switch: current voice [voice] has a config -> load it; none -> take the current global value [cur] as authoritative and store it as its config.
     * While off, the globals belonged to no voice, so cur is never saved back to another voice here
     */
    fun enable(store: Map<String, VoiceTune>, voice: String?, cur: VoiceTune): Enable {
        if (voice == null) return Enable(store, null, null, false)
        val b = store[voice]
        return if (b != null) Enable(store, b, voice, true) else Enable(store + (voice to cur), null, voice, false)
    }

    /** Drop a voice's config when the voice is deleted */
    fun remove(store: Map<String, VoiceTune>, voice: String): Map<String, VoiceTune> = store - voice

    /** Import pack carries a config: no local config for this voice -> store directly; exists and differs -> ask the user to overwrite or keep; identical -> no prompt */
    /** KEEP = master switch off and a different local config exists: keep local, no prompt */
    enum class Import { SAVE, ASK, SAME, KEEP }
    fun importAction(local: VoiceTune?, incoming: VoiceTune, enabled: Boolean = true): Import = when {
        local == null -> Import.SAVE
        local == incoming.sane() -> Import.SAME
        enabled -> Import.ASK
        else -> Import.KEEP
    }

    // ---------------------------------------------------------------- helpers
    private fun num(f: Float): String = if (f.isNaN() || f.isInfinite()) "0" else f.toString()
    private fun str(s: String): String = buildString {
        append('"')
        for (c in s) when (c) {
            '"' -> append("\\\""); '\\' -> append("\\\\"); '\n' -> append("\\n"); '\r' -> append("\\r"); '\t' -> append("\\t")
            else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
        }
        append('"')
    }

    /** Minimal JSON parser (object -> Map, array -> List, number -> Double, true/false/null, string); used only for configs and export-pack manifests */
    internal object Json {
        fun parse(s: String): Any? { val p = P(s); p.ws(); val v = p.value(); p.ws(); require(p.i == s.length) { "trailing" }; return v }
        private class P(val s: String) {
            var i = 0
            fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }
            fun value(): Any? {
                ws(); require(i < s.length) { "eof" }
                return when (s[i]) {
                    '{' -> obj(); '[' -> arr(); '"' -> string()
                    't' -> lit("true", true); 'f' -> lit("false", false); 'n' -> lit("null", null)
                    else -> number()
                }
            }
            fun lit(w: String, v: Any?): Any? { require(s.startsWith(w, i)) { "bad literal" }; i += w.length; return v }
            fun obj(): Map<String, Any?> {
                val m = LinkedHashMap<String, Any?>(); i++; ws()
                if (s[i] == '}') { i++; return m }
                while (true) {
                    ws(); require(s[i] == '"') { "key" }; val k = string(); ws(); require(s[i] == ':') { ":" }; i++
                    m[k] = value(); ws()
                    when (s[i]) { ',' -> i++; '}' -> { i++; return m }; else -> throw IllegalArgumentException("obj") }
                }
            }
            fun arr(): List<Any?> {
                val l = ArrayList<Any?>(); i++; ws()
                if (s[i] == ']') { i++; return l }
                while (true) {
                    l += value(); ws()
                    when (s[i]) { ',' -> i++; ']' -> { i++; return l }; else -> throw IllegalArgumentException("arr") }
                }
            }
            fun string(): String {
                val b = StringBuilder(); i++
                while (true) {
                    val c = s[i++]
                    when (c) {
                        '"' -> return b.toString()
                        '\\' -> when (val e = s[i++]) {
                            'n' -> b.append('\n'); 't' -> b.append('\t'); 'r' -> b.append('\r'); 'b' -> b.append('\b'); 'f' -> b.append('\u000c')
                            'u' -> { b.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                            else -> b.append(e)
                        }
                        else -> b.append(c)
                    }
                }
            }
            fun number(): Double {
                val st = i
                while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
                require(i > st) { "value" }
                return s.substring(st, i).toDouble()
            }
        }
    }
}
