package surf.comma.android.notify

import surf.comma.android.core.CoreApi
import surf.comma.android.core.TopicValue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class BackgroundCheckTest {
    private var unread = JSONObject()
    private var requests = JSONArray()
    private var listFailed = false

    private val core = object : CoreApi {
        override suspend fun call(name: String, params: JSONObject): Any? = unread
        override fun <T> subscribe(topic: JSONObject, read: (Any?) -> T): Flow<TopicValue<T>> = flowOf(
            TopicValue.Value(read(JSONObject().put("requests", requests).put("loading", false)
                .put("error", listFailed))))
    }

    private val shown = mutableListOf<String>()
    private var replyShowing = false
    private val poster = object : CheckPoster {
        override fun replyShowing(accountTag: String, conversationId: String) = replyShowing
        override fun post(notice: ReplyNotice) { shown += "reply ${notice.entryKey} ${notice.body}" }
        override fun cancelReply(accountTag: String, conversationId: String) { shown += "read" }
        override fun postRequest(notice: RequestNotice) { shown += "request ${notice.request.id}" }
        override fun cancelRequest(accountTag: String, conversationId: String, requestId: String) {
            shown += "ended $requestId"
        }
    }

    private val memory = object : CheckMemory {
        val replies = HashMap<String, String>()
        val told = HashMap<String, Set<String>>()
        override fun reply(chat: String) = replies[chat]
        override fun setReply(chat: String, messageId: String) { replies[chat] = messageId }
        override fun requests(chat: String) = told[chat].orEmpty()
        override fun setRequests(chat: String, ids: Set<String>) { told[chat] = ids }
    }

    private val check = BackgroundCheck(core, poster, memory, { "Comma" to "$it new" }, clock = { 1_000 })

    private fun unread(count: Int, latest: String?, chat: String = CHAT) = JSONObject()
        .put("conversationId", chat).put("unreadCount", count).put("latestMessageId", latest ?: JSONObject.NULL)

    private fun request(id: String, status: String = "pending", expiresAt: Long? = null) = JSONObject()
        .put("id", id).put("type", "unknown").put("requestType", "test_kind").put("status", status)
        .apply { expiresAt?.let { put("expiresAt", it) } }

    @Test
    fun anUnreadReplyIsToldOnce() = runTest {
        unread = unread(2, "msg_test_2")
        check.run(scope())
        check.run(scope())
        assertEquals(listOf("reply m:msg_test_2 2 new"), shown)
    }

    @Test
    fun aReplyAlreadyOnTheShadeIsNotReplacedByACount() = runTest {
        unread = unread(1, "msg_test_2")
        replyShowing = true
        check.run(scope())
        replyShowing = false
        check.run(scope())
        assertEquals(emptyList<String>(), shown)
    }

    @Test
    fun aReadElsewhereRemovesTheNotificationAndAnotherChatsCountIsIgnored() = runTest {
        unread = unread(0, "msg_test_2")
        check.run(scope())
        unread = unread(3, "msg_test_3", chat = "cnv_test_other")
        check.run(scope())
        assertEquals(listOf("read"), shown)
    }

    @Test
    fun onlyRequestsThatStillWaitAreToldAndAnEndedOneIsRemoved() = runTest {
        requests = JSONArray().put(request("req_test_open")).put(request("req_test_done", status = "completed"))
            .put(request("req_test_late", expiresAt = 900))
        check.run(scope())
        check.run(scope())
        requests = JSONArray().put(request("req_test_open", status = "completed"))
        check.run(scope())
        assertEquals(listOf("request req_test_open", "ended req_test_open"), shown)
    }

    @Test
    fun aListThatFailedEndsNothing() = runTest {
        requests = JSONArray().put(request("req_test_open"))
        check.run(scope())
        requests = JSONArray()
        listFailed = true
        check.run(scope())
        assertEquals(listOf("request req_test_open"), shown)
    }
}
