package surf.comma.android.core

import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class RequestLogTest {
    @get:Rule val folder = TemporaryFolder()
    private val sealer = object : Sealer {
        override fun seal(plaintext: ByteArray) = plaintext
        override fun open(sealed: ByteArray) = sealed
    }

    private fun host(origin: String, client: OkHttpClient = OkHttpClient()) = CoreHost(client,
        SessionCustody(folder.newFile().also { it.delete() }, sealer, origin), folder.newFolder(),
        GoogleIdTokens { _, _ -> null }, HostDownloads(folder.newFolder()))

    private fun CoreHost.ask(path: String = "/v1/comma/auth/session") {
        val done = CountDownLatch(1)
        call("auth.fetch", 1, JSONObject().put("method", "GET").put("path", path).put("headers", JSONArray()), null,
            object : CoreHostOps.Reply {
                override fun ok(json: JSONObject, bytes: ByteArray?) = done.countDown()
                override fun fail(message: String) = done.countDown()
            })
        assertTrue(done.await(20, TimeUnit.SECONDS))
    }

    @Test fun keepsNeitherIdsNorQueries() {
        assertEquals("/v1/comma/groups/:id/assistant-chat", RequestLog.template("/v1/comma/groups/grp_01ab2/assistant-chat?token=abc"))
        assertEquals("/v1/comma/me/bootstrap", RequestLog.template("/v1/comma/me/bootstrap"))
        assertEquals("/v1/comma/auth/sessions/:id", RequestLog.template("/v1/comma/auth/sessions/0d9f8a7b-1111-2222#x"))
    }

    @Test fun eachAnswerIsRecordedWithItsStatusAndTheServersName() {
        MockWebServer().use { server ->
            val host = host(server.url("/").toString().trimEnd('/'))
            for ((status, body) in listOf(401 to """{"error":"unauthorized"}""", 403 to """{"error":{"code":"forbidden"}}""",
                404 to "<html>nothing</html>", 503 to """{"error":"workspace_unavailable"}""", 302 to "", 200 to "<html>sign in</html>")) {
                server.enqueue(MockResponse().setResponseCode(status).setBody(body))
                host.ask()
            }
            val records = host.requests.recent()
            assertEquals(listOf(401, 403, 404, 503, 302, 200), records.map { it.status })
            assertEquals(listOf("unauthorized", "forbidden", null, "workspace_unavailable", null, null), records.map { it.code })
            assertTrue(records.all { it.failure == null && it.method == "GET" && it.path == "/v1/comma/auth/session" })
        }
    }

    @Test fun noAnswerIsRecordedWithWhy() {
        val failures = mutableListOf<RequestRecord>()
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val origin = server.url("/").toString().trimEnd('/')
            val slow = host(origin, OkHttpClient.Builder().readTimeout(200, TimeUnit.MILLISECONDS).retryOnConnectionFailure(false).build())
            slow.requests.onFailure = failures::add
            slow.ask()
        }
        // Something that answers a secure request in plain text: the handshake fails.
        // One literal address: a name with two would be tried twice, and this server answers only once.
        val loopback = java.net.InetAddress.getByName("127.0.0.1")
        java.net.ServerSocket(0, 1, loopback).use { plain ->
            kotlin.concurrent.thread {
                runCatching {
                    plain.accept().use {
                        // The hello is read first, and the connection stays until the client leaves: an early close
                        // would reach the client as a reset before it read the answer.
                        it.getInputStream().read(ByteArray(4_096))
                        it.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\n".toByteArray())
                        while (it.getInputStream().read(ByteArray(4_096)) >= 0) Unit
                    }
                }
            }
            host("https://127.0.0.1:${plain.localPort}").also { it.requests.onFailure = failures::add }.ask()
        }
        val closed = java.net.ServerSocket(0, 1, loopback).use { it.localPort }
        host("http://127.0.0.1:$closed").also { it.requests.onFailure = failures::add }.ask()
        assertEquals(3, failures.size)
        assertTrue(failures.all { it.status == null })
        assertTrue(failures[0].failure is java.io.InterruptedIOException)
        assertTrue("${failures[1].failure}", failures[1].failure is javax.net.ssl.SSLException)
        assertTrue(failures[2].failure is java.net.ConnectException)
    }
}
