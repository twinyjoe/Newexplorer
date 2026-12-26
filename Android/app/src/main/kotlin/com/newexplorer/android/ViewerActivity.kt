package com.newexplorer.android

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Typeface
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.text.Editable
import android.text.InputType
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.TextWatcher
import android.text.method.LinkMovementMethod
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.URLSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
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
    private lateinit var content: FrameLayout
    private lateinit var foot: LinearLayout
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
        setContentView(column(this) {
            fitsSystemWindows = true
            addView(row(context) {
                setBackgroundColor(context.color(R.color.bar))
                setPadding(context.dp(4), context.dp(2), context.dp(4), context.dp(2))
                addView(iconButton(context, R.drawable.ic_back, "Back to the folder") { leave { finish() } })
                title = label(context, "", 16f, bold = true).oneLine()
                addView(title, box(0, weight = 1f))
                tools = row(context)
                addView(tools)
            })
            addView(line(context))
            content = FrameLayout(context)
            addView(content, box(height = 0, weight = 1f))
            foot = row(context) {
                setBackgroundColor(context.color(R.color.bar))
                setPadding(context.dp(4), 0, context.dp(4), 0)
            }
            addView(foot)
        })
        show()
    }

    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        state.putInt("index", index)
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
        clear()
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
        leave {
            index += by
            show()
        }
    }

    private fun clear() {
        job?.cancel()
        job = null
        close?.invoke()
        close = null
        model = null
        edited = null
        content.removeAllViews()
    }

    private fun show() {
        clear()
        val item = items[index]
        title.text = item.entry.name
        file = null
        tools.removeAllViews()
        foot()
        val busy = ProgressBar(this)
        content.addView(busy, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER))
        val kind = Kind.of(item.entry.name)
        job = Job.start({ meter ->
            // Read before the file, so an edit can't be saved over a change made in between.
            val revision = if (item.backend.writable) item.backend.revision(item.entry.path) else null
            val file = onPhone(app, item, meter)
            Triple(file, revision, prepare(kind, file, item, meter))
        }, { problem -> failed(words(problem)) }) { (ready, revision, made) ->
            content.removeAllViews()
            file = ready
            buttons()
            made(revision)
        }
    }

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
        val bitmap = Pictures.read(file, 2048) ?: throw ExplorerError("This picture is damaged, or Android can’t show its format.")
        return { _ -> content.addView(PictureView(this, bitmap).apply { swiped = ::step }) }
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
                dividerHeight = dp(8)
                setBackgroundColor(color(R.color.canvas))
                adapter = PdfPages(this@ViewerActivity, pages)
                isVerticalScrollBarEnabled = true
            }
            content.addView(list)
            close = {
                list.adapter = null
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
        close = { view.onPause() }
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
        content.addView(label(this, words, 13f, R.color.quiet).apply { setPadding(dp(12), dp(6), dp(12), dp(6)) }, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM))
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
                close?.invoke()
                close = null
                model = null
                content.removeAllViews()
                buttons()
                foot()
                tool(R.drawable.ic_toolpath, "Preview") { show() }
                job = Job.start({ read(file) }, { failed(words(it)) }) { text(it, revision) }
            }
        }
    }

    private fun drawing(drawing: com.newexplorer.core.Drawing) {
        val view = DrawingView(this, drawing).apply { swiped = ::step }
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
        content.addView(ScrollView(this).apply { addView(page) })
        tool(R.drawable.ic_text, "Source") {
            content.removeAllViews()
            buttons()
            tool(R.drawable.ic_file, "Reader") { show() }
            text(text, revision)
        }
    }

    private fun view(block: MarkdownBlock): View {
        fun words(runs: List<MarkdownBlock.Run>, size: Float = 16f) = label(this, styled(runs), size).apply {
            setLineSpacing(0f, 1.25f)
            setPadding(0, dp(5), 0, dp(5))
            if (runs.any { it.link != null }) movementMethod = LinkMovementMethod.getInstance() else setTextIsSelectable(true)
        }
        return when (block) {
            is MarkdownBlock.Heading -> words(block.text.map { it.copy(bold = true) }, floatArrayOf(26f, 22f, 19f, 17f, 16f, 15f)[block.level - 1]).apply { setPadding(0, dp(16), 0, dp(4)) }
            is MarkdownBlock.Paragraph -> words(block.text)
            is MarkdownBlock.Item -> words(listOf(MarkdownBlock.Run(block.mark + "  ")) + block.text).apply {
                setPadding(dp(8 + 18 * block.depth), dp(2), 0, dp(2))
                (this.text as? Spannable)?.setSpan(LeadingMarginSpan.Standard(0, dp(18)), 0, this.text.length, 0)
            }
            is MarkdownBlock.Quote -> row(this) {
                addView(View(context).apply { setBackgroundColor(context.color(R.color.accent)) }, box(context.dp(3), MATCH_PARENT))
                addView(words(block.text).apply {
                    setTextColor(context.color(R.color.quiet))
                    setPadding(context.dp(12), context.dp(4), 0, context.dp(4))
                }, box(0, weight = 1f))
            }
            is MarkdownBlock.Code -> HorizontalScrollView(this).apply {
                background = context.touchable(R.color.canvas, 8)
                addView(label(context, block.text, 13f).apply {
                    typeface = Typeface.MONOSPACE
                    setPadding(context.dp(12), context.dp(10), context.dp(12), context.dp(10))
                    setTextIsSelectable(true)
                })
            }
            is MarkdownBlock.Table -> HorizontalScrollView(this).apply {
                addView(android.widget.TableLayout(context).apply {
                    block.rows.forEachIndexed { index, cells ->
                        addView(android.widget.TableRow(context).apply {
                            if (index % 2 == 0) setBackgroundColor(context.color(R.color.canvas))
                            for (cell in cells) addView(words(if (index == 0) cell.map { it.copy(bold = true) } else cell, 14f).apply {
                                maxWidth = context.dp(260)
                                setPadding(context.dp(8), context.dp(6), context.dp(12), context.dp(6))
                            })
                        })
                    }
                })
            }
            MarkdownBlock.Rule -> line(this).apply { layoutParams = box(height = dp(1)).apply { setMargins(0, dp(12), 0, dp(12)) } }
        }
    }

    private fun styled(runs: List<MarkdownBlock.Run>): CharSequence {
        val out = SpannableStringBuilder()
        for (run in runs) {
            val start = out.length
            out.append(run.text)
            fun span(what: Any) = out.setSpan(what, start, out.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (run.bold) span(StyleSpan(Typeface.BOLD))
            if (run.italic) span(StyleSpan(Typeface.ITALIC))
            if (run.strike) span(StrikethroughSpan())
            if (run.code) {
                span(TypefaceSpan("monospace"))
                span(RelativeSizeSpan(0.9f))
                span(BackgroundColorSpan(color(R.color.canvas)))
            }
            // Only addresses that a browser opens. A link to another file stays plain text.
            if (run.link?.startsWith("http") == true) span(URLSpan(run.link)) else if (run.link != null) span(ForegroundColorSpan(color(R.color.accent)))
        }
        return out
    }
}
