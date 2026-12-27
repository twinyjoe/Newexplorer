package com.newexplorer.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.util.LruCache
import com.newexplorer.core.Backend
import com.newexplorer.core.CompanionBackend
import com.newexplorer.core.LocalBackend
import com.newexplorer.core.Source
import java.io.File
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** The small pictures in lists, made on two threads and kept while there is room. */
class Thumbnails(private val context: Context) {
    private val kept = object : LruCache<String, Bitmap>(32 shl 20) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val none = HashSet<String>()
    // The row that came last is the one on the screen, so it goes first.
    private val waiting = object : LinkedBlockingDeque<Runnable>() {
        override fun offer(e: Runnable) = offerFirst(e)
    }
    private val workers = ThreadPoolExecutor(2, 2, 10, TimeUnit.SECONDS, waiting).apply { allowCoreThreadTimeOut(true) }

    /** Puts the picture of [item] on [row], now or once it is made. */
    fun show(row: RowView, item: Source) {
        val entry = item.entry
        val kind = if (entry.isFolder) null else Kind.of(entry.name)
        val possible = when (item.backend) {
            is LocalBackend, is Found -> kind == Kind.IMAGE || kind == Kind.VIDEO
            is CompanionBackend -> kind == Kind.IMAGE || kind == Kind.VIDEO || kind == Kind.PDF
            else -> false
        }
        if (!possible) return
        val key = "${item.backend.identity}|${item.backend.absolute(entry.path)}|${entry.size}|${entry.modified}"
        kept.get(key)?.let { return row.show(it, fade = false) }
        synchronized(none) { if (key in none) return }
        row.wanted = key
        workers.execute {
            // By now the row may show something else.
            if (row.wanted != key) return@execute
            val side = context.dp(40)
            val made = runCatching { make(item, kind!!, side)?.let { cut(it, side, side, context.dp(10).toFloat()) } }.getOrNull()
            if (made == null) synchronized(none) { none += key } else kept.put(key, made)
            main { if (made != null && row.wanted == key) row.show(made, fade = true) }
        }
    }

    /** The picture of a card of [w] by [h]. [done] also hears whether it was there at once. */
    fun large(item: Source, w: Int, h: Int, done: (Bitmap, Boolean) -> Unit) {
        val kind = Kind.of(item.entry.name)
        if (kind != Kind.IMAGE && kind != Kind.VIDEO) return
        val key = "$w|$h|${item.backend.identity}|${item.backend.absolute(item.entry.path)}|${item.entry.size}|${item.entry.modified}"
        kept.get(key)?.let { return done(it, true) }
        workers.execute {
            val made = runCatching { make(item, kind, maxOf(w, h))?.let { cut(it, w, h, 0f) } }.getOrNull() ?: return@execute
            kept.put(key, made)
            main { done(made, false) }
        }
    }

    /** Cut from the middle with its corners off, at the size it is drawn, so the list has nothing left to work out. */
    private fun cut(full: Bitmap, w: Int, h: Int, corner: Float): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val part = maxOf(w.toFloat() / full.width, h.toFloat() / full.height)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.shader = BitmapShader(full, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply {
                setScale(part, part)
                postTranslate((w - full.width * part) / 2, (h - full.height * part) / 2)
            })
        }
        Canvas(out).drawRoundRect(0f, 0f, w.toFloat(), h.toFloat(), corner, corner, paint)
        out.prepareToDraw()
        return out
    }

    private fun make(item: Source, kind: Kind, size: Int): Bitmap? {
        val backend: Backend = item.backend
        if (backend is CompanionBackend) return backend.thumbnail(item.entry.path, 128)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        val file = (backend as? LocalBackend)?.file(item.entry.path) ?: (backend as? Found)?.file(item.entry.path) ?: return null
        return if (kind == Kind.VIDEO) Pictures.frame(file, size) else Pictures.read(file, size)
    }
}

object Pictures {
    /** A picture out of a video whose shorter side is about [size], or null when there is none. */
    fun frame(file: File, size: Int): Bitmap? {
        val video = MediaMetadataRetriever()
        try {
            video.setDataSource(file.path)
            val full = video.getFrameAtTime(1_000_000) ?: return null
            val part = size.toFloat() / minOf(full.width, full.height)
            return if (part >= 1) full else scaled(full, part)
        } finally {
            video.release()
        }
    }

    fun scaled(bitmap: Bitmap, part: Float): Bitmap = Bitmap.createScaledBitmap(
        bitmap, (bitmap.width * part).toInt().coerceAtLeast(1), (bitmap.height * part).toInt().coerceAtLeast(1), true,
    )

    fun jpeg(bitmap: Bitmap, quality: Int): ByteArray =
        java.io.ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()

    /** A picture whose shorter side is at least [side], turned the way the camera was held. Null when it can't be read. */
    fun read(file: File, side: Int, most: Int = 4096): Bitmap? = photo(file, side, most)?.bitmap

    fun photo(file: File, side: Int, most: Int = 4096): Photo? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var part = 1
        while (minOf(bounds.outWidth, bounds.outHeight) / (part * 2) >= side || maxOf(bounds.outWidth, bounds.outHeight) / part > most) part *= 2
        val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = part }) ?: return null
        val turn = Matrix()
        when (runCatching { ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }.getOrDefault(1)) {
            2 -> turn.setScale(-1f, 1f)
            3 -> turn.setRotate(180f)
            4 -> turn.setScale(1f, -1f)
            5 -> turn.apply { setRotate(90f) }.postScale(-1f, 1f)
            6 -> turn.setRotate(90f)
            7 -> turn.apply { setRotate(-90f) }.postScale(-1f, 1f)
            8 -> turn.setRotate(-90f)
            else -> return photo(bitmap, part)
        }
        return photo(Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, turn, true), part)
    }

    private fun photo(bitmap: Bitmap, part: Int) = Photo(bitmap, bitmap.width.toFloat() * part, bitmap.height.toFloat() * part)
}
