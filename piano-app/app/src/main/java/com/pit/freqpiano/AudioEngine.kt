package com.pit.freqpiano

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Process
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

enum class Waveform(val title: String) {
    PIANO("Пианино"),
    SINE("Синус"),
    ORGAN("Орган"),
    SQUARE("Квадрат"),
    SAW("Пила"),
    SAMPLE("Запись с микрофона"),
}

/**
 * Полифонический синтезатор: любые частоты (не только ноты), низкая задержка.
 * Звук генерируется в отдельном потоке и пишется в AudioTrack (float PCM).
 */
class AudioEngine {
    val sampleRate: Int = AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC).takeIf { it > 0 } ?: 48000

    @Volatile var waveform: Waveform = Waveform.PIANO

    @Volatile private var sample: FloatArray? = null
    @Volatile private var sampleRateIn = 44100
    @Volatile private var sampleBaseFreq = 440.0

    private val voices = Array(MAX_VOICES) { Voice() }
    private val lock = Any()
    private var counter = 0L

    @Volatile private var running = false
    private var thread: Thread? = null
    private var track: AudioTrack? = null

    fun setSample(data: FloatArray?, rate: Int, baseFreq: Double) {
        synchronized(lock) {
            sample = data
            sampleRateIn = rate
            sampleBaseFreq = if (baseFreq > 0) baseFreq else 440.0
        }
    }

    fun hasSample() = sample != null

    fun start() {
        if (running) return
        val minBuf = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(max(minBuf, FRAMES * 4 * 2))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()
        track = t
        t.play()
        running = true
        thread = Thread({ loop(t) }, "synth").also { it.start() }
    }

    fun stop() {
        running = false
        thread?.join(500)
        thread = null
        track?.run {
            runCatching { stop() }
            release()
        }
        track = null
        synchronized(lock) { voices.forEach { it.active = false } }
    }

    /** Включить звук с меткой tag (номер клавиши или служебная метка). */
    fun noteOn(tag: Int, freq: Double) {
        if (freq <= 0 || freq.isNaN()) return
        synchronized(lock) {
            // если эта метка уже звучит — отпускаем
            voices.forEach { if (it.active && it.tag == tag && !it.released) it.release(sampleRate) }
            var v = voices.firstOrNull { !it.active }
            if (v == null) v = voices.minByOrNull { if (it.released) it.age - Long.MAX_VALUE / 2 else it.age }!!
            v.startNote(tag, freq, waveform, ++counter, sampleRate, sample, sampleRateIn, sampleBaseFreq)
        }
    }

    fun noteOff(tag: Int) {
        synchronized(lock) {
            voices.forEach { if (it.active && it.tag == tag && !it.released) it.release(sampleRate) }
        }
    }

    fun allOff() {
        synchronized(lock) { voices.forEach { if (it.active) it.release(sampleRate) } }
    }

    private fun loop(t: AudioTrack) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val buf = FloatArray(FRAMES)
        while (running) {
            java.util.Arrays.fill(buf, 0f)
            synchronized(lock) {
                for (v in voices) if (v.active) v.render(buf, FRAMES)
            }
            for (i in 0 until FRAMES) {
                val x = buf[i]
                buf[i] = x / (1f + abs(x)) // мягкое ограничение без щелчков
            }
            t.write(buf, 0, FRAMES, AudioTrack.WRITE_BLOCKING)
        }
    }

    private class Voice {
        var active = false
        var released = false
        var tag = 0
        var age = 0L
        var wave = Waveform.SINE

        var phase = 0.0
        var phaseInc = 0.0

        var env = 0f
        var attackStep = 0f
        var decayMul = 1f      // затухание во время удержания (пианино)
        var releaseMul = 0.999f
        var bright = 1f        // «яркость» для пианино: верхние гармоники гаснут быстрее
        var brightMul = 1f
        var amp = 0.35f

        var data: FloatArray? = null
        var pos = 0.0
        var step = 1.0

        fun startNote(
            tag: Int, freq: Double, w: Waveform, age: Long, sr: Int,
            smp: FloatArray?, smpRate: Int, smpFreq: Double
        ) {
            this.tag = tag
            this.age = age
            this.active = true
            this.released = false
            wave = if (w == Waveform.SAMPLE && smp == null) Waveform.PIANO else w
            phase = 0.0
            phaseInc = freq / sr
            env = 0f
            attackStep = 1f / (0.004f * sr)
            releaseMul = timeToMul(0.08, sr)
            decayMul = 1f
            bright = 1f
            brightMul = 1f
            amp = 0.35f
            data = null
            if (freq >= sr / 2.0) { active = false; return } // выше Найквиста — не слышно
            when (wave) {
                Waveform.PIANO -> {
                    val tau = (3.0 * sqrt(220.0 / freq)).coerceIn(0.4, 6.0)
                    decayMul = timeToMul(tau, sr)
                    brightMul = timeToMul(tau / 4, sr)
                    releaseMul = timeToMul(0.12, sr)
                    attackStep = 1f / (0.002f * sr)
                    amp = 0.45f
                }
                Waveform.SAMPLE -> {
                    data = smp
                    pos = 0.0
                    step = (freq / smpFreq) * (smpRate.toDouble() / sr)
                    releaseMul = timeToMul(0.1, sr)
                    amp = 0.6f
                }
                Waveform.SQUARE, Waveform.SAW -> amp = 0.22f
                else -> {}
            }
        }

        fun release(sr: Int) {
            released = true
        }

        fun render(out: FloatArray, frames: Int) {
            val d = data
            for (i in 0 until frames) {
                // огибающая
                if (released) {
                    env *= releaseMul
                    if (env < 1e-4f) { active = false; return }
                } else if (env < 1f && attackStep > 0f) {
                    env += attackStep
                    if (env >= 1f) { env = 1f; attackStep = 0f }
                } else {
                    env *= decayMul
                    if (env < 1e-4f) { active = false; return }
                }

                val s: Float
                if (d != null) {
                    val ip = pos.toInt()
                    if (ip >= d.size - 1) { active = false; return }
                    val fr = (pos - ip).toFloat()
                    s = d[ip] + (d[ip + 1] - d[ip]) * fr
                    pos += step
                } else {
                    s = when (wave) {
                        Waveform.PIANO -> {
                            bright *= brightMul
                            val m = lookup(PIANO_MELLOW, phase)
                            val b = lookup(PIANO_BRIGHT, phase)
                            m + (b - m) * bright
                        }
                        Waveform.ORGAN -> lookup(ORGAN, phase)
                        Waveform.SQUARE -> lookup(SQUARE, phase)
                        Waveform.SAW -> lookup(SAW, phase)
                        else -> lookup(SINE, phase)
                    }
                    phase += phaseInc
                    if (phase >= 1.0) phase -= 1.0
                }
                out[i] += s * env * amp
            }
        }
    }

    companion object {
        private const val MAX_VOICES = 16
        private const val FRAMES = 192
        private const val TABLE = 4096

        private fun timeToMul(seconds: Double, sr: Int): Float =
            exp(-1.0 / (seconds * sr)).toFloat()

        private fun table(vararg harmonics: Pair<Int, Double>): FloatArray {
            val t = FloatArray(TABLE + 1)
            for (i in 0..TABLE) {
                val x = 2 * PI * i / TABLE
                var s = 0.0
                for ((h, a) in harmonics) s += a * sin(h * x)
                t[i] = s.toFloat()
            }
            val peak = t.maxOf { abs(it) }
            for (i in t.indices) t[i] /= peak
            return t
        }

        private val SINE = table(1 to 1.0)
        private val PIANO_BRIGHT = table(*(1..12).map { it to 1.0 / it.toDouble().pow(1.3) }.toTypedArray())
        private val PIANO_MELLOW = table(1 to 1.0, 2 to 0.35, 3 to 0.12, 4 to 0.04)
        private val ORGAN = table(1 to 1.0, 2 to 0.7, 3 to 0.45, 4 to 0.3, 6 to 0.2, 8 to 0.15)
        private val SQUARE = table(*(1..15 step 2).map { it to 1.0 / it }.toTypedArray())
        private val SAW = table(*(1..20).map { it to 1.0 / it }.toTypedArray())

        private fun lookup(t: FloatArray, phase: Double): Float {
            val p = phase * TABLE
            val i = p.toInt().coerceIn(0, TABLE - 1)
            val f = (p - i).toFloat()
            return t[i] + (t[i + 1] - t[i]) * f
        }

        @Suppress("unused")
        private fun clamp(x: Float) = min(1f, max(-1f, x))
    }
}
