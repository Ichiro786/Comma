package surf.comma.android.performance

import android.view.View
import androidx.annotation.StringRes
import surf.comma.android.R

/**
 * What the person is looking at, so that measured frames can be told apart. Changed on the main thread and read by the
 * recorder's own; without a recording it is a field nobody reads.
 */
enum class FrameScene(@StringRes val title: Int) {
    HOME(R.string.shell_tab_home),
    INBOX(R.string.shell_tab_inbox),
    PEOPLE(R.string.shell_tab_people),
    APPS(R.string.shell_tab_apps),
    DRIVE(R.string.ds_drive),
    PLUGINS(R.string.ds_plugins),
    SETTINGS(R.string.shell_tab_settings),
    CHAT(R.string.frames_scene_chat),
    CHAT_ZOOM(R.string.frames_scene_chat_zoom),
    TASK(R.string.frames_scene_task),
    MENU(R.string.frames_scene_menu),
    PLUS_MENU(R.string.frames_scene_plus_menu),
    PICKER(R.string.frames_scene_picker),
    EMOJI(R.string.frames_scene_emoji),
    DIALOG(R.string.frames_scene_dialog),
    OTHER(R.string.frames_scene_other);

    companion object {
        private var page = OTHER
        private val covers = ArrayList<FrameScene>()

        /** The top cover, or the page without one. */
        @Volatile var current: FrameScene = OTHER
            private set

        fun page(scene: FrameScene) {
            page = scene
            refresh()
        }

        /** Covers the page with [scene] for as long as [view] is in a window. */
        fun follow(view: View, scene: FrameScene) {
            val cover = Cover(scene)
            view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = cover.set(true)
                override fun onViewDetachedFromWindow(v: View) = cover.set(false)
            })
        }

        /** Forgets what other tests of the process left standing. */
        internal fun reset() {
            covers.clear()
            page(OTHER)
        }

        private fun refresh() {
            current = covers.lastOrNull() ?: page
        }
    }

    /** One view's turn over the page: from the first frame of its opening to the last of its closing. */
    class Cover(private val scene: FrameScene) {
        private var up = false

        fun set(shown: Boolean) {
            if (shown == up) return
            up = shown
            if (shown) covers.add(scene) else covers.lastIndexOf(scene).let { if (it >= 0) covers.removeAt(it) }
            refresh()
        }
    }
}
