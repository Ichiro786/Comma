package surf.comma.android.server

import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import java.io.IOException

/** A self-hosted Comma on `example.org`, answering in the words the real server uses. [answers] replaces single ones. */
internal class FakeServer(private val googleReady: Boolean = false) : Interceptor {
    class Reply(val status: Int, val body: String, val type: String = "application/json")

    /** By host + path; a reply, or the network failure to throw. */
    val answers = HashMap<String, Any>()
    val asked = java.util.Collections.synchronizedList(ArrayList<Request>())
    val client: OkHttpClient = OkHttpClient.Builder().addInterceptor(this).build()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        asked += request
        val at = request.url.host + request.url.encodedPath
        val answer = answers[at] ?: answers[request.url.host] ?: usual(request)
        if (answer is IOException) throw answer
        answer as Reply
        return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(answer.status).message("")
            .header("Content-Type", answer.type).body(answer.body.toResponseBody(answer.type.toMediaType())).build()
    }

    private fun usual(request: Request): Reply {
        val body = request.body?.let { Buffer().also(it::writeTo).readUtf8() }.orEmpty()
        return when (request.url.host + request.url.encodedPath) {
            "comma.example.org/" -> Reply(200, "<!doctype html><title>Comma</title>", "text/html")
            "api.example.org/health", "salix.example.org/health" -> Reply(200, """{"status":"ok"}""")
            "admin.example.org/health" -> Reply(200, "<!doctype html>", "text/html")
            "api.example.org/v1/comma/auth/session" ->
                if (request.header("x-comma-session-transport") == "bearer") Reply(401, """{"error":"unauthorized"}""")
                else Reply(400, """{"error":"invalid_session_transport"}""")
            "api.example.org/v1/comma/auth/email/login" ->
                if ("\"email\":\"\"" in body) Reply(400, """{"error":"invalid_email"}""") else Reply(200, "{}")
            "api.example.org/v1/comma/auth/google/attempt" ->
                if (googleReady) Reply(200, """{"attempt_id":"a","client_id":"c","nonce":"n"}""")
                else Reply(503, """{"error":"google_not_configured"}""")
            else -> Reply(404, "not found", "text/plain")
        }
    }
}
