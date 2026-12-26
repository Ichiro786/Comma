package surf.comma.android.settings.desktop

import android.text.InputType
import android.text.format.DateUtils
import android.widget.EditText
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import org.json.JSONObject
import surf.comma.android.R
import surf.comma.android.settings.ConfirmDialog
import surf.comma.android.settings.FieldDialog
import surf.comma.android.settings.SettingsContext
import surf.comma.android.settings.SettingsSection
import surf.comma.android.settings.color
import surf.comma.android.settings.dp
import surf.comma.android.ui.ActionMenu
import surf.comma.android.ui.theme.DesignTypography
import surf.comma.android.ui.theme.DesignTypography.Level
import java.time.Instant

/** One thing remembered, as the core's `standingMemory.read` gives it. */
internal data class MemoryStatement(
    val id: String,
    val text: String,
    /** The person wrote it, rather than Comma noting it from a conversation. */
    val byOwner: Boolean,
    val pinned: Boolean,
    /** Unix milliseconds it was noted, or null when not known. */
    val notedAt: Long?,
) {
    companion object {
        fun of(json: JSONObject) = MemoryStatement(
            json.optString("id"), json.optString("text"), json.optString("origin") == "owner",
            json.optBoolean("pinned"),
            json.string("createdAt")?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() },
        )
    }
}

/** The statements that hold every word of [query], in the order kept. */
internal fun matching(statements: List<MemoryStatement>, query: String): List<MemoryStatement> {
    val words = query.lowercase().split(' ').filter(String::isNotBlank)
    return statements.filter { statement -> words.all { it in statement.text.lowercase() } }
}

/**
 * Settings > Memory: what Comma keeps about its owner between conversations, where each entry came from, and the
 * means to add, change and forget them or to turn it off.
 */
internal class MemoryPage(ctx: SettingsContext) : WorkspacePage(ctx, R.string.memory_title, KEY) {
    private var statements: List<MemoryStatement>? = null
    private var enabled = false
    private var orgDisabled = false

    private val use = SwitchRow(activity, activity.getString(R.string.memory_use)) { on ->
        change("standingMemory.setEnabled", json("enabled" to on))
    }
    private val toggle = SettingsSection(activity, null).add(use.row)
    private val search = EditText(activity).apply {
        hint = activity.getString(R.string.memory_search)
        inputType = InputType.TYPE_CLASS_TEXT
        background = null
        setSingleLine()
        DesignTypography.applyTo(this, Level.REGULAR)
        setTextColor(activity.color(R.color.token_text_primary))
        setHintTextColor(activity.color(R.color.token_text_placeholder))
        setPadding(activity.dp(14), activity.dp(12), activity.dp(14), activity.dp(12))
        doAfterTextChanged { render() }
    }
    private val searching = SettingsSection(activity, null).add(search)
    private val list = SettingsSection(activity, activity.getString(R.string.memory_list))
        .footer(activity.getString(R.string.memory_footer))
    private val actions = SettingsSection(activity, null)
        .add(activity.actionRow(activity.getString(R.string.memory_add)) { edit(null) })
        .add(activity.actionRow(activity.getString(R.string.memory_forget_all), destructive = true) { forgetAll() })

    init {
        layout.section(toggle, top = 0)
        layout.section(searching)
        layout.section(list)
        layout.section(actions)
        start { read() }
        launch { read() }
    }

    private suspend fun read() {
        val scope = scope ?: return
        val view = scope.perform("standingMemory.read", json("group" to scope.groupId), workspaceParameter = false)
            ?.value as? JSONObject
        if (view != null) {
            statements = view.objects("statements").map(MemoryStatement::of)
            enabled = view.optBoolean("enabled")
            orgDisabled = view.optBoolean("orgDisabled")
        }
        render()
    }

    /** One change, then the list as the server has it now. */
    private fun change(name: String, params: JSONObject) = launch {
        val scope = scope ?: return@launch
        val done = scope.perform(name, params.put("group", scope.groupId), workspaceParameter = false)
        // A refused change keeps its error on the page.
        if (done != null) read()
    }

    private fun apply(operation: JSONObject) = change("standingMemory.apply", json("operation" to operation))

    override fun render() {
        super.render()
        val statements = statements
        loading.isVisible = statements == null && scope?.error == null
        listOf(toggle, searching, list, actions).forEach { it.isVisible = statements != null }
        if (statements == null) return
        use.set(enabled, enabled = !orgDisabled)
        toggle.footer(if (orgDisabled) activity.getString(R.string.memory_off_by_org) else null)
        searching.isVisible = statements.size > SEARCH_FROM
        val shown = matching(statements, if (searching.isVisible) search.text.toString() else "")
        list.fill(shown.map(::row).ifEmpty {
            listOf(activity.noteRow(activity.getString(
                if (statements.isEmpty()) R.string.memory_empty else R.string.memory_no_match)))
        })
    }

    private fun row(statement: MemoryStatement) = activity.describedRow(
        statement.text,
        source(statement),
        status = if (statement.pinned) activity.getString(R.string.memory_pinned) else null,
    ).apply {
        isFocusable = true
        setOnClickListener { anchor ->
            val menu = ActionMenu(activity)
            menu.item(activity.getString(R.string.memory_edit)) { edit(statement) }
            menu.item(activity.getString(if (statement.pinned) R.string.memory_unpin else R.string.memory_pin)) {
                apply(json("op" to if (statement.pinned) "unpin" else "pin", "id" to statement.id))
            }
            menu.item(activity.getString(R.string.memory_forget)) { forget(statement) }
            menu.show(anchor)
        }
    }

    /** Why it is remembered: who wrote it, and when. */
    private fun source(statement: MemoryStatement): String {
        val from = activity.getString(if (statement.byOwner) R.string.memory_from_you else R.string.memory_from_chat)
        val at = statement.notedAt ?: return from
        return "$from · ${DateUtils.formatDateTime(activity, at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR)}"
    }

    private fun edit(statement: MemoryStatement?) {
        FieldDialog(
            activity,
            title = activity.getString(if (statement == null) R.string.memory_add else R.string.memory_edit),
            hint = activity.getString(R.string.memory_hint),
            current = statement?.text.orEmpty(),
            saveLabel = activity.getString(R.string.memory_save),
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
            maxLength = TEXT_BYTES,
            maxBytes = TEXT_BYTES,
            onSave = { text ->
                apply(if (statement == null) json("op" to "add", "text" to text)
                    else json("op" to "replace", "id" to statement.id, "text" to text))
            },
            keyboard = true,
        ).show()
    }

    private fun forget(statement: MemoryStatement) {
        ConfirmDialog(activity, activity.getString(R.string.memory_forget_title), statement.text,
            activity.getString(R.string.memory_forget), destructive = true) {
            apply(json("op" to "remove", "id" to statement.id))
        }.show()
    }

    private fun forgetAll() {
        ConfirmDialog(activity, activity.getString(R.string.memory_forget_all),
            activity.getString(R.string.memory_forget_all_message), activity.getString(R.string.memory_forget),
            destructive = true) { apply(json("op" to "clear_all")) }.show()
    }

    companion object {
        const val KEY = "memory"
        private const val SEARCH_FROM = 5
        /** The server's cap on one statement. */
        private const val TEXT_BYTES = 384
    }
}
