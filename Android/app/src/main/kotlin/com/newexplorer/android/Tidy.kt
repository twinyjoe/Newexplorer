package com.newexplorer.android

import android.content.Context
import com.newexplorer.core.Entry
import com.newexplorer.core.Names
import java.io.File

/** Files that are worth a look when the phone is full. Nothing in here goes by itself. */
enum class Heap(val title: String, val icon: Int, val what: String) {
    LARGE("Large files", R.drawable.ic_large, "Each has 100 MB or more"),
    OLD("Old downloads", R.drawable.ic_clock, "In Downloads, not changed for three months"),
    INSTALLERS("Installers", R.drawable.ic_installer, "APK files. Installed apps don’t need them");

    val path get() = "/${name.lowercase()}"

    fun holds(item: Library.Item, downloads: String, now: Long) = when (this) {
        LARGE -> item.size >= 100_000_000
        OLD -> item.file.path.startsWith(downloads) && item.modified in 1 until now - 90 * DAY
        INSTALLERS -> Names.extension(item.file.name) in setOf("apk", "apks", "apkm", "xapk")
    }

    private companion object {
        const val DAY = 24 * 60 * 60 * 1000L
    }
}

/** A place whose top is a page of its own and not a list. */
interface Paged {
    fun page(context: Context, pane: Pane, host: Actions): Overview
}

/** The page **Clean up**, and the lists behind it. */
class Tidy(private val app: App) : Found(), Paged {
    override val title = "Clean up"
    override val identity = "tidy"
    @Volatile private var known: Map<String, File> = emptyMap()

    override fun page(context: Context, pane: Pane, host: Actions) = TidyPage(context, pane, host)

    override fun list(path: String): List<Entry> {
        val heap = Heap.values().firstOrNull { it.path == path } ?: return emptyList<Entry>().also { app.count() }
        val found = app.library.heap(heap)
        known = known + found.associate { it.id.toString() to it.file }
        val entries = found.map { Entry(it.file.name, "$path/${it.id}", false, it.size, it.modified) }
        return if (heap == Heap.OLD) entries.reversed() else entries.sortedByDescending { it.size }
    }

    override fun folderName(path: String) = Heap.values().firstOrNull { it.path == path }?.title ?: title
    override fun file(path: String) = known[path.substringAfterLast('/')]
    override fun nothing(path: String) = "Nothing to clean up here."
}

/** The page **Storage**. */
class StoragePlace(private val app: App) : Found(), Paged {
    override val title = "Storage"
    override val identity = "storage"
    override fun page(context: Context, pane: Pane, host: Actions) = StoragePage(context, pane, host)
    override fun list(path: String): List<Entry> = emptyList<Entry>().also { app.count() }
    override fun folderName(path: String) = title
    override fun file(path: String): File? = null
}
