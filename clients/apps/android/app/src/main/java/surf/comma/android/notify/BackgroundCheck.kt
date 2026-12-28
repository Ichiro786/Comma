package surf.comma.android.notify

import android.content.Context
import org.json.JSONObject
import surf.comma.android.auth.ConversationScope
import surf.comma.android.conversation.AgentRequest
import surf.comma.android.conversation.AgentRequestStatus
import surf.comma.android.core.CoreApi
import surf.comma.android.core.CoreError
import surf.comma.android.core.TopicValue
import surf.comma.android.server.Servers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** A request waiting for the person in the main chat, as its notification needs it. */
internal data class RequestNotice(
    val accountId: String,
    val conversationId: String,
    val workspaceId: String,
    val request: AgentRequest,
)

/** What a background check shows. */
internal interface CheckPoster {
    /** A reply notification of the conversation is on the shade: it says more than a count would. */
    fun replyShowing(accountTag: String, conversationId: String): Boolean
    fun post(notice: ReplyNotice)
    fun cancelReply(accountTag: String, conversationId: String)
    fun postRequest(notice: RequestNotice)
    fun cancelRequest(accountTag: String, conversationId: String, requestId: String)
}

/** What was already told, per account's conversation, so a check never repeats itself. */
internal interface CheckMemory {
    fun reply(chat: String): String?
    fun setReply(chat: String, messageId: String)
    fun requests(chat: String): Set<String>
    fun setRequests(chat: String, ids: Set<String>)
}

internal class SharedCheckMemory(context: Context) : CheckMemory {
    private val prefs = Servers.preferences(context, "background_check")
    override fun reply(chat: String): String? = prefs.getString("reply.$chat", null)
    override fun setReply(chat: String, messageId: String) {
        prefs.edit().putString("reply.$chat", messageId).apply()
    }
    override fun requests(chat: String): Set<String> =
        prefs.getStringSet("requests.$chat", null)?.toSet().orEmpty()
    override fun setRequests(chat: String, ids: Set<String>) {
        prefs.edit().putStringSet("requests.$chat", ids).apply()
    }
}

/**
 * One look for what reached the main chat while the app was closed: unread replies and requests that wait for an
 * answer. It is one read and one topic for one conversation, however many the account has.
 */
internal class BackgroundCheck(
    private val core: CoreApi,
    private val poster: CheckPoster,
    private val memory: CheckMemory,
    /** The words for [count] unread replies: title and body. */
    private val words: (count: Int) -> Pair<String, String>,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun run(scope: ConversationScope) {
        replies(scope)
        requests(scope)
    }

    private suspend fun replies(scope: ConversationScope) {
        val answer = try {
            core.call("notifications.routerUnread", JSONObject().put("group", scope.groupId)) as? JSONObject
        } catch (_: CoreError) {
            null
        } ?: return
        if (answer.text("conversationId") != scope.conversationId) return
        val tag = accountTag(scope.accountId)
        val chat = replyTag(tag, scope.conversationId)
        if (answer.optInt("unreadCount") <= 0) {
            // Read on another device.
            poster.cancelReply(tag, scope.conversationId)
            return
        }
        val latest = answer.text("latestMessageId") ?: return
        if (latest == memory.reply(chat)) return
        if (!poster.replyShowing(tag, scope.conversationId)) {
            val (title, body) = words(answer.optInt("unreadCount"))
            poster.post(ReplyNotice(scope.accountId, scope.conversationId, title, body, "m:$latest",
                answer.text("latestThreadRootMessageId"), scope.workspaceId))
        }
        memory.setReply(chat, latest)
    }

    private suspend fun requests(scope: ConversationScope) {
        val topic = JSONObject().put("topic", "agentRequests").put("group", scope.groupId)
            .put("conversation", scope.conversationId)
        val value = withTimeoutOrNull(REQUESTS_WAIT_MILLIS) {
            core.subscribe(topic) { it as? JSONObject }.first {
                it is TopicValue.Failed || (it as TopicValue.Value).value?.optBoolean("loading") == false
            }
        }
        val json = (value as? TopicValue.Value)?.value ?: return
        // A list that could not be read says nothing about what ended.
        if (json.optBoolean("error")) return
        val now = clock()
        val waiting = AgentRequest.list(json).filter {
            it.status == AgentRequestStatus.PENDING && it.expiresAt?.let { end -> end > now } != false
        }
        val tag = accountTag(scope.accountId)
        val chat = replyTag(tag, scope.conversationId)
        val told = memory.requests(chat)
        val ids = waiting.mapTo(LinkedHashSet()) { it.id }
        for (id in told - ids) poster.cancelRequest(tag, scope.conversationId, id)
        for (request in waiting) {
            if (request.id !in told) {
                poster.postRequest(RequestNotice(scope.accountId, scope.conversationId, scope.workspaceId, request))
            }
        }
        memory.setRequests(chat, ids)
    }

    private fun JSONObject.text(name: String): String? =
        if (isNull(name)) null else optString(name).takeIf { it.isNotEmpty() }

    private companion object {
        const val REQUESTS_WAIT_MILLIS = 20_000L
    }
}
