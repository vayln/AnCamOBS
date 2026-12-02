package com.ancamobs.app.stream

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaRecorder
import android.util.Log
import com.ancamobs.app.protocol.PacketWriter
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Captures microphone audio and encodes to AAC-LC for AnCamOBS-plugin's /v2/audio endpoint.
 * Sends the 2-byte MPEG-4 AudioSpecificConfig packet (NO_PTS) first, followed by raw AAC frames.
 */
class AudioStreamer(
    private val writer: PacketWriter,
    private val isMuted: () -> Boolean,
    private val onError: (Throwable) -> Unit
) {
    companion object {
        private const val TAG = "AnCamAudioStreamer"
        private const val SAMPLE_RATE = 48_000
        private const val CHANNEL_COUNT = 1
        private const val BIT_RATE = 128_000
        private const val TIMEOUT_US = 10_000L
    }

    private val running = AtomicBoolean(false)
    private var workerThread: Thread? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        workerThread = Thread({ runLoop() }, "AnCam-AudioStream").apply { start() }
    }

    @SuppressLint("MissingPermission")
    private fun runLoop() {
        var audioRecord: AudioRecord? = null
        var encoder: MediaCodec? = null

        try {
            val channelConfig = AudioFormat.CHANNEL_IN_MONO
            val minBufSize = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                channelConfig,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)

            audioRecord = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                channelConfig,
                AudioFormat.ENCODING_PCM_16BIT,
                minBufSize * 2
            )

            val format = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC,
                SAMPLE_RATE,
                CHANNEL_COUNT
            ).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, minBufSize)
            }

            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                start()
            }

            audioRecord.startRecording()
            Log.i(TAG, "Audio streaming started (${SAMPLE_RATE}Hz, ${CHANNEL_COUNT}ch AAC-LC)")

            val pcmBuf = ByteArray(2048)
            val bufferInfo = MediaCodec.BufferInfo()
            val startNs = System.nanoTime()

            while (running.get()) {
                val readBytes = audioRecord.read(pcmBuf, 0, pcmBuf.size)
                if (readBytes > 0) {
                    if (isMuted()) {
                        pcmBuf.fill(0, 0, readBytes)
                    }

                    val inIndex = encoder.dequeueInputBuffer(TIMEOUT_US)
                    if (inIndex >= 0) {
                        val inBuf = encoder.getInputBuffer(inIndex)
                        inBuf?.clear()
                        inBuf?.put(pcmBuf, 0, readBytes)
                        val ptsUs = (System.nanoTime() - startNs) / 1000L
                        encoder.queueInputBuffer(inIndex, 0, readBytes, ptsUs, 0)
                    }
                }

                // Drain all available encoded AAC packets
                while (running.get()) {
                    val outIndex = encoder.dequeueOutputBuffer(bufferInfo, 0)
                    if (outIndex < 0) break

                    val outBuf = encoder.getOutputBuffer(outIndex)
                    if (outBuf != null && bufferInfo.size > 0) {
                        outBuf.position(bufferInfo.offset)
                        outBuf.limit(bufferInfo.offset + bufferInfo.size)
                        val bytes = ByteArray(bufferInfo.size)
                        outBuf.get(bytes)

                        val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        if (isConfig) {
                            writer.writeConfig(bytes)
                        } else {
                            val pts = if (bufferInfo.presentationTimeUs >= 0) {
                                bufferInfo.presentationTimeUs
                            } else {
                                (System.nanoTime() - startNs) / 1000L
                            }
                            writer.writePacket(pts, bytes)
                        }
                    }
                    encoder.releaseOutputBuffer(outIndex, false)
                }
            }
        } catch (t: Throwable) {
            if (running.get()) {
                Log.w(TAG, "Audio stream error: ${t.message}")
                onError(t)
            }
        } finally {
            running.set(false)
            try { audioRecord?.stop() } catch (_: Throwable) {}
            try { audioRecord?.release() } catch (_: Throwable) {}
            try { encoder?.stop() } catch (_: Throwable) {}
            try { encoder?.release() } catch (_: Throwable) {}
            Log.i(TAG, "Audio streaming stopped")
        }
    }

    fun stop() {
        running.set(false)
        try {
            workerThread?.join(500)
        } catch (_: InterruptedException) {}
        workerThread = null
    }
}
