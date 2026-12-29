package surf.comma.android.settings.desktop

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject
import surf.comma.android.core.CoreError
import surf.comma.android.server.Servers
import java.time.Instant

/** Whether requests can run on a model account now, and if not, what stops them. */
internal enum class AccountState { ON, OFF, SIGN_IN_AGAIN, OUT_OF_QUOTA }

/** What the settings and the chat's model sheet say about a model account, from its profile in the `models` topic. */
internal object ModelAccounts {
    private val SIGNED_IN = setOf("active", "connected")
    private val HEADER = Regex("""\s*([A-Za-z0-9-]{1,64})\s*:\s*(.*\S)\s*""")

    /** Typed request headers, one "Name: value" a line; null where a line is not one. */
    fun headers(text: String): Map<String, String>? = text.lines().filter { it.isNotBlank() }.associate { line ->
        val (name, value) = HEADER.matchEntire(line)?.destructured ?: return null
        name to value
    }

    fun state(profile: JSONObject, now: Long = System.currentTimeMillis()): AccountState = when {
        profile.optBoolean("disabled") -> AccountState.OFF
        profile.optBoolean("subscription") && profile.string("status") !in SIGNED_IN -> AccountState.SIGN_IN_AGAIN
        spent(profile, now) -> AccountState.OUT_OF_QUOTA
        else -> AccountState.ON
    }

    /** A window of the whole plan is used up and has not started over; credits that go on after it keep it open. */
    private fun spent(profile: JSONObject, now: Long): Boolean {
        val credits = profile.optJSONObject("quota")?.optJSONObject("credits")
        if (profile.optBoolean("use_credits") && (credits?.optBoolean("has_credits") == true || credits?.optBoolean("unlimited") == true)) return false
        return shared(profile).any { (it.int("percent") ?: 100) <= 0 && (time(it.string("resetAt")) ?: Long.MAX_VALUE) > now }
    }

    private fun shared(profile: JSONObject) = profile.objects("meters").filter { it.string("window") != "model" }

    /** The least that is left of the plan's own windows, in percent; null when the provider says none. */
    fun remaining(profile: JSONObject): Int? = shared(profile).mapNotNull { it.int("percent")?.toInt() }.minOrNull()

    fun time(iso: String?): Long? = iso?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }

    /**
     * The account to offer when the one [selection] names cannot serve now: another plan that can, the fullest first.
     * An API key costs money for each request, so it is offered only where paid accounts are already allowed. Null
     * when the choice is automatic (the server moves between accounts by itself) or nothing else can serve.
     */
    fun fallback(selection: ModelSelection, serving: List<String>, profiles: List<JSONObject>, now: Long = System.currentTimeMillis()): JSONObject? {
        val chosen = profiles.firstOrNull { it.string("id") == selection.profile } ?: return null
        if (state(chosen, now) == AccountState.ON) return null
        return profiles.filter {
            it !== chosen && it.string("id") in serving && state(it, now) == AccountState.ON &&
                (it.optBoolean("subscription") || selection.allowPaid)
        }.sortedWith(compareBy({ !it.optBoolean("subscription") }, { -(remaining(it) ?: 100) })).firstOrNull()
    }
}

/** A subscription sign-in under way, kept so that it goes on after the page, or the app, was closed. */
internal data class PendingSignIn(val provider: String, val attempt: JSONObject, val renewing: String?) {
    val id: String get() = attempt.string("id").orEmpty()
    val device: Boolean get() = attempt.string("mode") == "device"
    val expiresAt: Long get() = ModelAccounts.time(attempt.string("expires_at")) ?: 0
}

/**
 * The sign-in under way in each Workspace, one at a time as the page shows one. It holds what the server answered to
 * show the person (an attempt id, the provider's page, a device code), never a token or an authorization code.
 */
internal class PendingSignIns(private val preferences: SharedPreferences, private val now: () -> Long = System::currentTimeMillis) {
    fun read(scope: WorkspaceScope): PendingSignIn? {
        val json = preferences.getString(key(scope), null)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
        val attempt = json.optJSONObject("attempt") ?: return null
        val pending = PendingSignIn(json.string("provider") ?: return null, attempt, json.string("renewing"))
        if (pending.id.isNotEmpty() && pending.expiresAt > now()) return pending
        clear(scope)
        return null
    }

    fun write(scope: WorkspaceScope, value: PendingSignIn) = preferences.edit().putString(key(scope),
        json("provider" to value.provider, "attempt" to value.attempt, "renewing" to value.renewing).toString()).apply()

    fun clear(scope: WorkspaceScope) = preferences.edit().remove(key(scope)).apply()

    private fun key(scope: WorkspaceScope) = "${scope.session.accountId}/${scope.workspaceId}"

    companion object {
        fun of(context: Context) = PendingSignIns(Servers.preferences(context, "model_sign_ins"))

        /** Whether [error] ended the sign-in itself, rather than only one try to ask about it. */
        fun ended(error: Exception): Boolean {
            val core = error as? CoreError ?: return false
            return core.code.startsWith("authorization_") || core.status?.let { it in 400..499 && it != 408 && it != 429 } == true
        }
    }
}

/** The models the person keeps at the top of the model sheet, and the effort each was last given; on this device. */
internal class ModelFavourites(private val preferences: SharedPreferences, private val account: String) {
    val ids: Set<String> get() = preferences.getStringSet("models/$account", null).orEmpty()

    fun toggle(id: String) {
        val next = ids.toMutableSet()
        if (!next.add(id)) next -= id
        preferences.edit().putStringSet("models/$account", next).apply()
    }

    fun effort(id: String): String? = preferences.getString("effort/$account/$id", null)
    fun setEffort(id: String, effort: String?) = preferences.edit().putString("effort/$account/$id", effort).apply()

    companion object {
        fun of(context: Context, account: String) =
            ModelFavourites(Servers.preferences(context, "model_favourites"), account)
    }
}
