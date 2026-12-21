package com.taocrypt.micmask

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.taocrypt.micmask.OrtLoad.closeOwned
import java.io.File
import java.nio.FloatBuffer

/**
 * MeanVC2 speaker encoder (feat/meanvc2 P2 "extract voiceprint").
 *
 * Model: sets.speaker_int8 in the official repo meanvc2/hashes.json = speaker/speaker.int8.onnx (about 387 MB, CC BY-SA 3.0),
 * i.e. Microsoft UniSpeech's WavLM-Large + ECAPA-TDNN speaker verification model (wavlm_large_finetune.pth),
 * exported and int8-quantized by kiarina/MeanVC2-ONNX (HF @ 2db97430c6e315a819daa30e255e14615205a3d1) tool/export_speaker.py.
 *
 * Inputs/outputs (meanvc2/manifest.json and export_speaker.py): input `wav` [1, sample count], 16 kHz mono float (-1..1), variable length;
 * output `embedding` [1, 256]. Whole-waveform layer-norm (s3prl normalize=True) is baked into the graph, so no separate fbank / features and no amplitude normalization are needed;
 * output is the raw voiceprint (no L2 normalization), handed directly to gtm / DiT spks (upstream stream_vc.py set_target: vc_spk_emb = speaker(wav),
 * the test voiceprint emb_female.txt shipped early on (deleted with the MeanVC2 benchmark) also had norm about 2.18, showing it is unnormalized).
 * Preprocessing line-by-line matches upstream make_check_fixture.py load(): read as float, average channels, resample to 16 kHz, nothing else;
 * leading/trailing silence trimming was added by MicMask ([trim]), removing only silent parts without altering the voiced waveform.
 * Upstream Dart (lib/src/speaker.dart SpeakerEncoder.embed) likewise just wraps Float32List as [1, n] into `wav` and takes `embedding`.
 *
 * Loaded only at extraction and [close]d immediately after use (the model is large; keeping it resident would take over 400 MB); no .ort cache is built (it would write another several-hundred-MB file).
 */
class MeanVc2Speaker private constructor(private val env: OrtEnvironment, private val s: OrtSession, val loadMs: Long) : AutoCloseable {
    companion object {
        const val SR = 16000
        const val DIM = 256
        /** Recording duration: at least 5 s before stopping is allowed, auto-stop at 10 s */
        const val REC_MIN_S = 5
        const val REC_MAX_S = 10
        /** Re-record prompt when valid speech (non-silent frames combined) is below this */
        const val MIN_VOICED_MS = 3000
        /** Longest audio fed to the encoder (after silence trimming); WavLM self-attention grows quadratically with length, too long is slow and memory-hungry, and upstream only needs a few seconds of clean speech */
        const val MAX_INPUT_S = 20

        fun load(f: File, threads: Int): MeanVc2Speaker {
            val env = OrtEnvironment.getEnvironment()
            val t0 = System.nanoTime()
            val s = OrtLoad.create(env, f.absolutePath) {
                OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(threads); setInterOpNumThreads(1)
                    setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                }
            }
            return MeanVc2Speaker(env, s, (System.nanoTime() - t0) / 1_000_000)
        }

        /**
         * Trim leading/trailing silence (16 kHz): 20 ms frames, compute energy, threshold = max(loudest frame - 35 dB, -55 dBFS), above threshold counts as voiced;
         * keep from 150 ms before the first voiced frame to 150 ms after the last voiced frame, drop the rest. Pauses in the middle are kept (sentences themselves untouched).
         */
        fun trim(x: FloatArray): Trimmed {
            val fr = SR / 50
            val n = x.size / fr
            if (n == 0) return Trimmed(FloatArray(0), 0, 0, 0)
            val db = FloatArray(n) { f ->
                var e = 0.0
                for (i in f * fr until (f + 1) * fr) e += x[i].toDouble() * x[i]
                (10 * kotlin.math.log10(e / fr + 1e-12)).toFloat()
            }
            val top = db.maxOrNull() ?: -120f
            val th = maxOf(top - 35f, -55f)
            val first = db.indexOfFirst { it > th }
            val last = db.indexOfLast { it > th }
            if (first < 0) return Trimmed(FloatArray(0), 0, x.size * 1000 / SR, 0)
            val pad = 150 / 20
            val a = maxOf(0, first - pad) * fr
            val b = minOf(x.size, (last + 1 + pad) * fr)
            val voiced = (first..last).count { db[it] > th } * 20
            return Trimmed(x.copyOfRange(a, b), voiced, a * 1000 / SR, (x.size - b) * 1000 / SR)
        }

        /**
         * Record the body mic with AudioRecord in the app process (16 kHz mono, not via the injection process), blocking.
         * Ends when [stop] returns true (the caller guarantees stopping is allowed only after at least [REC_MIN_S] seconds), auto-ends at [REC_MAX_S] seconds;
         * [tick] reports milliseconds recorded and the most recent 100 ms level in dBFS. The caller must already hold RECORD_AUDIO permission.
         */
        @SuppressLint("MissingPermission")
        fun record(stop: () -> Boolean, tick: (Int, Float) -> Unit): FloatArray {
            val min = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = AudioRecord(MediaRecorder.AudioSource.MIC, SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, SR / 5 * 2))
            if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); throw IllegalStateException(tr("Can't create AudioRecord (microphone in use?)")) }
            val total = SR * REC_MAX_S
            val out = FloatArray(total); var n = 0
            val buf = ShortArray(SR / 10)
            try {
                rec.startRecording()
                while (n < total && !stop()) {
                    val k = rec.read(buf, 0, minOf(buf.size, total - n))
                    if (k < 0) throw IllegalStateException(tr("Microphone read failed ({0})", k))
                    var e = 0.0
                    for (i in 0 until k) { val v = buf[i] / 32768f; out[n + i] = v; e += v.toDouble() * v }
                    n += k
                    if (k > 0) tick(n * 1000 / SR, (10 * kotlin.math.log10(e / k + 1e-12)).toFloat())
                }
            } finally { runCatching { rec.stop() }; rec.release() }
            return out.copyOf(n)
        }

        /** Voiceprint file content: one number per line, same format as the test voiceprint ([MeanVc2Live.readEmb] reads it) */
        fun embText(v: FloatArray): String = v.joinToString("\n") { "%.8f".format(java.util.Locale.ROOT, it) } + "\n"
    }

    /** Trimming result: [wav] audio after leading/trailing silence trimming; [voicedMs] combined voiced-frame duration within it */
    class Trimmed(val wav: FloatArray, val voicedMs: Int, val headMs: Int, val tailMs: Int)

    /** [wav]: 16 kHz mono float. Returns the 256-dim voiceprint (raw values, unnormalized) */
    fun embed(wav: FloatArray): FloatArray {
        require(wav.size >= SR) { "Reference audio too short" }
        return OnnxTensor.createTensor(env, FloatBuffer.wrap(wav), longArrayOf(1, wav.size.toLong())).use { t ->
            s.run(mapOf("wav" to t)).use { r ->
                val o = r.get("embedding").get() as OnnxTensor
                val b = o.floatBuffer
                val v = FloatArray(b.remaining()).also { b.get(it) }
                require(v.size == DIM) { "Encoder output should be $DIM-dim, actual ${v.size}" }
                require(v.all { it.isFinite() }) { "Encoder output contains invalid values" }
                v
            }
        }
    }

    override fun close() { runCatching { s.closeOwned() } }
}
