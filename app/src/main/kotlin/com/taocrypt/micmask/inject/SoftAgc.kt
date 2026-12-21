/*
 * MicMask — GPL-3.0-or-later
 *
 * Software automatic gain control (2.1.1-alpha.18): when switching to a low-gain recording source (on the vivo V2329A, source 6 is about 25 dB below source 7; measured block levels -59~-64 dB vs -34~-37 dB),
 * pull speech back up to its pre-switch level, otherwise the AI silence gate (-60 dB) treats the whole block as silence and skips it, so the target records silence.
 *  - Target: keep speech-frame (10 ms RMS) peaks at [targetDb] (the measured pre-switch speech peak, clamped to -45 ~ -20 dB)
 *  - Gain 0 ~ [maxGainDb] (30 dB); gain decreases fast (1 dB/frame), increases slowly (0.1 dB/frame ≈ 10 dB/s)
 *  - Noise gate: when the frame level is below "noise floor + 10 dB" and below the voiced criterion above [gateDb], cap total gain at ≤ 6 dB (opens at 3 dB/frame, closes at 0.3 dB/frame)
 *  - Soft-limit the output (compress above 0.9) to avoid clipping at high gain
 * When disabled, only measure levels ([lastRawDb] / [secPeak]) for source-switch decisions.
 */
package com.taocrypt.micmask.inject

import kotlin.math.log10
import kotlin.math.pow

class SoftAgc {
    @Volatile var enabled = false; private set
    var targetDb = -32f; private set
    var maxGainDb = 30f
    var gateDb = -80f
    private var peakDb = -90f
    private var floorDb = -90f
    private var gainDb = 0f
    private var gateAttDb = 0f
    private var lastLin = 1f
    /** Most recent frame's raw (pre-gain) level */
    var lastRawDb = -120f; private set
    /** Maximum raw level within the current second (cleared when taken via takeSecPeak) */
    private var secPeak = -200f

    fun start(refDb: Float, initGainDb: Float) {
        targetDb = refDb.coerceIn(-45f, -20f)
        gainDb = initGainDb.coerceIn(0f, maxGainDb)
        peakDb = targetDb - gainDb
        floorDb = -90f; gateAttDb = 0f
        lastLin = dbToLin(gainDb)
        enabled = true
    }

    fun stop() { enabled = false; gainDb = 0f; gateAttDb = 0f; lastLin = 1f }

    /** Current total gain (dB, including the noise gate) */
    fun gainNowDb(): Float = if (enabled) gainDb + gateAttDb else 0f

    /** Take this second's raw level peak (-200 when there were no frames) */
    fun takeSecPeak(): Float { val p = secPeak; secPeak = -200f; return p }

    /** Process one frame in place */
    fun process(buf: ShortArray, n: Int) {
        if (n <= 0) return
        var e = 0.0
        for (i in 0 until n) { val x = buf[i] / 32768.0; e += x * x }
        val db = (10 * log10(e / n + 1e-12)).toFloat()
        lastRawDb = db
        if (db > secPeak) secPeak = db
        if (!enabled) return
        // Noise floor: follow drops immediately, rise only 0.02 dB per frame (2 dB/s)
        floorDb = if (db < floorDb) db else minOf(floorDb + 0.02f, db)
        val voiced = db > maxOf(gateDb, floorDb + 10f)
        if (voiced) {
            peakDb = if (db > peakDb) peakDb + (db - peakDb) * 0.3f else maxOf(db, peakDb - 0.03f)
        }
        val want = (targetDb - peakDb).coerceIn(0f, maxGainDb)
        gainDb = if (want < gainDb) maxOf(want, gainDb - 1f) else minOf(want, gainDb + 0.1f)
        val attWant = if (voiced) 0f else -(gainDb - 6f).coerceAtLeast(0f)
        gateAttDb = if (attWant > gateAttDb) minOf(attWant, gateAttDb + 3f) else maxOf(attWant, gateAttDb - 0.3f)
        val lin = dbToLin(gainDb + gateAttDb)
        val l0 = lastLin
        for (i in 0 until n) {
            val g = l0 + (lin - l0) * (i + 1) / n
            var y = buf[i] / 32768f * g
            val a = kotlin.math.abs(y)
            if (a > 0.9f) y = (if (y > 0) 1f else -1f) * (0.9f + 0.1f * kotlin.math.tanh(((a - 0.9f) / 0.1f).toDouble()).toFloat())
            buf[i] = (y * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        lastLin = lin
    }

    private fun dbToLin(db: Float): Float = 10.0.pow(db / 20.0).toFloat()
}
