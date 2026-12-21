package com.taocrypt.micmask

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/**
 * Voiceprint gate (App-process side): download the model on demand, enroll the user's voiceprint, save/load it.
 *
 *  - Model: [SpeakerEmbedder.MODEL] (about 27 MB), not bundled in the APK; downloaded to ModelStore.internalDir on enable or enrollment, sha256-checked.
 *    When real-time voice changing starts, it goes to the shell process via TX_LIVE_MODELS together with the other models (ModelStore.liveNames).
 *  - Enrollment (two ways, since 2.1.1-alpha.6):
 *    - enroll while voice changing (recommended): the shell injection process takes [ENROLL_S] seconds of the user's voice from the live chain (same recording source / device / system AEC/NS as scoring),
 *      computes embeddings in the shell, sends them back to the App via TX_VP_ENROLL, and the App saves them with [saveComputed];
 *    - enroll in the App while not voice changing: record about [ENROLL_S] seconds on the built-in mic at 48 kHz.
 *    Both use [SpeakerGate.enrollEmbeddings]: strip silence -> compute embeddings on 1.5 s windows (0.5 s step) of voiced audio -> L2-normalize each window, average, normalize again,
 *    stored in the App-private directory files/voiceprint/voiceprint.bin (no recording is saved).
 *  - Mode/threshold live in the main prefs (vp_mode: 0 off, 1 gate, 2 focus; legacy vp_on read for compat; vp_thr), passed to the shell at the tail of the tune Parcel (MicInjector.writeTune -> InjectorService.readTune).
 */
object Voiceprint {
    const val ENROLL_S = 10
    private const val MAGIC = 0x4D4D5650   // "MMVP"
    private const val SR = 48000
    const val MIN_WINDOWS = 4
    /** Level floor (dBFS) for stripping silence during enrollment */
    const val ENROLL_FLOOR_DB = -55f
    /** [Data.source]: 0 = enrolled in the App (built-in mic), 1 = enrolled while voice changing (live chain) */
    const val SRC_APP = 0
    const val SRC_LIVE = 1

    fun file(ctx: Context) = File(File(ctx.filesDir, "voiceprint"), "voiceprint.bin")

    // ---------------------------------------------------------------- model
    fun modelFile(ctx: Context): File? = ModelStore.locate(ctx, SpeakerEmbedder.MODEL)?.takeIf { it.length() == SpeakerEmbedder.SIZE }
    fun modelReady(ctx: Context) = modelFile(ctx) != null

    /** Download the model (mirrors tried in order, sha256-checked); throws on failure with a user-facing message */
    fun download(ctx: Context, progress: (Float) -> Unit) {
        val dst = File(ModelStore.internalDir(ctx), SpeakerEmbedder.MODEL)
        com.taocrypt.micmask.repo.ModelRepo.downloadDirect(SpeakerEmbedder.URLS, dst, SpeakerEmbedder.SHA256, SpeakerEmbedder.SIZE, progress)
    }

    // ---------------------------------------------------------------- save / load
    class Data(val emb: FloatArray, val time: Long, val consistency: Float, val windows: Int, val source: Int = SRC_APP)

    fun load(ctx: Context): Data? {
        val f = file(ctx)
        if (!f.isFile) return null
        return runCatching {
            DataInputStream(f.inputStream().buffered()).use { i ->
                val ver = if (i.readInt() == MAGIC) i.readInt() else -1
                val n = if (ver == 1 || ver == 2) i.readInt() else -1
                if (n != SpeakerEmbedder.DIM) null
                else Data(FloatArray(n) { i.readFloat() }, i.readLong(), i.readFloat(), i.readInt(), if (ver >= 2) i.readInt() else SRC_APP)
            }
        }.onFailure { L.w("voiceprint read failed: ${it.message}") }.getOrNull()
    }

    private fun save(ctx: Context, d: Data) {
        val f = file(ctx); f.parentFile?.mkdirs()
        val tmp = File(f.path + ".tmp")
        DataOutputStream(tmp.outputStream().buffered()).use { o ->
            o.writeInt(MAGIC); o.writeInt(2); o.writeInt(d.emb.size); d.emb.forEach { o.writeFloat(it) }
            o.writeLong(d.time); o.writeFloat(d.consistency); o.writeInt(d.windows); o.writeInt(d.source)
        }
        f.delete(); if (!tmp.renameTo(f)) throw java.io.IOException(tr("Rename failed: {0}", f.name))
    }

    fun delete(ctx: Context) { file(ctx).delete() }

    // ---------------------------------------------------------------- enrollment
    /**
     * Record [ENROLL_S] seconds from the built-in mic (48 kHz), blocking; ends early and throws when [cancel] returns true.
     * [tick] reports recorded seconds and current level in dBFS. Caller must already hold RECORD_AUDIO permission.
     */
    @SuppressLint("MissingPermission")
    fun record(cancel: () -> Boolean, tick: (Int, Float) -> Unit): FloatArray {
        val min = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(MediaRecorder.AudioSource.MIC, SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, SR / 5 * 2))
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); throw IllegalStateException(tr("Can't create AudioRecord (microphone in use?)")) }
        val total = SR * ENROLL_S
        val out = FloatArray(total); var n = 0
        val buf = ShortArray(SR / 10)
        try {
            rec.startRecording()
            var lastSec = -1
            while (n < total) {
                if (cancel()) throw IllegalStateException(tr("Cancelled"))
                val k = rec.read(buf, 0, minOf(buf.size, total - n))
                if (k < 0) throw IllegalStateException(tr("Microphone read failed ({0})", k))
                var e = 0.0
                for (i in 0 until k) { val v = buf[i] / 32768f; out[n + i] = v; e += v.toDouble() * v }
                n += k
                val sec = n / SR
                if (k > 0 && sec != lastSec) { lastSec = sec; tick(sec, (10 * kotlin.math.log10(e / k + 1e-12)).toFloat()) }
            }
        } finally { runCatching { rec.stop() }; rec.release() }
        return out
    }

    /** Compute a voiceprint from a recording and save it; returns the result. Throws when usable speech is insufficient (user-facing message) */
    fun enroll(ctx: Context, x48: FloatArray): Data {
        val mf = modelFile(ctx) ?: throw IllegalStateException(tr("The voiceprint model hasn't been downloaded"))
        val t0 = System.nanoTime()
        val embs = SpeakerEmbedder(mf, 2).use { e -> SpeakerGate.enrollEmbeddings(e, x48, ENROLL_FLOOR_DB) }
        L.i("voiceprint enrollment: ${embs.size} valid windows, ${(System.nanoTime() - t0) / 1_000_000}ms elapsed")
        if (embs.size < MIN_WINDOWS) throw IllegalStateException(tr("Too little usable speech: move closer to the mic, speak continuously at normal volume and record again"))
        val (ref, cons) = SpeakerGate.meanRef(embs)
        L.i("voiceprint enrollment: consistency ${"%.2f".format(cons)} (mean similarity of each window to the mean)")
        val d = Data(ref, System.currentTimeMillis(), cons, embs.size)
        save(ctx, d)
        return d
    }

    /** Save a voiceprint enrolled while voice changing (computed shell-side); throws on wrong dimension */
    fun saveComputed(ctx: Context, emb: FloatArray, consistency: Float, windows: Int): Data {
        if (emb.size != SpeakerEmbedder.DIM) throw IllegalStateException(tr("Voiceprint has the wrong size; please enroll again"))
        val d = Data(SpeakerFbank.normalize(emb), System.currentTimeMillis(), consistency, windows, SRC_LIVE)
        save(ctx, d)
        L.i("voiceprint enrollment (during voice changing, live path): $windows valid windows, consistency ${"%.2f".format(consistency)}")
        return d
    }
}
