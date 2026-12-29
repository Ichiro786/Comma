package surf.comma.android.entry

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.service.quicksettings.TileService
import surf.comma.android.MainActivity
import surf.comma.android.R

/** Opening straight into a new message: the launcher shortcut and the Quick Settings tile. */
internal object ComposeEntry {
    const val ACTION = "surf.comma.android.action.COMPOSE"

    fun intent(context: Context): Intent = Intent(context, MainActivity::class.java).setAction(ACTION)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    /** Set from code: the package differs per environment, which the static XML form cannot say. */
    fun publishShortcut(context: Context) {
        val shortcuts = context.getSystemService(ShortcutManager::class.java) ?: return
        val compose = ShortcutInfo.Builder(context, "compose")
            .setShortLabel(context.getString(R.string.shortcut_compose))
            .setIcon(Icon.createWithResource(context, R.drawable.ic_cue_mark))
            .setIntent(intent(context))
            .build()
        runCatching { shortcuts.dynamicShortcuts = listOf(compose) }
    }
}

class ComposeTileService : TileService() {
    override fun onClick() {
        super.onClick()
        val open = PendingIntent.getActivity(this, 0, ComposeEntry.intent(this),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        if (isLocked) unlockAndRun { startActivityAndCollapse(open) } else startActivityAndCollapse(open)
    }
}
