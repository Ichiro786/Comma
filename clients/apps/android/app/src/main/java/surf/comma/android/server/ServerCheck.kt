package surf.comma.android.server

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlin.coroutines.resume

/** Why a part of a server cannot be used. */
internal enum class ServerFault {
    /** The name is not in DNS. */
    DNS,
    /** The connection is not trusted: a wrong, expired or missing certificate. */
    TLS,
    /** Nothing answered in time. */
    UNREACHABLE,
    /** It answered that it is failing. */
    DOWN,
    /** Something in front of it asks for its own sign-in. */
    REFUSED,
    /** It sends visitors to another address. */
    REDIRECTED,
    /** Something answers there that is not this part of Comma. */
    NOT_COMMA,
}

/** [status] is the HTTP answer behind the fault, if there was one. */
internal data class PartFault(val fault: ServerFault, val status: Int? = null)

/** What a check found: a fault for each part that failed, and the ways to sign in the API offered. */
internal data class ServerReport(val faults: Map<ServerPart, PartFault>, val email: Boolean, val google: GoogleOffer) {
    /** The app itself uses the web app's address and the API; Admin and Salix only tell whether the set is complete. */
    val usable: Boolean get() = ServerPart.WEB !in faults && ServerPart.API !in faults
}

internal enum class GoogleOffer { READY, NOT_SET_UP, UNKNOWN }

/**
 * Asks each part of a server whether it is that part of Comma. It sends no account data and follows no redirect: what
 * answers must be at the address that was typed. One check is at most six small requests, made only when asked for.
 */
internal class ServerCheck(client: OkHttpClient = OkHttpClient()) {
    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS).build()

    /** Checks every part at once and tells [onPart] each result as it lands (null for a part that is right). */
    suspend fun run(address: ServerAddress, onPart: (ServerPart, PartFault?) -> Unit = { _, _ -> }): ServerReport = coroutineScope {
        val faults = ServerPart.entries.map { part ->
            async { part to check(part, address.origin(part)).also { onPart(part, it) } }
        }.awaitAll().mapNotNull { (part, fault) -> fault?.let { part to it } }.toMap()
        if (ServerPart.API in faults) return@coroutineScope ServerReport(faults, email = false, GoogleOffer.UNKNOWN)
        val email = async { emailOffered(address.api) }
        val google = async { googleOffered(address.api) }
        ServerReport(faults, email.await(), google.await())
    }

    /** Whether [server] answers as Comma's API: the test of the connection in use. */
    suspend fun api(server: CommaServer): PartFault? = check(ServerPart.API, server.api)

    private suspend fun check(part: ServerPart, origin: String): PartFault? = when (part) {
        ServerPart.WEB -> ask(get(origin, "/")).fault { it.html }
        ServerPart.ADMIN -> ask(get(origin, "/health")).fault { it.html || it.healthy }
        ServerPart.SALIX -> ask(get(origin, "/health")).fault { it.healthy }
        // Being up is not enough: other services are too. The endpoint the app signs in at refuses a caller without a
        // session in Comma's own words.
        ServerPart.API -> ask(get(origin, "/v1/comma/auth/session")).let { answer ->
            // A 401 in other words is another service's, not a sign-in in front of this one.
            if (answer is Answer.Replied && answer.status == 401 && answer.error != null && answer.error != "unauthorized") {
                PartFault(ServerFault.NOT_COMMA, answer.status)
            } else answer.fault { it.status == 401 && it.error == "unauthorized" }
        }
    }

    /** An empty address sends no mail; a server that offers email codes says the address is wrong. */
    private suspend fun emailOffered(api: String): Boolean =
        (ask(post(api, "/v1/comma/auth/email/login", JSONObject().put("email", "").put("platform", "android"))) as? Answer.Replied)
            ?.error == "invalid_email"

    /** Whether [server] takes this app's Google sign-in. */
    suspend fun google(server: CommaServer): GoogleOffer = googleOffered(server.api)

    private suspend fun googleOffered(api: String): GoogleOffer {
        val answer = ask(post(api, "/v1/comma/auth/google/attempt", JSONObject().put("platform", "android"))) as? Answer.Replied
        return when {
            answer?.status == 200 -> GoogleOffer.READY
            answer?.error == "google_not_configured" -> GoogleOffer.NOT_SET_UP
            else -> GoogleOffer.UNKNOWN
        }
    }

    private fun get(origin: String, path: String) = Request.Builder().url(origin + path).header(TRANSPORT, "bearer").build()
    private fun post(origin: String, path: String, body: JSONObject) = Request.Builder().url(origin + path).header(TRANSPORT, "bearer")
        .post(body.toString().toRequestBody("application/json".toMediaType())).build()

    private sealed interface Answer {
        class Failed(val fault: ServerFault) : Answer
        class Replied(val status: Int, type: String, body: String) : Answer {
            val html = status == 200 && type.startsWith("text/html")
            private val json = if (type.startsWith("application/json")) runCatching { JSONObject(body) }.getOrNull() else null
            val healthy = status == 200 && json?.optString("status") == "ok"
            val error: String? = json?.optString("error")?.takeIf { it.isNotEmpty() }
        }
    }

    private fun Answer.fault(right: (Answer.Replied) -> Boolean): PartFault? = when (this) {
        is Answer.Failed -> PartFault(fault)
        is Answer.Replied -> when {
            right(this) -> null
            status in 300..399 -> PartFault(ServerFault.REDIRECTED, status)
            status in 500..599 -> PartFault(ServerFault.DOWN, status)
            status == 401 || status == 403 || status == 407 -> PartFault(ServerFault.REFUSED, status)
            else -> PartFault(ServerFault.NOT_COMMA, status)
        }
    }

    private suspend fun ask(request: Request): Answer = suspendCancellableCoroutine { waiting ->
        val call = client.newCall(request)
        waiting.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = waiting.resume(Answer.Failed(kind(e)))
            override fun onResponse(call: Call, response: Response) {
                val answer = try {
                    response.use { Answer.Replied(it.code, it.header("Content-Type").orEmpty().lowercase(), it.peekBody(BODY_LIMIT).string()) }
                } catch (e: IOException) {
                    Answer.Failed(kind(e))
                }
                waiting.resume(answer)
            }
        })
    }

    private fun kind(error: IOException): ServerFault = when {
        generateSequence<Throwable>(error) { it.cause }.take(CAUSES).any { it is UnknownHostException } -> ServerFault.DNS
        generateSequence<Throwable>(error) { it.cause }.take(CAUSES).any { it is SSLException || it is CertificateException } -> ServerFault.TLS
        else -> ServerFault.UNREACHABLE
    }

    private companion object {
        const val TRANSPORT = "x-comma-session-transport"
        const val TIMEOUT_SECONDS = 12L
        const val BODY_LIMIT = 16L * 1024
        const val CAUSES = 6
    }
}
