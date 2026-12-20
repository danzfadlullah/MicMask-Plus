package com.danzfadlullah.npuprobe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportTest {
    @Test
    fun nanCount() {
        assertEquals(2, ProbeMath.nanCount(floatArrayOf(1f, Float.NaN, 2f, Float.NaN)))
        assertEquals(1, ProbeMath.infCount(floatArrayOf(Float.POSITIVE_INFINITY, 1f)))
    }

    @Test
    fun cosineMatches() {
        assertEquals(1.0, ProbeMath.cosine(floatArrayOf(1f, 2f), floatArrayOf(1f, 2f)), 1e-6)
        assertEquals(-1.0, ProbeMath.cosine(floatArrayOf(1f, 2f), floatArrayOf(-1f, -2f)), 1e-6)
        assertTrue(ProbeMath.cosine(floatArrayOf(Float.NaN), floatArrayOf(1f)).isNaN())
        assertTrue(ProbeMath.cosine(floatArrayOf(1f), floatArrayOf(1f, 2f)).isNaN())
    }

    @Test
    fun cosinePerVector() {
        val a = floatArrayOf(1f, 0f, 0f, 1f)
        val b = floatArrayOf(1f, 0f, 0f, -1f)
        assertEquals(0.0, ProbeMath.cosine(a, b, 2), 1e-6)
    }

    @Test
    fun describeReportsNanAndDiff() {
        val s = ProbeMath.describe("x", floatArrayOf(Float.NaN, 1f), floatArrayOf(1f, 1f))
        assertTrue(s.contains("NaN=1")) { s }
        assertTrue(s.contains("cosine=NaN")) { s }
    }
}