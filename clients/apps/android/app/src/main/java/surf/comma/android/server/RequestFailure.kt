package surf.comma.android.server

import surf.comma.android.core.RequestRecord
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException

/** What went wrong with a request, as far as the request itself can tell. */
internal enum class FailureKind {
    DNS, TLS, TIMEOUT, REFUSED, NO_ANSWER,
    /** The server answered; these are its answers, not a server out of reach. */
    SIGN_IN, REJECTED, SERVER, REDIRECT, UNEXPECTED,
    /** An answer began and broke off: the live connection after a request that worked. */
    STREAM,
}

internal data class RequestFailure(val kind: FailureKind, val record: RequestRecord)

/** Names why the app is showing that it cannot open a chat, from the requests the core made. */
internal object RequestFailures {
    private const val SESSION = "/v1/comma/auth/session"
    /** What opening the account's chat asks, in order. */
    private val OPENING = setOf(SESSION, "/v1/comma/me/bootstrap", "/v1/comma/workspaces", "/v1/comma/groups/:id/assistant-chat")

    /**
     * Why the last try at opening the chat failed; null when nothing it asked explains it. [answered] says the app
     * was told the server had answered wrongly, so that even a good status of the session check is the cause.
     */
    fun opening(records: List<RequestRecord>, answered: Boolean): RequestFailure? {
        val last = records.lastOrNull { it.path in OPENING } ?: return null
        val failure = of(last) ?: return null
        // The session check succeeding explains nothing: what failed after it was never asked.
        return failure.takeUnless { it.kind == FailureKind.UNEXPECTED && last.path == SESSION && !answered }
    }

    /** The last request that failed, whatever it asked. */
    fun latest(records: List<RequestRecord>): RequestFailure? =
        records.lastOrNull { it.failure != null || (it.status ?: 0) >= 400 }?.let(::of)

    /** Null for an answer that is no failure: the server still setting up (202) or nothing changed (304). */
    fun of(record: RequestRecord): RequestFailure? {
        val error = record.failure
        val status = record.status
        val kind = when {
            error != null && status != null -> FailureKind.STREAM
            error != null -> {
                val causes = generateSequence(error) { it.cause }.take(8).toList()
                when {
                    causes.any { it is UnknownHostException } -> FailureKind.DNS
                    causes.any { it is SSLException || it is CertificateException } -> FailureKind.TLS
                    causes.any { it is InterruptedIOException } -> FailureKind.TIMEOUT
                    causes.any { it is ConnectException && it.message.orEmpty().contains("refused", ignoreCase = true) } -> FailureKind.REFUSED
                    else -> FailureKind.NO_ANSWER
                }
            }
            status == null -> FailureKind.NO_ANSWER
            status == 202 || status == 304 -> return null
            status == 401 || status == 403 -> FailureKind.SIGN_IN
            status in 300..399 -> FailureKind.REDIRECT
            status in 500..599 -> FailureKind.SERVER
            status >= 400 -> FailureKind.REJECTED
            else -> FailureKind.UNEXPECTED
        }
        return RequestFailure(kind, record)
    }
}
