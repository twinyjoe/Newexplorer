package com.newexplorer.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import com.newexplorer.core.Drawing

/** A flat picture that is moved with a finger, zoomed with two and fitted with a double tap. */
abstract class PanZoomView(context: Context, private val most: Float) : View(context) {
    /** The size of what is drawn, in its own units. */
    protected abstract val area: RectF
    protected val place = Matrix()
    private val fit = Matrix()
    private var fitScale = 1f
    protected var scale = 1f
        private set

    /** A swipe to the side while the whole picture is visible: 1 for the next file, -1 for the one before. */
    var swiped: ((Int) -> Unit)? = null
    var tapped: (() -> Unit)? = null

    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            zoom(d.scaleFactor, d.focusX, d.focusY)
            return true
        }
    })
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onScroll(first: MotionEvent?, now: MotionEvent, dx: Float, dy: Float): Boolean {
            if (now.pointerCount == 1 && !zoomed) return true
            place.postTranslate(-dx, -dy)
            settle()
            return true
        }

        override fun onFling(first: MotionEvent?, now: MotionEvent, vx: Float, vy: Float): Boolean {
            if (first == null || zoomed || Math.abs(vx) < Math.abs(vy) * 1.5f || Math.abs(now.x - first.x) < width / 6f) return false
            swiped?.invoke(if (vx < 0) 1 else -1)
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (zoomed) reset() else zoom(3f, e.x, e.y)
            return true
        }

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            performClick()
            return true
        }
    })

    private val zoomed get() = scale > fitScale * 1.02f

    override fun performClick(): Boolean {
        tapped?.invoke()
        return super.performClick()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        pinch.onTouchEvent(event)
        if (!pinch.isInProgress) gestures.onTouchEvent(event)
        return true
    }

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) = reset()

    fun reset() {
        if (width == 0 || height == 0 || area.isEmpty) return
        fit.setRectToRect(area, RectF(0f, 0f, width.toFloat(), height.toFloat()), Matrix.ScaleToFit.CENTER)
        val values = FloatArray(9).also(fit::getValues)
        fitScale = values[Matrix.MSCALE_X]
        // A small picture isn't blown up into blocks.
        if (most == PICTURE && fitScale > 3f) {
            val smaller = 3f / fitScale
            fit.postScale(smaller, smaller, width / 2f, height / 2f)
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
        settle()
    }

    /** Keeps the picture on the screen: centered where there is room, and never past its edge. */
    private fun settle() {
        val now = RectF(area)
        place.mapRect(now)
        fun shift(low: Float, high: Float, size: Int): Float = when {
            high - low <= size -> size / 2f - (low + high) / 2
            low > 0 -> -low
            high < size -> size - high
            else -> 0f
        }
        place.postTranslate(shift(now.left, now.right, width), shift(now.top, now.bottom, height))
        invalidate()
    }

    protected companion object {
        const val PICTURE = 12f
    }
}

class PictureView(context: Context, private val bitmap: Bitmap) : PanZoomView(context, PICTURE) {
    override val area = RectF(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat())
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    override fun onDraw(canvas: Canvas) = canvas.drawBitmap(bitmap, place, paint)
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
