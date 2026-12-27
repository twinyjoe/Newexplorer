package com.newexplorer.android

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import com.newexplorer.core.Bytes
import com.newexplorer.core.LocalBackend

/** A page with cards that a pane shows in the place of a list. It has its numbers from the pane's last look at the place. */
abstract class Overview(context: Context) : ScrollView(context) {
    protected val app = context.app
    protected val body = column(context) { setPadding(context.dp(HomePage.SIDE), 0, context.dp(HomePage.SIDE), 0) }

    init {
        isVerticalScrollBarEnabled = false
        clipToPadding = false
        overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
        addView(body)
    }

    /** Takes the newest numbers. */
    abstract fun fill()

    protected fun head(title: String) = label(context, title, 17f, bold = true).apply {
        setPadding(context.dp(6), context.dp(18), context.dp(6), context.dp(8))
    }

    override fun hasOverlappingRendering() = false

    /** A page that is on its way out takes no touch. */
    override fun onInterceptTouchEvent(event: MotionEvent) = leaves(this) || super.onInterceptTouchEvent(event)

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent) = !leaves(this) && super.onTouchEvent(event)
}

/** How full something is: one bar, a part for each kind, and the rest of it empty. */
class Gauge(context: Context, private val high: Int) : View(context) {
    private var parts: List<Pair<Int, Float>> = emptyList()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shape = Path()
    private val area = RectF()

    fun show(whole: Long, bytes: List<Pair<Int, Long>>) {
        val next = if (whole <= 0) emptyList() else bytes.filter { it.second > 0 }.map { (color, size) -> context.color(color) to (size.toFloat() / whole).coerceAtMost(1f) }
        if (next == parts) return
        parts = next
        invalidate()
    }

    override fun onMeasure(wide: Int, high: Int) = setMeasuredDimension(MeasureSpec.getSize(wide), context.dp(this.high))

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        area.set(0f, 0f, w, h)
        shape.rewind()
        shape.addRoundRect(area, h / 2, h / 2, Path.Direction.CW)
        canvas.save()
        if (layoutDirection == LAYOUT_DIRECTION_RTL) canvas.scale(-1f, 1f, w / 2, 0f)
        canvas.clipPath(shape)
        fill.color = context.color(R.color.gauge)
        val gap = context.dp(2).toFloat()
        var x = 0f
        for ((color, part) in parts) {
            // Even the smallest kind can be seen.
            val wide = maxOf(part * w, gap)
            val under = fill.color
            fill.color = color
            canvas.drawRect(x, 0f, minOf(x + wide, w), h, fill)
            fill.color = under
            x += wide + gap
        }
        if (x < w) canvas.drawRect(x, 0f, w, h, fill)
        canvas.restore()
    }
}

/** The color of each kind, always the same one and in the same order. */
val Library.Group.color: Int get() = when (this) {
    Library.Group.IMAGES -> R.color.kind_images
    Library.Group.VIDEOS -> R.color.kind_videos
    Library.Group.AUDIO -> R.color.kind_audio
    Library.Group.DOCUMENTS -> R.color.kind_documents
    Library.Group.ARCHIVES -> R.color.kind_archives
    Library.Group.ALL -> R.color.kind_rest
}

/** What fills the phone, for a [Gauge]. */
fun App.fills(): List<Pair<Int, Long>> {
    val now = summary ?: return emptyList()
    val trash = trashed?.inside ?: 0
    return kinds.map { it.color to (now.inside[it] ?: 0) } + (R.color.kind_trash to trash) + (R.color.kind_rest to now.rest(trash))
}

private val kinds = Library.Group.values().filter { it != Library.Group.ALL }

/** How much is free, and what has the rest. */
@SuppressLint("ViewConstructor")
class StoragePage(context: Context, pane: Pane, private val host: Actions) : Overview(context) {
    private val free = label(context, " ", 26f, bold = true)
    private val whole = label(context, " ", 14f, R.color.quiet)
    private val gauge = Gauge(context, 14)
    private val cards = LinkedHashMap<Library.Group, Card>()
    private val trash = Card(context, R.drawable.ic_delete, "Trash", tint = R.color.kind_trash) { host.cleaning.trash(pane) }
    private val rest = Card(context, R.drawable.ic_phone, "Apps, Android and the rest", tint = R.color.kind_rest) { android() }
    private val others = Grid(context)
    private val othersHead = head("Cards and drives")
    private val open = { drive: LocalBackend -> pane.open(Location(drive)) }

    init {
        body.addView(Plate(context).apply {
            addView(free)
            addView(whole)
            addView(gauge, box().apply { setMargins(0, context.dp(14), 0, context.dp(4)) })
        })
        body.addView(head("What fills it"))
        body.addView(Grid(context).apply {
            for (group in kinds) addView(Card(context, group.icon, group.title, tint = group.color) { host.library(pane, group) }.also { cards[group] = it })
            addView(trash)
        })
        body.addView(Grid(context).apply {
            columns = 1
            addView(rest)
        }, box().apply { setMargins(0, context.dp(HomePage.GAP), 0, 0) })
        body.addView(othersHead)
        body.addView(others)
        body.addView(head("Make room"))
        body.addView(Grid(context).apply {
            columns = 1
            addView(Card(context, R.drawable.ic_clean, "Clean up") { host.cleaning.tidy(pane) }.apply { say("Duplicates, large files and old downloads") })
        })
        fill()
    }

    override fun fill() {
        val now = app.summary ?: return
        val held = app.trashed?.inside ?: 0
        free.text = "${Bytes.size(now.free)} free"
        whole.text = "of ${Bytes.size(now.total)} on this phone"
        gauge.show(now.total, app.fills())
        for ((group, card) in cards) card.say(size(now.inside[group] ?: 0))
        trash.say(if (held > 0) Bytes.size(held) else "Empty")
        rest.say(Bytes.size(now.rest(held)))
        others.removeAllViews()
        for (drive in app.places.drives()) others.addView(Card(context, R.drawable.ic_card, drive.title) { open(drive) }.apply {
            say("${Bytes.size(drive.root.usableSpace)} free of ${Bytes.size(drive.root.totalSpace)}")
        })
        for (view in listOf(others, othersHead)) view.visibility = if (others.childCount == 0) GONE else VISIBLE
    }

    private fun size(bytes: Long) = if (bytes > 0) Bytes.size(bytes) else "Nothing yet"

    /** Only Android itself can say what an app takes, and only there can it be cleared. */
    private fun android() = try {
        host.screen.startActivity(Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS))
    } catch (_: ActivityNotFoundException) {
        tell(context, "Android has no page for this here", "Look for Storage in the settings of the phone.")
    }
}

/** What can make room. Each card opens a list, and nothing goes without a yes. */
@SuppressLint("ViewConstructor")
class TidyPage(context: Context, pane: Pane, private val host: Actions) : Overview(context) {
    private val heaps = LinkedHashMap<Heap, Card>()
    private val trash = Card(context, R.drawable.ic_delete, "Trash") { host.cleaning.trash(pane) }

    init {
        body.addView(label(context, "Look through these and choose what may go. Nothing is chosen for you, and what you delete waits in the trash.", 14f, R.color.quiet).apply {
            setPadding(context.dp(6), context.dp(8), context.dp(6), context.dp(14))
        })
        body.addView(Grid(context).apply {
            columns = 1
            addView(Card(context, R.drawable.ic_copy, "Duplicates") { host.cleaning.duplicates() }.apply { say("Files with the same content, whatever their names") })
            for (heap in Heap.values()) addView(Card(context, heap.icon, heap.title) { host.cleaning.heap(pane, heap) }.also { heaps[heap] = it })
            addView(trash)
        })
        fill()
    }

    override fun fill() {
        val now = app.summary ?: return
        for ((heap, card) in heaps) {
            val (files, bytes) = now.heaps[heap] ?: Heaped(0, 0)
            card.say(if (files == 0) "None. ${heap.what}" else "${count(files, "file")}, ${Bytes.size(bytes)}. ${heap.what}")
        }
        val held = app.trashed ?: return
        trash.say(if (held.count == 0) "Empty" else "${count(held.count, "item")}, ${Bytes.size(held.bytes)}. Empty it to get the space back")
    }
}

/** A large plate of glass on a pane. */
class Plate(context: Context) : LinearLayout(context) {
    private val rim = Glass.Rim(context)

    init {
        orientation = VERTICAL
        background = context.touchable(R.color.card, CORNER)
        setPadding(context.dp(18), context.dp(14), context.dp(18), context.dp(14))
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        rim.draw(canvas, width.toFloat(), height.toFloat(), context.dp(CORNER).toFloat())
    }

    private companion object {
        const val CORNER = 24
    }
}

/** Whether a page of a pane is on its way out. */
fun leaves(view: View) = view.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
