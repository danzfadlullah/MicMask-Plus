package com.taocrypt.micmask

import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.flatbuffers.FlatBufferBuilder
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * MediaTek NPU (MediaTek NeuroPilot, via LiteRT CompiledModel + litert-npu-runtime-mediatek) vocoder. Since 2.1.4-alpha.7, testing.
 *
 * Same idea as the Snapdragon NPU vocoder (QnnVocoder): write the dec graph directly on-device from the MMVOC16 weights in the split artifact, run in fp16 on the NPU,
 * the 48k resampling tail stays on CPU (perftest measured graphs with the tail computing wrong on the MediaTek NPU, 2.6 dB). Differences:
 *  - The graph is written directly as .tflite (hand-written FlatBuffer), layout NWC: z [1,1,T,C], h<i> [1,1,L_i,s_i] (har in original order, no polyphase rearrangement on CPU),
 *    output y [1,1,T*upp,1]; only CONV_2D / TRANSPOSE_CONV / LEAKY_RELU / ADD / MUL / TANH, no TRANSPOSE, RESHAPE, SLICE.
 *    Sandbox prototype (the same model via onnx2tf: 395 ops -> this writing style: 204 ops) vs ORT CPU 115.8 dB (Dingzhen 40k) / 110.6 dB (default voice/timbre 48k).
 *  - No component download: LiteRT and the MediaTek dispatch / compiler plugins ship with the app (Google Maven, Apache-2.0); NeuronAdapter uses the phone's built-in one.
 *  - First compiled on-device per voice/timbre + block length (perftest measured about 4 seconds), compile cache placed at <split dir>/<stem>.mtk<T>_<version>.cache/, afterwards loading takes about 0.1 seconds.
 *  - First compared against the fp32 native vocoder (fixed samples + hysteresis, threshold same as QnnVocoder), on failure record the conclusion and never retry.
 * Used only when "vocoder" is set to NPU (auto mode does not try it, and the testing stage does not change MediaTek default behavior).
 */
object MtkVocoder {
    /** Cache file name infix: rebuilt when the graph writing style or LiteRT version changes */
    const val VERSION = "g1-lrt242"
    private const val RULE = 1

    private val verdicts = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    /**
     * mtknpu8: in-process "read/write gate" for the MediaTek NPU. Inference (vocoder / HuBERT / pitch) takes a read lock and may run in parallel; loading a new model from cache takes the write lock,
     * during which no new inference starts. MT6991 measured (12-12 23:34): during a hot voice/timbre switch the new voice/timbre's NPU vocoder loaded in the background and collided with the old voice/timbre's running NPU inference,
     * the old voice/timbre's block stalled 3002 ms, new-model preparation dragged to 3443 ms (about 0.6 s without collision on the same machine), old voice/timbre stream break + 2.3 s backlog.
     * First compile (empty cache) takes no write lock: compiling takes 4-16 s and holding the lock would stall the old voice/timbre entirely; the write lock waits at most [GATE_WAIT_MS], and does not wait if unavailable.
     */
    @PublishedApi internal val gate = java.util.concurrent.locks.ReentrantReadWriteLock(true)
    private const val GATE_WAIT_MS = 1500L
    internal inline fun <T> infer(block: () -> T): T { val l = gate.readLock(); l.lock(); try { return block() } finally { l.unlock() } }
    /** Take the write lock when loading from cache; returns whether taken (release with [unloadGate] when taken) */
    internal fun loadGate(fresh: Boolean, what: String): Boolean {
        if (fresh) return false
        val ok = runCatching { gate.writeLock().tryLock(GATE_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (!ok) L.w("$what: waited more than ${GATE_WAIT_MS}ms for an NPU inference gap, loading directly without waiting")
        return ok
    }
    internal fun unloadGate(held: Boolean) { if (held && gate.isWriteLockedByCurrentThread) gate.writeLock().unlock() }
    private val rejectSnr = ThreadLocal<Double?>()
    fun lastRejectSnr(): Double? = rejectSnr.get()

    /** MediaTek + Android 12 or later + LiteRT considers this device usable; result cached */
    val supported: Boolean by lazy {
        if (!CpuPin.mediaTek || android.os.Build.VERSION.SDK_INT < 31) return@lazy false
        val ok = runCatching { com.google.ai.edge.litert.NpuCompatibilityChecker.Mediatek.isDeviceSupported() }
            .onFailure { L.w("Dimensity NPU: LiteRT compatibility check error (${it.javaClass.simpleName}: ${it.message}), treating as available, will automatically fall back to CPU on failure") }
            .getOrDefault(true)
        if (!ok) L.i("Dimensity NPU: LiteRT judges this device (${soc()}) not in the support list, trying as available, will automatically fall back to CPU on failure")
        true
    }

    internal fun soc(): String = if (android.os.Build.VERSION.SDK_INT >= 31) "${android.os.Build.SOC_MANUFACTURER} ${android.os.Build.SOC_MODEL}" else android.os.Build.HARDWARE

    /** The app's native library directory (LiteRT looks up the MediaTek compiler plugin / dispatch libraries here); also findable via classLoader in the shell process */
    fun libDir(): String? = runCatching {
        (MtkVocoder::class.java.classLoader as? dalvik.system.BaseDexClassLoader)?.findLibrary("LiteRtDispatch_MediaTek")?.let { File(it).parent }
    }.getOrNull()

    // ------------------------------------------------------------ TFLite writing (hand-written FlatBuffer, schema v3)

    private const val ADD = 0; private const val CONV_2D = 3; private const val MUL = 18; private const val TANH = 28
    private const val TRANSPOSE_CONV = 67; private const val LEAKY_RELU = 98
    private const val OPT_CONV = 1; private const val OPT_ADD = 11; private const val OPT_MUL = 21; private const val OPT_TCONV = 49; private const val OPT_LRELU = 75

    internal class Tn(val name: String, val shape: IntArray, val type: Byte = 0, val bytes: Int = 0, val fill: ((ByteBuffer) -> Unit)? = null)
    internal class Op(val code: Int, val ins: IntArray, val outs: IntArray, val optType: Int, val opt: ((FlatBufferBuilder) -> Int)?)

    internal class G {
        val ts = ArrayList<Tn>(); val ops = ArrayList<Op>(); val ins = ArrayList<Int>()
        var n = 0
        fun add(t: Tn): Int { ts += t; return ts.size - 1 }
        fun act(p: String, shape: IntArray) = add(Tn("${p}_${n++}", shape))
        fun input(name: String, shape: IntArray) = add(Tn(name, shape)).also { ins += it }
        fun floats(p: String, shape: IntArray, count: Int, fill: (ByteBuffer) -> Unit) = add(Tn("${p}_${n++}", shape, 0, count * 4, fill))
        fun len(x: Int) = ts[x].shape[2]
        fun ch(x: Int) = ts[x].shape[3]

        /** CONV_2D (1D convolution, SAME, stride 1): w filled as [co][1][k][ci] */
        fun conv(x: Int, co: Int, ci: Int, k: Int, dil: Int, bias: FloatArray?, p: String, wFill: (ByteBuffer) -> Unit): Int {
            val w = floats("${p}_w", intArrayOf(co, 1, k, ci), co * k * ci, wFill)
            val b = floats("${p}_b", intArrayOf(co), co) { bb -> for (i in 0 until co) bb.putFloat(bias?.get(i) ?: 0f) }
            val y = act(p, intArrayOf(1, 1, len(x), co))
            ops += Op(CONV_2D, intArrayOf(x, w, b), intArrayOf(y), OPT_CONV) { fb ->
                fb.startTable(7); fb.addInt(1, 1, 0); fb.addInt(2, 1, 0); fb.addInt(4, dil, 1); fb.endTable()
            }
            return y
        }

        /** Plain Conv (ONNX layout [co][ci][k]); only accepts symmetric padding equivalent to SAME */
        fun conv(x: Int, c: QnnVocoder.Conv, p: String): Int {
            val co = c.dims[0].toInt(); val ci = c.dims[1].toInt(); val k = c.k
            require(c.stride == 1 && (k - 1) * c.dil % 2 == 0 && c.pad == (k - 1) * c.dil / 2) { "$p: conv padding ${c.pad} (k=$k d=${c.dil}) is not SAME" }
            require(ci == ch(x)) { "$p: input channels ${ch(x)} ≠ $ci" }
            return conv(x, co, ci, k, c.dil, c.b, p) { bb -> for (o in 0 until co) for (kk in 0 until k) for (i in 0 until ci) bb.putFloat(c.w[(o * ci + i) * k + kk]) }
        }

        /** ConvTranspose (ONNX layout [ci][co][k]) -> TRANSPOSE_CONV SAME (requires k - stride = 2*pad, output = input x stride) */
        fun tconv(x: Int, c: QnnVocoder.Conv, p: String): Int {
            val ci = c.dims[0].toInt(); val co = c.dims[1].toInt(); val k = c.k; val s = c.stride
            require(k - s == 2 * c.pad) { "$p: deconv k=$k stride=$s pad=${c.pad} is not SAME" }
            require(ci == ch(x)) { "$p: input channels ${ch(x)} ≠ $ci" }
            val l = len(x) * s
            val shp = add(Tn("${p}_shape_${n++}", intArrayOf(4), 2, 16) { bb -> bb.putInt(1); bb.putInt(1); bb.putInt(l); bb.putInt(co) })
            val w = floats("${p}_w", intArrayOf(co, 1, k, ci), co * k * ci) { bb -> for (o in 0 until co) for (kk in 0 until k) for (i in 0 until ci) bb.putFloat(c.w[(i * co + o) * k + kk]) }
            val b = floats("${p}_b", intArrayOf(co), co) { bb -> for (i in 0 until co) bb.putFloat(c.b?.get(i) ?: 0f) }
            val y = act(p, intArrayOf(1, 1, l, co))
            ops += Op(TRANSPOSE_CONV, intArrayOf(shp, w, x, b), intArrayOf(y), OPT_TCONV) { fb ->
                fb.startTable(5); fb.addInt(1, s, 0); fb.addInt(2, 1, 0); fb.endTable()
            }
            return y
        }

        fun lrelu(x: Int, a: Float): Int {
            val y = act("lrelu", ts[x].shape)
            ops += Op(LEAKY_RELU, intArrayOf(x), intArrayOf(y), OPT_LRELU) { fb -> fb.startTable(1); fb.addFloat(0, a, 0.0); fb.endTable() }
            return y
        }
        fun addT(a: Int, b: Int): Int {
            val y = act("add", ts[a].shape)
            ops += Op(ADD, intArrayOf(a, b), intArrayOf(y), OPT_ADD) { fb -> fb.startTable(2); fb.endTable() }
            return y
        }
        fun mulC(a: Int, c: Float): Int {
            val k = floats("mulc", IntArray(0), 1) { it.putFloat(c) }
            val y = act("mul", ts[a].shape)
            ops += Op(MUL, intArrayOf(a, k), intArrayOf(y), OPT_MUL) { fb -> fb.startTable(1); fb.endTable() }
            return y
        }
        fun tanh(a: Int): Int {
            val y = act("tanh", ts[a].shape)
            ops += Op(TANH, intArrayOf(a), intArrayOf(y), 0, null)
            return y
        }
    }

    /** Write the dec graph (excluding the 48k tail); returns op count */
    fun writeTflite(sp: QnnVocoder.Spec, t: Int, hasCond: Boolean, out: File): Int {
        val g = G()
        val z = g.input("z", intArrayOf(1, 1, t, sp.cin))
        var x = g.conv(z, sp.pre, "pre")
        if (hasCond) x = g.addT(x, g.input("cond", intArrayOf(1, 1, 1, sp.c0)))
        var len = t
        for ((i, st) in sp.stages.withIndex()) {
            len *= st.rate
            val co = st.up.dims[1].toInt()
            val u = g.tconv(g.lrelu(x, 0.1f), st.up, "up$i")
            require(g.len(u) == len) { "up$i output length ${g.len(u)} ≠ $len" }
            val s = st.noiseS; val nk = st.noise.k; val nw = st.noise.w
            val h = g.input("h$i", intArrayOf(1, 1, len, s))
            // Polyphase rewrite of the harmonic-source noise_conv (single input channel, kernel=2s, stride=s): W'[c][p][j] = W[c][(j-1)s+p+s/2], filled here as [c][1][j][p]
            val nc = g.conv(h, co, s, 3, 1, st.noise.b, "noise$i") { bb ->
                for (c in 0 until co) for (j in 0 until 3) for (p in 0 until s) {
                    val kk = (j - 1) * s + p + s / 2
                    bb.putFloat(if (kk in 0 until nk) nw[c * nk + kk] else 0f)
                }
            }
            val xn = g.addT(u, nc)
            val a1 = g.lrelu(xn, 0.1f)
            var xs = -1
            for ((j, convs) in st.res.withIndex()) {
                var r = xn
                if (sp.rb1) {
                    var m = 0
                    while (m + 1 < convs.size) {
                        val a = if (m == 0) a1 else g.lrelu(r, 0.1f)
                        val c1 = g.conv(a, convs[m], "r${i}_${j}_$m")
                        val c2 = g.conv(g.lrelu(c1, 0.1f), convs[m + 1], "r${i}_${j}_${m + 1}")
                        r = g.addT(c2, r); m += 2
                    }
                } else for ((m, c) in convs.withIndex()) {
                    val a = if (m == 0) a1 else g.lrelu(r, 0.1f)
                    r = g.addT(g.conv(a, c, "r${i}_${j}_$m"), r)
                }
                xs = if (xs < 0) r else g.addT(xs, r)
            }
            x = if (sp.nk == 1) xs else g.mulC(xs, 1f / sp.nk)
        }
        val y = g.tanh(g.conv(g.lrelu(x, 0.01f), sp.post, "post"))
        require(g.len(y) == t * sp.upp) { "Output length ${g.len(y)} ≠ ${t * sp.upp}" }
        write(g, y, out)
        return g.ops.size
    }

    /**
     * Write .tflite. For large graphs (HuBERT about 380 MB) the FlatBuffer does not go on the Java heap: build it on a temp file's mmap (the shell process heap cap is often only 256-512 MB),
     * copy to the target file when done.
     */
    internal fun write(g: G, y: Int, out: File, graphName: String = "micmask_dec") {
        val total = g.ts.sumOf { it.bytes.toLong() + 64 } + g.ts.size * 256L + g.ops.size * 256L + (8L shl 20)
        require(total < Int.MAX_VALUE) { "Graph too large ${total shr 20} MB" }
        val scratch = File(out.path + ".build")
        var scratchCh: java.nio.channels.FileChannel? = null
        val big = total > (64L shl 20)
        val b = FlatBufferBuilder(total.toInt(), object : FlatBufferBuilder.ByteBufferFactory() {
            override fun newByteBuffer(capacity: Int): ByteBuffer {
                if (!big) return ByteBuffer.allocateDirect(capacity).order(ByteOrder.LITTLE_ENDIAN)
                scratchCh?.close(); scratch.delete()
                val ch = java.io.RandomAccessFile(scratch, "rw").channel; scratchCh = ch
                return ch.map(java.nio.channels.FileChannel.MapMode.READ_WRITE, 0, capacity.toLong()).order(ByteOrder.LITTLE_ENDIAN)
            }
        })
        try { writeInto(b, g, y, out, graphName) } finally { runCatching { scratchCh?.close() }; scratch.delete() }
    }

    private fun writeInto(b: FlatBufferBuilder, g: G, y: Int, out: File, graphName: String) {
        fun ints(xs: IntArray): Int { b.startVector(4, xs.size, 4); for (i in xs.indices.reversed()) b.addInt(xs[i]); return b.endVector() }
        fun offs(xs: List<Int>): Int { b.startVector(4, xs.size, 4); for (i in xs.indices.reversed()) b.addOffset(xs[i]); return b.endVector() }
        // buffers: buffer 0 is empty (required by spec)
        val bufs = ArrayList<Int>()
        b.startTable(3); bufs += b.endTable()
        val tbuf = IntArray(g.ts.size)
        for ((i, t) in g.ts.withIndex()) {
            val f = t.fill ?: continue
            val v = b.createUnintializedVector(1, t.bytes, 16).order(ByteOrder.LITTLE_ENDIAN)
            f(v); check(v.position() == t.bytes) { "${t.name} wrote ${v.position()} ≠ ${t.bytes} bytes" }
            val vo = b.endVector()
            b.startTable(3); b.addOffset(0, vo, 0); bufs += b.endTable(); tbuf[i] = bufs.size - 1
        }
        val toffs = g.ts.mapIndexed { i, t ->
            val nm = b.createString(if (i == y) "y" else t.name); val sh = ints(t.shape)
            b.startTable(11); b.addOffset(0, sh, 0); b.addByte(1, t.type, 0); b.addInt(2, tbuf[i], 0); b.addOffset(3, nm, 0); b.endTable()
        }
        val codes = g.ops.map { it.code }.distinct().sorted(); val cidx = codes.withIndex().associate { it.value to it.index }
        val coffs = codes.map { c ->
            b.startTable(4); b.addByte(0, minOf(c, 127).toByte(), 0); b.addInt(2, if (c == TRANSPOSE_CONV) 3 else 1, 1); b.addInt(3, c, 0); b.endTable()
        }
        val ooffs = g.ops.map { op ->
            val opt = op.opt?.invoke(b); val iv = ints(op.ins); val ov = ints(op.outs)
            b.startTable(12); b.addInt(0, cidx.getValue(op.code), 0); b.addOffset(1, iv, 0); b.addOffset(2, ov, 0)
            if (opt != null) { b.addByte(3, op.optType.toByte(), 0); b.addOffset(4, opt, 0) }
            b.endTable()
        }
        val tv = offs(toffs); val iv = ints(g.ins.toIntArray()); val ov = ints(intArrayOf(y)); val opv = offs(ooffs); val sn = b.createString(graphName)
        b.startTable(6); b.addOffset(0, tv, 0); b.addOffset(1, iv, 0); b.addOffset(2, ov, 0); b.addOffset(3, opv, 0); b.addOffset(4, sn, 0)
        val sg = b.endTable()
        fun tmap(i: Int): Int { val nm = b.createString(if (i == y) "y" else g.ts[i].name); b.startTable(2); b.addOffset(0, nm, 0); b.addInt(1, i, 0); return b.endTable() }
        val si = offs(g.ins.map { tmap(it) }); val so = offs(listOf(tmap(y))); val sk = b.createString("serving_default")
        b.startTable(5); b.addOffset(0, si, 0); b.addOffset(1, so, 0); b.addOffset(2, sk, 0); b.addInt(4, 0, 0)
        val sig = b.endTable()
        val sigv = offs(listOf(sig)); val cv = offs(coffs); val sgv = offs(listOf(sg)); val bv = offs(bufs); val desc = b.createString("MicMask $graphName $VERSION")
        b.startTable(10); b.addInt(0, 3, 0); b.addOffset(1, cv, 0); b.addOffset(2, sgv, 0); b.addOffset(3, desc, 0); b.addOffset(4, bv, 0); b.addOffset(7, sigv, 0)
        val model = b.endTable()
        b.finish(model, "TFL3")
        val data = b.dataBuffer()
        val tmp = File(out.path + ".tmp")
        FileOutputStream(tmp).channel.use { ch -> while (data.hasRemaining()) ch.write(data) }
        out.delete(); require(tmp.renameTo(out)) { "Failed to write ${out.name}" }
    }

    // ------------------------------------------------------------ Run

    /** Overrides only the Context of getCacheDir: Environment.create(context, ..., enableCompilerCache=true) only uses it for the cache directory (same method as perftest) */
    private class CacheCtx(private val dir: File) : android.content.ContextWrapper(null) {
        override fun getCacheDir(): File = dir
    }

    class Dec internal constructor(
        private val env: Environment, private val m: CompiledModel, private val sp: QnnVocoder.Spec, val t: Int, private val hasCond: Boolean,
        var desc: String,
    ) : java.io.Closeable {
        private val ins = m.createInputBuffers()
        private val outs = m.createOutputBuffers()
        private val zt = FloatArray(sp.cin * t)
        private val hl = IntArray(sp.stages.size).also { var l = t; for ((i, st) in sp.stages.withIndex()) { l *= st.rate; it[i] = l * st.noiseS } }
        private val zeroCond = FloatArray(sp.c0)

        init { require(ins.size == 1 + (if (hasCond) 1 else 0) + sp.stages.size) { "LiteRT input count ${ins.size} is wrong" } }

        /** Same interface as NeonVocoder.Dec.run: z[C*T] har[T*upp] cond[c0]? -> 48k waveform [T*480] */
        @Synchronized fun run(z: FloatArray, tt: Int, har: FloatArray, cond: FloatArray?): FloatArray {
            require(tt == t) { "Block length $tt does not match NPU graph $t" }
            val c = sp.cin
            for (ci in 0 until c) { val base = ci * t; for (k in 0 until t) zt[k * c + ci] = z[base + k] }
            var k = 0
            ins[k++].writeFloat(zt)
            if (hasCond) ins[k++].writeFloat(cond ?: zeroCond)
            for (i in sp.stages.indices) ins[k++].writeFloat(if (har.size == hl[i]) har else har.copyOf(hl[i]))
            infer { m.run(ins, outs) }
            return QnnVocoder.tail48(sp, t, outs[0].readFloat())
        }

        override fun close() {
            ins.forEach { runCatching { it.close() } }; outs.forEach { runCatching { it.close() } }
            runCatching { m.close() }; runCatching { env.close() }
        }
    }

    /**
     * Prepare the MediaTek NPU vocoder for a split artifact. t = front-half graph z frame count (block-length dependent).
     * Files: <split dir>/<stem>.mtk<T>_<VERSION>.tflite / .cache/ (compile cache) / .json (verification conclusion, never retry on failure).
     */
    fun open(split: NeonVocoder.Split, t: Int, samples: List<Triple<FloatArray, FloatArray, FloatArray?>>?,
             ref: ((FloatArray, Int, FloatArray, FloatArray?) -> FloatArray)?): Dec? {
        rejectSnr.set(null)
        if (!supported) return null
        val stem = split.blob.name.removeSuffix(".mmvoc")
        val base = File(split.blob.parentFile, "$stem.mtk${t}_$VERSION")
        if (!crashEnter(base, File(base.path + ".json"), "Dimensity NPU vocoder")) return null
        try { return openBody(split, t, samples, ref) } finally { crashExit(base) }
    }

    // ------------------------------------------------------------ Crash protection
    // alpha.7 real device (OPPO PKM110 / MT6897): the MediaTek Neuron compiler segfaulted in NeuronCompilation_finish, the whole injection process crashed,
    // dying before the conclusion was written, so every restart recompiled and recrashed (4 consecutive crashes 21:25-21:27). Now write an "in progress" marker before compiling / trial-running / verifying,
    // delete it on normal completion (success or Java-layer failure); if the marker is still there next open = the process died at this step last time. 2 consecutive times judges this device unavailable, and records a
    // this-device crash file in the same directory, after which the MediaTek NPU (vocoder / HuBERT) in this directory is never tried, avoiding a fresh crash round per block length.
    private const val CRASH_LIMIT = 2
    private fun crashFile(dir: File) = File(dir, ".mtk_npu_crash_$VERSION.json")
    /** This directory previously judged the MediaTek NPU unavailable due to a process crash: returns the reason */
    internal fun crashedHere(dir: File): String? = crashFile(dir).takeIf { it.isFile }?.let { f ->
        runCatching { org.json.JSONObject(f.readText()).optString("why") }.getOrDefault("?")
    }
    /** Return false = do not retry (crash already judged) */
    internal fun crashEnter(base: File, meta: File, what: String): Boolean {
        val dir = base.parentFile ?: return true
        crashedHere(dir)?.let { L.w("$what: this device previously crashed during Dimensity NPU compile / trial run ($it), not retrying, using CPU; delete ${crashFile(dir).name} to retry"); return false }
        val mark = File(base.path + ".running")
        // Marker content "count pid" (since mtknpu5 carries pid; the app clears by pid according to the last exit reason, see clearStaleMarks)
        val n = if (mark.isFile) runCatching { mark.readText().trim().split(' ')[0].toInt() }.getOrDefault(1) else 0
        if (n >= CRASH_LIMIT) {
            val why = "Process exited $n times in a row during compile / trial run of ${base.name} (most likely a MediaTek Neuron compiler crash) · ${soc()}"
            L.w("$what: $why; judged unavailable on this device, using CPU afterwards (delete ${meta.name} and ${crashFile(dir).name} to retry)")
            runCatching { meta.writeText(org.json.JSONObject().put("ok", false).put("why", why).put("crash", true).put("soc", soc()).toString()) }
            runCatching { crashFile(dir).writeText(org.json.JSONObject().put("why", why).put("soc", soc()).put("ver", VERSION).toString()) }
            mark.delete(); return false
        }
        if (n > 0) L.w("$what: process exited during the last compile / trial run of ${base.name} (attempt $n), trying once more; will stop after $CRASH_LIMIT consecutive failures")
        runCatching { mark.writeText("${n + 1} ${android.os.Process.myPid()}") }
        synchronized(active) { active.add(base.path) }
        return true
    }
    internal fun crashExit(base: File) { File(base.path + ".running").delete(); synchronized(active) { active.remove(base.path) } }

    // mtknpu5: process exits from user exit / background swipe / stopping conversion do not count as crashes. In-progress compile markers are recorded in active,
    // deleted by calling [clearRunningMarks] before proactive exits (the injection process's self-cleanup guardExit, normal app-process exit); only native crashes (SIGSEGV, etc.) leave markers behind.
    private val active = HashSet<String>()
    /** Called before a proactive exit: deletes this process's in-progress compile / trial-run markers, returns how many */
    fun clearRunningMarks(why: String): Int {
        val xs = synchronized(active) { active.toList().also { active.clear() } }
        for (p in xs) File("$p.running").delete()
        if (xs.isNotEmpty()) L.i("Dimensity / Snapdragon NPU: proactive exit ($why), cleared ${xs.size} in-progress compile marks, not counted as crashes")
        return xs.size
    }
    /**
     * At app startup: when the last ended app process was not a crash (user exit / background swipe / system reclaim, etc.), delete the "in progress" markers written by that pid.
     * Matched by pid, markers left by the injection process (shell) are unaffected (its own proactive exit clears them in guardExit).
     */
    fun clearStaleMarks(dirs: List<File>, pids: Set<Int>, why: String): Int {
        if (pids.isEmpty()) return 0
        var c = 0
        for (dir in dirs) if (dir.isDirectory) dir.walkTopDown().maxDepth(3)
            .filter { it.isFile && it.name.endsWith(".running") && (".mtk" in it.name || ".qnnrmv" in it.name) }
            .forEach { f -> val pid = runCatching { f.readText().trim().split(' ').getOrNull(1)?.toInt() }.getOrNull(); if (pid != null && pid in pids) { f.delete(); c++ } }
        if (c > 0) L.i("Dimensity / Snapdragon NPU: last app process was $why, cleared $c in-progress compile marks (not counted as crashes)")
        return c
    }

    /** Write <name>.tmp first then rename: killed midway leaves only .tmp, rewritten next time */
    internal fun atomicWrite(out: File, write: (File) -> Unit) {
        val tmp = File(out.path + ".tmp"); tmp.delete()
        try { write(tmp) } catch (e: Throwable) { tmp.delete(); throw e }
        out.delete(); require(tmp.renameTo(out)) { "Failed to write ${out.name}" }
    }

    /**
     * Compile-cache integrity: write <cache>.ok beside the cache only after compile / trial run succeeds. A non-empty cache without .ok before opening = the process died mid-compile last time,
     * delete the whole cache and recompile (previously a half cache was loaded directly). When the cache is empty, delete the stale .ok as well.
     */
    internal fun cacheGuard(cache: File, what: String) {
        val ok = File(cache.path + ".ok")
        val has = !cache.listFiles().isNullOrEmpty()
        if (has && !ok.isFile) { L.w("$what: compile cache incomplete (last compile exited midway), deleting and recompiling"); cache.deleteRecursively() }
        if (!has) ok.delete()
    }
    internal fun cacheOk(cache: File) { runCatching { File(cache.path + ".ok").writeText(System.currentTimeMillis().toString()) } }

    private fun openBody(split: NeonVocoder.Split, t: Int, samples: List<Triple<FloatArray, FloatArray, FloatArray?>>?,
             ref: ((FloatArray, Int, FloatArray, FloatArray?) -> FloatArray)?): Dec? {
        if (!supported) return null
        val lib = libDir() ?: run { L.w("Dimensity NPU vocoder: cannot find the LiteRT MediaTek library (libLiteRtDispatch_MediaTek.so)"); return null }
        val stem = split.blob.name.removeSuffix(".mmvoc")
        val base = File(split.blob.parentFile, "$stem.mtk${t}_$VERSION")
        val tfl = File(base.path + ".tflite"); val meta = File(base.path + ".json"); val cache = File(base.path + ".cache")
        val mj = if (meta.isFile) runCatching { org.json.JSONObject(meta.readText()) }.getOrNull() else null
        val prevOk: Boolean? = mj?.optBoolean("ok", true)
        val prevSnr: Double? = mj?.optDouble("snr")?.takeIf { !it.isNaN() }
        if (verdicts[base.path] == false || prevOk == false) {
            L.w("Dimensity NPU vocoder: previously judged unavailable (${mj?.optString("why") ?: "judged in this run"}); delete ${meta.name} to retry")
            rejectSnr.set(prevSnr); return null
        }
        val soc = soc()
        val hasCond = split.cond != null
        var writeMs = 0L
        // Running needs structure only; weights are read only when writing tflite (saves Java heap on hot switches)
        var sp = QnnVocoder.parse(split.blob, weights = !tfl.isFile || tfl.length() == 0L)
        if (!tfl.isFile || tfl.length() == 0L) {
            val t0 = System.nanoTime()
            try {
                val nOps = writeTflite(sp, t, hasCond, tfl)
                writeMs = (System.nanoTime() - t0) / 1_000_000
                L.i("Dimensity NPU vocoder: wrote out ${tfl.name} (${tfl.length() shr 10} KB, $nOps ops, ${writeMs}ms; stages=${sp.stages.joinToString { "×${it.rate}/s${it.noiseS}" }}, nk=${sp.nk}, cond=$hasCond)")
            } catch (e: Throwable) {
                tfl.delete()
                L.e("Dimensity NPU vocoder: failed to write the graph", e)
                meta.writeText(org.json.JSONObject().put("ok", false).put("why", "Failed to write the graph: ${e.message?.take(160)}").toString())
                return null
            }
            cache.deleteRecursively()
            sp = QnnVocoder.parse(split.blob, weights = false)   // Discard weights right after writing; Dec keeps structure only
        }
        cacheGuard(cache, "Dimensity NPU vocoder")
        cache.mkdirs()
        val fresh = cache.listFiles().isNullOrEmpty()
        runCatching { android.system.Os.setenv("TMPDIR", File(cache.parentFile, ".npu_tmp").apply { mkdirs() }.absolutePath, true) }
        val t1 = System.nanoTime()
        val held = loadGate(fresh, "Dimensity NPU vocoder")
        val opts = mapOf(Environment.Option.DispatchLibraryDir to lib, Environment.Option.CompilerPluginLibraryDir to lib)
        val env = try { Environment.create(CacheCtx(cache), opts, true) } catch (e: Throwable) { unloadGate(held); L.e("Dimensity NPU vocoder: LiteRT environment creation failed (libDir=$lib)", e); return null }
        val acc = runCatching { env.getAvailableAccelerators().toString() }.getOrDefault("?")
        val m = try { CompiledModel.create(tfl.path, CompiledModel.Options(Accelerator.NPU), env) } catch (e: Throwable) { unloadGate(held);
            L.e("Dimensity NPU vocoder: model creation failed ($soc, accelerator $acc), deleting cache to retry next time", e); runCatching { env.close() }; cache.deleteRecursively(); return null
        }
        unloadGate(held)
        val loadMs = (System.nanoTime() - t1) / 1_000_000
        val cacheKb = cache.walkTopDown().filter { it.isFile }.sumOf { it.length() } shr 10
        val dec = try { Dec(env, m, sp, t, hasCond, "") } catch (e: Throwable) {
            L.e("Dimensity NPU vocoder: failed to create input/output buffers", e); runCatching { m.close() }; runCatching { env.close() }; return null
        }
        // Steady-state per-block time (median of 3): markedly slow usually means some ops fell back to CPU, written to the log for visibility
        val runMs = samples?.firstOrNull()?.let { (z, har, cond) ->
            runCatching {
                dec.run(z, t, har, cond)
                List(3) { val a = System.nanoTime(); dec.run(z, t, har, cond); (System.nanoTime() - a) / 1e6 }.sorted()[1]
            }.onFailure { L.e("Dimensity NPU vocoder: trial run failed ($soc)", it) }.getOrNull() ?: run { dec.close(); cache.deleteRecursively()
                meta.writeText(org.json.JSONObject().put("ok", false).put("why", "Trial run failed").put("soc", soc).toString()); return null }
        }
        dec.desc = "Dimensity NPU (LiteRT ${VERSION.substringAfter('-')}) fp16 · $soc · T=$t · " +
            (if (fresh) "first compile ${loadMs}ms" else "loaded from cache ${loadMs}ms") + " · cache ${cacheKb} KB" +
            (runMs?.let { " · per-block %.1fms".format(it) } ?: "") + (if (writeMs > 0) " · graph write ${writeMs}ms" else "")
        L.i("Dimensity NPU vocoder: ${dec.desc}; accelerator $acc; libDir=$lib")
        if (!samples.isNullOrEmpty() && ref != null && !meta.isFile && verdicts[base.path] == null) {
            val each = ArrayList<String>()
            val snr = runCatching {
                var sig = 0.0; var err = 0.0
                for ((z, har, cond) in samples) {
                    val a = ref(z, t, har, cond); val b = dec.run(z, t, har, cond)
                    var s1 = 0.0; var e1 = 0.0
                    for (i in 0 until minOf(a.size, b.size)) { val d = (a[i] - b[i]).toDouble(); s1 += a[i].toDouble() * a[i]; e1 += d * d }
                    each += "%.1f".format(10 * kotlin.math.log10(s1 / maxOf(e1, 1e-30)))
                    sig += s1; err += e1
                }
                10 * kotlin.math.log10(sig / maxOf(err, 1e-30))
            }.onFailure { L.e("Dimensity NPU vocoder verification error", it) }.getOrNull()
            if (snr == null || snr.isNaN()) { dec.close(); return null }
            val ok = QnnVocoder.verdict(snr, prevOk)
            val why = "SNR ${"%.1f".format(snr)} dB vs the fp32 native vocoder (${samples.size} fixed-sample groups ${each.joinToString("/")})"
            L.i("Dimensity NPU vocoder verification: $why → ${if (ok) "pass" else "fail"}")
            meta.writeText(org.json.JSONObject().put("ok", ok).put("why", why).put("snr", snr).put("rule", RULE).put("soc", soc)
                .put("ver", VERSION).put("runMs", runMs ?: -1.0).toString())
            verdicts[base.path] = ok
            if (!ok) { dec.close(); cache.deleteRecursively(); tfl.delete(); rejectSnr.set(snr); return null }
        }
        verdicts.putIfAbsent(base.path, true)
        cacheOk(cache)
        return dec
    }
}
