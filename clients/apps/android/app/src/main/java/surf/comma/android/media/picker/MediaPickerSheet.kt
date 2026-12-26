package surf.comma.android.media.picker

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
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
import surf.comma.android.ui.theme.DesignMotion
import surf.comma.android.ui.theme.DesignSpring
import surf.comma.android.ui.theme.DesignTypography
import surf.comma.android.ui.widget.GlassBackdrop
import surf.comma.android.ui.widget.LiquidGlass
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
 */
internal class MediaPickerSheet(
    private val activity: ComponentActivity,
    private val limit: Int,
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
    private val thumbnails = readThumbnail?.let { read -> MediaThumbnails(scope) { item, _ -> read(item) } }
        ?: MediaThumbnails(activity.contentResolver, scope,
            (minOf(activity.resources.displayMetrics.widthPixels, style.dp(MAX_SHEET_DP)) / COLUMNS).coerceAtLeast(1))
    /** How many items the grid has read, which is where its next page starts. */
    private var read = 0
    private val seen = HashSet<Long>()
    private var album: MediaAlbum? = null
    private var searching: Job? = null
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
            sheet.translationY = value
            // The bar stays on screen while the sheet is at half height.
            bottomBar.translationY = -value.coerceAtLeast(0f)
            val height = card.height.toFloat()
            if (height <= 0f) return
            scrim.alpha = (1f - value / height).coerceIn(0f, 1f)
            // The glass is shaded in whole pixels: a frame that moves it by less keeps what is on screen.
            val top = value.coerceAtLeast(0f).roundToInt()
            if (top == glassTop) return
            glassTop = top
            backdrop?.setShape(RectF(0f, top.toFloat(), card.width.toFloat(), height), radius)
        }
    private var glassTop = -1
    private val halfOffset: Float get() = (card.height - root.height * HALF_SHARE).coerceAtLeast(0f)
    private val spring = DesignSpring(this, object : FloatPropertyCompat<MediaPickerSheet>("pickerOffset") {
        override fun getValue(target: MediaPickerSheet) = target.offset
        override fun setValue(target: MediaPickerSheet, value: Float) { target.offset = value }
    }, DesignMotion.springSpatial)

    private val albumButton = chip("")
    private val searchButton = ImageButton(activity)
    private val searchField = EditText(activity)
    private val filesButton = chip(activity.getString(R.string.media_picker_files))
    private val systemButton = chip(activity.getString(R.string.media_picker_system))
    private val limitedBanner = LinearLayout(activity)
    internal val grid = RecyclerView(activity)
    private val gridLayout = LinearLayoutManager(activity)
    private val empty = TextView(activity)
    private val albumList = RecyclerView(activity)
    private val selectedStrip = LinearLayout(activity)
    private val addButton = TextView(activity)
    private val bottomBar = LinearLayout(activity)
    private val peek = MediaPeek(activity) { hidePeek() }
    private var peekLoad: Job? = null

    private val gridAdapter = GridAdapter()

    private val back = object : OnBackPressedCallback(true) {
        private var from = 0f

        override fun handleOnBackStarted(backEvent: BackEventCompat) {
            spring.cancel()
            from = offset
        }

        override fun handleOnBackProgressed(backEvent: BackEventCompat) {
            offset = from + backEvent.progress * (card.height - from) * BACK_PREVIEW
        }

        override fun handleOnBackCancelled() = spring.animateTo(from)

        override fun handleOnBackPressed() {
            if (peek.visibility == View.VISIBLE) {
                hidePeek()
                spring.animateTo(from)
            } else if (searchField.visibility == View.VISIBLE) {
                showSearch(false)
                spring.animateTo(from)
            } else if (albumList.visibility == View.VISIBLE) {
                showAlbums(false)
                spring.animateTo(from)
            } else dismiss()
        }
    }

    init {
        build()
    }

    fun show() {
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
            installMaterial(margin, top)
            offset = card.height.toFloat()
            // The first frame with the glass is the slowest; the spring waits it out, or it would jump that far.
            var risen = false
            val rise = Runnable {
                if (!risen && !removed && !closing) spring.animateTo(halfOffset)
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
        limitedBanner.visibility = if (access() == MediaAccess.LIMITED) View.VISIBLE else View.GONE
        albums = emptyList()
        albumsLoading?.cancel()
        albumsLoading = null
        restart()
        if (albumList.visibility == View.VISIBLE) loadAlbums()
    }

    /** Counting every folder reads the whole library, so it waits until the folders are asked for. */
    private fun loadAlbums() {
        if (albumsLoading != null) return
        albumsLoading = scope.launch {
            val allName = activity.getString(R.string.media_picker_recents)
            albums = withContext(Dispatchers.IO) { runCatching { library.albums(allName) }.getOrDefault(emptyList()) }
            albumList.adapter?.notifyDataSetChanged()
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

    private fun installMaterial(margin: Int, top: Int) {
        val bounds = RectF(margin.toFloat(), top.toFloat(), (margin + card.width).toFloat(), (top + card.height).toFloat())
        if (LiquidGlass.enabled && card.isHardwareAccelerated && card.width > 0 && card.height > 0) {
            backdrop = GlassBackdrop(activity, root, layer, bounds, radius, shadow = true)
            card.background = backdrop
        } else {
            sheet.background = GradientDrawable().apply {
                setColor(style.bgPrimary)
                cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
                setStroke(1, style.borderPrimary)
            }
        }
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

        val header = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(style.dp(12), style.dp(8), style.dp(12), style.dp(8))
        }
        albumButton.setOnClickListener { showAlbums(albumList.visibility != View.VISIBLE) }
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
            setOnClickListener { showSearch(searchField.visibility != View.VISIBLE) }
        }
        header.addView(searchButton, LinearLayout.LayoutParams(style.dp(40), style.dp(40)).apply { marginEnd = style.dp(8) })
        filesButton.visibility = if (imagesOnly) View.GONE else View.VISIBLE
        header.addView(filesButton)
        header.addView(systemButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { marginStart = style.dp(8) })
        sheet.addView(header)
        searchField.apply {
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
        }
        sheet.addView(searchField, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, style.dp(44))
            .apply { setMargins(style.dp(12), 0, style.dp(12), style.dp(8)) })

        limitedBanner.apply {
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
        }
        sheet.addView(limitedBanner)

        val content = FrameLayout(activity)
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
                if (newState == RecyclerView.SCROLL_STATE_IDLE) readAhead()
            }
        })
        content.addView(grid, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        empty.apply {
            setText(R.string.media_picker_empty)
            style.applyText(this, DesignTypography.Level.REGULAR)
            setTextColor(style.textTertiary)
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, style.dp(160), 0, 0)
            visibility = View.GONE
        }
        content.addView(empty)
        albumList.layoutManager = LinearLayoutManager(activity)
        albumList.adapter = AlbumAdapter()
        albumList.setBackgroundColor(style.bgPrimary)
        albumList.visibility = View.GONE
        content.addView(albumList, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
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

        peek.apply {
            setBackgroundColor(PEEK_DIM)
            visibility = View.GONE
            contentDescription = activity.getString(R.string.media_picker_close_preview)
        }
        layer.addView(peek, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        updateAlbumButton()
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
        albumList.visibility = if (show) View.VISIBLE else View.GONE
        grid.visibility = if (show) View.INVISIBLE else View.VISIBLE
        if (show) {
            loadAlbums()
            spring.animateTo(0f)
        }
    }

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
        if (!searchField.hasFocus()) return
        WindowCompat.getInsetsController(activity.window, searchField).hide(WindowInsetsCompat.Type.ime())
        searchField.clearFocus()
    }

    private fun searchFor(text: String) {
        val words = text.trim()
        if (words == search) return
        searching?.cancel()
        searching = scope.launch {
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
        gridAdapter.notifyDataSetChanged()
        empty.visibility = View.GONE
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
            grid.post { if (rows === into) added(page) }
        }
    }

    private fun added(page: List<MediaItem>) {
        if (removed) return
        // A photo taken meanwhile moves every offset by one, and the next page starts with an item already here.
        val change = rows.append(page.filter { seen.add(it.id) })
        if (change.changed >= 0) gridAdapter.notifyItemChanged(change.changed)
        if (change.added > 0) gridAdapter.notifyItemRangeInserted(rows.size - change.added, change.added)
        empty.visibility = if (complete && read == 0) View.VISIBLE else View.GONE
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
            grid.performHapticFeedback(HapticFeedbackConstants.REJECT)
            Toast.makeText(activity, activity.getString(R.string.composer_attach_limit, limit), Toast.LENGTH_SHORT).show()
            return
        }
        // Orders change for every picked cell, so all cells on screen follow.
        for (index in 0 until grid.childCount) {
            val row = grid.getChildAt(index) as? LinearLayout ?: continue
            for (column in 0 until row.childCount) {
                val cell = row.getChildAt(column) as? MediaCellView ?: continue
                val shown = cell.item ?: continue
                cell.selected(selection.order(shown))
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

    private fun showPeek(item: MediaItem) {
        peek.visibility = View.VISIBLE
        peek.clear()
        // What the grid already has, at once, until the larger one is read.
        thumbnails.load(item) { if (peek.visibility == View.VISIBLE) peek.show(it) }?.cancel()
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
        peek.visibility = View.GONE
        peek.clear()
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
    private val hold = View.OnLongClickListener { cell -> (cell as MediaCellView).item?.let(::showPeek) != null }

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
                        val list = if (albumList.visibility == View.VISIBLE) albumList else grid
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
                    if (dragging) offset = (downOffset + event.rawY - downY).coerceAtLeast(0f)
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

        private fun settle(speed: Float) {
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
        const val RISE_WITHIN_MS = 80L
        const val FIRST_PAGE = 48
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
        const val BACK_PREVIEW = 0.2f
        const val SCRIM = 0x40000000
        const val PEEK_DIM = 0xE6000000.toInt()
        const val HEADING = 0
        const val CELLS = 1
    }
}
