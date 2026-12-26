package surf.comma.android.voice

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout

/** The device's speech engine, writing 24 kHz PCM for the call's own player: echo cancelling and interruption then hold for it. */
internal class DeviceSpeech(private val context: Context) : AutoCloseable {
    private val ready = CompletableDeferred<Boolean>()
    private val engine = TextToSpeech(context.applicationContext) { ready.complete(it == TextToSpeech.SUCCESS) }
    private val directory = File(context.cacheDir, "call-speech")

    suspend fun speak(text: String): ByteArray = withTimeout(TIMEOUT_MILLIS) {
        check(ready.await()) { "No speech engine" }
        directory.mkdirs()
        val file = File(directory, "${UUID.randomUUID()}.wav")
        try {
            suspendCancellableCoroutine { continuation ->
                val id = file.name
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String) = Unit
                    override fun onDone(utteranceId: String) { if (utteranceId == id && continuation.isActive) continuation.resume(true) }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String) { if (utteranceId == id && continuation.isActive) continuation.resume(false) }
                })
                continuation.invokeOnCancellation { engine.stop() }
                if (engine.synthesizeToFile(text, Bundle(), file, id) != TextToSpeech.SUCCESS && continuation.isActive) continuation.resume(false)
            }.also { check(it) { "Speech failed" } }
            CallAudioFiles.pcm24k(file.readBytes())
        } finally { file.delete() }
    }

    override fun close() {
        engine.shutdown()
        directory.listFiles()?.forEach { it.delete() }
    }

    private companion object { const val TIMEOUT_MILLIS = 20_000L }
}

internal object CallAudioFiles {
    private const val RATE = 24_000

    /** The samples of a PCM16 WAV file as 24 kHz mono. */
    fun pcm24k(wav: ByteArray): ByteArray {
        val data = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        require(wav.size >= 12 && String(wav, 0, 4, Charsets.US_ASCII) == "RIFF" && String(wav, 8, 4, Charsets.US_ASCII) == "WAVE")
        var at = 12
        var channels = 1
        var rate = RATE
        while (at + 8 <= wav.size) {
            val id = String(wav, at, 4, Charsets.US_ASCII)
            val size = data.getInt(at + 4)
            val body = at + 8
            if (id == "fmt ") {
                require(data.getShort(body).toInt() == 1 && data.getShort(body + 14).toInt() == 16) { "Not PCM16" }
                channels = data.getShort(body + 2).toInt()
                rate = data.getInt(body + 4)
            } else if (id == "data") {
                val end = if (size < 0 || body + size > wav.size) wav.size else body + size
                return resample(data, body, (end - body) / 2 / channels, channels, rate)
            }
            at = body + size + (size and 1)
        }
        error("No samples")
    }

    private fun resample(data: ByteBuffer, start: Int, frames: Int, channels: Int, rate: Int): ByteArray {
        val count = (frames.toLong() * RATE / rate).toInt()
        val out = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
        fun sample(index: Int) = data.getShort(start + minOf(index, frames - 1) * channels * 2).toDouble()
        for (index in 0 until count) {
            val position = index.toDouble() * rate / RATE
            val left = position.toInt()
            out.putShort((sample(left) + (sample(left + 1) - sample(left)) * (position - left)).toInt().toShort())
        }
        return out.array()
    }

    /** 24 kHz mono PCM16 as the AAC file the server's speech recognition takes. */
    fun m4a(pcm: ByteArray, directory: File): ByteArray {
        directory.mkdirs()
        val file = File(directory, "${UUID.randomUUID()}.m4a")
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            codec.configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 48_000)
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var read = 0
            var fed = false
            var track = -1
            while (true) {
                if (!fed) codec.dequeueInputBuffer(10_000).takeIf { it >= 0 }?.let { index ->
                    val buffer = codec.getInputBuffer(index)!!
                    val count = minOf(buffer.remaining(), pcm.size - read)
                    buffer.put(pcm, read, count)
                    val time = read / 2 * 1_000_000L / RATE
                    read += count
                    fed = read >= pcm.size
                    codec.queueInputBuffer(index, 0, count, time, if (fed) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                }
                val index = codec.dequeueOutputBuffer(info, 10_000)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { track = muxer.addTrack(codec.outputFormat); muxer.start() }
                if (index < 0) continue
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) muxer.writeSampleData(track, codec.getOutputBuffer(index)!!, info)
                codec.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            codec.stop()
            muxer.stop()
            return file.readBytes()
        } finally {
            runCatching { codec.release() }
            runCatching { muxer.release() }
            file.delete()
        }
    }
}
