package com.taocrypt.micmask

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File

/**
 * HuBERT on the Snapdragon NPU (second version, 2.1.4-alpha.7, testing).
 *
 * The first version [QnnHubert.open] rewrote hubert_dyn8's dynamic-quantization matmuls to "int8 weights DequantizeLinear + MatMul" for QNN,
 * but the graph still had dynamic shapes and many ops HTP does not accept, split into dozens of QNN partitions; vivo V2329A / V2425A (SM8650) every time
 * reported 6033 execution timeout at partition 46-49, so it was recorded as "this device unsupported".
 *
 * This version follows [QnnRmvpe]: take weights by name from hubert_dyn8.onnx on-device (dequantized to fp32, same as [MtkHubert]),
 * write a static fp32 onnx directly (input fixed [1,16320], all convolutions 4D NCHW, LayerNormalization, Gelu via com.microsoft),
 * generate a context cache via the ORT QNN EP (HTP fp16), then delete the intermediate onnx. Output names match the CPU version (feat / feat9),
 * so the CPU session can be replaced directly; calls still go through [QnnHubert.run].
 * Sandbox prototype work/q9conv/hub2onnx.py: ORT CPU running this graph is bit-identical to the fp32 dequantized original (cosine 1.00000),
 * cosine 0.977-0.997 against dyn8 (dynamic activation quantization). Whether HTP accepts everything is unverified on a real device.
 */
object QnnHubStatic {
    const val CHECK_COS = 0.95
    const val N = MtkHubert.N_IN
    private const val T = 50

    /** Write the static graph to out (small onnx) + data (weights); returns node count */
    fun write(src: File, v1: Boolean, out: File, data: File): Int = with(QnnRmvpe) {
        val o = MtkHubert.Onnx(src)
        var n = 0
        val d = 768
        val oname = if (v1) "feat9" else "feat"
        val dOut = if (v1) 256 else d
        QnnRmvpe.W(data).use { w ->
            fun nd(op: String, ins: List<String>, p: String, attrs: QnnRmvpe.Pb.() -> Unit = {}): String { val y = w.nm(p); w.node(op, ins, y, attrs); n++; return y }
            fun gelu(x: String): String { val y = w.nm("gelu"); w.nodeDom("Gelu", "com.microsoft", listOf(x), y); n++; return y }
            fun rs(x: String, vararg s: Long) = nd("Reshape", listOf(x, w.i64("s", s)), "rs")
            fun tr(x: String, vararg perm: Int) = nd("Transpose", listOf(x), "tr") { ints("perm", perm) }
            fun vec(p: String, a: FloatArray, dims: IntArray = intArrayOf(a.size)) = w.init(p, dims, a.size) { a[it] }
            fun ln(x: String, g: String, b: String) = nd("LayerNormalization", listOf(x, vec("lg", o.f32(g)), vec("lb", o.f32(b))), "ln") {
                i1("axis", 1); fl("epsilon", 1e-5f)
            }
            /** x [50,in] * W[in,out] + b; W = (q - zp[out]) * scale[out] * k (same layout [in][out] as the source MatMulInteger weights) */
            fun fc(x: String, l: MtkHubert.Lin, k: Float = 1f): String {
                val ni = l.nIn; val no = l.nOut; val off = l.q.off; val bb = l.o.b
                val wn = w.init("w", intArrayOf(ni, no), ni * no) { i -> val oo = i % no; (bb.get(off + i) - l.zp[oo]) * l.sc[oo] * k }
                val bn = w.init("b", intArrayOf(no), no) { l.bias[it] * k }
                return nd("Add", listOf(nd("MatMul", listOf(x, wn), "mm"), bn), "fa")
            }

            var x = rs("source", 1, 1, 1, N.toLong())
            for (i in 0 until 7) {
                val wn = "hubert.feature_extractor.conv_layers.$i.0.weight"
                val t = o.init(wn); val co = t.dims[0]; val ci = t.dims[1]; val k = t.dims[2]
                if (i == 0) require(ci == 1 && k == 10) { "conv0 shape ${t.dims.toList()} is not [512,1,10]" }
                val wf = o.f32(wn)
                // [co][ci][k] -> [co][ci][1][k], same order
                x = nd("Conv", listOf(x, w.init("cw", intArrayOf(co, ci, 1, k), wf.size) { wf[it] }), "cv") {
                    ints("kernel_shape", intArrayOf(1, k)); ints("strides", intArrayOf(1, if (i == 0) 5 else 2))
                }
                if (i == 0) {
                    val gm = o.f32(o.initIn("/feature_extractor/conv_layers.0/conv_layers.0.2/Mul"))
                    val bt = o.f32(o.initIn("/feature_extractor/conv_layers.0/conv_layers.0.2/Add"))
                    val m = nd("ReduceMean", listOf(x), "rm") { ints("axes", intArrayOf(3)); i1("keepdims", 1) }
                    val dd = nd("Sub", listOf(x, m), "sub")
                    val v = nd("ReduceMean", listOf(nd("Mul", listOf(dd, dd), "sq")), "rm") { ints("axes", intArrayOf(3)); i1("keepdims", 1) }
                    val nn = nd("Div", listOf(dd, nd("Sqrt", listOf(nd("Add", listOf(v, w.f1("eps", 1e-5f)), "ae")), "sqrt")), "div")
                    x = nd("Add", listOf(nd("Mul", listOf(nn, vec("gg", gm, intArrayOf(1, co, 1, 1))), "gm"), vec("gb", bt, intArrayOf(1, co, 1, 1))), "ga")
                }
                x = gelu(x)
            }
            x = tr(rs(x, 512, T.toLong()), 1, 0)                                 // [50,512]
            x = ln(x, "hubert.layer_norm.weight", "hubert.layer_norm.bias")
            x = fc(x, MtkHubert.lin(o, "/post_extract_proj"))                    // [50,768]
            // pos_conv: groups 16, k=128; left pad 64, right pad 63 = 64 on both sides, then drop the last frame
            val pt = o.init("hubert.encoder.pos_conv.0.weight"); require(pt.dims.toList() == listOf(768, 48, 128)) { "pos_conv shape ${pt.dims.toList()}" }
            val pw = o.f32("hubert.encoder.pos_conv.0.weight"); val pb = o.f32("hubert.encoder.pos_conv.0.bias")
            val pc = nd("Conv", listOf(rs(tr(x, 1, 0), 1, d.toLong(), 1, T.toLong()), w.init("pw", intArrayOf(768, 48, 1, 128), pw.size) { pw[it] }, vec("pb", pb)), "pos") {
                ints("kernel_shape", intArrayOf(1, 128)); i1("group", 16); ints("pads", intArrayOf(0, 64, 0, 63))
            }
            x = nd("Add", listOf(x, tr(rs(gelu(pc), d.toLong(), T.toLong()), 1, 0)), "padd")
            x = ln(x, "hubert.encoder.layer_norm.weight", "hubert.encoder.layer_norm.bias")
            val h = 12L; val dh = 64L; val sc = 1f / kotlin.math.sqrt(dh.toFloat())
            for (l in 0 until (if (v1) 9 else 12)) {
                val p = "/encoder/layers.$l"; val pre = "hubert.encoder.layers.$l."
                val q = tr(rs(fc(x, MtkHubert.lin(o, "$p/self_attn", "MatMul", "Add"), sc), T.toLong(), h, dh), 1, 0, 2)
                val kk = tr(rs(fc(x, MtkHubert.lin(o, "$p/self_attn", "MatMul_1", "Add_1")), T.toLong(), h, dh), 1, 2, 0)
                val v = tr(rs(fc(x, MtkHubert.lin(o, "$p/self_attn", "MatMul_2", "Add_2")), T.toLong(), h, dh), 1, 0, 2)
                val a = nd("Softmax", listOf(nd("MatMul", listOf(q, kk), "qk")), "sm") { i1("axis", 2) }
                val c = rs(tr(nd("MatMul", listOf(a, v), "av"), 1, 0, 2), T.toLong(), d.toLong())
                x = ln(nd("Add", listOf(x, fc(c, MtkHubert.lin(o, "$p/self_attn", "Gemm_MatMul", "Gemm_Add"))), "res"),
                    pre + "self_attn_layer_norm.weight", pre + "self_attn_layer_norm.bias")
                val f = fc(gelu(fc(x, MtkHubert.lin(o, "$p/fc1"))), MtkHubert.lin(o, "$p/fc2"))
                x = ln(nd("Add", listOf(x, f), "res"), pre + "final_layer_norm.weight", pre + "final_layer_norm.bias")
            }
            if (v1) {
                val wt = o.init("final_proj_wT"); require(wt.dims.toList() == listOf(768, 256)) { "final_proj shape ${wt.dims.toList()}" }
                val wf = o.f32("final_proj_wT")   // Already [in=768][out=256]
                x = nd("Add", listOf(nd("MatMul", listOf(x, w.init("fw", intArrayOf(768, 256), wf.size) { wf[it] }), "mm"), vec("fb", o.f32("final_proj_b"))), "fa")
            }
            w.node("Reshape", listOf(x, w.i64("s", longArrayOf(1, T.toLong(), dOut.toLong()))), oname); n++
            val model = QnnRmvpe.Pb().apply {
                int(1, 8)
                str(2, "micmask")
                msg(7) {
                    this.o.write(w.nodes.o.toByteArray())
                    str(2, "micmask_hubert_qnn")
                    this.o.write(w.inits.o.toByteArray())
                    vinfo(11, "source", intArrayOf(1, N))
                    vinfo(12, oname, intArrayOf(1, T, dOut))
                }
                msg(8) { str(1, ""); int(2, 17) }
                msg(8) { str(1, "com.microsoft"); int(2, 1) }
            }
            out.writeBytes(model.o.toByteArray())
        }
        n
    }

    private fun opts(dir: File, gen: File?): OrtSession.SessionOptions = OrtSession.SessionOptions().apply {
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        setIntraOpNumThreads(2); setInterOpNumThreads(1)
        addQnn(mapOf(
            "backend_path" to File(dir, "libQnnHtp.so").absolutePath,
            "htp_performance_mode" to "burst",
            "enable_htp_fp16_precision" to "1",
            "htp_graph_finalization_optimization_mode" to "3",
        ))
        if (gen != null) {
            addConfigEntry("ep.context_enable", "1")
            addConfigEntry("ep.context_file_path", gen.absolutePath)
            addConfigEntry("ep.context_embed_mode", "1")
        }
    }

    private fun cosine(a: FloatArray, b: Array<FloatArray>, dim: Int): Double {
        var sum = 0.0; val frames = minOf(a.size / dim, b.size)
        for (i in 0 until frames) {
            var ab = 0.0; var aa = 0.0; var bb = 0.0
            for (j in 0 until dim) { val x = a[i * dim + j].toDouble(); val y = b[i][j].toDouble(); ab += x * y; aa += x * x; bb += y * y }
            sum += ab / kotlin.math.sqrt(aa * bb + 1e-30)
        }
        return sum / maxOf(frames, 1)
    }

    class Opened(val session: OrtSession, val desc: String)

    /**
     * Open the Snapdragon NPU HuBERT (static graph). samples = several speech segments of 16320 samples for verification, ref = CPU-version output (flattened [T*dim]).
     * Files: <hubert file name>.qnnhub2_<v1|v2>_<arch>_<QNN version>.ctx.onnx / .json (intermediate .head.onnx(.data) deleted after generation;
     * if nodes stayed on CPU, .data is kept for them to read)
     */
    private fun baseOf(src: File, dim: Int): File? {
        val arch = QnnPack.deviceArch() ?: return null
        return File(src.parentFile, src.name.removeSuffix(".onnx") + ".qnnhub2_${if (dim == 256) "v1" else "v2"}_${arch}_${QnnPack.VERSION}")
    }

    /** This dimension's context cache is generated and verification passed (only then swap to NPU on the spot during a voice/timbre hot switch, never generate on the spot) */
    fun ready(src: File, dim: Int): Boolean {
        val base = baseOf(src, dim) ?: return false
        val ctx = File(base.path + ".ctx.onnx"); val meta = File(base.path + ".json")
        return ctx.isFile && ctx.length() > 0 && meta.isFile && runCatching { org.json.JSONObject(meta.readText()).optBoolean("ok", false) }.getOrDefault(false)
    }

    fun open(env: OrtEnvironment, dir: File, src: File, dim: Int, samples: List<FloatArray>, ref: (FloatArray) -> FloatArray): Opened? {
        val base = baseOf(src, dim) ?: return null
        val tag = if (dim == 256) "v1" else "v2"
        val meta = File(base.path + ".json")
        if (!MtkVocoder.crashEnter(base, meta, "Snapdragon NPU HuBERT")) return null
        try { return openBody(env, dir, src, dim, tag, base, meta, samples, ref) } finally { MtkVocoder.crashExit(base) }
    }

    private fun openBody(env: OrtEnvironment, dir: File, src: File, dim: Int, tag: String, base: File, meta: File,
                         samples: List<FloatArray>, ref: (FloatArray) -> FloatArray): Opened? {
        val mj = if (meta.isFile) runCatching { org.json.JSONObject(meta.readText()) }.getOrNull() else null
        if (mj?.optBoolean("ok", true) == false) { L.w("Snapdragon NPU HuBERT: previously judged unavailable (${mj.optString("why")}); delete ${meta.name} to retry"); return null }
        val soc = QnnPack.deviceSoc() ?: "?"
        val ctx = File(base.path + ".ctx.onnx")
        val headF = File(base.path + ".head.onnx"); val dataF = File(base.path + ".head.onnx.data")
        val outName = if (dim == 256) "feat9" else "feat"
        fun bad(why: String, e: Throwable? = null): Opened? {
            if (e != null) L.e("Snapdragon NPU HuBERT: $why", e) else L.w("Snapdragon NPU HuBERT: $why")
            runCatching { meta.writeText(org.json.JSONObject().put("ok", false).put("why", why + (e?.message?.take(160)?.let { "：$it" } ?: "")).put("soc", soc).toString()) }
            return null
        }
        var genMs = 0L
        if (!ctx.isFile || ctx.length() == 0L) {
            val t0 = System.nanoTime()
            val nNodes = try { write(src, dim == 256, headF, dataF) } catch (e: Throwable) { headF.delete(); dataF.delete(); return bad("failed to write the graph", e) }
            L.i("Snapdragon NPU HuBERT: wrote out ${headF.name} ($nNodes nodes, weights ${dataF.length() shr 20} MB, ${(System.nanoTime() - t0) / 1_000_000}ms)")
            val tmp = File(ctx.path + ".tmp"); tmp.delete()
            try { env.createSession(headF.absolutePath, opts(dir, tmp)).close() } catch (e: Throwable) {
                tmp.delete(); headF.delete(); dataF.delete(); return bad("failed to generate the QNN context ($soc)", e)
            }
            if (!tmp.isFile || tmp.length() == 0L || !tmp.renameTo(ctx)) { tmp.delete(); headF.delete(); dataF.delete(); return bad("the QNN context file was not generated") }
            genMs = (System.nanoTime() - t0) / 1_000_000
            val sum = QnnHubert.ctxSummaryOf(ctx)
            L.i("Snapdragon NPU HuBERT: generated QNN context ${ctx.name} (${ctx.length() shr 20} MB, ${genMs}ms); $sum")
            headF.delete()
            if (Regex("CPU nodes: 0").containsMatchIn(sum)) dataF.delete()
        }
        val t1 = System.nanoTime()
        val s = try { env.createSession(ctx.absolutePath, opts(dir, null)) } catch (e: Throwable) {
            L.e("Snapdragon NPU HuBERT: failed to load from cache, deleting cache to rebuild next time", e); ctx.delete(); dataF.delete(); return null
        }
        val loadMs = (System.nanoTime() - t1) / 1_000_000
        val runMs = try {
            val x = samples.first(); QnnHubert.run(env, s, x, outName)
            List(3) { val a = System.nanoTime(); QnnHubert.run(env, s, x, outName); (System.nanoTime() - a) / 1e6 }.sorted()[1]
        } catch (e: Throwable) { runCatching { s.close() }; return bad("trial run failed ($soc)${QnnHubert.qnnErrName(e.message).let { if (it.isEmpty()) "" else " $it" }}", e) }
        val desc = "Snapdragon NPU static graph (QNN ${QnnPack.VERSION} HTP) fp16 · $soc · $tag · " + (if (genMs > 0) "first generation ${genMs}ms" else "loaded from cache ${loadMs}ms") +
            " · per-run %.1fms".format(runMs)
        L.i("Snapdragon NPU HuBERT: $desc")
        if (mj == null) {
            val each = ArrayList<String>()
            val cos = try { samples.map { x -> cosine(ref(x), QnnHubert.run(env, s, x, outName), dim).also { each += "%.4f".format(it) } }.average() }
                catch (e: Throwable) { runCatching { s.close() }; return bad("check error ${QnnHubert.qnnErrName(e.message)}", e) }
            val ok = cos >= CHECK_COS
            val why = "Mean cosine vs the CPU version ${"%.4f".format(cos)} (${samples.size} groups ${each.joinToString("/")}, threshold $CHECK_COS)"
            L.i("Snapdragon NPU HuBERT verification: $why → ${if (ok) "pass" else "fail"}")
            runCatching { meta.writeText(org.json.JSONObject().put("ok", ok).put("why", why).put("cos", cos).put("soc", soc).put("runMs", runMs).toString()) }
            if (!ok) { runCatching { s.close() }; ctx.delete(); dataF.delete(); return null }
        }
        return Opened(s, desc)
    }
}
