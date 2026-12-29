package surf.comma.android.settings.desktop

import android.content.res.ColorStateList
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.activity.ComponentActivity
import androidx.core.widget.doAfterTextChanged
import kotlinx.coroutines.launch
import surf.comma.android.R
import surf.comma.android.scroll.widget.LinearLayoutManager
import surf.comma.android.scroll.widget.RecyclerView
import surf.comma.android.settings.SettingsRow
import surf.comma.android.settings.SettingsSection
import surf.comma.android.settings.text
import surf.comma.android.tasks.list.searchField
import surf.comma.android.ui.kit.CommaSheet
import surf.comma.android.ui.kit.Row
import surf.comma.android.ui.kit.RowsAdapter
import surf.comma.android.ui.kit.dp
import surf.comma.android.ui.kit.selectionTick
import surf.comma.android.ui.theme.DesignTypography.Level

/**
 * The model of the main chat, or of new Tasks, chosen from the chat: favourites first, then every model an account
 * can run, with its effort and account. A tap saves at once. It owns [scope] and closes it when it leaves.
 */
internal class ModelSheet(activity: ComponentActivity, private val scope: WorkspaceScope, private val onManage: () -> Unit) :
    CommaSheet(activity, activity.getString(R.string.ds_models_model)) {
    private val model = ModelsModel(scope)
    private val favourites = ModelFavourites.of(activity, scope.session.accountId)
    private val list = RecyclerView(activity)
    private val rows = RowsAdapter()
    private val field: EditText
    private var task = false

    private val target = SettingsRow(activity, null, activity.getString(R.string.ds_models_for))
    private val effort = SettingsRow(activity, null, activity.getString(R.string.ds_models_effort))
    private val account = SettingsRow(activity, null, activity.getString(R.string.ds_models_account))
    private val choice = SettingsSection(activity, null)
    private val fallback = SettingsSection(activity, null)
    private val error = activity.text(Level.SMALL, R.color.token_text_error_primary)
    private val head = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, activity.dp(8), 0, 0)
        val gap = { LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = activity.dp(12) } }
        addView(error, gap())
        addView(fallback, gap())
        addView(choice, gap())
    }

    init {
        val search = searchField(activity, activity.getString(R.string.ds_models_search))
        field = (0 until search.childCount).firstNotNullOf { search.getChildAt(it) as? EditText }
        field.doAfterTextChanged { render() }
        list.layoutManager = LinearLayoutManager(activity)
        list.adapter = rows
        list.itemAnimator = null
        list.clipToPadding = false
        list.setPadding(activity.dp(16), 0, activity.dp(16), activity.dp(16))
        setContent(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(search, LinearLayout.LayoutParams(-1, activity.dp(44)).apply {
                marginStart = activity.dp(16); marginEnd = activity.dp(16); bottomMargin = activity.dp(4)
            })
            addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        })
        scope.onChange(::render)
        model.follow()
        scope.launch("models.refresh", workspaceParameter = false)
        render()
    }

    override fun onRemoved() = scope.close()

    private fun save(next: ModelSelection) {
        list.selectionTick()
        scope.work.launch { model.saveSelection(next, task) }
    }

    private fun pick(option: ModelOption?) {
        if (option?.id == model.selection(task).model) return
        // The effort this model was last given, where it still has it.
        val effort = option?.let { favourites.effort(it.id) }?.takeIf { it in option.efforts }
        save(model.selection(task).withModel(option?.id).copy(effort = effort))
    }

    private fun render() {
        val query = field.text.toString().trim()
        renderHead()
        val offered = model.models.filter { it.listed && it.serving.isNotEmpty() }.sortedWith(compareBy({ it.vendor }, { it.name }))
        val found = offered.filter { query.isEmpty() || query.split(' ').all { word -> "${it.vendor} ${it.name}".contains(word, ignoreCase = true) } }
        val pinned = favourites.ids
        val next = mutableListOf<Row>()
        if (query.isEmpty()) {
            next += Row("head", HEAD, null, { head })
            next += modelRow(null, false)
        }
        val (first, others) = found.partition { it.id in pinned }
        if (first.isNotEmpty()) next += caption(R.string.ds_models_favourites)
        first.mapTo(next) { modelRow(it, true) }
        if (first.isNotEmpty() && others.isNotEmpty()) next += caption(R.string.ds_models_all)
        others.mapTo(next) { modelRow(it, false) }
        if (query.isNotEmpty() && found.isEmpty()) next += caption(R.string.ds_models_none_found)
        if (query.isEmpty()) next += Row("manage", MANAGE, null, {
            activity.linkRow(activity.getString(R.string.ds_models_manage)) { dismiss(); onManage() }
        })
        rows.show(next)
    }

    private fun renderHead() {
        val missing = model.missing(task)
        error.text = scope.error?.let { activity.describe(it) }
            ?: activity.getString(R.string.ds_models_none_hint).takeIf { missing }
        error.visibility = if (scope.error != null || missing) View.VISIBLE else View.GONE
        val selection = model.selection(task)
        val option = model.models.firstOrNull { it.id == selection.model }
        val targets = listOf("chat" to activity.getString(R.string.ds_models_for_chat), "tasks" to activity.getString(R.string.ds_models_for_tasks))
        target.choices(targets, if (task) "tasks" else "chat") { task = it == "tasks"; render() }
        val shown = mutableListOf<View>(target)
        if (option != null && option.efforts.isNotEmpty()) {
            effort.choices(listOf<Pair<String, CharSequence>>("" to activity.getString(R.string.ds_default)) + option.efforts.map { it to it },
                selection.effort.orEmpty()) {
                favourites.setEffort(option.id, it.ifEmpty { null })
                save(selection.copy(effort = it.ifEmpty { null }))
            }
            shown += effort
        }
        val accounts = model.profiles.filter { it.string("id") in option?.serving.orEmpty() || (option != null && it.string("id") == selection.profile) }
        if (accounts.isNotEmpty()) {
            account.choices(listOf<Pair<String, CharSequence>>("" to activity.getString(R.string.ds_models_automatic)) +
                accounts.map { it.string("id").orEmpty() to "${model.profileName(it)} · ${activity.accountStatus(it)}" }, selection.profile.orEmpty()) {
                save(selection.copy(profile = it.ifEmpty { null }))
            }
            shown += account
        }
        choice.fill(shown)
        fallback.fill(model.fallback(task)?.let { (from, to) ->
            listOf(activity.noteRow(activity.getString(R.string.ds_models_fallback, model.profileName(from), model.profileName(to)), R.color.token_text_primary),
                activity.actionRow(activity.getString(R.string.ds_models_fallback_use, model.profileName(to))) { save(selection.copy(profile = to.string("id"))) })
        }.orEmpty())
    }

    private fun caption(text: Int) = Row("caption/$text", CAPTION, text, {
        activity.text(Level.SMALL, R.color.token_text_quaternary).apply { setPadding(activity.dp(4), activity.dp(14), activity.dp(4), activity.dp(6)) }
    }, { (it as android.widget.TextView).setText(text) })

    private data class Shown(val name: String, val vendor: String, val chosen: Boolean, val favourite: Boolean)

    private fun modelRow(option: ModelOption?, favourite: Boolean): Row {
        val state = Shown(option?.name ?: activity.getString(model.defaultName(task)), option?.vendor.orEmpty(),
            model.selection(task).model == option?.id, favourite)
        return Row("model/${option?.id}", MODEL, state, { ModelRow(activity) }, { view ->
            (view as ModelRow).show(state.name, state.vendor, state.chosen, state.favourite.takeIf { option != null },
                onPick = { pick(option) },
                onFavourite = { option?.let { favourites.toggle(it.id); list.selectionTick(); render() } })
        })
    }

    private companion object {
        const val HEAD = 0
        const val MODEL = 1
        const val CAPTION = 2
        const val MANAGE = 3
    }
}

/** A model of the sheet: its name and maker, a tick on the chosen one, and the pin that keeps it at the top. */
private class ModelRow(context: android.content.Context) : LinearLayout(context) {
    private val row = SettingsRow(context, null, "")
    private val tick = icon(R.drawable.ic_action_check, R.color.token_bg_brand_solid)
    private val pin = icon(R.drawable.ic_action_pin, R.color.token_text_tertiary)

    init {
        orientation = HORIZONTAL
        gravity = android.view.Gravity.CENTER_VERTICAL
        tick.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(row, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(tick, LayoutParams(context.dp(24), context.dp(44)))
        addView(pin, LayoutParams(context.dp(48), context.dp(48)))
    }

    private fun icon(drawable: Int, tint: Int) = ImageView(context).apply {
        setImageResource(drawable)
        imageTintList = ColorStateList.valueOf(context.getColor(tint))
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(context.dp(2), context.dp(12), context.dp(2), context.dp(12))
    }

    /** [favourite] is null for the default, which always stands first. */
    fun show(name: String, vendor: String, chosen: Boolean, favourite: Boolean?, onPick: () -> Unit, onFavourite: () -> Unit) {
        row.title.text = name
        row.detail(vendor)
        row.isSelected = chosen
        row.onClick { onPick() }
        tick.visibility = if (chosen) VISIBLE else INVISIBLE
        pin.visibility = if (favourite != null) VISIBLE else INVISIBLE
        pin.setImageResource(if (favourite == true) R.drawable.ic_action_pin_fill else R.drawable.ic_action_pin)
        pin.contentDescription = context.getString(if (favourite == true) R.string.ds_models_favourite_remove else R.string.ds_models_favourite_add, name)
        pin.setOnClickListener { onFavourite() }
    }
}
