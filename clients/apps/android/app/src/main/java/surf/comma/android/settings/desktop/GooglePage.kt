package surf.comma.android.settings.desktop

import androidx.core.view.isVisible
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import surf.comma.android.R
import surf.comma.android.core.TopicValue
import surf.comma.android.settings.SettingsContext
import surf.comma.android.settings.SettingsSection

/** One of the person's computers and its own Antigravity CLI sign-in. */
internal data class AntigravityComputer(val id: String, val name: String, val state: State, val models: Int = 0) {
    enum class State { OFFLINE, CHECKING, READY, MISSING, FAILED }
}

/**
 * The computers of this Workspace and whether Antigravity CLI is signed in on them. Google lets a subscription run only
 * in its own program, so each computer's sign-in is one account, and a Task that runs there uses it. A computer is
 * asked once when it is first seen online and again only when the person asks, a few at a time.
 */
internal class AntigravityComputers(private val scope: WorkspaceScope) {
    private val answers = mutableMapOf<String, AntigravityComputer>()
    private var stations: List<JSONObject> = emptyList()
    var loaded = false
        private set

    val all: List<AntigravityComputer>
        get() = stations.mapNotNull { station ->
            val id = station.string("id") ?: return@mapNotNull null
            val name = station.string("name") ?: id
            if (!online(station)) AntigravityComputer(id, name, AntigravityComputer.State.OFFLINE)
            else answers[id]?.copy(name = name) ?: AntigravityComputer(id, name, AntigravityComputer.State.CHECKING)
        }

    fun follow() = scope.work.launch {
        scope.core.subscribe(json("topic" to "stations", "workspace" to scope.workspaceId)) { it as? JSONObject }.collect { update ->
            if (!scope.current) return@collect
            val value = (update as? TopicValue.Value)?.value
            stations = (value?.objects("stations").orEmpty() + value?.objects("ownComputers").orEmpty())
                .distinctBy { it.string("id") }.take(MOST)
            loaded = true
            scope.changed()
            scope.work.launch { ask(stations.filter { online(it) && it.string("id") !in answers }) }
        }
    }

    suspend fun refresh() {
        answers.clear()
        scope.changed()
        ask(stations.filter(::online))
    }

    private suspend fun ask(which: List<JSONObject>) {
        which.mapNotNull { it.string("id") }.chunked(AT_ONCE).forEach { ids ->
            // Taken now, so that a value that comes meanwhile does not ask again.
            ids.forEach { answers[it] = AntigravityComputer(it, it, AntigravityComputer.State.CHECKING) }
            coroutineScope { ids.map { id -> async { answers[id] = read(id) } }.awaitAll() }
            scope.changed()
        }
    }

    private suspend fun read(id: String): AntigravityComputer = try {
        val profiles = (scope.call("stations.profiles", json("station" to id)) as? JSONArray).objects()
        val antigravity = profiles.firstOrNull { profile ->
            val runtimes = profile.optJSONArray("runtimes")
            (0 until (runtimes?.length() ?: 0)).any { runtimes?.optString(it) == RUNTIME }
        }
        if (antigravity == null) AntigravityComputer(id, id, AntigravityComputer.State.MISSING)
        else AntigravityComputer(id, id, AntigravityComputer.State.READY, antigravity.optJSONArray("models")?.length() ?: 0)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        AntigravityComputer(id, id, AntigravityComputer.State.FAILED)
    }

    private fun online(station: JSONObject) = station.optJSONObject("link")?.string("state") == "online"

    private fun JSONArray?.objects(): List<JSONObject> = (0 until (this?.length() ?: 0)).mapNotNull { this?.optJSONObject(it) }

    private companion object {
        const val RUNTIME = "agy"
        const val MOST = 24
        const val AT_ONCE = 4
    }
}

/**
 * Settings > Models > Google: the Gemini accounts, any number of them, and the computers where an Antigravity
 * subscription runs.
 */
internal class GooglePage(ctx: SettingsContext, private val model: ModelsModel) :
    WorkspacePage(ctx, R.string.ds_google, "models.google", model.scope) {
    private val computers = scope?.takeIf { it.current }?.let { AntigravityComputers(it) }
    private val gemini = SettingsSection(activity, activity.getString(R.string.ds_google_gemini))
        .footer(activity.getString(R.string.ds_google_gemini_footer))
    private val antigravity = SettingsSection(activity, activity.getString(R.string.ds_google_antigravity))
        .footer(activity.getString(R.string.ds_google_antigravity_footer))
    private val add = activity.actionRow(activity.getString(R.string.ds_google_add)) { ctx.open(AddModelAccountPage(ctx, model, provider = PROVIDER)) }
    private val getKey = activity.actionRow(activity.getString(R.string.ds_google_get_key)) { activity.openLink(KEYS) }
    private val again = activity.actionRow(activity.getString(R.string.ds_google_check_computers)) { launch { computers?.refresh() } }
    private val setUp = activity.actionRow(activity.getString(R.string.ds_google_set_up)) { activity.openLink(CLI) }
    private var following: kotlinx.coroutines.Job? = null

    init {
        layout.section(gemini, top = 0)
        layout.section(antigravity)
        loading.isVisible = false
        following = computers?.follow()
        start()
    }

    override fun render() {
        super.render()
        val accounts = model.profiles.filter { it.string("source") in SOURCES }
        val offered = model.presets.any { it.string("id") == PROVIDER }
        add.isEnabled = offered
        gemini.fill(accounts.mapNotNull { activity.accountRow(ctx, model, it) } +
            listOfNotNull(activity.infoRow(activity.getString(R.string.ds_google_none)).takeIf { accounts.isEmpty() }, add, getKey))
        val found = computers?.all.orEmpty()
        val rows = found.map { computer ->
            activity.infoRow(computer.name, activity.getString(when (computer.state) {
                AntigravityComputer.State.OFFLINE -> R.string.ds_google_offline
                AntigravityComputer.State.CHECKING -> R.string.ds_google_checking
                AntigravityComputer.State.READY -> R.string.ds_google_ready
                AntigravityComputer.State.MISSING -> R.string.ds_google_missing
                AntigravityComputer.State.FAILED -> R.string.ds_google_failed
            })).detail(computer.models.takeIf { it > 0 }?.let { activity.resources.getQuantityString(R.plurals.ds_google_models, it, it) })
        }
        antigravity.fill(rows + listOfNotNull(
            activity.infoRow(activity.getString(if (computers?.loaded == true) R.string.ds_google_no_computers else R.string.ds_google_checking)).takeIf { found.isEmpty() },
            again.takeIf { found.isNotEmpty() }, setUp))
    }

    override fun onClose() { following?.cancel() }

    companion object {
        const val PROVIDER = "google"
        val SOURCES = setOf("google", "gemini")
        private const val KEYS = "https://aistudio.google.com/apikey"
        private const val CLI = "https://antigravity.google/docs"
    }
}
