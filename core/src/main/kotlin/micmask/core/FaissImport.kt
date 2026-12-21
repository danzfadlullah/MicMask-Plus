package micmask.core

import java.io.BufferedInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * On-device conversion of an RVC-trained faiss `.index` (IndexIVFFlat, magic IwFl; since round7 also IndexIVFScalarQuantizer, magic IwSq, imported via dequantization) into [FaissIvfIndex]'s ATRIIDX1 format.
 * When there are too many vectors, sample proportionally per inverted list down to [cap] (default 10k, ~30 MB for v2), bounding memory and search time; centroids stay unchanged.
 * In the App, cap is 10k / 30k / all (Int.MAX_VALUE); [maxBytes] caps memory for the kept vectors kept x d x 4 -- exceeding it lowers cap further,
 * and in any case kept total x d never exceeds what a single FloatArray can hold (FaissIvfIndex stores all vectors in one array).
 */
object FaissImport {

    /** [want] = caller-requested count cap; [limit] = effective cap ([memCapped] = true when lowered by memory / array-length limits) */
    class Info(val d: Int, val nlist: Int, val ntotal: Long, val kept: Int, val lists: Int = nlist,
               val want: Int = kept, val limit: Int = want, val memCapped: Boolean = false)

    /** Max number of d-dim vectors keepable under the memory cap (kept x d x 4 <= maxBytes, and kept x d within the array-length limit) */
    fun maxKeep(d: Int, maxBytes: Long): Int {
        require(d > 0)
        val byArr = (Int.MAX_VALUE - 64L) / d
        val byMem = if (maxBytes == Long.MAX_VALUE) Long.MAX_VALUE else maxBytes / (d * 4L)
        return minOf(byArr, byMem).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
    }

    private class Rd(i: InputStream) {
        val s = BufferedInputStream(i, 1 shl 20)
        private val b8 = ByteArray(8)
        fun bytes(n: Int): ByteArray { val a = ByteArray(n); var o = 0; while (o < n) { val r = s.read(a, o, n - o); if (r < 0) throw IllegalArgumentException("Incomplete index file"); o += r }; return a }
        fun skip(n0: Long) { var n = n0; while (n > 0) { val r = s.skip(n); if (r <= 0) { bytes(1); n-- } else n -= r } }
        fun u8() = bytes(1)[0].toInt() and 0xff
        fun i32() = ByteBuffer.wrap(bytes(4)).order(ByteOrder.LITTLE_ENDIAN).int
        fun i64() = ByteBuffer.wrap(bytes(8)).order(ByteOrder.LITTLE_ENDIAN).long
        fun f32() = ByteBuffer.wrap(bytes(4)).order(ByteOrder.LITTLE_ENDIAN).float
        fun fourcc() = String(bytes(4), Charsets.US_ASCII)
    }

    /** IEEE 754 half precision -> float */
    internal fun half(h: Int): Float {
        val sgn = (h ushr 15) and 1; val e = (h ushr 10) and 0x1f; val m = h and 0x3ff
        val v = when (e) { 0 -> m / 1024f * Math.pow(2.0, -14.0).toFloat(); 31 -> if (m == 0) Float.POSITIVE_INFINITY else Float.NaN; else -> (1 + m / 1024f) * Math.pow(2.0, (e - 15).toDouble()).toFloat() }
        return if (sgn == 1) -v else v
    }

    private class Hdr(val d: Int, val ntotal: Long, val metric: Int)
    private fun header(r: Rd): Hdr {
        val d = r.i32(); val nt = r.i64(); r.i64(); r.i64(); r.u8()
        val metric = r.i32(); if (metric > 1) r.f32()
        return Hdr(d, nt, metric)
    }

    fun convert(input: InputStream, out: File, cap: Int = 10000, maxLists: Int = 128, maxBytes: Long = Long.MAX_VALUE): Info {
        val r = Rd(input)
        val h = r.fourcc()
        if (h == "IvSQ") throw IllegalArgumentException("This index is in the old IVF-SQ format (IvSQ), not supported yet; you can skip importing the index")
        if (h != "IwFl" && h != "IvFl" && h != "IwSq") throw IllegalArgumentException("Unsupported index type $h (only RVC's IVF-Flat / IVF-SQ are supported); you can skip importing the index")
        val hd = header(r)
        if (hd.metric != 1) throw IllegalArgumentException("Only L2-distance indexes are supported")
        val d = hd.d
        val nlist = r.i64().toInt(); r.i64()   // nlist, nprobe
        // Quantizer: IndexFlatL2
        val qh = r.fourcc()
        if (qh != "IxF2" && qh != "IxFl") throw IllegalArgumentException("Unsupported quantizer $qh")
        val qhd = header(r)
        val qn = r.i64()   // number of vector elements (float)
        if (qn != nlist.toLong() * d || qhd.d != d) throw IllegalArgumentException("Centroid size mismatch")
        if (nlist <= 0 || d <= 0 || qn * 4 > Int.MAX_VALUE - 64L) throw IllegalArgumentException("Centroids too large (nlist=$nlist, d=$d); you can skip importing the index")
        val cent = r.bytes((qn * 4).toInt())
        // direct map
        if (h == "IwFl" || h == "IwSq") { val dm = r.u8(); r.skip(r.i64() * 8); if (dm == 2) r.skip(r.i64() * 16) }
        else { r.u8(); r.skip(r.i64() * 8) }
        // round7 N10: IVF-SQ (IwSq) = scalar-quantizer codebook + by_residual; dequantize to float while reading, then follow the same slimming pipeline
        val sq = if (h == "IwSq") Sq.read(r, d) else null
        // IwSq: after ScalarQuantizer comes code_size (size_t), then by_residual (faiss write_index order)
        if (sq != null && r.i64().toInt() != sq.codeSize) throw IllegalArgumentException("IVF-SQ encoding length mismatch; you can skip importing the index")
        val byResidual = sq != null && r.u8() != 0
        // Inverted lists
        val il = r.fourcc()
        if (il != "ilar") throw IllegalArgumentException("Unsupported inverted list $il")
        if (r.i64().toInt() != nlist) throw IllegalArgumentException("Inverted list count mismatch")
        val codeSize = r.i64().toInt()
        if (sq == null && codeSize != d * 4) throw IllegalArgumentException("Not Flat encoding (code_size=$codeSize)")
        if (sq != null && codeSize != sq.codeSize) throw IllegalArgumentException("IVF-SQ encoding length mismatch (code_size=$codeSize, expected ${sq.codeSize}); you can skip importing the index")
        val sizes = LongArray(nlist)
        when (val kind = r.fourcc()) {
            "full" -> { val n = r.i64().toInt(); for (i in 0 until n) sizes[i] = r.i64() }
            "sprs" -> { val n = r.i64().toInt(); var i = 0; while (i < n) { sizes[r.i64().toInt()] = r.i64(); i += 2 } }
            else -> throw IllegalArgumentException("Unsupported inverted list format $kind")
        }
        if (sizes.any { it < 0 || it > Int.MAX_VALUE }) throw IllegalArgumentException("Abnormal inverted list size; you can skip importing the index")
        val ntotal = sizes.sum()
        // Effective cap = min(requested cap, count allowed by memory / array length)
        val room = maxKeep(d, maxBytes)
        val limit = minOf(maxOf(cap, 1), room)
        val memCapped = room < cap && ntotal > room
        var ratio = if (ntotal > limit) limit.toDouble() / ntotal else 1.0
        fun keepOf(rt: Double) = IntArray(nlist) { if (sizes[it] == 0L) 0 else maxOf(1L, Math.round(sizes[it] * rt)).coerceAtMost(sizes[it]).toInt() }
        var keep = keepOf(ratio)
        // Each non-empty list keeps at least 1 entry + rounding, so the total may slightly exceed the cap (consistent with the old cap-sampling behavior, slight overshoot allowed);
        // only shrink proportionally further (a few rounds at most) when exceeding the memory/array room, guaranteeing the hard cap is never breached
        repeat(8) { val tot = keep.sumOf { it.toLong() }; if (tot <= room) return@repeat; ratio *= room.toDouble() / tot * 0.999; keep = keepOf(ratio) }
        if (keep.sumOf { it.toLong() } > room) throw IllegalArgumentException("Too many inverted lists in the index to fit in this device's memory; you can skip importing the index")
        // Read the kept vectors (kept x d; ~30 MB per 10k entries for v2)
        val lists = Array(nlist) { li ->
            val n = sizes[li].toInt(); val k = keep[li]
            val v = FloatArray(k * d); var next = 0
            for (i in 0 until n) {
                val want = next < k && i == (next.toLong() * n / k).toInt()
                if (want) {
                    if (sq == null) ByteBuffer.wrap(r.bytes(codeSize)).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(v, next * d, d)
                    else {
                        sq.decode(r.bytes(codeSize), v, next * d)
                        if (byResidual) { val cb = ByteBuffer.wrap(cent).order(ByteOrder.LITTLE_ENDIAN); for (j in 0 until d) v[next * d + j] += cb.getFloat((li * d + j) * 4) }
                    }
                    next++
                } else r.skip(codeSize.toLong())
            }
            r.skip(n * 8L)   // ids
            v
        }
        val c0 = FloatArray(nlist * d).also { ByteBuffer.wrap(cent).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(it) }
        // With too many centroids (1000~3000 is common for RVC), finding the nearest centroid each frame scans thousands of vectors -- too slow on a phone:
        // regroup centroids into maxLists groups and merge their inverted lists; new centroid = mean of the group's vectors (nprobe=1 search)
        val (groups, ng) = if (nlist > maxLists) regroup(c0, keep, nlist, d, maxLists) else IntArray(nlist) { it } to nlist
        val members = Array(ng) { g -> (0 until nlist).filter { groups[it] == g && keep[it] > 0 } }.filter { it.isNotEmpty() }
        val nl = members.size
        val kept = keep.sum()
        val starts = IntArray(nl + 1).also { for (g in 0 until nl) it[g + 1] = it[g] + members[g].sumOf { li -> keep[li] } }
        val newCent = FloatArray(nl * d)
        for (g in 0 until nl) {
            if (ng == nlist) { System.arraycopy(c0, members[g][0] * d, newCent, g * d, d); continue }
            val cnt = starts[g + 1] - starts[g]
            for (li in members[g]) { val v = lists[li]; for (i in v.indices) newCent[g * d + i % d] += v[i] }
            for (j in 0 until d) newCent[g * d + j] /= cnt
        }
        DataOutputStream(out.outputStream().buffered(1 shl 20)).use { o ->
            val bb = ByteBuffer.allocate(8 + 12 + (nl + 1) * 4).order(ByteOrder.LITTLE_ENDIAN)
            bb.put("ATRIIDX1".toByteArray(Charsets.US_ASCII)); bb.putInt(nl); bb.putInt(d); bb.putInt(kept)
            starts.forEach { bb.putInt(it) }
            o.write(bb.array())
            // Chunked writes (<= 1 MB each); for large counts, no longer allocate a.size*4 for the whole array (also avoids Int overflow)
            val x = ByteBuffer.allocate(1 shl 20).order(ByteOrder.LITTLE_ENDIAN)
            fun wf(a: FloatArray) { var p = 0; while (p < a.size) { val n = minOf(a.size - p, x.capacity() / 4); x.clear(); x.asFloatBuffer().put(a, p, n); o.write(x.array(), 0, n * 4); p += n } }
            var i0 = 0
            wf(newCent)
            while (i0 < kept) { val n = minOf(kept - i0, x.capacity() / 4); x.clear(); for (i in 0 until n) x.putInt(i0 + i); o.write(x.array(), 0, n * 4); i0 += n }
            for (g in 0 until nl) for (li in members[g]) wf(lists[li])
        }
        return Info(d, nlist, ntotal, kept, nl, want = cap, limit = limit, memCapped = memCapped)
    }

    /** faiss ScalarQuantizer (qtype: 0=8bit 1=4bit 2=8bit_uniform 3=4bit_uniform 4=fp16 5=8bit_direct 7=bf16; 6bit etc. unsupported) */
    private class Sq(val qtype: Int, val d: Int, val codeSize: Int, val trained: FloatArray) {
        fun decode(c: ByteArray, v: FloatArray, off: Int) {
            for (i in 0 until d) {
                v[off + i] = when (qtype) {
                    0, 2 -> { val x = (c[i].toInt() and 0xff); lin(i, (x + 0.5f) / 255f) }
                    1, 3 -> { val x = (c[i / 2].toInt() and 0xff) shr ((i and 1) * 4) and 0xf; lin(i, (x + 0.5f) / 15f) }
                    4 -> FaissImport.half(((c[2 * i].toInt() and 0xff) or ((c[2 * i + 1].toInt() and 0xff) shl 8)))
                    5 -> (c[i].toInt() and 0xff).toFloat()
                    7 -> java.lang.Float.intBitsToFloat(((c[2 * i].toInt() and 0xff) or ((c[2 * i + 1].toInt() and 0xff) shl 8)) shl 16)
                    else -> 0f
                }
            }
        }
        /** Non-uniform: trained = vmin[d] + vdiff[d]; uniform: trained = [vmin, vdiff] */
        private fun lin(i: Int, t: Float): Float =
            if (qtype == 0 || qtype == 1) trained[i] + t * trained[d + i] else trained[0] + t * trained[1]
        companion object {
            private val NAMES = mapOf(6 to "6bit", 8 to "8bit_direct_signed")
            fun read(r: Rd, d: Int): Sq {
                val qtype = r.i32(); r.i32(); r.f32()   // qtype, rangestat, rangestat_arg
                val sd = r.i64().toInt(); val cs = r.i64().toInt()
                val n = r.i64()
                if (n < 0 || n > 1_000_000) throw IllegalArgumentException("Abnormal IVF-SQ codebook size ($n); you can skip importing the index")
                val tr = FloatArray(n.toInt()) { r.f32() }
                if (sd != d) throw IllegalArgumentException("IVF-SQ dimension mismatch ($sd ≠ $d)")
                val need = when (qtype) { 0, 1 -> 2 * d; 2, 3 -> 2; 4, 5, 7 -> 0; else -> -1 }
                if (need < 0) throw IllegalArgumentException("This index is in IVF-SQ (${NAMES[qtype] ?: "qtype=$qtype"}) format, not supported yet; you can skip importing the index")
                if (tr.size < need) throw IllegalArgumentException("Incomplete IVF-SQ codebook (${tr.size} < $need)")
                val expect = when (qtype) { 1, 3 -> (d + 1) / 2; 4, 7 -> 2 * d; else -> d }
                if (cs != expect) throw IllegalArgumentException("IVF-SQ encoding length mismatch ($cs ≠ $expect)")
                return Sq(qtype, d, cs, tr)
            }
        }
    }

    /** Weighted k-means (weight = kept-vector count of the list); returns the group each original centroid belongs to */
    private fun regroup(c: FloatArray, w: IntArray, n: Int, d: Int, k: Int, iters: Int = 10): Pair<IntArray, Int> {
        val cen = FloatArray(k * d)
        for (g in 0 until k) System.arraycopy(c, (g.toLong() * n / k).toInt() * d, cen, g * d, d)
        val asg = IntArray(n)
        repeat(iters) {
            for (i in 0 until n) {
                var best = 0; var bd = Float.MAX_VALUE
                for (g in 0 until k) { var s = 0f; for (j in 0 until d) { val t = c[i * d + j] - cen[g * d + j]; s += t * t }; if (s < bd) { bd = s; best = g } }
                asg[i] = best
            }
            val sum = DoubleArray(k * d); val cnt = DoubleArray(k)
            for (i in 0 until n) { val ww = maxOf(w[i], 1).toDouble(); val g = asg[i]; cnt[g] += ww; for (j in 0 until d) sum[g * d + j] += c[i * d + j] * ww }
            for (g in 0 until k) if (cnt[g] > 0) for (j in 0 until d) cen[g * d + j] = (sum[g * d + j] / cnt[g]).toFloat()
        }
        return asg to k
    }
}
