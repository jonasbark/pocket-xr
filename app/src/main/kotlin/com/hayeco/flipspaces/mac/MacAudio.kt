package com.hayeco.flipspaces.mac

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import com.hayeco.flipspaces.Log

/**
 * Unreleased (Mac app sound): one Mac's app sound (WindowCast's AUDIO), played as it comes. The agent sends ~10 ms
 * pieces of 16-bit PCM; a short head start (about 60 ms) rides out Wi-Fi's hiccups, and when more than about 200 ms has
 * piled up (the Mac's clock a hair faster, or a burst after a stall) a piece is left out, so the sound never drifts
 * behind the picture. Calls come on the link's reader thread, which must never wait: writes don't block.
 */
class MacAudio(private val macName: () -> String) {
    private var track: AudioTrack? = null
    private var rate = 0
    private var channels = 0
    private var written = 0L
    private var started = false
    private var dropped = 0
    private var lastNote = 0L

    @Synchronized
    fun format(sampleRate: Int, channelCount: Int) {
        if (sampleRate == rate && channelCount == channels && track != null) return
        release()
        if (sampleRate !in 8_000..96_000 || channelCount !in 1..2) return
        rate = sampleRate
        channels = channelCount
        val mask = if (channelCount == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val min = AudioTrack.getMinBufferSize(sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(1024)
        track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(sampleRate).setChannelMask(mask).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(maxOf(min * 2, bytesFor(400)))
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.onFailure { Log.w(MacLink.TAG, "sound of ${macName()}: no player (${it.message})") }.getOrNull()
        written = 0
        started = false
        Log.i(MacLink.TAG, "sound of ${macName()}: $sampleRate Hz, ${if (channelCount == 1) "mono" else "stereo"}")
    }

    private fun bytesFor(ms: Int) = rate / 1000 * ms * channels * 2

    @Synchronized
    fun play(data: ByteArray, offset: Int, length: Int) {
        val t = track ?: return
        val frameBytes = channels * 2
        val queuedMs = if (rate > 0) ((written - t.playbackHeadPosition.toLong().and(0xFFFFFFFFL)) * 1000 / rate) else 0
        if (started && queuedMs > 200) {
            dropped++
            val now = SystemClock.uptimeMillis()
            if (now - lastNote > 10_000) { lastNote = now; Log.i(MacLink.TAG, "sound of ${macName()}: $queuedMs ms behind, catching up ($dropped pieces left out)") }
            return
        }
        val n = t.write(data, offset, length - length % frameBytes, AudioTrack.WRITE_NON_BLOCKING)
        if (n > 0) written += n / frameBytes
        if (!started && written * 1000 / rate.coerceAtLeast(1) >= 60) {
            started = true
            runCatching { t.play() }
        }
    }

    @Synchronized
    fun release() {
        track?.let { runCatching { it.pause(); it.flush(); it.release() } }
        track = null
        rate = 0
        channels = 0
        started = false
    }
}
