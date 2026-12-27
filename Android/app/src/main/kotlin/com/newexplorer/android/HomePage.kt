package com.newexplorer.android

import android.annotation.SuppressLint
import android.content.Context
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.newexplorer.core.Bytes
import com.newexplorer.core.Source

/**
 * What a pane shows while it is the only one and has nothing open: the newest files, the files by kind with their sizes, and the
 * places. The sizes come from Android's index on another thread, and until then the cards are there without them.
 */
@SuppressLint("ViewConstructor")
class HomePage(context: Context, private val pane: Pane, private val host: Actions) : ScrollView(context) {
    private val app = context.app
    private val recentHead = head("Recents", "See all") { host.library(pane, Library.Group.ALL) }
    private val recents = row(context)
    private val recentRow = HorizontalScrollView(context)
    private val kindHead = head("Categories")
    private val kinds = Grid(context)
    private val placeHead = head("Places")
    private val places = Grid(context)
    private val access = Grid(context)
    private var sizes = emptyMap<Library.Group?, Card>()
    private var shown: List<Source>? = null
    private var room: Card? = null
    private var job: Job? = null
    private var again = false
    private val pull = Pull(this, { x, y -> y + scrollY < recentRow.top || y + scrollY > recentRow.bottom || !recentRow.canScrollHorizontally(if (x > 0) -1 else 1) }) { host.menu }

    init {
        isVerticalScrollBarEnabled = false
        clipToPadding = false
        overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
        recentRow.apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            setPadding(context.dp(SIDE), 0, context.dp(SIDE - GAP), 0)
            addView(recents)
        }
        addView(column(context) {
            for (view in listOf(access, recentHead, recentRow, kindHead, kinds, placeHead, places)) {
                addView(view, box().apply { if (view is Grid) setMargins(context.dp(SIDE), 0, context.dp(SIDE), 0) })
            }
        })
        val cards = LinkedHashMap<Library.Group?, Card>()
        cards[null] = Card(context, R.drawable.ic_download, "Downloads") { host.downloads(pane) }
        for (group in Library.Group.values()) if (group != Library.Group.ALL) cards[group] = Card(context, group.icon, group.title) { host.library(pane, group) }
        sizes = cards
        cards.values.forEach(kinds::addView)
        // Something to look at until the first files are here.
        repeat(4) { recents.addView(RecentCard(context), box(context.dp(RecentCard.WIDE), context.dp(RecentCard.HIGH)).apply { marginEnd = context.dp(GAP) }) }
        fill()
    }

    /** Room for the bars that float over the page. */
    fun room(top: Int, foot: Int) = setPadding(0, top, 0, foot)

    private fun head(title: String, more: String? = null, tap: () -> Unit = {}) = row(context) {
        setPadding(context.dp(SIDE + 6), context.dp(10), context.dp(SIDE - 4), 0)
        minimumHeight = context.dp(48)
        addView(label(context, title, 17f, bold = true), box(0, weight = 1f))
        if (more != null) addView(TextView(context).apply {
            text = more
            textSize = 15f
            setTextColor(context.color(R.color.accent))
            gravity = Gravity.CENTER
            minHeight = context.dp(40)
            setPadding(context.dp(12), 0, context.dp(12), 0)
            background = context.touchable(corner = 20)
            setOnClickListener { tap() }
            Motion.press(this)
        })
    }

    /** The places, which are known at once. */
    fun fill() {
        val allowed = app.places.allowed
        for (view in listOf(recentHead, recentRow, kindHead, kinds)) view.visibility = if (allowed) VISIBLE else GONE
        if (allowed && shown?.isEmpty() == true) for (view in listOf(recentHead, recentRow)) view.visibility = GONE
        val all = host.places(pane)
        access.removeAllViews()
        access.columns = 1
        access.visibility = if (allowed) GONE else VISIBLE
        if (!allowed) access.addView(Card(context, R.drawable.ic_phone, "Allow access to your files") { app.places.askAccess(host.screen) }.apply { say("Then they show here. Android asks once, on a page of its own.") })
        // Views that stay the same stay, so a page that comes back doesn't build itself again.
        if (places.childCount != all.size || all.indices.any { (places.getChildAt(it) as Card).stands(all[it]) == false }) {
            places.removeAllViews()
            for (place in all) places.addView(Card(context, place.icon, place.title, place.hold, tap = place.tap).apply { say(place.detail) })
        } else all.forEachIndexed { index, place -> (places.getChildAt(index) as Card).renew(place) }
        room = (0 until places.childCount).map { places.getChildAt(it) as Card }.firstOrNull { it.icon == R.drawable.ic_phone }
        app.summary?.let(::show)
        if (allowed) refresh()
    }

    /** Counts once more. Another change on the way there is one more count and not many. */
    fun refresh() {
        if (!app.places.allowed || !isAttachedToWindow) return
        if (job?.over == false) {
            again = true
            return
        }
        job = Job.start({ app.library.summary() }, { }) {
            app.summary = it
            show(it)
            if (again) {
                again = false
                refresh()
            }
        }
    }

    private fun show(now: Library.Summary) {
        fun size(bytes: Long) = if (bytes > 0) Bytes.size(bytes) else "Nothing yet"
        for ((group, card) in sizes) card.say(size(if (group == null) now.downloads else now.sizes[group] ?: 0))
        if (now.all > 0) room?.say("${Bytes.size(now.free)} free")
        val files = now.recent
        if (files.map { it.entry } == shown?.map { it.entry }) return
        shown = files
        for (view in listOf(recentHead, recentRow)) view.visibility = if (files.isEmpty()) GONE else VISIBLE
        while (recents.childCount > files.size) recents.removeViewAt(recents.childCount - 1)
        files.forEachIndexed { index, file ->
            val card = recents.getChildAt(index) as? RecentCard ?: RecentCard(context).also {
                recents.addView(it, box(context.dp(RecentCard.WIDE), context.dp(RecentCard.HIGH)).apply { marginEnd = context.dp(GAP) })
            }
            card.fill(file, { host.openRecent(pane, files, index) }) { host.recentMenu(pane, file) }
        }
    }

    // Android tells of each new, changed and deleted file. Several come together, so the count waits for the last.
    private var waits = 0
    private val changes = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(self: Boolean) {
            val turn = ++waits
            later(700) { if (turn == waits) refresh() }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        runCatching { context.contentResolver.registerContentObserver(app.library.index, true, changes) }
        refresh()
    }

    override fun onDetachedFromWindow() {
        context.contentResolver.unregisterContentObserver(changes)
        job?.cancel()
        super.onDetachedFromWindow()
    }

    override fun hasOverlappingRendering() = false

    /** A page that is on its way out takes no touch. A finger that goes sideways pulls the menu out. */
    override fun onInterceptTouchEvent(event: MotionEvent) = leaves(this) || pull.starts(event) || super.onInterceptTouchEvent(event)

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent) = !leaves(this) && (pull.goes(event) || super.onTouchEvent(event))

    companion object {
        const val SIDE = 12
        const val GAP = 8
    }
}

/** Cards of one width side by side, as many as there is room for. */
class Grid(context: Context) : ViewGroup(context) {
    /** 0 lets the width decide. */
    var columns = 0
    private var across = 2
    private val gap = context.dp(HomePage.GAP)

    override fun onMeasure(wide: Int, high: Int) {
        val w = MeasureSpec.getSize(wide)
        across = if (columns > 0) columns else (w / context.dp(170)).coerceIn(2, 6)
        val one = MeasureSpec.makeMeasureSpec((w - gap * (across - 1)) / across, MeasureSpec.EXACTLY)
        var sum = 0
        for (row in rows()) {
            row.forEach { it.measure(one, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)) }
            // Cards in one row are equally high, also with large text.
            val most = row.maxOf { it.measuredHeight }
            row.forEach { it.measure(one, MeasureSpec.makeMeasureSpec(most, MeasureSpec.EXACTLY)) }
            sum += most + gap
        }
        setMeasuredDimension(w, (sum - gap).coerceAtLeast(0))
    }

    private fun rows() = (0 until childCount).map(::getChildAt).chunked(across)

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val mirrored = layoutDirection == LAYOUT_DIRECTION_RTL
        var y = 0
        for (row in rows()) {
            row.forEachIndexed { index, view ->
                val x = index * (view.measuredWidth + gap)
                val left = if (mirrored) width - x - view.measuredWidth else x
                view.layout(left, y, left + view.measuredWidth, y + view.measuredHeight)
            }
            y += row.maxOf { it.measuredHeight } + gap
        }
    }
}

/** A small plate of glass with an icon, a name and one more line. */
@SuppressLint("ViewConstructor")
class Card(context: Context, val icon: Int, val title: String, private var hold: (() -> Unit)? = null, tint: Int = R.color.accent, private var tap: () -> Unit) : LinearLayout(context) {
    private val rim = Glass.Rim(context)
    private val more = label(context, " ", 13f, R.color.quiet).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }

    init {
        gravity = Gravity.CENTER_VERTICAL
        setWillNotDraw(false)
        background = context.touchable(R.color.card, CORNER)
        minimumHeight = context.dp(64)
        setPadding(context.dp(12), context.dp(8), context.dp(8), context.dp(8))
        addView(android.widget.ImageView(context).apply { setImageDrawable(context.icon(this@Card.icon, tint)) }, box(context.dp(24), context.dp(24)))
        addView(column(context) {
            setPadding(context.dp(10), 0, 0, 0)
            addView(label(context, title, 14f).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
            addView(more)
        }, box(0, weight = 1f))
        contentDescription = title
        setOnClickListener { tap() }
        if (hold != null) setOnLongClickListener { hold?.invoke(); true }
        Motion.press(this, 0.96f)
    }

    fun say(words: String?) {
        more.visibility = if (words == null) View.GONE else View.VISIBLE
        if (words == null || more.text.toString() == words) return
        val first = more.text.isBlank()
        more.text = words
        contentDescription = "$title, $words"
        if (!first || !Motion.on || !isLaidOut) return
        more.alpha = 0f
        more.animate().alpha(1f).duration = 200
    }

    fun stands(place: Choice) = icon == place.icon && title == place.title && (hold == null) == (place.hold == null)
    fun renew(place: Choice) {
        tap = place.tap
        hold = place.hold
        if (icon != R.drawable.ic_phone) say(place.detail)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        rim.draw(canvas, width.toFloat(), height.toFloat(), context.dp(CORNER).toFloat())
    }

    private companion object {
        const val CORNER = 20
    }
}

/** One of the newest files: its picture with the name on it, or its icon. */
class RecentCard(context: Context) : FrameLayout(context) {
    private val rim = Glass.Rim(context)
    private val image = Paint(Paint.FILTER_BITMAP_FLAG)
    private val shade = Paint()
    private val name = text(14f, true)
    private val folder = text(12f, false)
    private val more = iconButton(context, R.drawable.ic_more, "More") { menu() }
    private var menu: () -> Unit = {}
    private var file: Source? = null
    private var picture: Bitmap? = null
    private var icon: Drawable? = null
    private var seen = 1f
    private var run: Motion.Run? = null
    private var title = ""
    private var place = ""

    private fun text(size: Float, bold: Boolean) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, size, resources.displayMetrics)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    init {
        setWillNotDraw(false)
        background = context.touchable(R.color.card, CORNER)
        outlineProvider = Glass.Round(CORNER)
        clipToOutline = true
        more.background = context.touchable(R.color.glass_still, 18)
        val space = context.dp(7)
        more.setPadding(space, space, space, space)
        more.visibility = GONE
        addView(more, LayoutParams(context.dp(36), context.dp(36), Gravity.TOP or Gravity.END).apply { setMargins(context.dp(6), context.dp(6), context.dp(6), 0) })
        Motion.press(this, 0.96f)
    }

    fun fill(next: Source, tap: () -> Unit, menu: () -> Unit) {
        this.menu = menu
        setOnClickListener { tap() }
        setOnLongClickListener { menu(); true }
        if (file?.entry == next.entry) return
        file = next
        run?.stop()
        picture = null
        more.visibility = VISIBLE
        more.contentDescription = "More for ${next.entry.name}"
        title = next.entry.name
        place = next.entry.path.substringBeforeLast('/').substringAfterLast('/').ifEmpty { "Internal storage" }
        contentDescription = "$title, in $place"
        icon = context.icon(kindIcon(next.entry), R.color.accent, 44)
        fit()
        invalidate()
        context.app.thumbnails.large(next, context.dp(WIDE), context.dp(HIGH)) { made, now ->
            if (file !== next) return@large
            picture = made
            seen = 1f
            if (!now) run = Motion.run(Motion.quick) {
                seen = it.coerceIn(0f, 1f)
                invalidate()
            }
            invalidate()
        }
    }

    private var titleShown = ""
    private var placeShown = ""

    private fun fit() {
        val room = context.dp(WIDE - 24).toFloat()
        titleShown = TextUtils.ellipsize(title, name, room, TextUtils.TruncateAt.MIDDLE).toString()
        placeShown = TextUtils.ellipsize(place, folder, room, TextUtils.TruncateAt.END).toString()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val shown = picture
        if (shown == null || seen < 1f) icon?.let {
            canvas.save()
            canvas.translate((w - it.bounds.width()) / 2, (h - it.bounds.height()) / 2 - context.dp(12))
            it.draw(canvas)
            canvas.restore()
        }
        if (shown != null) {
            image.alpha = (seen * 255).toInt()
            canvas.drawBitmap(shown, (w - shown.width) / 2, (h - shown.height) / 2, image)
            // Names stay readable on any picture.
            if (shade.shader == null) shade.shader = LinearGradient(
                0f, h * 0.45f, 0f, h, intArrayOf(context.color(R.color.veil) and 0xFFFFFF, context.color(R.color.veil), context.color(R.color.veil)),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
            )
            shade.alpha = image.alpha
            canvas.drawRect(0f, h * 0.45f, w, h, shade)
        }
        name.color = context.color(if (shown != null && seen > 0.5f) R.color.ink_bright else R.color.words)
        folder.color = context.color(if (shown != null && seen > 0.5f) R.color.ink_bright else R.color.quiet)
        val low = h - context.dp(12) - folder.fontMetrics.descent
        fun x(words: String, pen: TextPaint) = if (layoutDirection == LAYOUT_DIRECTION_RTL) w - context.dp(12) - pen.measureText(words) else context.dp(12).toFloat()
        canvas.drawText(placeShown, x(placeShown, folder), low, folder)
        canvas.drawText(titleShown, x(titleShown, name), low - folder.fontSpacing, name)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        rim.draw(canvas, width.toFloat(), height.toFloat(), context.dp(CORNER).toFloat())
    }

    companion object {
        const val WIDE = 138
        const val HIGH = 186
        private const val CORNER = 24
    }
}
