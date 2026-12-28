package surf.comma.android.server

import java.net.URI

/** The parts a Comma server answers on, each on its own name under the server's domain. */
internal enum class ServerPart { WEB, API, ADMIN, SALIX }

/**
 * Where each part of a server is, worked out from the one address a person types. Comma's web app, API, Admin and
 * Salix are separate HTTPS origins on one domain (systems/DEPLOYMENT.md), so the address names the domain and the
 * other parts are `api.`, `admin.` and `salix.` beside it.
 */
internal data class ServerAddress(val web: String, val api: String, val admin: String, val salix: String) {
    val server: CommaServer get() = CommaServer(api, web, custom = true)

    fun origin(part: ServerPart): String = when (part) {
        ServerPart.WEB -> web
        ServerPart.API -> api
        ServerPart.ADMIN -> admin
        ServerPart.SALIX -> salix
    }

    enum class Problem { EMPTY, INVALID, NOT_HTTPS, PORT, NO_DOMAIN }

    sealed interface Parsed
    data class Good(val address: ServerAddress) : Parsed
    data class Bad(val problem: Problem) : Parsed

    companion object {
        private val WEB_NAMES = setOf("comma", "app")
        private val PART_NAMES = setOf("api", "admin", "salix")
        private val LABEL = Regex("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?")

        /** A full URL or a bare domain, of any part of the server. */
        fun parse(text: String): Parsed {
            val typed = text.trim()
            if (typed.isEmpty()) return Bad(Problem.EMPTY)
            val uri = runCatching { URI(if ("://" in typed) typed else "https://$typed") }.getOrNull() ?: return Bad(Problem.INVALID)
            if (uri.scheme?.lowercase() == "http") return Bad(Problem.NOT_HTTPS)
            if (uri.scheme?.lowercase() != "https" || uri.rawUserInfo != null) return Bad(Problem.INVALID)
            val host = uri.host?.lowercase()?.removeSuffix(".") ?: return Bad(Problem.INVALID)
            // An address by number has no names beside it.
            if (host.startsWith("[") || host.all { it.isDigit() || it == '.' }) return Bad(Problem.NO_DOMAIN)
            if (uri.port != -1 && uri.port != 443) return Bad(Problem.PORT)
            val labels = host.split('.')
            if (labels.size < 2 || labels.any { !LABEL.matches(it) }) return Bad(if (labels.size < 2) Problem.NO_DOMAIN else Problem.INVALID)
            val named = labels.size > 2 && (labels[0] in WEB_NAMES || labels[0] in PART_NAMES)
            val domain = if (named) labels.drop(1).joinToString(".") else host
            val web = if (named && labels[0] in WEB_NAMES) host else "comma.$domain"
            return Good(ServerAddress("https://$web", "https://api.$domain", "https://admin.$domain", "https://salix.$domain"))
        }

        /** Whether [text] names this build's own server, by any of its parts. */
        fun isBuiltIn(text: String): Boolean {
            val address = (parse(text) as? Good)?.address ?: return false
            val own = Servers.builtIn
            return listOfNotNull(own.web, own.api).any { (parse(it) as? Good)?.address?.api == address.api }
        }
    }
}
