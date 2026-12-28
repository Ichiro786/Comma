package surf.comma.android.server

import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.text.InputType
import android.view.View
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import surf.comma.android.R
import surf.comma.android.settings.ConfirmDialog
import surf.comma.android.settings.FieldDialog
import surf.comma.android.settings.SettingsContext
import surf.comma.android.settings.SettingsPage
import surf.comma.android.settings.SettingsPageLayout
import surf.comma.android.settings.SettingsSection
import surf.comma.android.settings.desktop.actionRow
import surf.comma.android.settings.desktop.describedRow
import surf.comma.android.settings.desktop.fill
import surf.comma.android.settings.desktop.infoRow
import surf.comma.android.settings.desktop.linkRow
import java.security.MessageDigest

/**
 * Settings › Server: the server the app is connected to, whether it answers, and the way to another one. An address is
 * checked part by part before it can be switched to, and every part that failed says why.
 */
internal class ServerPage(private val ctx: SettingsContext, private val check: ServerCheck = checks()) : SettingsPage {
    override val key = KEY
    private val activity = ctx.activity
    private val layout = SettingsPageLayout(activity, activity.getString(R.string.server_title)) { ctx.back() }
    override val view: View = layout
    private val current = Servers.current(activity)

    private val connected = SettingsSection(activity, activity.getString(R.string.server_connected))
    private val other = SettingsSection(activity, activity.getString(R.string.server_other))
    private val results = SettingsSection(activity, null)
    private val google = SettingsSection(activity, activity.getString(R.string.server_google_title))
    private val back = SettingsSection(activity, null)

    private val test = activity.actionRow(activity.getString(R.string.server_test)) { testConnection() }.apply { id = R.id.server_test }

    private var testing: Job? = null
    /** What the last test found; null while one runs. */
    private var tested: Result<PartFault?>? = null
    private var connectedGoogle = GoogleOffer.UNKNOWN

    private var typed = Servers.suggestion(activity)
    private var checking: Job? = null
    private var address: ServerAddress? = null
    private val parts = LinkedHashMap<ServerPart, PartFault?>()
    private var report: ServerReport? = null

    init {
        layout.section(connected, top = 0)
        layout.section(back)
        layout.section(other)
        layout.section(results)
        layout.section(google)
        if (current.custom) back.add(activity.actionRow(activity.getString(R.string.server_back, Servers.builtIn.host)) { switch(Servers.builtIn) }
            .apply { id = R.id.server_back })
        back.isVisible = current.custom
        other.footer(activity.getString(R.string.server_separate))
        ctx.onRender(this, ::render)
        testConnection()
    }

    override fun onRemoved() {
        testing?.cancel()
        checking?.cancel()
    }

    private fun testConnection() {
        if (testing?.isActive == true) return
        tested = null
        testing = activity.lifecycleScope.launch {
            val fault = check.api(current)
            tested = Result.success(fault)
            render()
            // The person's own server may still need this app's Google sign-in turned on.
            if (current.custom && fault == null) {
                connectedGoogle = check.google(current)
                render()
            }
        }
        render()
    }

    private fun askAddress() {
        FieldDialog(
            activity,
            title = activity.getString(R.string.server_address),
            hint = activity.getString(R.string.server_address),
            current = typed,
            saveLabel = activity.getString(R.string.server_check),
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            maxLength = 300,
            onSave = ::checkAddress,
            description = activity.getString(R.string.server_address_help),
            inputId = R.id.server_enter,
            refused = { ServerAddress.parse(it) is ServerAddress.Bad },
            problem = { text -> (ServerAddress.parse(text) as? ServerAddress.Bad)?.problem?.let(::words) },
            requireChange = false,
        ).show()
    }

    private fun words(problem: ServerAddress.Problem): String? = when (problem) {
        ServerAddress.Problem.EMPTY -> null
        ServerAddress.Problem.INVALID -> activity.getString(R.string.server_bad_invalid)
        ServerAddress.Problem.NOT_HTTPS -> activity.getString(R.string.server_bad_https)
        ServerAddress.Problem.PORT -> activity.getString(R.string.server_bad_port)
        ServerAddress.Problem.NO_DOMAIN -> activity.getString(R.string.server_bad_domain)
    }

    private fun checkAddress(text: String) {
        val parsed = (ServerAddress.parse(text) as? ServerAddress.Good)?.address ?: return
        typed = text
        checking?.cancel()
        parts.clear()
        report = null
        // This build's own server is not laid out like a self-hosted one, and is one tap away on this page.
        if (ServerAddress.isBuiltIn(text)) {
            address = null
            if (current.custom) switch(Servers.builtIn) else ctx.toast(activity.getString(R.string.server_already), failure = false)
            return render()
        }
        address = parsed
        checking = activity.lifecycleScope.launch {
            report = check.run(parsed) { part, fault ->
                activity.runOnUiThread {
                    if (address === parsed) {
                        parts[part] = fault
                        render()
                    }
                }
            }
            render()
        }
        render()
    }

    private fun confirmSwitch(server: CommaServer) {
        ConfirmDialog(activity, activity.getString(R.string.server_switch_title, server.host),
            activity.getString(R.string.server_switch_message, current.host), activity.getString(R.string.server_switch_confirm),
            destructive = false) { switch(server) }.show()
    }

    private fun switch(server: CommaServer) {
        activity.lifecycleScope.launch {
            if (!ServerSwitch.to(activity, server)) ctx.toast(activity.getString(R.string.server_switch_failed), failure = true)
        }
    }

    private fun render() {
        val fault = tested?.getOrNull()
        connected.fill(listOf(
            activity.describedRow(current.host, activity.getString(if (current.custom) R.string.server_yours else R.string.server_built_in),
                activity.getString(when {
                    tested == null -> R.string.server_checking
                    fault == null -> R.string.server_answers
                    else -> R.string.server_silent
                }), when {
                    tested == null -> R.color.token_text_tertiary
                    fault == null -> R.color.token_fg_success
                    else -> R.color.token_text_error_primary
                }),
            test,
        ))
        connected.footer(fault?.let { words(it, current.api) }, R.color.token_text_error_primary)
        test.isEnabled = tested != null

        other.fill(listOf(activity.linkRow(activity.getString(R.string.server_address), typed.substringAfter("://").trimEnd('/')) { askAddress() }))
        renderResults()
    }

    private fun renderResults() {
        val address = address
        results.isVisible = address != null
        google.isVisible = GoogleOffer.NOT_SET_UP in setOf(report?.google, connectedGoogle)
        if (google.isVisible) renderGoogle()
        if (address == null) return
        val rows = ServerPart.entries.mapTo(ArrayList<View>()) { row(it, address) }
        val report = report
        if (report != null && ServerPart.API !in report.faults) rows += activity.infoRow(activity.getString(R.string.server_sign_in),
            activity.getString(when {
                report.email && report.google == GoogleOffer.READY -> R.string.server_sign_in_both
                report.email -> R.string.server_sign_in_email
                report.google == GoogleOffer.READY -> R.string.server_sign_in_google
                else -> R.string.server_sign_in_none
            }))
        val server = address.server
        when {
            report == null -> Unit
            !report.usable -> rows += activity.actionRow(activity.getString(R.string.server_check_again)) { checkAddress(typed) }
            server == current -> Unit
            else -> rows += activity.actionRow(activity.getString(R.string.server_switch, server.host)) { confirmSwitch(server) }
                .apply { id = R.id.server_switch }
        }
        results.fill(rows)
        results.footer(when {
            report == null -> null
            !report.usable && offline() -> activity.getString(R.string.server_offline)
            report.usable && server == current -> activity.getString(R.string.server_already)
            else -> null
        })
    }

    private fun row(part: ServerPart, address: ServerAddress): View {
        val name = activity.getString(when (part) {
            ServerPart.WEB -> R.string.server_part_web
            ServerPart.API -> R.string.server_part_api
            ServerPart.ADMIN -> R.string.server_part_admin
            ServerPart.SALIX -> R.string.server_part_salix
        })
        val origin = address.origin(part)
        val host = origin.substringAfter("://")
        val needed = part == ServerPart.WEB || part == ServerPart.API
        if (part !in parts) return activity.describedRow(name, host, activity.getString(R.string.server_checking))
        val fault = parts[part] ?: return activity.describedRow(name, host, activity.getString(R.string.server_part_ok), R.color.token_fg_success)
        val why = words(fault, origin)
        return activity.describedRow(name, if (needed) why else activity.getString(R.string.server_part_unused, why),
            activity.getString(if (needed) R.string.server_part_failed else R.string.server_part_optional),
            if (needed) R.color.token_text_error_primary else R.color.token_text_tertiary)
    }

    private fun words(fault: PartFault, origin: String): String = activity.getString(when (fault.fault) {
        ServerFault.DNS -> R.string.server_fault_dns
        ServerFault.TLS -> R.string.server_fault_tls
        ServerFault.UNREACHABLE -> R.string.server_fault_unreachable
        ServerFault.DOWN -> R.string.server_fault_down
        ServerFault.REFUSED -> R.string.server_fault_refused
        ServerFault.REDIRECTED -> R.string.server_fault_redirected
        ServerFault.NOT_COMMA -> R.string.server_fault_not_comma
    }, origin.substringAfter("://"), fault.status ?: 0)

    private fun offline() = activity.getSystemService(ConnectivityManager::class.java)?.activeNetwork == null

    /** What the owner of the server needs to let this app's Google sign-in through: public facts about the app. */
    private fun renderGoogle() {
        if (google.card.childCount > 0) return
        google.add(fact(R.string.server_google_package, activity.packageName))
        signature()?.let { google.add(fact(R.string.server_google_sha1, it)) }
        google.footer(activity.getString(R.string.server_google_help))
    }

    private fun fact(name: Int, value: String): View = activity.describedRow(activity.getString(name), value).apply {
        isFocusable = true
        setOnClickListener {
            activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(activity.getString(name), value))
            ctx.toast(activity.getString(R.string.server_copied), failure = false)
        }
    }

    private fun signature(): String? = runCatching {
        val signer = activity.packageManager.getPackageInfo(activity.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            .signingInfo?.apkContentsSigners?.firstOrNull() ?: return null
        MessageDigest.getInstance("SHA-1").digest(signer.toByteArray()).joinToString(":") { "%02X".format(it) }
    }.getOrNull()

    companion object {
        const val KEY = "server"
        /** How a page checks a server; replaced in tests. */
        internal var checks: () -> ServerCheck = { ServerCheck() }
    }
}
