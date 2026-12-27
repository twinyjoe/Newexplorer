package com.newexplorer.android

import com.newexplorer.core.Backend
import com.newexplorer.core.Entry
import com.newexplorer.core.Paths
import com.newexplorer.core.Sort
import com.newexplorer.core.Sorting
import com.newexplorer.core.Source
import com.newexplorer.core.Tools

/** Where a pane is. Without a backend it shows the list of places. */
data class Location(val backend: Backend?, val path: String = "/") {
    val isHome get() = backend == null

    fun title(path: String = this.path): String = when {
        backend == null -> "NewExplorer"
        path == "/" -> backend.title
        backend is PhotosBackend -> backend.folderName(path)
        else -> Paths.name(path)
    }

    /** The parts of the address with the path that each one opens. */
    fun crumbs(): List<Pair<String, String>> {
        if (backend == null) return emptyList()
        val parts = Paths.parts(path)
        return listOf(title("/") to "/") + parts.indices.map { index ->
            val at = "/" + parts.take(index + 1).joinToString("/")
            title(at) to at
        }
    }
}

/** Which way a pane went: into something, or back out of it. */
enum class Move { IN, OUT }

/** Where a list stands: its first row, and how far that one is from the top. */
class Spot(val row: Int, val offset: Int)

/** One half of the screen: its folder, what it shows, and what is ticked. The view only draws this. */
class Pane(val label: String) {
    var location = Location(null)
        private set
    private val back = ArrayList<Location>()
    private var all: List<Entry> = emptyList()

    var rows: List<Entry> = emptyList()
        private set
    val selected = LinkedHashSet<String>()
    var selecting = false
        private set
    var search = ""
        private set
    var subfolders = false
        private set
    var sorting = Sorting()
        private set
    var showHidden = false
        private set

    /** The problem in place of the list. */
    var problem: String? = null
        private set
    var loading: Job? = null
        private set
    /** False from the tap on a folder until its files are here or can't be read. Until then [rows] are none. */
    var arrived = true
        private set

    /** Draws this pane. It is told which way the pane went, or null when it is still at the same place. */
    var view: ((Move?) -> Unit)? = null

    /** Where the lists stood that were left, so the way back leads to the same row. */
    val spots = object : LinkedHashMap<Location, Spot>() {
        override fun removeEldestEntry(eldest: Map.Entry<Location, Spot>) = size > 200
    }

    val canGoBack get() = back.isNotEmpty() || !location.isHome
    val canGoUp get() = location.backend != null

    fun open(next: Location, remember: Boolean = true) {
        val how = if (!remember || leadsTo(next)) Move.OUT else Move.IN
        if (remember && next != location) {
            back += location
            if (back.size > 100) back.removeAt(0)
        }
        val left = location.backend
        location = next
        // An archive holds its file open, so it is let go once no way leads back to it.
        if (left is com.newexplorer.core.ArchiveBackend && left !== next.backend && back.none { it.backend === left }) left.close()
        all = emptyList()
        search = ""
        clear()
        load(how)
    }

    /** Whether [next] lies on the way back to the places. */
    private fun leadsTo(next: Location) = next.isHome || next.backend === location.backend && next.path != location.path &&
        (next.path == "/" || location.path.startsWith(next.path + "/"))

    fun goBack(): Boolean {
        if (selecting) {
            clear()
            tell()
            return true
        }
        if (search.isNotEmpty()) {
            find("", subfolders)
            return true
        }
        val last = back.removeLastOrNull() ?: if (location.isHome) return false else Location(null)
        open(last, remember = false)
        return true
    }

    fun goUp() {
        val now = location
        open(if (now.path == "/") Location(null) else Location(now.backend, Paths.parent(now.path)))
    }

    /** Reads the folder again. What is ticked and where the list stands stay as they are. */
    fun load(how: Move? = null) {
        loading?.cancel()
        loading = null
        problem = null
        ordering?.cancel()
        val (backend, path) = location
        if (how != null) rows = emptyList()
        arrived = how == null && arrived || backend == null
        if (backend == null) {
            rows = emptyList()
            tell(how)
            return
        }
        val order = order()
        loading = Job.start({ backend.shown(path).let { it to order.of(it) } }, { failed ->
            loading = null
            arrived = true
            all = emptyList()
            rows = emptyList()
            problem = words(failed)
            tell()
        }) { (found, shown) ->
            loading = null
            arrived = true
            all = found
            selected.retainAll(found.map { it.path }.toSet())
            if (selected.isEmpty()) selecting = false
            when {
                search.isNotEmpty() && subfolders -> find(search, true)
                order == order() -> put(shown)
                // Something was typed or chosen meanwhile.
                else -> arrange()
            }
        }
        tell(how)
    }

    /** What is shown of a folder, and in which order. Working it out takes a while for thousands of files. */
    private data class Order(val words: String, val hidden: Boolean, val sorting: Sorting, val own: Boolean) {
        fun of(all: List<Entry>): List<Entry> {
            val shown = all.filter { (hidden || !it.name.startsWith(".")) && (words.isEmpty() || words in it.name.lowercase()) }
            return if (own) shown else Sort.apply(shown, sorting)
        }
    }

    // Photos keeps its own order: the newest first, and its folders as they come.
    private fun order() = Order(search.trim().lowercase(), showHidden, sorting, location.backend is PhotosBackend && sorting == Sorting())
    private var ordering: Job? = null

    private fun arrange() {
        ordering?.cancel()
        val order = order()
        val now = all
        if (now.size < 400) return put(order.of(now))
        ordering = Job.start({ order.of(now) }) { put(it) }
    }

    /** The same rows again are no news, so the list doesn't work for them. */
    private fun put(shown: List<Entry>) {
        if (shown != rows) rows = shown
        tell()
    }

    fun sort(next: Sorting) {
        sorting = next
        arrange()
    }

    fun hidden(show: Boolean) {
        if (showHidden == show) return
        showHidden = show
        arrange()
    }

    fun find(words: String, everywhere: Boolean) {
        val (backend, path) = location
        search = words
        subfolders = everywhere
        if (!everywhere || words.isBlank() || backend == null) {
            loading?.cancel()
            loading = null
            return arrange()
        }
        loading?.cancel()
        rows = emptyList()
        val found = java.util.Collections.synchronizedList(ArrayList<Entry>())
        var told = 0L
        lateinit var job: Job
        job = Job.start({ meter ->
            Tools.search(backend, path, words, meter) { entry ->
                if (!showHidden && Paths.parts(entry.path).any { it.startsWith(".") }) return@search
                found += entry
                val now = System.currentTimeMillis()
                if (now - told > 300) {
                    told = now
                    val sofar = synchronized(found) { found.toList() }
                    main {
                        if (!job.over) {
                            rows = Sort.apply(sofar, sorting)
                            tell()
                        }
                    }
                }
            }
        }, { failed ->
            loading = null
            problem = words(failed)
            tell()
        }) {
            loading = null
            rows = Sort.apply(found.toList(), sorting)
            tell()
        }
        loading = job
        tell()
    }

    fun toggle(entry: Entry) {
        selecting = true
        if (!selected.remove(entry.path)) selected += entry.path
        tell()
    }

    fun selectMode(on: Boolean) {
        selecting = on
        if (!on) selected.clear()
        tell()
    }

    fun selectAll() {
        selecting = true
        if (selected.size == rows.size) selected.clear() else selected += rows.map { it.path }
        tell()
    }

    private fun clear() {
        selecting = false
        selected.clear()
    }

    /** What an action works on: the ticked items, in the order they are shown. */
    fun chosen(): List<Source> = location.backend?.let { backend -> rows.filter { it.path in selected }.map { Source(backend, it) } }.orEmpty()

    private fun tell(how: Move? = null) {
        view?.invoke(how)
    }
}
