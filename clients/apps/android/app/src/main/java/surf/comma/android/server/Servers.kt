package surf.comma.android.server

import android.content.Context
import android.content.SharedPreferences
import surf.comma.android.BuildConfig
import java.io.File
import java.net.URI

/**
 * The Comma server the app talks to: [api] is the origin every request, stream and sign-in goes to, [web] the origin
 * of its web app, whose links the app opens. [custom] is a server the person named; otherwise it is this build's own.
 */
internal class CommaServer(val api: String, val web: String?, val custom: Boolean) {
    /** What the server is called on screen. */
    val host: String get() = hostOf(web ?: api)
    /** Names this server's part of the app's storage; null for the build's own server, which keeps the plain names. */
    val key: String? get() = if (custom) hostOf(api) else null

    override fun equals(other: Any?) = other is CommaServer && other.api == api && other.custom == custom
    override fun hashCode() = api.hashCode()

    private fun hostOf(origin: String) = runCatching { URI(origin).host }.getOrNull() ?: origin.substringAfter("://")
}

/**
 * Which server this process uses, and where its data is kept. Every host the app calls comes from [current]. The
 * choice holds for the whole process: [ServerSwitch] writes another one and starts the app again, so no session, cache
 * or queued write of one server can reach the other. A chosen server that does not answer stays chosen.
 */
internal object Servers {
    @Volatile private var used: CommaServer? = null

    val builtIn: CommaServer get() = CommaServer(BuildConfig.BACKEND_BASE_URL, BuildConfig.WEB_BASE_URL.ifEmpty { null }, custom = false)

    fun current(context: Context): CommaServer = used ?: synchronized(this) {
        used ?: read(context).also { used = it }
    }

    private fun read(context: Context): CommaServer {
        val prefs = prefs(context)
        val api = prefs.getString(API, null) ?: return builtIn
        return CommaServer(api, prefs.getString(WEB, null), custom = true)
    }

    /** Writes the server the next process uses; false when the phone could not keep it. */
    fun choose(context: Context, server: CommaServer): Boolean = prefs(context).edit().apply {
        if (server.custom) {
            putString(API, server.api).putString(WEB, server.web).putString(LAST, server.web ?: server.api)
        } else {
            remove(API).remove(WEB)
        }
    }.commit()

    /** The address to offer for a server of the person's own: the last one used, or the one the build suggests. */
    fun suggestion(context: Context): String = prefs(context).getString(LAST, null) ?: BuildConfig.SUGGESTED_SERVER

    /** Preferences that belong to the server's account, never read under another server. */
    fun preferences(context: Context, name: String): SharedPreferences =
        context.applicationContext.getSharedPreferences(current(context).key?.let { "$name@$it" } ?: name, Context.MODE_PRIVATE)

    /** The server's own directory for what stays on this phone: its credentials, database and downloads. */
    fun noBackupFiles(context: Context): File = within(context, context.noBackupFilesDir)
    fun files(context: Context): File = within(context, context.filesDir)
    fun cache(context: Context): File = within(context, context.cacheDir)

    private fun within(context: Context, root: File): File =
        current(context).key?.let { File(File(root, "servers"), it).apply { mkdirs() } } ?: root

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("server", Context.MODE_PRIVATE)

    /** Reads the choice again, as a new process does; for tests. */
    internal fun reload() { used = null }

    private const val API = "api"
    private const val WEB = "web"
    private const val LAST = "last"
}
