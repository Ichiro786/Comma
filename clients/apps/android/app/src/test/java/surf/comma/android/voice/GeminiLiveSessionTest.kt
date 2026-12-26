package surf.comma.android.voice

import java.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import okio.ByteString.Companion.encodeUtf8
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The engines that do without Comma's voice service, against a server and a chat in memory on a virtual clock. */
@OptIn(ExperimentalCoroutinesApi::class)
class GeminiLiveSessionTest {
    private val scheduler = TestCoroutineScheduler()
    private val scope = CoroutineScope(StandardTestDispatcher(scheduler))
    private val server = MemoryVoiceServer()
    private val engines = mutableListOf<CallEngine>()
    private val lines = mutableListOf<VoiceMessage.Transcript>()

    private class Sink : PlaybackSink {
        val audio = mutableListOf<ByteArray>()
        val marks = ArrayDeque<() -> Unit>()
        var clears = 0
        override fun audio(pcm: ByteArray) { audio += pcm }
        override fun mark(name: String, onPlayed: () -> Unit) { marks += onPlayed }
        override fun clear() { clears++; marks.clear() }
    }

    private class Chat : CallChat {
        val sent = mutableListOf<String>()
        var takes = true
        override val replies = MutableSharedFlow<String>(extraBufferCapacity = 8)
        override suspend fun recent() = "Person: hello"
        override suspend fun memory() = "- likes tea"
        override suspend fun send(text: String): Boolean { if (takes) sent += text; return takes }
        override fun close() = Unit
    }

    private val sink = Sink()
    private val chat = Chat()

    @After fun after() { engines.forEach { it.close() }; settle() }

    private fun settle() { do scheduler.runCurrent() while (server.deliver()) }
    private fun pass(millis: Long) { scheduler.advanceTimeBy(millis); settle() }

    private fun gemini(key: String? = "secret-key") = GeminiLiveSession({ key },
        { GeminiLiveSetup("models/live", "Kore", "en-US", "Be brief", true) }, sink, chat, "greet", scope, sockets = server.sockets)

    private fun <T : CallEngine> T.begin(): T = apply {
        engines += this
        scope.launch { transcripts.collect { lines += it } }
        start()
        settle()
    }

    private fun MemoryVoiceServer.Peer.say(json: String) = socket.listener.onMessage(socket, json.encodeUtf8())
    private fun MemoryVoiceServer.Peer.texts() = generateSequence { text.pollFirst() }.map(::JSONObject).toList()
    private fun audio(bytes: Int) = """{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"${
        Base64.getEncoder().encodeToString(ByteArray(bytes) { 3 })}"}}]}}}"""

    private fun connected(): Pair<GeminiLiveSession, MemoryVoiceServer.Peer> {
        val peer = server.accept()
        val call = gemini().begin()
        peer.say("""{"setupComplete":{}}""")
        settle()
        assertEquals(CallPhase.Connected, call.state.value.phase)
        return call to peer
    }

    @Test fun `the setup carries the person's choices and the key stays in its header`() {
        val (_, peer) = connected()
        val request = server.requests.single()
        assertEquals("generativelanguage.googleapis.com", request.url.host)
        assertEquals("secret-key", request.header("x-goog-api-key"))
        assertFalse("secret-key" in request.url.toString())
        val (first, greeting) = peer.texts()
        val setup = first.getJSONObject("setup")
        assertEquals("models/live", setup.getString("model"))
        val speech = setup.getJSONObject("generationConfig").getJSONObject("speechConfig")
        assertEquals("Kore", speech.getJSONObject("voiceConfig").getJSONObject("prebuiltVoiceConfig").getString("voiceName"))
        assertEquals("en-US", speech.getString("languageCode"))
        assertEquals("greet", greeting.getJSONObject("realtimeInput").getString("text"))
    }

    @Test fun `spoken frames go out in pairs and a muted microphone sends none`() {
        val (call, peer) = connected()
        peer.texts()
        assertTrue(call.offerAudio(ByteArray(960)))
        assertTrue(peer.text.isEmpty())
        call.offerAudio(ByteArray(960))
        val sent = peer.nextText().getJSONObject("realtimeInput").getJSONObject("audio")
        assertEquals("audio/pcm;rate=24000", sent.getString("mimeType"))
        assertEquals(1_920, Base64.getDecoder().decode(sent.getString("data")).size)
        call.setMuted(true)
        assertFalse(call.offerAudio(ByteArray(960)))
        assertTrue(peer.nextText().getJSONObject("realtimeInput").getBoolean("audioStreamEnd"))
    }

    @Test fun `an interruption drops everything not heard yet`() {
        val (_, peer) = connected()
        // Five seconds at once: one is handed to the player, the rest waits here.
        peer.say(audio(240_000))
        assertEquals(48_000, sink.audio.sumOf { it.size })
        sink.marks.removeFirst()()
        assertEquals(52_800, sink.audio.sumOf { it.size })
        val late = sink.marks.first()
        peer.say("""{"serverContent":{"interrupted":true}}""")
        assertEquals(1, sink.clears)
        late()
        assertEquals(52_800, sink.audio.sumOf { it.size })
    }

    @Test fun `what each side says grows into one line`() {
        val (_, peer) = connected()
        peer.say("""{"serverContent":{"inputTranscription":{"text":"What is"}}}""")
        peer.say("""{"serverContent":{"inputTranscription":{"text":" next?"}}}""")
        peer.say("""{"serverContent":{"outputTranscription":{"text":"Lunch."},"turnComplete":true}}""")
        settle()
        assertEquals(listOf("user" to "What is next?", "assistant" to "Lunch."), lines.filter { it.final }.map { it.role to it.text })
        assertEquals("What is", lines.first().text)
    }

    @Test fun `a request reaches the chat and its answer comes back to the call`() {
        val (_, peer) = connected()
        peer.texts()
        peer.say("""{"toolCall":{"functionCalls":[{"id":"1","name":"message_comma","args":{"message":"Book a table"}}]}}""")
        settle()
        assertEquals(listOf("Book a table"), chat.sent)
        val answer = peer.nextText().getJSONObject("toolResponse").getJSONArray("functionResponses").getJSONObject(0)
        assertEquals("1", answer.getString("id"))
        assertTrue(answer.getJSONObject("response").has("status"))
        chat.replies.tryEmit("Booked for 7")
        settle()
        assertEquals("[Comma] Booked for 7", peer.nextText().getJSONObject("realtimeInput").getString("text"))

        chat.takes = false
        peer.say("""{"toolCall":{"functionCalls":[{"id":"2","name":"message_comma","args":{"message":"Again"}}]}}""")
        settle()
        assertTrue(peer.nextText().getJSONObject("toolResponse").getJSONArray("functionResponses").getJSONObject(0).getJSONObject("response").has("error"))
    }

    @Test fun `a dropped connection resumes with the handle and the words spoken meanwhile`() {
        val (call, peer) = connected()
        peer.say("""{"sessionResumptionUpdate":{"newHandle":"h1","resumable":true}}""")
        val next = server.accept()
        peer.drop()
        assertTrue(call.offerAudio(ByteArray(960)))
        pass(1)
        assertEquals("h1", next.nextText().getJSONObject("setup").getJSONObject("sessionResumption").getString("handle"))
        next.say("""{"setupComplete":{}}""")
        assertEquals(CallPhase.Connected, call.state.value.phase)
        assertEquals(1, call.resumes())
        assertTrue(next.nextText().getJSONObject("realtimeInput").has("audio"))
        assertTrue(next.text.isEmpty())
    }

    @Test fun `a connection that does not come back ends the call`() {
        val (call, peer) = connected()
        peer.say("""{"sessionResumptionUpdate":{"newHandle":"h1","resumable":true}}""")
        server.down = true
        peer.drop()
        pass(10_000)
        assertEquals(CallPhase.Connected, call.state.value.phase)
        pass(6_000)
        assertEquals(CallPhase.Failed, call.state.value.phase)
        assertEquals(CallResult.Interrupted, call.state.value.result)
    }

    @Test fun `each refusal says what is wrong`() {
        assertEquals(CallResult.KeyRejected, GeminiLiveProtocol.result(1007, "API key not valid. Please pass a valid API key."))
        assertEquals(CallResult.QuotaUsed, GeminiLiveProtocol.result(1011, "You exceeded your current quota"))
        assertEquals(CallResult.Unavailable, GeminiLiveProtocol.result(1008, "models/x is not found for API version v1beta"))
        assertEquals(CallResult.KeyRejected, gemini(key = null).begin().state.value.result)
    }

    @Test fun `the model can hang up after its goodbye was heard`() {
        val (call, peer) = connected()
        peer.say("""{"toolCall":{"functionCalls":[{"id":"1","name":"end_call"}]}}""")
        peer.say(audio(4_800))
        peer.say("""{"serverContent":{"turnComplete":true}}""")
        settle()
        assertEquals(CallPhase.Connected, call.state.value.phase)
        sink.marks.removeFirst()()
        assertEquals(CallPhase.Ended, call.state.value.phase)
    }

    private class Second : CallEngine {
        override val state = kotlinx.coroutines.flow.MutableStateFlow(CallState())
        override val transcripts = MutableSharedFlow<VoiceMessage.Transcript>()
        override val diagnostics = MutableSharedFlow<VoiceDiagnostic>()
        var frames = 0
        override fun start() { state.value = CallState(generation = 1, phase = CallPhase.Connected) }
        override fun offerAudio(pcm: ByteArray): Boolean { frames++; return true }
        override fun setMuted(value: Boolean) = Unit
        override fun hangUp() { state.value = CallState(generation = 1, phase = CallPhase.Ended, result = CallResult.Ended) }
        override fun close() = Unit
    }

    @Test fun `a used up key moves the call to Comma's voice and a lost network does not`() {
        val second = Second()
        var moves = 0
        val peer = server.accept()
        val call = FallbackEngine(gemini(), { second }, scope) { moves++ }.begin()
        peer.close(1011, "You exceeded your current quota")
        settle()
        assertEquals(1, moves)
        assertEquals(CallPhase.Connected, call.state.value.phase)
        call.offerAudio(ByteArray(960))
        assertEquals(1, second.frames)
        call.hangUp()
        settle()
        assertEquals(CallPhase.Ended, call.state.value.phase)

        server.down = true
        val offline = FallbackEngine(gemini(), { error("not wanted") }, scope) { moves++ }.begin()
        assertEquals(CallPhase.Failed, offline.state.value.phase)
        assertEquals(1, moves)
    }

    @Test fun `only models that hold a conversation are offered, the newest first`() {
        fun model(name: String, method: String) = JSONObject().put("name", "models/$name").put("displayName", name)
            .put("supportedGenerationMethods", JSONArray().put(method))
        val list = GeminiLiveProtocol.liveModels(JSONObject().put("models", JSONArray()
            .put(model("gemini-2.5-native-audio", "bidiGenerateContent")).put(model("gemini-3.1-pro", "generateContent"))
            .put(model("gemini-3.1-flash-live", "bidiGenerateContent")).put(model("gemini-3.5-live-translate", "bidiGenerateContent"))))
        assertEquals(listOf("models/gemini-3.1-flash-live", "models/gemini-2.5-native-audio"), list.map { it.id })
    }

    private fun tone(level: Int) = ByteArray(960) { if (it % 2 == 0) (level and 0xff).toByte() else (level shr 8).toByte() }

    @Test fun `a transcribed turn goes to the chat and its answer is read until the person speaks`() {
        val spoken = mutableListOf<String>()
        val call = TranscribeSession(sink, chat, { pcm -> "words of ${pcm.size / 960}" }, { spoken += it; ByteArray(240_000) }, "hello", scope).begin()
        assertEquals(CallPhase.Connected, call.state.value.phase)
        assertTrue(sink.audio.isNotEmpty())
        repeat(20) { call.offerAudio(tone(6_000)) }
        assertEquals(1, sink.clears)
        repeat(40) { call.offerAudio(tone(0)) }
        settle()
        assertEquals(listOf("words of 60"), chat.sent)
        chat.replies.tryEmit("**Done.** See [the page](https://a.test/x)\n```\ncode\n```")
        settle()
        assertEquals(listOf("hello", "Done. See the page"), spoken)
        // A knock is no turn.
        repeat(5) { call.offerAudio(tone(6_000)) }
        repeat(60) { call.offerAudio(tone(0)) }
        settle()
        assertEquals(1, chat.sent.size)
    }

    @Test fun `speech files of any rate play at the call's`() {
        fun wav(rate: Int, samples: Int): ByteArray {
            val out = java.nio.ByteBuffer.allocate(44 + samples * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            out.put("RIFF".toByteArray()).putInt(36 + samples * 2).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
                .putInt(rate).putInt(rate * 2).putShort(2).putShort(16).put("data".toByteArray()).putInt(samples * 2)
            repeat(samples) { out.putShort(500) }
            return out.array()
        }
        val pcm = CallAudioFiles.pcm24k(wav(16_000, 16_000))
        assertEquals(48_000, pcm.size)
        assertEquals(500, java.nio.ByteBuffer.wrap(pcm).order(java.nio.ByteOrder.LITTLE_ENDIAN).getShort(1_000).toInt())
    }

    @Test fun `the transcript keeps finished lines only`() {
        val transcript = CallTranscript()
        assertEquals("", transcript.text("Me", "It"))
        transcript.add(VoiceMessage.Transcript("user", "Hi th", false))
        transcript.add(VoiceMessage.Transcript("user", "Hi there", true))
        transcript.add(VoiceMessage.Transcript("assistant", "Hello", true))
        assertEquals("Me: Hi there\nIt: Hello", transcript.text("Me", "It"))
        assertNull(CallCaption(true, "private").toString().takeIf { "private" in it })
    }
}
