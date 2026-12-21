package com.taocrypt.micmask

import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

/**
 * Phase locking (borrowed from mobile-rvc's phase_lock, MIT): RVC sine excitation starts each block at phase 0, and inter-block phase jumps cause a slight "ticking" sound.
 * Here the random initial phase of l_sin_gen in the synthesizer (ScatterND, always 0 on the fundamental-frequency path) is replaced with the new input ph0[1,1,1] (unit: cycles),
 * fed by LiveRvc with the phase actually advanced by the previous block, making adjacent blocks' sine phases continuous.
 * Rewrite results live beside the original model as <name>.pl.onnx; models without this structure return null (use the original model as usual).
 */
object PhaseLock {
    const val INPUT = "ph0"
    private class F(val num: Int, val wire: Int, val start: Int, val end: Int, val vs: Int, val ve: Int)

    /** round7 N2: models are now mmap (off-heap) read, no longer whole readBytes into the Java heap (vivo V2425A about 38 MB each time, repeated OOMs once the heap filled) */
    private class B(val bb: java.nio.ByteBuffer) {
        operator fun get(i: Int): Byte = bb.get(i)
        val size get() = bb.limit()
        fun bytes(from: Int, to: Int): ByteArray { val a = ByteArray(to - from); val d = bb.duplicate(); d.position(from); d.get(a); return a }
        /** Write [from, to) out as-is (in 1 MB segments, never copied whole into the heap) */
        fun copy(o: OutputStream, from: Int, to: Int) {
            val tmp = ByteArray(minOf(1 shl 20, maxOf(0, to - from)))
            val d = bb.duplicate(); d.position(from)
            var left = to - from
            while (left > 0) { val k = minOf(left, tmp.size); d.get(tmp, 0, k); o.write(tmp, 0, k); left -= k }
        }
    }
    private fun varint(b: B, p0: Int): Pair<Long, Int> {
        var p = p0; var r = 0L; var sh = 0
        while (true) { val x = b[p++].toInt() and 0xff; r = r or ((x and 0x7f).toLong() shl sh); if (x < 0x80) break; sh += 7 }
        return r to p
    }
    private fun fields(b: B, from: Int, to: Int): List<F> {
        val out = ArrayList<F>(); var p = from
        while (p < to) {
            val s = p; val (tag, p1) = varint(b, p); p = p1
            val num = (tag ushr 3).toInt(); val w = (tag and 7).toInt()
            when (w) {
                0 -> { val (_, p2) = varint(b, p); out += F(num, w, s, p2, p, p2); p = p2 }
                1 -> { out += F(num, w, s, p + 8, p, p + 8); p += 8 }
                5 -> { out += F(num, w, s, p + 4, p, p + 4); p += 4 }
                2 -> { val (len, p2) = varint(b, p); val e = p2 + len.toInt(); out += F(num, w, s, e, p2, e); p = e }
                else -> throw IllegalStateException("wire $w")
            }
        }
        return out
    }
    private fun str(b: B, f: F) = String(b.bytes(f.vs, f.ve), Charsets.UTF_8)
    private fun wv(o: OutputStream, v: Long) { var x = v; while (x and 0x7fL.inv() != 0L) { o.write(((x and 0x7f) or 0x80).toInt()); x = x ushr 7 }; o.write(x.toInt()) }
    private fun wb(o: OutputStream, num: Int, b: ByteArray) { wv(o, (num shl 3 or 2).toLong()); wv(o, b.size.toLong()); o.write(b) }
    private fun wi(o: OutputStream, num: Int, v: Long) { wv(o, (num shl 3).toLong()); wv(o, v) }
    private fun msg(f: (ByteArrayOutputStream) -> Unit) = ByteArrayOutputStream().also(f).toByteArray()

    /** ValueInfoProto：ph0 float[1,1,1] */
    private fun inputInfo(): ByteArray {
        val dim = msg { wi(it, 1, 1) }
        val shape = msg { o -> repeat(3) { wb(o, 1, dim) } }
        val tt = msg { wi(it, 1, 1); wb(it, 2, shape) }
        val type = msg { wb(it, 1, tt) }
        return msg { wb(it, 1, INPUT.toByteArray()); wb(it, 2, type) }
    }

    /** Models this process already had insufficient memory rewriting (never retry repeatedly within the same process; vivo logs showed a dozen retries within a minute, each OOMing) */
    private val oomFailed = java.util.Collections.synchronizedSet(HashSet<String>())

    fun prepare(model: File): File? {
        if (model.name.endsWith(".pl.onnx")) return model
        val dst = File(model.parentFile, model.name.removeSuffix(".onnx") + ".pl.onnx")
        val no = File(model.parentFile, model.name + ".nopl")
        if (no.isFile && no.readText() == "${model.length()}@${model.lastModified()}") return null
        if (dst.isFile && dst.lastModified() >= model.lastModified()) return dst
        val key = "${model.absolutePath}@${model.length()}@${model.lastModified()}"
        if (key in oomFailed) return null
        return try {
            if (rewrite(model, dst)) { L.i("Phase lock: rewrote ${model.name}"); dst }
            else { runCatching { no.writeText("${model.length()}@${model.lastModified()}") }; L.w("Phase lock: ${model.name} has no rewritable sinusoidal excitation, proceeding as usual"); null }
        } catch (oom: OutOfMemoryError) {
            oomFailed += key; dst.delete()
            L.w("Phase lock: out of memory while rewriting ${model.name}, no further attempts in this process, continuing with the original model"); null
        } catch (t: Throwable) { L.e("Phase lock rewrite of ${model.name} failed", t); dst.delete(); null }
    }

    private fun rewrite(src: File, dst: File): Boolean {
        val b = java.io.RandomAccessFile(src, "r").use { B(it.channel.map(java.nio.channels.FileChannel.MapMode.READ_ONLY, 0, it.length())) }
        val top = fields(b, 0, b.size)
        val gf = top.firstOrNull { it.num == 7 && it.wire == 2 } ?: return false
        val gfs = fields(b, gf.vs, gf.ve)
        // Find ScatterND's output in l_sin_gen, and the Add consuming it
        var scat: String? = null
        for (f in gfs) if (f.num == 1 && f.wire == 2) {
            val xs = fields(b, f.vs, f.ve)
            val op = xs.firstOrNull { it.num == 4 }?.let { str(b, it) }
            val name = xs.firstOrNull { it.num == 3 }?.let { str(b, it) } ?: ""
            if (op == "ScatterND" && name.contains("l_sin_gen")) scat = xs.firstOrNull { it.num == 2 }?.let { str(b, it) }
        }
        val sc = scat ?: return false
        var addNode: F? = null
        for (f in gfs) if (f.num == 1 && f.wire == 2) {
            val xs = fields(b, f.vs, f.ve)
            if (xs.firstOrNull { it.num == 4 }?.let { str(b, it) } == "Add" && xs.any { it.num == 1 && str(b, it) == sc }) { addNode = f; break }
        }
        val an = addNode ?: return false
        val newNode = msg { o ->
            for (x in fields(b, an.vs, an.ve)) if (x.num == 1 && str(b, x) == sc) wb(o, 1, INPUT.toByteArray()) else o.write(b.bytes(x.start, x.end))
        }
        // New GraphProto length: original length - original Add node field + new node field + new input field (weights etc. stream-copied as-is, the whole graph is never assembled on the heap)
        val nodeField = msg { wb(it, 1, newNode) }
        val inField = msg { wb(it, 11, inputInfo()) }
        val glen = (gf.ve - gf.vs).toLong() - (an.end - an.start) + nodeField.size + inField.size
        BufferedOutputStream(FileOutputStream(dst), 1 shl 20).use { o ->
            for (f in top) {
                if (f !== gf) { b.copy(o, f.start, f.end); continue }
                wv(o, (7 shl 3 or 2).toLong()); wv(o, glen)
                for (g in gfs) if (g === an) o.write(nodeField) else b.copy(o, g.start, g.end)
                o.write(inField)
            }
        }
        return true
    }
}
