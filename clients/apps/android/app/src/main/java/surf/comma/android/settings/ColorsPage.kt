package surf.comma.android.settings

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import surf.comma.android.R
import surf.comma.android.chat.render.BubbleDrawable
import surf.comma.android.chat.render.BubbleTail
import surf.comma.android.ui.AppearanceStore
import surf.comma.android.ui.theme.AccentChoice
import surf.comma.android.ui.theme.AccentPalette
import surf.comma.android.ui.theme.AccentSource
import surf.comma.android.ui.theme.AppAccent
import surf.comma.android.ui.theme.DesignFonts
import surf.comma.android.ui.theme.DesignTypography.Level
import surf.comma.android.ui.theme.SurfaceTick

/**
 * Settings › Colours: the app's accent from the phone's wallpaper, or picked, and the colour of the member's own
 * messages. Everything here changes the preview only; Apply gives the colours to the app.
 */
internal class ColorsPage(private val ctx: SettingsContext) : SettingsPage {
    override val key = KEY
    private val activity = ctx.activity
    private val layout = SettingsPageLayout(activity, activity.getString(R.string.colors_title)) { ctx.back() }
    override val view: View = layout
    private val night = AppearanceStore.isNight(activity)
    /** The app's own accent in this mode. */
    private val plain = if (night) COMMA_NIGHT else COMMA
    private var draft = ctx.local.state.value.accent
        set(value) {
            field = value
            render()
        }

    private val preview = Preview(activity)
    private val deviceSwitch = SettingsSwitch(activity)
    private val device = SettingsRow(activity, R.drawable.ic_settings_theme, activity.getString(R.string.colors_device)).trailing(deviceSwitch)
    private val accentPicker = ColorPicker(activity, R.string.colors_accent, comma = true) { picked ->
        draft = if (picked == null) draft.copy(source = AccentSource.COMMA) else draft.copy(source = AccentSource.PICKED, picked = picked)
    }
    private val accent = SettingsSection(activity, activity.getString(R.string.colors_accent)).add(device).add(accentPicker)
    private val followSwitch = SettingsSwitch(activity)
    private val follow = SettingsRow(activity, null, activity.getString(R.string.colors_bubble_follow)).trailing(followSwitch)
    private val bubblePicker = ColorPicker(activity, R.string.colors_bubble, comma = false) { picked -> draft = draft.copy(bubble = picked) }
    private val agentSwitch = SettingsSwitch(activity)
    private val agent = SettingsRow(activity, null, activity.getString(R.string.colors_agent)).trailing(agentSwitch)
    private val bubbles = SettingsSection(activity, activity.getString(R.string.colors_bubble)).add(follow).add(bubblePicker).add(agent)
    private val apply = activity.filledButton(activity.getString(R.string.colors_apply), R.color.token_bg_brand_solid, null)
    private val reset = activity.filledButton(activity.getString(R.string.colors_reset), R.color.token_bg_quaternary, R.color.token_text_primary)
    private var first = true

    init {
        device.id = R.id.colors_device
        follow.id = R.id.colors_bubble_follow
        agent.id = R.id.colors_agent
        apply.id = R.id.colors_apply
        reset.id = R.id.colors_reset
        device.onClick {
            draft = draft.copy(source = when {
                draft.source != AccentSource.DEVICE -> AccentSource.DEVICE
                draft.picked != 0 -> AccentSource.PICKED
                else -> AccentSource.COMMA
            })
        }
        follow.onClick { draft = draft.copy(bubble = if (draft.bubble != null) null
            else if (draft.source == AccentSource.COMMA) COMMA else AccentPalette.fill(AppAccent.accent(activity, draft))) }
        agent.onClick { draft = draft.copy(agent = !draft.agent) }
        apply.setOnClickListener {
            SurfaceTick.CONFIRM.on(it)
            ctx.local.setAccent(draft)
            render()
        }
        // Back to the wallpaper's colours while the app goes with them, and otherwise to Comma's own.
        reset.setOnClickListener { draft = AccentChoice(if (draft.source == AccentSource.COMMA) AccentSource.COMMA else AccentSource.DEVICE) }
        layout.section(preview, top = 0)
        layout.section(accent)
        layout.section(bubbles)
        layout.section(LinearLayout(activity).apply {
            addView(reset, LinearLayout.LayoutParams(0, activity.dp(48), 1f))
            addView(apply, LinearLayout.LayoutParams(0, activity.dp(48), 1f).apply { marginStart = activity.dp(10) })
        })
        render()
        first = false
    }

    private fun render() {
        val seed = AppAccent.accent(activity, draft)
        val untouched = draft.source == AccentSource.COMMA
        val own = if (untouched && draft.bubble == null) AccentPalette.Bubble(plain, Color.WHITE) else AccentPalette.bubble(draft.bubble, seed, night)
        val tokens = AppAccent.tokens(activity, draft, night)
        fun token(id: Int, plain: Int) = tokens[id] ?: plain
        // Comma's own blue is not in the app's tokens while another accent is applied.
        val fill = if (untouched) plain else tokens.getValue(R.color.token_bg_brand_solid)
        preview.show(own, token(R.color.token_markdown_bg_message, if (night) NEUTRAL_NIGHT else NEUTRAL_LIGHT), fill,
            token(R.color.token_markdown_text_link, AccentPalette.tone(seed, if (night) 0.34f else 0.16f)))
        deviceSwitch.set(draft.source == AccentSource.DEVICE, animate = !first)
        followSwitch.set(draft.bubble == null, animate = !first)
        agentSwitch.set(draft.agent, animate = !first)
        device.checked(draft.source == AccentSource.DEVICE)
        follow.checked(draft.bubble == null)
        agent.checked(draft.agent)
        accentPicker.isVisible = draft.source != AccentSource.DEVICE
        accentPicker.show(draft.picked.takeIf { draft.source == AccentSource.PICKED })
        bubblePicker.isVisible = draft.bubble != null
        bubblePicker.show(draft.bubble)
        accent.footer(activity.getString(when {
            draft.source == AccentSource.DEVICE -> R.string.colors_device_detail
            draft.source == AccentSource.PICKED && fill != ColorUtils.setAlphaComponent(draft.picked, 255) -> R.string.colors_adjusted
            else -> R.string.colors_accent_detail
        }))
        bubbles.footer(if (draft.bubble != null && own.fill != ColorUtils.setAlphaComponent(draft.bubble!!, 255))
            activity.getString(R.string.colors_adjusted) else null)
        val changed = draft != ctx.local.state.value.accent
        apply.isEnabled = changed
        apply.alpha = if (changed) 1f else 0.4f
        val fresh = draft.bubble == null && !draft.agent && draft.source != AccentSource.PICKED
        reset.isEnabled = !fresh
        reset.alpha = if (fresh) 0.4f else 1f
    }

    private fun SettingsRow.checked(on: Boolean) {
        stateDescription = activity.getString(if (on) R.string.settings_glass_on else R.string.colors_off)
    }

    /** A piece of a chat on the page's own ground, with the colours being tried. */
    private class Preview(context: Context) : LinearLayout(context) {
        private val density = resources.displayMetrics.density
        private val theirs = bubble(R.string.colors_preview_agent)
        private val mine = bubble(R.string.colors_preview_mine)
        private val link = context.text(Level.SMALL, R.color.token_text_primary, DesignFonts.medium).apply { setText(R.string.colors_preview_link) }
        private val button = context.text(Level.SMALL, R.color.token_text_primary, DesignFonts.medium).apply {
            setText(R.string.colors_preview_button)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(context.dp(16), context.dp(8), context.dp(16), context.dp(8))
        }

        init {
            id = R.id.colors_preview
            orientation = VERTICAL
            setPadding(context.dp(16), context.dp(18), context.dp(16), context.dp(14))
            background = roundRect(context.color(R.color.token_bg_primary), context.dp(24).toFloat())
                .apply { setStroke(context.dp(1), context.color(R.color.token_border_primary)) }
            addView(theirs, LayoutParams(-2, -2).apply { marginEnd = context.dp(48) })
            addView(mine, LayoutParams(-2, -2).apply { gravity = Gravity.END; marginStart = context.dp(48); topMargin = context.dp(8) })
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(link, LayoutParams(0, -2, 1f))
                addView(button)
            }, LayoutParams(-1, -2).apply { topMargin = context.dp(12) })
        }

        private fun bubble(words: Int) = context.text(Level.REGULAR, R.color.token_markdown_text_primary).apply {
            setText(words)
            setPadding(context.dp(14), context.dp(9), context.dp(14), context.dp(9) + BubbleTail.DEPTH_DP.toInt().let(context::dp))
        }

        fun show(own: AccentPalette.Bubble, agent: Int, fill: Int, linkColor: Int) {
            theirs.background = BubbleDrawable(agent, right = false, density)
            mine.background = BubbleDrawable(own.fill, right = true, density)
            mine.setTextColor(own.text)
            link.setTextColor(linkColor)
            button.background = roundRect(fill, context.dp(999).toFloat())
        }
    }

    /** Ready-made colours, then a hue and a shade of the member's own. [comma] puts Comma's blue first, as null. */
    private class ColorPicker(context: Context, what: Int, private val comma: Boolean, private val onPick: (Int?) -> Unit) : LinearLayout(context) {
        private val swatches = ArrayList<Pair<Int?, View>>()
        private val hue: SeekBar = strip(R.string.colors_hue)
        private val shade: SeekBar = strip(R.string.colors_shade)
        private var showing = false

        init {
            orientation = VERTICAL
            setPadding(context.dp(14), context.dp(12), context.dp(14), context.dp(12))
            contentDescription = context.getString(what)
            (if (comma) listOf(null) + READY else READY).chunked(PER_ROW).forEach { colors ->
                addView(LinearLayout(context).apply {
                    colors.forEachIndexed { index, color -> addView(swatch(color, index), LayoutParams(0, context.dp(48), 1f)) }
                    repeat(PER_ROW - colors.size) { addView(View(context), LayoutParams(0, 1, 1f)) }
                })
            }
            addView(hue, LayoutParams(-1, context.dp(48)))
            addView(shade, LayoutParams(-1, context.dp(48)))
            hue.progressDrawable = track(IntArray(13) { at(it / 12f, 0.5f) })
        }

        fun show(color: Int?) {
            showing = true
            swatches.forEach { (own, view) ->
                val chosen = own == color
                view.isSelected = chosen
                (view as FrameLayout).getChildAt(0).isVisible = chosen
            }
            val shown = color ?: COMMA
            val hsl = FloatArray(3).also { ColorUtils.colorToHSL(shown, it) }
            hue.progress = (hsl[0] / 360f * STEPS).toInt()
            shade.progress = ((hsl[2] - DARKEST) / (LIGHTEST - DARKEST) * STEPS).toInt().coerceIn(0, STEPS)
            shade.progressDrawable = track(IntArray(5) { at(hsl[0] / 360f, it / 4f) })
            showing = false
        }

        private fun swatch(color: Int?, index: Int) = FrameLayout(context).apply {
            val shown = color ?: COMMA
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_action_check)
                imageTintList = ColorStateList.valueOf(AccentPalette.on(shown))
                isVisible = false
            }, FrameLayout.LayoutParams(context.dp(18), context.dp(18), Gravity.CENTER))
            background = LayerDrawable(arrayOf(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(shown) })).apply {
                setLayerGravity(0, Gravity.CENTER)
                setLayerSize(0, context.dp(34), context.dp(34))
            }
            contentDescription = if (color == null) context.getString(R.string.colors_comma) else context.getString(R.string.colors_swatch, index + 1)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                SurfaceTick.SELECT.on(it)
                onPick(color)
            }
            swatches += color to this
        }

        private fun strip(name: Int): SeekBar = SeekBar(context).apply {
            max = STEPS
            contentDescription = context.getString(name)
            splitTrack = false
            setPadding(context.dp(14), 0, context.dp(14), 0)
            thumb = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setSize(context.dp(24), context.dp(24))
                setColor(Color.WHITE)
                setStroke(context.dp(1), 0x33000000)
            }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (fromUser && !showing) onPick(at(hue.progress / STEPS.toFloat(), shade.progress / STEPS.toFloat()))
                }
                override fun onStartTrackingTouch(bar: SeekBar) = bar.parent.requestDisallowInterceptTouchEvent(true)
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
            })
        }

        private fun track(colors: IntArray) = LayerDrawable(arrayOf(GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, colors).apply {
            cornerRadius = context.dp(6).toFloat()
        })).apply {
            setLayerHeight(0, context.dp(12))
            setLayerGravity(0, Gravity.CENTER_VERTICAL or Gravity.FILL_HORIZONTAL)
        }

        @ColorInt private fun at(hue: Float, shade: Float) =
            ColorUtils.HSLToColor(floatArrayOf((hue * 360f).coerceIn(0f, 359.9f), 0.78f, DARKEST + (LIGHTEST - DARKEST) * shade))
    }

    companion object {
        const val KEY = "colors"
        private const val PER_ROW = 6
        private const val STEPS = 360
        private const val DARKEST = 0.15f
        private const val LIGHTEST = 0.8f
        private val COMMA = Color.rgb(0x20, 0x5B, 0xFF)
        private val COMMA_NIGHT = Color.rgb(0x3B, 0x7C, 0xFF)
        private val NEUTRAL_NIGHT = Color.rgb(0x1C, 0x1D, 0x20)
        private val NEUTRAL_LIGHT = Color.rgb(0xF1, 0xF1, 0xF1)
        private val READY = listOf(0xFF7A3FF2, 0xFFC2358F, 0xFFD23B4B, 0xFFC4500F, 0xFF8A6A00, 0xFF3F7D20, 0xFF00806B, 0xFF007A99,
            0xFF4C5F7A, 0xFF7A5C4D, 0xFF5E6167).map(Long::toInt)
    }
}
