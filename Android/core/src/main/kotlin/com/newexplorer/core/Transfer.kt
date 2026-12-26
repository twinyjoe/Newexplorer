package com.newexplorer.core

import java.io.FilterInputStream
import java.io.InputStream
import java.security.MessageDigest

enum class Choice { REPLACE, KEEP_BOTH, SKIP, STOP }

/** The question for a name that is already there. */
data class Clash(val incoming: Entry, val existing: Entry, val moving: Boolean, val more: Int, val whyNotReplace: String?)

/** The answer, and whether it also holds for the names that follow. */
data class Answer(val choice: Choice, val forAll: Boolean = false)

/** The bytes that arrived aren't the ones that were sent. */
class WrongDigest : ExplorerError("The file changed on its way, so nothing was kept. Send it again.")

data class Source(val backend: Backend, val entry: Entry)

/**
 * Copies and moves items one after another. The rules, in the order they protect a file:
 *
 * 1. Bytes go to a hidden item in the destination folder. It gets its real name only when it is complete and checked.
 * 2. Replace holds for the version that was there when the person was asked. A version that changed since is kept.
 * 3. The replaced version stays beside the new one until the new one is in place.
 * 4. A move deletes its source last, only when the copy's content was compared and the source hasn't changed.
 */
class Transfer(
    private val journal: Journal,
    private val meter: Meter,
    private val ask: (Clash) -> Answer,
) {
    class Outcome {
        val done = ArrayList<Entry>()
        val skipped = ArrayList<Entry>()
        /** Where each finished item is now. */
        val names = ArrayList<String>()
    }

    private var standing: Choice? = null
    /** For "Replace all": what each later name held when the person agreed. */
    private var approved: Map<String, String?> = emptyMap()

    /** Told before each item: its index and the item. */
    var onItem: (Int, Entry) -> Unit = { _, _ -> }

    fun run(items: List<Source>, destination: Backend, folder: String, move: Boolean): Outcome {
        if (!destination.writable) throw ExplorerError("“${destination.title}” is read-only.")
        val outcome = Outcome()
        items.forEachIndexed { index, item ->
            meter.check()
            onItem(index, item.entry)
            val name = one(item, destination, folder, move, items.drop(index + 1))
            if (name == null) {
                outcome.skipped += item.entry
            } else {
                outcome.done += item.entry
                outcome.names += name
            }
        }
        return outcome
    }

    private fun one(item: Source, to: Backend, folder: String, move: Boolean, rest: List<Source>): String? {
        val (from, entry) = item
        if (move && !from.writable) throw ExplorerError("Items in “${from.title}” can only be copied.")
        val here = from.identity == to.identity
        val source = from.absolute(entry.path)
        val target = to.absolute(folder)
        if (here && entry.isFolder && (same(to, source, target) || inside(to, target, source))) {
            throw ExplorerError("A folder can’t be ${if (move) "moved" else "copied"} into itself.")
        }
        // Moving an item into the folder it is already in changes nothing.
        if (here && move && same(to, Paths.parent(source), target)) return null

        var name = Names.check(Names.portable(entry.name))
        var replaces: String? = null
        val existing = to.stat(Paths.child(folder, name))
        if (existing != null) {
            val revision = to.revision(existing.path)
            val itself = here && same(to, source, to.absolute(existing.path))
            val why = when {
                itself -> "This is the same item."
                existing.isFolder != entry.isFolder -> "A file and a folder can’t replace one another."
                here && inside(to, source, to.absolute(existing.path)) -> "The item is inside it."
                revision == null -> "NewExplorer couldn’t check the one that is there."
                else -> null
            }
            when (decide(Clash(entry, existing, move, rest.size, why), revision, to, folder, rest)) {
                Choice.REPLACE -> replaces = revision
                Choice.KEEP_BOTH -> name = Names.unique(name, entry.isFolder) { to.stat(Paths.child(folder, it)) != null }
                Choice.SKIP -> return null
                Choice.STOP -> throw TransferStopped()
            }
        }
        val final = Paths.child(folder, name)

        if (here && move) {
            try {
                val path = relative(from, to, final)
                publish(to, final, replaces, { from.replace(entry.path, path, it) }) { from.rename(entry.path, path) }
                meter.add(entry.size ?: 0)
                return name
            } catch (_: OtherDrive) {
                // A memory card or USB drive: copied, checked, then deleted below.
            }
        }
        copy(item, to, folder, final, replaces, move)
        return name
    }

    /** Saves an edited file: [bytes] take the place of the file at [path] if that one is still at [revision]. */
    fun save(bytes: ByteArray, to: Backend, path: String, revision: String) =
        receive(bytes.inputStream(), bytes.size.toLong(), null, to, path, revision)

    /**
     * Keeps [input] as the file at [path]: as a new one, or in the place of the one that is still at [revision]. With
     * [sha256] nothing is kept unless these very bytes arrived.
     */
    fun receive(input: InputStream, size: Long?, sha256: String?, to: Backend, path: String, revision: String?) {
        val stream = object : Backend {
            override val title = "Stream"
            override val identity = "stream"
            override fun list(path: String) = emptyList<Entry>()
            override fun stat(path: String) = Entry(Paths.name(path), path, false, size)
            override fun open(path: String, offset: Long): InputStream = if (sha256 == null) input else ProvenInput(input, sha256)
            override fun write(path: String, input: InputStream, size: Long?, modified: Long?, meter: Meter) = null
            override fun makeFolder(path: String) = Unit
            override fun rename(from: String, to: String) = Unit
            override fun delete(path: String, meter: Meter) = Unit
        }
        copy(Source(stream, stream.stat(path)), to, Paths.parent(path), path, revision, move = false)
    }

    /** Ends with an error instead of the end of the file when the bytes aren't the promised ones. */
    private class ProvenInput(input: InputStream, private val sha256: String) : FilterInputStream(input) {
        private val sha = MessageDigest.getInstance("SHA-256")
        private val same by lazy { Bytes.hex(sha.digest()).equals(sha256, ignoreCase = true) }

        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 255 }

        override fun read(b: ByteArray, off: Int, len: Int): Int = `in`.read(b, off, len).also {
            if (it > 0) sha.update(b, off, it)
            if (it < 0 && !same) throw WrongDigest()
        }

        override fun markSupported() = false
    }

    /** Two views of one place, such as two folders of the phone, name the same item differently. */
    private fun relative(from: Backend, to: Backend, path: String): String {
        if (from === to || from.absolute("/") == to.absolute("/")) return path
        val root = from.absolute("/").trimEnd('/')
        val absolute = to.absolute(path)
        if (absolute.startsWith("$root/")) return absolute.removePrefix(root)
        throw OtherDrive()
    }

    private fun same(place: Backend, a: String, b: String) = a.trimEnd('/').equals(b.trimEnd('/'), place.ignoresCase)

    private fun inside(place: Backend, item: String, folder: String) =
        !same(place, item, folder) && item.startsWith(folder.trimEnd('/') + "/", place.ignoresCase)

    private fun decide(clash: Clash, revision: String?, to: Backend, folder: String, rest: List<Source>): Choice {
        when (standing) {
            Choice.REPLACE -> {
                // Agreed in advance only for this very version.
                if (clash.whyNotReplace == null && revision != null && approved[clash.existing.name] == revision) return Choice.REPLACE
            }
            null -> Unit
            else -> return standing!!
        }
        val before = if (rest.isEmpty()) emptyMap() else versions(rest, to, folder)
        val answer = ask(clash)
        meter.check()
        if (answer.choice == Choice.REPLACE && clash.whyNotReplace != null) throw ExplorerError(clash.whyNotReplace)
        if (answer.forAll) {
            standing = answer.choice
            approved = before
        }
        return answer.choice
    }

    /** Read before the question, so an answer can't cover a change made while it was on the screen. */
    private fun versions(rest: List<Source>, to: Backend, folder: String): Map<String, String?> {
        val wanted = rest.map { Names.portable(it.entry.name) }.toSet()
        return to.list(folder).filter { it.name in wanted }.associate { it.name to to.revision(it.path) }
    }

    private fun copy(item: Source, to: Backend, folder: String, final: String, replaces: String?, move: Boolean) {
        val stage = Paths.child(folder, Names.PREFIX + "put-" + Journal.newId())
        val record = journal.begin(to, stage)
        // What was read from the source, to tell before a deletion whether it is still the same.
        val read = LinkedHashMap<String, String?>()
        var placed = false
        try {
            tree(item.backend, item.entry, to, stage, move, read, 0)
            meter.check()
            publish(to, final, replaces, { to.replace(stage, final, it) }) { to.rename(stage, final) }
            placed = true
            journal.finish(record)
        } finally {
            if (!placed) {
                val gone = runCatching { if (to.stat(stage) != null) to.delete(stage) }.isSuccess
                if (gone) journal.finish(record) else journal.release(record)
            }
        }
        if (move) removeSource(item, read)
    }

    private fun tree(from: Backend, entry: Entry, to: Backend, target: String, proof: Boolean, read: MutableMap<String, String?>, depth: Int) {
        meter.check()
        if (depth > 128) throw ExplorerError("These folders are nested too deeply.")
        if (!entry.isFolder) {
            read[entry.path] = file(from, entry, to, target, proof)
            return
        }
        read[entry.path] = null
        to.makeFolder(target)
        val names = HashSet<String>()
        for (child in from.list(entry.path)) {
            if (child.isWorking) {
                // Left out of a copy. After a move it would be deleted with its folder, so that isn't done.
                if (proof) throw ExplorerError("“${entry.name}” holds an unfinished copy of NewExplorer, so it can’t be moved yet.")
                continue
            }
            val name = Names.check(Names.portable(child.name))
            if (!names.add(if (to.ignoresCase) name.lowercase() else name)) {
                throw ExplorerError("“${entry.name}” holds two items that would both be named “$name” there.")
            }
            tree(from, child, to, Paths.child(target, name), proof, read, depth + 1)
        }
    }

    /** Copies one file and returns the source's version, which was the same before and after. */
    private fun file(from: Backend, entry: Entry, to: Backend, target: String, proof: Boolean): String? {
        val before = from.revision(entry.path) ?: if (from.writable) throw ExplorerError("“${entry.name}” is no longer there.") else null
        val size = from.stat(entry.path)?.size ?: entry.size
        val input = CountedInput(from.open(entry.path))
        val stored = input.use { to.write(target, it, size, entry.modified, meter) }
        val sent = input.digest()
        val written = to.stat(target)?.size
        if (size != null && input.count != size || from.revision(entry.path) != before) {
            throw ExplorerError("“${entry.name}” changed while it was being copied. Nothing was replaced.")
        }
        if (written != input.count) throw ExplorerError("“${entry.name}” didn’t arrive completely. Nothing was replaced.")
        // A move needs proof of the content itself. A place that can't work out the checksum is read back.
        val arrived = stored ?: if (proof) {
            meter.stage = "Checking"
            try {
                to.open(target).use { Bytes.sha256(it, meter.quiet()) }
            } finally {
                meter.stage = null
            }
        } else {
            null
        }
        if (arrived != null && !arrived.equals(sent, ignoreCase = true)) {
            throw ExplorerError("The copy of “${entry.name}” differs from the original. Nothing was replaced.")
        }
        return before
    }

    /** Puts a finished item at [final]. With [replaces] the old version moves aside first and comes back if that fails. */
    private fun publish(to: Backend, final: String, replaces: String?, atOnce: (String) -> Boolean, place: () -> Unit) {
        val now = to.revision(final)
        if (replaces == null) {
            if (now != null) throw ExplorerError("“${Paths.name(final)}” appeared meanwhile. Nothing was replaced.")
            place()
            return
        }
        val changed = "“${Paths.name(final)}” changed in the meantime, so it was kept."
        if (now != replaces) throw ExplorerError(changed)
        if (atOnce(replaces)) return
        val aside = Paths.child(Paths.parent(final), Names.PREFIX + "old-" + Journal.newId())
        val record = journal.begin(to, aside, final)
        try {
            to.rename(final, aside)
            if (to.revision(aside) != replaces) throw ExplorerError(changed)
            place()
        } catch (e: Throwable) {
            val back = runCatching {
                if (to.stat(aside) != null && to.stat(final) == null) to.rename(aside, final)
                to.stat(aside) == null
            }.getOrDefault(false)
            if (back) journal.finish(record) else journal.release(record)
            throw e
        }
        journal.published(record)
        if (runCatching { to.delete(aside) }.isSuccess) journal.finish(record) else journal.release(record)
    }

    private fun removeSource(item: Source, read: Map<String, String?>) {
        val from = item.backend
        val changed = "“${item.entry.name}” was copied, but the original changed meanwhile, so it was kept."
        fun check(entry: Entry): Int {
            meter.check()
            if (entry.path !in read) throw ExplorerError(changed)
            if (!entry.isFolder) {
                if (from.revision(entry.path) != read[entry.path]) throw ExplorerError(changed)
                return 1
            }
            return 1 + from.list(entry.path).sumOf(::check)
        }
        if (check(item.entry) != read.size) throw ExplorerError(changed)
        from.delete(item.entry.path)
    }

    private class CountedInput(input: InputStream) : FilterInputStream(input) {
        private val sha = MessageDigest.getInstance("SHA-256")
        var count = 0L
            private set

        fun digest() = Bytes.hex(sha.digest())

        override fun read(): Int = `in`.read().also {
            if (it >= 0) {
                sha.update(it.toByte())
                count++
            }
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int = `in`.read(b, off, len).also {
            if (it > 0) {
                sha.update(b, off, it)
                count += it
            }
        }

        override fun skip(n: Long): Long = throw UnsupportedOperationException()
        override fun markSupported() = false
    }
}
