package com.newexplorer.android

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.text.Editable
import android.text.InputType
import android.text.Spannable
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.MediaController
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.VideoView
import com.newexplorer.core.Answer
import com.newexplorer.core.Bytes
import com.newexplorer.core.Choice as Reply
import com.newexplorer.core.Dxf
import com.newexplorer.core.ExplorerError
import com.newexplorer.core.GCode
import com.newexplorer.core.Markdown
import com.newexplorer.core.MarkdownBlock
import com.newexplorer.core.MeshFiles
import com.newexplorer.core.Meter
import com.newexplorer.core.Source
import com.newexplorer.core.TextFile
import com.newexplorer.core.Transfer
import java.io.File

/** Shows one file and steps to the next one of its folder. */
class ViewerActivity : Activity() {
    private lateinit var title: TextView
    private lateinit var tools: LinearLayout
    private lateinit var leaf: Leaf
    private lateinit var stage: Stage
    private lateinit var foot: GlassBar
    private val content get() = leaf.page
    private val pace = Pace(this)
    private val near = Near(this)
    private var items: List<Source> = emptyList()
    private var index = 0
    private var job: Job? = null

    /** The file on this phone, once it is there. */
    private var file: File? = null
    private var close: (() -> Unit)? = null
    private var model: ModelView? = null

    /** Unsaved changes, or null while nothing is being edited. */
    private var edited: (() -> Boolean)? = null

    override fun attachBaseContext(base: Context) = super.attachBaseContext(Settings.looked(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // After Android ended the app in the background, the list is gone.
        val viewing = app.viewing ?: return finish()
        items = viewing.items
        index = savedInstanceState?.getInt("index") ?: viewing.index
        leaf = Leaf(this).apply {
            neighbour = ::beside
            turned = {
                index += it
                show(turned = true)
            }
        }
        stage = Stage(this).apply {
            fades = false
            addView(leaf)
        }
        val head = GlassBar(this, stage).apply {
            setPadding(context.dp(4), 0, context.dp(4), 0)
            addView(iconButton(context, R.drawable.ic_back, "Back to the folder") { leave { finish() } })
            title = label(context, "", 16f, bold = true).oneLine()
            addView(title, box(0, weight = 1f))
            tools = row(context)
            addView(tools)
        }
        foot = GlassBar(this, stage).apply { setPadding(context.dp(4), 0, context.dp(4), 0) }
        setContentView(screen {
            addView(Board(context).apply {
                addView(stage)
                fun bar(bar: View, high: Int, gravity: Int) = addView(bar, FrameLayout.LayoutParams(MATCH_PARENT, high, gravity).apply { setMargins(dp(6), dp(6), dp(6), dp(6)) })
                bar(head, dp(48), Gravity.TOP)
                bar(foot, WRAP_CONTENT, Gravity.BOTTOM)
            }, box(height = 0, weight = 1f).apply { setMargins(dp(6), dp(4), dp(6), dp(6)) })
        })
        show()
    }

    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        state.putInt("index", index)
    }

    override fun onStart() {
        super.onStart()
        pace.start()
    }

    override fun onStop() {
        pace.stop()
        super.onStop()
    }

    override fun finish() {
        super.finish()
        glide(R.anim.list_in, R.anim.file_out)
    }

    override fun onPause() {
        model?.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        model?.onResume()
    }

    override fun onDestroy() {
        if (::leaf.isInitialized) {
            leaf.rest()
            clear()
        }
        super.onDestroy()
    }

    @Deprecated("Android's older way back, which works on every version this app runs on")
    @Suppress("DEPRECATION")
    override fun onBackPressed() = leave { super.onBackPressed() }

    private fun leave(then: () -> Unit) {
        if (edited?.invoke() != true) return then()
        confirm(this, "Leave without saving?", "Your changes to “${items[index].entry.name}” would be lost.", "Leave", then)
    }

    private fun step(by: Int) {
        if (index + by !in items.indices) return
        leave { leaf.turn(by) }
    }

    /** What a finger pulls in from the side: the picture, if it is ready, or else the sign of its kind. */
    private fun beside(by: Int): FrameLayout? {
        val item = items.getOrNull(index + by) ?: return null
        return FrameLayout(this).apply {
            val photo = near.get(item)
            if (photo != null) addView(view(photo))
            else addView(ImageView(context).apply { setImageDrawable(context.icon(kindIcon(item.entry), R.color.quiet, 56)) }, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER))
        }
    }

    private fun clear() {
        job?.cancel()
        job = null
        close?.invoke()
        close = null
        model = null
        edited = null
    }

    /** [turned] is true while the page slides in. It may hold the picture already, and the page that leaves stays as it is. */
    private fun show(turned: Boolean = false) {
        clear()
        if (!turned) content.removeAllViews()
        stage.fades = false
        content.setPadding(0, dp(EDGE), 0, dp(EDGE))
        if ((content.getChildAt(0) as? PictureView) != null) content.setPadding(0, 0, 0, 0)
        val item = items[index]
        title.text = item.entry.name
        file = null
        tools.removeAllViews()
        foot()
        val page = content
        val kind = Kind.of(item.entry.name)
        val now = Job.start({ meter ->
            // Read before the file, so an edit can't be saved over a change made in between.
            val revision = if (item.backend.writable) item.backend.revision(item.entry.path) else null
            val file = onPhone(app, item, meter)
            Triple(file, revision, prepare(kind, file, item, meter))
        }, { problem -> failed(words(problem)) }) { (ready, revision, made) ->
            file = ready
            buttons()
            val had = page.getChildAt(0)
            if (kind != Kind.IMAGE || had !is PictureView) page.removeAllViews()
            made(revision)
            page.getChildAt(0)?.takeIf { it !== had && model == null && Motion.on }?.apply {
                alpha = 0f
                animate().alpha(1f).duration = 160
            }
            near.look(items, index)
        }
        job = now
        // Most files are here at once, and then a wheel would only flicker.
        later(220) {
            if (now.over || page.getChildAt(0) is PictureView) return@later
            page.removeAllViews()
            page.addView(ProgressBar(this), FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER))
        }
    }

    /** Lets a list or a page pass under the bars. */
    private fun under(view: ViewGroup) = view.apply {
        content.setPadding(0, 0, 0, 0)
        stage.fades = true
        setPadding(paddingLeft, dp(EDGE), paddingRight, if (items.size > 1) dp(EDGE) else dp(6))
        clipToPadding = false
    }

    private fun <T : PanZoomView> T.led(): T = apply {
        room = Rect(0, dp(EDGE), 0, dp(EDGE))
        dragged = leaf::drag
        released = leaf::release
    }

    private fun view(photo: Photo) = PictureView(this, photo).led()

    private fun failed(why: String) {
        content.removeAllViews()
        buttons()
        content.addView(column(this) {
            gravity = Gravity.CENTER
            setPadding(context.dp(32), 0, context.dp(32), 0)
            addView(label(context, why, 16f, R.color.quiet).apply { gravity = Gravity.CENTER })
            addView(wordButton(context, R.drawable.ic_send, "Open with another app") { share(Reach.OPEN) }, box(WRAP_CONTENT))
        }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    private enum class Reach { OPEN, SHARE }

    private fun share(how: Reach) {
        val item = items[index]
        fun go(file: File) {
            val uri = FilesProvider.lend(file, item.entry.name)
            val intent = if (how == Reach.OPEN) android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(uri, Kind.mime(item.entry.name))
            else android.content.Intent(android.content.Intent.ACTION_SEND).setType(Kind.mime(item.entry.name)).putExtra(android.content.Intent.EXTRA_STREAM, uri)
            intent.clipData = android.content.ClipData.newRawUri(null, uri)
            intent.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(android.content.Intent.createChooser(intent, null))
        }
        file?.let { return go(it) }
        Job.start({ onPhone(app, item, it) }, { tell(this, "This didn’t work", words(it)) }) {
            file = it
            go(it)
        }
    }

    private fun buttons() {
        tools.removeAllViews()
        tools.addView(iconButton(this, R.drawable.ic_send, "Open with another app") { share(Reach.OPEN) })
        tools.addView(iconButton(this, R.drawable.ic_share, "Share") { share(Reach.SHARE) })
    }

    private fun tool(icon: Int, says: String, tap: (View) -> Unit) = iconButton(this, icon, says, tap = tap).also { tools.addView(it, 0) }

    private fun foot(middle: View? = null) {
        foot.removeAllViews()
        val before = iconButton(this, R.drawable.ic_back, "File before") { step(-1) }
        val next = iconButton(this, R.drawable.ic_next, "Next file") { step(1) }
        before.on(index > 0)
        next.on(index < items.size - 1)
        foot.minimumHeight = dp(48)
        foot.addView(before)
        foot.addView(middle ?: label(this, "${index + 1} of ${items.size}", 14f, R.color.quiet).apply { gravity = Gravity.CENTER }, box(0, weight = 1f))
        foot.addView(next)
        foot.visibility = if (items.size > 1 || middle != null) View.VISIBLE else View.GONE
    }

    // MARK: Each kind of file

    /** The slow part, off the main thread. What it returns puts the result on the screen. */
    private fun prepare(kind: Kind, file: File, item: Source, meter: Meter): (String?) -> Unit = when (kind) {
        Kind.IMAGE -> picture(file)
        Kind.VIDEO, Kind.SOUND -> { _ -> media(file, kind) }
        Kind.PDF -> pdf(file)
        Kind.MODEL -> MeshFiles.read(file, item.entry.name, meter).let { mesh -> { _ -> mesh(mesh) } }
        Kind.TOOLPATH -> toolpath(file, item, meter)
        Kind.DRAWING -> Dxf.read(file, meter).let { drawing -> { _ -> drawing(drawing) } }
        Kind.MARKDOWN -> read(file).let { text -> Markdown.parse(text.text).let { blocks -> { revision -> markdown(blocks, text, revision) } } }
        Kind.TEXT -> read(file).let { text -> { revision -> text(text, revision) } }
        Kind.ARCHIVE, Kind.OTHER -> {
            // A name without a known ending can still be a text.
            val text = if (kind == Kind.OTHER && file.length() <= TextFile.LIMIT) TextFile.decode(file.readBytes()) else null
            if (text == null) throw ExplorerError("NewExplorer has no viewer for this kind of file.")
            ({ revision -> text(text, revision) })
        }
    }

    private fun picture(file: File): (String?) -> Unit {
        if (Build.VERSION.SDK_INT >= 28) {
            var moving = false
            val drawable = runCatching {
                ImageDecoder.decodeDrawable(ImageDecoder.createSource(file)) { decoder, info, _ ->
                    moving = info.isAnimated
                    if (!moving) throw IllegalStateException("still")
                    decoder.setTargetSampleSize(maxOf(1, maxOf(info.size.width, info.size.height) / 2048))
                }
            }.getOrNull()
            if (moving && drawable is AnimatedImageDrawable) return { _ ->
                content.addView(ImageView(this).apply { setImageDrawable(drawable) })
                drawable.start()
                close = { drawable.stop() }
            }
        }
        val photo = near.get(items[index]) ?: near.read(file) ?: throw ExplorerError("This picture is damaged, or Android can’t show its format.")
        return { _ ->
            content.setPadding(0, 0, 0, 0)
            val view = content.getChildAt(0) as? PictureView ?: view(photo).also(content::addView)
            // The page needs no more than the screen can show, until someone looks closer.
            view.closer = {
                view.closer = null
                Job.start({ Pictures.read(file, 2048) }) { full -> if (full != null && view.isAttachedToWindow) view.sharpen(full) }
            }
        }
    }

    private fun media(file: File, kind: Kind) {
        val video = VideoView(this)
        val control = MediaController(this)
        control.setAnchorView(video)
        video.setMediaController(control)
        video.setVideoPath(file.path)
        video.setOnPreparedListener {
            video.start()
            control.show(3000)
        }
        video.setOnErrorListener { _, _, _ ->
            close = null
            failed("Android can’t play this file.")
            true
        }
        if (kind == Kind.SOUND) content.addView(ImageView(this).apply { setImageDrawable(icon(R.drawable.ic_music, R.color.quiet, 96)) }, FrameLayout.LayoutParams(dp(96), dp(96), Gravity.CENTER))
        content.addView(video, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER))
        close = {
            control.hide()
            video.stopPlayback()
            (video.parent as? ViewGroup)?.removeView(video)
        }
    }

    private fun pdf(file: File): (String?) -> Unit {
        val opened = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        val pages = try {
            PdfRenderer(opened)
        } catch (e: Exception) {
            opened.close()
            throw ExplorerError(if (e is SecurityException) "This PDF needs a password, which NewExplorer can’t enter yet." else "This PDF is damaged.", e)
        }
        return { _ ->
            val list = ListView(this).apply {
                under(this)
                divider = null
                dividerHeight = dp(8)
                adapter = PdfPages(this@ViewerActivity, pages)
                isVerticalScrollBarEnabled = true
            }
            content.addView(list)
            close = {
                // A page that slides away keeps what it shows.
                if (isDestroyed) list.adapter = null
                // A page may still be drawn by the background thread, and this waits for it.
                background.execute { synchronized(pages) { pages.close() } }
            }
        }
    }

    private class PdfPages(private val context: Context, private val pages: PdfRenderer) : BaseAdapter() {
        private val count = pages.pageCount
        private val shapes = HashMap<Int, Float>()

        override fun getCount() = count
        override fun getItem(index: Int) = index
        override fun getItemId(index: Int) = index.toLong()

        override fun getView(index: Int, old: View?, parent: ViewGroup): View {
            val view = old as? ImageView ?: ImageView(context).apply {
                adjustViewBounds = true
                setBackgroundColor(-1)
            }
            val width = parent.width.coerceAtLeast(1)
            view.setImageDrawable(null)
            view.tag = index
            view.contentDescription = "Page ${index + 1} of $count"
            view.layoutParams = android.widget.AbsListView.LayoutParams(MATCH_PARENT, (width * (shapes[index] ?: 1.414f)).toInt())
            background.execute {
                val picture = runCatching {
                    synchronized(pages) {
                        if (view.tag != index) return@execute
                        pages.openPage(index).use { page ->
                            val height = (width.toFloat() * page.height / page.width).toInt().coerceIn(1, width * 6)
                            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                                it.eraseColor(-1)
                                page.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            }
                        }
                    }
                }.getOrNull() ?: return@execute
                main {
                    shapes[index] = picture.height.toFloat() / picture.width
                    if (view.tag == index) {
                        view.layoutParams = view.layoutParams.apply { height = picture.height }
                        view.setImageBitmap(picture)
                    }
                }
            }
            return view
        }
    }

    private fun show(view: ModelView) {
        model = view
        content.addView(view)
        close = {
            view.onPause()
            (view.parent as? ViewGroup)?.removeView(view)
        }
        tool(R.drawable.ic_cube, "Views") {
            choices(this, "Look from", listOf("Front" to (0f to 0f), "Right" to (-90f to 0f), "Back" to (180f to 0f), "Left" to (90f to 0f), "Top" to (0f to 90f), "Bottom" to (0f to -90f), "Corner" to (-30f to 25f))
                .map { (name, angle) -> Choice(R.drawable.ic_cube, name) { view.look(angle.first, angle.second) } })
        }
    }

    private fun mesh(mesh: com.newexplorer.core.Mesh) {
        show(ModelView(this, mesh))
        val (x, y, z) = mesh.size.map { if (it >= 100) "%.0f".format(it) else "%.1f".format(it) }
        note("$x × $y × $z · ${"%,d".format(mesh.triangles)} triangles")
    }

    private fun note(words: String) {
        content.addView(label(this, words, 13f, R.color.quiet).apply { setPadding(dp(12), dp(6), dp(12), dp(6)) }, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM).apply {
            if (content.paddingBottom == 0 && items.size > 1) bottomMargin = dp(EDGE)
        })
    }

    private fun toolpath(file: File, item: Source, meter: Meter): (String?) -> Unit {
        val path = GCode.read(file, item.entry.name, meter)
        return { revision ->
            val view = ModelView(this, path)
            show(view)
            val told = label(this, "", 13f, R.color.quiet).apply { gravity = Gravity.CENTER }
            fun tell(layer: Int) {
                told.text = "Layer ${layer + 1} of ${path.layers.size} · ${"%.2f".format(path.layers[layer].z)} mm"
            }
            note(listOfNotNull(path.notes["Time"], path.notes["Slicer"]).joinToString(" · ").ifEmpty { "${"%,d".format(path.lines.size / 6)} moves" })
            foot(column(this) {
                addView(told)
                if (path.layers.size > 1) addView(SeekBar(context).apply {
                    max = path.layers.size - 1
                    progress = max
                    contentDescription = "Layer"
                    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onStartTrackingTouch(bar: SeekBar) = Unit
                        override fun onStopTrackingTouch(bar: SeekBar) = Unit
                        override fun onProgressChanged(bar: SeekBar, now: Int, person: Boolean) {
                            tell(now)
                            view.layer(now)
                        }
                    })
                })
            })
            tell(path.layers.size - 1)
            var travel = false
            tool(R.drawable.ic_toolpath, "Travel moves") {
                travel = !travel
                view.travel(travel)
            }
            if (!item.entry.name.endsWith(".3mf", true)) tool(R.drawable.ic_text, "Code") {
                clear()
                content.removeAllViews()
                buttons()
                foot()
                tool(R.drawable.ic_toolpath, "Preview") { show() }
                job = Job.start({ read(file) }, { failed(words(it)) }) { text(it, revision) }
            }
        }
    }

    private fun drawing(drawing: com.newexplorer.core.Drawing) {
        val view = DrawingView(this, drawing).led()
        content.setPadding(0, 0, 0, 0)
        content.addView(view)
        val b = drawing.bounds
        fun size(value: Float) = if (value >= 100) "%.0f".format(value) else "%.2f".format(value).trimEnd('0').trimEnd('.', ',')
        note("${size(b[2] - b[0])} × ${size(b[3] - b[1])} ${drawing.units ?: "units"}")
        tool(R.drawable.ic_fit, "Fit to the screen") { view.reset() }
        val layers = (drawing.shapes.map { it.layer } + drawing.words.map { it.layer }).distinct().sorted()
        if (layers.size > 1) tool(R.drawable.ic_layers, "Layers") {
            dialog(this, "Layers", null, page(this) {
                for (layer in layers) addView(check(context, layer, layer !in view.hidden) { on -> view.hidden = if (on) view.hidden - layer else view.hidden + layer })
            }) { setPositiveButton("Close", null) }
        }
    }

    // MARK: Text

    private fun read(file: File): TextFile {
        val cut = file.length() > TextFile.LIMIT
        val bytes = if (cut) file.inputStream().use { input ->
            ByteArray(TextFile.PREVIEW).also { java.io.DataInputStream(input).readFully(it) }
        } else file.readBytes()
        return TextFile.decode(bytes, cut) ?: throw ExplorerError("This file doesn’t hold readable text.")
    }

    private fun text(file: TextFile, revision: String?) {
        val words = EditText(this).apply {
            background = null
            typeface = Typeface.MONOSPACE
            textSize = 13f
            setTextColor(color(R.color.words))
            gravity = Gravity.TOP
            setPadding(dp(12), dp(10), dp(12), dp(24))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            // Without the second line Android wraps nothing or loses the lines, depending on its version.
            isSingleLine = false
            setText(file.text)
            showSoftInputOnFocus = false
            isCursorVisible = false
            keyListener = null
            setTextIsSelectable(true)
        }
        content.addView(words, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        if (file.cut) note("Only the first ${Bytes.size(TextFile.PREVIEW.toLong())} are shown.")
        tool(R.drawable.ic_search, "Find") { find(words) }
        if (revision != null && !file.cut && items[index].backend.writable) tool(R.drawable.ic_edit, "Edit text") { edit(file, revision, words.selectionStart.coerceAtLeast(0)) }
    }

    private fun find(words: TextView) {
        val mark = BackgroundColorSpan(color(R.color.pressed))
        var from = 0
        ask(this, "Find", "Text", act = "Find next") { wanted ->
            val all = words.text
            var at = all.indexOf(wanted, from, ignoreCase = true)
            if (at < 0) at = all.indexOf(wanted, 0, ignoreCase = true)
            if (wanted.isEmpty() || at < 0) return@ask "This text isn’t in the file."
            from = at + 1
            (all as? Spannable)?.apply {
                removeSpan(mark)
                setSpan(mark, at, at + wanted.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            words.post {
                val line = words.layout?.getLineForOffset(at) ?: return@post
                words.scrollTo(0, (words.layout.getLineTop(line) - words.height / 3).coerceIn(0, maxOf(0, words.layout.height - words.height / 2)))
            }
            null
        }
    }

    private fun edit(file: TextFile, revision: String, cursor: Int) {
        content.removeAllViews()
        tools.removeAllViews()
        val field = EditText(this).apply {
            background = null
            typeface = Typeface.MONOSPACE
            textSize = 13f
            gravity = Gravity.TOP
            setPadding(dp(12), dp(10), dp(12), dp(24))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            isSingleLine = false
            setText(file.text)
            setSelection(cursor.coerceAtMost(text.length))
        }
        var changed = false
        edited = { changed }
        val save = wordButton(this, R.drawable.ic_checked, "Save") { save(file, field.text.toString(), revision) }
        save.on(false)
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable) {
                changed = true
                save.on(true)
            }
        })
        tools.addView(save)
        content.addView(field, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        field.requestFocus()
    }

    private fun save(file: TextFile, text: String, revision: String) {
        val item = items[index]
        job = Job.start({ meter ->
            Transfer(app.journal, meter) { Answer(Reply.STOP) }.save(file.encode(text), item.backend, item.entry.path, revision)
        }, { problem -> tell(this, "Not saved", words(problem) + "\n\nYour text is still here. Copy it to keep it.") }) {
            edited = null
            show()
        }
    }

    private fun markdown(blocks: List<MarkdownBlock>, text: TextFile, revision: String?) {
        val page = column(this) { setPadding(dp(16), dp(12), dp(16), dp(32)) }
        for (block in blocks.take(5000)) page.addView(view(block))
        content.addView(under(ScrollView(this).apply { addView(page) }))
        tool(R.drawable.ic_text, "Source") {
            content.removeAllViews()
            content.setPadding(0, dp(EDGE), 0, dp(EDGE))
            buttons()
            tool(R.drawable.ic_file, "Reader") { show() }
            text(text, revision)
        }
    }

    private companion object {
        /** A bar with the room around it. */
        const val EDGE = 60
    }
}
