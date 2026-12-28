package com.mobiagent.ai.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack

class AudioPlayback(sampleRate: Int = 24000) {
    private val track = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(sampleRate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
        .setBufferSizeInBytes(sampleRate * 2)
        .setTransferMode(AudioTrack.MODE_STREAM)
        .build()

    init { track.play() }

    fun write(pcm: ByteArray) {
        track.write(pcm, 0, pcm.size)
    }

    fun stop() {
        runCatching { track.stop() }
        track.release()
    }
}