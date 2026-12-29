package surf.comma.android.ui.widget

import org.junit.rules.ExternalResource

/** The solid surfaces, for a test about something else than the glass: its dialogs are then windows of their own. */
class SolidSurfaces : ExternalResource() {
    override fun before() { LiquidGlass.enabled = false }
}
