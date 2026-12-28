package surf.comma.android.media.picker

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.FloatPropertyCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import surf.comma.android.R
import surf.comma.android.scroll.widget.LinearLayoutManager
import surf.comma.android.scroll.widget.RecyclerView
import surf.comma.android.ui.composer.ComposerStyle
import surf.comma.android.ui.kit.selectionTick
import surf.comma.android.ui.theme.DesignSpring
import surf.comma.android.ui.theme.DesignTypography
import surf.comma.android.ui.theme.SurfaceSpec
import surf.comma.android.ui.theme.SurfaceTick
import surf.comma.android.ui.widget.GlassBackdrop
import surf.comma.android.ui.widget.GlassPage
import surf.comma.android.ui.widget.LiquidGlass
import surf.comma.android.ui.widget.Notice
import surf.comma.android.ui.widget.SurfaceLight
import surf.comma.android.ui.widget.solidSurface
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The app's own photo and video picker, a sheet that rises from the composer in the same window. With the glass on it
 * is the composer's glass over the page; with it off, an opaque sheet. It follows the finger between half and full
 * height, closes on a drag down, the dim or back (which it follows), and picks at most [limit] items in order.
 *
 * It grows out of the control that asked for it as one shape: the glass widens and rises into the sheet, and its
 * content comes in once there is room for it. It stretches past full height (docs/DESIGN.md §9.1).
 *
 * It can be made before it is asked for: [prepare] builds it and reads the newest pictures a little at a time, and
 * [show] then only puts it in the window. What few openings use (search, folders, a held picture) is built when used.
 */
internal class MediaPickerSheet(
    private val activity: ComponentActivity,
    val limit: Int,
    /** For a question card's answer: images only, with no camera or files. */
    private val imagesOnly: Boolean,
    private val actions: Actions,
    private val access: () -> MediaAccess = { MediaAccess.of(activity) },
    private val library: MediaLibrary = MediaLibrary(activity.contentResolver, imagesOnly),
    /** Reads a thumbnail; replaceable in tests. */
    private val readThumbnail: ((MediaItem) -> Bitmap?)? = null,
) {
    interface Actions {
        fun picked(uris: List<Uri>)
        fun camera()
        fun files()
        fun systemPicker()
        /** Asks the system again, for a person who let the app see only some of the media. */
        fun selectMore()
        /** The sheet is gone without a pick. */
        fun closed()
    }

    private val style = ComposerStyle(activity)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val selection = MediaSelection(limit)
    private val paints = MediaCellPaints(activity, style)
    // As large as a cell and no larger.
    private val cellPx = (minOf(activity.resources.displayMetrics.widthPixels, style.dp(MAX_SHEET_DP)) / COLUMNS).coerceAtLeast(1)
    private val thumbnails = MediaThumbnails(scope, readThumbnail?.let { read -> MediaThumbnailStore(cellPx, null) { item, _ -> read(item) } }
        ?: MediaThumbnailStore.of(activity, cellPx))
    /** What it grows out of, in the window; null rises from the foot. */
    private var from: RectF? = null
    /** How many items the grid has read, which is where its next page starts. */
    private var read = 0
    private val seen = HashSet<Long>()
    /** The newest pictures, read before the sheet was asked for. */
    private var ready: List<MediaItem> = emptyList()
    private var album: MediaAlbum? = null
    private var searchWait: Job? = null
    private var search = ""
    private var rows = newRows()
    /** The way the grid last moved: 1 towards older items, -1 back. */
    private var heading = 1
    private var aheadOf = -1
    private var albums: List<MediaAlbum> = emptyList()
    private var albumsLoading: Job? = null
    private var loading: Job? = null
    private var complete = false
    private var removed = false
    private var closing = false

    private val root = activity.window.decorView as ViewGroup
    private val layer = FrameLayout(activity)
    private val scrim = View(activity)
    private val card = FrameLayout(activity)
    private val sheet = DragColumn(activity)
    private var backdrop: GlassBackdrop? = null
    private val radius = activity.resources.getDimension(R.dimen.radius_5xl)

    /** How far the sheet is below its full height, in px; 0 is full. */
    private var offset = 0f
        set(value) {
            if (field == value) return
            field = value
            place()
        }
    /** How far it has grown from [from] into the sheet: 0 the control, 1 the sheet. */
    private var grown = 1f
        set(value) {
            field = value
            place()
        }
    /** How far the finger has pulled it past full height, in px, and how far along its preview the back gesture is. */
    private var over = 0f
        set(value) {
            field = value
            place()
        }
    private var leaning = 0f
        set(value) {
            field = value
            place()
        }
    private val shape = RectF()
    private val shaded = Rect()

    /** Puts the sheet, its glass and the dim where the drag, the growth and the back gesture have them. */
    private fun place() {
        val height = card.height.toFloat()
        val width = card.width.toFloat()
        sheet.translationY = offset
        // The bar stays on screen while the sheet is at half height.
        bottomBar.translationY = -offset.coerceAtLeast(0f)
        if (height <= 0f) return
        scrim.alpha = (1f - offset / height).coerceIn(0f, 1f) * (1f - leaning * LEAN_DIM)
        val stretch = SurfaceSpec.stretch(over, density)
        val shrink = 1f - (1f - SurfaceSpec.BACK_SCALE) * leaning
        val wide = shrink * (1f - stretch * SurfaceSpec.SQUEEZE_SHARE)
        sheet.pivotX = width / 2f
        // Its foot stays where it is while the rest gives.
        sheet.pivotY = height - offset
        sheet.scaleX = wide
        sheet.scaleY = shrink * (1f + stretch)
        shape.set(width / 2f * (1f - wide), height - (height - offset) * sheet.scaleY, width / 2f * (1f + wide), height)
        var round = radius
        val start = from
        val growing = grown < 1f && start != null
        if (growing) {
            // The sheet's own coordinates start at the card's corner; the control was measured in the window.
            val t = grown.coerceIn(0f, 1f)
            val left = start!!.left - card.left
            val right = start.right - card.left
            shape.left = left + (shape.left - left) * t
            shape.right = right + (shape.right - right) * t
            shape.bottom = (start.bottom - card.top).let { it + (height - it) * t }
            shape.top = minOf(shape.top, shape.bottom - start.height())
            round = start.height() / 2f + (radius - start.height() / 2f) * t
            sheet.alpha = ((t - CONTENT_FROM) / (1f - CONTENT_FROM)).coerceIn(0f, 1f)
        } else sheet.alpha = 1f
        if (growing != clipping) {
            clipping = growing
            sheet.clipToOutline = growing || backdrop == null
        }
        cut.set(shape)
        cut.offset(0f, -offset)
        cutRound = round
        if (growing) sheet.invalidateOutline()
        // The glass is shaded in whole pixels: a frame that moves it by less keeps what is on screen.
        shape.round(now)
        if (now == shaded && round == shadedRound) return
        shaded.set(now)
        shadedRound = round
        backdrop?.setShape(shape, round)
    }

    private val now = Rect()
    private var shadedRound = -1f
    /** The part of the sheet inside its shape while it grows, in the sheet's own coordinates. */
    private val cut = RectF()
    private var cutRound = 0f
    private var clipping = false
    private val density = activity.resources.displayMetrics.density
    private val growth = DesignSpring(this, property("pickerGrowth", { it.grown }, { s, v -> s.grown = v }), SurfaceSpec.openAcross, 0.002f)
    private val letOut = DesignSpring(this, property("pickerOver", { it.over }, { s, v -> s.over = v }), SurfaceSpec.settle, 0.5f)
    private val straighten = DesignSpring(this, property("pickerLean", { it.leaning }, { s, v -> s.leaning = v }), SurfaceSpec.settle, 0.002f)
    private val halfOffset: Float get() = (card.height - root.height * HALF_SHARE).coerceAtLeast(0f)
    private val spring = DesignSpring(this, property("pickerOffset", { it.offset }, { s, v -> s.offset = v }), SurfaceSpec.settle)

    private val albumButton = chip("")
    private val searchButton = ImageButton(activity)
    private val header = LinearLayout(activity)
    private val content = FrameLayout(activity)
    private val searchPart = lazy(LazyThreadSafetyMode.NONE, ::buildSearch)
    private val searchField by searchPart
    private val searching get() = searchPart.isInitialized() && searchField.visibility == View.VISIBLE
    private val filesButton = chip(activity.getString(R.string.media_picker_files))
    private val systemButton = chip(activity.getString(R.string.media_picker_system))
    private val limitedPart = lazy(LazyThreadSafetyMode.NONE, ::buildLimited)
    private val limitedBanner by limitedPart
    internal val grid = RecyclerView(activity)
    private val gridLayout = LinearLayoutManager(activity)
    private val emptyPart = lazy(LazyThreadSafetyMode.NONE, ::buildEmpty)
    private val empty by emptyPart
    private val albumList by lazy(LazyThreadSafetyMode.NONE, ::buildAlbums)
    private val selectedStrip = LinearLayout(activity)
    private val addButton = TextView(activity)
    private val bottomBar = LinearLayout(activity)
    private val peekPart = lazy(LazyThreadSafetyMode.NONE, ::buildPeek)
    private val peek by peekPart
    private val peeking get() = peekPart.isInitialized() && peek.visibility == View.VISIBLE
    private var peekLoad: Job? = null

    private val gridAdapter = GridAdapter()

    private val back = object : OnBackPressedCallback(true) {
        override fun handleOnBackProgressed(backEvent: BackEventCompat) {
            straighten.cancel()
            leaning = SurfaceSpec.backProgress(backEvent.progress)
        }

        override fun handleOnBackCancelled() = straighten.animateTo(0f)

        override fun handleOnBackPressed() {
            if (peeking) hidePeek()
            else if (searching) showSearch(false)
            else if (albumsUp) showAlbums(false)
            else return dismiss()
            straighten.animateTo(0f)
        }
    }

    init {
        build()
    }

    private var prepared = 0

    /** Does the next small part of getting ready; false when there is no more to do. */
    fun prepare(): Boolean {
        if (removed) return false
        when (prepared++) {
            0 -> scope.launch {
                val page = withContext(Dispatchers.IO) { runCatching { library.page(null, 0, FIRST_PAGE) }.getOrDefault(emptyList()) }
                if (layer.parent == null) ready = page
                thumbnails.prefetch(page.take(FIRST_SCREEN))
            }
            in 1..FIRST_ROWS -> grid.recycledViewPool.putRecycledView(gridAdapter.createViewHolder(grid, CELLS))
            else -> return false
        }
        return true
    }

    /** Puts it in the window, growing out of [from] there, or rising from the foot without one. */
    fun show(from: RectF? = null) {
        this.from = from
        val page = if (LiquidGlass.enabled) GlassPage.of(root) else null
        root.addView(layer, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val insets = ViewCompat.getRootWindowInsets(root)
            ?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val margin = style.dp(MARGIN_DP)
        val top = (insets?.top ?: 0) + margin
        card.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            .apply { setMargins(margin, top, margin, 0) }
        sheet.setPadding(0, 0, 0, insets?.bottom ?: 0)
        sheet.translationY = root.height.toFloat()
        activity.onBackPressedDispatcher.addCallback(back)
        card.post {
            if (removed) return@post
            installMaterial(page, margin, top)
            if (from != null && ComposerStyle.motionEnabled) {
                grown = 0f
                offset = (from.top - card.top).coerceIn(0f, card.height.toFloat())
            } else offset = card.height.toFloat()
            // The first frame with the glass is the slowest; the spring waits it out, or it would jump that far.
            var risen = false
            val rise = Runnable {
                if (!risen && !removed && !closing) {
                    spring.animateTo(halfOffset)
                    growth.animateTo(1f)
                }
                risen = true
            }
            card.viewTreeObserver.registerFrameCommitCallback(rise)
            // A window that is not drawing yet commits no frame.
            card.postDelayed(rise, RISE_WITHIN_MS)
        }
        refresh()
    }

    /** Reads access and the media again: after a permission answer, or on opening. */
    fun refresh() {
        val limited = access() == MediaAccess.LIMITED
        if (limited || limitedPart.isInitialized()) limitedBanner.visibility = if (limited) View.VISIBLE else View.GONE
        albums = emptyList()
        albumsLoading?.cancel()
        albumsLoading = null
        restart()
        if (albumsUp) loadAlbums()
    }

    /** Counting every folder reads the whole library, so it waits until the folders are asked for. */
    private fun loadAlbums() {
        if (albumsLoading != null) return
        albumsLoading = scope.launch {
            val allName = activity.getString(R.string.media_picker_recents)
            albums = withContext(Dispatchers.IO) { runCatching { library.albums(allName) }.getOrDefault(emptyList()) }
            if (albumsUp) albumList.adapter?.notifyDataSetChanged()
        }
    }

    fun dismiss() {
        if (closing) return
        closing = true
        close { actions.closed() }
    }

    /** Takes the sheet away at once, with no answer: its composer is going. */
    fun remove() {
        closing = true
        gone()
    }

    private fun finish(then: () -> Unit) {
        if (closing) return
        closing = true
        close(then)
    }

    private fun close(then: () -> Unit) {
        back.isEnabled = false
        hidePeek()
        val end = card.height.toFloat()
        if (!ComposerStyle.motionEnabled || end <= 0f) {
            gone()
            then()
            return
        }
        spring.animation.addEndListener(object : DynamicAnimation.OnAnimationEndListener {
            override fun onAnimationEnd(animation: DynamicAnimation<*>, canceled: Boolean, value: Float, velocity: Float) {
                animation.removeEndListener(this)
                gone()
                then()
            }
        })
        spring.animateTo(end)
    }

    private fun gone() {
        if (removed) return
        removed = true
        back.remove()
        scope.cancel()
        hideKeyboard()
        root.removeView(layer)
    }

    private fun installMaterial(page: GlassPage?, margin: Int, top: Int) {
        val bounds = RectF(margin.toFloat(), top.toFloat(), (margin + card.width).toFloat(), (top + card.height).toFloat())
        if (page != null && card.isHardwareAccelerated && card.width > 0 && card.height > 0) {
            backdrop = GlassBackdrop(activity, page, bounds, radius, shadow = true)
            card.background = backdrop
        } else {
            sheet.solidSurface(radius, bottomCorners = false)
        }
        sheet.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                if (clipping) outline.setRoundRect(cut.left.toInt(), cut.top.toInt(), cut.right.toInt(), cut.bottom.toInt(), cutRound)
                else outline.setRoundRect(0, 0, view.width, view.height + radius.toInt(), radius)
            }
        }
        if (backdrop != null) sheet.foreground = SurfaceLight(activity, radius, bottomCorners = false)
    }

    private fun build() {
        scrim.setBackgroundColor(SCRIM)
        scrim.alpha = 0f
        scrim.contentDescription = activity.getString(R.string.shell_close)
        scrim.setOnClickListener { dismiss() }
        layer.addView(scrim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        layer.addView(card)
        sheet.orientation = LinearLayout.VERTICAL
        sheet.isClickable = true
        sheet.accessibilityPaneTitle = activity.getString(R.string.media_picker_title)
        card.addView(sheet, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        sheet.addView(View(activity).apply {
            background = GradientDrawable().apply { setColor(style.borderPrimary); cornerRadius = style.dp(3f) }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(style.dp(36), style.dp(5)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = style.dp(8)
        })

        header.apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(style.dp(12), style.dp(8), style.dp(12), style.dp(8))
        }
        albumButton.setOnClickListener { showAlbums(!albumsUp) }
        filesButton.setOnClickListener { finish(actions::files) }
        systemButton.setOnClickListener { finish(actions::systemPicker) }
        header.addView(albumButton)
        header.addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f))
        searchButton.apply {
            setImageResource(R.drawable.ic_tab_search)
            setColorFilter(style.fgPrimary)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            val inset = style.dp(10)
            setPadding(inset, inset, inset, inset)
            background = GradientDrawable().apply { setColor(style.bgQuaternary); cornerRadius = style.dp(20f) }
            contentDescription = activity.getString(R.string.media_picker_search)
            setOnClickListener { showSearch(!searching) }
        }
        header.addView(searchButton, LinearLayout.LayoutParams(style.dp(40), style.dp(40)).apply { marginEnd = style.dp(8) })
        filesButton.visibility = if (imagesOnly) View.GONE else View.VISIBLE
        header.addView(filesButton)
        header.addView(systemButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { marginStart = style.dp(8) })
        sheet.addView(header)
        grid.layoutManager = gridLayout
        grid.adapter = gridAdapter
        grid.itemAnimator = null
        grid.setHasFixedSize(true)
        grid.setItemViewCacheSize(KEPT_ROWS)
        grid.recycledViewPool.setMaxRecycledViews(CELLS, POOLED_ROWS)
        gridLayout.initialPrefetchItemCount = KEPT_ROWS
        grid.setPadding(0, 0, 0, style.dp(BAR_DP))
        grid.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (gridLayout.findLastVisibleItemPosition() >= rows.size - PREFETCH_ROWS) loadMore()
                if (dy != 0) heading = if (dy > 0) 1 else -1
                // A fling outruns any reading ahead; it only takes turns from the cells on screen.
                if (abs(dy) < style.dp(FAST_DP)) readAhead()
            }

            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    readAhead()
                    settled()
                } else thumbnails.rest()
            }
        })
        content.addView(grid, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        sheet.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        bottomBar.apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(style.dp(12), style.dp(8), style.dp(12), style.dp(8))
            // The grid runs out under it, on the glass and off it.
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(ColorUtils.setAlphaComponent(style.bgPrimary, 0), ColorUtils.setAlphaComponent(style.bgPrimary, 0xCC), style.bgPrimary))
            visibility = View.GONE
        }
        grid.clipToPadding = false
        selectedStrip.gravity = Gravity.CENTER_VERTICAL
        // Each keeps the width of one of at least eight, so one pick does not fill the bar.
        repeat(maxOf(STRIP_SLOTS, limit)) { selectedStrip.addView(View(activity), stripSlot()) }
        bottomBar.addView(selectedStrip, LinearLayout.LayoutParams(0, style.dp(STRIP_DP), 1f))
        addButton.apply {
            style.applyText(this, DesignTypography.Level.REGULAR)
            setTextColor(style.onBrand)
            gravity = Gravity.CENTER
            minimumHeight = style.dp(48)
            setPadding(style.dp(20), 0, style.dp(20), 0)
            background = GradientDrawable().apply { setColor(style.brand); cornerRadius = style.dp(24f) }
            isFocusable = true
            setOnClickListener {
                val uris = selection.items.map { it.uri }
                if (uris.isNotEmpty()) finish { actions.picked(uris) }
            }
        }
        bottomBar.addView(addButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, style.dp(48))
            .apply { marginStart = style.dp(8) })
        // Over the grid, whose room for it never changes: a first pick lays out the bar and nothing else.
        content.addView(bottomBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM))

        updateAlbumButton()
    }

    private fun buildSearch() = EditText(activity).apply {
        hint = activity.getString(R.string.media_picker_search_hint)
        style.applyText(this, DesignTypography.Level.REGULAR)
        setTextColor(style.textPrimary)
        setHintTextColor(style.textPlaceholder)
        setPadding(style.dp(14), 0, style.dp(14), 0)
        background = GradientDrawable().apply { setColor(style.bgQuaternary); cornerRadius = style.dp(20f) }
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_ACTION_SEARCH
        visibility = View.GONE
        setOnEditorActionListener { _, _, _ -> hideKeyboard(); true }
        doAfterTextChanged { searchFor(it?.toString().orEmpty()) }
        sheet.addView(this, sheet.indexOfChild(header) + 1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, style.dp(44))
            .apply { setMargins(style.dp(12), 0, style.dp(12), style.dp(8)) })
    }

    private fun buildLimited() = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(style.dp(16), style.dp(4), style.dp(12), style.dp(8))
        visibility = View.GONE
        addView(TextView(activity).apply {
            setText(R.string.media_picker_limited)
            style.applyText(this, DesignTypography.Level.SMALL)
            setTextColor(style.textTertiary)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(chip(activity.getString(R.string.media_picker_select_more)).apply {
            setOnClickListener { actions.selectMore() }
        })
        sheet.addView(this, sheet.indexOfChild(content))
    }

    private fun buildEmpty() = TextView(activity).apply {
        setText(R.string.media_picker_empty)
        style.applyText(this, DesignTypography.Level.REGULAR)
        setTextColor(style.textTertiary)
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(0, style.dp(160), 0, 0)
        content.addView(this, content.indexOfChild(grid) + 1)
    }

    private fun buildAlbums() = RecyclerView(activity).apply {
        layoutManager = LinearLayoutManager(activity)
        adapter = AlbumAdapter()
        visibility = View.GONE
        content.addView(this, content.indexOfChild(grid) + 1,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun buildPeek() = MediaPeek(activity) { hidePeek() }.apply {
        setBackgroundColor(PEEK_DIM)
        visibility = View.GONE
        contentDescription = activity.getString(R.string.media_picker_close_preview)
        layer.addView(this, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun chip(text: String) = TextView(activity).apply {
        this.text = text
        style.applyText(this, DesignTypography.Level.REGULAR)
        setTextColor(style.textPrimary)
        gravity = Gravity.CENTER
        minimumHeight = style.dp(40)
        minHeight = style.dp(40)
        setPadding(style.dp(14), 0, style.dp(14), 0)
        background = GradientDrawable().apply { setColor(style.bgQuaternary); cornerRadius = style.dp(20f) }
        isFocusable = true
        isClickable = true
    }

    private fun updateAlbumButton() {
        albumButton.maxWidth = style.dp(ALBUM_DP)
        albumButton.maxLines = 1
        albumButton.ellipsize = TextUtils.TruncateAt.MIDDLE
        val name = album?.name?.takeIf { it.isNotEmpty() } ?: activity.getString(R.string.media_picker_recents)
        albumButton.text = "$name ▾"
        albumButton.contentDescription = activity.getString(R.string.media_picker_albums, name)
    }

    private fun showAlbums(show: Boolean) {
        if (show == albumsUp) return
        albumsUp = show
        // The folders come down from their button as the grid sinks back, and the other way round; either may turn mid-way.
        albumList.pivotY = 0f
        folders.animateTo(if (show) 1f else 0f)
        if (show) {
            loadAlbums()
            spring.animateTo(0f)
        }
    }

    private var albumsUp = false
    /** 0 with the grid, 1 with the folders. */
    private var foldersShown = 0f
        set(value) {
            field = value
            val t = value.coerceIn(0f, 1f)
            albumList.visibility = if (value > 0.01f) View.VISIBLE else View.GONE
            albumList.alpha = t
            albumList.translationY = -(1f - value) * style.dp(24)
            albumList.scaleY = SurfaceSpec.ENTER_SCALE + (1f - SurfaceSpec.ENTER_SCALE) * value
            grid.visibility = if (value > 0.99f) View.INVISIBLE else View.VISIBLE
            // Gone before the folders read, so no row shows through another.
            grid.alpha = (1f - t * 2f).coerceIn(0f, 1f)
        }
    private val folders = DesignSpring(this, property("pickerFolders", { it.foldersShown }, { s, v -> s.foldersShown = v }), SurfaceSpec.openAcross, 0.004f)

    private fun showSearch(show: Boolean) {
        searchField.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            showAlbums(false)
            spring.animateTo(0f)
            searchField.requestFocus()
            WindowCompat.getInsetsController(activity.window, searchField).show(WindowInsetsCompat.Type.ime())
        } else {
            hideKeyboard()
            searchField.setText("")
        }
    }

    private fun hideKeyboard() {
        if (!searchPart.isInitialized() || !searchField.hasFocus()) return
        WindowCompat.getInsetsController(activity.window, searchField).hide(WindowInsetsCompat.Type.ime())
        searchField.clearFocus()
    }

    private fun searchFor(text: String) {
        val words = text.trim()
        if (words == search) return
        searchWait?.cancel()
        searchWait = scope.launch {
            delay(SEARCH_DELAY_MS)
            search = words
            restart()
        }
    }

    private fun newRows() = MediaRows(COLUMNS, camera = album == null && !imagesOnly && search.isEmpty(), LocalDate.now(), ZoneId.systemDefault())

    /** The grid from its newest item again: another folder, other words, or other access. */
    private fun restart() {
        loading?.cancel()
        loading = null
        read = 0
        seen.clear()
        complete = false
        aheadOf = -1
        rows = newRows()
        val first = ready
        ready = emptyList()
        // What was read ahead is there in the first frame; the library is asked again all the same.
        if (first.isNotEmpty() && album == null && search.isEmpty()) {
            rows.append(first)
            checking = first
        }
        gridAdapter.notifyDataSetChanged()
        if (emptyPart.isInitialized()) empty.visibility = View.GONE
        gridLayout.scrollToPositionWithOffset(0, 0)
        loadMore()
    }

    private fun loadMore() {
        if (complete || loading?.isActive == true || removed) return
        val bucket = album?.id
        val from = read
        val words = search
        val into = rows
        // The first page only has to fill the sheet, so it is on screen while the sheet is still rising.
        val count = if (from == 0) FIRST_PAGE else PAGE
        loading = scope.launch {
            val page = withContext(Dispatchers.IO) { runCatching { library.page(bucket, from, count, words) }.getOrDefault(emptyList()) }
            complete = page.size < count
            read += page.size
            // Not while the list is laying itself out, which a scroll may have asked from.
            grid.post { if (rows === into) arrived(page) }
        }
    }

    /** The first page of an opening that already shows one it read ahead: the same leaves the grid as it is. */
    private var checking: List<MediaItem>? = null

    private fun arrived(page: List<MediaItem>) {
        val shown = checking
        checking = null
        if (shown == null) return added(page)
        if (removed) return
        if (shown == page) {
            page.forEach { seen.add(it.id) }
            return settled()
        }
        rows = newRows()
        gridAdapter.notifyDataSetChanged()
        added(page)
    }

    /** At rest, the pictures further on are made ready for a fling through them. */
    private fun settled() {
        if (removed || grid.scrollState != RecyclerView.SCROLL_STATE_IDLE) return
        val edge = gridLayout.findLastVisibleItemPosition().coerceAtLeast(0)
        val next = ArrayList<MediaItem>()
        var position = edge
        while (position < rows.size && next.size < PREPARED) (rows[position++] as? MediaRow.Cells)?.let { next += it.items }
        thumbnails.prepare(next)
    }

    private fun added(page: List<MediaItem>) {
        if (removed) return
        // A photo taken meanwhile moves every offset by one, and the next page starts with an item already here.
        val change = rows.append(page.filter { seen.add(it.id) })
        if (change.changed >= 0) gridAdapter.notifyItemChanged(change.changed)
        if (change.added > 0) gridAdapter.notifyItemRangeInserted(rows.size - change.added, change.added)
        settled()
        val nothing = complete && read == 0
        if (nothing || emptyPart.isInitialized()) empty.visibility = if (nothing) View.VISIBLE else View.GONE
    }

    /** Reads the thumbnails of the next rows the way the grid is going. */
    private fun readAhead() {
        val edge = if (heading > 0) gridLayout.findLastVisibleItemPosition() else gridLayout.findFirstVisibleItemPosition()
        if (edge < 0 || edge == aheadOf) return
        aheadOf = edge
        val next = ArrayList<MediaItem>(AHEAD_ROWS * COLUMNS)
        for (step in 1..AHEAD_ROWS) {
            val position = edge + step * heading
            if (position !in 0 until rows.size) break
            (rows[position] as? MediaRow.Cells)?.let { next += it.items }
        }
        thumbnails.prefetch(next)
    }

    private fun toggle(item: MediaItem) {
        val replaced = if (limit == 1) selection.items.firstOrNull() else null
        if (!selection.toggle(item)) {
            SurfaceTick.REJECT.on(grid)
            Notice.show(activity, activity.getString(R.string.composer_attach_limit, limit))
            return
        }
        // Orders change for every picked cell, so all cells on screen follow.
        for (index in 0 until grid.childCount) {
            val row = grid.getChildAt(index) as? LinearLayout ?: continue
            for (column in 0 until row.childCount) {
                val cell = row.getChildAt(column) as? MediaCellView ?: continue
                val shown = cell.item ?: continue
                cell.selected(selection.order(shown), moving = true)
            }
        }
        grid.selectionTick()
        if (replaced != null && replaced.id != item.id) unstrip(replaced)
        if (selection.order(item) > 0) strip(item) else unstrip(item)
        updateBottomBar()
    }

    private fun stripSlot() = LinearLayout.LayoutParams(0, style.dp(STRIP_DP), 1f).apply { marginEnd = style.dp(4) }

    /** Puts [item]'s picture in the first free slot of the bar. */
    private fun strip(item: MediaItem) {
        val index = selection.size - 1
        val thumb = ImageView(activity).apply {
            tag = item.id
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply { setColor(style.bgQuaternary); cornerRadius = style.dp(8f) }
            clipToOutline = true
            setOnClickListener { toggle(item) }
        }
        thumbnails.load(item) { thumb.setImageBitmap(it) }
        selectedStrip.removeViewAt(index)
        selectedStrip.addView(thumb, index, stripSlot())
    }

    private fun unstrip(item: MediaItem) {
        val thumb = selectedStrip.findViewWithTag<View>(item.id) ?: return
        selectedStrip.removeView(thumb)
        selectedStrip.addView(View(activity), stripSlot())
    }

    private fun updateBottomBar() {
        val count = selection.size
        bottomBar.visibility = if (count == 0) View.GONE else View.VISIBLE
        if (count == 0) return
        for (index in 0 until count) {
            selectedStrip.getChildAt(index).contentDescription = activity.getString(R.string.media_picker_remove, index + 1)
        }
        addButton.text = activity.resources.getQuantityString(R.plurals.media_picker_add, count, count)
    }

    private fun showPeek(item: MediaItem, cell: View) {
        peek.clear()
        peek.open(cell)
        SurfaceTick.HOLD.on(grid)
        // What the grid already has, at once, until the larger one is read.
        thumbnails.load(item) { if (peeking) peek.show(it) }?.cancel()
        peekLoad?.cancel()
        val size = android.util.Size(root.width.coerceAtLeast(1), root.height.coerceAtLeast(1))
        peekLoad = scope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                runCatching { activity.contentResolver.loadThumbnail(item.uri, size, null) }.getOrNull()
            }
            peek.show(bitmap)
        }
    }

    private fun hidePeek() {
        peekLoad?.cancel()
        if (peekPart.isInitialized()) peek.leave()
    }

    private fun recycle(row: View) {
        if (row !is LinearLayout) return
        for (column in 0 until row.childCount) (row.getChildAt(column) as? MediaCellView)?.clear()
    }

    private fun heading(row: MediaRow.Heading): String = when (row.kind) {
        MediaRow.Heading.Kind.TODAY -> activity.getString(R.string.media_picker_today)
        MediaRow.Heading.Kind.YESTERDAY -> activity.getString(R.string.media_picker_yesterday)
        MediaRow.Heading.Kind.MONTH -> DateTimeFormatter.ofPattern(
            android.text.format.DateFormat.getBestDateTimePattern(Locale.getDefault(), "yyyyMMMM"),
        ).format(row.day)
    }

    private class Holder(view: View) : RecyclerView.ViewHolder(view)

    private val pick = View.OnClickListener { cell ->
        val item = (cell as MediaCellView).item
        if (item != null) toggle(item) else finish(actions::camera)
    }
    private val hold = View.OnLongClickListener { cell -> (cell as MediaCellView).item?.let { showPeek(it, cell) } != null }

    private inner class GridAdapter : RecyclerView.Adapter<Holder>() {
        init {
            setHasStableIds(true)
        }

        override fun getItemCount() = rows.size

        override fun getItemId(position: Int) = rows[position].id

        override fun getItemViewType(position: Int) = if (rows[position] is MediaRow.Heading) HEADING else CELLS

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = if (viewType == HEADING) TextView(activity).apply {
                style.applyText(this, DesignTypography.Level.SMALL)
                setTextColor(style.textTertiary)
                setPadding(style.dp(16), style.dp(12), style.dp(16), style.dp(6))
                isAccessibilityHeading = true
            } else LinearLayout(activity).apply {
                setPadding(style.dp(4), 0, style.dp(4), 0)
                repeat(COLUMNS) {
                    addView(MediaCellView(activity, paints).apply {
                        setOnClickListener(pick)
                        setOnLongClickListener(hold)
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        .apply { setMargins(style.dp(1), style.dp(1), style.dp(1), style.dp(1)) })
                }
            }
            view.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            return Holder(view)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            when (val row = rows[position]) {
                is MediaRow.Heading -> (holder.itemView as TextView).text = heading(row)
                is MediaRow.Cells -> bind(holder.itemView as LinearLayout, row)
            }
        }

        private fun bind(line: LinearLayout, row: MediaRow.Cells) {
            for (column in 0 until COLUMNS) {
                val cell = line.getChildAt(column) as MediaCellView
                val item = row.items.getOrNull(if (row.camera) column - 1 else column)
                val camera = row.camera && column == 0
                cell.visibility = if (camera || item != null) View.VISIBLE else View.INVISIBLE
                when {
                    camera -> cell.camera()
                    item != null -> cell.bind(item, selection.order(item), thumbnails)
                    else -> cell.clear()
                }
            }
        }

        override fun onViewRecycled(holder: Holder) = recycle(holder.itemView)
    }

    private inner class AlbumAdapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = albums.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val line = LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(style.dp(16), style.dp(6), style.dp(16), style.dp(6))
                isFocusable = true
                addView(ImageView(activity).apply { scaleType = ImageView.ScaleType.CENTER_CROP },
                    LinearLayout.LayoutParams(style.dp(56), style.dp(56)))
                addView(TextView(activity).apply {
                    style.applyText(this, DesignTypography.Level.LARGE)
                    setTextColor(style.textPrimary)
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = style.dp(12) })
                addView(TextView(activity).apply {
                    style.applyText(this, DesignTypography.Level.SMALL)
                    setTextColor(style.textTertiary)
                })
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            return Holder(line)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val entry = albums[position]
            val line = holder.itemView as LinearLayout
            val cover = line.getChildAt(0) as ImageView
            (cover.tag as? Job)?.cancel()
            cover.setImageDrawable(null)
            cover.tag = entry.cover?.let { item -> thumbnails.load(item) { cover.setImageBitmap(it) } }
            (line.getChildAt(1) as TextView).text = entry.name
            (line.getChildAt(2) as TextView).text = entry.count.toString()
            line.setOnClickListener {
                album = entry.takeIf { it.id != null }
                updateAlbumButton()
                showAlbums(false)
                restart()
            }
        }
    }

    /** The sheet's column, which takes a vertical drag from its list when the list has nothing left to give. */
    private inner class DragColumn(context: Context) : LinearLayout(context) {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var downOffset = 0f
        private var dragging = false
        private var velocity: VelocityTracker? = null

        override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
            // The sheet moves under the finger, so the finger is read on the screen, not on the sheet.
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> start(event)
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (abs(dy) > slop && abs(dy) > abs(dx)) {
                        val list = if (albumsUp) albumList else grid
                        if ((dy > 0 && !list.canScrollVertically(-1)) || (dy < 0 && offset > 0f)) {
                            dragging = true
                            downY = event.rawY
                        }
                    }
                }
            }
            return dragging
        }

        private fun start(event: MotionEvent) {
            spring.cancel()
            letOut.cancel()
            downX = event.rawX
            downY = event.rawY
            downOffset = offset
            dragging = false
            velocity?.recycle()
            velocity = VelocityTracker.obtain()
            track(event)
        }

        private fun track(event: MotionEvent) {
            val moved = MotionEvent.obtain(event)
            moved.setLocation(event.rawX, event.rawY)
            velocity?.addMovement(moved)
            moved.recycle()
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            track(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && abs(event.rawY - downY) > slop) {
                        dragging = true
                        downY = event.rawY
                    }
                    if (dragging) {
                        val at = downOffset + event.rawY - downY
                        over = (-at).coerceAtLeast(0f)
                        offset = at.coerceAtLeast(0f)
                        arm(offset > halfOffset + (card.height - halfOffset) * DISMISS_SHARE)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    velocity?.computeCurrentVelocity(1000)
                    val speed = velocity?.yVelocity ?: 0f
                    velocity?.recycle()
                    velocity = null
                    if (dragging) settle(speed)
                    dragging = false
                }
            }
            return true
        }

        private var armed = false

        /** A tick as letting go starts to mean closing, and one as it stops. */
        private fun arm(now: Boolean) {
            if (now == armed) return
            armed = now
            (if (now) SurfaceTick.ARM else SurfaceTick.DISARM).on(this)
        }

        private fun settle(speed: Float) {
            armed = false
            if (over > 0f) letOut.animateTo(0f)
            val half = halfOffset
            val end = card.height.toFloat()
            val fling = style.dp(FLING_DP)
            when {
                speed > fling && offset >= half * 0.5f -> dismiss()
                offset > half + (end - half) * DISMISS_SHARE -> dismiss()
                speed > fling -> spring.animateTo(half, speed)
                speed < -fling || offset < half / 2 -> spring.animateTo(0f, speed)
                else -> spring.animateTo(half, speed)
            }
        }
    }

    private companion object {
        const val COLUMNS = 4
        const val PAGE = 240
        const val PREFETCH_ROWS = 12
        const val ALBUM_DP = 128
        const val RISE_WITHIN_MS = 40L
        const val FIRST_PAGE = 48
        /** What a sheet made ahead has ready: the pictures and rows of its first screen. */
        const val FIRST_SCREEN = 32
        const val FIRST_ROWS = 9
        /** How many pictures past the screen have a glance made while the grid rests. */
        const val PREPARED = 480
        const val AHEAD_ROWS = 6
        const val KEPT_ROWS = 4
        const val POOLED_ROWS = 24
        const val FAST_DP = 60
        const val MAX_SHEET_DP = 720
        const val SEARCH_DELAY_MS = 200L
        const val MARGIN_DP = 6
        const val STRIP_DP = 40
        const val STRIP_SLOTS = 8
        const val BAR_DP = 64
        const val FLING_DP = 1200
        const val HALF_SHARE = 0.6f
        const val DISMISS_SHARE = 0.35f
        const val LEAN_DIM = 0.4f
        /** How far the shape has grown before its content starts to show. */
        const val CONTENT_FROM = 0.45f
        const val SCRIM = 0x40000000
        const val PEEK_DIM = 0xE6000000.toInt()
        const val HEADING = 0
        const val CELLS = 1

        fun property(name: String, get: (MediaPickerSheet) -> Float, set: (MediaPickerSheet, Float) -> Unit) =
            object : FloatPropertyCompat<MediaPickerSheet>(name) {
                override fun getValue(target: MediaPickerSheet) = get(target)
                override fun setValue(target: MediaPickerSheet, value: Float) = set(target, value)
            }
    }
}
