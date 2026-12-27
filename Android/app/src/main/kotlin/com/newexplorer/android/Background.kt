package com.newexplorer.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.net.Uri
import com.newexplorer.core.ExplorerError
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

/** What lies behind the glass. The app draws all of them itself, apart from the person's own photo. */
enum class Background(val title: String, val colors: Int) {
    // The names are saved, so they stay.
    HILLS("Default", 0),
    BLOOM("Bloom", R.array.bloom),
    LAGOON("Lagoon", R.array.lagoon),
    DUNES("Dunes", R.array.dunes),
    AURORA("Aurora", R.array.aurora),
    RIBBONS("Ribbons", R.array.ribbons),
    PETALS("Petals", R.array.petals),
    PHOTO("Your photo", 0),
}

/** Draws a background at any size, in the colors of the light or the dark look. */
class Art(private val context: Context, private val canvas: Canvas, private val w: Float, private val h: Float) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val long = maxOf(w, h)

    fun draw(what: Background) {
        val list = context.resources.obtainTypedArray(what.colors)
        val c = IntArray(list.length()) { list.getColor(it, 0) }
        list.recycle()
        fall(c[0], c[1])
        when (what) {
            Background.BLOOM -> bloom(c)
            Background.LAGOON -> lagoon(c)
            Background.DUNES -> dunes(c)
            Background.AURORA -> aurora(c)
            Background.RIBBONS -> ribbons(c)
            Background.PETALS -> petals(c)
            Background.HILLS, Background.PHOTO -> Unit
        }
    }

    /** Paints in many colors. What the paint had before must not make them thinner. */
    private var shine: Shader?
        get() = paint.shader
        set(value) {
            paint.alpha = 255
            paint.shader = value
        }

    private fun clear(color: Int) = color and 0xFFFFFF

    private fun fall(top: Int, foot: Int) {
        shine = LinearGradient(0f, 0f, w * 0.25f, h, top, foot, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null
    }

    private fun glow(color: Int, x: Float, y: Float, size: Float) {
        shine = RadialGradient(w * x, h * y, long * size, intArrayOf(color, color, clear(color)), floatArrayOf(0f, 0.25f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null
    }

    /** Large lights that run into each other. */
    private fun bloom(c: IntArray) {
        glow(c[2], 0.1f, 0.12f, 0.42f)
        glow(c[3], 0.95f, 0.3f, 0.4f)
        glow(c[4], 0.15f, 0.56f, 0.38f)
        glow(c[5], 0.9f, 0.72f, 0.42f)
        glow(c[6], 0.3f, 1f, 0.4f)
    }

    /** A line from side to side, [swing] of the height up and down, and everything below it. */
    private fun wave(y: Float, swing: Float, turns: Float, start: Float, body: Boolean = true): Path = Path().apply {
        for (i in 0..64) {
            // From a little outside, so nothing of its ends shows.
            val t = -0.02f + 1.04f * i / 64
            val next: (Float, Float) -> Unit = if (i == 0) ::moveTo else ::lineTo
            next(w * t, h * (y + swing * sin((t * turns + start) * 2 * PI).toFloat() + swing * 0.4f * sin((t * turns * 1.7f + start * 3) * 2 * PI).toFloat()))
        }
        if (!body) return@apply
        lineTo(w * 1.02f, h)
        lineTo(-w * 0.02f, h)
        close()
    }

    private fun fill(path: Path, top: Int, foot: Int, from: Float, to: Float) {
        shine = LinearGradient(0f, h * from, 0f, h * to, top, foot, Shader.TileMode.CLAMP)
        canvas.drawPath(path, paint)
        paint.shader = null
    }

    /** Waves behind waves, each with light on its crest. */
    private fun lagoon(c: IntArray) {
        glow(c[2], 0.78f, 0.1f, 0.34f)
        val rows = c.size - 4
        for (i in 0 until rows) {
            val y = 0.24f + 0.66f * i / (rows - 1)
            fun crest(body: Boolean) = wave(y, 0.022f + 0.006f * i, 0.8f + 0.12f * i, 0.17f * i * i + 0.1f, body)
            val next = c[minOf(4 + i + 1, c.size - 1)]
            fill(crest(true), c[4 + i], next, y - 0.03f, y + 0.24f)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = long * 0.0018f
            paint.color = c[3]
            canvas.drawPath(crest(false), paint)
            paint.style = Paint.Style.FILL
        }
    }

    /** Sand with a bright and a shaded side, under a low sun. */
    private fun dunes(c: IntArray) {
        glow(c[2], 0.3f, 0.26f, 0.46f)
        paint.color = c[3]
        canvas.drawCircle(w * 0.3f, h * 0.24f, long * 0.055f, paint)
        // Where the crest starts, where it is highest and where it ends, each across and down.
        val crests = listOf(
            floatArrayOf(0f, 0.47f, 0.7f, 0.37f, 1f, 0.43f), floatArrayOf(0f, 0.5f, 0.28f, 0.47f, 1f, 0.68f),
            floatArrayOf(0f, 0.8f, 0.78f, 0.6f, 1f, 0.64f), floatArrayOf(0f, 0.78f, 0.2f, 0.76f, 1f, 1f),
        )
        crests.forEachIndexed { i, p ->
            val bright = c[4 + 2 * i]
            val shade = c[5 + 2 * i]
            val body = Path().apply {
                moveTo(0f, h * p[1])
                cubicTo(w * p[2] * 0.5f, h * p[1], w * p[2] * 0.75f, h * p[3], w * p[2], h * p[3])
                cubicTo(w * (p[2] + 0.12f), h * p[3], w * (p[2] + (1 - p[2]) * 0.6f), h * p[5], w, h * p[5])
                lineTo(w, h)
                lineTo(0f, h)
                close()
            }
            fill(body, bright, shade, p[3], p[3] + 0.42f)
            // The shaded side falls away from the crest in one long curve.
            canvas.save()
            canvas.clipPath(body)
            val side = Path().apply {
                moveTo(w * p[2], h * (p[3] - 0.01f))
                cubicTo(w * (p[2] - 0.16f), h * (p[3] + 0.1f), w * (p[2] + 0.2f), h * (p[3] + 0.2f), w * (p[2] - 0.1f), h * (p[3] + 0.46f))
                lineTo(w * 1.1f, h * (p[3] + 0.46f))
                lineTo(w * 1.1f, h * (p[3] - 0.05f))
                close()
            }
            fill(side, shade, clear(shade), p[3], p[3] + 0.4f)
            canvas.restore()
        }
    }

    /** Curtains of light over a dark edge of land. */
    private fun aurora(c: IntArray) {
        // The same stars every time.
        val chance = java.util.Random(7)
        paint.color = c[2]
        repeat(90) { canvas.drawCircle(w * chance.nextFloat(), h * 0.7f * chance.nextFloat(), long * (0.0005f + 0.0011f * chance.nextFloat()), paint) }
        val step = maxOf(w / 160, 1f)
        for (i in 0 until 3) {
            val color = c[3 + i]
            var x = 0f
            while (x < w) {
                val t = x / w
                val fold = sin((t * (1.1 + 0.35 * i) + 0.31 * i) * 2 * PI).toFloat()
                val foot = h * (0.5f + 0.13f * i + 0.075f * fold + 0.03f * sin(t * 9.0 + i).toFloat())
                val high = h * (0.36f + 0.07f * sin(t * 14.0 + 2 * i).toFloat())
                val strong = 0.55f + 0.45f * sin((t * (3.1 + i) + 0.2 * i) * 2 * PI).toFloat()
                val bright = clear(color) or ((color ushr 24) * (0.35f + 0.65f * strong)).toInt().shl(24)
                shine = LinearGradient(0f, foot - high, 0f, foot + h * 0.03f, intArrayOf(clear(color), bright, clear(color)), floatArrayOf(0f, 0.86f, 1f), Shader.TileMode.CLAMP)
                canvas.drawRect(x, foot - high, x + step + 0.5f, foot + h * 0.03f, paint)
                x += step
            }
        }
        paint.shader = null
        fill(wave(0.86f, 0.018f, 1.3f, 0.6f), c[6], c[7], 0.82f, 1f)
        fill(wave(0.93f, 0.014f, 1.9f, 0.1f), c[7], c[7], 0.9f, 1f)
    }

    /** Broad bands that cross the screen and lie over each other. */
    private fun ribbons(c: IntArray) {
        val bands = c.size - 3
        val wide = long * 0.19f
        paint.style = Paint.Style.STROKE
        for (i in 0 until bands) {
            val y = -0.02f + 1.06f * i / (bands - 1)
            val path = Path().apply {
                moveTo(-w * 0.3f, h * (y + 0.12f))
                cubicTo(w * 0.25f, h * (y - 0.16f), w * 0.55f, h * (y + 0.26f), w * 1.3f, h * (y - 0.12f))
            }
            // A soft shadow lifts a band off the one under it.
            paint.shader = null
            paint.color = c[2]
            for (more in 1..5) {
                paint.strokeWidth = wide + long * 0.006f * more
                canvas.drawPath(path, paint)
            }
            paint.strokeWidth = wide
            shine = LinearGradient(0f, h * (y - 0.12f), w, h * (y + 0.12f), c[3 + i], c[3 + (i + 1) % bands], Shader.TileMode.CLAMP)
            canvas.drawPath(path, paint)
        }
        paint.shader = null
        paint.style = Paint.Style.FILL
    }

    /** One large flower whose leaves show through each other. */
    private fun petals(c: IntArray) {
        val leaves = 12
        val x = w * 0.62f
        val y = h * 0.5f
        val size = long * 0.52f
        for (i in 0 until leaves) {
            val color = c[2 + i % (c.size - 2)]
            canvas.save()
            canvas.rotate(360f * i / leaves + 10, x, y)
            shine = LinearGradient(x, y, x, y - size, clear(color) or (40 shl 24), color, Shader.TileMode.CLAMP)
            canvas.drawOval(x - size * 0.21f, y - size, x + size * 0.21f, y + size * 0.05f, paint)
            canvas.restore()
        }
        paint.shader = null
    }
}

/** The person's own photo, as a copy in the app's files, so it stays when the photo itself is moved or deleted. */
object OwnPhoto {
    private const val SIDE = 1200
    private var read: Pair<Long, Bitmap?>? = null

    private fun file(context: Context) = File(context.filesDir, "background.jpg")
    fun exists(context: Context) = file(context).length() > 0

    /** Tells one photo from the next. */
    fun stamp(context: Context) = file(context).let { it.lastModified() xor it.length() }

    /** Reads it once. Null when it is gone or broken, and then the default is shown. */
    @Synchronized
    fun get(context: Context): Bitmap? {
        val stamp = stamp(context)
        read?.takeIf { it.first == stamp }?.let { return it.second }
        val bitmap = if (exists(context)) runCatching { BitmapFactory.decodeFile(file(context).path) }.getOrNull() else null
        read = stamp to bitmap
        return bitmap
    }

    /** Copies a photo in. The old one stays until the new one is complete. */
    fun keep(context: Context, from: Uri) {
        val raw = File(context.cacheDir, "background.raw")
        val next = File(context.filesDir, "background.new")
        try {
            val input = context.contentResolver.openInputStream(from) ?: throw ExplorerError("This photo can’t be read.")
            input.use { source -> raw.outputStream().use { source.copyTo(it) } }
            // Half the pixels of a large screen are plenty behind glass.
            val full = Pictures.read(raw, SIDE) ?: throw ExplorerError("This photo can’t be read. Its format may be one that this phone doesn’t know.")
            val part = SIDE.toFloat() / minOf(full.width, full.height)
            val small = if (part < 1) Pictures.scaled(full, part) else full
            val done = next.outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            if (!done || !next.renameTo(file(context))) throw ExplorerError("There was no room to keep this photo.")
        } finally {
            raw.delete()
            next.delete()
        }
    }

    /** Fills [w] by [h] with the middle of the photo. */
    fun draw(photo: Bitmap, canvas: Canvas, w: Float, h: Float) {
        val part = maxOf(w / photo.width, h / photo.height)
        val place = Matrix().apply {
            setScale(part, part)
            postTranslate((w - photo.width * part) / 2, (h - photo.height * part) / 2)
        }
        canvas.drawBitmap(photo, place, Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG))
    }
}
