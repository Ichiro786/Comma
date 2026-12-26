package surf.comma.android.media.picker

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.FloatPropertyCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import surf.comma.android.R
import surf.comma.android.scroll.widget.LinearLayoutManager
import surf.comma.android.scroll.widget.RecyclerView
import surf.comma.android.ui.composer.ComposerStyle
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
    private val thumbnails = MediaThumbnails(activity.contentResolver, scope, style.dp(THUMB_DP))
    private val items = ArrayList<MediaItem>()
    private var rows: List<MediaRow> = emptyList()
    private var albums: List<MediaAlbum> = emptyList()
    private var album: MediaAlbum? = null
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
            field = value
            sheet.translationY = value
            // The bar stays on screen while the sheet is at half height.
            bottomBar.translationY = -value.coerceAtLeast(0f)
            val height = card.height.toFloat()
            if (height <= 0f) return
            scrim.alpha = (1f - value / height).coerceIn(0f, 1f)
            backdrop?.setShape(RectF(0f, value.coerceAtLeast(0f), card.width.toFloat(), height), radius)
            card.invalidate()
        }
    private val halfOffset: Float get() = (card.height - root.height * HALF_SHARE).coerceAtLeast(0f)
    private val spring = DesignSpring(this, object : FloatPropertyCompat<MediaPickerSheet>("pickerOffset") {
        override fun getValue(target: MediaPickerSheet) = target.offset
        override fun setValue(target: MediaPickerSheet, value: Float) { target.offset = value }
    }, DesignMotion.springSpatial)

    private val albumButton = chip("")
    private val filesButton = chip(activity.getString(R.string.media_picker_files))
    private val systemButton = chip(activity.getString(R.string.media_picker_system))
    private val limitedBanner = LinearLayout(activity)
    private val grid = RecyclerView(activity)
    private val gridLayout = LinearLayoutManager(activity)
    private val empty = TextView(activity)
    private val albumList = RecyclerView(activity)
    private val selectedStrip = LinearLayout(activity)
    private val addButton = TextView(activity)
    private val bottomBar = LinearLayout(activity)
    private val peek = FrameLayout(activity)
    private val peekPicture = ImageView(activity)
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
            spring.animateTo(halfOffset)
        }
        refresh()
    }

    /** Reads access and the media again: after a permission answer, or on opening. */
    fun refresh() {
        limitedBanner.visibility = if (access() == MediaAccess.LIMITED) View.VISIBLE else View.GONE
        loading?.cancel()
        items.clear()
        complete = false
        rebuild()
        loadMore()
        scope.launch {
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
        for (index in 0 until grid.childCount) recycle(grid.getChildAt(index))
        scope.cancel()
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
        filesButton.visibility = if (imagesOnly) View.GONE else View.VISIBLE
        header.addView(filesButton)
        header.addView(systemButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { marginStart = style.dp(8) })
        sheet.addView(header)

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
        grid.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (gridLayout.findLastVisibleItemPosition() >= rows.size - PREFETCH_ROWS) loadMore()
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
            setBackgroundColor(style.bgPrimary)
            visibility = View.GONE
        }
        grid.clipToPadding = false
        selectedStrip.gravity = Gravity.CENTER_VERTICAL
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
        sheet.addView(bottomBar)

        peek.apply {
            setBackgroundColor(PEEK_DIM)
            visibility = View.GONE
            contentDescription = activity.getString(R.string.media_picker_close_preview)
            peekPicture.scaleType = ImageView.ScaleType.FIT_CENTER
            addView(peekPicture, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                .apply { setMargins(style.dp(24), style.dp(48), style.dp(24), style.dp(48)) })
            setOnClickListener { hidePeek() }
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
        val name = album?.name?.takeIf { it.isNotEmpty() } ?: activity.getString(R.string.media_picker_recents)
        albumButton.text = "$name ▾"
        albumButton.contentDescription = activity.getString(R.string.media_picker_albums, name)
    }

    private fun showAlbums(show: Boolean) {
        albumList.visibility = if (show) View.VISIBLE else View.GONE
        grid.visibility = if (show) View.INVISIBLE else View.VISIBLE
        if (show) spring.animateTo(0f)
    }

    private fun loadMore() {
        if (complete || loading?.isActive == true || removed) return
        val bucket = album?.id
        val from = items.size
        loading = scope.launch {
            val page = withContext(Dispatchers.IO) { runCatching { library.page(bucket, from, PAGE) }.getOrDefault(emptyList()) }
            complete = page.size < PAGE
            items += page
            rebuild()
        }
    }

    private fun rebuild() {
        rows = mediaRows(items, COLUMNS, album == null && !imagesOnly, LocalDate.now(), ZoneId.systemDefault())
        gridAdapter.notifyDataSetChanged()
        empty.visibility = if (complete && items.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun toggle(item: MediaItem) {
        if (!selection.toggle(item)) {
            Toast.makeText(activity, activity.getString(R.string.composer_attach_limit, limit), Toast.LENGTH_SHORT).show()
            return
        }
        // Orders change for every picked cell, so all cells on screen follow.
        for (index in 0 until grid.childCount) {
            val row = grid.getChildAt(index) as? LinearLayout ?: continue
            for (column in 0 until row.childCount) {
                val cell = row.getChildAt(column) as? MediaCellView ?: continue
                val shown = cell.tag as? MediaItem ?: continue
                cell.selected(selection.order(shown))
            }
        }
        updateBottomBar()
    }

    private fun updateBottomBar() {
        val picked = selection.items
        bottomBar.visibility = if (picked.isEmpty()) View.GONE else View.VISIBLE
        grid.setPadding(0, 0, 0, if (picked.isEmpty()) 0 else style.dp(BAR_DP))
        selectedStrip.removeAllViews()
        picked.forEachIndexed { index, item ->
            val thumb = ImageView(activity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = GradientDrawable().apply { setColor(style.bgQuaternary); cornerRadius = style.dp(8f) }
                clipToOutline = true
                contentDescription = activity.getString(R.string.media_picker_remove, index + 1)
                setOnClickListener { toggle(item) }
            }
            thumbnails.show(item, thumb)
            selectedStrip.addView(thumb, LinearLayout.LayoutParams(0, style.dp(STRIP_DP), 1f).apply {
                marginEnd = style.dp(4)
            })
        }
        // Each keeps the width of one of eight, so one pick does not fill the bar.
        repeat((STRIP_SLOTS - picked.size).coerceAtLeast(0)) {
            selectedStrip.addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f))
        }
        addButton.text = activity.resources.getQuantityString(R.plurals.media_picker_add, picked.size, picked.size)
    }

    private fun showPeek(item: MediaItem) {
        peek.visibility = View.VISIBLE
        peekPicture.setImageDrawable(null)
        peekLoad?.cancel()
        val size = android.util.Size(root.width.coerceAtLeast(1), root.height.coerceAtLeast(1))
        peekLoad = scope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                runCatching { activity.contentResolver.loadThumbnail(item.uri, size, null) }.getOrNull()
            }
            peekPicture.setImageBitmap(bitmap)
        }
    }

    private fun hidePeek() {
        peekLoad?.cancel()
        peek.visibility = View.GONE
        peekPicture.setImageDrawable(null)
    }

    private fun recycle(row: View) {
        if (row !is LinearLayout) return
        for (column in 0 until row.childCount) (row.getChildAt(column) as? MediaCellView)?.recycle()
    }

    private fun heading(row: MediaRow.Heading): String = when (row.kind) {
        MediaRow.Heading.Kind.TODAY -> activity.getString(R.string.media_picker_today)
        MediaRow.Heading.Kind.YESTERDAY -> activity.getString(R.string.media_picker_yesterday)
        MediaRow.Heading.Kind.MONTH -> DateTimeFormatter.ofPattern(
            android.text.format.DateFormat.getBestDateTimePattern(Locale.getDefault(), "yyyyMMMM"),
        ).format(row.day)
    }

    private class Holder(view: View) : RecyclerView.ViewHolder(view)

    private inner class GridAdapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = rows.size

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
                    addView(MediaCellView(activity, style), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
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
                cell.setOnLongClickListener(null)
                cell.tag = item
                when {
                    row.camera && column == 0 -> {
                        cell.visibility = View.VISIBLE
                        cell.camera()
                        cell.setOnClickListener { finish(actions::camera) }
                    }
                    item != null -> {
                        cell.visibility = View.VISIBLE
                        cell.bind(item, selection.order(item), thumbnails)
                        cell.setOnClickListener { toggle(item) }
                        cell.setOnLongClickListener { showPeek(item); true }
                    }
                    else -> {
                        cell.visibility = View.INVISIBLE
                        cell.recycle()
                    }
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
            entry.cover?.let { thumbnails.show(it, cover) } ?: cover.setImageDrawable(null)
            (line.getChildAt(1) as TextView).text = entry.name
            (line.getChildAt(2) as TextView).text = entry.count.toString()
            line.setOnClickListener {
                album = entry.takeIf { it.id != null }
                updateAlbumButton()
                showAlbums(false)
                loading?.cancel()
                items.clear()
                complete = false
                rebuild()
                gridLayout.scrollToPositionWithOffset(0, 0)
                loadMore()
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
        const val THUMB_DP = 128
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
