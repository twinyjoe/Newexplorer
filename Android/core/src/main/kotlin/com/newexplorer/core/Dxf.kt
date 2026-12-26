package com.newexplorer.core

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** A drawing seen from above. [Shape.points] are x and y in turn, with y up. */
class Drawing(val shapes: List<Shape>, val words: List<Words>, val units: String?, val layers: List<String>, val skipped: Set<String>) {
    /** @param color 0xRRGGBB, or -1 for black on white and white on black */
    class Shape(val points: FloatArray, val closed: Boolean, val filled: Boolean, val color: Int, val layer: String)
    class Words(val text: String, val x: Float, val y: Float, val height: Float, val angle: Float, val color: Int, val layer: String, val align: Int)

    /** Left, bottom, right, top. */
    val bounds: FloatArray by lazy {
        val b = floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
        fun add(x: Float, y: Float) {
            b[0] = minOf(b[0], x)
            b[1] = minOf(b[1], y)
            b[2] = maxOf(b[2], x)
            b[3] = maxOf(b[3], y)
        }
        for (s in shapes) for (i in 0 until s.points.size / 2) add(s.points[2 * i], s.points[2 * i + 1])
        for (w in words) {
            add(w.x, w.y)
            add(w.x, w.y + w.height)
        }
        if (b[0] > b[2]) floatArrayOf(0f, 0f, 1f, 1f) else b
    }
}

/** Reads DXF, as text and as binary. No DWG, 3D solids, or layouts. */
object Dxf {
    private const val MOST_SHAPES = 400_000

    private class Tag(val code: Int, val value: String)
    private class Entity(val kind: String, val tags: List<Tag>, val parts: ArrayList<Entity> = ArrayList()) {
        fun text(code: Int) = tags.firstOrNull { it.code == code }?.value
        fun number(code: Int, or: Double = 0.0) = text(code)?.trim()?.toDoubleOrNull() ?: or
        fun all(code: Int) = tags.filter { it.code == code }.mapNotNull { it.value.trim().toDoubleOrNull() }
    }
    private class Block(val x: Double, val y: Double, val entities: List<Entity>)
    private class Layer(val color: Int, val hidden: Boolean)

    /** Turns, scales and moves a block to where it is used. */
    private class Place(val a: Double, val b: Double, val c: Double, val d: Double, val x: Double, val y: Double) {
        fun x(px: Double, py: Double) = a * px + c * py + x
        fun y(px: Double, py: Double) = b * px + d * py + y
        fun then(o: Place) = Place(o.a * a + o.c * b, o.b * a + o.d * b, o.a * c + o.c * d, o.b * c + o.d * d, o.x(x, y), o.y(x, y))
        val scale get() = hypot(c, d)
        val angle get() = Math.toDegrees(kotlin.math.atan2(b, a))
    }

    fun read(file: File, meter: Meter = Meter()): Drawing {
        if (file.length() > 200_000_000) throw ExplorerError("This drawing is larger than 200 MB.")
        return try {
            parse(file.readBytes(), meter)
        } catch (e: ExplorerError) {
            throw e
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw ExplorerError("This drawing is damaged or incomplete.", e)
        }
    }

    fun parse(data: ByteArray, meter: Meter = Meter()): Drawing {
        val tags = if (String(data, 0, minOf(22, data.size), Charsets.US_ASCII).startsWith("AutoCAD Binary DXF")) binary(data) else text(data)
        if (tags.none { it.code == 0 && it.value == "SECTION" }) throw ExplorerError("This isn’t a DXF drawing.")
        return Reader(tags, meter).drawing()
    }

    private fun text(data: ByteArray): List<Tag> {
        val head = String(data, 0, minOf(data.size, 20_000), Charsets.ISO_8859_1)
        // Files from before AutoCAD 2007 use the letters of their own Windows.
        val old = Regex("AC10(0\\d|1[0-8])").containsMatchIn(head)
        val lines = String(data, if (old) charset("windows-1252") else Charsets.UTF_8).removePrefix("\uFEFF").lineSequence().iterator()
        val out = ArrayList<Tag>()
        while (lines.hasNext()) {
            val word = lines.next().trim()
            val code = word.toIntOrNull() ?: if (word.isEmpty() && !lines.hasNext()) break else throw ExplorerError("This isn’t a DXF drawing.")
            if (!lines.hasNext()) break
            val value = lines.next()
            if (code != 999) out += Tag(code, if (code == 1 || code == 3) value else value.trim())
        }
        return out
    }

    private fun binary(data: ByteArray): List<Tag> {
        val buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        buffer.position(22)
        // The oldest binary files have codes of one byte. Later ones start with a two-byte 0, so the second byte tells.
        val short = data.size > 23 && data[23].toInt() != 0
        val out = ArrayList<Tag>()
        while (buffer.remaining() > 1) {
            var code = if (short) buffer.get().toInt() and 255 else buffer.short.toInt()
            if (short && code == 255) code = buffer.short.toInt()
            val value = when (code) {
                in 10..59, in 110..149, in 210..239, in 460..469, in 1010..1059 -> buffer.double.toString()
                in 60..79, in 170..179, in 270..289, in 370..389, in 400..409, in 1060..1070 -> buffer.short.toString()
                in 90..99, in 420..429, in 440..459, 1071 -> buffer.int.toString()
                in 160..169 -> buffer.long.toString()
                in 290..299 -> buffer.get().toString()
                in 310..319, 1004 -> {
                    buffer.position(buffer.position() + 1 + (buffer.get(buffer.position()).toInt() and 255))
                    ""
                }
                else -> {
                    val start = buffer.position()
                    while (buffer.get().toInt() != 0) Unit
                    String(data, start, buffer.position() - start - 1, Charsets.UTF_8)
                }
            }
            out += Tag(code, value)
        }
        return out
    }

    private class Reader(private val tags: List<Tag>, private val meter: Meter) {
        private val shapes = ArrayList<Drawing.Shape>()
        private val words = ArrayList<Drawing.Words>()
        private val layers = LinkedHashMap<String, Layer>()
        private val blocks = HashMap<String, Block>()
        private val skipped = sortedSetOf<String>()
        private var units: String? = null
        private val top = Place(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)

        fun drawing(): Drawing {
            var i = 0
            var main = emptyList<Entity>()
            while (i < tags.size) {
                if (tags[i].code != 0 || tags[i].value != "SECTION" || i + 1 >= tags.size) {
                    i++
                    continue
                }
                val name = tags[i + 1].value
                val start = i + 2
                var end = start
                while (end < tags.size && !(tags[end].code == 0 && tags[end].value == "ENDSEC")) end++
                when (name) {
                    "HEADER" -> header(start, end)
                    "TABLES" -> entities(start, end).filter { it.kind == "LAYER" }.forEach { layer(it) }
                    "BLOCKS" -> blocks(entities(start, end))
                    "ENTITIES" -> main = group(entities(start, end))
                }
                i = end
            }
            main.filter { it.number(67) != 1.0 }.forEach { draw(it, top, "0", 7, 0) }
            if (shapes.isEmpty() && words.isEmpty()) throw ExplorerError("This drawing is empty or holds only 3D solids, which can’t be shown.")
            return Drawing(shapes, words, units, layers.keys.toList(), skipped)
        }

        private fun header(start: Int, end: Int) {
            for (i in start until end - 1) if (tags[i].code == 9 && tags[i].value == "\$INSUNITS") {
                units = mapOf(1 to "in", 2 to "ft", 4 to "mm", 5 to "cm", 6 to "m")[tags[i + 1].value.trim().toIntOrNull()]
            }
        }

        private fun entities(start: Int, end: Int): List<Entity> {
            val out = ArrayList<Entity>()
            var i = start
            while (i < end) {
                if (tags[i].code != 0) {
                    i++
                    continue
                }
                var next = i + 1
                while (next < end && tags[next].code != 0) next++
                out += Entity(tags[i].value, tags.subList(i + 1, next))
                i = next
            }
            return out
        }

        /** Puts the corners of an old polyline and the attributes of a block into what they belong to. */
        private fun group(flat: List<Entity>): List<Entity> {
            val out = ArrayList<Entity>()
            var open: Entity? = null
            for (entity in flat) when {
                entity.kind == "SEQEND" -> open = null
                open != null && (entity.kind == "VERTEX" || entity.kind == "ATTRIB") -> open.parts += entity
                else -> {
                    out += entity
                    open = if (entity.kind == "POLYLINE" || entity.kind == "INSERT" && entity.number(66) == 1.0) entity else null
                }
            }
            return out
        }

        private fun layer(entity: Entity) {
            val color = entity.number(62, 7.0).toInt()
            val flags = entity.number(70).toInt()
            layers[entity.text(2) ?: return] = Layer(entity.text(420)?.trim()?.toIntOrNull() ?: aci(abs(color)), color < 0 || flags and 1 != 0)
        }

        private fun blocks(flat: List<Entity>) {
            var head: Entity? = null
            val body = ArrayList<Entity>()
            for (entity in flat) when (entity.kind) {
                "BLOCK" -> {
                    head = entity
                    body.clear()
                }
                "ENDBLK" -> {
                    head?.let { blocks[(it.text(2) ?: "").uppercase()] = Block(it.number(10), it.number(20), group(body.toList())) }
                    head = null
                }
                else -> if (head != null) body += entity
            }
        }

        private fun draw(e: Entity, at: Place, parentLayer: String, parentColor: Int, depth: Int) {
            if (shapes.size + words.size > MOST_SHAPES) throw ExplorerError("This drawing has too many parts to show.")
            if ((shapes.size and 1023) == 0) meter.check()
            if (e.number(60) == 1.0) return
            // In a block, layer 0 means the layer of the place where the block is used.
            val layer = (e.text(8) ?: "0").let { if (it == "0" && depth > 0) parentLayer else it }
            if (layers[layer]?.hidden == true) return
            val number = e.number(62, 256.0).toInt()
            val color = e.text(420)?.trim()?.toIntOrNull() ?: when (number) {
                256 -> layers[layer]?.color ?: -1
                0 -> parentColor
                else -> aci(abs(number))
            }
            // Seen from below, x runs the other way.
            val place = if (e.number(230, 1.0) < -0.99 && e.kind in flat) Place(-1.0, 0.0, 0.0, 1.0, 0.0, 0.0).then(at) else at

            fun shape(points: List<Double>, closed: Boolean = false, filled: Boolean = false) {
                if (points.size < 4) return
                val out = FloatArray(points.size)
                for (i in points.indices step 2) {
                    out[i] = place.x(points[i], points[i + 1]).toFloat()
                    out[i + 1] = place.y(points[i], points[i + 1]).toFloat()
                }
                if (out.all { it.isFinite() }) shapes += Drawing.Shape(out, closed, filled, color, layer)
            }

            when (e.kind) {
                "LINE" -> shape(listOf(e.number(10), e.number(20), e.number(11), e.number(21)))
                "POINT" -> shape(listOf(e.number(10), e.number(20), e.number(10), e.number(20)))
                "CIRCLE" -> shape(arc(e.number(10), e.number(20), e.number(40), 0.0, 2 * PI), closed = true)
                "ARC" -> {
                    val start = Math.toRadians(e.number(50))
                    var end = Math.toRadians(e.number(51))
                    while (end <= start) end += 2 * PI
                    shape(arc(e.number(10), e.number(20), e.number(40), start, end))
                }
                "ELLIPSE" -> {
                    val mx = e.number(11)
                    val my = e.number(21)
                    val ratio = e.number(40, 1.0)
                    val start = e.number(41)
                    var end = e.number(42, 2 * PI)
                    while (end <= start) end += 2 * PI
                    val steps = steps(hypot(mx, my), end - start)
                    shape((0..steps).flatMap {
                        val t = start + (end - start) * it / steps
                        listOf(e.number(10) + mx * cos(t) - my * ratio * sin(t), e.number(20) + my * cos(t) + mx * ratio * sin(t))
                    })
                }
                "LWPOLYLINE" -> {
                    val x = ArrayList<Double>()
                    val y = ArrayList<Double>()
                    val bulge = ArrayList<Double>()
                    for (tag in e.tags) when (tag.code) {
                        10 -> {
                            x += tag.value.toDouble()
                            bulge += 0.0
                        }
                        20 -> y += tag.value.toDouble()
                        42 -> if (bulge.isNotEmpty()) bulge[bulge.size - 1] = tag.value.toDouble()
                    }
                    val closed = e.number(70).toInt() and 1 != 0
                    shape(polyline(x, y, bulge, closed), closed)
                }
                "POLYLINE" -> polyline(e, ::shape)
                "SPLINE" -> spline(e)?.let { shape(it) }
                "SOLID", "TRACE" -> {
                    val third = listOf(e.number(12), e.number(22))
                    val fourth = listOf(e.number(13, third[0]), e.number(23, third[1]))
                    shape(listOf(e.number(10), e.number(20), e.number(11), e.number(21)) + fourth + third, closed = true, filled = true)
                }
                "3DFACE" -> shape((0..3).flatMap { listOf(e.number(10 + it), e.number(20 + it)) }, closed = true)
                "LEADER" -> shape(e.all(10).zip(e.all(20)).flatMap { listOf(it.first, it.second) })
                "HATCH" -> hatch(e, ::shape)
                "TEXT", "ATTRIB" -> if (e.kind == "TEXT" || e.number(70).toInt() and 1 == 0) {
                    val align = e.number(72).toInt()
                    val second = (align != 0 || e.number(73) != 0.0) && e.text(11) != null
                    words(plain(e.text(1).orEmpty()), if (second) e.number(11) else e.number(10), if (second) e.number(21) else e.number(20), e.number(40, 1.0), e.number(50), place, color, layer, if (align == 1 || align == 4) 1 else if (align == 2) 2 else 0)
                }
                "MTEXT" -> mtext(e, place, color, layer)
                "INSERT" -> insert(e, place, layer, color, depth)
                "DIMENSION", "ACAD_TABLE" -> blocks[(e.text(2) ?: "").uppercase()]?.let { block ->
                    if (depth < 16) block.entities.forEach { draw(it, at, layer, color, depth + 1) }
                }
                "ATTDEF", "VIEWPORT", "VERTEX", "SEQEND" -> Unit
                else -> skipped += e.kind
            }
        }

        private fun insert(e: Entity, at: Place, layer: String, color: Int, depth: Int) {
            val block = blocks[(e.text(2) ?: "").uppercase()] ?: return
            if (depth >= 16) return
            val angle = Math.toRadians(e.number(50))
            val sx = e.number(41, 1.0)
            val sy = e.number(42, 1.0)
            val columns = e.number(70, 1.0).toInt().coerceIn(1, 500)
            val rows = e.number(71, 1.0).toInt().coerceIn(1, 500)
            for (row in 0 until rows) for (column in 0 until columns) {
                val dx = column * e.number(44)
                val dy = row * e.number(45)
                val own = Place(
                    sx * cos(angle), sx * sin(angle), -sy * sin(angle), sy * cos(angle),
                    e.number(10) + dx * cos(angle) - dy * sin(angle), e.number(20) + dx * sin(angle) + dy * cos(angle),
                )
                val place = Place(1.0, 0.0, 0.0, 1.0, -block.x, -block.y).then(own).then(at)
                block.entities.forEach { draw(it, place, layer, color, depth + 1) }
            }
            e.parts.forEach { draw(it, at, layer, color, depth) }
        }

        private fun polyline(e: Entity, shape: (List<Double>, Boolean, Boolean) -> Unit) {
            val flags = e.number(70).toInt()
            if (flags and 64 != 0) {
                val points = e.parts.filter { it.number(70).toInt() and 64 != 0 }
                e.parts.filter { it.number(70).toInt() and (64 or 128) == 128 }.forEach { face ->
                    val corners = (71..74).map { abs(face.number(it).toInt()) }.filter { it in 1..points.size }.map { points[it - 1] }
                    shape(corners.flatMap { listOf(it.number(10), it.number(20)) }, true, false)
                }
                return
            }
            if (flags and 16 != 0) {
                val wide = e.number(71).toInt()
                val high = e.number(72).toInt()
                val points = e.parts.map { listOf(it.number(10), it.number(20)) }
                if (wide * high != points.size) return
                for (row in 0 until wide) shape((0 until high).flatMap { points[row * high + it] }, flags and 32 != 0, false)
                for (column in 0 until high) shape((0 until wide).flatMap { points[it * high + column] }, flags and 1 != 0, false)
                return
            }
            // The frame of a curve isn't part of the drawing.
            val points = e.parts.filter { it.number(70).toInt() and 16 == 0 }
            val closed = flags and 1 != 0
            shape(polyline(points.map { it.number(10) }, points.map { it.number(20) }, points.map { it.number(42) }, closed), closed, false)
        }

        private fun hatch(e: Entity, shape: (List<Double>, Boolean, Boolean) -> Unit) {
            val filled = e.number(70) == 1.0
            var i = e.tags.indexOfFirst { it.code == 91 }
            if (i < 0) return
            val loops = e.tags[i++].value.trim().toInt()
            fun next(code: Int): Double {
                while (e.tags[i].code != code) i++
                return e.tags[i++].value.trim().toDouble()
            }
            repeat(loops) {
                val points = ArrayList<Double>()
                if (next(92).toInt() and 2 != 0) {
                    val curved = next(72) == 1.0
                    next(73)
                    val count = next(93).toInt()
                    val x = ArrayList<Double>()
                    val y = ArrayList<Double>()
                    val bulge = ArrayList<Double>()
                    repeat(count) {
                        x += next(10)
                        y += next(20)
                        bulge += if (curved && e.tags.getOrNull(i)?.code == 42) next(42) else 0.0
                    }
                    points += polyline(x, y, bulge, true)
                } else {
                    repeat(next(93).toInt()) {
                        when (next(72).toInt()) {
                            1 -> points += listOf(next(10), next(20), next(11), next(21))
                            2 -> {
                                val cx = next(10)
                                val cy = next(20)
                                val r = next(40)
                                val start = Math.toRadians(next(50))
                                var end = Math.toRadians(next(51))
                                val left = next(73) == 1.0
                                if (end <= start) end += 2 * PI
                                points += if (left) arc(cx, cy, r, start, end) else arc(cx, cy, r, -start, -end)
                            }
                            3 -> {
                                val cx = next(10)
                                val cy = next(20)
                                val mx = next(11)
                                val my = next(21)
                                val ratio = next(40)
                                val start = Math.toRadians(next(50))
                                val end = Math.toRadians(next(51))
                                val sign = if (next(73) == 1.0) 1 else -1
                                for (step in 0..48) {
                                    val t = sign * (start + (end - start) * step / 48)
                                    points += listOf(cx + mx * cos(t) - my * ratio * sin(t), cy + my * cos(t) + mx * ratio * sin(t))
                                }
                            }
                            else -> {
                                next(94)
                                next(73)
                                next(74)
                                val knots = next(95).toInt()
                                val count = next(96).toInt()
                                repeat(knots) { next(40) }
                                repeat(count) { points += listOf(next(10), next(20)) }
                            }
                        }
                    }
                }
                shape(points, true, filled)
            }
        }

        private fun words(text: String, x: Double, y: Double, height: Double, angle: Double, at: Place, color: Int, layer: String, align: Int) {
            if (text.isBlank()) return
            words += Drawing.Words(text, at.x(x, y).toFloat(), at.y(x, y).toFloat(), (height * at.scale).toFloat(), (angle + at.angle).toFloat(), color, layer, align)
        }

        private fun mtext(e: Entity, at: Place, color: Int, layer: String) {
            val height = e.number(40, 1.0)
            val angle = if (e.text(11) != null && e.text(50) == null) Math.toDegrees(kotlin.math.atan2(e.number(21), e.number(11))) else e.number(50)
            val lines = plain(e.tags.filter { it.code == 3 || it.code == 1 }.joinToString("") { it.value }).split('\n')
            val step = height * 5 / 3 * e.number(44, 1.0)
            val anchor = e.number(71, 1.0).toInt().coerceIn(1, 9)
            val block = (lines.size - 1) * step + height
            val top = when ((anchor - 1) / 3) {
                0 -> 0.0
                1 -> block / 2
                else -> block
            }
            val turn = Math.toRadians(angle)
            lines.forEachIndexed { index, line ->
                val down = top - height - index * step
                words(line, e.number(10) - down * sin(turn), e.number(20) + down * cos(turn), height, angle, at, color, layer, (anchor - 1) % 3)
            }
        }

        private fun spline(e: Entity): List<Double>? {
            val x = e.all(10)
            val y = e.all(20)
            val knots = e.all(40)
            val degree = e.number(71, 3.0).toInt()
            val weights = e.all(41).takeIf { it.size == x.size }
            if (x.size != y.size || x.size <= degree || knots.size != x.size + degree + 1 || degree !in 1..11) {
                // Only the points it goes through.
                return e.all(11).zip(e.all(21)).flatMap { listOf(it.first, it.second) }.takeIf { it.size >= 4 }
            }
            val from = knots[degree]
            val to = knots[x.size]
            val steps = (x.size * 8).coerceIn(16, 2000)
            return (0..steps).flatMap { step ->
                val t = from + (to - from) * step / steps
                var span = degree
                while (span < x.size - 1 && t >= knots[span + 1]) span++
                val p = Array(degree + 1) {
                    val at = span - degree + it
                    val w = weights?.get(at) ?: 1.0
                    doubleArrayOf(x[at] * w, y[at] * w, w)
                }
                for (r in 1..degree) for (j in degree downTo r) {
                    val left = knots[j + span - degree]
                    val wide = knots[j + 1 + span - r] - left
                    val part = if (wide == 0.0) 0.0 else (t - left) / wide
                    for (k in 0..2) p[j][k] = (1 - part) * p[j - 1][k] + part * p[j][k]
                }
                listOf(p[degree][0] / p[degree][2], p[degree][1] / p[degree][2])
            }
        }
    }

    /** Entities whose points lie in their own plane, which can be seen from below. */
    private val flat = setOf("CIRCLE", "ARC", "LWPOLYLINE", "POLYLINE", "SOLID", "TRACE", "TEXT", "ATTRIB", "INSERT", "HATCH")

    private fun steps(radius: Double, sweep: Double) = ceil(abs(sweep) / (PI / 32)).toInt().coerceIn(4, 256).let { if (radius == 0.0) 4 else it }

    private fun arc(x: Double, y: Double, radius: Double, start: Double, end: Double): List<Double> {
        val steps = steps(radius, end - start)
        return (0..steps).flatMap {
            val t = start + (end - start) * it / steps
            listOf(x + radius * cos(t), y + radius * sin(t))
        }
    }

    /** A bulge bends the side after its corner: it is the tangent of a quarter of the arc's angle. */
    private fun polyline(x: List<Double>, y: List<Double>, bulge: List<Double>, closed: Boolean): List<Double> {
        val out = ArrayList<Double>()
        val count = minOf(x.size, y.size)
        for (i in 0 until count) {
            out += x[i]
            out += y[i]
            val next = (i + 1) % count
            val b = bulge.getOrElse(i) { 0.0 }
            if (b == 0.0 || i == count - 1 && !closed) continue
            val sweep = 4 * atan(b)
            val dx = x[next] - x[i]
            val dy = y[next] - y[i]
            val chord = hypot(dx, dy)
            if (chord == 0.0) continue
            val radius = chord / (2 * sin(sweep / 2))
            val height = radius * cos(sweep / 2)
            val cx = (x[i] + x[next]) / 2 - height * dy / chord
            val cy = (y[i] + y[next]) / 2 + height * dx / chord
            val start = kotlin.math.atan2(y[i] - cy, x[i] - cx)
            val steps = steps(radius, sweep)
            for (step in 1 until steps) {
                val t = start + sweep * step / steps
                out += cx + abs(radius) * cos(t)
                out += cy + abs(radius) * sin(t)
            }
        }
        return out
    }

    /** Takes the signs for fonts, colors and stacks out of a text. */
    internal fun plain(raw: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '%' && raw.startsWith("%%", i) && i + 2 < raw.length) {
                out.append(
                    when (raw[i + 2].lowercaseChar()) {
                        'c' -> "Ø"
                        'd' -> "°"
                        'p' -> "±"
                        '%' -> "%"
                        else -> ""
                    },
                )
                i += 3
            } else if (c == '\\' && i + 1 < raw.length) {
                val sign = raw[i + 1]
                i += 2
                when (sign) {
                    'P', 'X' -> out.append('\n')
                    '~' -> out.append(' ')
                    '\\', '{', '}' -> out.append(sign)
                    'U' -> if (raw.startsWith("+", i) && i + 5 <= raw.length) {
                        raw.substring(i + 1, i + 5).toIntOrNull(16)?.let { out.append(it.toChar()) }
                        i += 5
                    }
                    'S' -> {
                        val end = raw.indexOf(';', i).let { if (it < 0) raw.length else it }
                        out.append(raw.substring(i, end).replace('#', '/').replace('^', ' ').trim())
                        i = end + 1
                    }
                    'A', 'C', 'c', 'F', 'f', 'H', 'Q', 'T', 'W', 'p' -> i = raw.indexOf(';', i).let { if (it < 0) raw.length else it + 1 }
                }
            } else {
                if (c != '{' && c != '}') out.append(c)
                i++
            }
        }
        return out.toString()
    }

    /** AutoCAD's numbered colors: nine plain ones, 24 hues in ten shades each, then greys. */
    internal fun aci(number: Int): Int = when (number) {
        1 -> 0xFF0000
        2 -> 0xFFFF00
        3 -> 0x00FF00
        4 -> 0x00FFFF
        5 -> 0x0000FF
        6 -> 0xFF00FF
        8 -> 0x808080
        9 -> 0xC0C0C0
        in 10..249 -> {
            val hue = (number / 10 - 1) * 15.0
            val value = doubleArrayOf(1.0, 0.8, 0.6, 0.5, 0.3)[number % 10 / 2]
            val pale = if (number % 2 == 1) 0.5 else 0.0
            fun part(shift: Double): Int {
                val h = (hue + shift) % 360 / 60
                val full = (abs(h - 3) - 1).coerceIn(0.0, 1.0)
                return Math.round((full + (1 - full) * pale) * value * 255).toInt()
            }
            (part(0.0) shl 16) or (part(240.0) shl 8) or part(120.0)
        }
        in 250..255 -> intArrayOf(0x333333, 0x505050, 0x696969, 0x828282, 0xBEBEBE, 0xFFFFFF)[number - 250]
        else -> -1
    }
}
