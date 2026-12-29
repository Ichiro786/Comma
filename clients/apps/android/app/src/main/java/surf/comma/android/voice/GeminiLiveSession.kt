package surf.comma.android.voice

import java.io.IOException
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject

/**
 * A call held straight with the Gemini Live API on the person's own key. The API hears the microphone as it is spoken,
 * finds the turns and says when the person interrupted; the audio already queued here is then dropped at once.
 *
 * The connection has a limited life: before the API ends it, and after a drop, the call moves to a new one with the
 * API's resumption handle, and what the person said meanwhile (up to [HELD_FRAMES]) follows. With [chat] the model may
 * ask Comma to act; Comma's own approvals still stand between a request and anything it does.
 */
internal class GeminiLiveSession(
    private val key: suspend () -> String?,
    private val setup: suspend () -> GeminiLiveSetup,
    sink: PlaybackSink,
    private val chat: CallChat?,
    private val greeting: String,
    scope: CoroutineScope,
    httpClient: OkHttpClient = OkHttpClient(),
    sockets: WebSocket.Factory? = null,
) : CallEngine {
    private val lock = Any()
    private val work = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
    internal val client = httpClient.newBuilder().pingInterval(20, TimeUnit.SECONDS).connectTimeout(10, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).build()
    private val sockets = sockets ?: client
    private val mutableState = MutableStateFlow(CallState())
    override val state = mutableState.asStateFlow()
    private val mutableTranscripts = MutableSharedFlow<VoiceMessage.Transcript>(extraBufferCapacity = 64)
    override val transcripts = mutableTranscripts.asSharedFlow()
    private val mutableDiagnostics = MutableSharedFlow<VoiceDiagnostic>(replay = 1, extraBufferCapacity = 32)
    override val diagnostics = mutableDiagnostics.asSharedFlow()
    private val playback = PacedPlayback(sink, lock) { if (goodbye) finish(CallResult.Ended) }
    private var socket: WebSocket? = null
    /** The API took the setup on the open socket: audio may follow. */
    private var ready = false
    private var secret: String? = null
    private var asked: GeminiLiveSetup? = null
    private var handle: String? = null
    private var attempts = 0
    private var reconnecting: Job? = null
    private var deadline: Job? = null
    private var muted = false
    private var goodbye = false
    private val held = ArrayDeque<ByteArray>()
    private val heard = StringBuilder()
    private val said = StringBuilder()
    private val cancelled = mutableSetOf<String>()
    private var sent = 0L
    private var stalled = 0L
    private var dropped = 0L
    private var resumed = 0L

    override fun uplink() = synchronized(lock) { VoiceUplinkStats(sent, stalled, dropped) }
    override fun resumes() = synchronized(lock) { resumed }

    override fun start() = synchronized(lock) {
        if (mutableState.value.phase != CallPhase.Idle) return@synchronized
        mutableState.value = CallState(generation = 1, phase = CallPhase.Preparing)
        answerWithin(SETUP_MILLIS)
        work.launch {
            try {
                val found = key()
                val wanted = setup()
                synchronized(lock) {
                    if (!live()) return@synchronized
                    if (found.isNullOrEmpty()) return@synchronized finish(CallResult.KeyRejected)
                    secret = found
                    asked = wanted
                    signal(CallSignal.Ready(1))
                    connect()
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { synchronized(lock) { finish(CallResult.Interrupted) } }
        }
        chat?.let { chat -> work.launch { chat.replies.collect(::answered) } }
        Unit
    }

    override fun offerAudio(pcm: ByteArray): Boolean = synchronized(lock) {
        if (pcm.size != VoiceProtocol.FRAME_BYTES || muted || mutableState.value.phase != CallPhase.Connected) return false
        if (held.size >= HELD_FRAMES) { held.removeFirst(); dropped++ }
        held.addLast(pcm.copyOf())
        if (held.size >= FRAMES_PER_MESSAGE) flush()
        true
    }

    private fun flush() {
        val ws = socket?.takeIf { ready } ?: return
        // A stalled network: the newest words wait here, bounded, rather than in the socket.
        if (ws.queueSize() > MAX_QUEUED_BYTES) { stalled++; return }
        while (held.isNotEmpty()) {
            val count = minOf(held.size, FRAMES_PER_MESSAGE)
            val message = ByteArray(count * VoiceProtocol.FRAME_BYTES)
            repeat(count) { held.removeFirst().copyInto(message, it * VoiceProtocol.FRAME_BYTES) }
            if (!ws.send(GeminiLiveProtocol.audio(message))) return lost()
            sent += count
        }
    }

    override fun setMuted(value: Boolean) = synchronized(lock) {
        if (muted == value) return@synchronized
        muted = value
        held.clear()
        // The API then finishes the turn it was hearing instead of waiting for more of it.
        if (value && ready) socket?.send(GeminiLiveProtocol.audioEnd())
        Unit
    }

    override fun hangUp() = synchronized(lock) {
        signal(CallSignal.HangUp(1))
        finish(CallResult.Ended)
    }

    override fun close() = synchronized(lock) {
        finish(CallResult.Ended)
        work.cancel()
    }

    private fun live() = mutableState.value.phase in ONGOING

    private fun signal(signal: CallSignal) { mutableState.value = CallStateReducer.reduce(mutableState.value, signal) }

    /** The setup must be answered within [millis]; a resumption is tried again until its window closes. */
    private fun answerWithin(millis: Long) {
        deadline?.cancel()
        deadline = work.launch {
            delay(millis)
            synchronized(lock) { if (live() && !ready) finish(CallResult.Interrupted) }
        }
    }

    private fun connect() {
        ready = false
        val request = Request.Builder().url(GeminiLiveProtocol.SOCKET_URL).header(GeminiLiveProtocol.KEY_HEADER, secret!!).build()
        socket = sockets.newWebSocket(request, listener())
    }

    /** Moves the call to a new connection, or ends it when the API gave nothing to go on from. */
    private fun lost(result: CallResult = CallResult.Interrupted) {
        val old = socket
        socket = null
        ready = false
        old?.cancel()
        diagnose(VoiceDiagnostic.Kind.ConnectionLost)
        if (mutableState.value.phase != CallPhase.Connected || handle == null || result != CallResult.Interrupted) return finish(result)
        if (attempts == 0) answerWithin(RESUME_WINDOW_MILLIS)
        val pause = RESUME_BACKOFF_MILLIS[minOf(attempts++, RESUME_BACKOFF_MILLIS.size - 1)]
        reconnecting?.cancel()
        reconnecting = work.launch {
            delay(pause)
            synchronized(lock) { if (live() && socket == null) connect() }
        }
    }

    private fun finish(result: CallResult) {
        if (!live() && mutableState.value.phase != CallPhase.Ending) return
        val ws = socket
        socket = null
        ready = false
        reconnecting?.cancel()
        deadline?.cancel()
        held.clear()
        try { playback.clear() } catch (_: Exception) { /* The transport must go even if playback failed. */ }
        if (result == CallResult.Ended) ws?.close(1000, null) else ws?.cancel()
        settleLines()
        signal(CallSignal.Finished(1, result))
        secret = null
    }

    private fun listener() = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) = synchronized(lock) {
            if (webSocket !== socket) return@synchronized webSocket.cancel()
            if (!webSocket.send(GeminiLiveProtocol.setup(asked!!, handle))) lost()
        }

        // The API sends its JSON in binary frames.
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = onMessage(webSocket, bytes.utf8())

        override fun onMessage(webSocket: WebSocket, text: String) = synchronized(lock) {
            if (webSocket !== socket) return@synchronized
            try {
                GeminiLiveProtocol.decode(text).forEach { if (webSocket === socket) handle(it) }
            } catch (_: Exception) {
                diagnose(VoiceDiagnostic.Kind.InvalidDownlink)
                finish(CallResult.Interrupted)
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = synchronized(lock) {
            webSocket.close(1000, null)
            if (webSocket !== socket) return@synchronized
            diagnose(VoiceDiagnostic.Kind.SocketClose, code)
            lost(GeminiLiveProtocol.result(code, reason).let {
                // A connected call's plain end of connection is the API's usual limit, which a handle carries over.
                if (it == CallResult.Unavailable && handle != null && mutableState.value.phase == CallPhase.Connected && ready) CallResult.Interrupted else it
            })
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val result = response?.use { GeminiLiveProtocol.result(it.code, runCatching { it.peekBody(4_096).string() }.getOrDefault("")) }
                ?: CallResult.Interrupted
            synchronized(lock) {
                if (webSocket !== socket) return
                diagnose(VoiceDiagnostic.Kind.TransportFailure, response?.code,
                    if (t is IOException) VoiceDiagnostic.TransportFailure.Io else VoiceDiagnostic.TransportFailure.Other)
                lost(result)
            }
        }
    }

    private fun handle(event: GeminiEvent) {
        when (event) {
            GeminiEvent.SetupComplete -> {
                ready = true
                deadline?.cancel()
                attempts = 0
                if (mutableState.value.phase == CallPhase.Connected) {
                    resumed++
                    diagnose(VoiceDiagnostic.Kind.Resumed)
                    flush()
                } else {
                    diagnose(VoiceDiagnostic.Kind.Started)
                    signal(CallSignal.Started(1, VoiceMessage.Started("gemini", VoiceProtocol.AUDIO_FORMAT, 0)))
                    signal(CallSignal.Audio(1))
                    // The API waits for the person; a phone call is answered by the one who was called.
                    socket?.send(GeminiLiveProtocol.text(greeting))
                }
            }
            is GeminiEvent.Audio -> playback.add(event.pcm)
            GeminiEvent.Interrupted -> {
                diagnose(VoiceDiagnostic.Kind.OutputClear)
                playback.clear()
                line("assistant", said, final = true)
            }
            is GeminiEvent.Heard -> {
                line("assistant", said, final = true)
                heard.append(event.text)
                line("user", heard, final = false)
            }
            is GeminiEvent.Said -> {
                line("user", heard, final = true)
                said.append(event.text)
                line("assistant", said, final = false)
            }
            GeminiEvent.TurnComplete -> {
                settleLines()
                if (goodbye && playback.idle) finish(CallResult.Ended)
            }
            is GeminiEvent.ToolCall -> run(event)
            is GeminiEvent.ToolsCancelled -> cancelled += event.ids
            is GeminiEvent.Resumption -> handle = event.handle
            GeminiEvent.GoAway -> {
                // What was said so far keeps playing while the call moves over.
                if (handle != null) lost()
            }
        }
    }

    private fun line(role: String, text: StringBuilder, final: Boolean) {
        if (text.isBlank()) { if (final) text.clear(); return }
        mutableTranscripts.tryEmit(VoiceMessage.Transcript(role, text.toString().trim(), final))
        if (final) text.clear()
    }

    private fun settleLines() {
        line("user", heard, final = true)
        line("assistant", said, final = true)
    }

    private fun run(call: GeminiEvent.ToolCall) {
        when (call.name) {
            GeminiLiveProtocol.TOOL_END -> {
                respond(call, JSONObject().put("status", "ending"))
                goodbye = true
                work.launch { delay(GOODBYE_MILLIS); synchronized(lock) { finish(CallResult.Ended) } }
            }
            GeminiLiveProtocol.TOOL_MESSAGE, GeminiLiveProtocol.TOOL_READ -> work.launch {
                val result = try {
                    if (chat == null) JSONObject().put("error", "The chat is not shared with this call.")
                    else if (call.name == GeminiLiveProtocol.TOOL_READ) JSONObject().put("messages", chat.recent())
                    else {
                        val message = call.args.optString("message").trim().take(MAX_REQUEST_CHARS)
                        if (message.isEmpty()) JSONObject().put("error", "The message is empty.")
                        else if (call.id != null && synchronized(lock) { call.id in cancelled }) return@launch
                        else if (chat.send(message)) JSONObject().put("status", "Sent. The answer follows in a message that starts with [Comma].")
                        else JSONObject().put("error", "Comma did not take the message.")
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { JSONObject().put("error", "Comma could not be reached.") }
                synchronized(lock) { respond(call, result) }
            }
            else -> respond(call, JSONObject().put("error", "There is no such function."))
        }
    }

    private fun respond(call: GeminiEvent.ToolCall, result: JSONObject) {
        if (call.id != null && cancelled.remove(call.id)) return
        socket?.takeIf { ready }?.send(GeminiLiveProtocol.toolResponse(call.id, call.name, result))
    }

    /** Comma's answer to something asked in this call: the model tells the person. */
    private fun answered(text: String) = synchronized(lock) {
        socket?.takeIf { ready && mutableState.value.phase == CallPhase.Connected }
            ?.send(GeminiLiveProtocol.text("[Comma] ${text.take(MAX_ANSWER_CHARS)}"))
        Unit
    }

    private fun diagnose(kind: VoiceDiagnostic.Kind, code: Int? = null, failure: VoiceDiagnostic.TransportFailure? = null) {
        mutableDiagnostics.tryEmit(VoiceDiagnostic(kind, code = code, transportFailure = failure))
    }

    internal companion object {
        private val ONGOING = setOf(CallPhase.Preparing, CallPhase.Calling, CallPhase.Connected, CallPhase.Ending)
        const val SETUP_MILLIS = 15_000L
        const val RESUME_WINDOW_MILLIS = 15_000L
        val RESUME_BACKOFF_MILLIS = longArrayOf(0, 500, 1_500, 3_000)
        /** 40 ms a message: half the messages of a frame each, for a delay nobody hears. */
        const val FRAMES_PER_MESSAGE = 2
        /** Two seconds of the person's words, kept over a reconnect. */
        const val HELD_FRAMES = 100
        private const val MAX_QUEUED_BYTES = 64_000L
        private const val MAX_REQUEST_CHARS = 8_000
        private const val MAX_ANSWER_CHARS = 4_000
        private const val GOODBYE_MILLIS = 8_000L
    }
}
