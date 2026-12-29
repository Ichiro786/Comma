package surf.comma.android.voice

import java.util.ArrayDeque
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Finds the person's turns in 20 ms frames by loudness over the room's own noise. */
internal class TurnDetector {
    sealed interface Event {
        /** The person began to speak. */
        data object Began : Event
        /** They stopped: all they said, from just before the first word. */
        class Ended(val frames: List<ByteArray>) : Event
        /** It was too short to be words. */
        data object Dropped : Event
    }

    private val before = ArrayDeque<ByteArray>()
    private val turn = mutableListOf<ByteArray>()
    private var noise = 200.0
    private var loud = 0
    private var quiet = 0
    private var voiced = 0
    private var speaking = false

    /** [playing]: the agent is being heard, so a turn must be louder than what is left of its echo. */
    fun offer(frame: ByteArray, playing: Boolean): Event? {
        val level = level(frame)
        val threshold = maxOf(noise * 3, if (playing) PLAYING_FLOOR else FLOOR)
        val voice = level > threshold
        if (!speaking) {
            if (!voice) noise += (level - noise) * 0.05
            before.addLast(frame)
            if (before.size > PRE_ROLL) before.removeFirst()
            loud = if (voice) loud + 1 else 0
            if (loud < START_FRAMES) return null
            speaking = true
            quiet = 0
            voiced = loud
            turn += before
            before.clear()
            return Event.Began
        }
        turn += frame
        if (voice) { quiet = 0; voiced++ } else quiet++
        if (quiet < END_FRAMES && turn.size < MAX_FRAMES) return null
        val said = turn.toList()
        val words = voiced >= MIN_VOICED
        reset()
        return if (words) Event.Ended(said) else Event.Dropped
    }

    fun reset() {
        turn.clear(); before.clear()
        loud = 0; quiet = 0; voiced = 0
        speaking = false
    }

    private fun level(frame: ByteArray): Double {
        var sum = 0.0
        for (at in 0 until frame.size - 1 step 2) {
            val sample = ((frame[at + 1].toInt() shl 8) or (frame[at].toInt() and 0xff)).toDouble()
            sum += sample * sample
        }
        return sqrt(sum / (frame.size / 2))
    }

    internal companion object {
        const val START_FRAMES = 4
        const val END_FRAMES = 40
        const val MIN_VOICED = 10
        const val PRE_ROLL = 15
        /** The server gives a dictation up after 10 s, so a turn stays short enough for it. */
        const val MAX_FRAMES = 50 * 60
        const val FLOOR = 450.0
        const val PLAYING_FLOOR = 1_800.0
    }
}

/**
 * A call through the chat itself: what the person says is written out by the server's speech recognition and sent to
 * Comma like a typed message, and Comma's answer is read aloud. Slower than a live model, and every word, tool and
 * approval is the chat's own.
 */
internal class TranscribeSession(
    sink: PlaybackSink,
    private val chat: CallChat,
    /** The words of 24 kHz mono PCM16. */
    private val transcribe: suspend (ByteArray) -> String,
    /** Words as 24 kHz mono PCM16. */
    private val speak: suspend (String) -> ByteArray,
    private val greeting: String,
    scope: CoroutineScope,
) : CallEngine {
    private val lock = Any()
    private val work = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
    private val mutableState = MutableStateFlow(CallState())
    override val state = mutableState.asStateFlow()
    private val mutableTranscripts = MutableSharedFlow<VoiceMessage.Transcript>(extraBufferCapacity = 64)
    override val transcripts = mutableTranscripts.asSharedFlow()
    private val mutableDiagnostics = MutableSharedFlow<VoiceDiagnostic>(replay = 1, extraBufferCapacity = 32)
    override val diagnostics = mutableDiagnostics.asSharedFlow()
    private val playback = PacedPlayback(sink, lock)
    private val turns = TurnDetector()
    private val said = Channel<List<ByteArray>>(4)
    private val answers = Channel<String>(16)
    private var speaking: Job? = null
    private var muted = false
    private var failures = 0

    override fun start() = synchronized(lock) {
        if (mutableState.value.phase != CallPhase.Idle) return@synchronized
        mutableState.value = CallState(generation = 1, phase = CallPhase.Preparing)
        work.launch {
            try {
                val hello = speak(greeting)
                synchronized(lock) {
                    signal(CallSignal.Ready(1))
                    signal(CallSignal.Started(1, VoiceMessage.Started("transcribe", VoiceProtocol.AUDIO_FORMAT, 0)))
                    signal(CallSignal.Audio(1))
                    if (mutableState.value.phase == CallPhase.Connected) playback.add(hello)
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { synchronized(lock) { finish(CallResult.Unavailable) } }
        }
        work.launch { for (turn in said) take(turn) }
        work.launch { chat.replies.collect { answers.send(it) } }
        work.launch { for (answer in answers) say(answer) }
        Unit
    }

    private suspend fun take(frames: List<ByteArray>) {
        val pcm = ByteArray(frames.sumOf { it.size })
        var at = 0
        frames.forEach { it.copyInto(pcm, at); at += it.size }
        try {
            val words = transcribe(pcm).trim()
            if (words.isEmpty()) return
            mutableTranscripts.tryEmit(VoiceMessage.Transcript("user", words, true))
            check(chat.send(words))
            failures = 0
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            // One lost turn is said again; a service that takes none ends the call.
            if (++failures >= MAX_FAILURES) synchronized(lock) { finish(CallResult.Interrupted) }
        }
    }

    private suspend fun say(text: String) {
        val words = spoken(text)
        if (words.isEmpty()) return
        mutableTranscripts.tryEmit(VoiceMessage.Transcript("assistant", words, true))
        val job = work.launch {
            try {
                surf.comma.android.ui.ReadAloud.chunks(words, SPEECH_CHARS).forEach { part ->
                    val pcm = speak(part)
                    synchronized(lock) { if (mutableState.value.phase == CallPhase.Connected) playback.add(pcm) }
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { /* The words are in the chat. */ }
        }
        synchronized(lock) { speaking = job }
        job.join()
    }

    override fun offerAudio(pcm: ByteArray): Boolean = synchronized(lock) {
        if (pcm.size != VoiceProtocol.FRAME_BYTES || muted || mutableState.value.phase != CallPhase.Connected) return false
        when (val event = turns.offer(pcm.copyOf(), playing = !playback.idle)) {
            TurnDetector.Event.Began -> { speaking?.cancel(); if (!playback.idle) playback.clear() }
            is TurnDetector.Event.Ended -> said.trySend(event.frames)
            TurnDetector.Event.Dropped, null -> Unit
        }
        true
    }

    override fun setMuted(value: Boolean) = synchronized(lock) { muted = value; turns.reset() }

    override fun hangUp() = synchronized(lock) {
        signal(CallSignal.HangUp(1))
        finish(CallResult.Ended)
    }

    override fun close() = synchronized(lock) {
        finish(CallResult.Ended)
        work.cancel()
    }

    private fun signal(signal: CallSignal) { mutableState.value = CallStateReducer.reduce(mutableState.value, signal) }

    private fun finish(result: CallResult) {
        speaking?.cancel()
        try { playback.clear() } catch (_: Exception) { /* The call ends either way. */ }
        signal(CallSignal.Finished(1, result))
    }

    internal companion object {
        private const val MAX_FAILURES = 3
        private const val SPEECH_CHARS = 400

        /** An answer as it is said: code, tables and addresses are for the eyes. */
        fun spoken(markdown: String): String = markdown
            .replace(Regex("```[\\s\\S]*?(```|$)"), " ")
            .replace(Regex("(?m)^\\s*\\|.*$"), " ")
            .replace(Regex("!?\\[([^\\]]*)\\]\\([^)]*\\)"), "$1")
            .replace(Regex("https?://\\S+"), " ")
            .replace(Regex("(?m)^\\s{0,3}(#{1,6}|>|[-*+])\\s+"), "")
            .replace(Regex("[*_`~]+"), "")
            .replace(Regex("\\s*\\n\\s*"), "\n").replace(Regex("[ \\t]+"), " ").trim()
    }
}
