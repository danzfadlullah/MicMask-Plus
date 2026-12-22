/*
 * MicMask — GPL-3.0-or-later
 *
 * Write side of "in-process audio feeding (module)": the injection service writes voice-changed 48 kHz mono s16 into /dev/micmask/pcm,
 * where the Zygisk backend inside the target app process picks it up directly on recording reads (no AudioPolicy registration, no injection track).
 * See tools/magisk-module/native/micmask_shm.h for the shared-memory layout; the JNI side is in libmicmask_vocoder (app/src/main/cpp/shm/jni_shm.cpp).
 * The App side (module detection, whitelist writing) also uses the constants here and [writeTargets].
 */
package com.taocrypt.micmask.inject

import java.io.File

object ShmSink {
    const val DIR = "/dev/micmask"
    const val PCM = "$DIR/pcm"
    const val STAT = "$DIR/stat"
    const val TARGETS = "$DIR/targets.txt"
    const val STATUS = "$DIR/status"
    /** Matches sizeof(MmPcm) in micmask_shm.h */
    const val PCM_SIZE = 192128L
    const val TARGET_MS = 40

    @Volatile private var lib: Boolean? = null
    @Volatile var loadError: String? = null; private set

    fun available(): Boolean {
        lib?.let { return it }
        synchronized(this) {
            lib?.let { return it }
            // When the injection service runs in the shell process, loadLibrary looks in the APK's native library directory (same as NeonVocoder)
            val ok = runCatching { System.loadLibrary("micmask_vocoder"); true }
                .onFailure { loadError = it.toString() }.getOrDefault(false)
            lib = ok
            return ok
        }
    }

    /** Whether the shared-channel file is present (module installed and device restarted) */
    fun present(): Boolean = runCatching { File(PCM).let { it.exists() && it.length() == PCM_SIZE } }.getOrDefault(false)

    /** Status written by the module's post-fs-data (selinux=fail means the label was not applied) */
    fun status(): String = runCatching { File(STATUS).readText().trim() }.getOrDefault("")
    /** round11: the module versionCode in status (only modules from 2.1.1-alpha.23 on write module_code; older modules → null) */
    fun moduleCode(): Int? = status().lineSequence().firstOrNull { it.startsWith("module_code=") }?.substringAfter('=')?.trim()?.toIntOrNull()
    /** The module version name in status (module=…) */
    fun moduleName(): String = status().lineSequence().firstOrNull { it.startsWith("module=") }?.substringAfter('=')?.trim().orEmpty()
    /** round11: the shared stats header "version|build" (older modules have build=0); empty when unreadable */
    fun statHdr(): String = if (!available()) "" else runCatching { nStatHdr() }.getOrDefault("")

    /** Open the write side; returns null on success */
    fun open(targetMs: Int = TARGET_MS): String? {
        if (!available()) return "Native library load failed: ${loadError ?: "?"}"
        if (!File(PCM).exists()) return "$PCM does not exist (module not installed or not restarted)"
        return runCatching { nOpen(targetMs) }.getOrElse { "Error opening the shared channel: $it" }
    }

    fun close() { if (lib == true) runCatching { nClose() } }
    fun setState(on: Boolean) { if (lib == true) runCatching { nSetState(if (on) 1 else 0) } }
    fun write(pcm: ShortArray, off: Int, n: Int): Boolean = lib == true && runCatching { nWrite(pcm, off, n) }.getOrDefault(false)
    fun beat() { if (lib == true) runCatching { nBeat() } }
    fun target(ms: Int) { if (lib == true) runCatching { nTarget(ms) } }

    /** State of one read side (a target app process) */
    class Consumer(val pkg: String, val pid: Int, val uid: Int, val hookMask: Int, val stage: Int, val error: Int,
                   val lastReadAgoMs: Long, val reads: Long, val underrunMs: Long, val skippedMs: Long, val passthru: Long,
                   val rate: Int, val channels: Int, val alive: Boolean, val smoothed: Long = 0) {
        fun hooks(): String = buildList {
            if (hookMask and 2 != 0) add("AudioRecord")
            if (hookMask and 4 != 0) add("AAudio.read")
            if (hookMask and 8 != 0) add("AAudio.cb")
            if (hookMask and 16 != 0) add("OpenSL")
        }.joinToString("+").ifEmpty { "none" } + (if (hookMask and 64 != 0) " (AAudio exclusive downgraded to shared)" else if (hookMask and 32 != 0) " (app requested AAudio exclusive/low-latency)" else "")
        fun stageText(): String = when (stage) { 1 -> "Mapped"; 2 -> "Installing"; 3 -> "Hooked"; 4 -> "Failed"; else -> "Not started" }
        fun line(): String = "$pkg(pid $pid) ${stageText()} hook=${hooks()}" + (if (error != 0) " err=$error" else "") +
            " last read=${if (lastReadAgoMs < 0) "none" else "${lastReadAgoMs}ms ago"} replaces=$reads underruns=${underrunMs}ms skips=${skippedMs}ms passthru=$passthru smoothed=$smoothed" +
            (if (rate > 0) " ${rate}Hz/${channels}ch" else "") + (if (!alive) " exited" else "")
    }

    fun consumers(): List<Consumer> {
        if (lib != true) return emptyList()
        val s = runCatching { nStats() }.getOrDefault("")
        return s.lineSequence().mapNotNull { l ->
            val a = l.split('|'); if (a.size < 14) return@mapNotNull null
            runCatching {
                Consumer(a[0], a[1].toInt(), a[2].toLong().toInt(), a[3].toLong().toInt(), a[4].toInt(), a[5].toLong().toInt(),
                    a[6].toLong(), a[7].toLong(), a[8].toLong(), a[9].toLong(), a[10].toLong(), a[11].toInt(), a[12].toInt(), a[13] == "1", a.getOrNull(14)?.toLongOrNull() ?: 0L)
            }.getOrNull()
        }.toList()
    }

    /** Whitelist normalization: deduplicate, keep only valid package names, one per line */
    fun normalize(pkgs: Collection<String>): String = pkgs.map { it.trim() }
        .filter { it.length in 3..220 && it.contains('.') && it.all { c -> c.isLetterOrDigit() || c == '.' || c == '_' } }
        .distinct().sorted().let { l -> if (l.isEmpty()) "" else l.joinToString("\n", postfix = "\n") }

    /** Write the whitelist (directly from the App process / from the injection service); returns null on success */
    fun writeTargets(text: String): String? = runCatching {
        val f = File(TARGETS)
        if (!f.exists()) return "$TARGETS does not exist (module not installed or not restarted)"
        if (f.readText() != text) f.writeText(text)
        null
    }.getOrElse { "Failed to write the whitelist: ${it.message}" }

    @JvmStatic private external fun nOpen(targetMs: Int): String?
    @JvmStatic private external fun nClose()
    @JvmStatic private external fun nSetState(on: Int)
    @JvmStatic private external fun nTarget(ms: Int)
    @JvmStatic private external fun nWrite(pcm: ShortArray, off: Int, n: Int): Boolean
    @JvmStatic private external fun nBeat()
    @JvmStatic private external fun nStats(): String
    @JvmStatic private external fun nStatHdr(): String
}
