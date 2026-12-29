package surf.comma.android.voice

import android.content.Context
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import surf.comma.android.auth.AuthGraph
import surf.comma.android.conversation.ChatMessage
import surf.comma.android.conversation.ChatRole
import surf.comma.android.conversation.ChatView
import surf.comma.android.conversation.ConversationGraph
import surf.comma.android.conversation.ConversationState
import surf.comma.android.conversation.MessagePart
import surf.comma.android.conversation.TimelineEntry

/** The person's chat with Comma, as a call reads it and acts through it. */
internal interface CallChat : AutoCloseable {
    /** The latest messages, the oldest first, one a line, bounded. */
    suspend fun recent(): String
    /** What Comma keeps about the person, one a line, bounded; empty when memory is off. */
    suspend fun memory(): String
    /** Sends [text] as the person. False when it was refused. */
    suspend fun send(text: String): Boolean
    /** Each answer of Comma's that arrives after the call first sent something. */
    val replies: Flow<String>
}

/** [CallChat] over a view of the main chat of its own, shown to the client core for as long as the call lasts. */
internal class CommaCallChat(private val context: Context) : CallChat {
    private val view: ChatView = ConversationGraph.create(context, AuthGraph.get(context)).apply {
        start()
        setHold(ChatView.Hold.REPLY, true)
    }
    @Volatile private var seen: Set<String>? = null

    private suspend fun loaded(): ConversationState? = withTimeoutOrNull(LOAD_MILLIS) {
        view.state.first { it.conversationId != null && it.timeline.isNotEmpty() }
    } ?: view.state.value.takeIf { it.conversationId != null }

    override suspend fun recent(): String = loaded()?.let { lines(messages(it)) }.orEmpty()

    override suspend fun memory(): String {
        val group = loaded()?.groupId ?: return ""
        val json = runCatching {
            withTimeoutOrNull(LOAD_MILLIS) { AuthGraph.core(context)?.call("standingMemory.read", JSONObject().put("group", group)) }
        }.getOrNull() as? JSONObject ?: return ""
        if (!json.optBoolean("enabled")) return ""
        val statements = json.optJSONArray("statements") ?: return ""
        return (0 until statements.length()).mapNotNull { statements.optJSONObject(it)?.optString("text")?.takeIf(String::isNotBlank) }
            .joinToString("\n") { "- $it" }.take(MAX_CONTEXT_CHARS)
    }

    override suspend fun send(text: String): Boolean {
        val state = loaded() ?: return false
        if (seen == null) seen = messages(state).mapTo(HashSet()) { it.messageId }
        return view.send(text, consumeDraft = false) != null
    }

    override val replies: Flow<String> = flow {
        view.state.collect { state ->
            val known = seen ?: return@collect
            val fresh = messages(state).filter { it.messageId !in known }
            if (fresh.isEmpty()) return@collect
            seen = known + fresh.map { it.messageId }
            fresh.filter { it.role == ChatRole.ASSISTANT }.mapNotNull(::words).forEach { emit(it) }
        }
    }

    override fun close() = view.close()

    companion object {
        private const val LOAD_MILLIS = 4_000L
        private const val MAX_MESSAGES = 20
        private const val MAX_MESSAGE_CHARS = 600
        const val MAX_CONTEXT_CHARS = 6_000

        private fun messages(state: ConversationState) = state.timeline.mapNotNull { (it as? TimelineEntry.Message)?.message }

        internal fun words(message: ChatMessage): String? =
            message.parts.filterIsInstance<MessagePart.Text>().joinToString("\n") { it.text }.trim().takeIf(String::isNotEmpty)

        internal fun lines(messages: List<ChatMessage>): String = messages.takeLast(MAX_MESSAGES).mapNotNull { message ->
            words(message)?.let { (if (message.role == ChatRole.USER) "Person: " else "Comma: ") + it.take(MAX_MESSAGE_CHARS) }
        }.joinToString("\n").takeLast(MAX_CONTEXT_CHARS)
    }
}

/** What was said in one call, kept in memory until it ends. */
internal class CallTranscript {
    private val lines = mutableListOf<Pair<String, String>>()

    @Synchronized fun add(line: VoiceMessage.Transcript) {
        if (line.final && line.text.isNotBlank() && lines.size < MAX_LINES) lines += line.role to line.text.trim()
    }

    @Synchronized fun text(you: String, assistant: String): String =
        lines.joinToString("\n") { (role, text) -> "${if (role == "user") you else assistant}: $text" }

    private companion object { const val MAX_LINES = 1_000 }
}
