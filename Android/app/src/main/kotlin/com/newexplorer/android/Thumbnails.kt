package com.newexplorer.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Outline
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.util.LruCache
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ImageView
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
    private val kept = object : LruCache<String, Bitmap>(24 shl 20) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val none = HashSet<String>()
    // The row that came last is the one on the screen, so it goes first.
    private val waiting = object : LinkedBlockingDeque<Runnable>() {
        override fun offer(e: Runnable) = offerFirst(e)
    }
    private val workers = ThreadPoolExecutor(2, 2, 10, TimeUnit.SECONDS, waiting).apply { allowCoreThreadTimeOut(true) }

    fun none(view: ImageView, icon: Int, color: Int) {
        view.tag = null
        view.clipToOutline = false
        val space = view.context.dp(7)
        view.setPadding(space, space, space, space)
        view.scaleType = ImageView.ScaleType.FIT_CENTER
        view.setImageDrawable(view.context.icon(icon, color))
    }

    fun show(view: ImageView, item: Source) {
        val entry = item.entry
        none(view, kindIcon(entry), if (entry.isFolder) R.color.folder else R.color.quiet)
        val kind = if (entry.isFolder) null else Kind.of(entry.name)
        val possible = when (item.backend) {
            is LocalBackend, is PhotosBackend -> kind == Kind.IMAGE || kind == Kind.VIDEO
            is CompanionBackend -> kind == Kind.IMAGE || kind == Kind.VIDEO || kind == Kind.PDF
            else -> false
        }
        if (!possible) return
        val key = "${item.backend.identity}|${item.backend.absolute(entry.path)}|${entry.size}|${entry.modified}"
        kept.get(key)?.let { return picture(view, it) }
        synchronized(none) { if (key in none) return }
        view.tag = key
        workers.execute {
            // By now the row may show something else.
            if (view.tag != key) return@execute
            val made = runCatching { make(item, kind!!) }.getOrNull()
            if (made == null) synchronized(none) { none += key } else kept.put(key, made)
            main { if (made != null && view.tag == key) picture(view, made) }
        }
    }

    private fun picture(view: ImageView, bitmap: Bitmap) {
        view.setPadding(0, 0, 0, 0)
        view.scaleType = ImageView.ScaleType.CENTER_CROP
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, view.context.dp(6).toFloat())
        }
        view.clipToOutline = true
        view.setImageBitmap(bitmap)
    }

    private fun make(item: Source, kind: Kind): Bitmap? {
        val size = context.dp(48)
        val backend: Backend = item.backend
        if (backend is CompanionBackend) return backend.thumbnail(item.entry.path, 128)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        val file = (backend as? LocalBackend)?.file(item.entry.path) ?: (backend as? PhotosBackend)?.file(item.entry.path) ?: return null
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
    fun read(file: File, side: Int, most: Int = 4096): Bitmap? {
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
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, turn, true)
    }
}
