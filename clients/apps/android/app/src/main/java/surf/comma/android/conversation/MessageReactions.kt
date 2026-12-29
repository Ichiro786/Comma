package surf.comma.android.conversation

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import surf.comma.android.server.Servers

/** The account's reaction to one message: [emoji] now, and [told], what the Agent last heard of it. */
data class MessageReaction(
    val messageId: String,
    val emoji: String?,
    val told: String?,
    /** Whether an Agent wrote the message. */
    val agent: Boolean,
    val excerpt: String,
) {
    /** The Agent has not heard of it as it is now. */
    val untold: Boolean get() = emoji != told
}

/**
 * The account's reactions to messages, kept on this device: the server has nowhere for them yet, so other devices do
 * not show them. The Agent hears of the changes with the account's next message ([untold], then [markTold]): a
 * reaction alone starts no turn.
 */
class MessageReactions(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(
        Servers.preferences(context, "message_reactions"))

    private val mutableVersion = MutableStateFlow(0)
    /** Moves on with every change. */
    val version: StateFlow<Int> = mutableVersion
    private val loaded = HashMap<String, Map<String, MessageReaction>>()

    /** The reactions of [conversationId] for [accountId], by message id, oldest first. */
    @Synchronized
    fun of(accountId: String, conversationId: String): Map<String, MessageReaction> =
        loaded.getOrPut(key(accountId, conversationId)) { read(key(accountId, conversationId)) }

    /** Reacts with [emoji], in place of any reaction before; null takes the reaction back. */
    @Synchronized
    fun set(accountId: String, conversationId: String, messageId: String, emoji: String?, agent: Boolean, excerpt: String) {
        val all = LinkedHashMap(of(accountId, conversationId))
        val told = all.remove(messageId)?.told
        // One taken back before the Agent heard of it never was.
        if (emoji != null || told != null)
            all[messageId] = MessageReaction(messageId, emoji, told, agent, excerpt.take(EXCERPT_CHARS))
        write(key(accountId, conversationId), all)
    }

    /** What the next message tells the Agent, the latest [MAX_TOLD]. */
    fun untold(accountId: String, conversationId: String): List<MessageReaction> =
        of(accountId, conversationId).values.filter { it.untold }.takeLast(MAX_TOLD)

    /** [reactions] went to the Agent; one changed since stays untold. */
    @Synchronized
    fun markTold(accountId: String, conversationId: String, reactions: List<MessageReaction>) {
        if (reactions.isEmpty()) return
        val all = LinkedHashMap(of(accountId, conversationId))
        for (sent in reactions) {
            val now = all[sent.messageId] ?: continue
            if (now.emoji == null && sent.emoji == null) all.remove(sent.messageId)
            else all[sent.messageId] = now.copy(told = sent.emoji)
        }
        write(key(accountId, conversationId), all)
    }

    private fun key(accountId: String, conversationId: String) = "$accountId/$conversationId"

    private fun read(key: String): Map<String, MessageReaction> {
        val array = runCatching { JSONArray(prefs.getString(key, null) ?: return emptyMap()) }.getOrNull() ?: return emptyMap()
        val out = LinkedHashMap<String, MessageReaction>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val id = item.string("id") ?: continue
            out[id] = MessageReaction(id, item.string("emoji"), item.string("told"), item.optBoolean("agent"), item.optString("excerpt"))
        }
        return out
    }

    private fun write(key: String, all: Map<String, MessageReaction>) {
        val kept = all.entries.toList().takeLast(MAX_PER_CONVERSATION).associateTo(LinkedHashMap()) { it.key to it.value }
        loaded[key] = kept
        prefs.edit {
            if (kept.isEmpty()) remove(key) else putString(key, JSONArray(kept.values.map {
                JSONObject().put("id", it.messageId).put("emoji", it.emoji).put("told", it.told)
                    .put("agent", it.agent).put("excerpt", it.excerpt)
            }).toString())
        }
        mutableVersion.value++
    }

    companion object {
        private const val MAX_PER_CONVERSATION = 500
        private const val EXCERPT_CHARS = 160
        /** As many as the core takes with one message. */
        private const val MAX_TOLD = 20
        @Volatile private var shared: MessageReactions? = null

        /** The process's one store: the chat and its Tasks change it alike. */
        fun get(context: Context): MessageReactions = shared ?: synchronized(this) {
            shared ?: MessageReactions(context).also { shared = it }
        }
    }
}
