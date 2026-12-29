package surf.comma.android.server

import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import kotlinx.coroutines.withContext
import surf.comma.android.ui.Background

/**
 * Moves the app to another server. The notifications of the old one go, then the app starts again as a new
 * process: nothing the old server's session holds in memory can be used with the new one, and the scheduled check runs
 * for the server chosen. What the old server left on this phone stays in its own place, signed in, for when the person
 * goes back.
 */
internal object ServerSwitch {
    /** How the app starts again; replaced in tests, which have one process. */
    internal var restart: (Activity) -> Unit = ::startAgain

    /** False when the choice could not be kept; then nothing changed. */
    suspend fun to(activity: Activity, server: CommaServer): Boolean {
        val app = activity.applicationContext
        if (!withContext(Background.files) { Servers.choose(app, server) }) return false
        app.getSystemService(NotificationManager::class.java).cancelAll()
        restart(activity)
        return true
    }

    /** Both on the main thread, one after the other: the new task is asked for, and this process never gets to show it. */
    private fun startAgain(activity: Activity) {
        val launcher = activity.packageManager.getLaunchIntentForPackage(activity.packageName)?.component ?: return
        activity.startActivity(Intent.makeRestartActivityTask(launcher))
        Runtime.getRuntime().exit(0)
    }
}
