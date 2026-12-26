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
    var view: ((moved: Boolean) -> Unit)? = null

    val canGoBack get() = back.isNotEmpty() || !location.isHome
    val canGoUp get() = location.backend != null

    fun open(next: Location, remember: Boolean = true) {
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
        load(moved = true)
    }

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
    fun load(moved: Boolean = false) {
        loading?.cancel()
        loading = null
        problem = null
        val (backend, path) = location
        if (backend == null) {
            rows = emptyList()
            tell(moved)
            return
        }
        loading = Job.start({ backend.shown(path) }, { failed ->
            loading = null
            all = emptyList()
            problem = words(failed)
            arrange()
        }) { found ->
            loading = null
            all = found
            selected.retainAll(found.map { it.path }.toSet())
            if (selected.isEmpty()) selecting = false
            if (search.isNotEmpty() && subfolders) find(search, true) else arrange()
        }
        tell(moved)
    }

    private fun arrange() {
        val words = search.trim().lowercase()
        // Photos keeps its own order: the newest first, and its folders as they come.
        val own = location.backend is PhotosBackend && sorting == Sorting()
        val shown = all.filter { (showHidden || !it.name.startsWith(".")) && (words.isEmpty() || words in it.name.lowercase()) }
        rows = if (own) shown else Sort.apply(shown, sorting)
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

    private fun tell(moved: Boolean = false) {
        view?.invoke(moved)
    }
}
