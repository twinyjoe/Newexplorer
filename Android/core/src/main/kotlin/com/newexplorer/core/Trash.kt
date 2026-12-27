package com.newexplorer.core

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * What was deleted on this phone and can still be put back. Each drive keeps its own in a hidden folder at its top, so an item gets
 * there and back by a new name alone: nothing is copied, and it takes no space. Beside each item lies a note of where it was.
 *
 * Nothing here ever deletes by itself. Only [destroy] does, for one item that the person was asked about.
 */
class Trash(private val drives: () -> List<LocalBackend>) {
    /** @param entry where it lies now, on [drive]. Its size counts everything in a folder. @param from where it was, or null when the note is lost. */
    class Item(val drive: LocalBackend, val entry: Entry, val from: String?, val deleted: Long?) {
        /** The folder it was in, for the person. */
        val home: String get() = when (val folder = from?.let(Paths::parent)) {
            null, "/" -> drive.title
            else -> drive.title + folder
        }
    }

    /** The drive that [file] is on, and its path there. Null when it is on none of them. */
    fun place(file: File): Pair<LocalBackend, String>? = drives()
        .filter { file.path.startsWith(it.root.path + "/") }
        .maxByOrNull { it.root.path.length }
        ?.let { it to file.path.removePrefix(it.root.path) }

    /** Moves [file] to the trash of its drive. When that fails it is still where it was. */
    @Synchronized fun put(file: File, now: Long = System.currentTimeMillis()): Item {
        val (drive, path) = place(file) ?: throw ExplorerError("“${file.name}” can’t go to the trash, because it is on a drive that has none.")
        if (Paths.parts(path).any { it.startsWith(Names.PREFIX) }) throw ExplorerError("“${file.name}” belongs to NewExplorer, so it can’t go to the trash.")
        val entry = drive.stat(path) ?: throw ExplorerError("“${file.name}” is no longer there.")
        val id = Journal.newId()
        val top = drive.file(FOLDER)
        val holder = File(top, id)
        val note = File(top, id + NOTE)
        val goal = "$FOLDER/$id/${entry.name}"
        try {
            if (!top.isDirectory && !top.mkdir()) throw IOException("no folder")
            // Written down before the item moves, so nothing lies there without its note.
            FileOutputStream(note).use {
                it.write(Json.write(mapOf("from" to path, "deleted" to now)).toByteArray())
                it.fd.sync()
            }
            if (!holder.mkdir()) throw IOException("no folder")
            drive.rename(path, goal)
        } catch (e: Exception) {
            if (e !is IOException && e !is ExplorerError) throw e
            if (drive.stat(goal) == null || drive.stat(path) != null) {
                // Java deletes a folder only while it is empty, so this can't take an item along.
                if (!holder.exists() || holder.delete()) note.delete()
                throw ExplorerError("“${entry.name}” couldn’t go to the trash, so it is still where it was. If the phone is full, delete it for good instead.", e)
            }
        }
        return Item(drive, entry.copy(path = goal), path, now)
    }

    /** Everything in the trash of the drives that are in now, the newest first. */
    fun items(meter: Meter = Meter()): List<Item> {
        val found = ArrayList<Item>()
        for (drive in drives()) for (holder in drive.file(FOLDER).listFiles().orEmpty()) {
            if (!holder.isDirectory) continue
            val note = runCatching { Json.obj(File(holder.path + NOTE).readText()) }.getOrNull()
            for (name in holder.list().orEmpty()) {
                val entry = drive.stat("$FOLDER/${holder.name}/$name") ?: continue
                val size = if (entry.isFolder) Tools.measure(drive, listOf(entry), meter).bytes else entry.size
                val from = (note?.get("from") as? String)?.takeIf { valid(it, name) }
                found += Item(drive, entry.copy(size = size), from, (note?.get("deleted") as? Number)?.toLong())
            }
        }
        return found.sortedByDescending { it.deleted ?: 0 }
    }

    /** A card may come from another phone, so its notes aren't taken on trust. */
    private fun valid(from: String, name: String) = from.startsWith("/") && Paths.name(from) == name &&
        runCatching { Paths.parts(from).forEach(Names::check) }.isSuccess

    fun size(): Long = items().sumOf { it.entry.size ?: 0 }

    /** Puts [item] back where it was, and beside a newer one that has its name now. Returns its path on the drive. */
    fun restore(item: Item, journal: Journal, meter: Meter = Meter()): String {
        mine(item)
        val folder = Paths.parent(item.from ?: "/${item.entry.name}")
        var at = "/"
        for (part in Paths.parts(folder)) {
            at = Paths.child(at, part)
            val there = item.drive.stat(at)
            if (there == null) item.drive.makeFolder(at)
            else if (!there.isFolder) throw ExplorerError("“${item.entry.name}” can’t go back, because its folder “$part” is a file now. It stays in the trash.")
        }
        val outcome = Transfer(journal, meter) { Answer(Choice.KEEP_BOTH) }.run(listOf(Source(item.drive, item.entry)), item.drive, folder, move = true)
        clear(item)
        return Paths.child(folder, outcome.names.single())
    }

    /** Deletes [item] for good. */
    fun destroy(item: Item, meter: Meter = Meter()) {
        mine(item)
        item.drive.delete(item.entry.path, meter)
        clear(item)
    }

    private fun mine(item: Item) {
        val parts = Paths.parts(item.entry.path)
        if (parts.size != 3 || "/" + parts[0] != FOLDER) throw ExplorerError("“${item.entry.name}” isn’t in the trash.")
    }

    private fun clear(item: Item) {
        val holder = item.drive.file(Paths.parent(item.entry.path))
        if (holder.delete()) File(holder.path + NOTE).delete()
    }

    private companion object {
        const val FOLDER = "/" + Names.PREFIX + "trash"
        const val NOTE = ".json"
    }
}
