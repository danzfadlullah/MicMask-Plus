package com.danzfadlullah.npuprobe

import com.google.flatbuffers.FlatBufferBuilder
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * Penulis TFLite minimal (schema v3) hasil salinan dari `MtkVocoder.kt` aplikasi utama,
 * ditambah dukungan banyak output (dipakai untuk bisect tahap HuBERT).
 * Konstanta operator mengikuti LiteRT/TFLite BuiltinOperator.
 */
object Tflite {
    const val ADD = 0; const val CONCAT = 2; const val CONV_2D = 3; const val FULLY_CONNECTED = 9
    const val MUL = 18; const val RESHAPE = 22; const val SOFTMAX = 25; const val TANH = 28
    const val PAD = 34; const val TRANSPOSE = 39; const val MEAN = 40; const val SUB = 41
    const val DIV = 42; const val SLICE = 65; const val SQRT = 75; const val BATCH_MATMUL = 126
    const val GELU = 150; const val LEAKY_RELU = 98; const val TRANSPOSE_CONV = 67

    const val OPT_CONV = 1; const val OPT_ADD = 11; const val OPT_MUL = 21; const val OPT_SOFTMAX = 9
    const val OPT_MEAN = 27; const val OPT_FC = 8; const val OPT_CONCAT = 10; const val OPT_BMM = 101
    const val OPT_GELU = 116; const val OPT_LEAKY = 75; const val OPT_TCONV = 49

    class Tn(val name: String, val shape: IntArray, val type: Byte = 0, val bytes: Int = 0, val fill: ((ByteBuffer) -> Unit)? = null)

    class Op(val code: Int, val ins: IntArray, val outs: IntArray, val optType: Int, val opt: ((FlatBufferBuilder) -> Int)?)

    class G {
        val ts = ArrayList<Tn>()
        val ops = ArrayList<Op>()
        val ins = ArrayList<Int>()
        var n = 0

        fun add(t: Tn): Int { ts += t; return ts.size - 1 }
        fun act(p: String, shape: IntArray): Int = add(Tn("${p}_${n++}", shape))
        fun input(name: String, shape: IntArray): Int = add(Tn(name, shape)).also { ins += it }
        fun floats(p: String, shape: IntArray, count: Int, fill: (ByteBuffer) -> Unit): Int =
            add(Tn("${p}_${n++}", shape, 0, count * 4, fill))
        fun i32(p: String, xs: IntArray, shape: IntArray = intArrayOf(xs.size)): Int =
            add(Tn("${p}_${n++}", shape, 2, xs.size * 4) { bb -> xs.forEach { bb.putInt(it) } })
        fun fl(p: String, a: FloatArray, shape: IntArray = intArrayOf(a.size)): Int =
            floats(p, shape, a.size) { bb -> a.forEach { bb.putFloat(it) } }
        fun scalar(p: String, v: Float): Int = floats(p, IntArray(0), 1) { it.putFloat(v) }
        fun op(code: Int, inputs: IntArray, shape: IntArray, optType: Int = 0, opt: ((FlatBufferBuilder) -> Int)? = null): Int {
            val y = act("t", shape)
            ops += Op(code, inputs, intArrayOf(y), optType, opt)
            return y
        }
        fun len(x: Int): Int = ts[x].shape[2]
        fun ch(x: Int): Int = ts[x].shape[3]
    }

    /** Tulis .tflite; graf besar dibangun di memory-mapped file supaya tidak membebani heap. */
    fun write(g: G, outs: List<Int>, out: File, graphName: String = "npuprobe") {
        val total = g.ts.sumOf { it.bytes.toLong() + 64 } + g.ts.size * 256L + g.ops.size * 256L + (8L shl 20)
        require(total < Int.MAX_VALUE) { "graf terlalu besar ${total shr 20} MB" }
        val scratch = File(out.path + ".build")
        var scratchCh: FileChannel? = null
        val big = total > (64L shl 20)
        val b = FlatBufferBuilder(total.toInt(), object : FlatBufferBuilder.ByteBufferFactory() {
            override fun newByteBuffer(capacity: Int): ByteBuffer {
                if (!big) return ByteBuffer.allocateDirect(capacity).order(ByteOrder.LITTLE_ENDIAN)
                scratchCh?.close(); scratch.delete()
                val ch = java.io.RandomAccessFile(scratch, "rw").channel; scratchCh = ch
                return ch.map(FileChannel.MapMode.READ_WRITE, 0, capacity.toLong()).order(ByteOrder.LITTLE_ENDIAN)
            }
        })
        try { writeInto(b, g, outs, out, graphName) } finally { runCatching { scratchCh?.close() }; scratch.delete() }
    }

    private fun writeInto(b: FlatBufferBuilder, g: G, outs: List<Int>, out: File, graphName: String) {
        fun ints(xs: IntArray): Int { b.startVector(4, xs.size, 4); for (i in xs.indices.reversed()) b.addInt(xs[i]); return b.endVector() }
        fun offs(xs: List<Int>): Int { b.startVector(4, xs.size, 4); for (i in xs.indices.reversed()) b.addOffset(xs[i]); return b.endVector() }
        val bufs = ArrayList<Int>()
        b.startTable(3); bufs += b.endTable()
        val tbuf = IntArray(g.ts.size)
        for ((i, t) in g.ts.withIndex()) {
            val f = t.fill ?: continue
            val v = b.createUnintializedVector(1, t.bytes, 16).order(ByteOrder.LITTLE_ENDIAN)
            f(v); check(v.position() == t.bytes) { "${t.name} 写入 ${v.position()} ≠ ${t.bytes} 字节" }
            val vo = b.endVector()
            b.startTable(3); b.addOffset(0, vo, 0); bufs += b.endTable(); tbuf[i] = bufs.size - 1
        }
        val toffs = g.ts.mapIndexed { i, t ->
            val nm = b.createString(t.name); val sh = ints(t.shape)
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
        val tv = offs(toffs); val iv = ints(g.ins.toIntArray()); val ov = ints(outs.toIntArray())
        val opv = offs(ooffs); val sn = b.createString(graphName)
        b.startTable(6); b.addOffset(0, tv, 0); b.addOffset(1, iv, 0); b.addOffset(2, ov, 0); b.addOffset(3, opv, 0); b.addOffset(4, sn, 0)
        val sg = b.endTable()
        fun tmap(i: Int): Int { val nm = b.createString(g.ts[i].name); b.startTable(2); b.addOffset(0, nm, 0); b.addInt(1, i, 0); return b.endTable() }
        val si = offs(g.ins.map { tmap(it) }); val so = offs(outs.map { tmap(it) }); val sk = b.createString("serving_default")
        b.startTable(5); b.addOffset(0, si, 0); b.addOffset(1, so, 0); b.addOffset(2, sk, 0); b.addInt(4, 0, 0)
        val sig = b.endTable()
        val sigv = offs(listOf(sig)); val cv = offs(coffs); val sgv = offs(listOf(sg)); val bv = offs(bufs)
        val desc = b.createString("MicMask $graphName npuprobe")
        b.startTable(10); b.addInt(0, 3, 0); b.addOffset(1, cv, 0); b.addOffset(2, sgv, 0); b.addOffset(3, desc, 0)
        b.addOffset(4, bv, 0); b.addOffset(7, sigv, 0)
        val model = b.endTable()
        b.finish(model, "TFL3")
        val data = b.dataBuffer()
        val tmp = File(out.path + ".tmp")
        FileOutputStream(tmp).channel.use { ch -> while (data.hasRemaining()) ch.write(data) }
        out.delete(); require(tmp.renameTo(out)) { "gagal menulis ${out.name}" }
    }
}