package com.newexplorer.android

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.MediaStore
import android.provider.Settings
import com.newexplorer.core.Backend
import com.newexplorer.core.Entry
import com.newexplorer.core.ExplorerError
import com.newexplorer.core.LocalBackend
import com.newexplorer.core.Meter
import com.newexplorer.core.Names
import java.io.File
import java.io.InputStream

/** The places on this phone, and whether Android lets the app into them. */
class Places(private val context: Context) {
    class Place(val icon: Int, val backend: Backend, val path: String = "/", val title: String = backend.title)

    val appFiles = LocalBackend(File(context.filesDir, "Documents").apply { mkdirs() }, "App files")
    val photos = PhotosBackend(context)

    val allowed: Boolean
        get() = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    @Suppress("DEPRECATION")
    val phone by lazy { LocalBackend(Environment.getExternalStorageDirectory(), "Internal storage") }

    /** Memory cards and USB drives that are in now. */
    private fun drives(): List<LocalBackend> {
        val storage = context.getSystemService(StorageManager::class.java)
        return storage.storageVolumes.filter { !it.isPrimary && it.state == Environment.MEDIA_MOUNTED }.mapNotNull { volume ->
            val folder = if (Build.VERSION.SDK_INT >= 30) volume.directory else volume.uuid?.let { File("/storage/$it") }
            folder?.takeIf { it.isDirectory }?.let { LocalBackend(it, volume.getDescription(context) ?: it.name) }
        }
    }

    fun list(): List<Place> = buildList {
        if (allowed) {
            add(Place(R.drawable.ic_phone, phone))
            if (File(phone.root, "Download").isDirectory) add(Place(R.drawable.ic_folder, phone, "/Download", "Downloads"))
            add(Place(R.drawable.ic_photos, photos))
            drives().forEach { add(Place(R.drawable.ic_card, it)) }
        }
        add(Place(R.drawable.ic_folder_open, appFiles))
    }

    fun askAccess(activity: Activity) {
        if (Build.VERSION.SDK_INT >= 30) {
            val own = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))
            // Some phones have only the list of all apps.
            runCatching { activity.startActivity(own) }
                .onFailure { activity.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
        } else {
            activity.requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
        }
    }

    /** The gallery learns of new and deleted pictures from this. */
    fun changed(files: List<File>) {
        val shared = files.filter { it.path.startsWith("/storage/") }.map { it.path }
        if (shared.isNotEmpty()) android.media.MediaScannerConnection.scanFile(context, shared.toTypedArray(), null, null)
    }
}

/**
 * The phone's pictures and videos in folders, as in the iPhone app: All, Pictures, Videos, Screenshots, Others, then one for
 * each album. Things can be copied from here. To move or delete one, open the folder it is in.
 */
class PhotosBackend(private val context: Context) : Backend {
    override val title = "Photos"
    override val identity = "photos"
    override val writable get() = false

    private class Item(val entry: Entry, val file: File, val album: String, val albumName: String, val video: Boolean)

    private val files = MediaStore.Files.getContentUri("external")
    @Volatile private var known: Map<String, Item> = emptyMap()

    @Suppress("DEPRECATION")
    private fun query(): List<Item> {
        val columns = arrayOf(
            MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.DISPLAY_NAME, MediaStore.Files.FileColumns.DATA,
            MediaStore.Files.FileColumns.SIZE, MediaStore.Files.FileColumns.DATE_MODIFIED, MediaStore.Files.FileColumns.MEDIA_TYPE,
        )
        val kinds = "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (${MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE}, ${MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO})"
        val found = ArrayList<Item>()
        val cursor = context.contentResolver.query(files, columns, kinds, null, "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC")
            ?: throw ExplorerError("Android didn’t give the list of photos.")
        cursor.use {
            while (it.moveToNext()) {
                val file = File(it.getString(2) ?: continue)
                val album = file.parent.orEmpty()
                val name = it.getString(1) ?: file.name
                if (name.startsWith(Names.PREFIX)) continue
                // The number in the path keeps two photos with one name apart.
                val entry = Entry(name, "/${it.getLong(0)}", false, it.getLong(3), it.getLong(4) * 1000)
                found += Item(entry, file, album, file.parentFile?.name.orEmpty(), it.getInt(5) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO)
            }
        }
        return found
    }

    private fun screenshot(item: Item) = item.albumName.contains("screenshot", true) || item.entry.name.startsWith("screenshot", true)
    private fun camera(item: Item) = "/DCIM/" in item.file.path && !screenshot(item)

    private val groups = linkedMapOf<String, Pair<String, (Item) -> Boolean>>(
        "all" to ("All" to { _ -> true }),
        "pictures" to ("Pictures" to { !it.video && camera(it) }),
        "videos" to ("Videos" to { it.video }),
        "screenshots" to ("Screenshots" to { !it.video && screenshot(it) }),
        "others" to ("Others" to { !it.video && !camera(it) && !screenshot(it) }),
    )

    override fun list(path: String): List<Entry> {
        val items = query()
        known = items.associateBy { it.entry.path.drop(1) }
        if (path == "/") {
            val albums = items.groupBy { it.album }.entries.sortedByDescending { it.value.size }
            return groups.map { (key, group) -> Entry(group.first, "/$key", true, modified = null) } +
                albums.map { (album, all) -> Entry(all.first().albumName, "/album-${hex(album)}", true) }
        }
        val key = path.drop(1)
        val wanted = groups[key]?.second ?: { item: Item -> "album-${hex(item.album)}" == key }
        return items.filter(wanted).map { it.entry.copy(path = "$path/${it.entry.path.drop(1)}") }
    }

    /** The name of a folder of [list], for the address. */
    fun folderName(path: String): String = groups[path.drop(1)]?.first
        ?: known.values.firstOrNull { "album-${hex(it.album)}" == path.drop(1) }?.albumName ?: "Album"

    private fun hex(text: String) = com.newexplorer.core.Bytes.hex(text.toByteArray())

    fun file(path: String): File? = known[path.substringAfterLast('/')]?.file
    fun uri(path: String): Uri? = path.substringAfterLast('/').toLongOrNull()?.let { ContentUris.withAppendedId(files, it) }

    override fun stat(path: String): Entry? {
        val file = file(path) ?: return null
        return if (file.isFile) Entry(file.name, path, false, file.length(), file.lastModified()) else null
    }

    override fun open(path: String, offset: Long): InputStream {
        val file = file(path) ?: throw ExplorerError("This photo is no longer there.")
        return file.inputStream().also { if (offset > 0) it.channel.position(offset) }
    }

    private fun no(): Nothing = throw ExplorerError("Photos can only be copied from here. Open the folder they are in to change them.")
    override fun write(path: String, input: InputStream, size: Long?, modified: Long?, meter: Meter) = no()
    override fun makeFolder(path: String) = no()
    override fun rename(from: String, to: String) = no()
    override fun delete(path: String, meter: Meter) = no()
}
