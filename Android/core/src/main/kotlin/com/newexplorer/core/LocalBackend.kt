package com.newexplorer.core

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.TimeUnit

/** Files on this phone, a memory card or a USB drive, below [root]. */
class LocalBackend(val root: File, override val title: String, override val writable: Boolean = true) : Backend {
    // One phone, so a move between two places on it can try a rename first.
    override val identity get() = "local"
    override val ignoresCase get() = true

    fun file(path: String): File = Paths.parts(path).fold(root) { folder, name -> File(folder, name) }

    override fun list(path: String): List<Entry> {
        val folder = file(path)
        val names = folder.list() ?: throw ExplorerError(
            if (folder.isDirectory) "Android doesn’t let apps open this folder." else "This folder is no longer there.",
        )
        return names.mapNotNull { entry(Paths.child(path, it)) }
    }

    override fun stat(path: String): Entry? = entry(path)

    private fun entry(path: String): Entry? {
        val file = file(path)
        // Shared storage and memory cards have no links. A link in the app's own folder shows what it points to.
        if (!file.exists() && !Files.isSymbolicLink(file.toPath())) return null
        val folder = file.isDirectory
        return Entry(Paths.name(path), path, folder, if (folder) null else file.length(), file.lastModified())
    }

    override fun absolute(path: String): String = file(path).absolutePath

    // Android's shared storage may give a file another inode number later, so only its size and date count.
    override fun revision(path: String): String? {
        val info = attributes(file(path)) ?: return null
        val size = if (info.isDirectory) null else info.size()
        return "${info.isDirectory}|$size|${info.lastModifiedTime().to(TimeUnit.NANOSECONDS)}"
    }

    private fun attributes(file: File): BasicFileAttributes? =
        try {
            Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        } catch (_: java.nio.file.NoSuchFileException) {
            null
        }

    override fun open(path: String, offset: Long): InputStream {
        val file = file(path)
        if (!file.isFile) throw ExplorerError("“${file.name}” is no longer there.")
        val input = file.inputStream()
        if (offset > 0) input.channel.position(offset)
        return input
    }

    override fun write(path: String, input: InputStream, size: Long?, modified: Long?, meter: Meter): String? {
        val file = file(path)
        if (size != null && size > 0) {
            val free = file.parentFile?.usableSpace ?: 0
            if (free in 1 until size) throw ExplorerError("There isn’t enough space: ${Bytes.size(size)} needed, ${Bytes.size(free)} free.")
        }
        if (!file.createNewFile()) throw ExplorerError("“${file.name}” already exists.")
        FileOutputStream(file).use { output ->
            Bytes.pump(input, output, meter)
            output.flush()
            output.fd.sync()
        }
        if (modified != null) file.setLastModified(modified)
        meter.stage = "Checking"
        return try {
            file.inputStream().use { Bytes.sha256(it, meter.quiet()) }
        } finally {
            meter.stage = null
        }
    }

    override fun makeFolder(path: String) {
        val folder = file(path)
        if (folder.exists()) throw ExplorerError("“${folder.name}” already exists.")
        if (!folder.mkdir()) throw ExplorerError("Android didn’t let NewExplorer make “${folder.name}” here.")
    }

    override fun rename(from: String, to: String) {
        val source = file(from)
        val target = file(to)
        // A new spelling of the same name, such as "a.txt" to "A.txt", isn't a clash.
        val respelled = source.parentFile == target.parentFile && source.name.equals(target.name, ignoreCase = true)
        if (!respelled && attributes(target) != null) throw ExplorerError("“${target.name}” already exists.")
        try {
            // Without ATOMIC_MOVE Java would copy to another drive by itself, with no check and no Cancel.
            Files.move(source.toPath(), target.toPath(), ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            throw OtherDrive()
        } catch (e: IOException) {
            throw ExplorerError("“${source.name}” couldn’t be renamed.", e)
        }
    }

    override fun delete(path: String, meter: Meter) {
        if (Paths.parts(path).isEmpty()) throw ExplorerError("This folder can’t be deleted.")
        remove(file(path), meter)
    }

    private fun remove(file: File, meter: Meter) {
        meter.check()
        val info = attributes(file) ?: return
        if (info.isDirectory) file.listFiles()?.forEach { remove(it, meter) }
        try {
            Files.delete(file.toPath())
        } catch (e: IOException) {
            throw ExplorerError("“${file.name}” couldn’t be deleted.", e)
        }
    }
}
