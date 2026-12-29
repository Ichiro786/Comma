package surf.comma.android.ui.theme

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.content.res.loader.ResourcesLoader
import android.graphics.Color
import android.os.Bundle
import androidx.annotation.ColorInt
import surf.comma.android.R
import surf.comma.android.platform.logging.AppLog
import java.util.WeakHashMap

/** Where the app's accent comes from: Comma's own blue, the phone's wallpaper, or a colour the member picked. */
enum class AccentSource { COMMA, DEVICE, PICKED }

/** The member's choice, kept on this device. [bubble] is null while their messages go with the accent. */
data class AccentChoice(
    val source: AccentSource = AccentSource.COMMA,
    @param:ColorInt val picked: Int = 0,
    @param:ColorInt val bubble: Int? = null,
    /** The agent's messages take a little of the accent too. */
    val agent: Boolean = false,
)

/**
 * Colours the app by the [AccentChoice]: the token colours are given again over the app's own ([ColorTable]), for the
 * app and every activity, so everything that reads a token follows. With Comma's own blue and nothing else chosen
 * nothing is laid over at all.
 *
 * A new wallpaper changes the system's colours, which the system tells every app with a configuration change. The
 * table is then made again; a screen that was built with the old one is built again when it is next in front.
 */
object AppAccent {
    private const val PREFS = "appearance"
    private const val SOURCE = "accent_source"
    private const val PICKED = "accent_picked"
    private const val BUBBLE = "accent_bubble"
    private const val AGENT = "accent_agent"

    private val loader by lazy { ResourcesLoader() }
    private var shown: List<Any?>? = null
    private var generation = 0
    private val built = WeakHashMap<Activity, Int>()

    fun get(context: Context): AccentChoice {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return AccentChoice(
            AccentSource.entries.firstOrNull { it.name == prefs.getString(SOURCE, null) } ?: AccentSource.COMMA,
            prefs.getInt(PICKED, 0),
            if (prefs.contains(BUBBLE)) prefs.getInt(BUBBLE, 0) else null,
            prefs.getBoolean(AGENT, false),
        )
    }

    /** Keeps [choice] and gives the app its colours. Screens on display are for the caller to build again. */
    @SuppressLint("ApplySharedPref") // The screens are built again right after, some in a process that may not last.
    fun set(context: Context, choice: AccentChoice) {
        val saved = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(SOURCE, choice.source.name).putInt(PICKED, choice.picked).putBoolean(AGENT, choice.agent)
            .apply { if (choice.bubble != null) putInt(BUBBLE, choice.bubble) else remove(BUBBLE) }.commit()
        check(saved) { "Colours not saved" }
        refresh(context.applicationContext)
    }

    /** The accent [choice] stands for on this phone now. */
    @ColorInt fun accent(context: Context, choice: AccentChoice): Int = when (choice.source) {
        AccentSource.COMMA -> COMMA
        AccentSource.DEVICE -> context.getColor(android.R.color.system_accent1_500)
        AccentSource.PICKED -> choice.picked
    }

    /** What [choice] makes of the tokens, for [night]; empty where they stay as they are. */
    internal fun tokens(context: Context, choice: AccentChoice, night: Boolean): Map<Int, Int> {
        val accent = accent(context, choice)
        if (choice.source != AccentSource.COMMA) return AccentPalette.tokens(accent, choice.bubble, choice.agent, night)
        return buildMap {
            if (choice.bubble != null) putAll(AccentPalette.own(AccentPalette.bubble(choice.bubble, accent, night)))
            if (choice.agent) put(R.color.token_markdown_bg_message, AccentPalette.agent(accent, night))
        }
    }

    fun install(application: Application) {
        refresh(application)
        application.resources.addLoaders(loader)
        application.registerComponentCallbacks(object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) = refresh(application)
            @Deprecated("Deprecated in Java") override fun onLowMemory() = Unit
        })
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) {
                refresh(application)
                activity.resources.addLoaders(loader)
                built[activity] = generation
            }

            override fun onActivityResumed(activity: Activity) {
                if (built[activity] != generation && !activity.isFinishing) activity.recreate()
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) { built -= activity }
        })
    }

    /** Makes the table again if the choice or the system's colour is another one now; otherwise costs one colour read. */
    private fun refresh(context: Context) {
        val choice = get(context)
        val now = listOf(choice, accent(context, choice))
        if (now == shown) return
        val first = shown == null
        shown = now
        val light = tokens(context, choice, night = false)
        val night = tokens(context, choice, night = true)
        try {
            loader.providers = if (light.isEmpty()) emptyList() else listOf(ColorTable.provider(context.cacheDir, light, night))
        } catch (error: Exception) {
            // The app keeps its own colours; nothing else depends on this.
            AppLog.warn("AppAccent", error, "Colours not applied")
        }
        if (!first) generation++
    }

    /** Comma's own blue, as the light theme has it. */
    private val COMMA = Color.rgb(0x20, 0x5B, 0xFF)
}
