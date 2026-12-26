package com.newexplorer.android

import android.annotation.SuppressLint
import android.content.Context
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import com.newexplorer.core.Bytes
import com.newexplorer.core.Entry
import com.newexplorer.core.Paths
import com.newexplorer.core.Source

/** Draws one [Pane] and passes taps on. The order of its parts is the iPhone app's. */
@SuppressLint("ViewConstructor")
class PaneView(context: Context, val pane: Pane, private val host: Actions) : LinearLayout(context) {
    private val app = context.app
    private val place = TextView(context)
    private val crumbs = LinearLayout(context)
    private val crumbScroll = HorizontalScrollView(context)
    private val select = iconButton(context, R.drawable.ic_select, "Select") { pane.selectMode(!pane.selecting) }
    private val back = iconButton(context, R.drawable.ic_back, "Back") { pane.goBack() }
    private val up = iconButton(context, R.drawable.ic_up, "Parent folder") { pane.goUp() }
    private val more = iconButton(context, R.drawable.ic_more, "More") { host.paneMenu(pane) }
    private val searchRow = LinearLayout(context)
    private val search = EditText(context)
    private val subfolders = CheckBox(context)
    private val list = ListView(context)
    private val note = LinearLayout(context)
    private val noteWords = label(context, "", 15f, R.color.quiet)
    private val busy = ProgressBar(context)
    private val copy = wordButton(context, R.drawable.ic_copy, "Copy") { host.shelve(pane, move = false) }
    private val cut = wordButton(context, R.drawable.ic_cut, "Cut") { host.shelve(pane, move = true) }
    private val send = wordButton(context, R.drawable.ic_send, "Send") { host.send(pane) }
    private val delete = iconButton(context, R.drawable.ic_delete, "Delete", R.color.danger) { host.delete(pane) }
    private val paste = wordButton(context, R.drawable.ic_paste, "Paste here") { host.paste(pane) }
    private val actions = LinearLayout(context)
    private val rows = Rows()
    private var typing = false

    init {
        orientation = VERTICAL
        clipToOutline = true
        background = android.graphics.drawable.GradientDrawable().apply {
            setColor(context.color(R.color.panel))
            cornerRadius = context.dp(14).toFloat()
            setStroke(maxOf(1, context.dp(1) / 2), context.color(R.color.hairline))
        }
        addView(head())
        addView(line(context))
        addView(searchRow())
        addView(FrameLayout(context).apply {
            addView(list)
            addView(note, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            addView(busy, FrameLayout.LayoutParams(context.dp(36), context.dp(36), Gravity.CENTER))
        }, box(height = 0, weight = 1f))
        addView(line(context))
        addView(actions())
        list.adapter = rows
        list.divider = null
        list.setOnItemClickListener { _, _, index, _ -> tapped(index) }
        list.setOnItemLongClickListener { _, _, index, _ -> held(index) }
        pane.view = { moved -> show(moved) }
        show(false)
    }

    private fun head() = row(context) {
        setBackgroundColor(context.color(R.color.bar))
        setPadding(context.dp(6), context.dp(4), context.dp(2), context.dp(4))
        place.apply {
            text = pane.label
            textSize = 13f
            setTextColor(context.color(R.color.accent))
            gravity = Gravity.CENTER_VERTICAL
            compoundDrawablePadding = context.dp(4)
            background = context.touchable(R.color.pressed)
            setPadding(context.dp(10), 0, context.dp(8), 0)
            contentDescription = "Places for pane ${pane.label}"
            setOnClickListener { host.placesMenu(pane) }
        }
        addView(place, box(ViewGroup.LayoutParams.WRAP_CONTENT, context.dp(40)))
        crumbs.gravity = Gravity.CENTER_VERTICAL
        crumbScroll.isHorizontalScrollBarEnabled = false
        crumbScroll.addView(crumbs)
        addView(crumbScroll, box(0, context.dp(44), 1f).apply { setMargins(context.dp(4), 0, 0, 0) })
        for (button in listOf(select, back, up, more)) addView(button, box(context.dp(40), context.dp(44)))
    }

    private fun searchRow() = searchRow.apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(12), 0, context.dp(8), 0)
        search.apply {
            hint = "Search this location"
            background = null
            textSize = 15f
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setCompoundDrawables(context.icon(R.drawable.ic_search, R.color.quiet, 20), null, null, null)
            compoundDrawablePadding = context.dp(8)
            setPadding(0, 0, 0, 0)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable) {
                    if (typing) return
                    val words = s.toString()
                    // A search through folders waits for the end of the word.
                    if (subfolders.isChecked) later(400) { if (search.text.toString() == words && pane.search != words) pane.find(words, true) }
                    else pane.find(words, false)
                }
            })
            setOnEditorActionListener { _, _, _ ->
                pane.find(text.toString(), subfolders.isChecked)
                host.hideKeyboard(this)
                true
            }
        }
        addView(search, box(0, context.dp(44), 1f))
        subfolders.apply {
            text = "Subfolders"
            textSize = 14f
            setTextColor(context.color(R.color.accent))
            setOnCheckedChangeListener { _, on -> if (!typing) pane.find(search.text.toString(), on) }
        }
        addView(subfolders, box(ViewGroup.LayoutParams.WRAP_CONTENT, context.dp(44)))
    }

    private fun actions() = actions.apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(2), 0, context.dp(2), 0)
        setBackgroundColor(context.color(R.color.bar))
        addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(row(context) { for (button in listOf(copy, cut, send, delete)) addView(button) })
        }, box(0, context.dp(48), 1f))
        addView(paste, box(ViewGroup.LayoutParams.WRAP_CONTENT, context.dp(44)))
    }

    private fun show(moved: Boolean) {
        val at = pane.location
        val placeIcon = when {
            at.isHome -> R.drawable.ic_panes
            at.backend is PhotosBackend -> R.drawable.ic_photos
            at.backend is com.newexplorer.core.ArchiveBackend -> R.drawable.ic_archive
            at.backend is com.newexplorer.core.LocalBackend -> R.drawable.ic_phone
            at.backend is com.newexplorer.core.CompanionBackend -> R.drawable.ic_pc
            else -> R.drawable.ic_server
        }
        place.setCompoundDrawables(context.icon(placeIcon, size = 20), null, context.icon(R.drawable.ic_down, size = 14), null)
        address()
        back.on(pane.canGoBack)
        up.on(pane.canGoUp)
        select.on(!at.isHome)
        select.setImageDrawable(context.icon(if (pane.selecting) R.drawable.ic_checked else R.drawable.ic_select))
        select.contentDescription = if (pane.selecting) "Done selecting" else "Select"
        searchRow.visibility = if (at.isHome) View.GONE else View.VISIBLE
        actions.visibility = if (at.isHome) View.GONE else View.VISIBLE
        typing = true
        if (search.text.toString() != pane.search) search.setText(pane.search)
        subfolders.isChecked = pane.subfolders
        subfolders.visibility = if (at.backend is PhotosBackend) View.GONE else View.VISIBLE
        typing = false

        val some = pane.selected.isNotEmpty()
        val writable = at.backend?.writable == true
        copy.on(some)
        cut.on(some && writable)
        send.on(some)
        delete.visibility = if (some && writable) View.VISIBLE else View.GONE
        val shelf = app.shelf
        paste.on(shelf != null && writable)
        paste.text = if (shelf == null) "Paste here" else "Paste ${shelf.items.size}"
        paste.contentDescription = if (shelf == null) "Paste here" else "Paste ${count(shelf.items.size, "item")} here"

        rows.update()
        if (moved) list.setSelection(0)
        busy.visibility = if (pane.loading != null && pane.rows.isEmpty()) View.VISIBLE else View.GONE
        note()
    }

    private fun address() {
        crumbs.removeAllViews()
        val parts = pane.location.crumbs()
        if (parts.isEmpty()) crumbs.addView(label(context, "Places", bold = true).apply { setPadding(context.dp(6), 0, 0, 0) })
        parts.forEachIndexed { index, (name, path) ->
            val last = index == parts.size - 1
            if (index > 0) crumbs.addView(label(context, "/", color = R.color.quiet))
            crumbs.addView(label(context, name, color = if (last) R.color.words else R.color.accent, bold = last).apply {
                gravity = Gravity.CENTER_VERTICAL
                minHeight = context.dp(44)
                setPadding(context.dp(4), 0, context.dp(4), 0)
                if (!last) {
                    background = context.touchable()
                    setOnClickListener { pane.open(Location(pane.location.backend, path)) }
                }
            })
        }
        crumbScroll.post { crumbScroll.fullScroll(View.FOCUS_RIGHT) }
    }

    private fun note() {
        note.removeAllViews()
        note.orientation = VERTICAL
        note.gravity = Gravity.CENTER
        note.setPadding(context.dp(28), context.dp(8), context.dp(28), context.dp(8))
        val words = when {
            pane.location.isHome -> null
            pane.problem != null -> pane.problem
            pane.loading != null || pane.rows.isNotEmpty() -> null
            pane.search.isNotBlank() -> "Nothing found for “${pane.search}”."
            else -> "This folder is empty."
        }
        note.visibility = if (words == null) View.GONE else View.VISIBLE
        if (words == null) return
        noteWords.text = words
        noteWords.gravity = Gravity.CENTER
        note.addView(noteWords)
        if (pane.problem != null) note.addView(wordButton(context, R.drawable.ic_refresh, "Try again") { pane.load() }, box(ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun tapped(index: Int) {
        host.activate(pane)
        if (pane.location.isHome) return host.home(pane)[index].tap()
        val entry = pane.rows.getOrNull(index) ?: return
        when {
            pane.selecting -> pane.toggle(entry)
            entry.isFolder -> pane.open(Location(pane.location.backend, entry.path))
            else -> host.openFile(pane, entry)
        }
    }

    private fun held(index: Int): Boolean {
        host.activate(pane)
        if (pane.location.isHome) {
            val hold = host.home(pane)[index].hold ?: return false
            hold()
            return true
        }
        val entry = pane.rows.getOrNull(index) ?: return false
        if (pane.selecting) pane.toggle(entry) else host.itemMenu(pane, entry)
        return true
    }

    private class Row(val view: LinearLayout, val tick: ImageView, val picture: ImageView, val name: TextView, val detail: TextView, val arrow: ImageView)

    private inner class Rows : BaseAdapter() {
        private var home: List<Choice> = emptyList()

        fun update() {
            home = if (pane.location.isHome) host.home(pane) else emptyList()
            notifyDataSetChanged()
        }

        override fun getCount() = if (pane.location.isHome) home.size else pane.rows.size
        override fun getItem(index: Int): Any = if (pane.location.isHome) home[index] else pane.rows[index]
        override fun getItemId(index: Int) = index.toLong()

        override fun getView(index: Int, old: View?, parent: ViewGroup): View {
            val row = old?.tag as? Row ?: make()
            if (pane.location.isHome) {
                val item = home[index]
                fill(row, item.title, item.detail, false)
                app.thumbnails.none(row.picture, item.icon, R.color.accent)
                row.view.contentDescription = listOfNotNull(item.title, item.detail).joinToString(", ")
                return row.view
            }
            val entry = pane.rows[index]
            fill(row, entry.name, detail(entry), entry.isFolder && !pane.selecting)
            app.thumbnails.show(row.picture, Source(pane.location.backend!!, entry))
            val ticked = entry.path in pane.selected
            row.tick.visibility = if (pane.selecting) View.VISIBLE else View.GONE
            row.tick.setImageDrawable(context.icon(if (ticked) R.drawable.ic_checked else R.drawable.ic_unchecked, if (ticked) R.color.accent else R.color.quiet))
            row.view.setBackgroundColor(if (ticked) context.color(R.color.pressed) else 0)
            row.view.contentDescription = buildString {
                append(entry.name)
                append(if (entry.isFolder) ", folder" else ", ${detail(entry)}")
                if (pane.selecting) append(if (ticked) ", selected" else ", not selected")
            }
            return row.view
        }

        private fun fill(row: Row, name: String, detail: String?, arrow: Boolean) {
            row.name.text = name
            row.detail.text = detail
            row.detail.visibility = if (detail.isNullOrEmpty()) View.GONE else View.VISIBLE
            row.arrow.visibility = if (arrow) View.VISIBLE else View.GONE
            row.tick.visibility = View.GONE
            row.view.setBackgroundColor(0)
        }

        private fun detail(entry: Entry): String = listOfNotNull(
            entry.size?.let(Bytes::size),
            date(context, entry.modified).takeIf { it.isNotEmpty() },
            // A find in a subfolder says where it is.
            Paths.parent(entry.path).takeIf { it != pane.location.path }?.removePrefix(pane.location.path)?.trim('/')?.takeIf { it.isNotEmpty() },
        ).joinToString(" · ")

        private fun make(): Row {
            val tick = ImageView(context)
            val picture = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            val name = label(context, "").oneLine()
            val detail = label(context, "", 13f, R.color.quiet).oneLine(TextUtils.TruncateAt.END)
            val arrow = ImageView(context).apply { setImageDrawable(context.icon(R.drawable.ic_next, R.color.quiet, 18)) }
            val view = row(context) {
                minimumHeight = context.dp(56)
                setPadding(context.dp(12), context.dp(6), context.dp(12), context.dp(6))
                addView(tick, box(context.dp(24), context.dp(24)).apply { marginEnd = context.dp(10) })
                addView(picture, box(context.dp(40), context.dp(40)))
                addView(column(context) {
                    setPadding(context.dp(12), 0, context.dp(8), 0)
                    addView(name)
                    addView(detail)
                }, box(0, weight = 1f))
                addView(arrow, box(context.dp(18), context.dp(18)))
            }
            return Row(view, tick, picture, name, detail, arrow).also { view.tag = it }
        }
    }
}
