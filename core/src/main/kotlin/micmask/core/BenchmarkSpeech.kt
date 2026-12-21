package micmask.core

/** The same bundled voice clip is used to replay each candidate configuration; both the App and shell processes read it from their own class loader. */
object BenchmarkSpeech {
    fun read48k(): ShortArray {
        val stream = checkNotNull(BenchmarkSpeech::class.java.getResourceAsStream("/micmask/bench-speech.wav")) {
            "Missing bundled benchmark speech bench-speech.wav"
        }
        val wav = stream.use { Wav.read(it.readBytes()) }
        check(wav.sampleRate == 48_000 && wav.samples.size == 6 * 48_000) { "Benchmark speech length or sample rate abnormal" }
        return ShortArray(wav.samples.size) { (wav.samples[it] * 32768f).toInt().toShort() }
    }
}
