package com.pit.freqpiano

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Process
import kotlin.math.max

/**
 * Игра в реальном времени: синтезатор Synth в отдельном потоке пишет звук в AudioTrack.
 */
class AudioEngine {
    val sampleRate: Int = AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC).takeIf { it > 0 } ?: 48000

    private val synth = Synth(sampleRate)
    private val lock = Any()

    @Volatile private var running = false
    private var thread: Thread? = null
    private var track: AudioTrack? = null

    var waveform: Waveform
        get() = synchronized(lock) { synth.waveform }
        set(value) = synchronized(lock) { synth.waveform = value }

    fun setSample(data: FloatArray?, rate: Int, baseFreq: Double) = synchronized(lock) { synth.setSample(data, rate, baseFreq) }

    fun hasSample() = synchronized(lock) { synth.hasSample() }

    fun noteOn(tag: Int, freq: Double, wave: Waveform? = null) = synchronized(lock) {
        synth.noteOn(tag, freq, wave ?: synth.waveform)
    }

    fun noteOff(tag: Int) = synchronized(lock) { synth.noteOff(tag) }

    fun allOff() = synchronized(lock) { synth.allOff() }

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
        synchronized(lock) { synth.silence() }
    }

    private fun loop(t: AudioTrack) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val buf = FloatArray(FRAMES)
        while (running) {
            java.util.Arrays.fill(buf, 0f)
            synchronized(lock) { synth.render(buf, FRAMES) }
            t.write(buf, 0, FRAMES, AudioTrack.WRITE_BLOCKING)
        }
    }

    companion object {
        private const val FRAMES = 192
    }
}
