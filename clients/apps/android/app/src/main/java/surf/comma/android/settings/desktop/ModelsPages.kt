package surf.comma.android.settings.desktop

import android.text.InputType
import androidx.core.view.isVisible
import org.json.JSONObject
import surf.comma.android.R
import surf.comma.android.settings.ConfirmDialog
import surf.comma.android.settings.SettingsContext
import surf.comma.android.settings.SettingsRow
import surf.comma.android.settings.SettingsSection
import surf.comma.android.settings.dp

/** Settings > Models: the Router's and new Tasks' models, and the Workspace's model accounts. */
internal class ModelsPage(ctx: SettingsContext) : WorkspacePage(ctx, R.string.ds_models, KEY) {
    private val model = scope?.let(::ModelsModel)
    private val router = activity.linkRow(activity.getString(R.string.ds_models_router), icon = R.drawable.ic_history_thinking) {
        model?.let { ctx.open(ModelSelectionPage(ctx, it, task = false)) }
    }
    private val tasks = activity.linkRow(activity.getString(R.string.ds_models_tasks), icon = R.drawable.ic_settings_sparkles) {
        model?.let { ctx.open(ModelSelectionPage(ctx, it, task = true)) }
    }
    private val defaults = SettingsSection(activity, activity.getString(R.string.ds_models_defaults)).add(router).add(tasks)
        .footer(activity.getString(R.string.ds_models_defaults_footer))
    private val accounts = SettingsSection(activity, activity.getString(R.string.ds_models_accounts))
    private val google = activity.linkRow(activity.getString(R.string.ds_google)) { model?.let { ctx.open(GooglePage(ctx, it)) } }
        .detail(activity.getString(R.string.ds_google_detail))
    private val providers = android.widget.LinearLayout(activity).apply { orientation = android.widget.LinearLayout.VERTICAL }
    private val more = activity.actionRow(activity.getString(R.string.ds_load_more)) { scope?.launch("models.moreProfiles") }
    private val add = activity.actionRow(activity.getString(R.string.ds_models_add_account)) {
        model?.let { ctx.open(AddModelAccountPage(ctx, it)) }
    }

    private val fallback = SettingsSection(activity, null)

    init {
        layout.section(defaults, top = 0)
        layout.section(fallback)
        layout.section(providers, top = 0)
        layout.section(accounts)
        model?.signIns = PendingSignIns.of(activity)
        model?.follow()
        start { scope?.perform("models.refresh", workspaceParameter = false) }
    }

    override fun render() {
        super.render()
        val model = model ?: return
        loading.isVisible = !model.loaded
        defaults.isVisible = model.router != null
        router.value(model.title(model.routerSelection) ?: activity.getString(model.defaultName(task = false)), chevron = true)
        tasks.value(model.title(model.taskSelection) ?: activity.getString(model.defaultName(task = true)), chevron = true)
        defaults.footer(activity.getString(if (model.missing(task = false)) R.string.ds_models_none_hint else R.string.ds_models_defaults_footer))
        renderFallback(model)
        val rows = mutableListOf<android.view.View>()
        model.signIns?.read(model.scope)?.let { pending ->
            rows += activity.actionRow(activity.getString(R.string.ds_models_sign_in_pending, model.providerName(pending.provider))) {
                ctx.open(AddModelAccountPage(ctx, model, resuming = pending))
            }
        }
        // A provider's accounts stand together, in the order they were added.
        providers.removeAllViews()
        model.profiles.groupBy { model.providerName(it.string("source").orEmpty()) }.toSortedMap().forEach { (name, of) ->
            providers.addView(SettingsSection(activity, name).fill(of.mapNotNull { activity.accountRow(ctx, model, it) }),
                android.widget.LinearLayout.LayoutParams(-1, -2).apply { topMargin = activity.dp(24) })
        }
        if (model.loaded && model.profiles.isEmpty()) rows += activity.infoRow(activity.getString(R.string.ds_models_no_accounts))
        if (model.moreProfiles) rows += more
        add.isEnabled = model.presets.isNotEmpty()
        rows += add
        rows += google
        accounts.fill(rows)
    }

    /** Offers another account where a chosen one cannot serve; nothing moves until the person says so. */
    private fun renderFallback(model: ModelsModel) {
        fallback.fill(listOf(false, true).flatMap { task ->
            val (from, to) = model.fallback(task) ?: return@flatMap emptyList()
            listOf(activity.noteRow(activity.getString(R.string.ds_models_fallback, model.profileName(from), model.profileName(to)), R.color.token_text_primary),
                activity.actionRow("${activity.getString(R.string.ds_models_fallback_use, model.profileName(to))} · " +
                    activity.getString(if (task) R.string.ds_models_for_tasks else R.string.ds_models_for_chat)) {
                    launch { model.saveSelection(model.selection(task).copy(profile = to.string("id")), task) }
                })
        })
    }

    companion object { const val KEY = "models" }
}

/** An account in a list of its provider's: its name, what stops it or what is left, and what it is used for. */
internal fun android.content.Context.accountRow(ctx: SettingsContext, model: ModelsModel, profile: JSONObject): SettingsRow? {
    val id = profile.string("id") ?: return null
    val uses = listOfNotNull(R.string.ds_models_for_chat.takeIf { model.routerSelection.profile == id }, R.string.ds_models_for_tasks.takeIf { model.taskSelection.profile == id })
    return linkRow(model.profileName(profile), accountStatus(profile)) { ctx.open(ModelAccountPage(ctx, model, id)) }
        .detail(uses.joinToString(" · ") { getString(it) }.ifEmpty { profile.string("email") ?: profile.string("key_hint") })
}

/** What stops an account, or how much of its plan is left. */
internal fun android.content.Context.accountStatus(profile: JSONObject): String = when (ModelAccounts.state(profile)) {
    AccountState.OFF -> getString(R.string.ds_off)
    AccountState.SIGN_IN_AGAIN -> getString(R.string.ds_models_sign_in_again)
    AccountState.OUT_OF_QUOTA -> getString(R.string.ds_models_out_of_quota)
    AccountState.ON -> ModelAccounts.remaining(profile)?.let { getString(R.string.ds_models_remaining, it) } ?: getString(R.string.ds_on)
}

/** A moment as a short day and time in the device's language. */
internal fun android.content.Context.shortMoment(at: Long): String = android.text.format.DateUtils.formatDateTime(this, at,
    android.text.format.DateUtils.FORMAT_SHOW_TIME or android.text.format.DateUtils.FORMAT_SHOW_DATE or
        android.text.format.DateUtils.FORMAT_SHOW_WEEKDAY or android.text.format.DateUtils.FORMAT_ABBREV_ALL)

/** The Router's or new Tasks' model, its thinking effort and the account that serves it. */
internal class ModelSelectionPage(ctx: SettingsContext, private val model: ModelsModel, private val task: Boolean) :
    WorkspacePage(ctx, if (task) R.string.ds_models_task_model else R.string.ds_models_router_model, "models.selection", model.scope) {
    private var selection = if (task) model.taskSelection else model.routerSelection
    private val modelRow = SettingsRow(activity, null, activity.getString(R.string.ds_models_model))
    private val effortRow = SettingsRow(activity, null, activity.getString(R.string.ds_models_effort))
    private val accountRow = SettingsRow(activity, null, activity.getString(R.string.ds_models_account))
    private val paid = SwitchRow(activity, activity.getString(R.string.ds_models_allow_paid)) {
        selection = selection.copy(allowPaid = it)
        render()
    }
    private val modelSection = SettingsSection(activity, activity.getString(R.string.ds_models_model)).add(modelRow).add(effortRow)
    private val accountSection = SettingsSection(activity, activity.getString(R.string.ds_models_account)).add(accountRow).add(paid.row)
        .footer(activity.getString(R.string.ds_models_allow_paid_footer))
    private val unserved = activity.noteRow(activity.getString(R.string.ds_models_unserved), R.color.token_text_error_primary)
    private val save = activity.inlineButton(activity.getString(R.string.settings_save)) {
        launch { if (model.saveSelection(selection, task)) ctx.back() }
    }

    init {
        layout.trailing.addView(save)
        layout.section(modelSection, top = 0)
        layout.section(accountSection)
        layout.section(unserved, top = 8)
        loading.isVisible = false
        start()
    }

    override fun render() {
        super.render()
        val offered = model.models.filter { it.listed && it.serving.isNotEmpty() }
        val option = model.models.firstOrNull { it.id == selection.model }
        val options = mutableListOf<Pair<String, CharSequence>>("" to activity.getString(model.defaultName(task)))
        offered.sortedWith(compareBy({ it.vendor }, { it.name })).forEach { options += it.id to listOf(it.vendor, it.name).filter(String::isNotEmpty).joinToString(" · ") }
        selection.model?.takeIf { id -> offered.none { it.id == id } }?.let { options += it to (model.title(selection) ?: it) }
        modelRow.choices(options, selection.model.orEmpty()) { id -> selection = selection.withModel(id.ifEmpty { null }); render() }
        modelRow.value(model.title(selection) ?: activity.getString(model.defaultName(task)), chevron = true)
        effortRow.isVisible = option?.efforts?.isNotEmpty() == true
        effortRow.choices(listOf<Pair<String, CharSequence>>("" to activity.getString(R.string.ds_default)) + option?.efforts.orEmpty().map { it to it },
            selection.effort.orEmpty()) { selection = selection.copy(effort = it.ifEmpty { null }); render() }
        val catalog = selection.kind == "catalog"
        accountSection.isVisible = catalog
        val accounts = model.profiles.filter { option?.serving?.contains(it.string("id")) == true }
        accountRow.choices(listOf<Pair<String, CharSequence>>("" to activity.getString(R.string.ds_models_automatic)) +
            accounts.map { it.string("id").orEmpty() to model.profileName(it) }, selection.profile.orEmpty()) {
            selection = selection.copy(profile = it.ifEmpty { null }); render()
        }
        paid.set(selection.allowPaid)
        val noServer = catalog && option?.serving.isNullOrEmpty()
        unserved.isVisible = noServer
        val enabled = !model.scope.busy && model.scope.current && !noServer
        save.isEnabled = enabled
        save.alpha = if (enabled) 1f else 0.4f
    }
}

/** One model account: its status, name, usage or API key, and removal. */
internal class ModelAccountPage(ctx: SettingsContext, private val model: ModelsModel, private val profileId: String) :
    WorkspacePage(ctx, R.string.ds_models_account_title, "models.account", model.scope) {
    private val profile: JSONObject? get() = model.profiles.firstOrNull { it.string("id") == profileId }
    private val info = SettingsSection(activity, activity.getString(R.string.ds_models_account))
    private val enabled = SwitchRow(activity, activity.getString(R.string.ds_models_enabled)) { on ->
        scope?.launch("models.updateProfile", json("profile" to profileId, "disabled" to !on))
    }
    private val useCredits = SwitchRow(activity, activity.getString(R.string.ds_models_use_credits)) { on ->
        scope?.launch("models.updateProfile", json("profile" to profileId, "use_credits" to on))
    }
    private var name = ""
    private val nameField = activity.fieldRow(activity.getString(R.string.ds_name)) { name = it; render() }
    private val saveName = activity.actionRow(activity.getString(R.string.ds_save_name)) {
        scope?.launch("models.updateProfile", json("profile" to profileId, "name" to name.trim()))
    }
    private val uses = SettingsSection(activity, activity.getString(R.string.ds_models_for)).footer(activity.getString(R.string.ds_models_for_footer))
    private val chatUse = SettingsRow(activity, null, activity.getString(R.string.ds_models_for_chat))
    private val taskUse = SettingsRow(activity, null, activity.getString(R.string.ds_models_for_tasks))
    private val usage = SettingsSection(activity, activity.getString(R.string.ds_usage))
    private val refreshUsage = activity.actionRow(activity.getString(R.string.ds_models_refresh_usage)) {
        scope?.launch("models.refreshQuota", json("profile" to profileId))
    }
    private val reconnect = activity.actionRow(activity.getString(R.string.ds_reconnect_account)) {
        ctx.open(AddModelAccountPage(ctx, model, renewing = profile))
    }
    private val keySection = SettingsSection(activity, activity.getString(R.string.ds_api_key))
    /** A Custom endpoint that bills every request: each is named and none retried. */
    private val idempotent = SwitchRow(activity, activity.getString(R.string.ds_models_idempotency), activity.getString(R.string.ds_models_idempotency_footer)) { on ->
        scope?.launch("models.updateProfile", json("profile" to profileId, "idempotency_key" to on))
    }
    private var apiKey = ""
    private val keyField = activity.fieldRow(activity.getString(R.string.ds_models_new_key),
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD) { apiKey = it; render() }
    private val replaceKey = activity.actionRow(activity.getString(R.string.ds_models_replace_key)) {
        scope?.launch("models.updateProfile", json("profile" to profileId, "api_key" to apiKey)) { keyField.setText("") }
    }
    private val remove = SettingsSection(activity, null).add(activity.actionRow(activity.getString(R.string.ds_models_remove_account), destructive = true) {
        ConfirmDialog(activity, activity.getString(R.string.ds_models_remove_title), "", activity.getString(R.string.ds_models_remove_account),
            destructive = true) { scope?.launch("models.deleteProfile", json("profile" to profileId)) { ctx.back() } }.show()
    })

    init {
        nameField.setText(profile?.string("name").orEmpty())
        layout.section(info, top = 0)
        layout.section(uses)
        layout.section(usage)
        layout.section(keySection)
        layout.section(remove)
        loading.isVisible = false
        start()
    }

    override fun render() {
        super.render()
        val profile = profile
        listOf(info, uses, usage, keySection, remove).forEach { it.isVisible = profile != null }
        if (profile == null) return
        val rows = mutableListOf<android.view.View>(activity.infoRow(activity.getString(R.string.ds_models_provider), model.providerName(profile.string("source").orEmpty())))
        profile.string("email")?.let { rows += activity.infoRow(activity.getString(R.string.settings_email), it) }
        rows += activity.infoRow(activity.getString(R.string.ds_status),
            when (ModelAccounts.state(profile)) {
                AccountState.SIGN_IN_AGAIN -> activity.getString(R.string.ds_models_sign_in_again)
                AccountState.OUT_OF_QUOTA -> activity.getString(R.string.ds_models_out_of_quota)
                else -> activity.getString(R.string.ds_connected)
            })
        val quota = profile.optJSONObject("quota")
        quota?.string("plan_type")?.let { rows += activity.infoRow(activity.getString(R.string.ds_models_plan), it.replaceFirstChar(Char::uppercase)) }
        enabled.set(!profile.optBoolean("disabled"))
        saveName.isEnabled = name.isNotBlank()
        rows += listOf(enabled.row, nameField, saveName)
        info.fill(rows)
        renderUses(profile)
        if (profile.optBoolean("subscription")) {
            keySection.isVisible = false
            usage.fill(profile.objects("meters").map { meter ->
                val window = meter.string("window")
                val label = activity.getString(if (window == "5h") R.string.ds_models_five_hour else R.string.ds_models_weekly)
                // A week one model has to itself (Claude's Fable) says whose.
                activity.infoRow(if (window == "model") "${meter.string("model").orEmpty()} · $label" else label,
                    activity.getString(R.string.ds_models_remaining, (meter.int("percent") ?: 0).toInt()))
                    .detail(ModelAccounts.time(meter.string("resetAt"))?.let { activity.getString(R.string.ds_models_resets, activity.shortMoment(it)) })
            } + creditRows(profile, quota) + resetRows(quota) + listOf(refreshUsage, reconnect))
            usage.footer(ModelAccounts.time(quota?.string("observed_at"))?.let { activity.getString(R.string.ds_models_checked, activity.shortMoment(it)) })
        } else {
            usage.isVisible = false
            replaceKey.isEnabled = apiKey.isNotBlank()
            val custom = profile.string("source") == "custom"
            if (custom) idempotent.set(profile.optBoolean("idempotency_key"))
            keySection.fill(listOfNotNull(profile.string("key_hint")?.let { activity.infoRow(activity.getString(R.string.ds_models_current_key), it) },
                keyField, replaceKey, idempotent.row.takeIf { custom }))
        }
    }

    /** Where this account is used: a model it serves for the main chat or new Tasks, or none. */
    private fun renderUses(profile: JSONObject) {
        val served = model.models.filter { it.listed && profileId in it.serving }.sortedBy { it.name }
        uses.isVisible = served.isNotEmpty() && ModelAccounts.state(profile) != AccountState.SIGN_IN_AGAIN
        listOf(chatUse to false, taskUse to true).forEach { (row, task) ->
            val selection = model.selection(task)
            val used = selection.model?.takeIf { selection.profile == profileId }
            row.value(used?.let { model.title(selection) } ?: activity.getString(R.string.ds_models_not_used), chevron = true)
            row.choices(listOf<Pair<String, CharSequence>>("" to activity.getString(R.string.ds_models_not_used)) + served.map { it.id to it.name },
                used.orEmpty()) { id ->
                // Off leaves the model as it is and lets the server choose among its accounts again.
                val next = if (id.isEmpty()) selection.copy(profile = null) else if (id == selection.model) selection.copy(profile = profileId)
                    else selection.withModel(id).copy(profile = profileId)
                if (id.isNotEmpty() || used != null) launch {
                    // An API key is a paid account: choosing it by name is the consent to use it.
                    model.saveSelection(if (id.isNotEmpty() && !profile.optBoolean("subscription")) next.copy(allowPaid = true) else next, task)
                }
            }
        }
        uses.fill(listOf(chatUse, taskUse))
    }

    private fun creditRows(profile: JSONObject, quota: JSONObject?): List<android.view.View> {
        val credits = quota?.optJSONObject("credits") ?: return emptyList()
        if (!credits.optBoolean("has_credits") && !credits.optBoolean("unlimited")) return emptyList()
        useCredits.set(profile.optBoolean("use_credits"))
        val left = if (credits.optBoolean("unlimited")) activity.getString(R.string.ds_models_credits_unlimited) else credits.string("balance")
        return listOf(activity.infoRow(activity.getString(R.string.ds_models_credits), left), useCredits.row)
    }

    /** The plan's own resets, which the person spends one at a time. */
    private fun resetRows(quota: JSONObject?): List<android.view.View> = quota?.objects("resets").orEmpty().mapNotNull { offer ->
        val left = (offer.int("left") ?: 0).toInt()
        val kind = offer.string("kind")?.takeIf { left > 0 } ?: return@mapNotNull null
        val title = when (kind) {
            "session" -> activity.getString(R.string.ds_models_reset_session)
            "weekly" -> activity.getString(R.string.ds_models_reset_weekly)
            "model" -> activity.getString(R.string.ds_models_reset_model, offer.string("model").orEmpty())
            "full" -> activity.getString(R.string.ds_models_reset_full)
            else -> activity.getString(R.string.ds_models_reset_credit)
        }
        activity.actionRow(title) {
            ConfirmDialog(activity, title, activity.getString(R.string.ds_models_reset_confirm), title, destructive = false) {
                scope?.launch("models.resetQuota", json("profile" to profileId, "kind" to kind)) { done ->
                    val outcome = done.json?.string("outcome")
                    ctx.toast(activity.getString(when (outcome) {
                        "reset", "already_redeemed" -> R.string.ds_models_reset_done
                        "nothing_to_reset" -> R.string.ds_models_reset_nothing
                        else -> R.string.ds_models_reset_unavailable
                    }), failure = outcome != "reset" && outcome != "already_redeemed")
                }
            }.show()
        }.value(activity.getString(R.string.ds_models_reset_left, left)).apply { isEnabled = offer.optBoolean("usable") }
    }

    override fun onClose() = keyField.setText("")
}

/**
 * Adds a model account: a subscription signed in through the browser (a device code or a pasted code), or an API
 * key. [provider] is chosen already when it says one. [renewing] signs an existing subscription account in again; [resuming] goes on with a sign-in that was left. Keys stay in the form until it is sent or closed.
 */
internal class AddModelAccountPage(ctx: SettingsContext, private val model: ModelsModel, private val renewing: JSONObject? = null,
                                   resuming: PendingSignIn? = null, provider: String? = null) :
    WorkspacePage(ctx, R.string.ds_models_add_account, "models.add", model.scope) {
    private var presetId = renewing?.let { old -> model.presets.firstOrNull { it.string("subscriptionSource") == old.string("source") }?.string("id") }
        ?: provider.orEmpty()
    private val preset get() = model.presets.firstOrNull { it.string("id") == presetId }
    private val needsEndpoint get() = preset?.optBoolean("baseUrl") == true || preset?.optJSONObject("discover") != null
    private val signIns = PendingSignIns.of(activity)
    private var signIn: PendingSignIn? = resuming
    private var waiting = false
    private var name = ""
    private var apiKey = ""
    private var endpoint = ""
    private var code = ""
    private var wire = "responses"
    private var modelId = ""
    private var headers = ""
    private var idempotent = false
    private var testing = false
    private var tested: JSONObject? = null
    private val providerRow = SettingsRow(activity, null, activity.getString(R.string.ds_models_provider))
    private val providerSection = SettingsSection(activity, activity.getString(R.string.ds_models_provider)).add(providerRow)
    private val subscription = SettingsSection(activity, activity.getString(R.string.ds_models_subscription))
        .add(activity.actionRow(activity.getString(R.string.ds_models_sign_in_subscription)) { beginSignIn() })
    private val nameField = activity.fieldRow(activity.getString(R.string.ds_models_name_optional)) { name = it }
    private val keyField = activity.fieldRow(activity.getString(R.string.ds_api_key), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD) { apiKey = it; changed() }
    private val endpointField = activity.fieldRow(activity.getString(R.string.ds_models_endpoint), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI) { endpoint = it; changed() }
    private val modelField = activity.fieldRow(activity.getString(R.string.ds_models_model_id)) { modelId = it; changed() }
    private val headersField = activity.fieldRow(activity.getString(R.string.ds_models_headers), lines = 2, mono = true) { headers = it; changed() }
    private val idempotentRow = SwitchRow(activity, activity.getString(R.string.ds_models_idempotency), activity.getString(R.string.ds_models_idempotency_footer)) {
        idempotent = it
        changed()
    }
    private val test = activity.actionRow(activity.getString(R.string.ds_models_test)) { launch { testConnection() } }
    private val protocolRow = SettingsRow(activity, null, activity.getString(R.string.ds_models_protocol))
    private val connect = activity.actionRow(activity.getString(R.string.ds_models_connect_account)) { launch { add() } }
    private val apiSection = SettingsSection(activity, activity.getString(R.string.ds_models_api_account))
    private val signInSection = SettingsSection(activity, activity.getString(R.string.ds_models_sign_in))
    private val codeField = activity.fieldRow(activity.getString(R.string.ds_models_authorization_code)) { code = it; render() }

    init {
        layout.section(signInSection, top = 0)
        layout.section(providerSection, top = 0)
        layout.section(subscription)
        layout.section(apiSection)
        loading.isVisible = false
        if (provider != null) prefill()
        start()
        resuming?.takeIf { it.device }?.let { launch { waitFor(it) } }
    }

    /** Fills the form with what the chosen provider starts with, such as a preset's address and model; never a key. */
    private fun prefill() {
        val defaults = preset?.optJSONObject("defaults")
        endpointField.setText(defaults?.string("baseUrl").orEmpty())
        modelField.setText(defaults?.string("model").orEmpty())
        idempotent = defaults?.optBoolean("idempotencyKey") == true
    }

    /** A Custom endpoint of the reader's own, with the settings the catalog's providers do not need. */
    private val ownEndpoint get() = preset?.string("keySource") == "custom"

    /** An edit drops the last test's answer: it was about other settings. */
    private fun changed() {
        tested = null
        render()
    }

    /** The settings only a Custom endpoint takes, or false when a header line is not one. */
    private fun endpointOptions(params: JSONObject): Boolean {
        if (!ownEndpoint) return true
        val parsed = ModelAccounts.headers(headers) ?: return false
        if (parsed.isNotEmpty()) params.put("headers", JSONObject(parsed))
        if (idempotent) params.put("idempotency_key", true)
        return true
    }

    /** One small request to the endpoint; the provider's own answer is shown, and nothing is saved. */
    private suspend fun testConnection() {
        val preset = preset ?: return
        val params = json("base_url" to endpoint.trim(), "model" to modelId.trim(),
            "protocol" to (preset.optJSONObject("discover")?.string("protocol") ?: wire))
        if (apiKey.isNotEmpty()) params.put("api_key", apiKey)
        if (!endpointOptions(params)) return
        testing = true
        tested = null
        render()
        val answer = scope?.perform("models.testProfile", params)
        testing = false
        tested = answer?.json
        render()
    }

    private fun testText(result: JSONObject): String {
        if (result.optBoolean("ok")) return activity.getString(R.string.ds_models_test_ok)
        val status = result.int("status")?.toString().orEmpty()
        val said = when (result.string("reason")) {
            "unauthorized" -> activity.getString(R.string.ds_models_test_unauthorized, status)
            "payment_required" -> activity.getString(R.string.ds_models_test_payment_required, status)
            "not_found" -> activity.getString(R.string.ds_models_test_not_found, status)
            "conflict" -> activity.getString(R.string.ds_models_test_conflict, status)
            "rate_limited" -> activity.getString(R.string.ds_models_test_rate_limited, status)
            "unavailable" -> activity.getString(R.string.ds_models_test_unavailable, status)
            "rejected" -> activity.getString(R.string.ds_models_test_rejected, status)
            "timeout" -> activity.getString(R.string.ds_models_test_timeout)
            else -> activity.getString(R.string.ds_models_test_unreachable)
        }
        return listOfNotNull(said, result.string("detail")).joinToString("\n")
    }

    private fun beginSignIn() {
        val source = preset?.string("subscriptionSource") ?: return
        val params = json("provider" to source)
        val id = renewing?.string("id")
        val version = renewing?.string("version")
        if (id != null && version != null) { params.put("account", id); params.put("version", version) }
        launch {
            val answer = scope?.perform("models.signIn.begin", params)?.json ?: return@launch
            val pending = PendingSignIn(source, answer, id)
            signIns.write(model.scope, pending)
            signIn = pending
            render()
            if (pending.device) waitFor(pending)
        }
    }

    /** Waits for a device code to be entered. A lost connection leaves the sign-in there to ask about again. */
    private suspend fun waitFor(pending: PendingSignIn) {
        val scope = scope ?: return
        if (waiting) return
        waiting = true
        scope.error = null
        render()
        try {
            scope.call("models.signIn.wait", json("attempt" to pending.id, "expires_at" to pending.attempt.string("expires_at"),
                "interval" to (pending.attempt.int("interval") ?: 5)))
            signIns.clear(scope)
            ctx.back()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (signIn?.id != pending.id) return
            fail(e)
        } finally {
            waiting = false
            if (signIn?.id == pending.id) render()
        }
    }

    private fun fail(e: Exception) {
        val scope = scope?.takeIf { it.current } ?: return
        if (PendingSignIns.ended(e)) {
            signIns.clear(scope)
            signIn = null
        }
        scope.error = if ((e as? surf.comma.android.core.CoreError)?.code == "authorization_expired") PageError.Text(R.string.ds_models_sign_in_expired)
            else WorkspaceScope.describe(e)
    }

    /** Finishes with the code, or the whole address, the provider's page gave. A mistyped one can be tried again. */
    private fun complete(pending: PendingSignIn, code: String) {
        scope?.launch("models.signIn.complete", json("attempt" to pending.id, "code" to code)) {
            signIns.clear(model.scope)
            codeField.setText("")
            ctx.back()
        }
    }

    private fun paste(pending: PendingSignIn) {
        val clip = activity.getSystemService(android.content.ClipboardManager::class.java).primaryClip
        val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(activity)?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return ctx.toast(activity.getString(R.string.ds_models_paste_empty), failure = true)
        codeField.setText(text)
        complete(pending, text)
    }

    private suspend fun add() {
        val preset = preset ?: return
        val params = json("source" to (preset.string("keySource") ?: preset.string("id") ?: "custom"))
        if (name.isNotEmpty()) params.put("name", name)
        if (apiKey.isNotEmpty()) params.put("api_key", apiKey)
        if (needsEndpoint) params.put("base_url", endpoint.trim())
        preset.optJSONObject("discover")?.let { params.put("discover", true).put("protocol", it.string("protocol") ?: wire) }
        // A named model is served as given; without one the endpoint lists its models.
        if (ownEndpoint && modelId.isNotBlank()) params.put("models", org.json.JSONArray().put(modelId.trim()))
        if (!endpointOptions(params)) return
        if (scope?.perform("models.createProfile", params) != null) {
            keyField.setText("")
            headersField.setText("")
            ctx.back()
        }
    }

    override fun render() {
        super.render()
        val attempt = signIn
        signInSection.isVisible = attempt != null
        providerSection.isVisible = attempt == null
        if (attempt != null) {
            subscription.isVisible = false
            apiSection.isVisible = false
            val rows = mutableListOf<android.view.View>()
            val url = attempt.attempt.string("url")
            val userCode = attempt.attempt.string("user_code")
            rows += activity.infoRow(model.providerName(attempt.provider),
                activity.getString(R.string.ds_models_sign_in_ends, android.text.format.DateFormat.getTimeFormat(activity).format(attempt.expiresAt)))
            rows += activity.noteRow(activity.getString(if (attempt.device) R.string.ds_models_device_hint else R.string.ds_models_paste_hint))
            if (userCode != null) rows += activity.textBlock(userCode, mono = true)
            if (url != null) rows += activity.actionRow(activity.getString(
                if (userCode != null) R.string.ds_models_copy_code_open else R.string.ds_continue_in_browser)) {
                if (userCode != null) activity.copySensitive(userCode)
                activity.openLink(url)
            }
            if (!attempt.device) {
                rows += activity.actionRow(activity.getString(R.string.ds_models_paste_code)) { paste(attempt) }
                rows += codeField
                rows += activity.actionRow(activity.getString(R.string.ds_models_complete_sign_in)) { complete(attempt, code) }
                    .apply { isEnabled = code.isNotBlank() }
            } else if (waiting) rows += activity.noteRow(activity.getString(R.string.ds_models_waiting))
            else rows += activity.actionRow(activity.getString(R.string.ds_models_check_again)) { launch { waitFor(attempt) } }
            rows += activity.actionRow(activity.getString(R.string.ds_models_other_provider)) {
                signIn = null
                signIns.clear(model.scope)
                codeField.setText("")
                render()
            }
            signInSection.fill(rows)
            return
        }
        providerRow.choices(listOf<Pair<String, CharSequence>>("" to activity.getString(R.string.ds_models_choose_provider)) +
            model.presets.map { it.string("id").orEmpty() to model.presetName(it) }, presetId) {
            presetId = it
            keyField.setText("")
            headersField.setText("")
            prefill()
            changed()
        }
        providerRow.isEnabled = renewing == null
        val preset = preset
        subscription.isVisible = preset?.string("subscriptionSource") != null
        val api = renewing == null && preset != null && (preset.string("keySource") != null || preset.optJSONObject("discover") != null)
        apiSection.isVisible = api
        if (api && preset != null) {
            val rows = mutableListOf<android.view.View>(nameField, keyField)
            if (needsEndpoint) rows += endpointField
            if (ownEndpoint) rows += modelField
            // A preset that speaks one protocol has nothing to ask about it.
            if (preset.optJSONObject("discover") != null && preset.optJSONObject("discover")?.string("protocol") == null) {
                protocolRow.choices(listOf("responses" to activity.getString(R.string.ds_models_responses),
                    "chat_completions" to activity.getString(R.string.ds_models_chat_completions), "anthropic" to "Anthropic"), wire) { wire = it; render() }
                rows += protocolRow
            }
            val parsed = if (ownEndpoint) ModelAccounts.headers(headers) else emptyMap()
            if (ownEndpoint) {
                idempotentRow.set(idempotent)
                rows += listOf(headersField, idempotentRow.row)
                if (parsed == null) rows += activity.noteRow(activity.getString(R.string.ds_models_headers_error), R.color.token_text_error_primary)
                test.title.text = activity.getString(if (testing) R.string.ds_models_testing else R.string.ds_models_test)
                test.isEnabled = !testing && endpoint.isNotBlank() && modelId.isNotBlank() && parsed != null
                rows += test
                tested?.let { rows += activity.noteRow(testText(it), if (it.optBoolean("ok")) R.color.token_text_primary else R.color.token_text_error_primary) }
            }
            connect.isEnabled = !(apiKey.isEmpty() && !preset.optBoolean("keyOptional")) && !(needsEndpoint && endpoint.isEmpty()) && parsed != null
            rows += connect
            apiSection.fill(rows)
        }
    }

    override fun onClose() {
        keyField.setText("")
        headersField.setText("")
        codeField.setText("")
    }
}

/** Settings > Router settings: the Router's name and reply style, and a link to its custom instructions. */
internal class RouterSettingsPage(ctx: SettingsContext) : WorkspacePage(ctx, R.string.ds_router_settings, KEY) {
    private val model = scope?.let(::RouterSettingsModel)
    private val nameField = activity.fieldRow(activity.getString(R.string.ds_name)) { model?.draftName = it; renderSave() }
    private val saveName = activity.actionRow(activity.getString(R.string.ds_save_name)) { launch { model?.rename() } }
    private val style = SettingsRow(activity, null, activity.getString(R.string.ds_router_reply_style))
    /** Kept on this device: whether the Router Chat shows thread replies in the main chat or folds them. */
    private val threadReplies = SwitchRow(activity, activity.getString(R.string.ds_router_show_thread_replies)) { on ->
        ctx.local.setShowThreadRepliesInMain(on)
        renderThreadReplies()
    }.apply { row.id = R.id.settings_router_thread_replies }
    /** Shown only with the Router Chat's threads on (Settings › Advanced › Debug). */
    private val threadsSection = SettingsSection(activity, activity.getString(R.string.ds_router_threads)).add(threadReplies.row)
        .footer(activity.getString(R.string.ds_router_show_thread_replies_footer))

    init {
        layout.section(SettingsSection(activity, activity.getString(R.string.ds_models_router)).add(nameField).add(saveName), top = 0)
        layout.section(SettingsSection(activity, activity.getString(R.string.ds_router_replies)).add(style))
        layout.section(threadsSection)
        renderThreadReplies()
        layout.section(SettingsSection(activity, activity.getString(R.string.ds_router_system_prompt))
            .add(activity.linkRow(activity.getString(R.string.ds_router_instructions), icon = R.drawable.ic_settings_file) {
                model?.let { ctx.open(RouterInstructionsPage(ctx, it)) }
            }).footer(activity.getString(R.string.ds_router_instructions_footer)))
        model?.follow()
        start { model?.refresh() }
    }

    private fun renderSave() { saveName.isEnabled = model?.canRename == true }

    private fun renderThreadReplies() {
        threadReplies.set(ctx.local.state.value.showThreadRepliesInMain)
        threadsSection.isVisible = ctx.local.state.value.routerThreads
    }

    override fun render() {
        super.render()
        renderThreadReplies()
        val model = model ?: return
        loading.isVisible = !model.loaded
        if (nameField.text.toString() != model.draftName) nameField.setText(model.draftName)
        renderSave()
        style.choices(listOf("chat" to activity.getString(R.string.ds_router_chat), "default" to activity.getString(R.string.ds_router_standard)),
            model.style) { launch { model.setStyle(it) } }
        style.isEnabled = model.loaded
    }

    companion object { const val KEY = "router" }
}

/** The Router's custom instructions; a conflicting save keeps the edit and shows the latest saved text. */
internal class RouterInstructionsPage(ctx: SettingsContext, private val model: RouterSettingsModel) :
    WorkspacePage(ctx, R.string.ds_router_instructions, "router.instructions", model.scope) {
    private val editor = activity.fieldRow(activity.getString(R.string.ds_router_instructions), lines = 10) {
        model.instructions = it
        renderSave()
    }
    private val latest = activity.textBlock("")
    private val latestSection = SettingsSection(activity, activity.getString(R.string.ds_router_latest)).add(latest)
    private val editorSection = SettingsSection(activity, activity.getString(R.string.ds_router_instructions)).add(editor)
    private val reset = SettingsSection(activity, null).add(activity.actionRow(activity.getString(R.string.ds_router_reset), destructive = true) {
        ConfirmDialog(activity, activity.getString(R.string.ds_router_reset_title), "", activity.getString(R.string.ds_router_reset),
            destructive = true) { launch { if (model.saveInstructions("")) editor.setText("") } }.show()
    })
    private val save = activity.inlineButton(activity.getString(R.string.settings_save)) {
        launch { if (model.saveInstructions(model.instructions)) ctx.back() }
    }

    init {
        layout.trailing.addView(save)
        layout.section(editorSection, top = 0)
        layout.section(latestSection)
        layout.section(reset)
        start { model.loadInstructions() }
        if (model.savedInstructions == null) launch { model.loadInstructions() }
    }

    private fun renderSave() {
        val enabled = model.savedInstructions != null && model.instructions != model.savedInstructions && !model.savingInstructions && model.scope.current
        save.isEnabled = enabled
        save.alpha = if (enabled) 1f else 0.4f
    }

    override fun render() {
        super.render()
        val ready = model.savedInstructions != null
        loading.isVisible = !ready && model.scope.error == null
        editorSection.isVisible = ready
        reset.isVisible = ready
        latestSection.isVisible = model.instructionsChanged
        latest.text = model.savedInstructions.orEmpty()
        if (ready && editor.text.toString() != model.instructions) editor.setText(model.instructions)
        editor.minHeight = activity.dp(240)
        renderSave()
    }
}
