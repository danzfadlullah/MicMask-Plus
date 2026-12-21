package com.taocrypt.micmask

/**
 * fork: explanatory data for the experimental-feature warning dialog (enabled pros/cons copy).
 * titleZh reuses the existing title strings of each toggle; what/pros/cons are new fork copy.
 * The English and Indonesian text lives in assets/i18n/en.json and id.json, guarded for consistency by ExperimentalSpecsTest.
 */
data class ExpWarnSpec(
    val key: String,
    val title: String,
    val what: String,
    val pros: List<String>,
    val cons: List<String>,
)

object ExperimentalSpecs {
    val ALL: List<ExpWarnSpec> = listOf(
        ExpWarnSpec(
            "dn_in", "Input noise reduction",
            "When on, steady background noise (fans, electrical hum) is suppressed before the audio reaches the model, so it won't be \"sung\" by the model.",
            listOf("Useful when your recording method has no system noise reduction", "Cleaner voice in noisy rooms"),
            listOf("Uses a bit more processing power", "Your voice may sound a bit thin"),
        ),
        ExpWarnSpec(
            "dn_out", "Output noise reduction",
            "Runs noise reduction again on the converted voice to remove synthesized hiss.",
            listOf("Cleaner result, less harsh", "Nice for quiet listening"),
            listOf("Voice may sound slightly muffled", "Adds a tiny bit of latency"),
        ),
        ExpWarnSpec(
            "vocoder_npu", "Vocoder",
            "Hands the synthesizer's last stage to the Dimensity NPU. Each voice compiles once (~5 s) and is verified against the original model; falls back to CPU if the check fails.",
            listOf("Faster synthesis, lighter CPU load", "May reduce latency"),
            listOf("First use takes a little waiting", "A few voices may fail the check and fall back"),
        ),
        ExpWarnSpec(
            "hub_npu", "HuBERT / pitch on NPU",
            "Hands content features (HuBERT) and pitch (RMVPE) to the Dimensity NPU. First use generates and compiles them on your phone (~10–40 s) and takes ~1.2 GB of storage.",
            listOf("Feature extraction is much faster", "Overall latency may drop a lot"),
            listOf("Takes ~1.2 GB of storage", "May be unavailable on some devices (falls back to CPU automatically)"),
        ),
        ExpWarnSpec(
            "formant_envelope", "Envelope (experimental)",
            "Shifts only the formant (voice thickness), pitch stays the same; also processes unvoiced consonants.",
            listOf("Pitch stays exactly the same", "Fine-tune how thick/thin your voice sounds"),
            listOf("Uses more CPU than the default (~30 ms more)", "Effect varies by voice and may sound unnatural"),
        ),
        ExpWarnSpec(
            "phase_lock", "Phase lock",
            "Connects the phase at block boundaries; switching reloads the model (a few seconds pause).",
            listOf("Fewer tiny clicks between blocks", "Smoother transitions"),
            listOf("Switching reloads the model", "Effect is subtle; not obvious on every device"),
        ),
        ExpWarnSpec(
            "first_speech", "First-phrase buffer guard (experimental)",
            "Keeps a bit more output buffer for your first words after silence, so they don't get swallowed.",
            listOf("First words less likely to get cut", "Takes effect instantly, no model reload"),
            listOf("Speech onset delayed slightly (up to one block)", "This switch only shows on Snapdragon devices"),
        ),
        ExpWarnSpec(
            "fused_neon", "Fused NEON processing (experimental)",
            "Merges several synthesis steps into one; no effect unless your vocoder uses NEON.",
            listOf("May stutter less and lower latency slightly", "Takes effect instantly"),
            listOf("Experimental; gains vary by device", "Usually doesn't need to be on"),
        ),
        ExpWarnSpec(
            "sched_mode", "Scheduling mode",
            "Scheduling decides what happens when processing falls behind; switching reloads the model and invalidates previous benchmark results.",
            listOf("PR #3 is the Dimensity-optimized path", "alpha.27-style scheduling feels closer to older versions"),
            listOf("Wrong choice may stutter more or add latency", "Switching pauses a few seconds"),
        ),
        ExpWarnSpec(
            "backlog", "Input backlog handling",
            "How to handle audio piling up when processing falls behind; bigger values handle stutter better but add latency.",
            listOf("3 blocks breaks up the least", "Compresses silent pauses first, speech isn't dropped right away"),
            listOf("Latency grows with the value (~1.5 s buffer at 3 blocks)", "Bigger values feel less responsive"),
        ),
        ExpWarnSpec(
            "pin_big", "Pin inference to big cores (allow comparing core layouts in benchmark)",
            "Pins inference to the performance big cores; changing it invalidates previous benchmark results.",
            listOf("More stable under alpha.27 scheduling", "Lets benchmarks compare core layouts"),
            listOf("Uses more battery and heats up more", "Changing it invalidates old benchmark results"),
        ),
        ExpWarnSpec(
            "adpf", "Tighter performance hint target (ADPF)",
            "Tells the system each block should finish within 60% of its length, so it throttles less often.",
            listOf("Throttles less often, steadier performance", "Takes effect instantly"),
            listOf("Runs hotter and uses more battery", "Older devices may hit thermal limits sooner"),
        ),
        ExpWarnSpec(
            "npu_grey", "Fall back to NEON when NPU check falls short",
            "When the NPU vocoder check narrowly fails, tries NEON fp16 first (only if it keeps up), otherwise ORT.",
            listOf("Adds a middle option instead of falling straight back to CPU", "Voices that narrowly fail can still get acceleration"),
            listOf("Only useful for Snapdragon NPU", "Adds CPU load"),
        ),
    )

    fun byKey(key: String): ExpWarnSpec? = ALL.firstOrNull { it.key == key }
}
