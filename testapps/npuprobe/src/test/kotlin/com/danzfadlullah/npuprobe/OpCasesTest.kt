package com.danzfadlullah.npuprobe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpCasesTest {
    @Test
    fun casesAreWellFormed() {
        val cases = OpCases.all()
        assertEquals(11, cases.size)
        assertEquals(cases.map { it.name }.toSet().size, cases.size)
        for (c in cases) {
            assertEquals("jumlah input vs shape ${c.name}", c.inputs.size, c.shapes.size)
            c.inputs.forEachIndexed { i, arr ->
                val need = c.shapes[i].fold(1) { a, b -> a * b }
                assertEquals("ukuran input ${c.name}[$i]", need, arr.size)
            }
            val refOut = c.ref(c.inputs)
            assertTrue("referensi ${c.name} kosong", refOut.isNotEmpty())
            assertTrue("referensi ${c.name} ada NaN", ProbeMath.nanCount(refOut) == 0)
        }
    }

    @Test
    fun padSliceConcatIsIdentity() {
        val c = OpCases.all().first { it.name == "pad_slice_concat" }
        val ref = c.ref(c.inputs)
        assertTrue(ref.contentEquals(c.inputs[0]))
    }

    @Test
    fun layerNormReferenceHasZeroMeanRow() {
        val c = OpCases.all().first { it.name == "layernorm" }
        val out = c.ref(c.inputs)
        for (r in 0 until 8) {
            var m = 0.0
            for (col in 0 until 64) m += out[r * 64 + col] / 64.0
            // gamma bervariasi kecil (1..1.06) dan beta naik 0.001*col, jadi rata-rata baris kecil
            assertTrue("baris $r rata-rata $m", kotlin.math.abs(m) < 0.2)
        }
    }
}