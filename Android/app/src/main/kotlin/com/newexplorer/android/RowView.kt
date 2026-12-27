package com.newexplorer.android

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.LruCache
import android.util.TypedValue
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import com.newexplorer.core.Bytes
import com.newexplorer.core.Entry
import java.util.Date
import java.util.Locale

/** Icons as ready pictures. A list draws the same few again and again, and making one from its lines takes longer than drawing the whole row. */
object Icons {
    private val kept = LruCache<List<Int>, Bitmap>(80)

    fun get(context: Context, id: Int, color: Int, size: Int): Bitmap {
        val pixels = context.dp(size)
        val key = listOf(id, context.color(color), pixels)
        return kept.get(key) ?: Bitmap.createBitmap(pixels, pixels, Bitmap.Config.ARGB_8888).also {
            context.icon(id, color, size).draw(Canvas(it))
            kept.put(key, it)
        }
    }
}

/** Dates as [date] writes them, but with one pattern for a whole list. Working the pattern out is the slow part. */
class Dates(context: Context) {
    private val form = android.icu.text.SimpleDateFormat(
        android.text.format.DateFormat.getBestDateTimePattern(
            Locale.getDefault(), if (android.text.format.DateFormat.is24HourFormat(context)) "yMMMdHm" else "yMMMdhm",
        ),
        Locale.getDefault(),
    )

    fun words(time: Long?): String = if (time == null || time <= 0) "" else form.format(Date(time))
}

/**
 * One row of a list. It draws its few parts itself, so a row that comes in while scrolling needs no layout, and everything about it
 * can move without one.
 */
@SuppressLint("ViewConstructor")
class RowView(context: Context) : View(context) {
    private val name = text(16f, R.color.words)
    private val detail = text(13f, R.color.quiet)
    private val image = Paint(Paint.FILTER_BITMAP_FLAG)
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.color(R.color.pressed) }
    private val markAlpha = mark.alpha
    private val area = RectF()

    private var title = ""
    private var more = ""
    private var titleShown = ""
    private var moreShown = ""
    private var says: () -> String = { title }
    private var arrow = false

    private var icon: Bitmap? = null
    private var picture: Bitmap? = null
    private var pictureIn = 1f
    private var pictureRun: Motion.Run? = null

    /** What the row stands for: its path. */
    var item = ""
        private set

    /** The picture that the row waits for. Another thread looks whether it is still wanted. */
    @Volatile var wanted: String? = null

    /** 0 while the list is only looked at, 1 while its rows can be ticked. */
    var picking = 0f
        set(value) {
            if (field == value) return
            field = value
            fit()
            invalidate()
        }
    private var ticked = false
    private var tick = 0f
    private var tickRun: Motion.Run? = null

    private fun text(size: Float, color: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, size, resources.displayMetrics)
        this.color = context.color(color)
        typeface = Typeface.DEFAULT
    }

    init {
        // Without this a row that fades is painted twice.
        setWillNotDraw(false)
    }

    override fun hasOverlappingRendering() = false

    fun fill(item: String, title: String, more: String?, icon: Bitmap, arrow: Boolean, says: () -> String) {
        this.item = item
        this.title = title
        this.more = more.orEmpty()
        this.arrow = arrow
        this.says = says
        this.icon = icon
        wanted = null
        picture = null
        pictureRun?.stop()
        titleShown = ""
        fit()
        invalidate()
    }

    /** A picture that was here before is just there. One that was made just now fades in. */
    fun show(made: Bitmap, fade: Boolean) {
        picture = made
        pictureRun?.stop()
        pictureIn = 1f
        if (fade) pictureRun = Motion.run(Motion.quick) {
            pictureIn = it.coerceIn(0f, 1f)
            invalidate()
        }
        invalidate()
    }

    fun tick(on: Boolean, move: Boolean) {
        if (ticked == on && tickRun == null) return
        if (ticked == on && move) return
        ticked = on
        tickRun?.stop()
        tickRun = null
        val goal = if (on) 1f else 0f
        if (move) tickRun = Motion.run(Motion.quick, tick, goal, end = { tickRun = null }) {
            tick = it.coerceIn(0f, 1f)
            invalidate()
        } else {
            tick = goal
            invalidate()
        }
    }

    /** Puts a row that is used again at its own place. */
    fun rest() {
        if (alpha == 1f && translationY == 0f) return
        animate().cancel()
        alpha = 1f
        translationY = 0f
    }

    private val textStart get() = dp(12) + dp(40) + dp(12) + picking * dp(34)
    private val textRoom get() = width - textStart - dp(8) - (if (arrow) dp(12) + dp(18) else dp(10))
    private fun dp(value: Int) = context.dp(value)

    /** Cuts the words to the room there is. */
    private fun fit() {
        if (width == 0) return
        // While the ticks move in, the words are cut once for the narrower room, so they don't change letter by letter.
        val room = textRoom - if (picking > 0f) (1f - picking) * dp(34) else 0f
        if (titleShown.isNotEmpty() && room == fitted) return
        fitted = room
        titleShown = TextUtils.ellipsize(title, name, room, TextUtils.TruncateAt.MIDDLE).toString()
        moreShown = TextUtils.ellipsize(more, detail, room, TextUtils.TruncateAt.END).toString()
    }

    private var fitted = 0f

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) = fit()

    override fun onMeasure(wide: Int, high: Int) {
        val words = name.fontSpacing + if (more.isEmpty()) 0f else detail.fontSpacing
        setMeasuredDimension(MeasureSpec.getSize(wide), maxOf(dp(56), words.toInt() + dp(12)))
    }

    override fun onDraw(canvas: Canvas) {
        val mid = height / 2f
        val mirrored = layoutDirection == LAYOUT_DIRECTION_RTL
        fun left(start: Float, wide: Float) = if (mirrored) width - start - wide else start
        if (tick > 0f) {
            mark.alpha = (markAlpha * tick).toInt()
            area.set(dp(6).toFloat(), dp(1).toFloat(), width - dp(6).toFloat(), height - dp(1).toFloat())
            canvas.drawRoundRect(area, dp(14).toFloat(), dp(14).toFloat(), mark)
        }
        if (picking > 0f) {
            val size = dp(24).toFloat()
            val x = left(dp(14) - (1 - picking) * dp(20), size)
            image.alpha = (255 * picking * (1 - tick)).toInt()
            if (tick < 1f) canvas.drawBitmap(Icons.get(context, R.drawable.ic_unchecked, R.color.quiet, 24), x, mid - size / 2, image)
            if (tick > 0f) {
                image.alpha = (255 * picking * tick).toInt()
                canvas.save()
                canvas.scale(0.6f + 0.4f * tick, 0.6f + 0.4f * tick, x + size / 2, mid)
                canvas.drawBitmap(Icons.get(context, R.drawable.ic_checked, R.color.accent, 24), x, mid - size / 2, image)
                canvas.restore()
            }
        }
        val frame = left(dp(12) + picking * dp(34), dp(40).toFloat())
        val shown = picture
        if (shown == null || pictureIn < 1f) icon?.let {
            image.alpha = 255
            canvas.drawBitmap(it, frame + (dp(40) - it.width) / 2f, mid - it.height / 2f, image)
        }
        if (shown != null) {
            image.alpha = (255 * pictureIn).toInt()
            area.set(frame, mid - dp(20), frame + dp(40), mid + dp(20))
            canvas.drawBitmap(shown, null, area, image)
        }
        val high = name.fontSpacing + if (more.isEmpty()) 0f else detail.fontSpacing
        val top = mid - high / 2
        fun write(words: String, pen: TextPaint, y: Float) {
            if (words.isEmpty()) return
            val x = if (mirrored) width - textStart - pen.measureText(words) else textStart
            canvas.drawText(words, x, y - pen.fontMetrics.ascent, pen)
        }
        write(titleShown, name, top)
        write(moreShown, detail, top + name.fontSpacing)
        if (arrow && picking < 1f) {
            val sign = Icons.get(context, R.drawable.ic_next, R.color.quiet, 18)
            image.alpha = (255 * (1 - picking)).toInt()
            val x = left(width - dp(12) - dp(18).toFloat(), dp(18).toFloat())
            canvas.save()
            if (mirrored) canvas.scale(-1f, 1f, x + sign.width / 2f, mid)
            canvas.drawBitmap(sign, x, mid - sign.height / 2f, image)
            canvas.restore()
        }
    }

    // A screen reader asks for this. A list that scrolls doesn't need it.
    override fun getContentDescription(): CharSequence = says()

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.contentDescription = says()
        info.isCheckable = picking > 0f
        info.isChecked = ticked
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        titleShown = ""
        fit()
    }

    companion object {
        fun detail(entry: Entry, dates: Dates, folder: String?): String = listOfNotNull(
            entry.size?.let(Bytes::size), dates.words(entry.modified).takeIf { it.isNotEmpty() }, folder,
        ).joinToString(" · ")
    }
}
