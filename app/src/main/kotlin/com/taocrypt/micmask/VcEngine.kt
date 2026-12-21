package com.taocrypt.micmask

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import micmask.core.FaissIvfIndex
import micmask.core.RvcConfig
import micmask.core.RvcPipeline
import micmask.core.Wav
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * On-device inference engine: holds the trio of ONNX sessions and runs the full RVC pipeline.
 *
 * One-time session loading + one convert: inherently "offline batch" semantics;
 * real-time voice changing (AAudio low latency) goes through a separate native path, not here.
 *
 * [modelDirs] is ordered by priority; same-named files are searched directory by directory (external private dir / internal private dir).
 */
class VcEngine(private val modelDirs: List<File>) {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private var netG: OrtSession? = null
    private var hubert: OrtSession? = null
    private var rmvpe: OrtSession? = null
    private var index: FaissIvfIndex? = null
    private var pipeline: RvcPipeline? = null

    val loaded: Boolean get() = pipeline != null

    /** Per-stage timings (ms) */
    fun timings(): Map<String, Long> = pipeline?.timings ?: emptyMap()

    private fun need(name: String): File =
        modelDirs.asSequence().map { File(it, name) }
            .firstOrNull { it.exists() && it.length() > 1024 }
            ?: throw IllegalStateException(
                tr("Can't find {0}; searched: {1}", name, modelDirs.joinToString(" | ") { it.absolutePath })
            )

    fun load(
        withIndex: Boolean = true,
        threads: Int = 0,
        ep: String = "cpu",
        profileDir: File? = null,
        onLog: (String) -> Unit = {},
    ) {
        if (loaded) return
        // Measured gotcha (2026-09-30): calling setIntraOpNumThreads "explicitly" (even setting 1)
        // makes ORT switch to another thread-pool/kernel path, and the same INT8 graph's output shifts systematically
        // (hubert_dyn8 cos vs reference 1.0000 -> 0.9941). Not setting it is bit-identical to the reference.
        // So the default threads = 0 follows the ORT default; pass a value explicitly only when pinning cores.
        val epName = ep.trim().lowercase()

        fun newOpts(profile: Boolean): OrtSession.SessionOptions =
            OrtSession.SessionOptions().apply {
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                if (threads > 0) setIntraOpNumThreads(threads)
                setInterOpNumThreads(1)
                // Optional execution providers: XNNPACK optimizes quantized convolution well on ARM; NNAPI can offload ops to NPU/GPU
                when (epName) {
                    "xnnpack" -> try {
                        addXnnpack(HashMap())
                    } catch (t: Throwable) {
                        L.e("addXnnpack failed, falling back to CPU", t)
                    }
                    "nnapi" -> try {
                        addNnapi()
                    } catch (t: Throwable) {
                        L.e("addNnapi failed, falling back to CPU", t)
                    }
                }
                if (profile) profileDir?.let {
                    it.mkdirs()
                    try {
                        enableProfiling(it.absolutePath)
                    } catch (t: Throwable) {
                        L.e("enableProfiling failed", t)
                    }
                }
            }

        val opts = newOpts(profile = false)
        // net_g profiling gets its own session (otherwise three sessions would fight over one profile file)
        val netGOpts = if (profileDir != null) newOpts(profile = true) else opts
        L.i("session options: intraOp=${if (threads > 0) threads.toString() else "default(auto)"} interOp=1 ep=$epName profile=${profileDir != null}")

        val t0 = System.currentTimeMillis()

        val fHubert = need(ModelStore.HUBERT)
        onLog(tr("Loading HuBERT ... {0}", fHubert.parentFile?.name))
        L.i("load hubert: ${fHubert.absolutePath} (${fHubert.length() / 1048576} MB)")
        hubert = env.createSession(fHubert.absolutePath, opts)

        val fRmvpe = need(ModelStore.RMVPE)
        onLog(tr("Loading RMVPE ..."))
        L.i("load rmvpe: ${fRmvpe.absolutePath} (${fRmvpe.length() / 1048576} MB)")
        rmvpe = env.createSession(fRmvpe.absolutePath, opts)

        val fNetG = need(ModelStore.NET_G)
        onLog(tr("Loading net_g ..."))
        L.i("load net_g: ${fNetG.absolutePath} (${fNetG.length() / 1048576} MB)")
        netG = env.createSession(fNetG.absolutePath, netGOpts)

        if (withIndex) {
            val idxFile = modelDirs.asSequence().map { File(it, ModelStore.INDEX) }
                .firstOrNull { it.exists() && it.length() > 1024 }
            if (idxFile != null) {
                onLog(tr("Loading retrieval index ..."))
                L.i("load index: ${idxFile.absolutePath}")
                try {
                    index = FaissIvfIndex.load(idxFile)
                } catch (t: Throwable) {
                    L.e("index load failed, degrading to no retrieval", t)
                    onLog(tr("Index failed to load, skipped"))
                    index = null
                }
            } else {
                L.i("index missing, skipping retrieval")
            }
        }

        pipeline = RvcPipeline(env, netG!!, hubert!!, rmvpe!!, index) { st, pc -> prog(st, pc) }
        L.i("engine ready in ${System.currentTimeMillis() - t0} ms (index=${index != null})")
        onLog(tr("Model ready"))
    }

    /**
     * Set net_g block parallelism (1 = serial). Debug path only, for comparing parallel gains.
     */
    fun setBlockParallelism(n: Int) {
        pipeline?.blockParallelism = n
        L.i("net_g block parallelism -> $n")
    }

    /**
     * Release the net_g session to force ORT to flush profiling results to disk.
     * Debug path only (the engine is unusable afterwards).
     */
    fun flushProfileAndUnload() {
        try { netG?.close() } catch (_: Exception) {}
        netG = null
        pipeline = null
    }

    /** Stage-progress forwarding; throwing in the callback aborts (cancels) between stages */
    @Volatile private var prog: (String, Float) -> Unit = { _, _ -> }

    fun convert(audio16k: FloatArray, cfg: RvcConfig, onProgress: (String, Float) -> Unit): FloatArray {
        val p = pipeline ?: throw IllegalStateException(tr("Model not loaded yet"))
        val t0 = System.currentTimeMillis()
        prog = onProgress
        val out = try { p.convert(audio16k, cfg.copy(captureDebug = false)) } finally { prog = { _, _ -> } }
        L.i(
            "convert done: in=${audio16k.size} out=${out.size} " +
                "elapsed=${System.currentTimeMillis() - t0}ms"
        )
        return out
    }

    // ---------------------------------------------------------------- verification helpers

    /**
     * Load the reference-exported `blocks_rnd.f32` ([blocks,192,T0], little-endian f32) as fixed noise.
     *
     * This is key to stage-by-stage alignment verification: different NSF random excitation decorrelates the waveform completely (cos ~0.4),
     * while spectrum/pitch stay consistent. Reusing the reference noise enables strict "same input + same noise" comparison.
     */
    fun installRndFromReference(file: File): Int {
        val p = pipeline ?: throw IllegalStateException(tr("Model not loaded yet"))
        val n = (file.length() / 4).toInt()
        val all = Wav.readF32(file, n)
        val per = 192 * p.blockFrames
        val blocks = if (per > 0) n / per else 0
        L.i("loaded reference noise ${file.name}: $n values -> $blocks blocks x $per")
        p.rndProvider = { blk ->
            if (blk in 0 until blocks) all.copyOfRange(blk * per, (blk + 1) * per) else null
        }
        return blocks
    }

    /** Capture every stage's intermediates and dump them to disk (stage-by-stage comparison against tools/android_ref/ reference) */
    fun convertWithDebugDump(audio16k: FloatArray, cfg: RvcConfig, outDir: File): FloatArray {
        val p = pipeline ?: throw IllegalStateException(tr("Model not loaded yet"))
        outDir.mkdirs()
        val out = p.convert(audio16k, cfg.copy(captureDebug = true))
        val names = ArrayList<String>()
        for ((k, v) in p.debug) {
            when (v) {
                is FloatArray -> {
                    Wav.writeF32(File(outDir, "dbg_$k.f32"), v); names += "dbg_$k.f32=${v.size}"
                }
                is LongArray -> {
                    File(outDir, "dbg_$k.i64").writeBytes(bytesOf(v)); names += "dbg_$k.i64=${v.size}"
                }
                is IntArray -> {
                    File(outDir, "dbg_$k.i32").writeBytes(bytesOf(v)); names += "dbg_$k.i32=${v.size}"
                }
                else -> names += "$k=${v}"
            }
        }
        L.i("debug dump: " + names.joinToString(", "))
        Wav.writeF32(File(outDir, "out_40000_dump.f32"), out)
        return out
    }

    private fun bytesOf(a: LongArray): ByteArray {
        val bb = ByteBuffer.allocate(a.size * 8).order(ByteOrder.LITTLE_ENDIAN)
        bb.asLongBuffer().put(a)
        return bb.array()
    }

    private fun bytesOf(a: IntArray): ByteArray {
        val bb = ByteBuffer.allocate(a.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        bb.asIntBuffer().put(a)
        return bb.array()
    }

    fun close() {
        try { netG?.close() } catch (_: Exception) {}
        try { hubert?.close() } catch (_: Exception) {}
        try { rmvpe?.close() } catch (_: Exception) {}
        netG = null; hubert = null; rmvpe = null; pipeline = null
    }
}
