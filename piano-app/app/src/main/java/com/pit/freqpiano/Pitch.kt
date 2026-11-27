package com.pit.freqpiano

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Определение основной частоты (алгоритм YIN). */
object PitchDetector {

    data class Result(val freq: Double, val start: Int, val end: Int)

    /** YIN для одного окна. Возвращает частоту или null, если тон не найден. */
    fun yin(x: FloatArray, off: Int, window: Int, sr: Int, minF: Double, maxF: Double): Double? {
        val tauMin = max(2, (sr / maxF).toInt())
        val tauMax = min((sr / minF).toInt(), x.size - off - window - 1)
        if (tauMax <= tauMin + 2) return null
        val d = FloatArray(tauMax + 1)
        for (tau in 1..tauMax) {
            var sum = 0f
            for (j in 0 until window) {
                val diff = x[off + j] - x[off + j + tau]
                sum += diff * diff
            }
            d[tau] = sum
        }
        // нормированная накопленная разность
        val cm = FloatArray(tauMax + 1)
        cm[0] = 1f
        var running = 0f
        for (tau in 1..tauMax) {
            running += d[tau]
            cm[tau] = if (running == 0f) 1f else d[tau] * tau / running
        }
        val threshold = 0.15f
        var tau = tauMin
        var found = -1
        while (tau < tauMax) {
            if (cm[tau] < threshold) {
                while (tau + 1 < tauMax && cm[tau + 1] < cm[tau]) tau++
                found = tau
                break
            }
            tau++
        }
        if (found < 0) return null
        // параболическая интерполяция
        val t = found
        val better = if (t in 1 until tauMax) {
            val s0 = cm[t - 1]; val s1 = cm[t]; val s2 = cm[t + 1]
            val denom = 2 * (2 * s1 - s2 - s0)
            if (abs(denom) > 1e-9f) t + (s2 - s0) / denom else t.toFloat()
        } else t.toFloat()
        return sr / better.toDouble()
    }

    /** Ищет устойчивый тон во всей записи: медиана по громким окнам. */
    fun detect(x: FloatArray, sr: Int, minF: Double = 40.0, maxF: Double = 2000.0): Result? {
        val window = 1024
        val hop = 1024
        val need = window + (sr / minF).toInt() + 2
        if (x.size < need) return null
        val rms = ArrayList<Float>()
        var off = 0
        while (off + need < x.size) {
            var s = 0f
            for (j in 0 until window) s += x[off + j] * x[off + j]
            rms.add(sqrt(s / window))
            off += hop
        }
        val loud = rms.maxOrNull() ?: return null
        if (loud < 0.01f) return null // тишина
        val estimates = ArrayList<Double>()
        var first = -1
        var last = -1
        rms.forEachIndexed { i, r ->
            if (r >= loud * 0.25f) {
                val f = yin(x, i * hop, window, sr, minF, maxF)
                if (f != null) {
                    estimates.add(f)
                    if (first < 0) first = i
                    last = i
                }
            }
        }
        if (estimates.size < 2) return null
        estimates.sort()
        val median = estimates[estimates.size / 2]
        return Result(median, first * hop, min(x.size, (last + 1) * hop + window))
    }

    /** Вырезает звучащую часть записи и нормирует её — получится тембр для клавиш. */
    fun extractSample(x: FloatArray, sr: Int, startHint: Int): FloatArray {
        var peak = 0f
        for (v in x) peak = max(peak, abs(v))
        if (peak <= 0f) return FloatArray(0)
        // начало: первый отсчёт громче 10% пика (немного раньше подсказки)
        var start = 0
        val thr = peak * 0.1f
        while (start < x.size && abs(x[start]) < thr) start++
        start = max(0, min(start, startHint) - sr / 200)
        // конец: последний отсчёт громче 2% пика
        var end = x.size - 1
        while (end > start && abs(x[end]) < peak * 0.02f) end--
        val out = x.copyOfRange(start, max(start + 1, end + 1))
        val g = 0.9f / peak
        val fadeIn = min(out.size, sr / 200)
        val fadeOut = min(out.size, sr / 30)
        for (i in out.indices) {
            var v = out[i] * g
            if (i < fadeIn) v *= i.toFloat() / fadeIn
            val fromEnd = out.size - 1 - i
            if (fromEnd < fadeOut) v *= fromEnd.toFloat() / fadeOut
            out[i] = v
        }
        return out
    }
}

/** Запись с микрофона в float-массив. */
class MicRecorder(val sampleRate: Int = 44100) {
    @Volatile private var stopFlag = false

    fun cancel() { stopFlag = true }

    /** Блокирующая запись; вызывать из фонового потока. onLevel — громкость 0..1. */
    @SuppressLint("MissingPermission")
    fun record(seconds: Double, onLevel: (Float) -> Unit): FloatArray {
        stopFlag = false
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(
            MediaRecorder.AudioSource.MIC, sampleRate,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(minBuf, 8192)
        )
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            throw IllegalStateException("Микрофон недоступен")
        }
        val total = (seconds * sampleRate).toInt()
        val out = FloatArray(total)
        val chunk = ShortArray(1024)
        var n = 0
        rec.startRecording()
        try {
            while (n < total && !stopFlag) {
                val r = rec.read(chunk, 0, min(chunk.size, total - n))
                if (r <= 0) break
                var peak = 0f
                for (i in 0 until r) {
                    val v = chunk[i] / 32768f
                    out[n + i] = v
                    peak = max(peak, abs(v))
                }
                n += r
                onLevel(peak)
            }
        } finally {
            runCatching { rec.stop() }
            rec.release()
        }
        return if (n < total) out.copyOf(n) else out
    }
}
