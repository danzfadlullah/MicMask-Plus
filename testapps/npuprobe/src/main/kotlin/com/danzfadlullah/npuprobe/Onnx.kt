package com.danzfadlullah.npuprobe

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/**
 * Pembaca ONNX minimal (hasil salinan dari `MtkHubert.kt` aplikasi utama): hanya membaca
 * node, initializer, dan memori-mapping bobot. Dipakai untuk membentuk graf HuBERT.
 */
class OnnxInit(val dims: IntArray, val type: Int, val off: Int, val len: Int, val raw: Boolean, val ints: IntArray? = null)

class OnnxNode(val op: String, val inputs: List<String>, val outputs: List<String> = emptyList(), val name: String = "")

class OnnxFile(f: File) {
    val b: MappedByteBuffer = java.io.RandomAccessFile(f, "r").use {
        it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.length())
    }.also { it.order(ByteOrder.LITTLE_ENDIAN) }
    val inits = HashMap<String, OnnxInit>()
    val nodes = HashMap<String, OnnxNode>()
    val order = ArrayList<OnnxNode>()
    private var p = 0

    private fun varint(): Long {
        var r = 0L; var sh = 0
        while (true) { val x = b.get(p++).toInt() and 0xff; r = r or ((x and 0x7f).toLong() shl sh); if (x < 0x80) return r; sh += 7 }
    }

    private inline fun each(from: Int, to: Int, f: (Int, Int, Int, Int, Long) -> Unit) {
        p = from
        while (p < to) {
            val tag = varint(); val num = (tag ushr 3).toInt(); val w = (tag and 7).toInt()
            when (w) {
                0 -> { val s = p; val v = varint(); val e = p; f(num, w, s, e, v); p = e }
                1 -> { val s = p; p += 8; f(num, w, s, s + 8, 0); p = s + 8 }
                5 -> { val s = p; p += 4; f(num, w, s, s + 4, 0); p = s + 4 }
                2 -> { val len = varint().toInt(); val s = p; f(num, w, s, s + len, 0); p = s + len }
                else -> error("wire type tidak didukung $w")
            }
        }
    }

    private fun str(s: Int, e: Int): String { val a = ByteArray(e - s); for (i in a.indices) a[i] = b.get(s + i); return String(a, Charsets.UTF_8) }

    init {
        var gs = -1; var ge = -1
        each(0, b.capacity()) { num, w, s, e, _ -> if (num == 7 && w == 2) { gs = s; ge = e } }
        require(gs >= 0) { "ONNX tidak punya graph" }
        val nodeR = ArrayList<IntArray>(); val initR = ArrayList<IntArray>()
        each(gs, ge) { num, w, s, e, _ -> if (w == 2) when (num) { 1 -> nodeR += intArrayOf(s, e); 5 -> initR += intArrayOf(s, e) } }
        for ((s0, e0) in nodeR.map { it[0] to it[1] }) {
            val ins = ArrayList<String>(); val outs = ArrayList<String>(); var name = ""; var op = ""
            val sub = ArrayList<IntArray>()
            each(s0, e0) { num, w, s, e, _ -> if (w == 2 && num in 1..4) sub += intArrayOf(num, s, e) }
            for (x in sub) when (x[0]) { 1 -> ins += str(x[1], x[2]); 2 -> outs += str(x[1], x[2]); 3 -> name = str(x[1], x[2]); 4 -> op = str(x[1], x[2]) }
            val nd = OnnxNode(op, ins, outs, name); order += nd
            if (name.isNotEmpty()) nodes[name] = nd
        }
        for ((s0, e0) in initR.map { it[0] to it[1] }) {
            val dims = ArrayList<Int>(); var type = 0; var name = ""; var off = -1; var len = 0; var raw = false
            val strs = ArrayList<IntArray>(); val packed = ArrayList<IntArray>()
            val i32p = ArrayList<IntArray>(); val i32v = ArrayList<Int>()
            each(s0, e0) { num, w, s, e, v ->
                when {
                    num == 1 && w == 0 -> dims += v.toInt()
                    num == 1 && w == 2 -> packed += intArrayOf(s, e)
                    num == 2 && w == 0 -> type = v.toInt()
                    num == 8 && w == 2 -> strs += intArrayOf(s, e)
                    num == 9 && w == 2 -> { off = s; len = e - s; raw = true }
                    num == 4 && w == 2 && off < 0 -> { off = s; len = e - s }
                    num == 5 && w == 2 -> i32p += intArrayOf(s, e)
                    num == 5 && w == 0 -> i32v += v.toInt()
                }
            }
            for (x in packed) { val save = p; p = x[0]; while (p < x[1]) dims += varint().toInt(); p = save }
            for (x in strs) name = str(x[0], x[1])
            for (x in i32p) { val save = p; p = x[0]; while (p < x[1]) i32v += varint().toInt(); p = save }
            if (name.isNotEmpty() && off >= 0) inits[name] = OnnxInit(dims.toIntArray(), type, off, len, raw)
            else if (name.isNotEmpty() && i32v.isNotEmpty()) inits[name] = OnnxInit(dims.toIntArray(), type, -1, 0, false, i32v.toIntArray())
        }
    }

    fun init(n: String): OnnxInit = inits[n] ?: error("ONNX tidak punya initializer $n")
    fun node(n: String): OnnxNode = nodes[n] ?: error("ONNX tidak punya node $n")

    fun f32(n: String): FloatArray {
        val t = init(n); require(t.type == 1) { "$n bukan float (${t.type})" }
        return FloatArray(t.len / 4) { b.getFloat(t.off + it * 4) }
    }

    fun i8(n: String): OnnxInit {
        val t = init(n); require(t.type == 3 && t.raw) { "$n bukan int8 raw (${t.type})" }; return t
    }

    fun zp(n: String): FloatArray {
        val t = init(n); require(t.type == 3) { "$n bukan int8 (${t.type})" }
        t.ints?.let { a -> return FloatArray(a.size) { a[it].toByte().toFloat() } }
        require(t.raw) { "$n bukan int8 raw" }
        return FloatArray(t.len) { b.get(t.off + it).toFloat() }
    }

    fun initIn(node: String): String = node(node).inputs.firstOrNull { it in inits } ?: error("$node tidak punya initializer input")
}

/** Lapisan linear terkuantisasi: W[in][out] = (q - zp[out]) · scale[out] */
class OnnxLin(val o: OnnxFile, val q: OnnxInit, val zpArr: FloatArray, val sc: FloatArray, val bias: FloatArray) {
    val nIn = q.dims[0]
    val nOut = q.dims[1]

    /** Tulis [out][in] (layout FULLY_CONNECTED), bobot dikali [k]. */
    fun fill(bb: ByteBuffer, k: Float) {
        for (oo in 0 until nOut) {
            val s = sc[oo] * k; val z = zpArr[oo]
            for (i in 0 until nIn) bb.putFloat((o.b.get(q.off + i * nOut + oo) - z) * s)
        }
    }
}

fun linOf(o: OnnxFile, base: String, mm: String = "MatMul", add: String = "Add"): OnnxLin {
    val n = o.node("$base/${mm}_quant")
    val q = o.i8(n.inputs[1]); val zp = o.zp(n.inputs[3])
    val sc = o.f32(o.initIn("$base/${mm}_quant_scales_mul"))
    val bias = o.f32(o.initIn("$base/$add"))
    require(q.dims.size == 2 && sc.size == q.dims[1] && zp.size == q.dims[1] && bias.size == q.dims[1]) {
        "$base bentuknya tidak cocok ${q.dims.toList()}"
    }
    return OnnxLin(o, q, zp, sc, bias)
}