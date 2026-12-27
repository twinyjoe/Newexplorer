package com.newexplorer.android

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.Gravity
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.HorizontalScrollView
import android.widget.LinearLayout

/** The list of backgrounds. The app stays bright above it, and shows each choice at once. */
class Backgrounds(private val screen: MainActivity) {
    private val app = screen.app
    private var shown: AlertDialog? = null
    private var sheet: Glass.Sheet? = null
    private var tiles = emptyList<Tile>()
    private var job: Job? = null

    fun show() {
        close()
        // Without a photo of one's own its place is only a button.
        tiles = Background.values().map { what -> Tile(screen, what) { if (what == Background.PHOTO && !OwnPhoto.exists(screen)) pick() else choose(what) } }
        val strip = row(screen) {
            setPadding(context.dp(18), context.dp(4), context.dp(18), context.dp(4))
            clipToPadding = false
            tiles.forEach { addView(it, box(LinearLayout.LayoutParams.WRAP_CONTENT)) }
        }
        val scroll = HorizontalScrollView(screen).apply {
            isHorizontalScrollBarEnabled = false
            addView(strip)
        }
        val view = column(screen) {
            addView(row(context) {
                setPadding(context.dp(24), context.dp(16), context.dp(12), context.dp(6))
                addView(label(context, "Background", 20f, bold = true), box(0, weight = 1f))
                addView(wordButton(context, R.drawable.ic_checked, "Done") { close() })
            })
            addView(scroll)
            addView(row(context) {
                gravity = Gravity.CENTER
                setPadding(context.dp(12), context.dp(2), context.dp(12), context.dp(8))
                addView(wordButton(context, R.drawable.ic_image, "Choose a photo") { pick() })
            })
        }
        val dialog = AlertDialog.Builder(screen).setView(view).create()
        shown = dialog
        sheet = dialog.glass(menu = true, dim = 0f)
        // Nothing is dimmed here, so the clock keeps the color that it has without the list.
        dialog.window?.let { page?.ink(it) }
        mark()
        fill(tiles)
        scroll.post { tiles.firstOrNull { it.isSelected }?.let { scroll.scrollTo(it.left - (scroll.width - it.width) / 2, 0) } }
    }

    fun close() {
        shown?.dismiss()
        shown = null
        sheet = null
    }

    /** Draws the small pictures on another thread. */
    private fun fill(which: List<Tile>) {
        for (tile in which) {
            if (tile.what == Background.PHOTO && !OwnPhoto.exists(screen)) continue
            Job.start({ Glass.sample(screen, tile.what, screen.dp(Tile.WIDE), screen.dp(Tile.HIGH)) }) { tile.picture = it }
        }
    }

    private val page get() = (screen.findViewById<View>(android.R.id.content) as? ViewGroup)?.getChildAt(0) as? Page

    private fun mark() = tiles.forEach { it.isSelected = it.what == app.settings.background }

    private fun choose(what: Background) {
        if (what == app.settings.background && job?.over != false) return
        app.settings.background = what
        mark()
        renew()
    }

    /** Makes the new background on another thread and lets it come through the old one. */
    private fun renew() {
        val page = page ?: return
        job?.cancel()
        job = Job.start({ Glass.ready(screen, page.width, page.height) }) { made ->
            fade(page, {
                Glass.take(made)
                page.ink()
                shown?.window?.let(page::ink)
                page.redraw()
            }) {
                // The list lies on a picture of the page, which is a new one now.
                Glass.look(screen) { look -> sheet?.show(look) }
            }
        }
    }

    /** Puts a picture of the page as it is over it, and lets that go after [change]. */
    private fun fade(page: View, change: () -> Unit, done: () -> Unit) {
        fun atOnce() {
            change()
            page.post(done)
        }
        if (!Motion.on || !page.isAttachedToWindow) return atOnce()
        val before = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(screen.window, before, { result ->
                if (result != PixelCopy.SUCCESS) return@request atOnce()
                val cover = BitmapDrawable(screen.resources, before).apply { setBounds(0, 0, page.width, page.height) }
                page.overlay.add(cover)
                change()
                val over = {
                    page.overlay.remove(cover)
                    page.post(done)
                    Unit
                }
                Motion.run(Motion.travel, 1f, 0f, end = over) { cover.alpha = (it.coerceIn(0f, 1f) * 255).toInt() }
            }, Handler(Looper.getMainLooper()))
        } catch (_: IllegalArgumentException) {
            atOnce()
        }
    }

    // MARK: A photo

    private fun pick() {
        // From Android 13 on the phone's own list of photos. Before that, whatever app has photos to give.
        val asks = listOfNotNull(
            if (Build.VERSION.SDK_INT >= 33) Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*") else null,
            Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE),
        )
        for (ask in asks) try {
            @Suppress("DEPRECATION")
            return screen.startActivityForResult(ask, REQUEST)
        } catch (_: ActivityNotFoundException) {
            continue
        }
        tell(screen, "No photos to choose from", "This phone has no app that can hand over a photo.")
    }

    /** What the person picked. */
    fun take(photo: Uri) {
        Job.start({ OwnPhoto.keep(screen, photo) }, { tell(screen, "This photo can’t be used", words(it)) }) {
            app.settings.background = Background.PHOTO
            mark()
            renew()
            fill(tiles.takeLast(1))
        }
    }

    companion object {
        const val REQUEST = 3
    }
}

/** One background to choose, as a small screen with a pane of glass on it. */
@SuppressLint("ViewConstructor")
class Tile(context: Context, val what: Background, tap: () -> Unit) : View(context) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val words = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 12.5f, resources.displayMetrics)
        textAlign = Paint.Align.CENTER
    }
    private var seen = 0f

    var picture: Bitmap? = null
        set(value) {
            field = value
            fill.shader = value?.let { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
            Motion.run(Motion.quick) {
                seen = it.coerceIn(0f, 1f)
                invalidate()
            }
        }

    init {
        contentDescription = what.title
        isFocusable = true
        setOnClickListener { tap() }
        Motion.press(this, 0.94f)
    }

    override fun onMeasure(wide: Int, high: Int) = setMeasuredDimension(context.dp(WIDE + 12), (context.dp(HIGH + 14) + words.fontSpacing).toInt())

    override fun onDraw(canvas: Canvas) {
        val dp = resources.displayMetrics.density
        val corner = 16 * dp
        canvas.save()
        canvas.translate(6 * dp, 5 * dp)
        val shader = fill.shader
        if (shader == null || seen < 1f) {
            fill.shader = null
            fill.color = context.color(R.color.pressed)
            canvas.drawRoundRect(0f, 0f, WIDE * dp, HIGH * dp, corner, corner, fill)
            if (shader == null && what == Background.PHOTO) {
                val icon = Icons.get(context, R.drawable.ic_add, R.color.accent, 26)
                fill.alpha = 255
                canvas.drawBitmap(icon, (WIDE * dp - icon.width) / 2, (HIGH * dp - icon.height) / 2, fill)
            }
            fill.shader = shader
        }
        if (shader != null) {
            fill.alpha = (seen * 255).toInt()
            canvas.drawRoundRect(0f, 0f, WIDE * dp, HIGH * dp, corner, corner, fill)
        }
        line.color = context.color(if (isSelected) R.color.accent else R.color.hairline)
        line.strokeWidth = (if (isSelected) 3 else 1) * dp
        val out = if (isSelected) 2.5f * dp else 0f
        canvas.drawRoundRect(-out, -out, WIDE * dp + out, HIGH * dp + out, corner + out, corner + out, line)
        words.color = context.color(if (isSelected) R.color.accent else R.color.words)
        canvas.drawText(what.title, WIDE * dp / 2, HIGH * dp + 7 * dp - words.fontMetrics.ascent, words)
        canvas.restore()
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.RadioButton"
        info.isCheckable = true
        info.isChecked = isSelected
    }

    companion object {
        const val WIDE = 78
        const val HIGH = 138
    }
}
