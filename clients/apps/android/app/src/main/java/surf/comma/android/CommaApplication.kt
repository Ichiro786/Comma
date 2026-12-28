package surf.comma.android

import android.app.Application
import android.os.Process
import android.util.Log
import android.webkit.WebView
import androidx.work.Configuration
import surf.comma.android.chat.math.MathTypesetter
import surf.comma.android.performance.FrameRecorder
import surf.comma.android.server.Servers
import surf.comma.android.settings.OpenActivities
import surf.comma.android.settings.GlassStore
import surf.comma.android.settings.TextSizeStore
import surf.comma.android.ui.theme.AppAccent

/** WorkManager is initialized on demand so fixture launches keep their direct startup path. */
open class CommaApplication : Application(), Configuration.Provider {
    override fun onCreate() {
        super.onCreate()
        // The math process has no files to read and nothing to show; it only lays out formulas.
        if (Process.isIsolated()) return
        // Mini apps and generated pages keep what they store in the browser's directory: one for each server.
        Servers.current(this).key?.let(WebView::setDataDirectorySuffix)
        MathTypesetter.install(this)
        // Before any screen binds its typography.
        TextSizeStore.load(this)
        GlassStore.load(this)
        // Before any screen reads a colour.
        AppAccent.install(this)
        OpenActivities.register(this)
        FrameRecorder.install(this)
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setMinimumLoggingLevel(Log.ERROR).build()
}
