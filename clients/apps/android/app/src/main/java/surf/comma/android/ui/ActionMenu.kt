package surf.comma.android.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.annotation.DrawableRes
import surf.comma.android.R
import surf.comma.android.scroll.widget.ScrollContainer
import surf.comma.android.ui.kit.dp
import surf.comma.android.ui.kit.label
import surf.comma.android.ui.kit.pressedFill
import surf.comma.android.ui.theme.DesignTypography.Level
import surf.comma.android.ui.theme.SurfaceTick
import surf.comma.android.ui.widget.GlassMenuMorph
import surf.comma.android.ui.widget.LiquidGlass
import surf.comma.android.ui.widget.MenuSurface

/**
 * A menu as the iOS app's context and toolbar menus draw it: a rounded card of rows, each its title with the
 * glyph at the trailing edge, groups split by a thicker rule, destructive rows in red, a check on a chosen row and
 * disabled rows greyed. It is a [MenuSurface], or grows out of a small glass control as its own shape; a
 * long press opens it with a tick. Choosing a row closes the menu first, then acts. A menu taller than the screen
 * takes the room beside its anchor and scrolls its rows, starting where the checked one shows.
 */
class ActionMenu(private val context: Context) {
    private sealed interface Entry
    private class Item(
        val title: CharSequence,
        val subtitle: CharSequence?,
        @DrawableRes val icon: Int?,
        val iconDrawable: Drawable?,
        val destructive: Boolean,
        val enabled: Boolean,
        val checked: Boolean,
        val action: () -> Unit,
    ) : Entry
    private class Header(val title: CharSequence) : Entry
    private data object Divider : Entry

    private val entries = mutableListOf<Entry>()

    fun item(title: CharSequence, @DrawableRes icon: Int? = null, destructive: Boolean = false, enabled: Boolean = true,
             checked: Boolean = false, iconDrawable: Drawable? = null, subtitle: CharSequence? = null, action: () -> Unit) = apply {
        entries += Item(title, subtitle, icon, iconDrawable, destructive, enabled, checked, action)
    }

    fun header(title: CharSequence) = apply {
        entries += Header(title)
    }

    fun divider() = apply { if (entries.isNotEmpty() && entries.last() != Divider) entries += Divider }

    val isEmpty: Boolean get() = entries.none { it is Item }

    /**
     * Opens under [anchor] (or over it when there is no room below), aligned to its trailing edge; [at], a point in the
     * window, opens it by the finger instead, for something much larger than its menu.
     */
    fun show(anchor: View, haptic: Boolean = false, at: android.graphics.PointF? = null) {
        if (isEmpty) return
        if (haptic) SurfaceTick.HOLD.on(anchor)
        val width = context.dp(WIDTH_DP)
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        list.addView(rows, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        var dismiss: () -> Unit = {}
        // A choice menu keeps its titles in one column whether or not a row is checked.
        val checkColumn = entries.any { it is Item && it.checked }
        var checkedRow: View? = null
        entries.dropLastWhile { it == Divider }.forEach { entry ->
            when (entry) {
                Divider -> rows.addView(View(context).apply { setBackgroundColor(context.getColor(R.color.token_bg_tertiary)) },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(6)))
                is Header -> rows.addView(context.label(Level.MINI, R.color.token_text_tertiary, surf.comma.android.ui.theme.DesignFonts.medium).apply {
                    text = entry.title
                    setPadding(context.dp(16), context.dp(10), context.dp(14), context.dp(4))
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                is Item -> rows.addView(row(entry, { dismiss() }, checkColumn).also { if (entry.checked && checkedRow == null) checkedRow = it },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        }
        list.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        val full = list.measuredHeight
        val screen = Rect().also { anchor.getWindowVisibleDisplayFrame(it) }
        // The frame may reach under the system bars and the keyboard; a row there cannot be tapped.
        anchor.rootWindowInsets?.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())?.let {
            screen.top = maxOf(screen.top, it.top)
            screen.bottom = minOf(screen.bottom, anchor.rootView.height - it.bottom)
        }
        val location = IntArray(2).also(anchor::getLocationInWindow)
        val anchorWidth = if (at == null) anchor.width else 0
        val anchorHeight = if (at == null) anchor.height else 0
        at?.let { location[0] = it.x.toInt() + width * 2 / 3; location[1] = it.y.toInt() }
        val gap = context.dp(if (at == null) 4 else 14)
        val edge = context.dp(12)
        // A small glass control turns into its menu, so the card opens over it, not beside it. A press may still be bouncing.
        val morphs = at == null && LiquidGlass.enabled && anchor.width <= width && anchor.height <= context.dp(MORPH_ANCHOR_DP)
        val restX = location[0] + anchor.width * anchor.scaleX / 2f - anchor.width / 2f
        val restY = location[1] + anchor.height * anchor.scaleY / 2f - anchor.height / 2f
        val rest = RectF(restX, restY, restX + anchor.width, restY + anchor.height)
        // A menu taller than the screen takes the roomier side of its anchor, or the whole screen where neither side
        // holds a few rows. A shorter one keeps its height.
        var card = full
        if (full > screen.height() - edge * 2) {
            val under = screen.bottom - edge - (if (morphs) rest.top.toInt() else location[1] + anchorHeight + gap)
            val over = (if (morphs) rest.bottom.toInt() else location[1] - gap) - (screen.top + edge)
            val side = maxOf(under, over)
            val room = if (side >= context.dp(MIN_SCROLL_DP)) side else screen.height() - edge * 2
            card = peeking(rows, minOf(room, screen.height() - edge * 2))
        }
        val scroll = if (card == full) null else ScrollContainer(context).also { scroll ->
            list.removeView(rows)
            scroll.addView(rows)
            list.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, card))
            checkedRow?.let { row ->
                val top = (0 until rows.indexOfChild(row)).sumOf { rows.getChildAt(it).measuredHeight }
                if (top + row.measuredHeight > card) {
                    scroll.scrollOffset = (top + row.measuredHeight / 2 - card / 2).coerceAtMost(full - card)
                }
            }
        }
        // What the card shows its rows through, and what a morph clips.
        val body: View = scroll ?: rows
        // The card's own place: under the anchor's trailing edge, or over the anchor when there is no room below.
        val below = (if (morphs) rest.top.toInt() + card else location[1] + anchorHeight + gap + card) + edge <= screen.bottom
        val clampX = { x: Int -> x.coerceIn(screen.left + edge, maxOf(screen.left + edge, screen.right - width - edge)) }
        val cardX = clampX(if (morphs) rest.centerX().toInt() - width / 2 else location[0] + anchorWidth - width)
        val cardY = when {
            morphs && below -> rest.top.toInt()
            morphs -> rest.bottom.toInt() - card
            below -> location[1] + anchorHeight + gap
            else -> location[1] - gap - card
        }.coerceAtLeast(screen.top + edge)
        val placed = RectF(cardX.toFloat(), cardY.toFloat(), (cardX + width).toFloat(), (cardY + card).toFloat())
        val surface = MenuSurface(anchor, list, placed, if (scroll == null) ViewGroup.LayoutParams.WRAP_CONTENT else card)
        dismiss = surface::dismiss
        val layer = surface.layer
        if (layer == null || !morphs) {
            // Out of the middle of what was pressed, along the way it opens.
            surface.open(at?.x ?: (location[0] + anchor.width / 2f), if (below) placed.top else placed.bottom)
            return
        }
        val radius = context.dp(MORPH_RADIUS_DP).toFloat()
        val backdrop = layer.backdrop(placed, radius, shadow = true)
        list.background = backdrop
        surface.put()
        val whole = RectF(0f, 0f, width.toFloat(), card.toFloat())
        val start = RectF(rest).apply {
            offset(-placed.left, -placed.top)
            intersect(whole)
        }
        val morph = GlassMenuMorph(list, body, anchor, backdrop, start, whole, radius)
        // The light follows no shape on its way there; the glass's own rim does.
        list.foreground = null
        // The glass draws the shadow past the card, so only the rows are clipped.
        list.clipToOutline = false
        list.elevation = 0f
        body.outlineProvider = morph
        body.clipToOutline = true
        layer.morph = morph
        morph.open()
    }

    /** [room], or a little less so that it ends inside a row: the cut row says there is more below. */
    private fun peeking(rows: LinearLayout, room: Int): Int {
        var top = 0
        for (i in 0 until rows.childCount) {
            val height = rows.getChildAt(i).measuredHeight
            if (top + height >= room) {
                val half = top + height / 2
                if (half <= room || i == 0) return minOf(half, room)
                return top - rows.getChildAt(i - 1).measuredHeight / 2
            }
            top += height
        }
        return room
    }

    private fun row(item: Item, dismiss: () -> Unit, checkColumn: Boolean): View {
        val ink = when {
            !item.enabled -> R.color.token_text_placeholder
            item.destructive -> R.color.token_text_error_primary
            else -> R.color.token_text_primary
        }
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(46)
            setPadding(context.dp(16), 0, context.dp(14), 0)
            if (checkColumn) addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_action_check)
                imageTintList = ColorStateList.valueOf(context.getColor(ink))
                visibility = if (item.checked) View.VISIBLE else View.INVISIBLE
            }, LinearLayout.LayoutParams(context.dp(20), context.dp(20)).apply { marginEnd = context.dp(8) })
            if (item.subtitle != null) {
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, context.dp(6), 0, context.dp(6))
                    addView(context.label(Level.REGULAR, ink, lines = 2).apply { text = item.title })
                    addView(context.label(Level.MINI, if (item.enabled) R.color.token_text_tertiary else R.color.token_text_placeholder, lines = 1).apply {
                        text = item.subtitle
                    })
                }, LinearLayout.LayoutParams(0, -2, 1f))
            } else {
                addView(context.label(Level.REGULAR, ink, lines = 2).apply { text = item.title }, LinearLayout.LayoutParams(0, -2, 1f))
            }
            if (item.icon != null || item.iconDrawable != null) addView(ImageView(context).apply {
                if (item.iconDrawable != null) {
                    setImageDrawable(item.iconDrawable)
                    alpha = if (item.enabled) 1f else 0.38f
                } else {
                    setImageResource(item.icon!!)
                    imageTintList = ColorStateList.valueOf(context.getColor(ink))
                }
            }, LinearLayout.LayoutParams(context.dp(20), context.dp(20)).apply { marginStart = context.dp(12) })
            isEnabled = item.enabled
            contentDescription = item.title
            isSelected = item.checked
            pressedFill(R.color.token_surface_ink)
            setOnClickListener {
                dismiss()
                item.action()
            }
        }
    }

    private companion object {
        const val WIDTH_DP = 240
        const val MORPH_ANCHOR_DP = 64
        const val MORPH_RADIUS_DP = 26
        /** The least height worth scrolling beside an anchor; with less, a long menu takes the whole screen. */
        const val MIN_SCROLL_DP = 240
    }
}
