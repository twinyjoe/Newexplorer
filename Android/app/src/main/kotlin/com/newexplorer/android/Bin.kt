package com.newexplorer.android

import com.newexplorer.core.Bytes
import com.newexplorer.core.Entry
import com.newexplorer.core.Paths
import com.newexplorer.core.Trash
import java.io.File

/** What lies in the trash: all of it, what of it is on the phone itself, and how many items. */
class Trashed(val bytes: Long, val inside: Long, val count: Int)

/** The trash as a place. What is in it can be looked at, put back, or deleted for good. */
class Bin(private val app: App) : Found() {
    override val title = "Trash"
    override val identity = "trash"
    @Volatile private var known: Map<String, Trash.Item> = emptyMap()

    override fun list(path: String): List<Entry> {
        if (path != "/") return emptyList()
        val items = app.trash.items()
        app.trashed = weigh(items)
        // Each item has a folder of its own there, so its path is no other's.
        val here = items.associateBy { it.entry.path.substring(it.entry.path.indexOf('/', 1)) }
        known = here
        return here.map { (at, item) -> item.entry.copy(path = at, modified = item.deleted) }
    }

    /** Looks how much there is. Never on the main thread. */
    fun weigh(items: List<Trash.Item> = app.trash.items()): Trashed {
        val own = listOf(app.places.phone.root.path, app.places.appFiles.root.path)
        return Trashed(items.sumOf { it.entry.size ?: 0 }, items.filter { it.drive.root.path in own }.sumOf { it.entry.size ?: 0 }, items.size)
    }

    fun item(path: String) = known[path]

    /** Where it was comes before the day it was deleted, because that is what someone looks for here. */
    fun detail(entry: Entry, dates: Dates): String {
        val item = known[entry.path]
        val home = item?.from?.let { Paths.name(Paths.parent(it)).ifEmpty { item.drive.title } }
        return listOfNotNull(entry.size?.let(Bytes::size), home?.let { "from $it" }, dates.words(entry.modified).takeIf { it.isNotEmpty() }).joinToString(" · ")
    }

    override fun folderName(path: String) = title
    override fun file(path: String): File? = known[path]?.let { it.drive.file(it.entry.path) }
    override fun nothing(path: String) = "The trash is empty.\n\nWhat you delete on this phone waits here, and you can put it back."
}
