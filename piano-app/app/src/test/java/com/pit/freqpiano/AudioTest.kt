package com.pit.freqpiano

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.log2

class AudioTest {
    private fun renderOne(w: Waveform, f: Double, ms: Double = 1200.0) =
        Exporter.render(listOf(RenderNote(f, ms, 40.0)), w)

    @Test fun everyInstrumentSoundsAndIsFinite() {
        for (w in Waveform.values()) {
            if (w == Waveform.SAMPLE) continue
            for (f in listOf(65.0, 261.63, 1046.5)) {
                val x = renderOne(w, f)
                assertTrue("$w $f NaN", x.none { it.isNaN() || it.isInfinite() })
                val peak = x.maxOf { abs(it) }
                assertTrue("$w $f silent ($peak)", peak > 0.05f)
                assertTrue("$w $f clipping ($peak)", peak < 1f)
            }
        }
    }

    @Test fun tonalInstrumentsHitTheFrequency() {
        val tonal = Waveform.values().filter { it != Waveform.SAMPLE && it != Waveform.DRUMS && it != Waveform.BELL }
        for (w in tonal) {
            for (f in listOf(110.0, 261.63, 440.0, 880.0)) {
                val x = renderOne(w, f, 1500.0)
                // берём начало ноты, до вибрато
                val seg = x.copyOfRange(Exporter.SAMPLE_RATE / 10, Exporter.SAMPLE_RATE * 3 / 10 + 4000)
                val r = PitchDetector.detect(seg, Exporter.SAMPLE_RATE)
                assertTrue("$w $f not detected", r != null)
                val cents = 1200 * log2(r!!.freq / f)
                assertTrue("$w $f -> ${r.freq} ($cents¢)", abs(cents) < 15)
            }
        }
    }

    @Test fun speedChangesLength() {
        val slow = Exporter.render(List(4) { RenderNote(440.0, 400.0, 40.0) }, Waveform.SINE)
        val fast = Exporter.render(List(4) { RenderNote(440.0, 200.0, 20.0) }, Waveform.SINE)
        assertTrue("${slow.size} vs ${fast.size}", slow.size - fast.size in 30000..40000)
    }

    @Test fun exportFiles() {
        val melody = listOf(261.63, 293.66, 329.63, 349.23, 392.0).map { RenderNote(it, 350.0, 40.0) }
        val x = Exporter.render(melody, Waveform.GUITAR)
        val dir = File("build/export-test").apply { mkdirs() }
        File(dir, "test.mp3").outputStream().use { Exporter.writeMp3(x, it) }
        File(dir, "test.wav").outputStream().use { Exporter.writeWav(x, it) }
        File(dir, "a440.mp3").outputStream().use { Exporter.writeMp3(renderOne(Waveform.FLUTE, 440.0, 2000.0), it) }
        val mp3 = File(dir, "test.mp3").readBytes()
        assertTrue(mp3.size > 10000)
        // первый кадр MPEG: синхрослово 0xFFE
        val i = (0 until mp3.size - 1).first { (mp3[it].toInt() and 0xFF) == 0xFF && (mp3[it + 1].toInt() and 0xE0) == 0xE0 }
        assertTrue(i < 1000)
    }
}
