// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.session

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.util.Log
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure-Kotlin PCM frame chunker and mute processor for microphone capture (48kHz mono, 16-bit PCM).
 */
class MicPcmFrameBuffer(
	val samplesPerFrame: Int = DEFAULT_FRAME_SAMPLES
) {
	companion object {
		const val SAMPLE_RATE_HZ = 48000
		const val DEFAULT_FRAME_SAMPLES = 480 // 10ms at 48kHz (matches MICROPHONE_SAMPLES in streamsession.cpp)
		const val BYTES_PER_SAMPLE = 2
	}

	val bytesPerFrame: Int = samplesPerFrame * BYTES_PER_SAMPLE
	private val pending = ByteArray(bytesPerFrame * 4)
	private var pendingSize = 0

	@Volatile
	var muted: Boolean = false

	fun push(pcmBytes: ByteArray, length: Int = pcmBytes.size, onFrame: (ByteArray) -> Unit) {
		var offset = 0
		val total = length.coerceAtMost(pcmBytes.size)
		while (offset < total) {
			val space = pending.size - pendingSize
			val toCopy = minOf(space, total - offset)
			pcmBytes.copyInto(pending, destinationOffset = pendingSize, startIndex = offset, endIndex = offset + toCopy)
			pendingSize += toCopy
			offset += toCopy

			while (pendingSize >= bytesPerFrame) {
				val frame = if (muted) {
					ByteArray(bytesPerFrame)
				} else {
					pending.copyOfRange(0, bytesPerFrame)
				}
				val remaining = pendingSize - bytesPerFrame
				if (remaining > 0) {
					pending.copyInto(pending, destinationOffset = 0, startIndex = bytesPerFrame, endIndex = pendingSize)
				}
				pendingSize = remaining
				onFrame(frame)
			}
		}
	}

	fun reset() {
		pendingSize = 0
	}
}

/**
 * Captures microphone audio using VOICE_COMMUNICATION (with AcousticEchoCanceler + NoiseSuppressor),
 * encodes PCM to Opus using MediaCodec (NDK/SDK AMediaCodec), and feeds encoded packets to ChiakiAudioSender.
 */
class MicrophoneOpusCapture(
	private val onOpusPacket: (ByteArray) -> Unit
) {
	companion object {
		private const val TAG = "MicrophoneOpusCapture"
		const val SAMPLE_RATE = MicPcmFrameBuffer.SAMPLE_RATE_HZ
		const val CHANNEL_COUNT = 1
		const val BITRATE_BPS = 32000
	}

	private val running = AtomicBoolean(false)
	private var workerThread: Thread? = null
	private var audioRecord: AudioRecord? = null
	private var echoCanceler: AcousticEchoCanceler? = null
	private var noiseSuppressor: NoiseSuppressor? = null
	private var opusEncoder: MediaCodec? = null
	private val frameBuffer = MicPcmFrameBuffer()

	var isMuted: Boolean
		get() = frameBuffer.muted
		set(value) {
			frameBuffer.muted = value
		}

	val isRunning: Boolean get() = running.get()

	@SuppressLint("MissingPermission")
	fun start(): Boolean {
		if (!running.compareAndSet(false, true)) return true

		val minBuf = AudioRecord.getMinBufferSize(
			SAMPLE_RATE,
			AudioFormat.CHANNEL_IN_MONO,
			AudioFormat.ENCODING_PCM_16BIT
		)
		if (minBuf <= 0) {
			running.set(false)
			return false
		}

		val record = try {
			AudioRecord(
				MediaRecorder.AudioSource.VOICE_COMMUNICATION,
				SAMPLE_RATE,
				AudioFormat.CHANNEL_IN_MONO,
				AudioFormat.ENCODING_PCM_16BIT,
				maxOf(minBuf, frameBuffer.bytesPerFrame * 4)
			)
		} catch (e: Exception) {
			Log.e(TAG, "Failed to create AudioRecord: ${e.message}")
			running.set(false)
			return false
		}

		if (record.state != AudioRecord.STATE_INITIALIZED) {
			record.release()
			running.set(false)
			return false
		}

		val sessionId = record.audioSessionId
		if (AcousticEchoCanceler.isAvailable()) {
			echoCanceler = AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
		}
		if (NoiseSuppressor.isAvailable()) {
			noiseSuppressor = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
		}

		val encoder = createOpusEncoder()
		if (encoder == null) {
			releaseAudioEffects()
			record.release()
			running.set(false)
			return false
		}

		audioRecord = record
		opusEncoder = encoder
		frameBuffer.reset()

		record.startRecording()
		workerThread = Thread({ captureLoop(record, encoder) }, "ChiakiMicOpus").apply {
			isDaemon = true
			start()
		}
		return true
	}

	private fun createOpusEncoder(): MediaCodec? {
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
			Log.w(TAG, "MediaCodec Opus encoder requires Android 10+ (API 29)")
			return null
		}
		return try {
			val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, SAMPLE_RATE, CHANNEL_COUNT).apply {
				setInteger(MediaFormat.KEY_BIT_RATE, BITRATE_BPS)
				setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, frameBuffer.bytesPerFrame * 2)
			}
			MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS).apply {
				configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
				start()
			}
		} catch (e: Exception) {
			Log.e(TAG, "Failed to initialize Opus MediaCodec encoder: ${e.message}")
			null
		}
	}

	private fun captureLoop(record: AudioRecord, encoder: MediaCodec) {
		val readBuf = ByteArray(frameBuffer.bytesPerFrame)
		val bufferInfo = MediaCodec.BufferInfo()
		var ptsUs = 0L

		while (running.get()) {
			val bytesRead = record.read(readBuf, 0, readBuf.size)
			if (bytesRead <= 0) continue

			frameBuffer.push(readBuf, bytesRead) { frame ->
				val inIdx = encoder.dequeueInputBuffer(10_000L)
				if (inIdx >= 0) {
					val inputBuffer: ByteBuffer? = encoder.getInputBuffer(inIdx)
					inputBuffer?.clear()
					inputBuffer?.put(frame)
					encoder.queueInputBuffer(inIdx, 0, frame.size, ptsUs, 0)
					ptsUs += 10_000L // 10ms per 480-sample frame
				}

				var outIdx = encoder.dequeueOutputBuffer(bufferInfo, 0L)
				while (outIdx >= 0) {
					val outBuf = encoder.getOutputBuffer(outIdx)
					if (outBuf != null && bufferInfo.size > 0 && (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
						val packet = ByteArray(bufferInfo.size)
						outBuf.position(bufferInfo.offset)
						outBuf.get(packet)
						onOpusPacket(packet)
					}
					encoder.releaseOutputBuffer(outIdx, false)
					outIdx = encoder.dequeueOutputBuffer(bufferInfo, 0L)
				}
			}
		}
	}

	fun stop() {
		if (!running.compareAndSet(true, false)) return
		workerThread?.join(500)
		workerThread = null
		try {
			audioRecord?.stop()
		} catch (_: Exception) {
		}
		try {
			audioRecord?.release()
		} catch (_: Exception) {
		}
		audioRecord = null
		releaseAudioEffects()
		try {
			opusEncoder?.stop()
		} catch (_: Exception) {
		}
		try {
			opusEncoder?.release()
		} catch (_: Exception) {
		}
		opusEncoder = null
	}

	private fun releaseAudioEffects() {
		try {
			echoCanceler?.release()
		} catch (_: Exception) {
		}
		echoCanceler = null
		try {
			noiseSuppressor?.release()
		} catch (_: Exception) {
		}
		noiseSuppressor = null
	}
}
