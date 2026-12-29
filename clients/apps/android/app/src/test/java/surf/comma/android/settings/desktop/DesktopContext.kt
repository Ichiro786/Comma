package surf.comma.android.settings.desktop

import androidx.activity.ComponentActivity
import surf.comma.android.auth.Account
import surf.comma.android.auth.AuthState
import surf.comma.android.auth.Workspace
import surf.comma.android.auth.WorkspaceSelection
import surf.comma.android.settings.Language
import surf.comma.android.settings.LocalSettings
import surf.comma.android.settings.LocalSettingsBackend
import surf.comma.android.settings.LocalSettingsState
import surf.comma.android.settings.ReplyNotificationSetting
import surf.comma.android.settings.ReplyNotificationState
import surf.comma.android.settings.SettingsContext
import surf.comma.android.settings.SettingsPage
import surf.comma.android.settings.SettingsRepository
import surf.comma.android.settings.TextSize
import surf.comma.android.settings.devices.HomeDevices
import surf.comma.android.settings.devices.MemoryPairedDeviceStore
import surf.comma.android.ui.Appearance

/** What a settings page needs around it, for a page of [h]'s Workspace shown on [on]. */
internal fun desktopContext(on: ComponentActivity, h: DesktopHarness): SettingsContext = object : SettingsContext {
    override val activity: ComponentActivity get() = on
    override val account: SettingsRepository get() = throw UnsupportedOperationException()
    override val local = LocalSettings(object : LocalSettingsBackend {
        override fun read() = LocalSettingsState(Appearance.SYSTEM, TextSize.DEFAULT, Language.SYSTEM)
        override fun applyTheme(value: Appearance) = Unit
        override fun applyTextSize(value: TextSize) = Unit
        override fun applyLanguage(value: Language) = Unit
        override fun applyGlass(value: Boolean) = Unit
    })
    override val auth: AuthState = AuthState.Connected(
        Account("usr_test_a", "ada@example.test", null, "active"),
        WorkspaceSelection(Workspace("wsp_test", "grp_test_1", "Test"), "cnv_test_main"),
    )
    override val replyNotifications = object : ReplyNotificationSetting {
        override val state = ReplyNotificationState.ON
        override fun set(enabled: Boolean) = Unit
    }
    override val devices = HomeDevices(h.sessions, h.core, { json("sessionId" to "ses-1") }, { "wsp_test" }, MemoryPairedDeviceStore(), h.owner)
    override val workspaces = listOf(Workspace("wsp_test", "grp_test_1", "Test"))
    override fun requestBluetoothPermission() = Unit
    override fun requestBluetoothOn() = Unit
    override fun open(page: SettingsPage) = Unit
    override fun back() = Unit
    override fun pickAvatar() = Unit
    override fun signOut() = Unit
    override fun onRender(page: SettingsPage, render: () -> Unit) { render() }
    override fun toast(text: String, failure: Boolean) = Unit
    override val locationSharing = null
    override fun workspaceScope(): WorkspaceScope = h.scope
}
