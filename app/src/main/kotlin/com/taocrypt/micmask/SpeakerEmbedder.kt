package com.taocrypt.micmask

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer

/**
 * Speaker embedding (for the voiceprint gate): 3D-Speaker CAM++ general Chinese model, exported to ONNX by sherpa-onnx.
 * Input x[N, T, 80] ([SpeakerFbank] fbank + CMN), output embedding[N, 192].
 * Depends only on the ONNX Runtime Java API (works in the App and shell processes and on desktop JVM).
 *
 * The model is not bundled in the APK; it is downloaded on demand to ModelStore.internalDir when the voiceprint gate is enabled (see Voiceprint.kt).
 * License: Apache-2.0 (3D-Speaker / ModelScope iic/speech_campplus_sv_zh-cn_16k-common; ONNX export k2-fsa/sherpa-onnx, Apache-2.0), see NOTICE.md.
 */
class SpeakerEmbedder(file: File, threads: Int = 1) : java.io.Closeable {
    companion object {
        const val MODEL = "3dspeaker_speech_campplus_sv_zh-cn_16k-common.onnx"
        const val SHA256 = "e6af4d4c444f3dab01d991bb9b7d5af98eb979e329f6c8880a19d5553561ed25"
        const val SIZE = 28281139L
        const val DIM = 192
        /** Download URLs (same file, tried in order; hf-mirror first for China) */
        val URLS = listOf(
            "https://hf-mirror.com/csukuangfj/speaker-embedding-models/resolve/main/$MODEL",
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/$MODEL",
            "https://huggingface.co/csukuangfj/speaker-embedding-models/resolve/main/$MODEL",
        )
        /** Fewer frames than this (about 0.3 s) does not count */
        const val MIN_FRAMES = 30
    }

    private val env = OrtEnvironment.getEnvironment()
    private val sess: OrtSession = env.createSession(file.absolutePath, OrtSession.SessionOptions().apply {
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        setIntraOpNumThreads(threads.coerceIn(1, 2))
        setInterOpNumThreads(1)
    })
    private val inName = sess.inputNames.first()

    /** [x16]: 16 kHz, [-1,1]. Returns the embedding (not normalized); null if too short */
    fun embed(x16: FloatArray): FloatArray? {
        val t = SpeakerFbank.frames(x16.size)
        if (t < MIN_FRAMES) return null
        val feat = SpeakerFbank.compute(x16)
        OnnxTensor.createTensor(env, FloatBuffer.wrap(feat), longArrayOf(1, t.toLong(), SpeakerFbank.MELS.toLong())).use { inp ->
            sess.run(mapOf(inName to inp)).use { r ->
                val v = r.get(0).value
                @Suppress("UNCHECKED_CAST")
                return (v as Array<FloatArray>)[0].copyOf()
            }
        }
    }

    override fun close() { runCatching { sess.close() } }
}
