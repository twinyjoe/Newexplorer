package com.newexplorer.core

import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.Calendar
import java.util.TimeZone

/** The files of a CD or DVD image: ISO 9660 with the long names of Joliet or Rock Ridge. A disc with only UDF has none. */
internal class Iso9660(file: File) : Closeable {
    class Item(val path: String, val folder: Boolean, val at: Long, val size: Long, val modified: Long?)

    private val disc = RandomAccessFile(file, "r")
    private val length = disc.length()
    private var block = 2048L
    private var joliet = false
    val items = ArrayList<Item>()

    init {
        try {
            read()
        } catch (e: ExplorerError) {
            close()
            throw e
        } catch (e: Exception) {
            close()
            throw ExplorerError("This disc image couldn’t be read.", e)
        }
    }

    private fun bytes(at: Long, count: Int): ByteArray {
        if (at < 0 || at + count > length) throw ExplorerError("This disc image is cut short.")
        return ByteArray(count).also {
            disc.seek(at)
            disc.readFully(it)
        }
    }

    private fun ByteArray.int(at: Int): Long = (0..3).fold(0L) { n, i -> n or ((this[at + i].toLong() and 255) shl (8 * i)) }

    private fun read() {
        var main: ByteArray? = null
        var long: ByteArray? = null
        for (sector in 16L until 64) {
            if ((sector + 1) * 2048 > length) break
            val head = bytes(sector * 2048, 2048)
            if (String(head, 1, 5, Charsets.US_ASCII) != "CD001") break
            when (head[0].toInt() and 255) {
                1 -> if (main == null) main = head
                2 -> if (head[88].toInt() == 0x25 && head[89].toInt() == 0x2F && head[90].toInt() in listOf(0x40, 0x43, 0x45)) long = head
                255 -> break
            }
        }
        val first = main ?: throw ExplorerError("This disc image has no ISO 9660 files.")
        val rock = rockRidge(first)
        val head = if (rock || long == null) first else long.also { joliet = true }
        block = (head.int(128) and 0xFFFF).coerceAtLeast(512)
        walk(head.int(158) * block, head.int(166), "", 0, rock, HashSet())
    }

    private fun rockRidge(head: ByteArray): Boolean {
        val size = (head.int(128) and 0xFFFF).coerceAtLeast(512)
        val root = bytes(head.int(158) * size, 256)
        val record = root[0].toInt() and 255
        return record > 40 && String(root, 34, record - 34, Charsets.ISO_8859_1).contains("SP")
    }

    private fun walk(at: Long, size: Long, parent: String, depth: Int, rock: Boolean, seen: HashSet<Long>) {
        if (depth > 64 || size > 64L shl 20 || !seen.add(at)) return
        if (items.size > 500_000) throw ExplorerError("This disc image holds too many files.")
        val data = bytes(at, size.toInt())
        var pos = 0
        var joined: Item? = null
        while (pos < data.size) {
            val record = data[pos].toInt() and 255
            if (record == 0) {
                // The rest of this block is empty.
                pos = (pos / 2048 + 1) * 2048
                continue
            }
            if (record < 34 || pos + record > data.size) break
            val nameSize = data[pos + 32].toInt() and 255
            val flags = data[pos + 25].toInt()
            val self = nameSize == 1 && data[pos + 33].toInt() in 0..1
            if (!self && 33 + nameSize <= record) {
                var name = String(data, pos + 33, nameSize, if (joliet) Charsets.UTF_16BE else Charsets.ISO_8859_1).substringBefore(';')
                if (!joliet) name = name.trimEnd('.')
                if (rock) rockName(data, pos + 33 + nameSize + (nameSize + 1) % 2, pos + record)?.let { name = it }
                val folder = flags and 2 != 0
                val start = data.int(pos + 2) * block
                val count = data.int(pos + 10)
                val path = "$parent/$name"
                if (name.isNotEmpty() && '/' !in name && name != "." && name != "..") {
                    // A file over 4 GB comes as several records that follow each other on the disc.
                    val before = joined
                    val whole = if (before != null && before.path == path) {
                        items.removeAt(items.size - 1)
                        Item(path, false, before.at, before.size + count, before.modified)
                    } else {
                        Item(path, folder, start, count, date(data, pos + 18))
                    }
                    items += whole
                    joined = if (flags and 0x80 != 0) whole else null
                    if (folder) walk(start, count, path, depth + 1, rock, seen)
                }
            }
            pos += record
        }
    }

    private fun rockName(data: ByteArray, from: Int, to: Int): String? {
        var at = from
        val name = StringBuilder()
        while (at + 4 <= to) {
            val size = data[at + 2].toInt() and 255
            if (size < 4 || at + size > to) break
            if (data[at] == 'N'.code.toByte() && data[at + 1] == 'M'.code.toByte() && size >= 5) name.append(String(data, at + 5, size - 5, Charsets.UTF_8))
            at += size
        }
        return name.toString().ifEmpty { null }
    }

    private fun date(data: ByteArray, at: Int): Long? {
        val year = (data[at].toInt() and 255) + 1900
        if (year == 1900) return null
        return Calendar.getInstance(TimeZone.getTimeZone("UTC")).run {
            clear()
            set(year, data[at + 1] - 1, data[at + 2].toInt(), data[at + 3].toInt(), data[at + 4].toInt(), data[at + 5].toInt())
            timeInMillis - data[at + 6] * 15 * 60_000L
        }
    }

    fun open(item: Item): InputStream = object : InputStream() {
        private var at = 0L

        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 255 }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (at >= item.size) return -1
            val count = minOf(len.toLong(), item.size - at).toInt()
            synchronized(disc) {
                if (item.at + at + count > length) throw ExplorerError("This disc image is cut short.")
                disc.seek(item.at + at)
                disc.readFully(b, off, count)
            }
            at += count
            return count
        }
    }

    override fun close() = disc.close()
}
