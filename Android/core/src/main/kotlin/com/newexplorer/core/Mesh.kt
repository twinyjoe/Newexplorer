package com.newexplorer.core

import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile
import javax.xml.parsers.SAXParserFactory

/** Triangles as nine numbers each: x, y and z of three corners, with Z up. */
class Mesh(val corners: FloatArray) {
    val triangles get() = corners.size / 9
    /** Lowest x, y, z, then highest x, y, z. */
    val bounds: FloatArray = FloatArray(6).also { b ->
        for (axis in 0..2) {
            b[axis] = Float.MAX_VALUE
            b[axis + 3] = -Float.MAX_VALUE
        }
        for (i in corners.indices) {
            val axis = i % 3
            if (corners[i] < b[axis]) b[axis] = corners[i]
            if (corners[i] > b[axis + 3]) b[axis + 3] = corners[i]
        }
    }
    val size: FloatArray get() = FloatArray(3) { bounds[it + 3] - bounds[it] }
}

internal class Floats(start: Int = 9 * 1024) {
    private var data = FloatArray(start)
    var size = 0
        private set

    fun add(value: Float) {
        if (size == data.size) data = data.copyOf(size + size / 2)
        data[size++] = value
    }

    operator fun get(index: Int) = data[index]
    fun array(): FloatArray = data.copyOf(size)
}

object MeshFiles {
    const val MOST_TRIANGLES = 3_000_000
    const val LARGEST = 500L * 1000 * 1000
    private val kinds = setOf("stl", "obj", "3mf")

    fun canOpen(name: String) = Names.extension(name) in kinds && !name.lowercase().endsWith(".gcode.3mf")

    fun read(file: File, name: String = file.name, meter: Meter = Meter()): Mesh {
        if (file.length() > LARGEST) throw ExplorerError("This model is larger than ${Bytes.size(LARGEST)}.")
        val corners = try {
            when (Names.extension(name)) {
                "stl" -> stl(file, meter)
                "obj" -> file.inputStream().use { obj(it, meter) }
                "3mf" -> ThreeMf(file, meter).read()
                else -> throw ExplorerError("NewExplorer for Android can’t show this kind of model yet.")
            }
        } catch (e: ExplorerError) {
            throw e
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw ExplorerError("This model is damaged or incomplete.", e)
        }
        if (corners.isEmpty()) throw ExplorerError("This file holds no model.")
        if (corners.any { it.isNaN() || it.isInfinite() }) throw ExplorerError("This model is damaged or incomplete.")
        return Mesh(corners)
    }

    private fun tooMany(): Nothing = throw ExplorerError("This model has more than ${MOST_TRIANGLES / 1_000_000} million triangles.")

    private fun stl(file: File, meter: Meter): FloatArray {
        val head = ByteArray(84)
        file.inputStream().use { input ->
            var got = 0
            while (got < 84) {
                val more = input.read(head, got, 84 - got)
                if (more < 0) break
                got += more
            }
            val count = ByteBuffer.wrap(head, 80, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
            // Binary files may start with "solid" too, so the length decides.
            if (got == 84 && file.length() == 84 + 50 * count) {
                if (count > MOST_TRIANGLES) tooMany()
                return binaryStl(input, count.toInt(), meter)
            }
        }
        val out = Floats()
        file.bufferedReader().useLines { lines ->
            var number = 0
            for (line in lines) {
                if (++number % 10_000 == 0) meter.check()
                val words = line.trim()
                if (!words.startsWith("vertex", ignoreCase = true)) continue
                val parts = words.split(' ', '\t').filter { it.isNotEmpty() }
                for (i in 1..3) out.add(parts[i].toFloat())
                if (out.size > MOST_TRIANGLES * 9) tooMany()
            }
        }
        if (out.size % 9 != 0) throw ExplorerError("This model is damaged or incomplete.")
        return out.array()
    }

    private fun binaryStl(input: InputStream, count: Int, meter: Meter): FloatArray {
        val out = FloatArray(count * 9)
        val rows = 4096
        val raw = ByteArray(50 * rows)
        val buffer = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        val data = java.io.DataInputStream(input)
        var done = 0
        while (done < count) {
            meter.check()
            val now = minOf(rows, count - done)
            data.readFully(raw, 0, now * 50)
            for (row in 0 until now) for (i in 0 until 9) out[(done + row) * 9 + i] = buffer.getFloat(row * 50 + 12 + i * 4)
            done += now
        }
        return out
    }

    internal fun obj(input: InputStream, meter: Meter): FloatArray {
        val points = Floats()
        val out = Floats()
        var number = 0
        input.bufferedReader().forEachLine { line ->
            if (++number % 10_000 == 0) meter.check()
            if (line.startsWith("v ") || line.startsWith("v\t")) {
                val parts = line.split(' ', '\t').filter { it.isNotEmpty() }
                for (i in 1..3) points.add(parts[i].toFloat())
            } else if (line.startsWith("f ") || line.startsWith("f\t")) {
                val face = line.split(' ', '\t').filter { it.isNotEmpty() }.drop(1).map {
                    val index = it.substringBefore('/').toInt()
                    if (index < 0) points.size / 3 + index else index - 1
                }
                for (i in 2 until face.size) for (corner in intArrayOf(face[0], face[i - 1], face[i])) {
                    if (corner < 0 || corner * 3 + 2 >= points.size) throw ExplorerError("This model is damaged or incomplete.")
                    for (axis in 0..2) out.add(points[corner * 3 + axis])
                }
                if (out.size > MOST_TRIANGLES * 9) tooMany()
            }
        }
        return out.array()
    }

    /** 3MF: a ZIP with one or more XML files. Objects can be built from parts in other files, each turned and moved. */
    private class ThreeMf(file: File, private val meter: Meter) {
        private class Part(val path: String, val id: String, val move: FloatArray?)
        private class Item(val corners: FloatArray, val parts: List<Part>)

        private val zip = ZipFile(file)
        private val models = HashMap<String, Map<String, Item>>()
        private val build = ArrayList<Part>()
        private val out = Floats()

        fun read(): FloatArray = zip.use {
            val main = zip.getEntry("_rels/.rels")?.let { root ->
                var target: String? = null
                parse(zip.getInputStream(root), object : DefaultHandler() {
                    override fun startElement(uri: String?, local: String?, name: String, a: Attributes) {
                        if (name.endsWith("Relationship") && a.getValue("Type").orEmpty().endsWith("/3dmodel")) target = a.getValue("Target")
                    }
                })
                target
            } ?: "/3D/3dmodel.model"
            load(main, isMain = true)
            if (build.isEmpty()) models.getValue(main).keys.forEach { build += Part(main, it, null) }
            for (part in build) place(part, null, 0)
            out.array()
        }

        private fun parse(input: InputStream, handler: DefaultHandler) = input.use {
            SAXParserFactory.newInstance().newSAXParser().parse(it, object : DefaultHandler() {
                override fun startElement(uri: String?, local: String?, name: String, a: Attributes) = handler.startElement(uri, local, name, a)
                override fun endElement(uri: String?, local: String?, name: String) = handler.endElement(uri, local, name)
                // Nothing outside the ZIP is ever read.
                override fun resolveEntity(id: String?, system: String?) = org.xml.sax.InputSource(java.io.StringReader(""))
            })
        }

        private fun load(path: String, isMain: Boolean = false): Map<String, Item> = models[path] ?: run {
            val entry = zip.getEntry(path.trimStart('/')) ?: throw ExplorerError("A part of this model is missing.")
            val items = HashMap<String, Item>()
            parse(zip.getInputStream(entry), object : DefaultHandler() {
                var id = ""
                var points = Floats()
                var corners = Floats()
                var parts = ArrayList<Part>()
                var count = 0

                override fun startElement(uri: String?, local: String?, name: String, a: Attributes) {
                    if (++count % 20_000 == 0) meter.check()
                    when (name.substringAfter(':')) {
                        "object" -> {
                            id = a.getValue("id").orEmpty()
                            points = Floats()
                            corners = Floats()
                            parts = ArrayList()
                        }
                        "vertex" -> for (axis in listOf("x", "y", "z")) points.add(a.getValue(axis).toFloat())
                        "triangle" -> {
                            for (key in listOf("v1", "v2", "v3")) {
                                val at = a.getValue(key).toInt() * 3
                                if (at < 0 || at + 2 >= points.size) throw ExplorerError("This model is damaged or incomplete.")
                                for (axis in 0..2) corners.add(points[at + axis])
                            }
                            if (corners.size > MOST_TRIANGLES * 9) tooMany()
                        }
                        "component" -> parts += part(a, path)
                        "item" -> if (isMain) build += part(a, path)
                    }
                }

                override fun endElement(uri: String?, local: String?, name: String) {
                    if (name.substringAfter(':') == "object") items[id] = Item(corners.array(), parts)
                }
            })
            models[path] = items
            items
        }

        private fun part(a: Attributes, path: String): Part {
            val move = a.getValue("transform")?.trim()?.split(' ')?.filter { it.isNotEmpty() }?.map { it.toFloat() }?.toFloatArray()
            if (move != null && move.size != 12) throw ExplorerError("This model is damaged or incomplete.")
            val other = (0 until a.length).firstOrNull { a.getQName(it).endsWith(":path") }?.let(a::getValue)
            return Part(other ?: path, a.getValue("objectid").orEmpty(), move)
        }

        private fun place(part: Part, outer: FloatArray?, depth: Int) {
            if (depth > 16) throw ExplorerError("This model is damaged or incomplete.")
            val item = load(part.path)[part.id] ?: throw ExplorerError("A part of this model is missing.")
            val move = join(part.move, outer)
            for (i in 0 until item.corners.size step 3) {
                val x = item.corners[i]
                val y = item.corners[i + 1]
                val z = item.corners[i + 2]
                if (move == null) {
                    out.add(x)
                    out.add(y)
                    out.add(z)
                } else {
                    for (axis in 0..2) out.add(x * move[axis] + y * move[3 + axis] + z * move[6 + axis] + move[9 + axis])
                }
            }
            if (out.size > MOST_TRIANGLES * 9) tooMany()
            item.parts.forEach { place(it, move, depth + 1) }
        }

        /** First [a], then [b]. Rows of a 4 by 3 table, as 3MF writes them. */
        private fun join(a: FloatArray?, b: FloatArray?): FloatArray? {
            if (a == null) return b
            if (b == null) return a
            return FloatArray(12) { i ->
                val row = i / 3
                val col = i % 3
                a[row * 3] * b[col] + a[row * 3 + 1] * b[3 + col] + a[row * 3 + 2] * b[6 + col] + if (row == 3) b[9 + col] else 0f
            }
        }
    }
}
