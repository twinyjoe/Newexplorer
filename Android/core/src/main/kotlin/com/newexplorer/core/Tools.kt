package com.newexplorer.core

import java.util.Locale

enum class SortKey { NAME, DATE, SIZE, KIND }

data class Sorting(val key: SortKey = SortKey.NAME, val descending: Boolean = false)

object Sort {
    /** Folders first. Numbers in names count as numbers, so "2" comes before "10". */
    fun apply(items: List<Entry>, by: Sorting): List<Entry> {
        val key: Comparator<Entry> = when (by.key) {
            SortKey.NAME -> Comparator { a, b -> names(a.name, b.name) }
            SortKey.DATE -> compareBy { it.modified ?: Long.MIN_VALUE }
            SortKey.SIZE -> compareBy { it.size ?: -1 }
            SortKey.KIND -> compareBy { Names.extension(it.name) }
        }
        return items.sortedWith(
            compareByDescending<Entry> { it.isFolder }
                .then(if (by.descending) key.reversed() else key)
                .then { a, b -> names(a.name, b.name) },
        )
    }

    fun names(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            if (a[i] in '0'..'9' && b[j] in '0'..'9') {
                var iEnd = i
                while (iEnd < a.length && a[iEnd] in '0'..'9') iEnd++
                var jEnd = j
                while (jEnd < b.length && b[jEnd] in '0'..'9') jEnd++
                val x = a.substring(i, iEnd).trimStart('0')
                val y = b.substring(j, jEnd).trimStart('0')
                if (x.length != y.length) return x.length - y.length
                x.compareTo(y).let { if (it != 0) return it }
                i = iEnd
                j = jEnd
            } else {
                val order = a[i].lowercaseChar().compareTo(b[j].lowercaseChar())
                if (order != 0) return order
                i++
                j++
            }
        }
        val rest = (a.length - i) - (b.length - j)
        return if (rest != 0) rest else a.compareTo(b)
    }
}

data class Measured(val bytes: Long, val files: Int, val folders: Int)

object Tools {
    /** Visits everything below [path] that is [wanted], folders before what they hold. A folder that can't be opened is passed to [skipped]. */
    fun walk(backend: Backend, path: String, meter: Meter, skipped: (String) -> Unit = {}, wanted: (Entry) -> Boolean = { true }, visit: (Entry) -> Unit) {
        val waiting = ArrayDeque(listOf(path to 0))
        while (waiting.isNotEmpty()) {
            meter.check()
            val (folder, depth) = waiting.removeFirst()
            val items = try {
                backend.shown(folder)
            } catch (e: ExplorerError) {
                if (folder == path) throw e
                skipped(folder)
                continue
            }
            for (item in items) {
                if (!wanted(item)) continue
                visit(item)
                if (item.isFolder && depth < 128) waiting.addLast(item.path to depth + 1)
            }
        }
    }

    /** Items below [path] whose name holds [words], given to [found] as they turn up. */
    fun search(backend: Backend, path: String, words: String, meter: Meter, limit: Int = 2000, found: (Entry) -> Unit) {
        val wanted = words.trim().lowercase()
        if (wanted.isEmpty()) return
        if (backend is CompanionBackend) {
            backend.search(path, wanted).forEach(found)
            return
        }
        var count = 0
        class Enough : RuntimeException()
        try {
            walk(backend, path, meter) {
                if (wanted in it.name.lowercase()) {
                    found(it)
                    if (++count >= limit) throw Enough()
                }
            }
        } catch (_: Enough) {
            // The person sees that the list is full.
        }
    }

    fun measure(backend: Backend, items: List<Entry>, meter: Meter): Measured {
        var bytes = 0L
        var files = 0
        var folders = 0
        fun count(entry: Entry) {
            if (entry.isFolder) folders++ else files++
            bytes += entry.size ?: 0
        }
        for (item in items) {
            count(item)
            if (item.isFolder) walk(backend, item.path, meter, visit = ::count)
        }
        return Measured(bytes, files, folders)
    }

    // MARK: Duplicates

    /** Files with the same content. [revisions] are the versions that were compared, to check again before a deletion. */
    data class Duplicates(val files: List<Entry>, val sha256: String, val revisions: Map<String, String?>) {
        val reclaimable: Long get() = (files.size - 1) * (files.first().size ?: 0)
    }

    class DuplicateReport(val groups: List<Duplicates>, val skipped: Int)

    fun duplicates(backend: Backend, path: String, meter: Meter, wanted: (Entry) -> Boolean = { true }): DuplicateReport {
        val bySize = HashMap<Long, MutableList<Entry>>()
        var skipped = 0
        walk(backend, path, meter, { skipped++ }, wanted) { item ->
            val size = item.size
            if (!item.isFolder && size != null && size > 0) bySize.getOrPut(size) { ArrayList() } += item
        }
        val groups = ArrayList<Duplicates>()
        for ((size, same) in bySize.entries.sortedByDescending { it.key }) {
            if (same.size < 2) continue
            val revisions = HashMap<String, String?>()
            fun hashed(files: List<Entry>, bytes: Long): Collection<Pair<String, List<Entry>>> {
                val by = LinkedHashMap<String, MutableList<Entry>>()
                for (file in files) {
                    meter.check()
                    try {
                        if (file.path !in revisions) revisions[file.path] = backend.revision(file.path)
                        val hash = backend.open(file.path).use { Bytes.sha256(Limited(it, bytes), meter) }
                        by.getOrPut(hash) { ArrayList() } += file
                    } catch (e: ExplorerError) {
                        skipped++
                    } catch (e: java.io.IOException) {
                        skipped++
                    }
                }
                return by.entries.filter { it.value.size > 1 }.map { it.key to it.value }
            }
            // The first bytes tell most files apart without reading them whole.
            val alike = if (size > HEAD) hashed(same, HEAD).map { it.second } else listOf(same)
            for (files in alike) for ((hash, twins) in hashed(files, Long.MAX_VALUE)) {
                val sorted = twins.sortedWith(compareBy<Entry> { it.modified ?: Long.MAX_VALUE }.thenBy { it.path })
                groups += Duplicates(sorted, hash, twins.associate { it.path to revisions[it.path] })
            }
        }
        return DuplicateReport(groups.sortedByDescending { it.reclaimable }, skipped)
    }

    /**
     * Deletes [chosen] from one group, in the way of [remove]. At least one copy always stays, and a file that changed since the search is kept,
     * also when it is the one that stays: then nothing is deleted.
     */
    fun deleteDuplicates(backend: Backend, group: Duplicates, chosen: Set<String>, meter: Meter, remove: (String) -> Unit = { backend.delete(it) }): List<String> {
        val stay = group.files.filter { it.path !in chosen }
        fun unchanged(path: String) = group.revisions[path].let { it != null && backend.revision(path) == it }
        if (stay.none { unchanged(it.path) }) throw ExplorerError("The copy to keep changed since the search. Nothing was deleted.")
        val deleted = ArrayList<String>()
        for (file in group.files.filter { it.path in chosen }) {
            meter.check()
            if (!unchanged(file.path)) continue
            remove(file.path)
            deleted += file.path
        }
        return deleted
    }

    private const val HEAD = 64L * 1024

    private class Limited(input: java.io.InputStream, private var left: Long) : java.io.FilterInputStream(input) {
        override fun read(): Int = if (left <= 0) -1 else super.read().also { if (it >= 0) left-- }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            return super.read(b, off, minOf(len.toLong(), left).toInt()).also { if (it > 0) left -= it }
        }
    }

    // MARK: Compare

    enum class Difference { ONLY_LEFT, ONLY_RIGHT, DIFFERENT, SAME }

    data class Compared(val path: String, val difference: Difference, val left: Entry?, val right: Entry?)

    /** Compares two folders by name, size and, with [contents], by what the files hold. */
    fun compare(left: Backend, leftPath: String, right: Backend, rightPath: String, contents: Boolean, meter: Meter): List<Compared> {
        fun files(backend: Backend, top: String): Map<String, Entry> {
            val out = HashMap<String, Entry>()
            walk(backend, top, meter, { throw ExplorerError("“${Paths.name(it)}” couldn’t be opened, so the folders can’t be compared.") }) {
                val short = it.path.removePrefix(top.trimEnd('/')).trimStart('/')
                out[java.text.Normalizer.normalize(short, java.text.Normalizer.Form.NFC)] = it
            }
            return out
        }
        val a = files(left, leftPath)
        val b = files(right, rightPath)
        return (a.keys + b.keys).sortedWith { x, y -> Sort.names(x, y) }.map { name ->
            meter.check()
            val x = a[name]
            val y = b[name]
            val difference = when {
                y == null -> Difference.ONLY_LEFT
                x == null -> Difference.ONLY_RIGHT
                x.isFolder != y.isFolder || x.size != y.size -> Difference.DIFFERENT
                x.isFolder || !contents -> Difference.SAME
                left.open(x.path).use { Bytes.sha256(it, meter) } == right.open(y.path).use { Bytes.sha256(it, meter) } -> Difference.SAME
                else -> Difference.DIFFERENT
            }
            Compared(name, difference, x, y)
        }
    }
}

/** Renames many items at once, in the order of the iPhone app: replace, letter case, number, then prefix and suffix. */
data class BatchRename(
    val find: String = "",
    val replace: String = "",
    val case: Case = Case.KEEP,
    val prefix: String = "",
    val suffix: String = "",
    val number: Boolean = false,
    val start: Int = 1,
) {
    enum class Case { KEEP, LOWER, UPPER }

    data class Row(val entry: Entry, val name: String, val problem: String?) {
        val changed get() = name != entry.name
    }

    private fun name(entry: Entry, index: Int, digits: Int): String {
        val dot = if (entry.isFolder) -1 else entry.name.lastIndexOf('.')
        var stem = if (dot > 0) entry.name.take(dot) else entry.name
        val type = if (dot > 0) entry.name.drop(dot) else ""
        if (find.isNotEmpty()) stem = stem.replace(find, replace, ignoreCase = true)
        stem = when (case) {
            Case.KEEP -> stem
            Case.LOWER -> stem.lowercase(Locale.ROOT)
            Case.UPPER -> stem.uppercase(Locale.ROOT)
        }
        if (number) stem += "_" + (start + index).toString().padStart(digits, '0')
        return prefix + stem + suffix + type
    }

    /** What each item would be called. [others] are the names in the folder that aren't being renamed. */
    fun plan(items: List<Entry>, others: Set<String>): List<Row> {
        val digits = maxOf(3, (start + items.size).toString().length)
        val names = items.mapIndexed { index, entry -> name(entry, index, digits) }
        val counts = names.groupingBy { it.lowercase() }.eachCount()
        val taken = others.map { it.lowercase() }.toSet()
        return items.zip(names) { entry, name ->
            val problem = when {
                counts.getValue(name.lowercase()) > 1 -> "Two items would get this name."
                name.lowercase() in taken -> "This name is already there."
                else -> runCatching { Names.check(name) }.exceptionOrNull()?.message
                    ?: if (Names.portable(name) != name) "This name has a character that can’t be used." else null
            }
            Row(entry, name, problem)
        }
    }

    /**
     * Goes through hidden names, so "a" can become "b" while "b" becomes "a". If a step fails, everything gets its old name
     * back. The journal does the same after a crash.
     */
    fun run(backend: Backend, rows: List<Row>, journal: Journal) {
        if (rows.any { it.problem != null }) throw ExplorerError("Some of the new names can’t be used.")
        class Step(val row: Row, val hidden: String, val record: Journal.Record) {
            var at = row.entry.path
        }
        val steps = ArrayList<Step>()
        fun Step.move(to: String) {
            backend.rename(at, to)
            at = to
        }
        try {
            for (row in rows.filter { it.changed }) {
                val hidden = Paths.child(Paths.parent(row.entry.path), Names.PREFIX + "ren-" + Journal.newId())
                steps += Step(row, hidden, journal.begin(backend, hidden, row.entry.path))
                steps.last().move(hidden)
            }
            for (step in steps) step.move(Paths.child(Paths.parent(step.hidden), step.row.name))
        } catch (e: Throwable) {
            for (step in steps.reversed()) if (step.at != step.hidden && step.at != step.row.entry.path) runCatching { step.move(step.hidden) }
            for (step in steps) {
                if (step.at == step.hidden) runCatching { step.move(step.row.entry.path) }
                if (step.at == step.row.entry.path) journal.finish(step.record) else journal.release(step.record)
            }
            throw e
        }
        steps.forEach { journal.finish(it.record) }
    }
}
