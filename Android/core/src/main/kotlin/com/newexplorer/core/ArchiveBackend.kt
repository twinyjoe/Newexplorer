package com.newexplorer.core

import com.github.junrar.Archive
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.exception.ZipException
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.CompressionLevel
import org.apache.commons.compress.PasswordRequiredException
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.TreeMap
import java.util.zip.GZIPInputStream

/** An archive on this phone, opened like a folder that can only be read. */
class ArchiveBackend(private val file: File, password: String? = null, override val title: String = file.name) : Backend {
    private class Item(val entry: Entry, val open: (() -> InputStream)?)

    override val identity = "archive:${file.absolutePath}"
    override val writable get() = false

    private val tree = TreeMap<String, Item>()
    private val children = HashMap<String, MutableList<Entry>>()
    private val held = ArrayList<Closeable>()

    init {
        tree["/"] = Item(Entry("", "/", true), null)
        try {
            when (kind(file.name)) {
                Kind.ZIP -> zip(password)
                Kind.SEVEN_ZIP -> sevenZip(password)
                Kind.RAR -> rar()
                Kind.TAR -> tar()
                Kind.ISO -> iso()
                null -> throw ExplorerError("NewExplorer can’t open this kind of archive.")
            }
        } catch (e: ExplorerError) {
            close()
            throw e
        } catch (e: Exception) {
            close()
            throw ExplorerError("“${file.name}” is damaged or isn’t a complete archive.", e)
        }
        for ((path, item) in tree) if (path != "/") children.getOrPut(Paths.parent(path)) { ArrayList() } += item.entry
    }

    /** A name in an archive can hold anything, such as `../../x`. Only plain names below the archive's top are taken. */
    private fun add(raw: String, folder: Boolean, size: Long?, modified: Long?, open: (() -> InputStream)?) {
        if (tree.size > 1_000_000) throw ExplorerError("This archive holds too many files.")
        val parts = raw.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty() || parts.any { it == ".." || '\u0000' in it }) return
        for (depth in 1 until parts.size) {
            val path = "/" + parts.take(depth).joinToString("/")
            val above = tree[path]
            if (above == null) tree[path] = Item(Entry(parts[depth - 1], path, true), null) else if (!above.entry.isFolder) return
        }
        val path = "/" + parts.joinToString("/")
        // The later of two entries with one name is the current one, but a folder never turns into a file.
        if (tree[path]?.entry?.isFolder == true) return
        tree[path] = Item(Entry(parts.last(), path, folder, if (folder) null else size, modified), open)
    }

    private fun zip(password: String?) {
        val zip = ZipFile(file, password?.toCharArray()).also { held += it }
        if (!zip.isValidZipFile) throw ExplorerError("“${file.name}” is damaged or isn’t a complete archive.")
        if (zip.isSplitArchive) throw ExplorerError("This archive is one of several parts, which NewExplorer can’t open.")
        val headers = zip.fileHeaders
        val locked = headers.filter { it.isEncrypted && !it.isDirectory }
        if (locked.isNotEmpty()) {
            if (password == null) throw PasswordNeeded(wrong = false)
            // The smallest one shows at once whether the password is right.
            guard { zip.getInputStream(locked.minBy { it.compressedSize }).use { Bytes.pump(it, Nowhere, Meter()) } }
        }
        for (header in headers) {
            add(header.fileName, header.isDirectory, header.uncompressedSize, header.lastModifiedTimeEpoch) {
                Guarded(guard { zip.getInputStream(header) })
            }
        }
    }

    private fun sevenZip(password: String?) {
        val locked = password != null
        val archive = guard(locked) {
            SevenZFile.builder().setFile(file).setMaxMemoryLimitKiB(256 * 1024).apply { password?.let { setPassword(it.toCharArray()) } }.get()
        }.also { held += it }
        val entries = archive.entries.toList()
        entries.filter { it.hasStream() && it.size > 0 }.minByOrNull { it.size }?.let { small ->
            guard(locked) { archive.getInputStream(small).use { Bytes.pump(it, Nowhere, Meter()) } }
        }
        for (entry in entries) {
            if (entry.isAntiItem) continue
            val modified = if (entry.hasLastModifiedDate) entry.lastModifiedDate.time else null
            add(entry.name ?: file.name.substringBeforeLast('.'), entry.isDirectory, entry.size, modified) {
                if (entry.hasStream()) Guarded(guard { archive.getInputStream(entry) }) else ByteArray(0).inputStream()
            }
        }
    }

    private fun rar() {
        val archive = try {
            Archive(file)
        } catch (e: com.github.junrar.exception.UnsupportedRarV5Exception) {
            throw ExplorerError("This archive uses the newer RAR 5 format, which NewExplorer for Android can’t open yet.", e)
        }.also { held += it }
        if (archive.isEncrypted || archive.fileHeaders.any { it.isEncrypted }) throw ExplorerError("NewExplorer can’t open RAR archives with a password.")
        for (header in archive.fileHeaders) {
            if (header.isSplitBefore || header.isSplitAfter) throw ExplorerError("This archive is one of several parts, which NewExplorer can’t open.")
            add(header.fileName, header.isDirectory, header.fullUnpackSize, header.mTime?.time) { archive.getInputStream(header) }
        }
    }

    private fun tarStream(): TarArchiveInputStream {
        val raw = BufferedInputStream(file.inputStream(), Bytes.BUFFER)
        try {
            raw.mark(16)
            val head = ByteArray(6)
            val count = raw.read(head)
            raw.reset()
            val magic = head.map { it.toInt() and 255 }
            val plain = when {
                count > 2 && magic[0] == 0x1F && magic[1] == 0x8B -> GZIPInputStream(raw, Bytes.BUFFER)
                count > 2 && magic[0] == 'B'.code && magic[1] == 'Z'.code && magic[2] == 'h'.code -> BZip2CompressorInputStream(raw, true)
                count > 5 && magic[0] == 0xFD && magic[1] == '7'.code -> XZCompressorInputStream.builder().setInputStream(raw)
                    .setDecompressConcatenated(true).setMemoryLimitKiB(256 * 1024).get()
                else -> raw
            }
            return TarArchiveInputStream(plain, "UTF-8")
        } catch (e: Throwable) {
            raw.close()
            throw e
        }
    }

    private fun tar() {
        tarStream().use { tar ->
            var number = 0
            while (true) {
                val entry = tar.nextEntry ?: break
                val index = number++
                // Links and devices have no content of their own.
                if (!entry.isDirectory && !entry.isFile || entry.isSymbolicLink || entry.isLink) continue
                add(entry.name, entry.isDirectory, entry.size, entry.lastModifiedDate.time) { tarEntry(index) }
            }
            if (number == 0) throw ExplorerError("“${file.name}” is damaged or isn’t a complete archive.")
        }
    }

    /** A TAR has no index, so everything before an item is read past. */
    private fun tarEntry(index: Int): InputStream {
        val tar = tarStream()
        try {
            repeat(index + 1) { tar.nextEntry ?: throw ExplorerError("“${file.name}” changed.") }
        } catch (e: Throwable) {
            tar.close()
            throw e
        }
        return tar
    }

    private fun iso() {
        val disc = Iso9660(file).also { held += it }
        for (item in disc.items) add(item.path, item.folder, item.size, item.modified) { disc.open(item) }
    }

    override fun list(path: String): List<Entry> {
        if (tree[path]?.entry?.isFolder != true) throw ExplorerError("This folder is no longer there.")
        return children[path].orEmpty()
    }

    override fun stat(path: String) = tree[path]?.entry

    override fun open(path: String, offset: Long): InputStream {
        val item = tree[path]?.open ?: throw ExplorerError("“${Paths.name(path)}” is no longer there.")
        val input = item()
        var left = offset
        while (left > 0) {
            val skipped = input.skip(left)
            if (skipped <= 0 && input.read() < 0) break
            left -= maxOf(skipped, 1)
        }
        return input
    }

    /** Every file and folder, for a search or a count. */
    val everything: List<Entry> get() = tree.values.map { it.entry }.filter { it.path != "/" }

    private fun no(): Nothing = throw ExplorerError("Archives are read-only. Paste into a folder instead.")
    override fun write(path: String, input: InputStream, size: Long?, modified: Long?, meter: Meter) = no()
    override fun makeFolder(path: String) = no()
    override fun rename(from: String, to: String) = no()
    override fun delete(path: String, meter: Meter) = no()

    override fun close() {
        held.forEach { runCatching { it.close() } }
        held.clear()
    }

    enum class Kind { ZIP, SEVEN_ZIP, RAR, TAR, ISO }

    companion object {
        fun kind(name: String): Kind? {
            val low = name.lowercase()
            return when {
                low.endsWith(".zip") -> Kind.ZIP
                low.endsWith(".7z") -> Kind.SEVEN_ZIP
                low.endsWith(".rar") -> Kind.RAR
                listOf(".tar", ".tgz", ".tar.gz", ".tbz2", ".tar.bz2", ".txz", ".tar.xz").any(low::endsWith) -> Kind.TAR
                low.endsWith(".iso") -> Kind.ISO
                else -> null
            }
        }

        /**
         * Turns the libraries' ways to say "wrong password" into one. With [doubtful] any unreadable byte counts as one,
         * because a wrong 7Z password only shows as damaged data.
         */
        private fun <T> guard(doubtful: Boolean = false, body: () -> T): T = try {
            body()
        } catch (_: PasswordRequiredException) {
            throw PasswordNeeded(wrong = false)
        } catch (e: IOException) {
            val inner = (e as? ZipException) ?: (e.cause as? ZipException)
            throw if (doubtful || inner?.type == ZipException.Type.WRONG_PASSWORD) PasswordNeeded(wrong = true) else e
        }

        /** Makes a ZIP file with everything in [items]. [target] must not exist. */
        fun compress(items: List<Source>, target: File, meter: Meter) {
            if (target.exists()) throw ExplorerError("“${target.name}” already exists.")
            net.lingala.zip4j.io.outputstream.ZipOutputStream(target.outputStream().buffered(Bytes.BUFFER)).use { zip ->
                val names = HashSet<String>()
                fun put(backend: Backend, entry: Entry, name: String) {
                    meter.check()
                    if (entry.isWorking) return
                    if (!names.add(name)) throw ExplorerError("Two of these items have the name “${entry.name}”.")
                    val settings = ZipParameters().apply {
                        fileNameInZip = if (entry.isFolder) "$name/" else name
                        compressionLevel = CompressionLevel.NORMAL
                        entry.modified?.let { lastModifiedFileTime = it }
                    }
                    zip.putNextEntry(settings)
                    if (!entry.isFolder) backend.open(entry.path).use { input ->
                        val count = Bytes.pump(input, zip, meter)
                        if (entry.size != null && entry.size != count) throw ExplorerError("“${entry.name}” changed while it was being packed.")
                    }
                    zip.closeEntry()
                    if (entry.isFolder) backend.list(entry.path).forEach { put(backend, it, "$name/${it.name}") }
                }
                items.forEach { put(it.backend, it.entry, it.entry.name) }
            }
        }
    }

    private object Nowhere : java.io.OutputStream() {
        override fun write(b: Int) = Unit
        override fun write(b: ByteArray, off: Int, len: Int) = Unit
    }

    /** A wrong password can also show only at the end of a file, when its check doesn't fit. */
    private class Guarded(input: InputStream) : FilterInputStream(input) {
        override fun read(): Int = guard { `in`.read() }
        override fun read(b: ByteArray, off: Int, len: Int): Int = guard { `in`.read(b, off, len) }
    }
}
