// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.remoteplay

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/** PS5/PS4 oyun sesi: Opus paketleri MediaCodec'le çözülüp AudioTrack'e yazılır. Tek oturumluktur. */
class PsAudioPlayer(@Volatile var muted: Boolean) : NativeAudioListener {
    /** Gecikme birikmesin diye kısa kuyruk (~200 ms): dolunca en eski paket atılır. */
    private val packets = ArrayBlockingQueue<ByteArray>(20)
    @Volatile private var released = false
    private var worker: Thread? = null

    @Synchronized
    override fun onHeader(channels: Int, rate: Int) {
        if (released || worker != null || channels !in 1..2 || rate <= 0) return
        worker = Thread({ play(channels, rate) }, "CouchSubs PS audio").apply { isDaemon = true; start() }
    }

    override fun onFrame(data: ByteArray) {
        if (released || muted) return
        while (!packets.offer(data)) packets.poll()
    }

    fun release() {
        released = true
        packets.clear()
    }

    private fun play(channels: Int, rate: Int) {
        var codec: MediaCodec? = null
        var track: AudioTrack? = null
        try {
            codec = decoder(channels, rate)
            val mask = if (channels == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
            val minimum = AudioTrack.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT)
            track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate).setChannelMask(mask).build())
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(maxOf(minimum * 2, rate * channels * 2 / 10))
                .build()
            track.play()
            val info = MediaCodec.BufferInfo()
            var time = 0L
            while (!released) {
                val packet = packets.poll(20, TimeUnit.MILLISECONDS)
                if (packet != null) {
                    val input = codec.dequeueInputBuffer(10_000)
                    if (input >= 0) {
                        codec.getInputBuffer(input)!!.apply { clear(); put(packet) }
                        codec.queueInputBuffer(input, 0, packet.size, time, 0)
                        time += 10_000
                    }
                }
                var output = codec.dequeueOutputBuffer(info, 0)
                while (output != MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (output >= 0) {
                        val pcm = codec.getOutputBuffer(output)!!
                        pcm.position(info.offset)
                        pcm.limit(info.offset + info.size)
                        if (!muted) track.write(pcm, info.size, AudioTrack.WRITE_BLOCKING)
                        codec.releaseOutputBuffer(output, false)
                    }
                    output = codec.dequeueOutputBuffer(info, 0)
                }
            }
        } catch (error: Exception) {
            // Ses çalınamasa da altyazı sürer.
            Log.w("CouchSubsAudio", "PS audio", error)
        } finally {
            runCatching { track?.release() }
            runCatching { codec?.release() }
        }
    }

    private fun decoder(channels: Int, rate: Int): MediaCodec {
        val head = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
        head.put("OpusHead".toByteArray()).put(1).put(channels.toByte()).putShort(0).putInt(rate).putShort(0).put(0)
        head.flip()
        fun nanos(value: Long) = ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(value).apply { flip() }
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, rate, channels)
        format.setByteBuffer("csd-0", head)
        format.setByteBuffer("csd-1", nanos(0))
        format.setByteBuffer("csd-2", nanos(80_000_000))
        return MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS).apply {
            configure(format, null, null, 0)
            start()
        }
    }
}
