package surf.comma.android.ui.theme

import android.content.Context
import android.graphics.drawable.GradientDrawable
import surf.comma.android.R
import surf.comma.android.ui.AppearanceStore

/**
 * The hairline of a dialog or sheet in the dark, where it is as black as the page and the dim under it and casts no
 * shadow anyone can see. In the light its own white stands off the dim. docs/DESIGN.md §2.
 */
internal fun GradientDrawable.edgedInDark(context: Context): GradientDrawable = apply {
    if (AppearanceStore.isNight(context)) setStroke(1, context.getColor(R.color.token_border_primary))
}
