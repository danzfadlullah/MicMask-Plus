package com.danzfadlullah.npuprobe

import com.google.flatbuffers.FlatBufferBuilder
import java.io.File
import java.nio.ByteBuffer

/**
 * Pembentuk graf HuBERT untuk probe (salinan logika `MtkHubert.writeTflite` aplikasi utama).
 * Tambahan: pilihan varian (GELU tanh, skalar rank-1, RSQRT untuk normalisasi) dan opsi
 * mengekspos tensor antara sebagai output untuk bisect tahap.
 */
object HubertGraph {
    const val N_IN = 16320
    const val FRAMES = 50
    const val DIM = 768
    const val CHECK_COS = 0.95

    /** Cara menormalkan feature extractor: seperti aplikasi (MEAN axis=2 pada 4D) atau transpose ke [C,T] lalu norm axis=1. */
    enum class NormMode(val label: String) {
        AXIS2("norm axis=2 (seperti aplikasi)"),
        TRANSPOSE("norm transpose [C,T] axis=1"),
        DEPTHWISE("mean lewat depthwise conv"),
        BMM("mean lewat BATCH_MATMUL"),
    }

    enum class Variant(val label: String) {
        EXACT("exact: GELU erf, skalar rank-0"),
        EXACT_R1("exact + skalar rank-1"),
        GELU_TANH("GELU tanh"),
        NORM_RSQRT("LayerNorm RSQRT"),
    }

    class Built(val g: Tflite.G, val outputs: List<Int>, val labels: List<String>)

    /**
     * Bangun graf v2 (768) atau v1 (256, 9 lapisan + final_proj).
     * [maxLayers] >= 0 membatasi jumlah lapisan transformer; [includeProj]/[includePos] false
     * memotong graf setelah feature extractor / setelah proj, supaya tiap tahap bisa diuji
     * sendiri (graf lebih kecil, CPU bisa mengompilasi, dan NaN bisa dilacak per tahap).
     */
    fun build(
        src: File,
        variant: Variant = Variant.EXACT,
        stageOutputs: Boolean = true,
        v1: Boolean = false,
        maxLayers: Int = -1,
        includeProj: Boolean = true,
        includePos: Boolean = true,
        featLayers: Int = 7,
        normMode: NormMode = NormMode.AXIS2,
        featParts: Int = 3,
        eps: Float = 1e-5f,
    ): Built {
        val o = OnnxFile(src)
        val g = Tflite.G()
        val b = B(g, variant, normMode, eps)
        val outs = ArrayList<Int>(); val labels = ArrayList<String>()
        fun mark(x: Int, label: String) { if (stageOutputs) { outs += x; labels += label } }

        var x = g.input("source", intArrayOf(1, 1, N_IN / 5, 5))
        for (i in 0 until featLayers.coerceIn(1, 7)) {
            val wn = "hubert.feature_extractor.conv_layers.$i.0.weight"
            val t = o.init(wn); val co = t.dims[0]; val ci = t.dims[1]; val k = t.dims[2]
            val w = o.f32(wn)
            if (i == 0) {
                require(ci == 1 && k == 10) { "conv0 ${t.dims.toList()} bukan [512,1,10]" }
                x = b.conv(x, co, 2, 1, null, "c0") { bb -> for (oo in 0 until co) for (j in 0 until 2) for (p in 0 until 5) bb.putFloat(w[oo * 10 + j * 5 + p]) }
                if (featParts >= 2) {
                    val gm = o.f32(o.initIn("/feature_extractor/conv_layers.0/conv_layers.0.2/Mul"))
                    val bt = o.f32(o.initIn("/feature_extractor/conv_layers.0/conv_layers.0.2/Add"))
                    x = when (normMode) {
                        NormMode.TRANSPOSE -> b.normOverTime(x, gm, bt, "gn")
                        NormMode.DEPTHWISE -> b.normDepthwise(x, gm, bt, "gn")
                        NormMode.BMM -> b.normBmm(x, gm, bt, "gn")
                        else -> b.norm(x, 2, gm, bt, "gn")
                    }
                }
                if (featParts >= 3) x = b.gelu(x)
            } else {
                x = b.conv(x, co, k, 2, null, "c$i") { bb -> for (oo in 0 until co) for (kk in 0 until k) for (ii in 0 until ci) bb.putFloat(w[(oo * ci + ii) * k + kk]) }
                x = b.gelu(x)
            }
        }
        if (featLayers < 7 || !includeProj) {
            return Built(g, listOf(x), listOf("feat${featLayers}p${featParts}${b.shp(x).toList()}"))
        }
        val tt = b.shp(x)[2]; val c = b.shp(x)[3]
        require(tt == FRAMES && c == 512) { "feature extractor ${b.shp(x).toList()} bukan [1,1,50,512]" }
        mark(x, "feat[1,1,50,512]")
        if (!includeProj) return Built(g, listOf(x), listOf("feat[1,1,50,512]"))
        x = b.reshape(x, intArrayOf(tt, c))
        x = b.norm(x, 1, o.f32("hubert.layer_norm.weight"), o.f32("hubert.layer_norm.bias"), "ln0")
        x = b.fc(x, linOf(o, "/post_extract_proj"), 1f, "proj")
        mark(x, "proj[50,768]")
        if (!includePos) return Built(g, listOf(x), listOf("proj[50,768]"))
        val d = 768
        val pt = o.init("hubert.encoder.pos_conv.0.weight"); require(pt.dims.toList() == listOf(768, 48, 128)) { "pos_conv ${pt.dims.toList()}" }
        val pw = o.f32("hubert.encoder.pos_conv.0.weight"); val pb = o.f32("hubert.encoder.pos_conv.0.bias")
        val xp = b.pad(b.reshape(x, intArrayOf(1, 1, tt, d)), intArrayOf(0, 0, 0, 0, 64, 64, 0, 0))
        val parts = IntArray(16) { gi ->
            val xs = b.slice(xp, intArrayOf(0, 0, 0, 48 * gi), intArrayOf(1, 1, tt + 128, 48))
            b.conv(xs, 48, 128, 1, FloatArray(48) { pb[48 * gi + it] }, "pos$gi") { bb ->
                for (oo in 0 until 48) for (kk in 0 until 128) for (ii in 0 until 48) bb.putFloat(pw[((48 * gi + oo) * 48 + ii) * 128 + kk])
            }
        }
        val pc = b.slice(b.concat(parts, 3), intArrayOf(0, 0, 0, 0), intArrayOf(1, 1, tt, d))
        x = b.add(x, b.reshape(b.gelu(pc), intArrayOf(tt, d)))
        x = b.norm(x, 1, o.f32("hubert.encoder.layer_norm.weight"), o.f32("hubert.encoder.layer_norm.bias"), "lnE")
        mark(x, "pos[50,768]")

        val h = 12; val dh = 64; val sc = 1f / kotlin.math.sqrt(dh.toFloat())
        fun heads(y: Int) = b.transpose(b.reshape(y, intArrayOf(tt, h, dh)), intArrayOf(1, 0, 2))
        val layers = if (maxLayers >= 0) maxLayers else if (v1) 9 else 12
        for (l in 0 until layers) {
            val p = "/encoder/layers.$l"; val pre = "hubert.encoder.layers.$l."
            val q = heads(b.fc(x, linOf(o, "$p/self_attn", "MatMul", "Add"), sc, "q$l"))
            val k = heads(b.fc(x, linOf(o, "$p/self_attn", "MatMul_1", "Add_1"), 1f, "k$l"))
            val v = heads(b.fc(x, linOf(o, "$p/self_attn", "MatMul_2", "Add_2"), 1f, "v$l"))
            val a = b.softmax(b.bmm(q, k, true))
            val ctx = b.reshape(b.transpose(b.bmm(a, v, false), intArrayOf(1, 0, 2)), intArrayOf(tt, d))
            x = b.add(x, b.fc(ctx, linOf(o, "$p/self_attn", "Gemm_MatMul", "Gemm_Add"), 1f, "o$l"))
            x = b.norm(x, 1, o.f32(pre + "self_attn_layer_norm.weight"), o.f32(pre + "self_attn_layer_norm.bias"), "ln${l}a")
            val f = b.fc(b.gelu(b.fc(x, linOf(o, "$p/fc1"), 1f, "f1_$l")), linOf(o, "$p/fc2"), 1f, "f2_$l")
            x = b.norm(b.add(x, f), 1, o.f32(pre + "final_layer_norm.weight"), o.f32(pre + "final_layer_norm.bias"), "ln${l}b")
            if (l == 0 || l == 3 || l == 6 || l == 9 || l == layers - 1) mark(x, "layer$l[50,768]")
        }
        if (v1) {
            val wt = o.init("final_proj_wT"); require(wt.dims.toList() == listOf(768, 256)) { "final_proj ${wt.dims.toList()}" }
            val w = o.f32("final_proj_wT")
            x = b.fcDense(x, FloatArray(256 * 768) { val oo = it / 768; val ii = it % 768; w[ii * 256 + oo] }, 256, o.f32("final_proj_b"), "fproj")
        }
        val lastLabel = when {
            v1 -> "out[50,256]"
            layers == 0 -> "pos[50,768]"
            else -> "layer${layers - 1}[50,768]"
        }
        mark(x, lastLabel)
        val all = if (stageOutputs) outs.distinct() else listOf(x)
        val allLabels = if (stageOutputs) labels else listOf(lastLabel)
        return Built(g, all, allLabels)
    }

    class B(
        val g: Tflite.G,
        private val v: Variant = Variant.EXACT,
        private val normMode: NormMode = NormMode.AXIS2,
        private val eps: Float = 1e-5f,
    ) {
        fun shp(x: Int) = g.ts[x].shape
        private fun scalar(p: String, value: Float): Int =
            if (v == Variant.EXACT_R1) g.floats(p, intArrayOf(1), 1) { it.putFloat(value) } else g.scalar(p, value)
        private fun op(code: Int, ins: IntArray, shape: IntArray, optType: Int = 0, opt: ((FlatBufferBuilder) -> Int)? = null) = g.op(code, ins, shape, optType, opt)

        private val empty1: (FlatBufferBuilder) -> Int = { fb -> fb.startTable(1); fb.endTable() }
        private val empty2: (FlatBufferBuilder) -> Int = { fb -> fb.startTable(2); fb.endTable() }

        fun conv(x: Int, co: Int, k: Int, stride: Int, bias: FloatArray?, p: String, wFill: (ByteBuffer) -> Unit): Int {
            val s = shp(x); val ci = s[3]; val lo = (s[2] - k) / stride + 1
            val w = g.floats("${p}_w", intArrayOf(co, 1, k, ci), co * k * ci, wFill)
            val b = g.floats("${p}_b", intArrayOf(co), co) { bb -> for (i in 0 until co) bb.putFloat(bias?.get(i) ?: 0f) }
            return op(Tflite.CONV_2D, intArrayOf(x, w, b), intArrayOf(1, 1, lo, co), Tflite.OPT_CONV) { fb ->
                fb.startTable(7); fb.addByte(0, 1.toByte(), 0); fb.addInt(1, stride, 0); fb.addInt(2, 1, 0); fb.endTable()
            }
        }

        fun fc(x: Int, l: OnnxLin, k: Float, p: String): Int {
            val s = shp(x); require(s.size == 2 && s[1] == l.nIn) { "$p: ${s.toList()} != ${l.nIn}" }
            val w = g.floats("${p}_w", intArrayOf(l.nOut, l.nIn), l.nOut * l.nIn) { bb -> l.fill(bb, k) }
            val b = g.fl("${p}_b", FloatArray(l.nOut) { l.bias[it] * k })
            return op(Tflite.FULLY_CONNECTED, intArrayOf(x, w, b), intArrayOf(s[0], l.nOut), Tflite.OPT_FC) { fb -> fb.startTable(5); fb.endTable() }
        }

        fun fcDense(x: Int, wOutIn: FloatArray, nOut: Int, bias: FloatArray, p: String): Int {
            val s = shp(x); val nIn = s[1]
            val w = g.fl("${p}_w", wOutIn, intArrayOf(nOut, nIn)); val b = g.fl("${p}_b", bias)
            return op(Tflite.FULLY_CONNECTED, intArrayOf(x, w, b), intArrayOf(s[0], nOut), Tflite.OPT_FC) { fb -> fb.startTable(5); fb.endTable() }
        }

        private fun bshape(a: IntArray, b: IntArray): IntArray {
            val n = maxOf(a.size, b.size)
            return IntArray(n) { i -> val x = a.getOrElse(i - (n - a.size)) { 1 }; val y = b.getOrElse(i - (n - b.size)) { 1 }; maxOf(x, y) }
        }

        fun add(a: Int, b: Int) = op(Tflite.ADD, intArrayOf(a, b), bshape(shp(a), shp(b)), Tflite.OPT_ADD, empty2)
        fun mul(a: Int, b: Int) = op(Tflite.MUL, intArrayOf(a, b), bshape(shp(a), shp(b)), Tflite.OPT_MUL, empty1)
        fun sub(a: Int, b: Int) = op(Tflite.SUB, intArrayOf(a, b), bshape(shp(a), shp(b)), 28, empty2)
        fun div(a: Int, b: Int) = op(Tflite.DIV, intArrayOf(a, b), bshape(shp(a), shp(b)), 29, empty1)
        fun sqrt(x: Int) = op(Tflite.SQRT, intArrayOf(x), shp(x))
        fun tanh(x: Int) = op(Tflite.TANH, intArrayOf(x), shp(x))

        fun gelu(x: Int): Int = when (v) {
            Variant.GELU_TANH -> {
                // 0.5x(1 + tanh(0.79788456 (x + 0.044715 x^3)))
                val x3 = mul(mul(x, x), x)
                val inner = mul(scalar("gelu_k", 0.79788456f), add(x, mul(scalar("gelu_c", 0.044715f), x3)))
                mul(mul(scalar("gelu_h", 0.5f), x), add(scalar("gelu_1", 1f), tanh(inner)))
            }
            else -> op(Tflite.GELU, intArrayOf(x), shp(x), Tflite.OPT_GELU, empty1)
        }

        fun softmax(x: Int) = op(Tflite.SOFTMAX, intArrayOf(x), shp(x), Tflite.OPT_SOFTMAX) { fb -> fb.startTable(1); fb.addFloat(0, 1f, 0.0); fb.endTable() }

        fun mean(x: Int, ax: Int, keep: Boolean = true): Int {
            val s = if (keep) shp(x).copyOf().also { it[ax] = 1 } else shp(x).filterIndexed { i, _ -> i != ax }.toIntArray().let { if (it.isEmpty()) intArrayOf(1) else it }
            return op(Tflite.MEAN, intArrayOf(x, g.i32("ax", intArrayOf(ax))), s, Tflite.OPT_MEAN) { fb -> fb.startTable(1); fb.addBoolean(0, keep, false); fb.endTable() }
        }

        fun reshape(x: Int, s: IntArray) = op(Tflite.RESHAPE, intArrayOf(x, g.i32("shape", s)), s)

        fun transpose(x: Int, perm: IntArray): Int { val s = shp(x); return op(Tflite.TRANSPOSE, intArrayOf(x, g.i32("perm", perm)), IntArray(perm.size) { s[perm[it]] }) }

        fun slice(x: Int, begin: IntArray, size: IntArray) = op(Tflite.SLICE, intArrayOf(x, g.i32("b", begin), g.i32("s", size)), size)

        fun pad(x: Int, pads: IntArray): Int {
            val s = shp(x); return op(Tflite.PAD, intArrayOf(x, g.i32("pads", pads, intArrayOf(s.size, 2))), IntArray(s.size) { s[it] + pads[2 * it] + pads[2 * it + 1] })
        }

        fun concat(xs: IntArray, ax: Int): Int {
            val s = shp(xs[0]).copyOf(); s[ax] = xs.sumOf { shp(it)[ax] }
            return op(Tflite.CONCAT, xs, s, Tflite.OPT_CONCAT, empty2)
        }

        fun bmm(a: Int, b: Int, adjY: Boolean): Int {
            val sa = shp(a); val sb = shp(b)
            return op(Tflite.BATCH_MATMUL, intArrayOf(a, b), intArrayOf(sa[0], sa[1], if (adjY) sb[1] else sb[2]), Tflite.OPT_BMM) { fb ->
                fb.startTable(3); fb.addBoolean(1, adjY, false); fb.endTable()
            }
        }

        /** Mean per kanal lewat DEPTHWISE_CONV_2D (kernel = panjang waktu, stride = panjang waktu). */
        private fun dwMean(x: Int, len: Int, p: String): Int {
            val c = shp(x)[3]
            val w = g.floats("${p}_w", intArrayOf(1, 1, len, c), len * c) { bb -> repeat(len * c) { bb.putFloat(1f / len) } }
            val b = g.fl("${p}_b", FloatArray(c))
            return op(4, intArrayOf(x, w, b), intArrayOf(1, 1, 1, c), 2) { fb ->
                fb.startTable(5); fb.addByte(0, 1.toByte(), 0); fb.addInt(1, len, 0); fb.addInt(2, 1, 0); fb.endTable()
            }
        }

        /** GroupNorm versi depthwise: mean/var dihitung tanpa op MEAN (kandidat perbaikan NaN NPU). */
        fun normDepthwise(x: Int, gamma: FloatArray, beta: FloatArray, p: String): Int {
            val len = shp(x)[2]
            val m = dwMean(x, len, "${p}_m")
            val d = sub(x, m)
            val v = dwMean(mul(d, d), len, "${p}_v")
            val n = div(d, sqrt(add(v, scalar("${p}_eps", eps))))
            return add(mul(n, g.fl("${p}_g", gamma)), g.fl("${p}_b", beta))
        }

        /** Mean sepanjang waktu lewat BATCH_MATMUL vektor satu [1,1,T] × [1,T,C] → [1,1,C], lalu × 1/T. */
        private fun bmmMean(x4: Int, len: Int, p: String): Int {
            val c = shp(x4)[3]
            val ones = g.fl("${p}_ones", FloatArray(len) { 1f }, intArrayOf(1, len))
            val m = bmm(reshape(ones, intArrayOf(1, 1, len)), reshape(x4, intArrayOf(1, len, c)), false)
            return mul(reshape(m, intArrayOf(1, 1, 1, c)), scalar("${p}_inv", 1f / len))
        }

        /** GroupNorm versi matmul: mean/var via BMM (akumulasi lebih presisi daripada depthwise kernel panjang). */
        fun normBmm(x: Int, gamma: FloatArray, beta: FloatArray, p: String): Int {
            val len = shp(x)[2]
            val m = bmmMean(x, len, "${p}_m")
            val d = sub(x, m)
            val v = bmmMean(mul(d, d), len, "${p}_v")
            val n = div(d, sqrt(add(v, scalar("${p}_eps", eps))))
            return add(mul(n, g.fl("${p}_g", gamma)), g.fl("${p}_b", beta))
        }

        /** Norm per kanal atas sumbu waktu untuk [1,1,T,C]: reshape [T,C] → transpose [C,T] → norm axis=1 → balik. */
        fun normOverTime(x: Int, gamma: FloatArray, beta: FloatArray, p: String): Int {
            val sh = shp(x); val t = sh[2]; val ch = sh[3]
            val x2 = reshape(x, intArrayOf(t, ch))
            val xt = transpose(x2, intArrayOf(1, 0))
            val n = norm(xt, 1, gamma, beta, p)
            return reshape(transpose(n, intArrayOf(1, 0)), intArrayOf(1, 1, t, ch))
        }

        /** (x - mean) / sqrt(var + eps) · γ + β */
        fun norm(x: Int, ax: Int, gamma: FloatArray, beta: FloatArray, p: String): Int {
            val d = sub(x, mean(x, ax)); val variance = mean(mul(d, d), ax)
            val den = add(variance, scalar("${p}_eps", eps))
            val n = if (v == Variant.NORM_RSQRT) mul(d, op(76, intArrayOf(den), shp(den))) else div(d, sqrt(den))
            return add(mul(n, g.fl("${p}_g", gamma)), g.fl("${p}_b", beta))
        }
    }
}