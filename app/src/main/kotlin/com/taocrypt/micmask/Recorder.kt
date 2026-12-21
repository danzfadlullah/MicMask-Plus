package com.taocrypt.micmask

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import micmask.core.Resampler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Microphone recording.
 *
 * The goal is not "record a pleasant audio clip" but "record material that feeds the RVC pipeline directly",
 * so there are three hard constraints:
 *
 * 1. **Capture 16 kHz directly**. The pipeline frontend is 16k anyway (HuBERT / RMVPE input sample rate),
 *    taking 16k at the hardware layer saves one resampling and avoids 48k->16k anti-aliasing loss.
 *    On unsupported devices fall back 44100 -> 48000, then uniformly resample back to 16k after capture.
 * 2. **Use the UNPROCESSED / VOICE_RECOGNITION source**, bypassing system AGC, noise reduction and echo cancellation.
 *    `MIC` carries AGC on many devices, flattening volume and destroying the dynamics RVC needs.
 * 3. **Preprocessing identical to file input** ([AudioIo.preprocess16k] DC removal + peak normalization),
 *    otherwise the same person "recorded in" vs "selected as file" yields features of different magnitude and results will not match.
 *
 * Thread model: the read loop runs on its own thread, [state] is the sole outlet to the UI (duration / level).
 */
class Recorder(private val ctx: Context) {

    data class State(
        val recording: Boolean = false,
        val elapsedMs: Long = 0L,
        /** 0..1 current volume, already mapped to a dB scale, fed straight to the level bar */
        val level: Float = 0f,
        /** 0..1 maximum volume of the whole recording so far, for clipping warnings */
        val peakLevel: Float = 0f,
        val sampleRate: Int = 0,
    )

    class Result(
        /** 16k mono, DC-removed + peak-normalized, usable directly as conversion input */
        val samples16k: FloatArray,
        /** WAV written to disk (original sample rate, normalized), usable for playback or as TTS reference audio */
        val file: File,
        val seconds: Float,
        val originRate: Int,
        /** Peak touching 0 dBFS suggests clipping may already have occurred at record time */
        val clipped: Boolean,
        /** Raw peak below -40dBFS suggests basically nothing was captured, most likely no speech or a blocked microphone */
        val tooQuiet: Boolean,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private var record: AudioRecord? = null
    private var worker: Thread? = null

    @Volatile private var running = false

    private val chunks = ArrayList<FloatArray>()
    private var collected = 0
    private var srcRate = 0
    private var peakAbs = 0f

    val isRecording: Boolean get() = running

    /** Sample rate actually in effect on the device (0 when not recording) */
    val activeSampleRate: Int get() = srcRate

    /**
     * Start recording. Returns null for success, non-null is the error reason shown to the user.
     * The caller must guarantee RECORD_AUDIO permission has been obtained.
     */
    @SuppressLint("MissingPermission")
    fun start(): String? {
        if (running) return tr("Already recording")
        chunks.clear()
        collected = 0
        peakAbs = 0f

        var created: AudioRecord? = null
        var chosenRate = 0

        // UNPROCESSED is cleanest but device support is low; VOICE_RECOGNITION has broad coverage and usually no AGC; MIC as fallback.
        val sources = intArrayOf(
            MediaRecorder.AudioSource.UNPROCESSED,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
        )
        val rates = intArrayOf(16000, 44100, 48000)

        outer@ for (src in sources) {
            for (rate in rates) {
                val minSz = AudioRecord.getMinBufferSize(
                    rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
                )
                if (minSz <= 0) continue
                val bufBytes = max(minSz * 2, rate / 5 * 2)   // At least 200ms, to avoid underrun clipping
                val r = try {
                    AudioRecord.Builder()
                        .setAudioSource(src)
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(rate)
                                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                                .build()
                        )
                        .setBufferSizeInBytes(bufBytes)
                        .build()
                } catch (_: Throwable) {
                    null
                }
                if (r != null && r.state == AudioRecord.STATE_INITIALIZED) {
                    created = r
                    chosenRate = rate
                    L.i("Recording ready: source=$src rate=$rate buf=${bufBytes}B")
                    break@outer
                }
                try { r?.release() } catch (_: Exception) {}
            }
        }

        val rec = created ?: return tr("Microphone unavailable (sample rate unsupported, or in use by another app)")

        try {
            rec.startRecording()
        } catch (t: Throwable) {
            try { rec.release() } catch (_: Exception) {}
            L.e("startRecording failed", t)
            return tr("Can't start recording: {0}", t.message)
        }
        if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            try { rec.release() } catch (_: Exception) {}
            return tr("The microphone didn't actually start. Check whether another app is using it")
        }

        record = rec
        srcRate = chosenRate
        running = true
        _state.value = State(recording = true, sampleRate = chosenRate)

        worker = Thread({ readLoop(rec) }, "micmask-recorder").also {
            it.priority = Thread.MAX_PRIORITY
            it.start()
        }
        return null
    }

    private fun readLoop(rec: AudioRecord) {
        val frame = ShortArray(1024)
        val rate = srcRate
        while (running) {
            val n = rec.read(frame, 0, frame.size)
            if (n <= 0) {
                if (n < 0) {
                    L.e("AudioRecord.read returned $n, recording thread exiting")
                    break
                }
                continue
            }
            val out = FloatArray(n)
            var peak = 0f
            var sum2 = 0.0
            for (i in 0 until n) {
                val v = frame[i] / 32768f
                out[i] = v
                val a = abs(v)
                if (a > peak) peak = a
                sum2 += v.toDouble() * v
            }
            synchronized(chunks) {
                chunks.add(out)
                collected += n
            }
            if (peak > peakAbs) peakAbs = peak
            val rms = sqrt(sum2 / n).toFloat()
            val lvl = rmsToLevel(rms)
            val prev = _state.value
            _state.value = prev.copy(
                elapsedMs = collected * 1000L / rate,
                level = lvl,
                peakLevel = max(prev.peakLevel, lvl),
            )
        }
    }

    /** Stop and retrieve the result. Recordings shorter than 0.3 seconds are discarded directly (most likely mistaps). */
    fun stop(): Result? {
        if (!running) return null
        running = false
        try { worker?.join(800) } catch (_: InterruptedException) {}
        worker = null
        try { record?.stop() } catch (_: Exception) {}
        try { record?.release() } catch (_: Exception) {}
        record = null

        val rate = srcRate
        val total = collected
        _state.value = State(recording = false, sampleRate = rate)

        if (total < max(1, rate * 3 / 10)) {
            synchronized(chunks) { chunks.clear() }
            return null
        }

        val all = FloatArray(total)
        var p = 0
        synchronized(chunks) {
            for (c in chunks) {
                System.arraycopy(c, 0, all, p, c.size)
                p += c.size
            }
            chunks.clear()
        }

        val at16k = if (rate == 16000) all.copyOf() else Resampler.convert(all, rate, 16000)
        AudioIo.preprocess16k(at16k, maxGain = GAIN_CAP)

        val stamp = SimpleDateFormat("MMdd_HHmmss", Locale.US).format(Date())
        val file = AudioIo.saveLocalWav(
            ctx, all, rate, "recordings", "rec_$stamp", maxGain = GAIN_CAP
        )

        val clipped = peakAbs >= 0.985f
        val tooQuiet = peakAbs < QUIET_THRESHOLD
        L.i(
            "Recording finished: %.2f s @%dHz -> %s, peak=%.5f%s%s".format(
                total.toFloat() / rate, rate, file.name, peakAbs,
                if (clipped) " (possibly clipped)" else "",
                if (tooQuiet) " (almost no sound captured)" else "",
            )
        )
        return Result(at16k, file, total.toFloat() / rate, rate, clipped, tooQuiet)
    }

    /** Abandon this recording (nothing written to disk) */
    fun cancel() {
        if (!running) return
        running = false
        try { worker?.join(500) } catch (_: InterruptedException) {}
        worker = null
        try { record?.stop() } catch (_: Exception) {}
        try { record?.release() } catch (_: Exception) {}
        record = null
        synchronized(chunks) { chunks.clear() }
        collected = 0
        _state.value = State()
    }

    fun release() = cancel()

    private fun rmsToLevel(rms: Float): Float {
        if (rms <= 1e-7f) return 0f
        // -60dB..0dB linearly mapped to 0..1, below -60dB counts as silence
        val db = 20f * log10(rms)
        return ((db + 60f) / 60f).coerceIn(0f, 1f)
    }

    companion object {
        /** Normalization gain cap (about +30dB). Prevents no-sound recordings from amplifying base noise into full-scale noise. */
        private const val GAIN_CAP = 32f

        /** Raw peaks below this count as hardly anything captured (about -40dBFS) */
        private const val QUIET_THRESHOLD = 0.01f
    }
}
