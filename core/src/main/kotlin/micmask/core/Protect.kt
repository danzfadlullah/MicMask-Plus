package micmask.core

/**
 * Silence protection (RVC's protect) for realtime voice conversion; same convention as step 6 of [RvcPipeline]:
 *   w = (f0 > 0) ? 1 : protect; feat = retrieved feature * w + original feature * (1 - w)
 * Only meaningful when retrieval is on (index_rate > 0) and protect < 0.5: unvoiced / consonant / breathy frames use less of the retrieved feature,
 * reducing smearing of articulation by retrieval and breathing sounds being sung as pitched tones. protect = 0.5 disables it (upstream RVC convention).
 */
object Protect {
    /**
     * Modifies [phone] in place ([t] frames x [ed] dims; frame i uses frame fOff+i of [feats0], matching how phone is indexed).
     * [f0] corresponds frame-by-frame with phone (f0All[i+1] in realtime). Returns the number of protected (blended) frames.
     */
    fun apply(phone: FloatArray, ed: Int, t: Int, feats0: Array<FloatArray>, fOff: Int, f0: FloatArray, protect: Float): Int {
        if (feats0.isEmpty()) return 0
        val w = protect.coerceIn(0f, 0.5f)
        var n = 0
        for (i in 0 until t) {
            if (f0[i] > 0f) continue
            val b = feats0[minOf(fOff + i, feats0.size - 1)]
            val o = i * ed
            val m = minOf(ed, b.size)
            for (j in 0 until m) phone[o + j] = phone[o + j] * w + b[j] * (1f - w)
            n++
        }
        return n
    }

    /**
     * Same as [apply], but the original feature [raw] and [phone] are both flat [t] frames x [ed] dim arrays (since PR #3, realtime HuBERT outputs aligned flat features directly).
     * Returns the number of protected (blended) frames.
     */
    fun applyFlat(phone: FloatArray, raw: FloatArray, ed: Int, t: Int, f0: FloatArray, protect: Float): Int {
        val w = protect.coerceIn(0f, 0.5f)
        var n = 0
        for (i in 0 until minOf(t, f0.size)) {
            if (f0[i] > 0f) continue
            val o = i * ed
            if (o + ed > phone.size || o + ed > raw.size) break
            for (j in 0 until ed) phone[o + j] = phone[o + j] * w + raw[o + j] * (1f - w)
            n++
        }
        return n
    }
}
