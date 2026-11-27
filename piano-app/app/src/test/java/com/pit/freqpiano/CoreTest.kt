package com.pit.freqpiano

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin

class CoreTest {
    private fun ev(s: String, n: Double = 0.0, f0: Double = 100.0) =
        Expr.parse(s).eval(mapOf("n" to n, "f0" to f0, "N" to 49.0, "k" to n % 12, "o" to kotlin.math.floor(n / 12)))

    @Test fun arithmetic() {
        assertEquals(7.0, ev("1 + 2 * 3"), 1e-9)
        assertEquals(9.0, ev("(1 + 2) * 3"), 1e-9)
        assertEquals(512.0, ev("2^3^2"), 1e-9)       // правоассоциативно
        assertEquals(-4.0, ev("-2^2"), 1e-9)
        assertEquals(1.0, ev("7 % 3"), 1e-9)
        assertEquals(6.0, ev("2(1+2)"), 1e-9)
        assertEquals(2 * PI, ev("2pi"), 1e-9)
        assertEquals(2000.0, ev("2e3"), 1e-9)
    }

    @Test fun variablesAndFunctions() {
        assertEquals(200.0, ev("f0 * 2^(n/12)", n = 12.0), 1e-9)
        assertEquals(100 * 2.0.pow(7 / 12.0), ev("f0*2^(n/12)", n = 7.0), 1e-9)
        assertEquals(5 / 4.0, ev("pick(k, 1, 9/8, 5/4)", n = 2.0), 1e-9)
        assertEquals(3.0, ev("max(1, 3, 2)"), 1e-9)
        assertEquals(10.0, ev("if(n - 1, 5, 10)", n = 0.0), 1e-9)
        assertEquals(1.0, ev("log2(f0/50)"), 1e-9)
    }

    @Test(expected = ExprException::class) fun badSyntax() { Expr.parse("2 * (n + 1") }
    @Test(expected = ExprException::class) fun unknownVar() { ev("x + 1") }
    @Test(expected = ExprException::class) fun unknownFunc() { ev("foo(1)") }

    @Test fun nearestNote() {
        assertEquals("A4", Notes.name(440.0))
        assertEquals("C4", Notes.name(261.63))
        assertEquals("A4 +10¢", Notes.nameWithCents(440 * 2.0.pow(10 / 1200.0)))
        assertTrue(Notes.isBlack(1) && !Notes.isBlack(4) && Notes.isBlack(13))
    }

    private fun tone(f: Double, sr: Int, sec: Double, harmonics: Boolean = true): FloatArray {
        val n = (sr * sec).toInt()
        return FloatArray(n) { i ->
            val t = i.toDouble() / sr
            var s = sin(2 * PI * f * t)
            if (harmonics) s += 0.5 * sin(4 * PI * f * t) + 0.3 * sin(6 * PI * f * t)
            (0.3 * s).toFloat()
        }
    }

    @Test fun pitchDetection() {
        for (f in listOf(82.4, 196.0, 261.63, 440.0, 987.8)) {
            val r = PitchDetector.detect(tone(f, 44100, 1.5), 44100)
            assertNotNull("not detected $f", r)
            val cents = 1200 * kotlin.math.log2(r!!.freq / f)
            assertTrue("$f -> ${r.freq} ($cents cents)", abs(cents) < 5)
        }
    }

    @Test fun silenceNotDetected() {
        assertNull(PitchDetector.detect(FloatArray(44100), 44100))
    }

    @Test fun sampleExtraction() {
        val x = FloatArray(10000) + tone(220.0, 44100, 0.5) + FloatArray(10000)
        val s = PitchDetector.extractSample(x, 44100, 10000)
        assertTrue(s.size in 20000..24000)
        assertTrue(s.maxOf { abs(it) } <= 0.91f)
    }
}
