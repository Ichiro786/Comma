package surf.comma.android.voice

import java.io.Closeable
import java.util.ArrayDeque
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * One call's conversation: it takes the microphone's 20 ms frames and plays through the [PlaybackSink] it was made
 * with. The service owns everything else (hardware, notification, lifetime), whichever engine runs.
 */
interface CallEngine : Closeable {
    val state: StateFlow<CallState>
    /** What was said, as it is said; a line repeats with more words until it is final. Never kept or logged here. */
    val transcripts: SharedFlow<VoiceMessage.Transcript>
    val diagnostics: SharedFlow<VoiceDiagnostic>

    fun start()
    /** One 20 ms frame of 24 kHz mono PCM16. False when it was not taken. */
    fun offerAudio(pcm: ByteArray): Boolean
    fun setMuted(value: Boolean)
    fun hangUp()

    fun playbackReceipts(): VoicePlaybackReceipts = VoicePlaybackReceipts(0, 0, 0, 0)
    fun uplink(): VoiceUplinkStats = VoiceUplinkStats(0, 0, 0)
    fun resumes(): Long = 0
}

/** Which engine a call runs on. */
enum class VoiceEngine(val key: String) {
    /** Comma's own voice service. */
    COMMA("comma"),
    /** Straight to the Gemini Live API with the person's own key. */
    GEMINI("gemini"),
    /** Speech to text, Comma's chat agent, then the device's speech engine. */
    TRANSCRIBE("transcribe");

    companion object { fun of(key: String?) = entries.firstOrNull { it.key == key } ?: COMMA }
}

/**
 * Hands the sink at most [AHEAD_MILLIS] of audio at a time. A model writes speech faster than it plays, and the sink's
 * queue is bounded; what waits here is dropped at once when the person interrupts. Guarded by its engine's lock.
 */
internal class PacedPlayback(private val sink: PlaybackSink, private val lock: Any, private val onDrained: () -> Unit = {}) {
    private val waiting = ArrayDeque<ByteArray>()
    private var ahead = 0
    private var epoch = 0

    val idle: Boolean get() = waiting.isEmpty() && ahead == 0

    fun add(pcm: ByteArray) {
        var at = 0
        val size = pcm.size and 1.inv()
        while (at < size) {
            val end = minOf(at + CHUNK_BYTES, size)
            // About five minutes of speech: more than any answer, and a bound on memory.
            if (waiting.size >= MAX_WAITING) return
            waiting.addLast(pcm.copyOfRange(at, end))
            at = end
        }
        feed()
    }

    fun clear() {
        epoch++
        waiting.clear()
        ahead = 0
        sink.clear()
    }

    private fun feed() {
        while (ahead < AHEAD_CHUNKS && waiting.isNotEmpty()) {
            sink.audio(waiting.removeFirst())
            ahead++
            val of = epoch
            sink.mark("paced") {
                synchronized(lock) {
                    if (of != epoch) return@synchronized
                    ahead--
                    feed()
                    if (idle) onDrained()
                }
            }
        }
    }

    private companion object {
        const val AHEAD_MILLIS = 1_000
        const val CHUNK_MILLIS = 100
        const val CHUNK_BYTES = 24_000 * 2 * CHUNK_MILLIS / 1_000
        const val AHEAD_CHUNKS = AHEAD_MILLIS / CHUNK_MILLIS
        const val MAX_WAITING = 3_000
    }
}

/**
 * Runs [first]; when it could not take or keep the call for a reason of its own (its key, its quota, its service), the
 * call goes on with [second]. A lost network is no such reason: [second] would need it too.
 */
internal class FallbackEngine(private val first: CallEngine, makeSecond: () -> CallEngine, scope: CoroutineScope,
                              private val onFallback: () -> Unit) : CallEngine {
    private val lock = Any()
    private val second by lazy(makeSecond)
    private var running = first
    private var closed = false
    private var muted = false
    private var connected = false
    private val mutableState = MutableStateFlow(first.state.value)
    override val state = mutableState.asStateFlow()
    private val mutableTranscripts = MutableSharedFlow<VoiceMessage.Transcript>(extraBufferCapacity = 32)
    override val transcripts = mutableTranscripts.asSharedFlow()
    private val mutableDiagnostics = MutableSharedFlow<VoiceDiagnostic>(replay = 1, extraBufferCapacity = 32)
    override val diagnostics = mutableDiagnostics.asSharedFlow()
    private val jobs = mutableListOf<Job>()
    private val work = scope

    init { follow(first, 0) }

    private fun follow(engine: CallEngine, generations: Long) {
        jobs += work.launch { engine.transcripts.collect { mutableTranscripts.emit(it) } }
        jobs += work.launch { engine.diagnostics.collect { mutableDiagnostics.emit(it) } }
        jobs += work.launch {
            engine.state.collect { value ->
                val moves = synchronized(lock) {
                    if (closed || running !== engine) return@collect
                    if (engine === first && value.phase == CallPhase.Failed && value.result in OWN_FAILURES) { running = second; true } else false
                }
                if (!moves) {
                    val shown = value.copy(generation = value.generation + generations)
                    // Neither took the call: the person hears about the engine they chose.
                    mutableState.value = if (engine !== first && value.phase == CallPhase.Failed && !connected) shown.copy(result = first.state.value.result) else shown
                    if (value.phase == CallPhase.Connected) connected = true
                    return@collect
                }
                connected = false
                onFallback()
                first.close()
                follow(second, value.generation + 1)
                second.setMuted(muted)
                second.start()
                second.setMuted(muted)
            }
        }
    }

    override fun start() = running.start()
    override fun offerAudio(pcm: ByteArray) = running.offerAudio(pcm)
    override fun setMuted(value: Boolean) { muted = value; running.setMuted(value) }
    override fun hangUp() = running.hangUp()
    override fun playbackReceipts() = running.playbackReceipts()
    override fun uplink() = running.uplink()
    override fun resumes() = running.resumes()
    override fun close() {
        val engine = synchronized(lock) { closed = true; running }
        jobs.forEach { it.cancel() }
        engine.close()
    }

    private companion object {
        val OWN_FAILURES = setOf(CallResult.KeyRejected, CallResult.QuotaUsed, CallResult.Unavailable, CallResult.Disabled)
    }
}
