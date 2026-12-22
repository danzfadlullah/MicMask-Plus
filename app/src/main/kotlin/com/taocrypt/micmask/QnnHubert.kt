package com.taocrypt.micmask

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.FloatBuffer

/**
 * HuBERT on the Snapdragon NPU: the base model hubert_dyn8.onnx is dynamically quantized (DynamicQuantizeLinear + MatMulInteger), which QNN does not support.
 * On-device, rewrite every MatMulInteger chain to MatMul(x, DequantizeLinear(int8 weights, per-column scale/zp)),
 * weights stay the original int8 (file size unchanged, no extra download), then hand it to QNN HTP fp16 at a fixed input length to generate a context cache.
 * Host verification: after rewriting, cosine 0.999 against the fp32 original model (0.989 for original dyn8).
 */
object QnnHubert {
    const val CHECK_COS = 0.97

    // ---------- Minimal protobuf read/write (only the fields used; everything else copied as-is) ----------
    private class Field(val num: Int, val wire: Int, val start: Int, val end: Int, val vStart: Int, val vEnd: Int)

    private fun varint(b: ByteArray, p0: Int): Pair<Long, Int> {
        var p = p0; var r = 0L; var sh = 0
        while (true) { val x = b[p++].toInt() and 0xff; r = r or ((x and 0x7f).toLong() shl sh); if (x < 0x80) break; sh += 7 }
        return r to p
    }

    private fun fields(b: ByteArray, from: Int, to: Int): List<Field> {
        val out = ArrayList<Field>(); var p = from
        while (p < to) {
            val s = p; val (tag, p1) = varint(b, p); p = p1
            val num = (tag ushr 3).toInt(); val w = (tag and 7).toInt()
            when (w) {
                0 -> { val (_, p2) = varint(b, p); out += Field(num, w, s, p2, p, p2); p = p2 }
                1 -> { out += Field(num, w, s, p + 8, p, p + 8); p += 8 }
                5 -> { out += Field(num, w, s, p + 4, p, p + 4); p += 4 }
                2 -> { val (len, p2) = varint(b, p); val e = p2 + len.toInt(); out += Field(num, w, s, e, p2, e); p = e }
                else -> throw IllegalStateException("Unsupported protobuf wire type $w")
            }
        }
        return out
    }

    private fun str(b: ByteArray, f: Field) = String(b, f.vStart, f.vEnd - f.vStart, Charsets.UTF_8)

    private class Node(val raw: ByteArray?, val inputs: List<String>, val outputs: List<String>, val op: String, val name: String = "", val attrs: ByteArray = ByteArray(0)) {
        fun encode(): ByteArray {
            if (raw != null) return raw
            val o = ByteArrayOutputStream()
            inputs.forEach { ws(o, 1, it) }; outputs.forEach { ws(o, 2, it) }
            if (name.isNotEmpty()) ws(o, 3, name); ws(o, 4, op); o.write(attrs)
            return o.toByteArray()
        }
    }

    private fun wv(o: OutputStream, v: Long) { var x = v; while (x and 0x7fL.inv() != 0L) { o.write(((x and 0x7f) or 0x80).toInt()); x = x ushr 7 }; o.write(x.toInt()) }
    private fun vlen(v: Long): Int { var x = v; var n = 1; while (x and 0x7fL.inv() != 0L) { x = x ushr 7; n++ }; return n }
    private fun wb(o: OutputStream, num: Int, b: ByteArray) { wv(o, (num shl 3 or 2).toLong()); wv(o, b.size.toLong()); o.write(b) }
    private fun ws(o: OutputStream, num: Int, s: String) = wb(o, num, s.toByteArray(Charsets.UTF_8))
    private fun attrInt(name: String, v: Long): ByteArray {
        val a = ByteArrayOutputStream(); ws(a, 1, name); wv(a, (3 shl 3).toLong()); wv(a, v); wv(a, (20 shl 3).toLong()); wv(a, 2)
        val o = ByteArrayOutputStream(); wb(o, 5, a.toByteArray()); return o.toByteArray()
    }

    /** Rewrite dyn8 to the weights-DequantizeLinear version. Returns the number of rewritten MatMuls */
    fun rewrite(src: File, dst: File): Int {
        val b = src.readBytes()
        val top = fields(b, 0, b.size)
        val gf = top.firstOrNull { it.num == 7 && it.wire == 2 } ?: error("No graph")
        val gfs = fields(b, gf.vStart, gf.vEnd)
        val inits = HashSet<String>()
        for (f in gfs) if (f.num == 5 && f.wire == 2) fields(b, f.vStart, f.vEnd).firstOrNull { it.num == 8 }?.let { inits += str(b, it) }
        val nodes = ArrayList<Node>()
        for (f in gfs) if (f.num == 1 && f.wire == 2) {
            val ins = ArrayList<String>(); val outs = ArrayList<String>(); var op = ""
            for (x in fields(b, f.vStart, f.vEnd)) when (x.num) { 1 -> ins += str(b, x); 2 -> outs += str(b, x); 4 -> op = str(b, x) }
            nodes += Node(b.copyOfRange(f.vStart, f.vEnd), ins, outs, op)
        }
        val prod = HashMap<String, Node>(); val cons = HashMap<String, MutableList<Node>>()
        for (n in nodes) { n.outputs.forEach { prod[it] = n }; n.inputs.forEach { cons.getOrPut(it) { ArrayList() } += n } }
        val drop = HashSet<Node>(); val replace = HashMap<Node, List<Node>>()
        var count = 0
        for (n in nodes) {
            if (n.op != "MatMulInteger" || n.inputs.size < 4) continue
            val (xq, wq, _, wz) = n.inputs
            val dql = prod[xq] ?: continue
            val cast = cons[n.outputs[0]]?.singleOrNull() ?: continue
            val mul = cons[cast.outputs[0]]?.singleOrNull()?.takeIf { it.op == "Mul" } ?: continue
            val smul = prod[mul.inputs.firstOrNull { it != cast.outputs[0] } ?: continue] ?: continue
            val ws = smul.inputs.firstOrNull { it in inits } ?: continue
            if (wq !in inits || wz !in inits) continue
            val w = wq + "_mmw"
            replace[mul] = listOf(
                Node(null, listOf(wq, ws, wz), listOf(w), "DequantizeLinear", "${wq}_dqw", attrInt("axis", 1)),
                Node(null, listOf(dql.inputs[0], w), listOf(mul.outputs[0]), "MatMul", "${mul.outputs[0]}_mm"))
            drop += n; drop += cast; drop += smul
            count++
        }
        var list = nodes.flatMap { replace[it] ?: if (it in drop) emptyList() else listOf(it) }
        val gOut = HashSet<String>()
        for (f in gfs) if (f.num == 12 && f.wire == 2) fields(b, f.vStart, f.vEnd).firstOrNull { it.num == 1 }?.let { gOut += str(b, it) }
        repeat(6) {   // Delete dangling nodes (DynamicQuantizeLinear, etc.)
            val used = HashSet<String>(gOut); list.forEach { used.addAll(it.inputs) }
            list = list.filter { n -> n.outputs.any { it in used } }
        }
        val enc = list.map { it.encode() }
        // New graph: nodes placed at the original first node's position, other fields copied as-is
        val graphParts = ArrayList<Any>()   // ByteArray fragments or Field
        var nodesPlaced = false
        for (f in gfs) {
            if (f.num == 1 && f.wire == 2) { if (!nodesPlaced) { graphParts += "N"; nodesPlaced = true } } else graphParts += f
        }
        var gLen = 0L
        for (p in graphParts) gLen += if (p is Field) (p.end - p.start).toLong() else enc.sumOf { (vlen((1 shl 3 or 2).toLong()) + vlen(it.size.toLong()) + it.size).toLong() }
        BufferedOutputStream(FileOutputStream(dst), 1 shl 20).use { o ->
            for (f in top) {
                if (f !== gf) { o.write(b, f.start, f.end - f.start); continue }
                wv(o, (7 shl 3 or 2).toLong()); wv(o, gLen)
                for (p in graphParts) if (p is Field) o.write(b, p.start, p.end - p.start) else enc.forEach { wb(o, 1, it) }
            }
        }
        return count
    }

    /**
     * Open the NPU HuBERT. n = input sample count (fixed), ref = the current CPU-version session (for first verification).
     * Cache sits next to the hubert file: <stem>.qnn<n>_<arch>_<version>.ctx.onnx / .json
     */
    // ---- round7 N16: NPU HuBERT inevitably fails on some models (vivo V2425A / SM8650 / QNN 2.42.0 V75: every time QNN graph execute error 6033),
    // previously only "cosine below threshold" was persisted and trial-run exceptions were not recorded, wasting 1-3 s loading on every conversion start / performance test. Remember by SoC + QNN version + model fingerprint, skip directly afterwards
    private fun soc(): String = (if (android.os.Build.VERSION.SDK_INT >= 31) android.os.Build.SOC_MODEL else android.os.Build.HARDWARE).orEmpty().ifEmpty { android.os.Build.HARDWARE }
    /** Model fingerprint: size + CRC32 of the first and last 64 KB each (never read wholly) */
    private fun fingerprint(f: File): String = runCatching {
        val crc = java.util.zip.CRC32(); val buf = ByteArray(64 * 1024)
        java.io.RandomAccessFile(f, "r").use { r ->
            for (pos in longArrayOf(0L, maxOf(0L, r.length() - buf.size))) { r.seek(pos); val k = r.read(buf); if (k > 0) crc.update(buf, 0, k) }
        }
        "${f.length()}-${java.lang.Long.toHexString(crc.value)}"
    }.getOrDefault("${f.length()}")
    private fun badFile(src: File) = File(src.parentFile, ".qnn_hubert_bad_" + "${soc()}_${QnnPack.VERSION}_${fingerprint(src)}".replace(Regex("[^0-9A-Za-z._-]"), "_") + ".json")
    /** Returns the reason when this device (this SoC + this QNN version + this model) has already been judged NPU HuBERT unavailable, otherwise null */
    fun knownBad(src: File): String? = badFile(src).takeIf { it.isFile }?.let { f -> runCatching { org.json.JSONObject(f.readText()).optString("why") }.getOrDefault("?") }
    /** Remember unavailable (trial run / verification threw) */
    fun markBad(src: File, why: String) {
        runCatching { badFile(src).writeText(org.json.JSONObject().put("ok", false).put("why", why.take(200)).put("soc", soc()).put("qnn", QnnPack.VERSION).toString()) }
        L.w("NPU HuBERT: remembering this device as unavailable (SoC ${soc()}, QNN ${QnnPack.VERSION}): $why; will not try again, delete .qnn_hubert_bad_* in the model directory to retry")
    }

    /**
     * round16: QNN error-code notes (QnnGraph.h, QAIRT docs). 6031 = QNN_GRAPH_ERROR_ABORTED (aborted by QnnSignal),
     * 6033 = QNN_GRAPH_ERROR_TIMED_OUT (aborted on execution timeout). vivo V2425A's NPU HuBERT reports 6033 at QNN partition 46-49 every time.
     */
    fun qnnErrName(msg: String?): String {
        val c = Regex("Error code: (\\d+)").find(msg ?: return "")?.groupValues?.get(1)?.toIntOrNull() ?: return ""
        return when (c) {
            6031 -> "QNN_GRAPH_ERROR_ABORTED (aborted)"
            6033 -> "QNN_GRAPH_ERROR_TIMED_OUT (execution timed out; likely the graph is split into many QNN partitions and the HTP times out or is busy on later partitions)"
            6004 -> "QNN_GRAPH_ERROR_INVALID_TENSOR"
            6020 -> "QNN_GRAPH_ERROR_CREATE_FAILED"
            6022 -> "QNN_GRAPH_ERROR_FINALIZE_FAILED"
            6039 -> "QNN_GRAPH_ERROR_INVALID_CONTEXT"
            in 6000..6999 -> "QNN graph error $c"
            else -> ""
        }
    }

    /**
     * round16: read the generated context model (ep.context_embed_mode=1) for how many EPContexts (= QNN partitions) and how many nodes with which ops stayed on CPU,
     * log one line. Many partitions indicate ops not reaching the NPU (copying back and forth between partitions, slow and timeout-prone), used to locate 6033.
     */
    internal fun ctxSummaryOf(f: File): String = ctxSummary(f)
    private fun ctxSummary(f: File): String = runCatching {
        val b = f.readBytes()
        val gf = fields(b, 0, b.size).firstOrNull { it.num == 7 && it.wire == 2 } ?: return "no graph"
        val ops = HashMap<String, Int>()
        for (x in fields(b, gf.vStart, gf.vEnd)) if (x.num == 1 && x.wire == 2) {
            val op = fields(b, x.vStart, x.vEnd).firstOrNull { it.num == 4 }?.let { str(b, it) } ?: "?"
            ops[op] = (ops[op] ?: 0) + 1
        }
        val ep = ops.remove("EPContext") ?: 0
        "QNN partitions: $ep, CPU nodes: ${ops.values.sum()}${if (ops.isNotEmpty()) " (" + ops.entries.sortedByDescending { it.value }.take(8).joinToString(" ") { "${it.key}×${it.value}" } + ")" else ""}"
    }.getOrElse { "Read failed: ${it.javaClass.simpleName}" }

    fun open(env: OrtEnvironment, dir: File, src: File, n: Int, ref: OrtSession, outName: String): OrtSession? {
        val arch = QnnPack.deviceArch() ?: return null
        knownBad(src)?.let { L.w("NPU HuBERT: not supported on this device (previous verdict: $it), skipping, using CPU"); return null }
        val base = File(src.parentFile, src.name.removeSuffix(".onnx") + ".qnn${n}_${arch}_${QnnPack.VERSION}")
        val ctx = File(base.path + ".ctx.onnx"); val meta = File(base.path + ".json")
        if (meta.isFile && runCatching { !org.json.JSONObject(meta.readText()).optBoolean("ok", true) }.getOrDefault(false)) {
            L.w("NPU HuBERT: previously judged unavailable (${runCatching { org.json.JSONObject(meta.readText()).optString("why") }.getOrNull()})"); return null
        }
        fun fail(why: String, e: Throwable? = null): OrtSession? {
            if (e != null) L.e("NPU HuBERT：$why", e) else L.w("NPU HuBERT：$why")
            runCatching { meta.writeText(org.json.JSONObject().put("ok", false).put("why", why + (e?.message?.take(160)?.let { "：$it" } ?: "")).toString()) }
            return null
        }
        val t0 = System.nanoTime(); var genMs = 0L
        if (!ctx.isFile || ctx.length() == 0L) {
            val g = File(base.path + ".dq.onnx")
            try {
                val c = rewrite(src, g)
                L.i("NPU HuBERT: rewrote $c dynamic-quantization matmuls (${g.length() shr 20} MB, ${(System.nanoTime() - t0) / 1_000_000}ms)")
                env.createSession(g.absolutePath, opts(dir, ctx, n)).close()
            } catch (e: Throwable) { ctx.delete(); return fail("failed to generate the QNN context", e) } finally { g.delete() }
            genMs = (System.nanoTime() - t0) / 1_000_000
            L.i("NPU HuBERT: generated QNN context ${ctx.name} (${ctx.length() shr 10} KB, ${genMs}ms); ${ctxSummary(ctx)}")
        }
        val t1 = System.nanoTime()
        val s = try { env.createSession(ctx.absolutePath, opts(dir, null, n)) } catch (e: Throwable) {
            L.e("NPU HuBERT: failed to load from cache, deleting the cache to rebuild next time", e); ctx.delete(); return null
        }
        L.i("NPU HuBERT: loaded ${(System.nanoTime() - t1) / 1_000_000}ms${if (genMs > 0) " · first compile ${genMs}ms" else ""}")
        if (!meta.isFile) {
            val cos = runCatching {
                val x = FloatArray(n) { i -> (kotlin.math.sin(i * 0.031) * 0.3 + kotlin.math.sin(i * 0.0071) * 0.2 + (Math.random() - 0.5) * 0.05).toFloat() }
                val a = run(env, ref, x, outName); val bb = run(env, s, x, outName)
                var sum = 0.0; var m = 0
                for (i in 0 until minOf(a.size, bb.size)) {
                    var ab = 0.0; var aa = 0.0; var b2 = 0.0
                    for (j in a[i].indices) { ab += a[i][j] * bb[i][j]; aa += a[i][j] * a[i][j]; b2 += bb[i][j] * bb[i][j] }
                    sum += ab / kotlin.math.sqrt(aa * b2 + 1e-30); m++
                }
                sum / maxOf(m, 1)
            }.onFailure { L.e("NPU HuBERT check error ${qnnErrName(it.message)}", it); markBad(src, "check error: ${qnnErrName(it.message).ifEmpty { it.message ?: it.javaClass.simpleName }}") }.getOrNull()
            if (cos == null || cos.isNaN()) { s.close(); return null }
            val ok = cos >= CHECK_COS
            val why = "Mean cosine similarity vs the CPU version ${"%.4f".format(cos)} (threshold $CHECK_COS)"
            L.i("NPU HuBERT check: $why → ${if (ok) "passed" else "failed"}")
            meta.writeText(org.json.JSONObject().put("ok", ok).put("why", why).toString())
            if (!ok) { s.close(); ctx.delete(); return null }
        }
        return s
    }

    fun run(env: OrtEnvironment, s: OrtSession, x: FloatArray, outName: String): Array<FloatArray> {
        val name = s.inputInfo.keys.first()
        OnnxTensor.createTensor(env, FloatBuffer.wrap(x), longArrayOf(1, x.size.toLong())).use { tin ->
            val want = outName.takeIf { it in s.outputNames } ?: s.outputNames.first()
            s.run(mapOf(name to tin), setOf(want)).use { res ->
                val o = res.get(0) as OnnxTensor
                val sh = (o.info as TensorInfo).shape
                val t = sh[1].toInt(); val d = sh[2].toInt()
                val flat = FloatArray(t * d); o.floatBuffer.get(flat)
                return Array(t) { i -> flat.copyOfRange(i * d, (i + 1) * d) }
            }
        }
    }

    private fun opts(dir: File, gen: File?, n: Int): OrtSession.SessionOptions = OrtSession.SessionOptions().apply {
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        setIntraOpNumThreads(2); setInterOpNumThreads(1)
        setSymbolicDimensionValue("T", n.toLong())
        addQnn(mapOf(
            "backend_path" to File(dir, "libQnnHtp.so").absolutePath,
            "htp_performance_mode" to "burst",
            "enable_htp_fp16_precision" to "1",
            "htp_graph_finalization_optimization_mode" to "3",
        ))
        // When individual ops are unsupported by HTP, allow them to stay on CPU (the generated context model will be EPContext + CPU nodes)
        if (gen != null) {
            addConfigEntry("ep.context_enable", "1")
            addConfigEntry("ep.context_file_path", gen.absolutePath)
            addConfigEntry("ep.context_embed_mode", "1")
        }
    }
}
