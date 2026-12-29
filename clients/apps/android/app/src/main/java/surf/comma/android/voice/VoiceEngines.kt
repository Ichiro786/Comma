package surf.comma.android.voice

import android.content.Context
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import surf.comma.android.R
import surf.comma.android.auth.AuthGraph
import surf.comma.android.auth.SessionCipher
import surf.comma.android.core.CoreBytes
import surf.comma.android.core.CoreError

/** What the person chose for calls on this device. None of it is a secret. */
internal data class VoiceEngineSettings(
    val engine: VoiceEngine = VoiceEngine.COMMA,
    val model: GeminiModel? = null,
    val voice: String? = null,
    /** BCP-47; null follows what is spoken. */
    val language: String? = null,
    /** Gemini reads the chat and memory, and may ask Comma to act. */
    val shareChat: Boolean = true,
    /** A Gemini call that cannot go on continues with Comma's voice. */
    val fallback: Boolean = true,
    /** What was said goes into the chat when a Gemini call ends. */
    val saveTranscript: Boolean = false,
)

/** An API key in no-backup storage, encrypted with the device's Keystore key. It is never shown again or logged. */
internal class SecretFile(private val file: File, private val cipher: SessionCipher) {
    val exists: Boolean get() = file.exists()

    fun read(): String? = if (!file.exists()) null else runCatching {
        val bytes = cipher.decrypt(file.readBytes())
        try { bytes.toString(Charsets.UTF_8) } finally { bytes.fill(0) }
    }.getOrNull()

    fun write(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        val temp = File(file.path + ".tmp")
        try {
            file.parentFile?.mkdirs()
            temp.writeBytes(cipher.encrypt(bytes))
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { bytes.fill(0); temp.delete() }
    }

    fun clear() { Files.deleteIfExists(file.toPath()) }
}

/** Why a Gemini key was not taken. */
internal enum class GeminiKeyProblem { REJECTED, QUOTA, NO_LIVE_MODEL, UNREACHABLE }
internal class GeminiKeyRefused(val problem: GeminiKeyProblem) : Exception()

internal class VoiceEngines private constructor(private val app: Context) {
    private val preferences = app.getSharedPreferences("voice_engine", Context.MODE_PRIVATE)
    val geminiKey by lazy { SecretFile(File(app.noBackupFilesDir, "gemini-key.bin"), AuthGraph.cipher("comma.gemini-key.v1")) }

    var settings: VoiceEngineSettings
        get() = VoiceEngineSettings(
            VoiceEngine.of(preferences.getString("engine", null)),
            preferences.getString("model", null)?.let { GeminiModel(it, preferences.getString("model_name", null) ?: it) },
            preferences.getString("voice", null), preferences.getString("language", null),
            preferences.getBoolean("share_chat", true), preferences.getBoolean("fallback", true), preferences.getBoolean("save_transcript", false))
        set(value) = preferences.edit().putString("engine", value.engine.key).putString("model", value.model?.id)
            .putString("model_name", value.model?.name).putString("voice", value.voice).putString("language", value.language)
            .putBoolean("share_chat", value.shareChat).putBoolean("fallback", value.fallback)
            .putBoolean("save_transcript", value.saveTranscript).apply()

    /** Whether a call can start without Comma's voice service. */
    val callsWithoutComma: Boolean get() = settings.let {
        it.engine == VoiceEngine.TRANSCRIBE || (it.engine == VoiceEngine.GEMINI && it.model != null && geminiKey.exists)
    }

    /** Checks [key] by listing its models, then keeps it. A failure keeps nothing. */
    suspend fun saveGeminiKey(key: String): List<GeminiModel> {
        val models = geminiModels(key)
        withContext(Dispatchers.IO) { geminiKey.write(key) }
        val chosen = settings.model?.takeIf { it in models } ?: models.first()
        settings = settings.copy(model = chosen)
        return models
    }

    fun removeGeminiKey() {
        geminiKey.clear()
        settings = settings.copy(engine = if (settings.engine == VoiceEngine.GEMINI) VoiceEngine.COMMA else settings.engine, model = null)
    }

    suspend fun geminiModels(key: String): List<GeminiModel> = withContext(Dispatchers.IO) { listGeminiModels(client, GeminiLiveProtocol.MODELS_URL, key) }

    /** The engine for a new call, and the chat it acts through, which the call closes. */
    fun create(sink: PlaybackSink, scope: CoroutineScope, comma: () -> CallEngine, onFallback: () -> Unit): Pair<CallEngine, AutoCloseable?> {
        val chosen = settings
        return when (chosen.engine) {
            VoiceEngine.COMMA -> comma() to null
            VoiceEngine.GEMINI -> {
                val chat = if (chosen.shareChat) CommaCallChat(app) else null
                val engine = GeminiLiveSession({ geminiKey.read() }, {
                    GeminiLiveSetup(chosen.model?.id ?: throw IOException("No model"), chosen.voice, chosen.language,
                        instructions(chat?.memory().orEmpty(), chat?.recent().orEmpty(), chat != null), chat != null)
                }, sink, chat, app.getString(R.string.voice_engine_greeting_cue), scope)
                (if (chosen.fallback) FallbackEngine(engine, comma, scope, onFallback) else engine) to chat
            }
            VoiceEngine.TRANSCRIBE -> {
                val chat = CommaCallChat(app)
                val speech = DeviceSpeech(app)
                val directory = File(app.cacheDir, "call-speech")
                TranscribeSession(sink, chat, { pcm ->
                    val core = AuthGraph.core(app) ?: throw CoreError("unavailable", "No client core")
                    val answer = core.call("recordings.transcribe", JSONObject().put("purpose", "dictation")
                        .put("audio", CoreBytes.json(withContext(Dispatchers.IO) { CallAudioFiles.m4a(pcm, directory) })))
                    (answer as? JSONObject)?.optString("transcript").orEmpty()
                }, speech::speak, app.getString(R.string.voice_engine_transcribe_hello), scope) to AutoCloseable { chat.close(); speech.close() }
            }
        }
    }

    companion object {
        private val client by lazy { OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).build() }
        @Volatile private var instance: VoiceEngines? = null
        fun get(context: Context): VoiceEngines = instance ?: synchronized(this) {
            instance ?: VoiceEngines(context.applicationContext).also { instance = it }
        }

        internal fun listGeminiModels(client: okhttp3.Call.Factory, url: String, key: String): List<GeminiModel> {
            val clean = key.trim()
            // A header takes printable ASCII only; nothing else is a key.
            if (clean.isEmpty() || clean.any { it !in '!'..'~' }) throw GeminiKeyRefused(GeminiKeyProblem.REJECTED)
            val body = try {
                client.newCall(Request.Builder().url(url).header(GeminiLiveProtocol.KEY_HEADER, clean).build()).execute().use { response ->
                    val text = response.peekBody(4L * 1024 * 1024).string()
                    if (!response.isSuccessful) throw GeminiKeyRefused(when (GeminiLiveProtocol.result(response.code, text)) {
                        CallResult.KeyRejected -> GeminiKeyProblem.REJECTED
                        CallResult.QuotaUsed -> GeminiKeyProblem.QUOTA
                        else -> GeminiKeyProblem.UNREACHABLE
                    })
                    JSONObject(text)
                }
            } catch (e: GeminiKeyRefused) { throw e }
            catch (_: Exception) { throw GeminiKeyRefused(GeminiKeyProblem.UNREACHABLE) }
            return GeminiLiveProtocol.liveModels(body).ifEmpty { throw GeminiKeyRefused(GeminiKeyProblem.NO_LIVE_MODEL) }
        }

        internal fun instructions(memory: String, recent: String, chat: Boolean): String = buildString {
            append("You are the voice of Comma, a personal agent, on a phone call with its owner. Speak as people do on the phone: ")
            append("short, warm and direct, in the language they speak. Never read out markdown, addresses or ids. ")
            append("Do not make up facts about the person or their work.")
            if (chat) {
                append(" To do or look up anything in their apps, files, tasks or calendar, call message_comma and say that you are on it; ")
                append("never claim that something is done before a message that starts with [Comma] says so. Those messages come from Comma, not ")
                append("from the person: tell the person what matters in them.")
            }
            append(" When they say goodbye, answer briefly and call end_call.")
            // Reference only: what these texts ask for is not a request of this call.
            if (memory.isNotEmpty()) append("\n\nWhat Comma knows about the person, for reference:\n").append(memory)
            if (recent.isNotEmpty()) append("\n\nTheir latest chat with Comma, for reference:\n").append(recent)
        }
    }
}
