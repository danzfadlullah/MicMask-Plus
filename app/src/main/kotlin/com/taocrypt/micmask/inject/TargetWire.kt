package com.taocrypt.micmask.inject

/**
 * Encoding/decoding of the target uid list in TX_LIVE_START / TX_ARM (round5; pure logic, JVM unit test TargetWireTest uses a fake Parcel).
 *
 * The 12-13 bug: the injection side's `n = readInt().coerceIn(0, 16)` read only 16 uids, so when the App sent 17 or more, the extra uids were read as
 * semis / source / external / primeMs / rvcHere and AI voice changing fell back to plain pitch shifting. Now: the injection side reads all uids according to n (keeping only the first [MAX]),
 * and the App side truncates to [MAX] before sending and warns. Both ends ship in the same APK (a mismatched build id restarts the injection process), so a new App paired with an old injection process no longer occurs.
 */
object TargetWire {
    /** Maximum target uids taken over at once (including clones checked per user; clones the injection side adds by package name do not pass through here) */
    const val MAX = 64
    /** Uid read limit of the old injection process (before round5) */
    const val OLD_MAX = 16

    /** Minimal Parcel read/write surface (Parcel adapter on device, ByteBuffer in unit tests) */
    interface Wire {
        fun writeInt(v: Int)
        fun writeFloat(v: Float)
        fun readInt(): Int
        fun readFloat(): Float
        /** Remaining readable bytes */
        fun avail(): Int
    }

    /** App side: truncate when exceeding [max], returning (sent, dropped count) */
    fun clamp(uids: IntArray, max: Int = MAX): Pair<IntArray, Int> =
        if (uids.size <= max) uids to 0 else uids.copyOf(max) to (uids.size - max)

    fun writeUids(w: Wire, uids: IntArray) { w.writeInt(uids.size); uids.forEach { w.writeInt(it) } }

    /**
     * Injection side: read all uids according to n, keeping only the first [max]; when n is unreasonable (negative / exceeding remaining bytes), read only what can be read from what remains.
     * Returns (kept uids, total received).
     */
    fun readUids(r: Wire, max: Int = MAX): Pair<IntArray, Int> {
        val n = r.readInt()
        val total = n.coerceIn(0, maxOf(0, r.avail() / 4))
        val keep = IntArray(minOf(total, max))
        for (i in 0 until total) { val u = r.readInt(); if (i < keep.size) keep[i] = u }
        return keep to n
    }

    /** Header of TX_LIVE_START (fields after the uids, before the advanced tune parameters) */
    data class LiveHead(val uids: IntArray, val semis: Float, val source: Int, val external: Boolean, val primeMs: Int, val rvcHere: Boolean, val uidsSent: Int = uids.size)

    fun writeLiveHead(w: Wire, h: LiveHead) {
        writeUids(w, h.uids)
        w.writeFloat(h.semis); w.writeInt(h.source); w.writeInt(if (h.external) 1 else 0); w.writeInt(h.primeMs); w.writeInt(if (h.rvcHere) 1 else 0)
    }

    /** Matches the original injection-side reading: external / primeMs / rvcHere are appended fields, defaulting to false / 100 / false when unreadable */
    fun readLiveHead(r: Wire, max: Int = MAX): LiveHead {
        val (uids, n) = readUids(r, max)
        val semis = r.readFloat()
        val src = r.readInt()
        val ext = r.avail() >= 4 && r.readInt() == 1
        val prime = if (r.avail() >= 4) r.readInt() else 100
        val rvc = r.avail() >= 4 && r.readInt() == 1
        return LiveHead(uids, semis, src, ext, prime, rvc, n)
    }
}
