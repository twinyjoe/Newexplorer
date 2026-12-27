package com.newexplorer.android

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.os.Build
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import com.newexplorer.core.Bytes
import kotlin.math.abs

/**
 * The menu of the home page, a sheet of glass that comes in from the side. It lies over the whole page and follows a finger.
 *
 * Its glass is one small blurred picture of the screen, as for a dialog. The picture stays where it is while the sheet moves over it,
 * so a step of the way costs two rectangles and no layout.
 */
@SuppressLint("ViewConstructor")
class SideMenu(private val screen: MainActivity, private val host: Actions) : FrameLayout(screen) {
    private val app = screen.app
    private val sheet = ScrollView(screen)
    private val gauge = Gauge(screen, 8)
    private val storage = Line(screen, R.drawable.ic_storage, "Storage") { go { host.cleaning.storage(it) } }
    private val tidy = Line(screen, R.drawable.ic_clean, "Clean up") { go { host.cleaning.tidy(it) } }
    private val trash = Line(screen, R.drawable.ic_delete, "Trash") { go { host.cleaning.trash(it) } }
    private val access = Line(screen, R.drawable.ic_phone, "Allow access to your files") { go { app.places.askAccess(screen) } }
    private val servers = Line(screen, R.drawable.ic_link, "PCs and servers") { go { host.connections.show(it) } }
    private val scenery = Line(screen, R.drawable.ic_image, "Background") { go { host.backgrounds.show() } }
    private val settings = Line(screen, R.drawable.ic_settings, "Settings") { go { host.settings() } }
    private val help = Line(screen, R.drawable.ic_help, "Help") { go { Help.show(screen) } }

    /** 0 while it is away, 1 when it is all there. */
    private var part = 0f
    private var goal = 0f
    private var run: Motion.Run? = null
    private var next: (() -> Unit)? = null
    private var job: Job? = null

    init {
        visibility = INVISIBLE
        setWillNotDraw(false)
        sheet.apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
            outlineProvider = Glass.Round(CORNER)
            clipToOutline = true
            isClickable = true
            if (Build.VERSION.SDK_INT >= 28) accessibilityPaneTitle = "Menu"
            addView(column(context) { build() })
        }
        addView(sheet, LayoutParams(0, LayoutParams.MATCH_PARENT))
    }

    private fun LinearLayout.build() {
        val side = context.dp(8)
        setPadding(side, context.dp(18), side, context.dp(12))
        addView(row(context) {
            setPadding(context.dp(14), 0, context.dp(14), context.dp(16))
            addView(ImageView(context).apply { setImageResource(R.mipmap.ic_launcher) }, box(context.dp(40), context.dp(40)))
            addView(label(context, context.getString(R.string.app_name), 20f, bold = true).apply { setPadding(context.dp(12), 0, 0, 0) }, box(0, weight = 1f))
        })
        addView(access)
        addView(storage.apply { addView(gauge, box().apply { setMargins(context.dp(54), context.dp(2), context.dp(14), context.dp(12)) }) })
        for (line in listOf(tidy, trash)) addView(line)
        fun rule() = addView(line(context).apply { (layoutParams as MarginLayoutParams).setMargins(context.dp(14), context.dp(6), context.dp(14), context.dp(6)) })
        rule()
        addView(servers)
        rule()
        for (line in listOf(scenery, settings, help)) addView(line)
        addView(View(context), box(height = 0, weight = 1f))
        addView(label(context, "Version ${version(context)}", 13f, R.color.quiet).apply { setPadding(context.dp(14), context.dp(14), context.dp(14), context.dp(4)) })
    }

    /** What it says now. The numbers were counted by Android or by the app, and until there are any a line has only its name. */
    private fun renew() {
        val allowed = app.places.allowed
        access.visibility = if (allowed) GONE else VISIBLE
        for (line in listOf(storage, tidy)) line.visibility = if (allowed) VISIBLE else GONE
        val now = app.summary
        if (now != null) {
            storage.say("${Bytes.size(now.free)} free of ${Bytes.size(now.total)}")
            gauge.show(now.total, app.fills())
        }
        tidy.say(if (now != null && now.tidy > 0) "${Bytes.size(now.tidy)} to look through" else "Duplicates, large files, old downloads")
        trash.say(app.trashed?.let { if (it.count == 0) "Empty" else "${count(it.count, "item")}, ${Bytes.size(it.bytes)}" })
        val cable = app.cable.pc
        val saved = app.servers.all
        servers.say(when {
            cable != null -> "“$cable” is on the USB cable"
            app.access.reached != null -> "“${app.access.reached}” can open this phone now"
            saved.isEmpty() -> "Add one, over Wi-Fi or a cable"
            else -> saved.take(2).joinToString(", ") { it.title } + if (saved.size > 2) " and ${saved.size - 2} more" else ""
        })
        scenery.say(if (app.settings.solid) "Off with the plain look" else app.settings.background.title)
        access.say("Then files, sizes and Clean up show here")
    }

    // MARK: Coming and going

    val isOpen get() = goal == 1f

    fun open() {
        appear()
        glide(1f)
    }

    /** Closes it, and does [then] once it is out of the way, so two motions don't share the screen. */
    fun close(then: (() -> Unit)? = null) {
        next = then
        glide(0f)
    }

    private fun go(body: (Pane) -> Unit) {
        if (isOpen) close { body(app.panes[app.active]) }
    }

    private fun appear() {
        if (visibility == VISIBLE) return
        renew()
        sheet.scrollTo(0, 0)
        visibility = VISIBLE
        behind(false)
        picture = null
        Glass.look(screen) { made ->
            if (visibility != VISIBLE || made == null) return@look
            picture = made
            Motion.run(Motion.quick) {
                clear = it.coerceIn(0f, 1f)
                invalidate()
            }
        }
        job?.cancel()
        job = Job.start({
            if (app.summary == null && app.places.allowed) app.summary = app.library.summary()
            app.trashed = app.bin.weigh()
        }) { if (visibility == VISIBLE) renew() }
    }

    /** Whether the page under it can be read and used. */
    private fun behind(on: Boolean) {
        val page = (parent as ViewGroup).getChildAt(0)
        page.importantForAccessibility = if (on) IMPORTANT_FOR_ACCESSIBILITY_AUTO else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    private fun glide(to: Float, speed: Float = 0f) {
        goal = to
        // Someone who pulls it back out doesn't want any more what they tapped.
        if (to == 1f) next = null
        run?.stop()
        run = Motion.run(Motion.travel, part, to, speed, end = {
            run = null
            if (goal == 0f) gone()
        }) { place(it) }
    }

    private fun gone() {
        visibility = INVISIBLE
        picture = null
        job?.cancel()
        behind(true)
        val body = next
        next = null
        body?.invoke()
    }

    private val mirrored get() = layoutDirection == LAYOUT_DIRECTION_RTL
    private val way get() = (sheet.width + context.dp(SPACE)).coerceAtLeast(1).toFloat()

    private fun place(to: Float) {
        part = to.coerceIn(0f, 1f)
        sheet.translationX = (part - 1) * way * if (mirrored) -1 else 1
        invalidate()
        // The last bit of the way takes as long as all the rest and can't be seen.
        if (goal == 0f && !held && part < 0.012f && run != null) {
            run?.stop()
            run = null
            gone()
        }
    }

    // MARK: The finger

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var fromX = 0f
    private var fromY = 0f
    private var fromPart = 0f
    private var held = false
    private var outside = false
    private var track: VelocityTracker? = null

    private fun hold(event: MotionEvent) {
        held = true
        run?.stop()
        run = null
        fromX = event.rawX
        fromPart = part
    }

    private fun follow(event: MotionEvent) = place(fromPart + (event.rawX - fromX) / way * if (mirrored) -1 else 1)

    /** A finger lets go: its speed decides, and without any the nearer side. */
    private fun release() {
        track?.computeCurrentVelocity(1000)
        val speed = (track?.xVelocity ?: 0f) * if (mirrored) -1 else 1
        held = false
        glide(if (abs(speed) > context.dp(400)) (if (speed > 0) 1f else 0f) else if (part > 0.5f) 1f else 0f, speed / way)
    }

    private fun watch(event: MotionEvent) {
        if (event.actionMasked == MotionEvent.ACTION_DOWN || track == null) {
            track?.recycle()
            track = VelocityTracker.obtain()
        }
        track?.addMovement(event)
    }

    private fun over(event: MotionEvent) = event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL

    /** The home page passes on a finger that pulls the menu out. */
    fun pulled(event: MotionEvent) {
        watch(event)
        if (!held) {
            appear()
            hold(event)
        }
        if (over(event)) release() else follow(event)
    }

    private fun sideways(event: MotionEvent): Boolean {
        val x = abs(event.rawX - fromX)
        if (held || x < slop || x < abs(event.rawY - fromY)) return held
        hold(event)
        return true
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        watch(event)
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            fromX = event.rawX
            fromY = event.rawY
            val left = sheet.left + sheet.translationX
            outside = event.x < left || event.x > left + sheet.width || event.y < sheet.top || event.y > sheet.bottom
            return outside
        }
        return event.actionMasked == MotionEvent.ACTION_MOVE && sideways(event)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked != MotionEvent.ACTION_DOWN) watch(event)
        when {
            over(event) -> if (held) release() else if (outside && event.actionMasked == MotionEvent.ACTION_UP) close()
            event.actionMasked == MotionEvent.ACTION_MOVE && sideways(event) -> follow(event)
        }
        return true
    }

    // MARK: The glass

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val frost = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rim = Glass.Rim(context)
    private val area = RectF()
    private val at = IntArray(2)
    private var picture: Glass.Small? = null
    private var clear = 0f

    override fun dispatchDraw(canvas: Canvas) {
        val dim = context.color(R.color.dim)
        canvas.drawColor(Color.argb((Color.alpha(dim) * part).toInt(), Color.red(dim), Color.green(dim), Color.blue(dim)))
        val left = sheet.left + sheet.translationX
        area.set(left, sheet.top.toFloat(), left + sheet.width, sheet.bottom.toFloat())
        val round = context.dp(CORNER).toFloat()
        fill.color = context.color(R.color.panel)
        canvas.drawRoundRect(area, round, round, fill)
        picture?.let {
            getLocationInWindow(at)
            frost.shader = it.at(at[0].toFloat(), at[1].toFloat())
            frost.colorFilter = PorterDuffColorFilter(context.color(R.color.sheet), PorterDuff.Mode.SRC_ATOP)
            frost.alpha = (clear * 255).toInt()
            canvas.drawRoundRect(area, round, round, frost)
        }
        super.dispatchDraw(canvas)
        canvas.save()
        canvas.translate(area.left, area.top)
        rim.draw(canvas, area.width(), area.height(), round)
        canvas.restore()
    }

    override fun onMeasure(wide: Int, high: Int) {
        val space = context.dp(SPACE)
        val room = MeasureSpec.getSize(wide)
        (sheet.layoutParams as LayoutParams).apply {
            @Suppress("DEPRECATION")
            val bars = rootWindowInsets
            @Suppress("DEPRECATION")
            setMargins((bars?.systemWindowInsetLeft ?: 0) + space, (bars?.systemWindowInsetTop ?: 0) + space, (bars?.systemWindowInsetRight ?: 0) + space, (bars?.systemWindowInsetBottom ?: 0) + space)
            gravity = android.view.Gravity.START
            width = minOf(context.dp(WIDE), room - leftMargin - rightMargin - context.dp(48))
        }
        super.onMeasure(wide, high)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        // The picture of the screen is of another size now.
        if (changed) picture = null
        place(part)
    }

    private companion object {
        const val CORNER = 30
        const val SPACE = 8
        const val WIDE = 316
    }
}

/** One line of the menu: its icon, its name, and what there is to say about it now. */
@SuppressLint("ViewConstructor")
class Line(context: Context, icon: Int, title: String, tap: () -> Unit) : LinearLayout(context) {
    private val more = label(context, "", 13f, R.color.quiet).apply {
        maxLines = 2
        ellipsize = android.text.TextUtils.TruncateAt.END
        visibility = View.GONE
    }

    init {
        orientation = VERTICAL
        background = context.touchable(corner = 18)
        addView(row(context) {
            minimumHeight = context.dp(56)
            setPadding(context.dp(14), context.dp(6), context.dp(14), context.dp(6))
            addView(ImageView(context).apply { setImageDrawable(context.icon(icon)) }, box(context.dp(24), context.dp(24)))
            addView(column(context) {
                setPadding(context.dp(16), 0, 0, 0)
                addView(label(context, title))
                addView(more)
            }, box(0, weight = 1f))
        })
        setOnClickListener { tap() }
        Motion.press(this, 0.97f)
    }

    fun say(words: String?) {
        more.text = words.orEmpty()
        more.visibility = if (words == null) View.GONE else View.VISIBLE
    }
}

/**
 * A finger on the home page that goes to the side, away from the edge where the menu is. [free] says whether nothing at this height
 * wants to go that way itself.
 */
class Pull(private val view: View, private val free: (x: Float, y: Float) -> Boolean, private val menu: () -> SideMenu) {
    private val slop = ViewConfiguration.get(view.context).scaledTouchSlop
    private var x = 0f
    private var y = 0f
    private var able = false
    private var pulling = false

    fun starts(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                x = event.x
                y = event.y
                pulling = false
                able = !atEdge(event.rawX)
            }
            MotionEvent.ACTION_MOVE -> if (able && !pulling) {
                val side = (event.x - x) * if (view.layoutDirection == View.LAYOUT_DIRECTION_RTL) -1 else 1
                val up = abs(event.y - y)
                // One that scrolls the page first goes on doing that.
                if (up > slop || side < -slop) able = false
                else if (side > slop && side > up * 1.5f) {
                    if (free(event.x - x, y)) pulling = true else able = false
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> able = pulling
        }
        return pulling
    }

    fun goes(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN || !starts(event)) return false
        menu().pulled(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            pulling = false
            able = false
        }
        return true
    }

    /** Where Android's own swipe back starts. With its three buttons at the foot there is no such edge. */
    private fun atEdge(x: Float): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        @Suppress("DEPRECATION")
        val edges = view.rootWindowInsets?.systemGestureInsets ?: return false
        return x < edges.left || x > view.rootView.width - edges.right
    }
}
