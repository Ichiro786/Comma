package surf.comma.android.server

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import surf.comma.android.auth.AuthGraph
import surf.comma.android.core.RequestRecord
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What a person can paste into a bug report about reaching a server: the server, its addresses, the app, the last
 * check and the last requests. No token, cookie, code, address of theirs or id is in it. In English, for its reader.
 */
internal object ServerDiagnostics {
    private class Check(val atMillis: Long, val web: String, val parts: Map<ServerPart, PartFault?>)

    @Volatile private var lastCheck: Check? = null

    /** A check of a server's parts has ended. Kept in memory, under the server it was of. */
    fun checked(address: ServerAddress, parts: Map<ServerPart, PartFault?>) {
        lastCheck = Check(System.currentTimeMillis(), address.web, LinkedHashMap(parts))
    }

    fun signingSha1(context: Context): String? = runCatching {
        val signer = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            .signingInfo?.apkContentsSigners?.firstOrNull() ?: return null
        MessageDigest.getInstance("SHA-1").digest(signer.toByteArray()).joinToString(":") { "%02X".format(it) }
    }.getOrNull()

    fun text(context: Context, records: List<RequestRecord> = AuthGraph.requests()): String = buildString {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        appendLine("Comma ${info.versionName} (${info.longVersionCode}) ${context.packageName}")
        appendLine("Signing SHA-1: ${signingSha1(context) ?: "unknown"}")
        val server = Servers.current(context)
        appendLine("Server: ${server.host} (${if (server.custom) "own" else "built in"})")
        val address = server.web?.takeIf { server.custom }?.let { (ServerAddress.parse(it) as? ServerAddress.Good)?.address }
        if (address != null) ServerPart.entries.forEach { appendLine("${it.name}: ${address.origin(it)}") }
        else {
            server.web?.let { appendLine("WEB: $it") }
            appendLine("API: ${server.api}")
        }
        val network = context.getSystemService(ConnectivityManager::class.java)?.activeNetwork
        appendLine("Network: ${if (network == null) "none" else "connected"}")
        lastCheck?.let { check ->
            appendLine("Last check of ${check.web}, ${time(check.atMillis)}:")
            check.parts.forEach { (part, fault) ->
                appendLine("  ${part.name}: ${if (fault == null) "ok" else listOfNotNull(fault.fault.name, fault.status).joinToString(" ")}")
            }
        }
        appendLine(if (records.isEmpty()) "Requests: none since the app started" else "Requests to ${server.api}:")
        records.forEach { appendLine("  ${time(it.atMillis)} ${it.summary}") }
    }

    fun copy(context: Context) {
        context.getSystemService(ClipboardManager::class.java)
            ?.setPrimaryClip(ClipData.newPlainText("Comma diagnostics", text(context)))
    }

    private fun time(millis: Long) = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date(millis))
}
