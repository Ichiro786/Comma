package surf.comma.android.server

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import surf.comma.android.settings.SettingsHost
import surf.comma.android.ui.widget.Notice

/** The Server page on its own, for sign-in and for a server that does not answer: Settings is out of reach there. */
internal class ServerActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        val settings = SettingsHost(this, embedded = false, toast = { text, _ -> Notice.show(this, text) }) { finish() }
        setContentView(settings.host)
        if (savedInstanceState == null) settings.open(ServerPage(settings)) else settings.restore(ServerPage(settings))
    }

    companion object {
        fun start(context: Context) = context.startActivity(Intent(context, ServerActivity::class.java))
    }
}
