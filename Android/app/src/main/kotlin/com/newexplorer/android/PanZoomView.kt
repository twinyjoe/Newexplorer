package com.newexplorer.android

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.VelocityTracker
import android.view.View
import android.widget.OverScroller
import com.newexplorer.core.Drawing
import com.newexplorer.core.LocalBackend
import com.newexplorer.core.Meter
import com.newexplorer.core.Names
import com.newexplorer.core.Source
import java.io.File

/** A flat picture that is moved with a finger, zoomed with two and fitted with a double tap. */
abstract class PanZoomView(context: Context, private val most: Float) : View(context) {
    /** The size of what is drawn, in its own units. */
    protected abstract val area: RectF
    protected val place = Matrix()
    private val fit = Matrix()
    private var fitScale = 1f
    protected var scale = 1f
        private set

    /** A finger that moves the whole picture to the side, and how fast it was when it let go. [Leaf] turns the page with it. */
    var dragged: ((Float) -> Unit)? = null
    var released: ((Float) -> Unit)? = null
    private var leafing = false
    private var began = 0f
    private var speed: VelocityTracker? = null

    /** What the bars cover at each edge. The whole picture fits between them, and a larger one goes on under them. */
    var room = Rect()

    /** Someone looks closer than the screen could show before. */
    var closer: (() -> Unit)? = null

    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            zoom(d.scaleFactor, d.focusX, d.focusY)
            return true
        }
    })
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onScroll(first: MotionEvent?, now: MotionEvent, dx: Float, dy: Float): Boolean {
            if (now.pointerCount == 1 && !zoomed) {
                if (!leafing && Math.abs(dx) > Math.abs(dy) && dragged != null) {
                    leafing = true
                    began = now.rawX
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (leafing) dragged?.invoke(now.rawX - began)
                return true
            }
            place.postTranslate(-dx, -dy)
            settle()
            return true
        }

        override fun onFling(first: MotionEvent?, now: MotionEvent, vx: Float, vy: Float): Boolean {
            if (!zoomed || pinch.isInProgress) return false
            glide(vx, vy)
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            val x = e.x
            val y = e.y
            // Each step multiplies, so a zoom looks equally fast at every size.
            val from = scale
            val to = if (zoomed) fitScale else (fitScale * 3).coerceAtMost(fitScale * most)
            moving = Motion.run(Motion.travel, Math.log(from.toDouble()).toFloat(), Math.log(to.toDouble()).toFloat(), end = { if (to == fitScale) reset() }) {
                zoom(Math.exp(it.toDouble()).toFloat() / scale, x, y)
            }
            return true
        }
    })

    private val zoomed get() = scale > fitScale * 1.02f
    private var moving: Motion.Run? = null
    private val roll = OverScroller(context)

    /** A zoomed picture that was pushed rolls on. */
    private fun glide(vx: Float, vy: Float) {
        roll.fling(0, 0, vx.toInt(), vy.toInt(), -FAR, FAR, -FAR, FAR)
        var x = 0
        var y = 0
        fun next() {
            if (!roll.computeScrollOffset()) return
            place.postTranslate((roll.currX - x).toFloat(), (roll.currY - y).toFloat())
            x = roll.currX
            y = roll.currY
            settle()
            postOnAnimation(::next)
        }
        next()
    }

    // The view itself has nothing to click. A screen reader reads the file's name in the bar.
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val tracker = speed ?: VelocityTracker.obtain().also { speed = it }
        // The page moves with the finger, so its speed is measured on the screen and not on the page.
        val seen = MotionEvent.obtain(event)
        seen.setLocation(event.rawX, event.rawY)
        tracker.addMovement(seen)
        seen.recycle()
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            moving?.stop()
            roll.forceFinished(true)
        }
        pinch.onTouchEvent(event)
        if (!pinch.isInProgress) gestures.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                if (leafing) {
                    leafing = false
                    tracker.computeCurrentVelocity(1000)
                    released?.invoke(if (event.actionMasked == MotionEvent.ACTION_UP) tracker.xVelocity else 0f)
                }
                if (event.actionMasked != MotionEvent.ACTION_POINTER_DOWN) {
                    speed?.recycle()
                    speed = null
                }
            }
        }
        return true
    }

    override fun onDetachedFromWindow() {
        moving?.stop()
        roll.forceFinished(true)
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) = reset()

    fun reset() {
        if (width == 0 || height == 0 || area.isEmpty) return
        val free = RectF(room.left.toFloat(), room.top.toFloat(), width - room.right.toFloat(), height - room.bottom.toFloat())
        if (free.isEmpty) return
        fit.setRectToRect(area, free, Matrix.ScaleToFit.CENTER)
        val values = FloatArray(9).also(fit::getValues)
        fitScale = values[Matrix.MSCALE_X]
        // A small picture isn't blown up into blocks.
        if (most == PICTURE && fitScale > 3f) {
            val smaller = 3f / fitScale
            fit.postScale(smaller, smaller, free.centerX(), free.centerY())
            fitScale = 3f
        }
        scale = fitScale
        place.set(fit)
        invalidate()
    }

    private fun zoom(by: Float, x: Float, y: Float) {
        val next = (scale * by).coerceIn(fitScale, fitScale * most)
        place.postScale(next / scale, next / scale, x, y)
        scale = next
        if (zoomed) closer?.invoke()
        settle()
    }

    /** Keeps the picture on the screen: centered where there is room, and never past its edge. */
    private fun settle() {
        val now = RectF(area)
        place.mapRect(now)
        fun shift(low: Float, high: Float, start: Int, end: Int): Float = when {
            high - low <= end - start -> (start + end) / 2f - (low + high) / 2
            low > start -> start - low
            high < end -> end - high
            else -> 0f
        }
        place.postTranslate(shift(now.left, now.right, room.left, width - room.right), shift(now.top, now.bottom, room.top, height - room.bottom))
        invalidate()
    }

    protected companion object {
        const val PICTURE = 12f
        const val FAR = 1 shl 20
    }
}

/** A picture as large as the screen needs it, and how large the file has it. */
class Photo(val bitmap: Bitmap, val wide: Float, val high: Float)

class PictureView(context: Context, photo: Photo) : PanZoomView(context, PICTURE) {
    override val area = RectF(0f, 0f, photo.wide, photo.high)
    private var bitmap = photo.bitmap
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    /** Puts a finer picture in the same place. */
    fun sharpen(finer: Bitmap) {
        if (finer.width <= bitmap.width) return
        bitmap = finer
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.concat(place)
        canvas.drawBitmap(bitmap, null, area, paint)
        canvas.restore()
    }
}

/** The pictures on both sides of the one that is shown, so turning to them needs no waiting. */
class Near(private val context: Context) {
    private val kept = object : LinkedHashMap<String, Photo>() {
        override fun removeEldestEntry(eldest: Map.Entry<String, Photo>) = size > 4
    }

    private fun key(item: Source) = "${item.backend.identity}|${item.entry.path}|${item.entry.size}|${item.entry.modified}"

    @Synchronized fun get(item: Source): Photo? = kept[key(item)]
    @Synchronized private fun put(item: Source, photo: Photo) {
        kept[key(item)] = photo
    }

    fun read(file: File): Photo? {
        val screen = context.resources.displayMetrics
        return Pictures.photo(file, minOf(screen.widthPixels, screen.heightPixels))
    }

    fun look(items: List<Source>, index: Int) {
        for (by in intArrayOf(1, -1)) {
            val item = items.getOrNull(index + by) ?: continue
            // Only what is on this phone, and no kind that may be moving.
            if (item.backend !is LocalBackend && item.backend !is PhotosBackend || Names.extension(item.entry.name) !in STILL || get(item) != null) continue
            background.execute {
                runCatching { read(onPhone(context.app, item, Meter())) }.getOrNull()?.let {
                    it.bitmap.prepareToDraw()
                    put(item, it)
                }
            }
        }
    }

    private companion object {
        val STILL = setOf("jpg", "jpeg", "png", "bmp", "heic")
    }
}

/** A DXF drawing. Lines stay thin at every zoom. */
class DrawingView(context: Context, private val drawing: Drawing) : PanZoomView(context, 2000f) {
    private class Group(val color: Int, val layer: String, val lines: FloatArray, val fills: List<Path>)

    // Drawings can lie far from their zero point, where a float has no room for detail. So everything is moved to the middle.
    private val midX = (drawing.bounds[0] + drawing.bounds[2]) / 2
    private val midY = (drawing.bounds[1] + drawing.bounds[3]) / 2
    override val area = run {
        val b = drawing.bounds
        val edge = maxOf(b[2] - b[0], b[3] - b[1], 1e-6f) * 0.04f
        RectF(b[0] - midX - edge, midY - b[3] - edge, b[2] - midX + edge, midY - b[1] + edge)
    }
    private val groups = drawing.shapes.groupBy { it.color to it.layer }.map { (key, shapes) -> group(key.first, key.second, shapes) }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ink = context.color(R.color.words)

    var hidden: Set<String> = emptySet()
        set(value) {
            field = value
            invalidate()
        }

    private fun group(color: Int, layer: String, shapes: List<Drawing.Shape>): Group {
        val lines = shapes.filter { !it.filled }
        val out = FloatArray(lines.sumOf { (it.points.size / 2 - if (it.closed) 0 else 1) * 4 })
        var at = 0
        for (shape in lines) {
            val count = shape.points.size / 2
            for (i in 0 until if (shape.closed) count else count - 1) {
                val next = (i + 1) % count
                out[at++] = shape.points[2 * i] - midX
                out[at++] = midY - shape.points[2 * i + 1]
                out[at++] = shape.points[2 * next] - midX
                out[at++] = midY - shape.points[2 * next + 1]
            }
        }
        val fills = shapes.filter { it.filled }.map { shape ->
            Path().apply {
                for (i in 0 until shape.points.size / 2) {
                    val x = shape.points[2 * i] - midX
                    val y = midY - shape.points[2 * i + 1]
                    if (i == 0) moveTo(x, y) else lineTo(x, y)
                }
                close()
            }
        }
        return Group(color, layer, out, fills)
    }

    /** White in the file is the color of ink here, so it can be seen on a light page. */
    private fun paint(color: Int) = if (color == -1 || color == 0xFFFFFF) ink else color or (255 shl 24)

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.concat(place)
        line.strokeWidth = context.dp(1) / scale
        line.strokeCap = Paint.Cap.ROUND
        for (group in groups) {
            if (group.layer in hidden) continue
            fill.color = paint(group.color)
            group.fills.forEach { canvas.drawPath(it, fill) }
            line.color = paint(group.color)
            canvas.drawLines(group.lines, line)
        }
        canvas.restore()
        val spot = FloatArray(2)
        for (words in drawing.words) {
            val size = words.height * 1.35f * scale
            // Words too small to read only cost time.
            if (words.layer in hidden || size < 3f) continue
            spot[0] = words.x - midX
            spot[1] = midY - words.y
            place.mapPoints(spot)
            if (spot[0] < -width || spot[0] > 2 * width || spot[1] < -height || spot[1] > 2 * height) continue
            pen.color = paint(words.color)
            pen.textSize = size
            pen.textAlign = arrayOf(Paint.Align.LEFT, Paint.Align.CENTER, Paint.Align.RIGHT)[words.align]
            canvas.save()
            canvas.rotate(-words.angle, spot[0], spot[1])
            canvas.drawText(words.text, spot[0], spot[1], pen)
            canvas.restore()
        }
    }
}
