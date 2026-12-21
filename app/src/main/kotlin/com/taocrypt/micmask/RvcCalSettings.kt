package com.taocrypt.micmask

/**
 * Benchmark-configuration identity (pure logic, unit-testable): only items that truly decide compute allocation -- tier (block length), threads, core pinning,
 * vocoder / HuBERT NPU / fused-compute bits, retrieval on or off. Model-file identity (path / size / mtime), system fingerprint, ORT version, CPU topology and
 * the benchmark scheme ([RvcTuner.CAL_LOGIC]) are in [RvcTuner.cacheKey] separately.
 *
 * Excluded (sidefx fix): silence threshold, retrieval ratio, loudness following, formant, phase locking, noise reduction, voiceprint threshold / voiceprint focus (including loudspeaker-mode focus temporarily falling back to the voiceprint threshold),
 * AEC, recording source, auto gain (including the gain cap in loudspeaker mode), and the pitch-algorithm bit (FCPE_FLAG) and silence-segment protection -- these apply directly to the engine or input path during conversion,
 * neither invalidating measured configurations nor rebuilding engines.
 *
 * s3 (2026-12): removed app install time (lastUpdateTime). It invalidated all benchmark configurations on every app upgrade, opposite to d01eb35's "no re-benchmark on upgrade" intent;
 * to invalidate, change [RvcTuner]'s benchmark scheme instead.
 */
object RvcCalSettings {
    fun of(tier: Int, feat: Int, syn: Int, pin: Boolean, indexRate: Float, vocoder: Int): String =
        listOf("s3", tier, feat, syn, pin, if (indexRate > 0.01f) "idx" else "noidx", vocoder and LiveRvc.FCPE_FLAG.inv()).joinToString("|")
}
