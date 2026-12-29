package surf.comma.android.voice

import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

/** What one Gemini Live call asks for. [context] is what the model may know of the chat; empty when not shared. */
internal class GeminiLiveSetup(val model: String, val voice: String?, val language: String?, val instructions: String,
                               val tools: Boolean) {
    override fun toString() = "GeminiLiveSetup($model)"
}

/** One event of the Gemini Live API, as its public schema (v1beta `BidiGenerateContentServerMessage`) has it. */
internal sealed interface GeminiEvent {
    data object SetupComplete : GeminiEvent
    class Audio(val pcm: ByteArray) : GeminiEvent
    data class Heard(val text: String) : GeminiEvent
    data class Said(val text: String) : GeminiEvent
    data object Interrupted : GeminiEvent
    data object TurnComplete : GeminiEvent
    data class ToolCall(val id: String?, val name: String, val args: JSONObject) : GeminiEvent
    data class ToolsCancelled(val ids: List<String>) : GeminiEvent
    data class Resumption(val handle: String) : GeminiEvent { override fun toString() = "Resumption([redacted])" }
    data object GoAway : GeminiEvent
}

/** Wire codec with no Android or transport dependencies. */
internal object GeminiLiveProtocol {
    const val HOST = "generativelanguage.googleapis.com"
    const val SOCKET_URL = "https://$HOST/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    const val MODELS_URL = "https://$HOST/v1beta/models?pageSize=1000"
    const val KEY_HEADER = "x-goog-api-key"
    /** Longer than any event carries; a socket that sends more is not this API. */
    const val MAX_MESSAGE_CHARS = 8 * 1024 * 1024

    const val TOOL_MESSAGE = "message_comma"
    const val TOOL_READ = "read_chat"
    const val TOOL_END = "end_call"

    fun setup(setup: GeminiLiveSetup, handle: String?): String {
        val speech = JSONObject()
        setup.voice?.let { speech.put("voiceConfig", JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", it))) }
        setup.language?.let { speech.put("languageCode", it) }
        val generation = JSONObject().put("responseModalities", JSONArray().put("AUDIO"))
        if (speech.length() > 0) generation.put("speechConfig", speech)
        val body = JSONObject().put("model", setup.model).put("generationConfig", generation)
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", setup.instructions))))
            .put("inputAudioTranscription", JSONObject()).put("outputAudioTranscription", JSONObject())
            // Without a window a call ends when its context is full, after about 15 minutes.
            .put("contextWindowCompression", JSONObject().put("slidingWindow", JSONObject()))
            .put("sessionResumption", JSONObject().apply { handle?.let { put("handle", it) } })
        body.put("tools", JSONArray().put(JSONObject().put("functionDeclarations", declarations(setup.tools))))
        return JSONObject().put("setup", body).toString()
    }

    private fun declarations(chat: Boolean) = JSONArray().apply {
        if (chat) {
            put(JSONObject().put("name", TOOL_MESSAGE).put("description",
                "Sends a request to Comma, the person's agent. Comma can start and check tasks, use their apps, files, calendar and " +
                    "memory. It returns at once; Comma's answer arrives later as a message that starts with [Comma].")
                .put("parameters", JSONObject().put("type", "OBJECT")
                    .put("properties", JSONObject().put("message", JSONObject().put("type", "STRING")
                        .put("description", "The request in the person's words, complete on its own")))
                    .put("required", JSONArray().put("message"))))
            put(JSONObject().put("name", TOOL_READ).put("description", "Reads the latest messages of the person's chat with Comma."))
        }
        put(JSONObject().put("name", TOOL_END).put("description", "Ends this call, once the person has said goodbye or asked to hang up."))
    }

    fun audio(pcm: ByteArray): String = JSONObject().put("realtimeInput", JSONObject().put("audio", JSONObject()
        .put("mimeType", "audio/pcm;rate=24000").put("data", Base64.getEncoder().encodeToString(pcm)))).toString()

    fun audioEnd(): String = "{\"realtimeInput\":{\"audioStreamEnd\":true}}"

    fun text(value: String): String = JSONObject().put("realtimeInput", JSONObject().put("text", value)).toString()

    fun toolResponse(id: String?, name: String, response: JSONObject): String = JSONObject().put("toolResponse", JSONObject()
        .put("functionResponses", JSONArray().put(JSONObject().put("name", name).put("response", response)
            .apply { id?.let { put("id", it) } }))).toString()

    /** One frame holds any number of events; they come in the order they take effect. */
    fun decode(text: String): List<GeminiEvent> {
        require(text.length <= MAX_MESSAGE_CHARS)
        val json = JSONObject(text)
        val events = mutableListOf<GeminiEvent>()
        if (json.has("setupComplete")) events += GeminiEvent.SetupComplete
        json.optJSONObject("sessionResumptionUpdate")?.let { update ->
            update.optString("newHandle").takeIf { update.optBoolean("resumable") && it.isNotEmpty() }?.let { events += GeminiEvent.Resumption(it) }
        }
        json.optJSONObject("serverContent")?.let { content ->
            if (content.optBoolean("interrupted")) events += GeminiEvent.Interrupted
            words(content, "inputTranscription")?.let { events += GeminiEvent.Heard(it) }
            words(content, "outputTranscription")?.let { events += GeminiEvent.Said(it) }
            val parts = content.optJSONObject("modelTurn")?.optJSONArray("parts")
            for (index in 0 until (parts?.length() ?: 0)) {
                val data = parts!!.optJSONObject(index)?.optJSONObject("inlineData") ?: continue
                if (data.optString("mimeType").startsWith("audio/pcm")) events += GeminiEvent.Audio(Base64.getDecoder().decode(data.getString("data")))
            }
            if (content.optBoolean("turnComplete")) events += GeminiEvent.TurnComplete
        }
        val calls = json.optJSONObject("toolCall")?.optJSONArray("functionCalls")
        for (index in 0 until (calls?.length() ?: 0)) {
            val call = calls!!.getJSONObject(index)
            events += GeminiEvent.ToolCall(call.optString("id").ifEmpty { null }, call.getString("name"), call.optJSONObject("args") ?: JSONObject())
        }
        json.optJSONObject("toolCallCancellation")?.optJSONArray("ids")?.let { ids ->
            events += GeminiEvent.ToolsCancelled((0 until ids.length()).map(ids::getString))
        }
        if (json.has("goAway")) events += GeminiEvent.GoAway
        return events
    }

    private fun words(content: JSONObject, key: String) = content.optJSONObject(key)?.optString("text")?.takeIf(String::isNotEmpty)

    /** Why the API ended or refused a call: it says so only in the close reason or the HTTP answer. */
    fun result(code: Int?, reason: String): CallResult {
        val words = reason.lowercase()
        return when {
            "api key" in words || "permission" in words || "unauthenticated" in words || code == 401 || code == 403 -> CallResult.KeyRejected
            "quota" in words || "resource_exhausted" in words || "billing" in words || "credits" in words || code == 429 -> CallResult.QuotaUsed
            "not found" in words || "not supported" in words || code == 404 || code == 1007 || code == 1008 || code == 1011 || code == 400 ||
                (code != null && code in 500..599) -> CallResult.Unavailable
            else -> CallResult.Interrupted
        }
    }

    /**
     * The models of a key's list that hold a spoken conversation, the newest first: those the Live API serves, less
     * the ones made for another use (translation, transcription, music).
     */
    fun liveModels(json: JSONObject): List<GeminiModel> {
        val models = json.optJSONArray("models") ?: return emptyList()
        return (0 until models.length()).mapNotNull { index ->
            val model = models.optJSONObject(index) ?: return@mapNotNull null
            val methods = model.optJSONArray("supportedGenerationMethods")
            val id = model.optString("name")
            if ((0 until (methods?.length() ?: 0)).none { methods!!.optString(it) == "bidiGenerateContent" }) return@mapNotNull null
            if (id.isEmpty() || OTHER_USES.any { it in id.lowercase() }) return@mapNotNull null
            GeminiModel(id, model.optString("displayName").ifEmpty { id.removePrefix("models/") })
        }.sortedWith(compareByDescending<GeminiModel> { version(it.id) }.thenBy { it.id })
    }

    private fun version(id: String): Double = Regex("(\\d+(?:\\.\\d+)?)").find(id)?.value?.toDoubleOrNull() ?: 0.0
    private val OTHER_USES = listOf("translate", "transcribe", "lyria", "music", "robotics", "computer-use")

    /** The API's prebuilt voices, by name; the API has no call that lists them. */
    val VOICES = listOf("Achernar", "Achird", "Algenib", "Algieba", "Alnilam", "Aoede", "Autonoe", "Callirrhoe", "Charon", "Despina",
        "Enceladus", "Erinome", "Fenrir", "Gacrux", "Iapetus", "Kore", "Laomedeia", "Leda", "Orus", "Puck", "Pulcherrima", "Rasalgethi",
        "Sadachbia", "Sadaltager", "Schedar", "Sulafat", "Umbriel", "Vindemiatrix", "Zephyr", "Zubenelgenubi")
}

internal data class GeminiModel(val id: String, val name: String)
