package com.pit.freqpiano

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

enum class Waveform(val title: String) {
    PIANO("Пианино"),
    GUITAR("Гитара"),
    SAX("Саксофон"),
    FLUTE("Флейта"),
    VIOLIN("Скрипка"),
    BELL("Колокольчик"),
    DRUMS("Барабаны"),
    ORGAN("Орган"),
    SINE("Синус"),
    SQUARE("Квадрат"),
    SAW("Пила"),
    SAMPLE("Запись с микрофона"),
}

/**
 * Полифонический синтезатор без привязки к Android — используется и для игры
 * в реальном времени (AudioEngine), и для сохранения мелодии в файл (Exporter).
 * Все методы, кроме render, вызываются под внешней синхронизацией.
 */
class Synth(val sampleRate: Int) {
    var waveform: Waveform = Waveform.PIANO

    private var sample: FloatArray? = null
    private var sampleRateIn = 44100
    private var sampleBaseFreq = 440.0

    private val voices = Array(MAX_VOICES) { Voice(sampleRate) }
    private var counter = 0L

    fun setSample(data: FloatArray?, rate: Int, baseFreq: Double) {
        sample = data
        sampleRateIn = rate
        sampleBaseFreq = if (baseFreq > 0) baseFreq else 440.0
    }

    fun hasSample() = sample != null

    fun noteOn(tag: Int, freq: Double, wave: Waveform = waveform) {
        if (freq <= 0 || freq.isNaN()) return
        voices.forEach { if (it.active && it.tag == tag && !it.released) it.released = true }
        var v = voices.firstOrNull { !it.active }
        if (v == null) v = voices.minByOrNull { if (it.released) it.age - Long.MAX_VALUE / 2 else it.age }!!
        v.start(tag, freq, wave, ++counter, sample, sampleRateIn, sampleBaseFreq)
    }

    fun noteOff(tag: Int) {
        voices.forEach { if (it.active && it.tag == tag) it.released = true }
    }

    fun allOff() = voices.forEach { if (it.active) it.released = true }

    fun silence() = voices.forEach { it.active = false }

    fun anyActive() = voices.any { it.active }

    /** Смешивает все голоса в out (out заранее обнулён), с мягким ограничением. */
    fun render(out: FloatArray, frames: Int) {
        for (v in voices) if (v.active) v.render(out, frames)
        for (i in 0 until frames) {
            // почти линейно на обычной громкости, мягко ограничивает только громкие аккорды
            val x = out[i].coerceIn(-3f, 3f)
            out[i] = x * (27f + x * x) / (27f + 9f * x * x)
        }
    }

    private class Voice(val sr: Int) {
        var active = false
        var released = false
        var tag = 0
        var age = 0L
        var wave = Waveform.SINE

        var freq = 440.0
        var phase = 0.0
        var phaseInc = 0.0
        var phase2 = 0.0
        var phase2Inc = 0.0

        var env = 0f
        var attackStep = 0f
        var decayMul = 1f
        var releaseMul = 0.999f
        var bright = 1f
        var brightMul = 1f
        var amp = 0.35f
        var t = 0            // отсчётов с начала ноты

        // вибрато
        var vibInc = 0.0
        var vibPhase = 0.0
        var vibDepth = 0.0
        var vibDelay = 0

        // фильтр и шум
        var lp = 0f
        var lpK = 1f
        var noise = 0x2545F491
        var noiseAmp = 0f
        var noiseMul = 1f

        // гитара (алгоритм Карплуса — Стронга)
        var ks: FloatArray? = null
        var ksW = 0
        var ksDelay = 0.0
        var ksGain = 0.996f
        var ksLp = 0f

        // барабаны
        var pitchEnv = 0f
        var pitchMul = 1f
        var toneMix = 1f

        // запись с микрофона
        var data: FloatArray? = null
        var pos = 0.0
        var step = 1.0

        private fun mul(seconds: Double): Float = exp(-1.0 / (seconds * sr)).toFloat()

        private fun white(): Float {
            var x = noise
            x = x xor (x shl 13); x = x xor (x ushr 17); x = x xor (x shl 5)
            noise = x
            return (x.toFloat() / Int.MAX_VALUE.toFloat())
        }

        fun start(tag: Int, f: Double, w: Waveform, age: Long, smp: FloatArray?, smpRate: Int, smpFreq: Double) {
            this.tag = tag; this.age = age
            active = true; released = false
            wave = if (w == Waveform.SAMPLE && smp == null) Waveform.PIANO else w
            freq = f
            phase = 0.0; phaseInc = f / sr
            phase2 = 0.0; phase2Inc = 0.0
            env = 0f
            attackStep = 1f / (0.004f * sr)
            releaseMul = mul(0.08)
            decayMul = 1f
            bright = 1f; brightMul = 1f
            amp = 0.35f
            t = 0
            vibInc = 0.0; vibPhase = 0.0; vibDepth = 0.0; vibDelay = 0
            lp = 0f; lpK = 1f
            noiseAmp = 0f; noiseMul = 1f
            ks = null; data = null
            if (f >= sr / 2.0) { active = false; return } // выше Найквиста — не слышно

            when (wave) {
                Waveform.PIANO -> {
                    val tau = (3.0 * sqrt(220.0 / f)).coerceIn(0.4, 6.0)
                    decayMul = mul(tau); brightMul = mul(tau / 4)
                    releaseMul = mul(0.12)
                    attackStep = 1f / (0.002f * sr)
                    amp = 0.45f
                }
                Waveform.GUITAR -> {
                    val period = sr / f
                    val len = ceil(period).toInt() + 3
                    val buf = FloatArray(len)
                    // «щипок»: шум, слегка сглаженный
                    var prev = 0f
                    for (i in buf.indices) { val n = white(); prev = prev * 0.5f + n * 0.5f; buf[i] = prev }
                    ks = buf; ksW = 0
                    ksDelay = period - 0.5
                    val tau = (4.0 * sqrt(110.0 / f)).coerceIn(0.5, 8.0)
                    ksGain = exp(-period / (tau * sr)).toFloat().coerceAtMost(0.9995f)
                    ksLp = 0f
                    attackStep = 0f; env = 1f
                    decayMul = mul(tau * 1.5) // страховка: голос когда-нибудь освободится
                    releaseMul = mul(0.15)
                    amp = 0.7f
                }
                Waveform.SAX -> {
                    attackStep = 1f / (0.03f * sr)
                    releaseMul = mul(0.09)
                    vibInc = 5.2 / sr; vibDepth = 0.005; vibDelay = (0.3 * sr).toInt()
                    noiseAmp = 0.03f
                    amp = 0.3f
                }
                Waveform.FLUTE -> {
                    attackStep = 1f / (0.07f * sr)
                    releaseMul = mul(0.1)
                    vibInc = 4.8 / sr; vibDepth = 0.004; vibDelay = (0.25 * sr).toInt()
                    noiseAmp = 0.12f; noiseMul = mul(0.15)
                    lpK = 0.25f
                    amp = 0.4f
                }
                Waveform.VIOLIN -> {
                    attackStep = 1f / (0.09f * sr)
                    releaseMul = mul(0.25)
                    vibInc = 6.0 / sr; vibDepth = 0.006; vibDelay = (0.15 * sr).toInt()
                    lpK = (2 * PI * (f * 6).coerceAtMost(9000.0) / sr).toFloat().coerceIn(0.01f, 1f)
                    amp = 0.35f
                }
                Waveform.BELL -> {
                    phase2Inc = f * 3.5 / sr
                    attackStep = 1f / (0.001f * sr)
                    decayMul = mul((2.5 * sqrt(440.0 / f)).coerceIn(0.4, 5.0))
                    brightMul = mul(0.35)
                    releaseMul = mul(0.8)
                    amp = 0.35f
                }
                Waveform.DRUMS -> {
                    attackStep = 0f; env = 1f
                    decayMul = mul((0.25 * (150.0 / f).pow(0.4)).coerceIn(0.05, 0.6))
                    pitchEnv = 2f; pitchMul = mul(0.025)
                    noiseAmp = 1f; noiseMul = mul((0.06 * (f / 300.0).pow(0.3)).coerceIn(0.02, 0.15))
                    toneMix = (1.0 - (f - 120.0) / 700.0).coerceIn(0.1, 0.9).toFloat()
                    amp = 0.8f
                }
                Waveform.SAMPLE -> {
                    data = smp; pos = 0.0
                    step = (f / smpFreq) * (smpRate.toDouble() / sr)
                    releaseMul = mul(0.1)
                    amp = 0.6f
                }
                Waveform.SQUARE, Waveform.SAW -> amp = 0.22f
                else -> {}
            }
        }

        fun render(out: FloatArray, frames: Int) {
            for (i in 0 until frames) {
                // огибающая
                if (released && wave != Waveform.DRUMS) {
                    env *= releaseMul
                    if (env < 1e-4f) { active = false; return }
                } else if (attackStep > 0f) {
                    env += attackStep
                    if (env >= 1f) { env = 1f; attackStep = 0f }
                } else {
                    env *= decayMul
                    if (env < 1e-4f) { active = false; return }
                }

                // вибрато
                var inc = phaseInc
                if (vibDepth > 0 && t > vibDelay) {
                    vibPhase += vibInc
                    if (vibPhase >= 1.0) vibPhase -= 1.0
                    val ramp = ((t - vibDelay) / (0.4 * sr)).coerceAtMost(1.0)
                    inc *= 1.0 + vibDepth * ramp * lookup(SINE, vibPhase)
                }
                t++

                val s: Float = when (wave) {
                    Waveform.SAMPLE -> {
                        val d = data!!
                        val ip = pos.toInt()
                        if (ip >= d.size - 1) { active = false; return }
                        val fr = (pos - ip).toFloat()
                        pos += step
                        d[ip] + (d[ip + 1] - d[ip]) * fr
                    }
                    Waveform.GUITAR -> {
                        val buf = ks!!
                        val n = buf.size
                        var rp = ksW - ksDelay
                        while (rp < 0) rp += n
                        val i0 = floor(rp).toInt() % n
                        val i1 = (i0 + 1) % n
                        val fr = (rp - floor(rp)).toFloat()
                        val a = buf[i0] + (buf[i1] - buf[i0]) * fr
                        val y = ksGain * 0.5f * (a + ksLp)
                        ksLp = a
                        buf[ksW] = y
                        ksW = (ksW + 1) % n
                        y
                    }
                    Waveform.DRUMS -> {
                        pitchEnv *= pitchMul
                        phase += phaseInc * (1.0 + pitchEnv)
                        if (phase >= 1.0) phase -= floor(phase)
                        noiseAmp *= noiseMul
                        val tone = lookup(SINE, phase)
                        tone * toneMix + white() * noiseAmp * (1f - toneMix)
                    }
                    Waveform.BELL -> {
                        bright *= brightMul
                        phase2 += phase2Inc
                        if (phase2 >= 1.0) phase2 -= 1.0
                        val index = 0.15 + 0.6 * bright
                        var p = phase + index * lookup(SINE, phase2)
                        p -= floor(p)
                        phase += inc
                        if (phase >= 1.0) phase -= 1.0
                        lookup(SINE, p)
                    }
                    else -> {
                        val v = when (wave) {
                            Waveform.PIANO -> {
                                bright *= brightMul
                                val m = lookup(PIANO_MELLOW, phase)
                                val b = lookup(PIANO_BRIGHT, phase)
                                m + (b - m) * bright
                            }
                            Waveform.SAX -> {
                                // чем громче, тем ярче
                                val m = lookup(SAX_SOFT, phase)
                                val b = lookup(SAX, phase)
                                m + (b - m) * env + white() * noiseAmp
                            }
                            Waveform.FLUTE -> {
                                noiseAmp = noiseAmp * noiseMul + 0.008f * (1f - noiseMul)
                                lp += lpK * (white() - lp)
                                lookup(FLUTE, phase) + lp * noiseAmp * 1.5f
                            }
                            Waveform.VIOLIN -> {
                                lp += lpK * (lookup(SAW, phase) - lp)
                                lp * 1.4f
                            }
                            Waveform.ORGAN -> lookup(ORGAN, phase)
                            Waveform.SQUARE -> lookup(SQUARE, phase)
                            Waveform.SAW -> lookup(SAW, phase)
                            else -> lookup(SINE, phase)
                        }
                        phase += inc
                        if (phase >= 1.0) phase -= 1.0
                        v
                    }
                }
                out[i] += s * env * amp
            }
        }
    }

    companion object {
        private const val MAX_VOICES = 16
        private const val TABLE = 4096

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
        private val SAX = table(1 to 1.0, 2 to 0.9, 3 to 0.75, 4 to 0.6, 5 to 0.5, 6 to 0.38, 7 to 0.3, 8 to 0.22, 9 to 0.15, 10 to 0.1, 11 to 0.07, 12 to 0.05)
        private val SAX_SOFT = table(1 to 1.0, 2 to 0.6, 3 to 0.3, 4 to 0.15, 5 to 0.07)
        private val FLUTE = table(1 to 1.0, 2 to 0.18, 3 to 0.07, 4 to 0.02)

        private fun lookup(t: FloatArray, phase: Double): Float {
            val p = phase * TABLE
            val i = p.toInt().coerceIn(0, TABLE - 1)
            val f = (p - i).toFloat()
            return t[i] + (t[i + 1] - t[i]) * f
        }
    }
}
