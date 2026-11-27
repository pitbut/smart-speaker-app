package com.pit.freqpiano

import de.sciss.jump3r.mp3.BitStream
import de.sciss.jump3r.mp3.GainAnalysis
import de.sciss.jump3r.mp3.GetAudio
import de.sciss.jump3r.mp3.ID3Tag
import de.sciss.jump3r.mp3.Lame
import de.sciss.jump3r.mp3.MPEGMode
import de.sciss.jump3r.mp3.Parse
import de.sciss.jump3r.mp3.Presets
import de.sciss.jump3r.mp3.Quantize
import de.sciss.jump3r.mp3.QuantizePVT
import de.sciss.jump3r.mp3.Reservoir
import de.sciss.jump3r.mp3.Takehiro
import de.sciss.jump3r.mp3.VBRTag
import de.sciss.jump3r.mp3.VbrMode
import de.sciss.jump3r.mp3.Version
import de.sciss.jump3r.mpg.Common
import de.sciss.jump3r.mpg.Interface
import de.sciss.jump3r.mpg.MPGLib
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Одна нота для рендера: частота, инструмент, длительность и пауза после неё (мс). */
data class RenderNote(val freq: Double, val durationMs: Double, val gapMs: Double)

/** Сохранение мелодии из нотной панели в WAV / MP3 (без сети, всё на телефоне). */
object Exporter {
    const val SAMPLE_RATE = 44100

    /** Проигрывает ноты «в файл» тем же синтезатором, что и клавиатура. */
    fun render(
        notes: List<RenderNote>, wave: Waveform,
        sample: FloatArray? = null, sampleRate: Int = 44100, sampleFreq: Double = 0.0,
        onProgress: (Float) -> Unit = {}
    ): FloatArray {
        val synth = Synth(SAMPLE_RATE)
        synth.waveform = wave
        if (sample != null && sampleFreq > 0) synth.setSample(sample, sampleRate, sampleFreq)
        val out = FloatBuilder()
        val block = FloatArray(256)
        fun run(samples: Long) {
            var left = samples
            while (left > 0) {
                val n = minOf(left, block.size.toLong()).toInt()
                java.util.Arrays.fill(block, 0f)
                synth.render(block, n)
                out.add(block, n)
                left -= n
            }
        }
        out.addSilence(SAMPLE_RATE / 20) // 50 мс тишины в начале
        notes.forEachIndexed { i, nt ->
            synth.noteOn(TAG, nt.freq)
            run((nt.durationMs * SAMPLE_RATE / 1000).toLong())
            synth.noteOff(TAG)
            run((nt.gapMs * SAMPLE_RATE / 1000).toLong())
            onProgress((i + 1f) / notes.size)
        }
        // «хвост» — даём нотам дозвучать (не больше 4 секунд)
        var tail = 0
        while (synth.anyActive() && tail < SAMPLE_RATE * 4) { run(256); tail += 256 }
        out.addSilence(SAMPLE_RATE / 10)
        return out.toArray()
    }

    fun toPcm16(x: FloatArray): ShortArray = ShortArray(x.size) { i ->
        (x[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
    }

    fun writeWav(x: FloatArray, os: OutputStream) {
        val pcm = toPcm16(x)
        val dataLen = pcm.size * 2
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()); h.putInt(36 + dataLen); h.put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()); h.putInt(16); h.putShort(1); h.putShort(1)
        h.putInt(SAMPLE_RATE); h.putInt(SAMPLE_RATE * 2); h.putShort(2); h.putShort(16)
        h.put("data".toByteArray()); h.putInt(dataLen)
        os.write(h.array())
        val body = ByteBuffer.allocate(dataLen).order(ByteOrder.LITTLE_ENDIAN)
        body.asShortBuffer().put(pcm)
        os.write(body.array())
    }

    /** MP3, моно, постоянный битрейт (по умолчанию 128 кбит/с). Кодер LAME на чистой Java (jump3r). */
    fun writeMp3(x: FloatArray, os: OutputStream, kbps: Int = 128, onProgress: (Float) -> Unit = {}) {
        val lame = Lame()
        val gaud = GetAudio()
        val ga = GainAnalysis()
        val bs = BitStream()
        val p = Presets()
        val qupvt = QuantizePVT()
        val qu = Quantize()
        val vbr = VBRTag()
        val ver = Version()
        val id3 = ID3Tag()
        val rv = Reservoir()
        val tak = Takehiro()
        val parse = Parse()
        val mpg = MPGLib()
        val intf = Interface()
        val common = Common()
        lame.setModules(ga, bs, p, qupvt, qu, vbr, ver, id3, mpg)
        bs.setModules(ga, mpg, ver, vbr)
        id3.setModules(bs, ver)
        p.setModules(lame)
        qu.setModules(bs, rv, qupvt, tak)
        qupvt.setModules(tak, rv, lame.enc.psy)
        rv.setModules(bs)
        tak.setModules(qupvt)
        vbr.setModules(lame, bs, ver)
        gaud.setModules(parse, mpg)
        parse.setModules(ver, id3, p)
        mpg.setModules(intf, common)
        intf.setModules(vbr, common)

        val gf = lame.lame_init()
        gf.num_channels = 1
        gf.in_samplerate = SAMPLE_RATE
        gf.out_samplerate = SAMPLE_RATE
        gf.mode = MPEGMode.MONO
        gf.VBR = VbrMode.vbr_off
        gf.brate = kbps
        gf.quality = 5
        gf.bWriteVbrTag = false
        id3.id3tag_init(gf)
        gf.write_id3tag_automatic = false
        gf.findReplayGain = false
        if (lame.lame_init_params(gf) < 0) throw IllegalStateException("MP3: не удалось настроить кодер")

        val chunk = 1152 * 8
        val ints = IntArray(chunk)
        val mp3buf = ByteArray((1.25 * chunk).toInt() + 7200)
        var off = 0
        while (off < x.size) {
            val n = minOf(chunk, x.size - off)
            for (i in 0 until n) ints[i] = (x[off + i].coerceIn(-1f, 1f) * 32767f).toInt() shl 16
            val r = lame.lame_encode_buffer_int(gf, ints, ints, n, mp3buf, 0, mp3buf.size)
            if (r < 0) throw IllegalStateException("MP3: ошибка кодирования ($r)")
            os.write(mp3buf, 0, r)
            off += n
            onProgress(off.toFloat() / x.size)
        }
        val r = lame.lame_encode_flush(gf, mp3buf, 0, mp3buf.size)
        if (r > 0) os.write(mp3buf, 0, r)
        lame.lame_close(gf)
    }

    fun encode(x: FloatArray, mp3: Boolean): ByteArray {
        val bos = ByteArrayOutputStream()
        if (mp3) writeMp3(x, bos) else writeWav(x, bos)
        return bos.toByteArray()
    }

    private const val TAG = 1

    private class FloatBuilder {
        private var data = FloatArray(SAMPLE_RATE * 10)
        private var size = 0
        private fun ensure(n: Int) {
            if (size + n > data.size) data = data.copyOf(maxOf(data.size * 2, size + n))
        }
        fun add(src: FloatArray, n: Int) { ensure(n); System.arraycopy(src, 0, data, size, n); size += n }
        fun addSilence(n: Int) { ensure(n); size += n }
        fun toArray() = data.copyOf(size)
    }
}
