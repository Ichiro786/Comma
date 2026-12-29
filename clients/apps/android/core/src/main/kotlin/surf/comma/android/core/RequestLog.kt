package surf.comma.android.core

import okhttp3.Response
import org.json.JSONObject

/**
 * What became of one request, with nothing of the person's in it: no headers, no bodies, no query, and ids cut out of
 * the path. [status] is null when there was no answer, and [failure] says why. [code] is the server's own name for a
 * refusal (`workspace_unavailable`).
 */
data class RequestRecord(
    val atMillis: Long,
    val method: String,
    val path: String,
    val status: Int?,
    val code: String?,
    val failure: Throwable?,
    val durationMillis: Long,
) {
    val summary: String get() = listOfNotNull(method, path, status?.toString() ?: failure?.javaClass?.simpleName,
        code, "$durationMillis ms").joinToString(" ")
}

/** The last requests of the core, so that a failure can be named after the fact. Held in memory only. */
class RequestLog(private val nowMillis: () -> Long = System::currentTimeMillis) {
    private val records = ArrayDeque<RequestRecord>()

    /** Told of each request that failed, for the system log. */
    @Volatile var onFailure: (RequestRecord) -> Unit = {}

    fun recent(): List<RequestRecord> = synchronized(records) { records.toList() }

    internal fun answered(method: String, path: String, response: Response, startedMillis: Long) =
        add(method, path, response.code, if (response.code >= 400) codeOf(response) else null, null, startedMillis)

    internal fun failed(method: String, path: String, failure: Throwable, startedMillis: Long) =
        add(method, path, null, null, failure, startedMillis)

    fun add(method: String, path: String, status: Int?, code: String?, failure: Throwable?, startedMillis: Long) {
        val now = nowMillis()
        val record = RequestRecord(now, method, template(path), status, code, failure, (now - startedMillis).coerceAtLeast(0))
        synchronized(records) {
            records.addLast(record)
            while (records.size > KEPT) records.removeFirst()
        }
        if (failure != null || status == null || status >= 400) onFailure(record)
    }

    private fun codeOf(response: Response): String? = runCatching {
        val error = JSONObject(response.peekBody(PEEK).string()).opt("error")
        (if (error is JSONObject) error.optString("code") else error as? String)?.takeIf { CODE.matches(it) }
    }.getOrNull()

    companion object {
        private const val KEPT = 40
        private const val PEEK = 2_048L
        private val CODE = Regex("[a-z][a-z0-9_]{0,63}")
        /** A word of a route: anything else in a path names a thing of the account's. */
        private val WORD = Regex("v1|[a-z][a-z-]{0,31}")

        fun template(path: String): String = path.substringBefore('?').substringBefore('#')
            .split('/').joinToString("/") { if (it.isEmpty() || WORD.matches(it)) it else ":id" }
    }
}
