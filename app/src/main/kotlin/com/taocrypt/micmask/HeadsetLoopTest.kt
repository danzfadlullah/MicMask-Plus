package com.taocrypt.micmask

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import java.io.File
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Headset loopback self-test.
 *
 * ## Why this is needed
 *
 * The premise of the "Bluetooth headset as a virtual microphone" approach is:
 * **sound played by the headset speaker can be picked back up by the headset mic.**
 *
 * Previously we only verified "our playback output reached the headset" (`getRoutedDevice() == headset name`),
 * but **never verified whether the headset mic can receive what the headset speaker plays** -- a completely
 * different thing. In practice QQ recordings came out silent, so this link had to be tested separately first.
 *
 * ## How the test works
 *
 * Two stages, comparing energy:
 *
 * ```
 * Stage A (silence baseline): no playback, record only for 2 s  -> record energySilent
 * Stage B (loopback): play audio + record simultaneously for 3 s  -> record energyLoop
 * ```
 *
 * Criteria:
 * - `energyLoop` clearly above `energySilent` (difference > 6 dB) -> **the headset mic received the headset's playback, approach works**
 * - The two are close -> sound never entered the headset mic (may have gone over A2DP instead of SCO, or SCO input not enabled)
 * - Both very high -> ambient noise too loud to measure reliably; retest in a quiet environment
 *
 * ## Device info is also reported
 *
 * Not just a verdict: also report the "actual output device during playback" and the "actual input device
 * during recording", so it is clear which link broke.
 */
object HeadsetLoopTest {

    data class Result(
        /** Silence baseline energy (dBFS) */
        val silentDb: Double,
        /** Energy during loopback (dBFS) */
        val loopDb: Double,
        /** Loopback - silence (dB); larger means the headset mic more certainly received the sound */
        val gainDb: Double,
        /** Actual output device during playback */
        val outputDevice: String,
        /** Actual input device during recording */
        val inputDevice: String,
        /** Source actually used for recording */
        val audioSource: Int,
        /** Recording sample rate */
        val sampleRate: Int,
        /** Verdict text */
        val verdict: String,
        /** Whether judged as "approach works" */
        val ok: Boolean,
        /** Whether the explicit startBluetoothSco call succeeded */
        val scoStarted: Boolean = false,
        /** Loopback gain re-measured after enabling SCO (dB); null if not measured */
        val scoGainDb: Double? = null,
        /** Actual output device after enabling SCO */
        val scoOutputDevice: String = "",
        /** Speaker-playback group: silence baseline (dBFS) */
        val speakerSilentDb: Double = 0.0,
        /** Speaker-playback group: energy during playback (dBFS) */
        val speakerLoopDb: Double = 0.0,
        /** Speaker-playback group: gain (dB) = loop - silent */
        val speakerGainDb: Double = 0.0,
        /** Speaker-playback group: actual output device name */
        val speakerOutputDevice: String = "",
        /** Speaker-playback group verdict */
        val speakerVerdict: String = tr("Not tested"),
    )

    private fun dbOf(rms: Double): Double =
        if (rms <= 1e-7) -140.0 else 20.0 * log10(rms)

    /**
     * Run one loopback self-test (blocking, about 6 seconds). **Do not call on the UI thread.**
     *
     * @param wav the wav file to play
     */
    @SuppressLint("MissingPermission")
    fun run(ctx: Context, wav: File): Result {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager

        // ---------- 1. Create AudioRecord (prefer VOICE_COMMUNICATION, closest to the QQ call scenario) ----------
        var rec: AudioRecord? = null
        var usedSource = -1
        var usedRate = 0
        // QQ voice uses VOICE_COMMUNICATION, so prefer it here too --
        // only with the same source is the measured input device the one QQ will actually use.
        val sources = intArrayOf(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
        )
        val rates = intArrayOf(16000, 48000, 44100)

        outer@ for (src in sources) {
            for (rate in rates) {
                val minSz = AudioRecord.getMinBufferSize(
                    rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
                )
                if (minSz <= 0) continue
                val buf = max(minSz * 2, rate / 5 * 2)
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
                        .setBufferSizeInBytes(buf)
                        .build()
                } catch (_: Throwable) {
                    null
                }
                if (r != null && r.state == AudioRecord.STATE_INITIALIZED) {
                    rec = r; usedSource = src; usedRate = rate
                    break@outer
                }
                try { r?.release() } catch (_: Exception) {}
            }
        }

        val recorder = rec
            ?: return Result(
                0.0, 0.0, 0.0, "", "", -1, 0,
                tr("Can't create AudioRecord (microphone in use?)"), false
            )

        L.i("HeadsetLoopTest recording ready source=$usedSource rate=$usedRate")

        // ---------- 2. Stage A: silence baseline ----------
        val silent = measure(recorder, playFile = null, seconds = 2.0, loop = false)
        L.i("HeadsetLoopTest silence baseline: ${"%.1f".format(silent)} dBFS")

        // ---------- 3. Stage B: playback + recording ----------
        val (loopDb, outDev) = measureWithPlayback(ctx, recorder, wav)

        try { recorder.stop() } catch (_: Exception) {}
        try { recorder.release() } catch (_: Exception) {}

        // ---------- 4. Input device name ----------
        val inDev = runCatching {
            am.getDevices(AudioManager.GET_DEVICES_INPUTS)
                .firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                        it.type == AudioDeviceInfo.TYPE_USB_HEADSET
                }?.productName?.toString()
        }.getOrNull() ?: tr("Phone mic")

        val gain = loopDb - silent

        // ---------- 3.5 SCO control experiment ----------
        // Actively establish the SCO link and see whether loopback works.
        // This is the headset approach's last chance.
        var scoStarted = false
        var scoGain: Double? = null
        var scoOutDev = ""
        runCatching {
            @Suppress("DEPRECATION")
            am.startBluetoothSco()
            scoStarted = am.isBluetoothScoOn
            Thread.sleep(1200)   // Wait for the SCO link to come up
            L.i("HeadsetLoopTest SCO started=$scoStarted isScoOn=${am.isBluetoothScoOn}")

            // On API 31+ the communication device can also be pinned to the headset
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                val bt = am.availableCommunicationDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                }
                if (bt != null) {
                    val r = am.setCommunicationDevice(bt)
                    L.i("HeadsetLoopTest setCommunicationDevice(${bt.productName}) = $r")
                }
            }
            Thread.sleep(400)

            val silent2 = measureSilent(recorder)
            val (loop2, out2) = measureWithPlayback(ctx, recorder, wav)
            scoGain = loop2 - silent2
            scoOutDev = out2
            L.i("HeadsetLoopTest SCO comparison: silence=${"%.1f".format(silent2)} loopback=${"%.1f".format(loop2)} gain=${"%.1f".format(loop2 - silent2)}dB")
        }.onFailure { L.w("HeadsetLoopTest SCO experiment failed: ${it.message}") }

        runCatching {
            @Suppress("DEPRECATION")
            am.stopBluetoothSco()
        }

        // ---------- 3.7 Speaker-path control (the main route after the headset approach failed) ----------
        var spSilent = 0.0
        var spLoop = 0.0
        var spGain = 0.0
        var spVerdict = tr("Not tested")
        var spOut = ""
        runCatching {
            val (s0, s1, o1) = measureSpeakerLoop(ctx, wav)
            spSilent = s0; spLoop = s1; spOut = o1; spGain = s1 - s0
            spVerdict = when {
                s0 > -20.0 -> tr("Too noisy ({0} dBFS), can't measure accurately", "%.0f".format(s0))
                spGain >= 10.0 -> tr("✅ Speaker path works (+{0} dB) — the phone mic can hear the speaker", "%.1f".format(spGain))
                spGain >= 5.0 -> tr("⚠️ Speaker is audible but weak (+{0} dB), turn up the volume", "%.1f".format(spGain))
                else -> tr("❌ Speaker not audible either ({0} dB)", "%.1f".format(spGain))
            }
            L.i("SpeakerLoop verdict=$spVerdict output=$spOut")
        }.onFailure { L.w("SpeakerLoop experiment failed: ${it.message}") }

        // Prefer the SCO control group: that is the real criterion for "whether the approach works"
        val bestGain = maxOf(gain, scoGain ?: -999.0)
        val earOk = bestGain >= 6.0
        // Overall verdict depends on which of "headset group or speaker group" works -- the speaker group is the main route
        val (verdict, ok) = when {
            silent > -20.0 ->
                tr("Too noisy (silence baseline {0} dBFS), can't measure accurately. Retest somewhere quiet", "%.0f".format(silent)) to false
            bestGain >= 6.0 ->
                tr("✅ Loopback works (+{0} dB)", "%.1f".format(bestGain)) +
                    (if ((scoGain ?: -999.0) > gain) tr(", and only **after SCO was enabled**") else "") +
                    tr(" — usable") to true
            bestGain >= 3.0 ->
                tr("⚠️ Weak loopback (+{0} dB), volume may be too low", "%.1f".format(bestGain)) to false
            spGain >= 5.0 ->
                // The headset group failed but the speaker group works -- this is the approach currently adopted
                tr("Headset group failed ({0} dB), but the **speaker group works**", "%.1f".format(bestGain)) +
                    tr("(+{0} dB, output={1}) — use the speaker approach", "%.1f".format(spGain), spOut) to true
            else ->
                tr("❌ No loopback in either the headset or speaker group (headset {0} dB / ", "%.1f".format(gain)) +
                    tr("speaker {0} dB)", "%.1f".format(spGain)) to false
        }

        L.i(
            "HeadsetLoopTest verdict=$verdict output=$outDev input=$inDev " +
                "gain=${"%.1f".format(gain)}dB"
        )

        return Result(
            silentDb = silent,
            loopDb = loopDb,
            gainDb = gain,
            outputDevice = outDev,
            inputDevice = inDev,
            audioSource = usedSource,
            sampleRate = usedRate,
            verdict = verdict,
            ok = ok,
            scoStarted = scoStarted,
            scoGainDb = scoGain,
            scoOutputDevice = scoOutDev,
            speakerSilentDb = spSilent,
            speakerLoopDb = spLoop,
            speakerGainDb = spGain,
            speakerOutputDevice = spOut,
            speakerVerdict = spVerdict,
        )
    }

    /**
     * Speaker-path measurement: use the **phone's built-in microphone** to pick up sound played by the **loudspeaker**.
     *
     * This is the route actually taken by no-root voice changers of the "voice box" kind, and the only remaining
     * non-root path after the headset route failed. Criteria as in the headset version: playback energy must be
     * clearly above the silence baseline.
     *
     * Key design: **use a difference, not absolute values**. Record 1.2 s of silence for a baseline, then play
     * while recording for 3 s; subtracting the two cancels ambient floor noise and AGC drift.
     *
     * @return Triple(silence dBFS, playback dBFS, actual output device name)
     */
    private fun measureSpeakerLoop(ctx: Context, wav: File): Triple<Double, Double, String> {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager

        // Speaker group: take the MEDIA path (avoid the VOICE_COMMUNICATION call chain),
        // with source MIC/VOICE_RECOGNITION -- close to the input QQ recording actually uses.
        var rec: AudioRecord? = null
        val srcTry = intArrayOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
        )
        val rateTry = intArrayOf(48000, 16000)
        outer2@ for (s in srcTry) {
            for (r in rateTry) {
                val minSz = AudioRecord.getMinBufferSize(
                    r, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
                )
                if (minSz <= 0) continue
                val a = try {
                    AudioRecord.Builder()
                        .setAudioSource(s)
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(r)
                                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                                .build()
                        )
                        .setBufferSizeInBytes(max(minSz * 2, r / 5 * 2))
                        .build()
                } catch (_: Throwable) { null }
                if (a != null && a.state == AudioRecord.STATE_INITIALIZED) {
                    rec = a; break@outer2
                }
                try { a?.release() } catch (_: Exception) {}
            }
        }
        val recorder = rec ?: return Triple(-140.0, -140.0, tr("Can't create AudioRecord"))

        var mp: MediaPlayer? = null
        var outName = tr("Unknown")
        try {
            // --- Silence baseline ---
            recorder.startRecording()
            val silent = readEnergy(recorder, 2.0)

            // --- Start playback (speaker: USAGE_MEDIA + volume maxed) ---
            val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val oldVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            am.setStreamVolume(AudioManager.STREAM_MUSIC, maxVol, 0)
            mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                setDataSource(wav.absolutePath)
                isLooping = true
                prepare()
                start()
            }
            Thread.sleep(400)
            outName = (if (android.os.Build.VERSION.SDK_INT >= 28) runCatching { mp.getRoutedDevice()?.productName?.toString() }.getOrNull() else null)
                ?: tr("Unknown")

            val loop = readEnergy(recorder, 3.0)
            L.i("SpeakerLoop silence=${"%.1f".format(silent)} playback=${"%.1f".format(loop)} " +
                "output=$outName volume=$maxVol/$maxVol")

            am.setStreamVolume(AudioManager.STREAM_MUSIC, oldVol, 0)
            return Triple(silent, loop, outName)
        } catch (t: Throwable) {
            L.e("SpeakerLoop failed", t)
            return Triple(-140.0, -140.0, tr("Failed: {0}", t.message))
        } finally {
            try { recorder.stop() } catch (_: Exception) {}
            try { recorder.release() } catch (_: Exception) {}
            try { mp?.stop() } catch (_: Exception) {}
            try { mp?.release() } catch (_: Exception) {}
        }
    }

    /** Record only, return RMS in dBFS */
    private fun measure(rec: AudioRecord, playFile: File?, seconds: Double, loop: Boolean): Double {
        rec.startRecording()
        return readEnergy(rec, seconds.toDouble())
    }

    /** Re-measure the silence baseline (for the SCO control) */
    private fun measureSilent(rec: AudioRecord): Double {
        rec.startRecording()
        return readEnergy(rec, 2.0)
    }

    /** Record while playing a wav, return (energy dBFS, actual output device name) */
    private fun measureWithPlayback(
        ctx: Context,
        rec: AudioRecord,
        wav: File,
    ): Pair<Double, String> {
        var mp: MediaPlayer? = null
        var outName = tr("Unknown")

        try {
            mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(wav.absolutePath)
                isLooping = true
                prepare()
                start()
            }
            // Wait for the path to come up before reading the device name
            Thread.sleep(300)
            outName = (if (android.os.Build.VERSION.SDK_INT >= 28) runCatching { mp.getRoutedDevice()?.productName?.toString() }.getOrNull() else null)
                ?: tr("Unknown")

            rec.startRecording()
            val e = readEnergy(rec, 3.0)
            return e to outName
        } catch (t: Throwable) {
            L.e("HeadsetLoopTest playback failed", t)
            return -140.0 to tr("Playback failed: {0}", t.message)
        } finally {
            try { mp?.stop() } catch (_: Exception) {}
            try { mp?.release() } catch (_: Exception) {}
        }
    }

    /** Read for `seconds` seconds, return RMS in dBFS */
    private fun readEnergy(rec: AudioRecord, seconds: Double): Double {
        val rate = rec.sampleRate
        val total = (rate * seconds).toInt()
        val buf = ShortArray(1024)
        var sum2 = 0.0
        var got = 0
        while (got < total) {
            val n = rec.read(buf, 0, buf.size)
            if (n <= 0) {
                if (n < 0) break
                continue
            }
            for (i in 0 until n) {
                val v = buf[i] / 32768.0
                sum2 += v * v
            }
            got += n
        }
        if (got == 0) return -140.0
        L.i("HeadsetLoopTest read $got samples, peak=${"%.3f".format(sqrt(sum2 / got) * 3.3)}")
        return dbOf(sqrt(sum2 / got))
    }
}
