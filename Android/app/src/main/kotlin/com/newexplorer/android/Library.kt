package com.newexplorer.android

import android.app.usage.StorageStatsManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.MediaStore
import com.newexplorer.core.Backend
import com.newexplorer.core.Entry
import com.newexplorer.core.ExplorerError
import com.newexplorer.core.Meter
import com.newexplorer.core.Names
import com.newexplorer.core.Source
import java.io.File
import java.io.InputStream

/** Files that Android's own index knows, whatever folder they are in. They can be opened and copied from here. */
abstract class Found : Backend {
    override val writable get() = false

    /** The name of a folder of [list], for the address. */
    abstract fun folderName(path: String): String
    abstract fun file(path: String): File?
    /** What a list says that has nothing in it. */
    open fun nothing(path: String) = "This folder is empty."

    override fun stat(path: String): Entry? {
        val file = file(path) ?: return null
        return if (file.isFile) Entry(file.name, path, false, file.length(), file.lastModified()) else null
    }

    override fun open(path: String, offset: Long): InputStream {
        val file = file(path) ?: throw ExplorerError("This file is no longer there.")
        return file.inputStream().also { if (offset > 0) it.channel.position(offset) }
    }

    private fun no(): Nothing = throw ExplorerError("Files can only be copied from here. Open the folder they are in to change them.")
    override fun write(path: String, input: InputStream, size: Long?, modified: Long?, meter: Meter) = no()
    override fun makeFolder(path: String) = no()
    override fun rename(from: String, to: String) = no()
    override fun delete(path: String, meter: Meter) = no()
}

/** How many files, and how much they take. */
data class Heaped(val files: Int, val bytes: Long)

/** All files of the phone by what they are, the newest first. Android keeps the list, so nothing is searched for. */
class Library(private val context: Context, private val places: Places) : Found() {
    override val title = "Library"
    override val identity = "library"

    enum class Group(val title: String, val icon: Int) {
        ALL("All files", R.drawable.ic_file),
        IMAGES("Images", R.drawable.ic_image),
        VIDEOS("Videos", R.drawable.ic_video),
        AUDIO("Audio", R.drawable.ic_music),
        DOCUMENTS("Documents", R.drawable.ic_text),
        ARCHIVES("Archives", R.drawable.ic_archive),
    }

    /**
     * What the home page and the pages of the menu say about the phone. [sizes] has every drive, [inside] only what is on the phone
     * itself, [all] is what files can take, and [total] the size that the phone was sold with.
     */
    class Summary(
        val sizes: Map<Group, Long>, val downloads: Long, val free: Long, val all: Long, val recent: List<Source>,
        val inside: Map<Group, Long>, val total: Long, val heaps: Map<Heap, Heaped>, val tidy: Long,
    ) {
        /** What nobody listed: apps, Android, and files of other kinds. */
        fun rest(trash: Long) = (total - free - inside.values.sum() - trash).coerceAtLeast(0)
    }

    class Item(val id: Long, val file: File, val size: Long, val modified: Long)

    val index: Uri = MediaStore.Files.getContentUri("external")
    @Volatile private var known: Map<String, File> = emptyMap()

    @Suppress("DEPRECATION")
    private fun each(body: (Item) -> Boolean) {
        val columns = arrayOf(
            MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.DATA, MediaStore.Files.FileColumns.SIZE, MediaStore.Files.FileColumns.DATE_MODIFIED,
        )
        // The index has folders too, and those have no type.
        val cursor = context.contentResolver.query(index, columns, "${MediaStore.Files.FileColumns.MIME_TYPE} IS NOT NULL", null, "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC")
            ?: throw ExplorerError("Android didn’t give the list of files.")
        cursor.use {
            while (it.moveToNext()) {
                val path = it.getString(1) ?: continue
                // Hidden files, and what an app keeps beside its real ones.
                if ("/." in path || path.substringAfterLast('/').startsWith(Names.PREFIX)) continue
                if (!body(Item(it.getLong(0), File(path), it.getLong(2), it.getLong(3) * 1000))) return
            }
        }
    }

    override fun list(path: String): List<Entry> {
        if (path == "/") return Group.values().map { Entry(it.title, "/${it.name.lowercase()}", true) }
        val wanted = Group.values().firstOrNull { it.name.lowercase() == path.drop(1) } ?: return emptyList()
        val found = ArrayList<Entry>()
        val files = HashMap<String, File>()
        each { item ->
            if (wanted == Group.ALL || group(item.file.name) == wanted) {
                found += Entry(item.file.name, "$path/${item.id}", false, item.size, item.modified)
                files[item.id.toString()] = item.file
            }
            true
        }
        known = known + files
        return found
    }

    override fun folderName(path: String) = Group.values().firstOrNull { it.name.lowercase() == path.drop(1) }?.title ?: title
    override fun file(path: String) = known[path.substringAfterLast('/')]

    /** Goes through the whole list once. Never on the main thread. */
    @Suppress("DEPRECATION")
    fun summary(): Summary {
        val sizes = LongArray(Group.values().size)
        var downloads = 0L
        val root = Environment.getExternalStorageDirectory().path
        val recent = ArrayList<Source>()
        val inside = LongArray(sizes.size)
        val files = IntArray(Heap.values().size)
        val bytes = LongArray(files.size)
        var tidy = 0L
        val now = System.currentTimeMillis()
        each { item ->
            sizes[Group.ALL.ordinal] += item.size
            group(item.file.name)?.let {
                sizes[it.ordinal] += item.size
                if (item.file.path.startsWith("$root/")) inside[it.ordinal] += item.size
            }
            var listed = false
            for (heap in Heap.values()) {
                // The index can still have a file that is gone.
                if (!heap.holds(item, "$root/Download/", now) || !listed && !item.file.isFile) continue
                listed = true
                files[heap.ordinal]++
                bytes[heap.ordinal] += item.size
            }
            if (listed) tidy += item.size
            if (item.file.path.startsWith("$root/Download/")) downloads += item.size
            if (recent.size < RECENT && item.size > 0 && item.file.path.startsWith("$root/") && item.file.isFile) {
                recent += Source(places.phone, Entry(item.file.name, item.file.path.removePrefix(root), false, item.size, item.modified))
            }
            true
        }
        val room = runCatching { StatFs(root) }.getOrNull()
        val all = room?.totalBytes ?: 0
        val sold = runCatching { context.getSystemService(StorageStatsManager::class.java).getTotalBytes(StorageManager.UUID_DEFAULT) }.getOrDefault(0)
        return Summary(
            Group.values().associateWith { sizes[it.ordinal] }, downloads, room?.availableBytes ?: 0, all, recent,
            Group.values().associateWith { inside[it.ordinal] }, maxOf(sold, all), Heap.values().associateWith { Heaped(files[it.ordinal], bytes[it.ordinal]) }, tidy,
        )
    }

    /** The files of one heap, the newest first. */
    @Suppress("DEPRECATION")
    fun heap(heap: Heap): List<Item> {
        val downloads = Environment.getExternalStorageDirectory().path + "/Download/"
        val now = System.currentTimeMillis()
        val found = ArrayList<Item>()
        each { item ->
            if (heap.holds(item, downloads, now) && item.file.isFile) found += item
            true
        }
        return found
    }

    companion object {
        private const val RECENT = 12
        private val documents = setOf("doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "rtf", "txt", "md", "csv", "epub", "tex")

        fun group(name: String): Group? = when (Kind.of(name)) {
            Kind.IMAGE -> Group.IMAGES
            Kind.VIDEO -> Group.VIDEOS
            Kind.SOUND -> Group.AUDIO
            Kind.ARCHIVE -> Group.ARCHIVES
            Kind.PDF -> Group.DOCUMENTS
            else -> if (Names.extension(name) in documents) Group.DOCUMENTS else null
        }
    }
}
