package com.taocrypt.micmask

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import micmask.core.VocoderSplit
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.sin

/**
 * Native NEON fp16 vocoder (NSF-HiFiGAN dec, kernels ported from nasuiyile/mobile-rvc, MIT).
 *
 * Split approach: ORT runs the streaming synthesizer's front half (enc_p / flow / sine source, about 1/10 of compute), dec goes to libmicmask_vocoder.so.
 * Split artifacts are extracted on-device from the ONNX shipped with a voice/timbre, placed in the model directory's .voccache/:
 *   <model name>__<size>_<mtime>_f<format>.pre.onnx   front-half graph (ORT then generates a .ort cache via OrtLoad)
 *   <model name>__<size>_<mtime>_f<format>.mmvoc      dec weights (fp16) + 48k resampling tail
 *   <model name>__<size>_<mtime>_f<format>.json       tensor names, summary, first-verification result
 * First verification: run the original graph with extra z/har outputs appended, compare the native result with ORT's original output by SNR, below threshold records unavailable (falls back to the ORT full graph).
 */
object NeonVocoder {
    private const val DIR = ".voccache"
    /** Verification threshold: native fp32 reference vs measured ORT QDQ 7-23 dB (QDQ activation quantization noise), <=0 dB on structural errors */
    private const val CHECK_SNR_DB = 3.0

    @Volatile private var lib: Boolean? = null
    @Volatile var loadError: String? = null; private set

    /** Whether the so can load (only present in arm64 packages) */
    fun available(): Boolean {
        lib?.let { return it }
        synchronized(this) {
            lib?.let { return it }
            val ok = runCatching { System.loadLibrary("micmask_vocoder"); true }
                .onFailure { loadError = it.toString(); L.w("Native vocoder library load failed: $it") }.getOrDefault(false)
            lib = ok
            return ok
        }
    }

    /** Whether the CPU supports ARMv8.2 fp16 operations (HWCAP asimdhp + fphp) */
    fun fp16Supported(): Boolean = available() && runCatching { nFp16Supported() }.getOrDefault(false)

    @JvmStatic private external fun nFp16Supported(): Boolean
    @JvmStatic private external fun nLastError(): String
    @JvmStatic private external fun nCreate(path: String, threads: Int, fp16: Boolean): Long
    @JvmStatic private external fun nDescribe(h: Long): String
    @JvmStatic private external fun nInfo(h: Long, what: Int): Int
    @JvmStatic private external fun nRun(h: Long, z: FloatArray, t: Int, har: FloatArray, cond: FloatArray?, out: FloatArray, fused: Boolean): Int
    @JvmStatic private external fun nFree(h: Long)

    /** Split artifacts */
    class Split(val pre: File, val blob: File, val z: String, val har: String, val cond: String?, val summary: String, val meta: File)

    private fun stem(model: File) = "${model.nameWithoutExtension}__${model.length()}_${model.lastModified()}_f${VocoderSplit.FORMAT}"

    /** Delete this model's old splits, and splits whose original model no longer exists */
    private fun cleanup(model: File, dir: File) = runCatching {
        val keep = stem(model)
        dir.listFiles()?.forEach { x ->
            val base = x.name.substringBefore("__", "")
            val gone = base.isEmpty() || dir.parentFile?.listFiles()?.none { it.isFile && it.nameWithoutExtension == base } != false
            val stale = x.name.startsWith(model.nameWithoutExtension + "__") && !x.name.startsWith(keep + ".")
            if (x.isFile && (gone || stale)) x.delete()
        }
    }

    /** Called when deleting a model */
    fun dropCache(model: File) { File(model.parentFile, DIR).listFiles()?.filter { it.name.startsWith(model.nameWithoutExtension + "__") }?.forEach { it.deleteRecursively() } }
    fun size(modelDir: File) = File(modelDir, DIR).walkTopDown().filter { it.isFile }.sumOf { it.length() }
    fun clear(modelDir: File) = File(modelDir, DIR).deleteRecursively()

    /**
     * Get (generate if needed) the split artifacts. First time about 1-3 s (parse + write files), afterwards used directly.
     * Returns null = this model is unsupported or first verification failed (reason written to log / json).
     */
    /** Whether this thread's most recent [prepare] failed for insufficient Java heap (hot switches retry after the old voice/timbre is released based on this) */
    private val oomTl = ThreadLocal<Boolean>()
    var lastOom: Boolean
        get() = oomTl.get() == true
        set(v) = oomTl.set(v)

    /** Java heap usage, one line (for OOM logs) */
    fun heapLine(): String = Runtime.getRuntime().let { r -> "Heap ${(r.totalMemory() - r.freeMemory()) shr 20}/${r.maxMemory() shr 20} MB" }

    fun prepare(env: OrtEnvironment, model: File, threads: Int): Split? {
        val dir = File(model.parentFile, DIR)
        val s = stem(model)
        val pre = File(dir, "$s.pre.onnx"); val blob = File(dir, "$s.mmvoc"); val meta = File(dir, "$s.json")
        if (meta.isFile) {
            val j = runCatching { org.json.JSONObject(meta.readText()) }.getOrNull()
            if (j != null) {
                if (!j.optBoolean("ok", false)) { L.w("Vocoder ${model.name}: previously judged unavailable (${j.optString("why")}), using the ORT whole graph"); return null }
                if (pre.isFile && blob.isFile)
                    return Split(pre, blob, j.getString("z"), j.getString("har"), j.optString("cond").ifEmpty { null }, j.optString("summary"), meta)
            }
        }
        if (!runCatching { dir.mkdirs(); dir.isDirectory && dir.canWrite() }.getOrDefault(false)) { L.w("Vocoder: ${dir} is not writable"); return null }
        cleanup(model, dir)
        val t0 = System.nanoTime()
        // Stream the blob straight to disk (previously the whole thing was accumulated on the heap then written, blowing the 512 MB heap together with the old voice/timbre during hot switches, 12-13 iQOO Neo9 Pro)
        val blobTmp = File(dir, "$s.mmvoc.tmp")
        val plan = try { VocoderSplit.plan(VocoderSplit.map(model), blobTmp) } catch (e: VocoderSplit.Unsupported) {
            blobTmp.delete()
            L.w("Vocoder ${model.name} does not support native split: ${e.message}")
            writeMeta(meta, false, e.message ?: "", null); return null
        } catch (e: Throwable) {
            blobTmp.delete()
            if (e is OutOfMemoryError) lastOom = true
            L.e("Vocoder ${model.name} split failed${if (e is OutOfMemoryError) " (out of memory: ${heapLine()})" else ""}", e); return null
        }
        blob.delete(); if (!blobTmp.renameTo(blob)) { blobTmp.delete(); L.w("Vocoder: failed to write ${blob.name}"); return null }
        VocoderSplit.write(plan, pre, pruned = true)
        val tSplit = (System.nanoTime() - t0) / 1_000_000
        L.i("Vocoder split ${model.name} took ${tSplit}ms: ${plan.summary}")
        // First verification: original graph + extra outputs, compare native vs ORT in the same run
        val check = File(dir, "$s.check.onnx")
        val snr = try {
            VocoderSplit.write(plan, check, pruned = false)
            selfCheck(env, check, blob, plan.z, plan.har, plan.cond, threads)
        } catch (e: Throwable) { L.e("Vocoder check error (will retry on next load)", e); null } finally { check.delete() }
        if (snr == null || snr.isNaN()) { pre.delete(); blob.delete(); return null }   // On error record no conclusion, retry next time
        val ok = snr >= CHECK_SNR_DB
        val why = "Check SNR ${"%.1f".format(snr)} dB (threshold $CHECK_SNR_DB)"
        L.i("Vocoder check ${model.name}: $why → ${if (ok) "passed" else "failed, falling back to ORT"}")
        writeMeta(meta, ok, why, plan)
        if (!ok) { pre.delete(); blob.delete(); return null }
        return Split(pre, blob, plan.z, plan.har, plan.cond, plan.summary, meta)
    }

    private fun writeMeta(meta: File, ok: Boolean, why: String, plan: VocoderSplit.Plan?) = runCatching {
        val j = org.json.JSONObject().put("ok", ok).put("why", why).put("fmt", VocoderSplit.FORMAT)
        if (plan != null) j.put("z", plan.z).put("har", plan.har).put("cond", plan.cond ?: "").put("summary", plan.summary)
        meta.writeText(j.toString())
    }

    /** Synthesizer test input: random content features + undulating f0 (including unvoiced segments) */
    fun testInput(t: Int, emb: Int, seed: Int): Triple<FloatArray, LongArray, FloatArray> {
        val r = java.util.Random(seed.toLong())
        val ph = FloatArray(t * emb) { r.nextGaussian().toFloat() }
        val f0 = FloatArray(t) { i -> if ((i / 17 + seed) % 4 == 0) 0f else (180 + 60 * sin(i / 9.0 + seed)).toFloat() }
        val melMin = 1127 * ln(1 + 50 / 700.0); val melMax = 1127 * ln(1 + 1100 / 700.0)
        val pc = LongArray(t) { i ->
            val m = 1127 * ln(1 + f0[i] / 700.0)
            if (f0[i] <= 0) 1L else ((m - melMin) * 254 / (melMax - melMin) + 1).coerceIn(1.0, 255.0).toLong()
        }
        return Triple(ph, pc, f0)
    }

    private fun selfCheck(env: OrtEnvironment, check: File, blob: File, zN: String, harN: String, condN: String?, threads: Int): Double {
        val so = OrtSession.SessionOptions().apply { setIntraOpNumThreads(threads); setInterOpNumThreads(1) }
        env.createSession(check.absolutePath, so).use { s ->
            val emb = ((s.inputInfo["phone"]?.info as? ai.onnxruntime.TensorInfo)?.shape?.getOrNull(2)?.toInt() ?: 768).let { if (it > 0) it else 768 }
            val audioName = s.outputNames.first { it != zN && it != harN && it != condN }
            val dec = open(blob, threads, true)
            try {
                var sig = 0.0; var err = 0.0
                for (seed in 0 until 2) {
                    val (ph, pc, pf) = testInput(LiveRvc.T, emb, seed)
                    val o = runFull(env, s, ph, pc, pf, LiveRvc.T)
                    val ref = o[audioName]!!.first
                    val (z, zs) = o[zN]!!
                    val har = o[harN]!!.first
                    val cond = condN?.let { o[it]!!.first }
                    val y = dec.run(z, zs[2].toInt(), har, cond)
                    val n = minOf(ref.size, y.size)
                    for (i in 0 until n) { val d = (ref[i] - y[i]).toDouble(); sig += ref[i].toDouble() * ref[i]; err += d * d }
                }
                return 10 * log10(sig / maxOf(err, 1e-30))
            } finally { dec.close() }
        }
    }

    private fun runFull(env: OrtEnvironment, s: OrtSession, ph: FloatArray, pc: LongArray, pf: FloatArray, t: Int): Map<String, Pair<FloatArray, LongArray>> {
        OnnxTensor.createTensor(env, FloatBuffer.wrap(ph), longArrayOf(1, t.toLong(), (ph.size / t).toLong())).use { a ->
            OnnxTensor.createTensor(env, LongBuffer.wrap(pc), longArrayOf(1, t.toLong())).use { b ->
                OnnxTensor.createTensor(env, FloatBuffer.wrap(pf), longArrayOf(1, t.toLong())).use { c ->
                    s.run(LiveRvc.withPh0(env, s, mapOf("phone" to a, "pitch" to b, "pitchf" to c), 0f)).use { res ->
                        val m = HashMap<String, Pair<FloatArray, LongArray>>()
                        for ((k, v) in res) {
                            val tv = v as OnnxTensor; val fb = tv.floatBuffer; val y = FloatArray(fb.remaining()); fb.get(y)
                            m[k] = y to (tv.info as ai.onnxruntime.TensorInfo).shape
                        }
                        return m
                    }
                }
            }
        }
    }

    fun open(blob: File, threads: Int, fp16: Boolean, fused: Boolean = false): Dec {
        if (!available()) throw IllegalStateException("Native vocoder library unavailable: $loadError")
        val h = nCreate(blob.absolutePath, threads, fp16)
        if (h == 0L) throw IllegalStateException("Native vocoder creation failed: ${nLastError()}")
        return Dec(h, fused)
    }

    class Dec internal constructor(private var h: Long, fused: Boolean) : java.io.Closeable {
        private val layout = RvcVocoderLayout(fused)
        val fusedLayout get() = layout.fused && !layout.separateTrial
        internal val canTrySeparate get() = layout.canCompare
        internal var separateTrial: Boolean
            get() = layout.separateTrial
            set(value) { layout.separateTrial = value }
        val inChannels = nInfo(h, 0)
        val upp = nInfo(h, 1)
        val perFrame = nInfo(h, 2)
        val fp16 = nInfo(h, 3) == 1
        val preChannels = nInfo(h, 4)
        val desc: String = nDescribe(h)
        /** z[C*T] har[T*upp] cond[c0]? -> 48k waveform [T*480], held by the caller. */
        @Synchronized fun run(z: FloatArray, t: Int, har: FloatArray, cond: FloatArray?): FloatArray {
            check(h != 0L) { "Vocoder already released" }
            return layout.run({ useFused ->
                val out = FloatArray(t * perFrame)
                val r = nRun(h, z, t, har, cond, out, useFused)
                check(r == out.size) { "Native vocoder run failed: ${nLastError()} (samples=$r/${out.size})" }
                out
            }, { L.i("RVC_NEON_LAYOUT $it frames=$t") })
        }

        @Synchronized override fun close() { if (h != 0L) { nFree(h); h = 0L } }
    }
}
