package com.pit.freqpiano

import android.content.Context
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt

object Notes {
    private val NAMES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
    private val BLACK = booleanArrayOf(false, true, false, true, false, false, true, false, true, false, true, false)

    /** Чёрная ли клавиша с индексом n (раскладка клавиатуры начинается с «до»). */
    fun isBlack(n: Int) = BLACK[((n % 12) + 12) % 12]

    /** Ближайшая нота равномерного строя (A4 = 440 Гц) и отклонение в центах. */
    fun nearest(freq: Double): Pair<String, Int> {
        if (freq <= 0 || freq.isNaN() || freq.isInfinite()) return "—" to 0
        val midi = 69 + 12 * log2(freq / 440.0)
        val r = midi.roundToInt()
        val cents = ((midi - r) * 100).roundToInt()
        val name = NAMES[((r % 12) + 12) % 12] + (floor(r / 12.0).toInt() - 1)
        return name to cents
    }

    fun name(freq: Double) = nearest(freq).first

    fun nameWithCents(freq: Double): String {
        val (n, c) = nearest(freq)
        if (n == "—") return n
        return when {
            c > 0 -> "$n +$c¢"
            c < 0 -> "$n $c¢"
            else -> n
        }
    }

    fun formatHz(f: Double): String = when {
        f.isNaN() || f.isInfinite() -> "—"
        f >= 1000 -> String.format(Locale.US, "%.0f", f)
        f >= 100 -> String.format(Locale.US, "%.1f", f)
        else -> String.format(Locale.US, "%.2f", f)
    }

    fun shortHz(f: Double): String = when {
        f.isNaN() || f.isInfinite() -> "—"
        f >= 100 -> f.roundToInt().toString()
        else -> String.format(Locale.US, "%.1f", f)
    }
}

data class Preset(val title: String, val expr: String)

val PRESETS = listOf(
    Preset("Равномерный 12-TET", "f0 * 2^(n/12)"),
    Preset("Равномерный 19-TET", "f0 * 2^(n/19)"),
    Preset("Четвертитоны 24-TET", "f0 * 2^(n/24)"),
    Preset("Чистый строй", "f0 * 2^o * pick(k, 1, 16/15, 9/8, 6/5, 5/4, 4/3, 45/32, 3/2, 8/5, 5/3, 9/5, 15/8)"),
    Preset("Пифагоров строй", "f0 * 2^o * pick(k, 1, 256/243, 9/8, 32/27, 81/64, 4/3, 729/512, 3/2, 128/81, 27/16, 16/9, 243/128)"),
    Preset("Натуральный ряд (гармоники)", "f0 * (n + 1)"),
    Preset("Линейно (+20 Гц на клавишу)", "f0 + 20*n"),
    Preset("Растянутая октава (2.02)", "f0 * 2.02^(n/12)"),
)

/** Одна нота в нотной панели. customFreq == null — частота берётся с клавиши. */
data class NoteEvent(var key: Int, var customFreq: Double?, var durationMs: Int)

/**
 * Вся настройка клавиатуры: функция, базовая частота, транспонирование,
 * привязка к записанному с микрофона тону и ручные правки отдельных клавиш.
 *
 * Итоговая частота клавиши n:
 *   base(n)  = функция(n, N, f0, k, o)
 *   scale    = anchorFreq / base(anchorKey)      (если тон записан с микрофона, иначе 1)
 *   freq(n)  = base(n) * scale * 2^(transpose/12)
 *   если у клавиши есть ручная правка — используется она.
 */
class Tuning(private val ctx: Context) {
    private val prefs = ctx.getSharedPreferences("tuning", Context.MODE_PRIVATE)

    var expression: String = prefs.getString("expr", PRESETS[0].expr)!!
    var f0: Double = prefs.getFloat("f0", DEFAULT_F0.toFloat()).toDouble()  // C3
    var keyCount: Int = prefs.getInt("keys", DEFAULT_KEYS)
    var transpose: Double = prefs.getFloat("transpose", 0f).toDouble()   // полутона (можно дробные)
    var anchorKey: Int = prefs.getInt("anchorKey", -1)
    var anchorFreq: Double = prefs.getFloat("anchorFreq", 0f).toDouble()
    val overrides: MutableMap<Int, Double> = parseOverrides(prefs.getString("overrides", "") ?: "")

    var waveform: Waveform = runCatching { Waveform.valueOf(prefs.getString("wave", "PIANO")!!) }.getOrDefault(Waveform.PIANO)
    var firstWhite: Int = prefs.getInt("firstWhite", DEFAULT_FIRST_WHITE)
    var visibleWhite: Int = prefs.getInt("visibleWhite", DEFAULT_VISIBLE)

    val sequence: MutableList<NoteEvent> = parseSequence(prefs.getString("seq", "") ?: "")

    /** Частоты до ручных правок (функция + микрофон + транспонирование). */
    var computed: DoubleArray = DoubleArray(0); private set
    /** Окончательные частоты клавиш. */
    var freqs: DoubleArray = DoubleArray(0); private set
    var lastError: String? = null; private set

    init {
        if (recompute() != null) {
            expression = PRESETS[0].expr
            recompute()
        }
    }

    /** Вычисляет функцию без применения. Возвращает частоты или бросает ExprException. */
    fun evaluate(exprText: String, f0: Double, keys: Int): DoubleArray {
        val e = Expr.parse(exprText)
        val vars = HashMap<String, Double>()
        vars["N"] = keys.toDouble()
        vars["f0"] = f0
        return DoubleArray(keys) { n ->
            vars["n"] = n.toDouble()
            vars["k"] = (n % 12).toDouble()
            vars["o"] = (n / 12).toDouble()
            val f = e.eval(vars)
            if (f.isNaN() || f.isInfinite()) throw ExprException("Клавиша ${n + 1}: результат не число ($f)")
            f
        }
    }

    /** Пересчитывает частоты. Возвращает текст ошибки или null. */
    fun recompute(): String? {
        val base = try {
            evaluate(expression, f0, keyCount)
        } catch (ex: Exception) {
            lastError = ex.message ?: ex.toString()
            return lastError
        }
        lastError = null
        var scale = 1.0
        if (anchorKey in 0 until keyCount && anchorFreq > 0 && base[anchorKey] > 0) {
            scale = anchorFreq / base[anchorKey]
        }
        val tr = 2.0.pow(transpose / 12.0)
        computed = DoubleArray(keyCount) { base[it] * scale * tr }
        freqs = DoubleArray(keyCount) { overrides[it] ?: computed[it] }
        return null
    }

    fun freqOf(key: Int): Double = if (key in freqs.indices) freqs[key] else Double.NaN

    fun eventFreq(e: NoteEvent): Double = e.customFreq ?: freqOf(e.key)

    fun save() {
        prefs.edit()
            .putString("expr", expression)
            .putFloat("f0", f0.toFloat())
            .putInt("keys", keyCount)
            .putFloat("transpose", transpose.toFloat())
            .putInt("anchorKey", anchorKey)
            .putFloat("anchorFreq", anchorFreq.toFloat())
            .putString("overrides", overrides.entries.joinToString(";") { "${it.key}:${it.value}" })
            .putString("wave", waveform.name)
            .putInt("firstWhite", firstWhite)
            .putInt("visibleWhite", visibleWhite)
            .putString("seq", sequence.joinToString(";") { "${it.key},${it.customFreq ?: ""},${it.durationMs}" })
            .apply()
    }

    // ---------- записанный звук (тембр «Запись») ----------

    private val sampleFile get() = File(ctx.filesDir, "sample.f32")

    var sampleRate: Int = prefs.getInt("sampleRate", 44100)
    var sampleFreq: Double = prefs.getFloat("sampleFreq", 0f).toDouble()

    fun saveSample(data: FloatArray, rate: Int, freq: Double) {
        val bb = ByteBuffer.allocate(data.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        bb.asFloatBuffer().put(data)
        sampleFile.writeBytes(bb.array())
        sampleRate = rate
        sampleFreq = freq
        prefs.edit().putInt("sampleRate", rate).putFloat("sampleFreq", freq.toFloat()).apply()
    }

    fun deleteSample() {
        sampleFile.delete()
        sampleFreq = 0.0
        prefs.edit().putFloat("sampleFreq", 0f).apply()
    }

    fun loadSample(): FloatArray? {
        val f = sampleFile
        if (!f.exists() || sampleFreq <= 0) return null
        return runCatching {
            RandomAccessFile(f, "r").use { raf ->
                val bytes = ByteArray(raf.length().toInt())
                raf.readFully(bytes)
                val fb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                FloatArray(fb.remaining()).also { fb.get(it) }
            }
        }.getOrNull()
    }

    companion object {
        const val DEFAULT_F0 = 130.8128   // C3
        const val DEFAULT_KEYS = 49
        const val DEFAULT_FIRST_WHITE = 7
        const val DEFAULT_VISIBLE = 15

        private fun parseOverrides(s: String): MutableMap<Int, Double> {
            val m = HashMap<Int, Double>()
            s.split(';').forEach { part ->
                val kv = part.split(':')
                if (kv.size == 2) {
                    val k = kv[0].toIntOrNull()
                    val v = kv[1].toDoubleOrNull()
                    if (k != null && v != null) m[k] = v
                }
            }
            return m
        }

        private fun parseSequence(s: String): MutableList<NoteEvent> {
            val list = ArrayList<NoteEvent>()
            s.split(';').forEach { part ->
                val f = part.split(',')
                if (f.size == 3) {
                    val key = f[0].toIntOrNull() ?: return@forEach
                    val dur = f[2].toIntOrNull() ?: 300
                    list.add(NoteEvent(key, f[1].toDoubleOrNull(), dur))
                }
            }
            return list
        }
    }
}
