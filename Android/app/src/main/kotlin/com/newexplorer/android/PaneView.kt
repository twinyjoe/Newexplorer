package com.newexplorer.android

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.InsetDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.inputmethod.EditorInfo
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import com.newexplorer.core.Entry
import com.newexplorer.core.Paths
import com.newexplorer.core.Source

/**
 * Draws one [Pane] and passes taps on. The order of its parts is the iPhone app's.
 *
 * The list fills the whole pane, and the bars float over it. There are two lists: the one in front, and one that waits for the next
 * folder. Opening a folder fills the second and then moves both, so the old list stays until the new one is ready.
 */
@SuppressLint("ViewConstructor")
class PaneView(context: Context, val pane: Pane, private val host: Actions) : Board(context) {
    private val app = context.app
    private val stage = Stage(context)
    private val head = GlassBar(context, stage)
    private val searchBar = GlassBar(context, stage, 22)
    private val foot = GlassBar(context, stage)

    /** What the head holds: the address of a folder, or on the home page the way to a search. */
    private val tools = row(context)
    private val seek = row(context)
    private val pill = GlassBar(context, stage, 26)
    private val homePage = HomePage(context, pane, host)

    private val place = TextView(context)
    private val crumbs = LinearLayout(context)
    private val crumbScroll = HorizontalScrollView(context)
    private val select = iconButton(context, R.drawable.ic_select, "Select") { pane.selectMode(!pane.selecting) }
    private val back = iconButton(context, R.drawable.ic_back, "Back") { pane.goBack() }
    private val up = iconButton(context, R.drawable.ic_up, "Parent folder") { pane.goUp() }
    private val more = iconButton(context, R.drawable.ic_more, "More") { host.paneMenu(pane) }
    private val search = EditText(context)
    private val subfolders = CheckBox(context)
    private val note = LinearLayout(context)
    private val noteWords = label(context, "", 15f, R.color.quiet)
    private val busy = ProgressBar(context)
    private val copy = wordButton(context, R.drawable.ic_copy, "Copy") { host.shelve(pane, move = false) }
    private val cut = wordButton(context, R.drawable.ic_cut, "Cut") { host.shelve(pane, move = true) }
    private val send = wordButton(context, R.drawable.ic_send, "Send") { host.send(pane) }
    private val delete = iconButton(context, R.drawable.ic_delete, "Delete", R.color.danger) { host.delete(pane) }
    private val paste = wordButton(context, R.drawable.ic_paste, "Paste here") { host.paste(pane) }
    private val restore = wordButton(context, R.drawable.ic_restore, "Put back") { host.cleaning.putBack(pane.chosen()) }
    private val empty = wordButton(context, R.drawable.ic_delete, "Empty trash", R.color.danger) { host.cleaning.empty(pane) }
    private var typing = false

    private val pages = listOf(Page(), Page())
    private var front = pages[0]
    private var turning: Motion.Run? = null
    private var picking: Motion.Run? = null
    private var pick = 0f

    /** Which way the pane went since the front list was filled. */
    private var coming: Move? = null
    private var waits = 0
    private var headShown: Any? = null

    init {
        for (page in pages) stage.addView(page.list)
        homePage.visibility = View.INVISIBLE
        homePage.room(context.dp(BAR + 2 * GAP), context.dp(PILL + 4 * GAP))
        stage.addView(homePage)
        stage.addView(note, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        stage.addView(busy, LayoutParams(context.dp(36), context.dp(36), Gravity.CENTER))
        note.orientation = LinearLayout.VERTICAL
        note.gravity = Gravity.CENTER
        note.setPadding(context.dp(28), context.dp(BAR + 2 * GAP), context.dp(28), context.dp(8))
        busy.visibility = View.GONE
        addView(stage)
        searchBar()
        head()
        foot()
        pill()
        fun bar(bar: View, high: Int, top: Int, gravity: Int) = addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(high), gravity).apply {
            setMargins(context.dp(GAP), context.dp(top), context.dp(GAP), if (gravity == Gravity.BOTTOM) context.dp(GAP) else 0)
        })
        bar(searchBar, SEARCH, BAR + 2 * GAP, Gravity.TOP)
        bar(head, BAR, GAP, Gravity.TOP)
        bar(foot, BAR, 0, Gravity.BOTTOM)
        addView(pill, LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(PILL), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = context.dp(2 * GAP) })
        pane.view = { how -> show(how) }
        show(null)
    }

    /** Whether this pane is the only one on the screen. Then its list of places is a page of its own. */
    var alone = false
        set(value) {
            if (field == value) return
            field = value
            if (!pane.location.isHome) return
            headShown = null
            bars(Move.IN)
            front.fill(back = true)
        }
    private val homely get() = alone && pane.location.isHome

    /** The pages of places that are no list. Each is made when someone opens it. */
    private val overviews = HashMap<Paged, Overview>()
    private val paged get() = (pane.location.backend as? Paged)?.takeIf { pane.location.path == "/" }

    private fun overview(place: Paged): Overview = overviews.getOrPut(place) {
        place.page(context, pane, host).apply {
            visibility = View.INVISIBLE
            setPadding(0, context.dp(BAR + 2 * GAP), 0, context.dp(2 * GAP))
            stage.addView(this, stage.indexOfChild(note))
        }
    }

    /** On the home page: every file of the phone, ready for the first letter. */
    private fun searchAll() {
        host.activate(pane)
        if (!app.places.allowed) return app.places.askAccess(host.screen)
        host.library(pane, Library.Group.ALL)
        search.requestFocus()
        later(120) { if (search.isFocused) host.screen.showKeyboard(search) }
    }

    private fun pill() = pill.apply {
        setPadding(context.dp(6), 0, context.dp(6), 0)
        visibility = View.GONE
        addView(iconButton(context, R.drawable.ic_folder_open, "Browse the phone") { host.browse(pane) }, box(context.dp(56), context.dp(44)))
        addView(iconButton(context, R.drawable.ic_qr, "Scan the code of a PC") { host.connections.scan(pane) }, box(context.dp(56), context.dp(44)))
    }

    private fun head() = head.apply {
        setPadding(0, 0, 0, 0)
        addView(FrameLayout(context).apply {
            addView(tools, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            addView(seek, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }, box(height = LayoutParams.MATCH_PARENT))
        seek()
        tools()
    }

    private fun seek() = seek.apply {
        setPadding(context.dp(4), 0, context.dp(4), 0)
        visibility = View.INVISIBLE
        addView(iconButton(context, R.drawable.ic_menu, "Menu") {
            host.activate(pane)
            host.menu.open()
        })
        addView(TextView(context).apply {
            text = "Search your files"
            textSize = 16f
            setTextColor(context.color(R.color.quiet))
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(8), 0, 0, 0)
            background = context.touchable(corner = 20)
            setOnClickListener { searchAll() }
        }, box(0, context.dp(44), 1f))
        addView(iconButton(context, R.drawable.ic_search, "Search") { searchAll() })
    }

    private fun tools() = tools.apply {
        setPadding(context.dp(4), 0, context.dp(4), 0)
        place.apply {
            text = pane.label
            textSize = 13f
            setTextColor(context.color(R.color.accent))
            gravity = Gravity.CENTER_VERTICAL
            compoundDrawablePadding = context.dp(4)
            background = context.touchable(R.color.pressed, 20)
            setPadding(context.dp(10), 0, context.dp(8), 0)
            contentDescription = "Places for pane ${pane.label}"
            setOnClickListener { host.placesMenu(pane) }
            Motion.press(this, 0.94f)
        }
        addView(place, box(LayoutParams.WRAP_CONTENT, context.dp(40)))
        crumbs.gravity = Gravity.CENTER_VERTICAL
        crumbScroll.isHorizontalScrollBarEnabled = false
        crumbScroll.isHorizontalFadingEdgeEnabled = true
        crumbScroll.setFadingEdgeLength(context.dp(14))
        crumbScroll.addView(crumbs)
        // The open folder stays in sight when the bar gets another width.
        crumbScroll.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) crumbScroll.post(::lastCrumb)
        }
        addView(crumbScroll, box(0, context.dp(44), 1f).apply { setMargins(context.dp(4), 0, 0, 0) })
        for (button in listOf(select, back, up, more)) addView(button, box(context.dp(40), context.dp(44)))
    }

    private fun searchBar() = searchBar.apply {
        setPadding(context.dp(12), 0, context.dp(10), 0)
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
        addView(search, box(0, context.dp(SEARCH), 1f))
        subfolders.apply {
            text = "Subfolders"
            textSize = 14f
            setTextColor(context.color(R.color.accent))
            setOnCheckedChangeListener { _, on -> if (!typing) pane.find(search.text.toString(), on) }
        }
        addView(subfolders, box(LayoutParams.WRAP_CONTENT, context.dp(SEARCH)))
    }

    private fun foot() = foot.apply {
        setPadding(context.dp(4), 0, context.dp(4), 0)
        addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            isHorizontalFadingEdgeEnabled = true
            setFadingEdgeLength(context.dp(14))
            // On a phone of 360 dp all three words and Paste have room side by side.
            for (button in listOf(copy, cut, send, paste, restore, empty)) button.setPadding(context.dp(8), 0, context.dp(8), 0)
            addView(row(context) { for (button in listOf(restore, copy, cut, send, delete)) addView(button) })
        }, box(0, context.dp(44), 1f))
        for (button in listOf(paste, empty)) addView(button, box(LayoutParams.WRAP_CONTENT, context.dp(44)))
    }

    // MARK: Showing the pane

    /** Remembers where the list stands, for the way back or a new look of the screen. */
    fun keep() {
        val at = front.at ?: return
        val first = front.list.getChildAt(0) ?: return
        pane.spots[at] = Spot(front.list.firstVisiblePosition, first.top - front.list.paddingTop)
    }

    private fun show(how: Move?) {
        if (how != null) {
            keep()
            turning?.finish()
            coming = how
            host.moved()
        }
        bars(how)
        if (pane.arrived) {
            val way = coming
            coming = null
            when {
                front.at == null -> front.fill(back = true)
                way != null || front.at != pane.location -> turn(way ?: Move.IN)
                else -> front.update()
            }
        }
        busy()
        note()
    }

    /** The new folder comes in over the old one, from the side where it lies. */
    private fun turn(way: Move) {
        val old = front
        val new = pages.first { it !== old }
        picking?.finish()
        val leaves = old.face
        new.fill(back = way == Move.OUT)
        front = new
        val comes = new.face
        // Pictures of one home page can't stand for two.
        if (comes === leaves) return old.clear()
        comes.visibility = View.VISIBLE
        comes.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        // The old list can't be tapped or read any more, however long it still shows.
        leaves.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        val side = (if (way == Move.IN) 1f else -1f) * if (layoutDirection == View.LAYOUT_DIRECTION_RTL) -1f else 1f
        val seen = leaves.alpha
        leaves.animate().cancel()
        turning = Motion.run(Motion.travel, end = {
            turning = null
            leaves.visibility = View.INVISIBLE
            leaves.alpha = 1f
            leaves.translationX = 0f
            old.clear()
        }) { part ->
            comes.translationX = side * width * 0.24f * (1 - part)
            comes.alpha = (part * 1.5f).coerceIn(0f, 1f)
            leaves.translationX = -side * width * 0.10f * part
            leaves.alpha = seen * (1 - part * 2f).coerceIn(0f, 1f)
        }
    }

    /** The bars of the pane. Only what changed is touched, because each touch costs a layout. */
    private fun bars(how: Move?) {
        val at = pane.location
        val listed = !at.isHome && paged == null
        if (headShown != at) {
            headShown = at
            val placeIcon = when {
                at.isHome -> R.drawable.ic_panes
                at.backend is Bin -> R.drawable.ic_delete
                at.backend is Tidy -> R.drawable.ic_clean
                at.backend is StoragePlace -> R.drawable.ic_storage
                at.backend is PhotosBackend -> R.drawable.ic_photos
                at.backend is Library -> R.drawable.ic_layers
                at.backend is com.newexplorer.core.ArchiveBackend -> R.drawable.ic_archive
                at.backend is com.newexplorer.core.LocalBackend -> R.drawable.ic_phone
                at.backend is com.newexplorer.core.CompanionBackend -> R.drawable.ic_pc
                else -> R.drawable.ic_server
            }
            place.setCompoundDrawables(context.icon(placeIcon, size = 20), null, context.icon(R.drawable.ic_down, size = 14), null)
            address(how)
            appear(searchBar, listed, how != null)
            appear(foot, listed, how != null)
            appear(pill, homely, how != null)
            face(homely, how != null)
            // On the way home the search is still in sight for a moment, so it stays as it is.
            if (listed) subfolders.visibility = if (at.backend is Found) View.GONE else View.VISIBLE
        }
        back.on(pane.canGoBack)
        up.on(pane.canGoUp)
        select.on(listed)
        val says = if (pane.selecting) "Done selecting" else "Select"
        if (select.contentDescription != says) {
            select.setImageDrawable(context.icon(if (pane.selecting) R.drawable.ic_checked else R.drawable.ic_select))
            select.contentDescription = says
        }
        typing = true
        if (search.text.toString() != pane.search) search.setText(pane.search)
        if (subfolders.isChecked != pane.subfolders) subfolders.isChecked = pane.subfolders
        typing = false

        val some = pane.selected.isNotEmpty()
        val writable = at.backend?.writable == true
        copy.on(some)
        cut.on(some && writable)
        send.on(some)
        // In the trash things only go back or go for good.
        val trash = at.backend is Bin
        for (button in listOf(copy, cut, send)) button.visibility = if (trash) View.GONE else View.VISIBLE
        for (button in listOf(restore, empty)) button.visibility = if (trash) View.VISIBLE else View.GONE
        restore.on(some)
        empty.on(pane.rows.isNotEmpty())
        pop(delete, some && (writable || trash || at.backend is Tidy))
        val shelf = app.shelf
        paste.on(shelf != null && writable)
        // With nothing to paste its room goes to Delete.
        paste.visibility = if (trash || some && shelf == null) View.GONE else View.VISIBLE
        val words = if (shelf == null) "Paste here" else "Paste ${shelf.items.size}"
        if (paste.text.toString() != words) {
            paste.text = words
            paste.contentDescription = if (shelf == null) "Paste here" else "Paste ${count(shelf.items.size, "item")} here"
        }
    }

    /** Turns the head over to its other side. */
    private fun face(home: Boolean, move: Boolean) {
        for ((side, on) in listOf(seek to home, tools to !home)) {
            side.animate().cancel()
            if (!move || !Motion.on) {
                side.alpha = 1f
                side.visibility = if (on) View.VISIBLE else View.INVISIBLE
                continue
            }
            if (on && side.visibility != View.VISIBLE) side.alpha = 0f
            side.visibility = View.VISIBLE
            side.animate().alpha(if (on) 1f else 0f).setDuration(200).withEndAction { if (!on) side.visibility = View.INVISIBLE }
        }
    }

    /** A bar that a place doesn't need slides out over the nearest edge. */
    private fun appear(bar: View, show: Boolean, move: Boolean) {
        bar.animate().cancel()
        val away = (if (bar === foot || bar === pill) 1 else -1) * context.dp(BAR).toFloat()
        if (!move || !Motion.on || (bar.visibility == View.VISIBLE) == show) {
            bar.visibility = if (show) View.VISIBLE else View.GONE
            bar.alpha = 1f
            bar.translationY = 0f
            return
        }
        if (show) {
            bar.visibility = View.VISIBLE
            bar.alpha = 0f
            bar.translationY = away / 2
        }
        bar.animate().alpha(if (show) 1f else 0f).translationY(if (show) 0f else away).setDuration(Motion.travel.millis).setInterpolator(Motion.travel)
            .withEndAction { if (!show) bar.visibility = View.GONE }
    }

    /** A button that is only there when it can be used. */
    private fun pop(button: View, show: Boolean) {
        if ((button.visibility == View.VISIBLE) == show) return
        button.visibility = if (show) View.VISIBLE else View.GONE
        if (!show || !Motion.on) return
        button.scaleX = 0.4f
        button.scaleY = 0.4f
        button.animate().scaleX(1f).scaleY(1f).setDuration(Motion.lively.millis).interpolator = Motion.lively
    }

    private fun address(how: Move?) {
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
        crumbScroll.post(::lastCrumb)
        if (how == null || !Motion.on) return
        crumbs.animate().cancel()
        crumbs.alpha = 0f
        crumbs.translationX = (if (how == Move.IN) 1 else -1) * context.dp(24).toFloat()
        crumbs.animate().alpha(1f).translationX(0f).setDuration(Motion.travel.millis).interpolator = Motion.travel
    }

    /** The end of the address is what counts, but a long name is read from its start. */
    private fun lastCrumb() {
        val last = crumbs.getChildAt(crumbs.childCount - 1) ?: return
        crumbScroll.scrollTo(minOf(last.left, maxOf(0, crumbs.width - crumbScroll.width)), 0)
    }

    /** A folder that is here at once shows no wheel. One that takes longer dims the old list and shows it. */
    private fun busy() {
        val waiting = pane.loading != null && (!pane.arrived || pane.rows.isEmpty())
        val turn = ++waits
        if (!waiting) {
            busy.visibility = View.GONE
            return
        }
        if (busy.visibility == View.VISIBLE) return
        later(180) {
            if (turn != waits) return@later
            busy.visibility = View.VISIBLE
            busy.alpha = 0f
            busy.animate().alpha(1f).duration = 150
            if (!pane.arrived && front.at != null) front.face.animate().alpha(0.25f).duration = 150
        }
    }

    private fun note() {
        val words = when {
            pane.location.isHome || !pane.arrived || paged != null && pane.problem == null -> null
            pane.problem != null -> pane.problem
            pane.loading != null || pane.rows.isNotEmpty() -> null
            pane.search.isNotBlank() -> "Nothing found for “${pane.search}”."
            else -> (pane.location.backend as? Found)?.nothing(pane.location.path) ?: "This folder is empty."
        }
        if (words == null) {
            note.visibility = View.GONE
            return
        }
        val new = note.visibility != View.VISIBLE
        note.visibility = View.VISIBLE
        note.removeAllViews()
        noteWords.text = words
        noteWords.gravity = Gravity.CENTER
        note.addView(noteWords)
        if (pane.problem != null) note.addView(wordButton(context, R.drawable.ic_refresh, "Try again") { pane.load() }, box(LayoutParams.WRAP_CONTENT))
        if (!new || !Motion.on) return
        note.alpha = 0f
        note.animate().alpha(1f).duration = 220
    }

    // MARK: The lists

    private fun tapped(page: Page, index: Int) {
        host.activate(pane)
        // While the next folder is on its way, the old rows don't stand for anything.
        if (page !== front || page.at != pane.location) return
        if (pane.location.isHome) return page.home[index].tap()
        val entry = page.items.getOrNull(index) ?: return
        when {
            pane.selecting -> pane.toggle(entry)
            entry.isFolder && pane.location.backend is Bin -> host.itemMenu(pane, entry)
            entry.isFolder -> pane.open(Location(pane.location.backend, entry.path))
            else -> host.openFile(pane, entry)
        }
    }

    private fun held(page: Page, index: Int): Boolean {
        host.activate(pane)
        if (page !== front || page.at != pane.location) return false
        if (pane.location.isHome) {
            val hold = page.home[index].hold ?: return false
            hold()
            return true
        }
        val entry = page.items.getOrNull(index) ?: return false
        if (pane.selecting) pane.toggle(entry) else host.itemMenu(pane, entry)
        return true
    }

    /** The search goes away under the head with the first rows, and comes back with them. */
    private fun follow(page: Page) {
        if (page !== front || searchBar.visibility != View.VISIBLE || pane.location.isHome) return
        val list = page.list
        val away = when {
            search.isFocused || list.childCount == 0 -> 0
            list.firstVisiblePosition > 0 -> Int.MAX_VALUE
            else -> list.paddingTop - list.getChildAt(0).top
        }.coerceIn(0, context.dp(SEARCH + GAP))
        val part = away / context.dp(SEARCH + GAP).toFloat()
        if (searchBar.translationY == -away.toFloat() && turning == null) return
        searchBar.animate().cancel()
        searchBar.translationY = -away.toFloat()
        searchBar.alpha = (1 - part * 1.3f).coerceIn(0f, 1f)
    }

    private fun pickTo(on: Boolean) {
        val goal = if (on) 1f else 0f
        if (pick == goal && picking == null) return
        picking?.stop()
        picking = Motion.run(Motion.quick, pick, goal, end = { picking = null }) { part ->
            pick = part.coerceIn(0f, 1f)
            front.each { it.picking = pick }
        }
    }

    /** One list with what it shows now. It keeps that until it is filled again, whatever the pane does. */
    private inner class Page : BaseAdapter(), AbsListView.OnScrollListener {
        var at: Location? = null
        var items: List<Entry> = emptyList()
        var home: List<Choice> = emptyList()

        /** What shows this page: its list, the home page, or the page of a place that is no list. */
        val face: View get() = board ?: list
        private var board: View? = null
        private var dates = Dates(context)
        private var moving = false

        val list = PaneList(context).apply {
            divider = null
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            scrollBarSize = context.dp(3)
            selector = InsetDrawable(context.touchable(corner = 14), context.dp(6), context.dp(1), context.dp(6), context.dp(1))
            setOnItemClickListener { _, _, index, _ -> tapped(this@Page, index) }
            setOnItemLongClickListener { _, _, index, _ -> held(this@Page, index) }
            adapter = this@Page
            visibility = View.INVISIBLE
            setOnScrollListener(this@Page)
        }

        fun each(body: (RowView) -> Unit) {
            for (i in 0 until list.childCount) (list.getChildAt(i) as? RowView)?.let(body)
        }

        /** Takes what the pane has now. [back] puts the list where it stood when it was left. */
        fun fill(back: Boolean) {
            at = pane.location
            items = pane.rows
            val was = board
            val over = paged?.let(::overview)
            board = if (homely) homePage else over
            if (was != null && was !== board && front === this) was.visibility = View.INVISIBLE
            board?.let { page ->
                home = emptyList()
                list.visibility = View.INVISIBLE
                if (over == null) homePage.fill() else {
                    over.fill()
                    if (!back) over.scrollTo(0, 0)
                }
                page.visibility = View.VISIBLE
                stage.low = 34
                notifyDataSetChanged()
                return
            }
            home = if (pane.location.isHome) host.home(pane) else emptyList()
            dates = Dates(context)
            pick = if (pane.selecting) 1f else 0f
            val side = context.dp(GAP)
            list.setPadding(0, context.dp(BAR + 2 * GAP + if (pane.location.isHome) 0 else SEARCH + GAP), 0, if (pane.location.isHome) 2 * side else context.dp(BAR + 2 * GAP))
            stage.low = if (pane.location.isHome) 12 else 34
            list.visibility = View.VISIBLE
            notifyDataSetChanged()
            val spot = if (back) pane.spots[pane.location] else null
            // The list learns of its new padding only with the next layout, and until then counts from the old one.
            val shift = list.paddingTop - list.listPaddingTop
            if (spot != null && spot.row < count) list.setSelectionFromTop(spot.row, spot.offset + shift) else list.setSelectionFromTop(0, shift)
        }

        fun clear() {
            at = null
            items = emptyList()
            home = emptyList()
            notifyDataSetChanged()
        }

        /** The same folder with other rows, or the same rows with other ticks. */
        fun update() {
            if (board != null) return (board as? Overview)?.fill() ?: homePage.fill()
            if (pane.location.isHome) {
                home = host.home(pane)
                notifyDataSetChanged()
                return
            }
            if (items !== pane.rows) change()
            each { row -> row.tick(row.item in pane.selected, move = true) }
            pickTo(pane.selecting)
        }

        /** Rows that stay glide to their new places, and new ones fade in. */
        private fun change() {
            val before = HashMap<String, Int>()
            if (Motion.on && !moving && list.isShown) each { before[it.item] = it.top + it.translationY.toInt() }
            items = pane.rows
            notifyDataSetChanged()
            if (before.isEmpty()) return
            list.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    list.viewTreeObserver.removeOnPreDrawListener(this)
                    each { row ->
                        val old = before[row.item]
                        if (old == row.top) return@each
                        if (old == null) row.alpha = 0f else row.translationY = (old - row.top).toFloat()
                        row.animate().alpha(1f).translationY(0f).setDuration(Motion.quick.millis).interpolator = Motion.quick
                    }
                    return true
                }
            })
        }

        override fun onScrollStateChanged(view: AbsListView, state: Int) {
            moving = state != AbsListView.OnScrollListener.SCROLL_STATE_IDLE
        }

        override fun onScroll(view: AbsListView, first: Int, shown: Int, all: Int) = follow(this)

        override fun getCount() = if (at?.isHome == true) home.size else items.size
        override fun getItem(index: Int): Any = if (at?.isHome == true) home[index] else items[index]
        override fun getItemId(index: Int) = index.toLong()

        override fun getView(index: Int, old: View?, parent: ViewGroup): View {
            val row = old as? RowView ?: RowView(context)
            row.rest()
            if (at?.isHome == true) {
                val item = home[index]
                row.picking = 0f
                row.tick(on = false, move = false)
                row.fill(item.title, item.title, item.detail, Icons.get(context, item.icon, R.color.accent, 26), arrow = false) {
                    listOfNotNull(item.title, item.detail).joinToString(", ")
                }
                return row
            }
            val entry = items[index]
            val folder = when (val place = at?.backend) {
                is Library, is Tidy -> (place as Found).file(entry.path)?.parentFile?.name
                else -> Paths.parent(entry.path).takeIf { it != at?.path }?.removePrefix(at?.path.orEmpty())?.trim('/')?.takeIf { it.isNotEmpty() }
            }
            val detail = (at?.backend as? Bin)?.detail(entry, dates) ?: RowView.detail(entry, dates, folder)
            row.picking = pick
            row.tick(entry.path in pane.selected, move = false)
            row.fill(entry.path, entry.name, detail, Icons.get(context, kindIcon(entry), if (entry.isFolder) R.color.folder else R.color.quiet, 26), entry.isFolder) {
                buildString {
                    append(entry.name)
                    append(if (entry.isFolder) ", folder" else ", $detail")
                    if (pane.selecting) append(if (entry.path in pane.selected) ", selected" else ", not selected")
                }
            }
            at?.backend?.let { app.thumbnails.show(row, Source(it, entry)) }
            return row
        }
    }

    private companion object {
        const val GAP = 6
        const val BAR = 48
        const val SEARCH = 44
        const val PILL = 52
    }
}

/** A list whose rows never lie on each other, so fading it needs no picture of its own. */
class PaneList(context: Context) : ListView(context) {
    override fun hasOverlappingRendering() = false

    /** A list that is on its way out takes no touch. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent) =
        importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS && super.onTouchEvent(event)
}
