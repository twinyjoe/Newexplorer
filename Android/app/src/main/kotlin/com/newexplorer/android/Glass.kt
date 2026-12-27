package com.newexplorer.android

import android.annotation.TargetApi
import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.LinearLayout

/**
 * The app's glass. Three things are glass, and each costs as little as it can:
 * - A pane lies still on a landscape that is blurred once.
 * - A bar that floats over a list blurs what passes under it, on the graphics chip, and only there.
 * - A dialog blurs one small picture of the screen, once.
 */
object Glass {
    enum class Level {
        /** What passes under a bar is blurred, and from Android 13 on its edge bends it. */
        LIVE,
        /** Milky bars, for Android 8 to 11 and for a phone that is too slow. */
        STILL,
        /** No glass, for people who read better without it. */
        SOLID,
    }

    fun level(context: Context): Level {
        val settings = context.app.settings
        return when {
            settings.solid -> Level.SOLID
            Build.VERSION.SDK_INT < 31 || settings.slowGlass -> Level.STILL
            else -> Level.LIVE
        }
    }

    // MARK: The landscape

    /** A picture much smaller than the window that it fills. */
    class Small(val bitmap: Bitmap, val scale: Float) {
        private val place = Matrix()
        val shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)

        /** The part that lies behind something at [x], [y] of the window. */
        fun at(x: Float, y: Float) = shader.apply {
            place.setScale(scale, scale)
            place.postTranslate(-x, -y)
            setLocalMatrix(place)
        }
    }

    private class Ground(val key: List<Int>, val clear: Small, val frost: Small)
    private var ground: Ground? = null

    private fun ground(context: Context, width: Int, height: Int): Ground {
        val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val key = listOf(width, height, night, if (level(context) == Level.SOLID) 1 else 0)
        ground?.takeIf { it.key == key }?.let { return it }
        fun small(by: Int, blur: Int): Small {
            val bitmap = Bitmap.createBitmap((width / by).coerceAtLeast(2), (height / by).coerceAtLeast(2), Bitmap.Config.ARGB_8888)
            if (key[3] == 1) bitmap.eraseColor(context.color(R.color.canvas)) else landscape(context, Canvas(bitmap), bitmap.width.toFloat(), bitmap.height.toFloat())
            if (blur > 0) blur(bitmap, blur)
            return Small(bitmap, width.toFloat() / bitmap.width)
        }
        return Ground(key, small(3, 1), small(16, 4)).also { ground = it }
    }

    /** The iPhone app's sample background: a soft sky over hills. */
    private fun landscape(context: Context, canvas: Canvas, w: Float, h: Float) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        fun color(id: Int) = context.color(id)
        paint.shader = LinearGradient(
            0f, 0f, 0f, h, intArrayOf(color(R.color.sky_top), color(R.color.sky_middle), color(R.color.sky_low), color(R.color.sky_foot)),
            floatArrayOf(0f, 0.34f, 0.6f, 1f), Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w, h, paint)
        val sun = color(R.color.sun)
        paint.shader = RadialGradient(w * 0.72f, h * 0.4f, maxOf(w * 0.6f, 1f), sun, sun and 0xFFFFFF, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null
        fun hill(color: Int, x: Float, y: Float, wide: Float, high: Float) {
            paint.color = color(color)
            canvas.drawOval(w * (x - wide / 2), h * (y - high / 2), w * (x + wide / 2), h * (y + high / 2), paint)
        }
        hill(R.color.hill_far, 0.5f, 0.92f, 1.26f, 0.235f)
        hill(R.color.hill_side, 0.92f, 1.06f, 0.99f, 0.27f)
        hill(R.color.hill_near, 0.18f, 1.04f, 1.1f, 0.31f)
    }

    /** Three passes of a box are close to a soft lens. For small pictures only. */
    fun blur(bitmap: Bitmap, radius: Int) {
        val w = bitmap.width
        val h = bitmap.height
        var from = IntArray(w * h)
        var to = IntArray(w * h)
        bitmap.getPixels(from, 0, w, 0, 0, w, h)
        fun pass(lines: Int, length: Int, step: Int, next: Int) {
            for (line in 0 until lines) {
                val start = line * next
                fun pixel(i: Int) = from[start + i.coerceIn(0, length - 1) * step]
                var r = 0
                var g = 0
                var b = 0
                fun add(p: Int, sign: Int) {
                    r += sign * (p shr 16 and 255)
                    g += sign * (p shr 8 and 255)
                    b += sign * (p and 255)
                }
                for (i in -radius..radius) add(pixel(i), 1)
                val count = 2 * radius + 1
                for (i in 0 until length) {
                    to[start + i * step] = (255 shl 24) or (r / count shl 16) or (g / count shl 8) or (b / count)
                    add(pixel(i + radius + 1), 1)
                    add(pixel(i - radius), -1)
                }
            }
            val swap = from
            from = to
            to = swap
        }
        repeat(3) {
            pass(h, w, 1, w)
            pass(w, h, w, 1)
        }
        bitmap.setPixels(from, 0, w, 0, 0, w, h)
    }

    /** The landscape itself, behind everything. */
    class Backdrop(private val context: Context) : Drawable() {
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

        override fun draw(canvas: Canvas) {
            if (bounds.isEmpty) return
            paint.shader = ground(context, bounds.width(), bounds.height()).clear.at(0f, 0f)
            canvas.drawRect(bounds, paint)
        }

        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(filter: ColorFilter?) = Unit
        @Deprecated("Android still asks for it")
        override fun getOpacity() = PixelFormat.OPAQUE
    }

    /** The blurred landscape behind [view] with [pour] over it, in one layer of paint. */
    class Frost(private val view: View, private val pour: Int, private val solid: Int) {
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val at = IntArray(2)

        fun draw(canvas: Canvas, w: Int, h: Int) {
            val context = view.context
            if (level(context) == Level.SOLID) return canvas.drawColor(context.color(solid))
            val root = view.rootView
            if (root.width == 0 || root.height == 0) return canvas.drawColor(context.color(solid))
            view.getLocationInWindow(at)
            paint.shader = ground(context, root.width, root.height).frost.at(at[0].toFloat(), at[1].toFloat())
            paint.colorFilter = PorterDuffColorFilter(context.color(pour), PorterDuff.Mode.SRC_ATOP)
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        }

        private var edges: Pair<List<Int>, List<Paint>>? = null

        /** Lets a list fade into the glass at its top and foot, so no half row looks out beside a bar. */
        fun edges(canvas: Canvas, w: Int, h: Int, size: Int, low: Int) {
            val context = view.context
            val root = view.rootView
            if (h < 3 * size || root.width == 0 || root.height == 0) return
            view.getLocationInWindow(at)
            val key = listOf(at[0], at[1], w, h, root.width, root.height, low)
            val paints = edges?.takeIf { it.first == key }?.second ?: listOf(true, false).map { top ->
                val mask = LinearGradient(
                    0f, if (top) 0f else h.toFloat(), 0f, if (top) size.toFloat() else h - low.toFloat(),
                    intArrayOf(-1, -1, 0xFFFFFF), floatArrayOf(0f, 0.25f, 1f), Shader.TileMode.CLAMP,
                )
                Paint(Paint.FILTER_BITMAP_FLAG).apply {
                    if (level(context) == Level.SOLID) {
                        shader = mask
                        colorFilter = PorterDuffColorFilter(context.color(solid), PorterDuff.Mode.SRC_IN)
                    } else {
                        // A shader of its own, because the one of the ground moves with each piece that is drawn from it.
                        val small = ground(context, root.width, root.height).frost
                        shader = ComposeShader(Small(small.bitmap, small.scale).at(at[0].toFloat(), at[1].toFloat()), mask, PorterDuff.Mode.DST_IN)
                        colorFilter = PorterDuffColorFilter(context.color(pour), PorterDuff.Mode.SRC_ATOP)
                    }
                }
            }.also { edges = key to it }
            canvas.drawRect(0f, 0f, w.toFloat(), size.toFloat(), paints[0])
            canvas.drawRect(0f, h - low.toFloat(), w.toFloat(), h.toFloat(), paints[1])
        }
    }

    // MARK: The edge

    /** The light on the edge of a piece of glass: bright where it comes from, at the top left, and again at the foot. */
    class Rim(private val context: Context) {
        private val light = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = context.color(R.color.hairline)
        }
        private val area = RectF()
        private var wide = 0f
        private var high = 0f

        fun draw(canvas: Canvas, w: Float, h: Float, corner: Float) {
            val dp = context.resources.displayMetrics.density
            line.strokeWidth = dp
            area.set(0f, 0f, w, h)
            // Half of it lies outside the shape and is cut off, so a line as fine as a hair is left.
            canvas.drawRoundRect(area, corner, corner, line)
            if (level(context) == Level.SOLID) return
            light.strokeWidth = dp * 1.2f
            if (w != wide || h != high) light.shader = LinearGradient(
                0f, 0f, minOf(w, h * 1.6f), h, intArrayOf(context.color(R.color.rim_high), context.color(R.color.rim_low), context.color(R.color.rim_foot)),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
            )
            wide = w
            high = h
            area.inset(dp * 0.9f, dp * 0.9f)
            canvas.drawRoundRect(area, corner - dp, corner - dp, light)
        }
    }

    class Round(private val corner: Int) : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            val most = minOf(view.width, view.height) / 2f
            outline.setRoundRect(0, 0, view.width, view.height, minOf(view.context.dp(corner).toFloat(), most))
        }
    }

    fun shadow(view: View, height: Int) {
        view.elevation = view.context.dp(height).toFloat()
        if (Build.VERSION.SDK_INT >= 28) {
            view.outlineSpotShadowColor = view.context.color(R.color.shade)
            view.outlineAmbientShadowColor = view.context.color(R.color.shade)
        }
    }

    // MARK: Dialogs

    /** Takes a small blurred picture of [activity]'s screen. Null when there is none, and then the dialog stays milky. */
    fun look(activity: Activity, done: (Small?) -> Unit) {
        val screen = activity.window.decorView
        if (level(activity) == Level.SOLID || screen.width == 0 || !screen.isAttachedToWindow) return done(null)
        val bitmap = Bitmap.createBitmap((screen.width / 12).coerceAtLeast(2), (screen.height / 12).coerceAtLeast(2), Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(activity.window, bitmap, { result ->
                if (result == PixelCopy.SUCCESS) blur(bitmap, 2)
                done(if (result == PixelCopy.SUCCESS) Small(bitmap, screen.width.toFloat() / bitmap.width) else null)
            }, Handler(Looper.getMainLooper()))
        } catch (_: IllegalArgumentException) {
            // The screen isn't shown yet.
            done(null)
        }
    }

    /** The ground of a dialog, [space] smaller than its window. */
    class Sheet(private val view: View, private val space: Int, private val corner: Float) : Drawable() {
        private val context = view.context
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val behind = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val rim = Rim(context)
        private val at = IntArray(2)
        private var picture: Small? = null
        private var part = 0f

        fun show(small: Small?) {
            picture = small ?: return
            Motion.run(Motion.quick) {
                part = it
                invalidateSelf()
            }
        }

        override fun draw(canvas: Canvas) {
            val w = bounds.width() - 2f * space
            val h = bounds.height() - 2f * space
            if (w <= 0 || h <= 0) return
            canvas.save()
            canvas.translate(bounds.left + space.toFloat(), bounds.top + space.toFloat())
            fill.color = context.color(R.color.panel)
            canvas.drawRoundRect(0f, 0f, w, h, corner, corner, fill)
            picture?.let {
                view.getLocationOnScreen(at)
                behind.shader = it.at(at[0].toFloat() + space, at[1].toFloat() + space)
                behind.colorFilter = PorterDuffColorFilter(context.color(R.color.sheet), PorterDuff.Mode.SRC_ATOP)
                behind.alpha = (part * 255).toInt()
                canvas.drawRoundRect(0f, 0f, w, h, corner, corner, behind)
            }
            rim.draw(canvas, w, h, corner)
            canvas.restore()
        }

        override fun getPadding(room: android.graphics.Rect): Boolean {
            room.set(space, space, space, space)
            return true
        }

        override fun getOutline(outline: Outline) = outline.setRoundRect(bounds.left + space, bounds.top + space, bounds.right - space, bounds.bottom - space, corner)

        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(filter: ColorFilter?) = Unit
        @Deprecated("Android still asks for it")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}

/** What moves under floating bars. It keeps a recording of itself, which the bars draw once more through their glass. */
class Stage(context: Context) : FrameLayout(context) {
    private val frost = Glass.Frost(this, R.color.pane, R.color.panel)
    internal val record = if (Build.VERSION.SDK_INT >= 31) Record() else null
    internal val bars = ArrayList<GlassBar>()

    /** How far up from the foot a list fades, in dp: less where no bar covers it. */
    var low = 34
        set(value) {
            if (field != value) invalidate()
            field = value
        }

    /** Whether what is on it runs out under the edges. */
    var fades = true
        set(value) {
            if (field != value) invalidate()
            field = value
        }

    private fun paint(canvas: Canvas) {
        frost.draw(canvas, width, height)
        super.dispatchDraw(canvas)
        if (fades) frost.edges(canvas, width, height, context.dp(34), context.dp(low))
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (record == null || !canvas.isHardwareAccelerated) return paint(canvas)
        record.take(canvas, width, height, ::paint)
        bars.forEach { it.look() }
    }

    // A recording holds its views by name and not by picture, so it is always up to date. Only the glass has to look again,
    // and it does so without drawing the bar and its buttons once more.
    override fun onDescendantInvalidated(child: View, target: View) {
        super.onDescendantInvalidated(child, target)
        moved = true
    }

    private var moved = false
    private val before = ViewTreeObserver.OnPreDrawListener {
        if (moved) {
            moved = false
            bars.forEach { it.look() }
        }
        true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(before)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(before)
        super.onDetachedFromWindow()
    }
}

/** A large pane of glass with a [Stage] on it. */
open class Board(context: Context) : FrameLayout(context) {
    private val rim = Glass.Rim(context)

    init {
        outlineProvider = Glass.Round(CORNER)
        clipToOutline = true
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        rim.draw(canvas, width.toFloat(), height.toFloat(), minOf(context.dp(CORNER).toFloat(), minOf(width, height) / 2f))
    }

    private companion object {
        const val CORNER = 30
    }
}

/** A floating bar of glass. With a [stage] it shows what passes under it there, otherwise the landscape. */
class GlassBar(context: Context, private val stage: Stage? = null, private val corner: Int = 24) : LinearLayout(context) {
    private val still = Glass.Frost(this, R.color.glass, R.color.bar)
    private val rim = Glass.Rim(context)
    private val lens = if (Build.VERSION.SDK_INT >= 31 && stage != null) Lens() else null

    init {
        gravity = android.view.Gravity.CENTER_VERTICAL
        setWillNotDraw(false)
        outlineProvider = Glass.Round(corner)
        clipToOutline = true
        // A tap between two buttons doesn't fall through to the list.
        isClickable = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        Glass.shadow(this, 5)
        stage?.bars?.add(this)
    }

    private val round get() = minOf(context.dp(corner).toFloat(), minOf(width, height) / 2f)

    /** Takes what is behind the bar now. */
    internal fun look() {
        val behind = stage?.record ?: return
        if (visibility == View.VISIBLE && Glass.level(context) == Glass.Level.LIVE) lens?.look(behind, width, height, x - stage.x, y - stage.y, round, resources.displayMetrics.density)
    }

    override fun onDraw(canvas: Canvas) {
        val level = Glass.level(context)
        when {
            stage == null || level == Glass.Level.SOLID -> still.draw(canvas, width, height)
            level == Glass.Level.LIVE && lens != null && canvas.isHardwareAccelerated -> {
                look()
                lens.draw(canvas)
                canvas.drawColor(context.color(R.color.glass))
            }
            else -> canvas.drawColor(context.color(R.color.glass_still))
        }
        rim.draw(canvas, width.toFloat(), height.toFloat(), round)
    }
}

@TargetApi(31)
internal class Record {
    val node = RenderNode("stage")

    fun take(canvas: Canvas, w: Int, h: Int, paint: (Canvas) -> Unit) {
        node.setPosition(0, 0, w, h)
        val inside = node.beginRecording(w, h)
        try {
            paint(inside)
        } finally {
            node.endRecording()
        }
        canvas.drawRenderNode(node)
    }
}

/** The glass of a bar: blurs what is behind it, and bends it at the edge like a drop of water. */
@TargetApi(31)
internal class Lens {
    private val node = RenderNode("glass")
    private var wide = 0
    private var high = 0

    fun look(stage: Record, width: Int, height: Int, x: Float, y: Float, corner: Float, density: Float) {
        if (width < 2 || height < 2 || !stage.node.hasDisplayList()) return
        // Half the size is a quarter of the work, and nobody sees it in a blur.
        val w = (width + 1) / 2
        val h = (height + 1) / 2
        if (w != wide || h != high) {
            wide = w
            high = h
            node.setRenderEffect(effect(w, h, corner / 2, density / 2))
        }
        node.setPosition(0, 0, w, h)
        val inside = node.beginRecording(w, h)
        inside.scale(0.5f, 0.5f)
        inside.translate(-x, -y)
        inside.drawRenderNode(stage.node)
        node.endRecording()
    }

    fun draw(canvas: Canvas) {
        if (!node.hasDisplayList()) return
        canvas.save()
        canvas.scale(2f, 2f)
        canvas.drawRenderNode(node)
        canvas.restore()
    }

    private fun effect(w: Int, h: Int, corner: Float, dp: Float): RenderEffect {
        val blur = RenderEffect.createBlurEffect(BLUR * dp, BLUR * dp, Shader.TileMode.CLAMP)
        if (Build.VERSION.SDK_INT < 33) return blur
        return Bend.over(blur, w, h, corner, dp) ?: blur
    }

    private companion object {
        const val BLUR = 9f
    }
}

@TargetApi(33)
internal object Bend {
    // `edge` is how far a point is from the edge of a rounded box, below zero inside it.
    private const val CODE = """
        uniform shader content;
        uniform float2 size;
        uniform float corner;
        uniform float rim;
        uniform float bend;

        float edge(float2 q) { return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - corner; }

        half4 main(float2 at) {
            float2 p = at - size * 0.5;
            float2 q = abs(p) - size * 0.5 + corner;
            float deep = -edge(q);
            if (deep >= rim) return content.eval(at);
            float t = clamp(1.0 - deep / rim, 0.0, 1.0);
            float2 way = q.x > 0.0 && q.y > 0.0 ? normalize(q) : (q.x > q.y ? float2(1.0, 0.0) : float2(0.0, 1.0));
            float2 push = way * sign(p) * bend * (1.0 - sqrt(1.0 - t * t));
            half4 middle = content.eval(at - push);
            half4 near = content.eval(at - push * 0.82);
            half4 far = content.eval(at - push * 1.18);
            return half4(near.r, middle.g, far.b, middle.a);
        }
    """

    fun over(inner: RenderEffect, w: Int, h: Int, corner: Float, dp: Float): RenderEffect? = try {
        val shader = RuntimeShader(CODE)
        shader.setFloatUniform("size", w.toFloat(), h.toFloat())
        shader.setFloatUniform("corner", corner)
        shader.setFloatUniform("rim", 14 * dp)
        shader.setFloatUniform("bend", 22 * dp)
        RenderEffect.createChainEffect(RenderEffect.createRuntimeShaderEffect(shader, "content"), inner)
    } catch (_: IllegalArgumentException) {
        // This phone's graphics chip doesn't take it. The blur alone looks good too.
        null
    }
}
