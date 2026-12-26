package surf.comma.android.media.picker

import android.content.Context

/** Which photo picker "+" opens: the app's own (the default) or the system's. */
internal object MediaPickerChoice {
    private const val PREFS = "media_picker"
    private const val KEY_SYSTEM = "system"

    fun system(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_SYSTEM, false)

    fun setSystem(context: Context, value: Boolean) {
        check(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_SYSTEM, value).commit()) { "Picker choice not saved" }
    }
}
