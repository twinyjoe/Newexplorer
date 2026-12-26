package com.newexplorer.core

import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * The moves of a print or a mill job.
 * @param lines six numbers for each move: from x, y, z to x, y, z. Working moves of all layers, one after another
 * @param travel the same for moves without material
 */
class Toolpath(val lines: FloatArray, val travel: FloatArray, val layers: List<Layer>, val notes: Map<String, String>) {
    /** Where a layer's moves end in [lines] and [travel], counted in moves. */
    data class Layer(val z: Float, val linesEnd: Int, val travelEnd: Int)
}

object GCode {
    private const val MOST_MOVES = 4_000_000
    private val kinds = setOf("gcode", "gco", "g", "nc", "cnc", "tap", "mpf")

    fun canOpen(name: String) = Names.extension(name) in kinds || name.lowercase().endsWith(".gcode.3mf")

    fun read(file: File, name: String = file.name, meter: Meter = Meter()): Toolpath {
        if (!name.lowercase().endsWith(".gcode.3mf")) return file.inputStream().use { parse(it, meter) }
        // A sliced Bambu file holds one G-code file for each plate. The first one is shown.
        ZipFile(file).use { zip ->
            val plate = zip.entries().asSequence().filter { it.name.endsWith(".gcode") }.minByOrNull { it.name }
                ?: throw ExplorerError("This file holds no sliced plate.")
            return zip.getInputStream(plate).use { parse(it, meter) }
        }
    }

    fun parse(input: InputStream, meter: Meter = Meter()): Toolpath {
        val lines = Floats()
        val travel = Floats()
        val layers = ArrayList<Toolpath.Layer>()
        val notes = LinkedHashMap<String, String>()
        var x = 0f
        var y = 0f
        var z = 0f
        var e = 0f
        var absolute = true
        var absoluteE = true
        var scale = 1f
        var printing = false
        var motion = 0
        var layerZ = Float.NaN
        var linesBefore = 0
        var travelBefore = 0

        fun endLayer() {
            if (!layerZ.isNaN() && lines.size > linesBefore) {
                layers += Toolpath.Layer(layerZ, lines.size / 6, travel.size / 6)
                linesBefore = lines.size
                travelBefore = travel.size
            }
        }

        fun line(works: Boolean, x2: Float, y2: Float, z2: Float) {
            val out = if (works) lines else travel
            out.add(x)
            out.add(y)
            out.add(z)
            out.add(x2)
            out.add(y2)
            out.add(z2)
            if (lines.size + travel.size > MOST_MOVES * 6) throw ExplorerError("This file has too many moves to show.")
            x = x2
            y = y2
            z = z2
        }

        val words = FloatArray(26)
        var number = 0
        input.bufferedReader(Charsets.ISO_8859_1).forEachLine { raw ->
            if (++number % 20_000 == 0) meter.check()
            val comment = raw.indexOf(';')
            if (comment >= 0) note(raw.substring(comment + 1), notes)
            val code = if (comment >= 0) raw.substring(0, comment) else raw
            var command = Float.NaN
            var letter = ' '
            var seen = 0
            var i = 0
            var depth = 0
            while (i < code.length) {
                val c = code[i].uppercaseChar()
                if (c == '(') depth++
                if (c == ')') depth--
                if (depth > 0 || c !in 'A'..'Z') {
                    i++
                    continue
                }
                var end = i + 1
                while (end < code.length && (code[end] in '0'..'9' || code[end] in "+-. ")) end++
                val value = code.substring(i + 1, end).replace(" ", "").toFloatOrNull()
                i = end
                if (value == null) continue
                if (c == 'G' || c == 'M') {
                    if (command.isNaN()) {
                        letter = c
                        command = value
                    }
                    when {
                        c == 'G' && value == 90f -> {
                            absolute = true
                            absoluteE = true
                        }
                        c == 'G' && value == 91f -> {
                            absolute = false
                            absoluteE = false
                        }
                        c == 'M' && value == 82f -> absoluteE = true
                        c == 'M' && value == 83f -> absoluteE = false
                        c == 'G' && value == 20f -> scale = 25.4f
                        c == 'G' && value == 21f -> scale = 1f
                        c == 'G' && value in 0f..3f && value % 1 == 0f -> motion = value.toInt()
                    }
                } else {
                    words[c - 'A'] = value
                    seen = seen or (1 shl (c - 'A'))
                }
            }
            fun has(c: Char) = seen and (1 shl (c - 'A')) != 0
            fun word(c: Char) = words[c - 'A']
            fun axis(c: Char, now: Float) = if (!has(c)) now else if (absolute) word(c) * scale else now + word(c) * scale
            if (letter == 'G' && command == 92f) {
                if (has('E')) e = word('E')
                if (has('X')) x = word('X') * scale
                if (has('Y')) y = word('Y') * scale
                if (has('Z')) z = word('Z') * scale
                return@forEachLine
            }
            if (letter == 'G' && command == 28f) {
                if (!has('X') && !has('Y') && !has('Z') || has('X')) x = 0f
                if (!has('X') && !has('Y') && !has('Z') || has('Y')) y = 0f
                if (!has('X') && !has('Y') && !has('Z') || has('Z')) z = 0f
                return@forEachLine
            }
            // Mills leave the G1 out on the lines that follow it.
            val moves = letter == 'G' && command in 0f..3f || command.isNaN()
            if (!moves || !(has('X') || has('Y') || has('Z') || has('E'))) return@forEachLine
            val push = if (!has('E')) 0f else if (absoluteE) word('E') - e else word('E')
            if (has('E')) {
                e = if (absoluteE) word('E') else e + word('E')
                if (push > 0) printing = true
            }
            val toX = axis('X', x)
            val toY = axis('Y', y)
            val toZ = axis('Z', z)
            // A printer works while it pushes material. A mill works with every G1, G2 and G3.
            val works = if (printing) push > 0 && (toX != x || toY != y) else motion > 0 && notes["flavor"] == null
            if (works && printing && (layerZ.isNaN() || abs(toZ - layerZ) > 0.001f)) {
                endLayer()
                layerZ = toZ
            }
            if (motion >= 2 && (has('I') || has('J') || has('R'))) {
                arc(x, y, toX, toY, motion == 2, if (has('R')) word('R') * scale else null, if (has('I')) word('I') * scale else 0f, if (has('J')) word('J') * scale else 0f, z, toZ) { a, b, c -> line(works, a, b, c) }
            } else if (toX != x || toY != y || toZ != z) {
                line(works, toX, toY, toZ)
            }
        }
        if (layerZ.isNaN()) layerZ = z
        endLayer()
        if (layers.isNotEmpty()) layers[layers.size - 1] = layers.last().copy(travelEnd = travel.size / 6)
        if (lines.size == 0) throw ExplorerError("This file holds no moves.")
        return Toolpath(lines.array(), travel.array(), layers, notes)
    }

    private fun arc(x: Float, y: Float, x2: Float, y2: Float, clockwise: Boolean, radius: Float?, i: Float, j: Float, z: Float, z2: Float, to: (Float, Float, Float) -> Unit) {
        var cx = x + i
        var cy = y + j
        if (radius != null) {
            val half = hypot(x2 - x, y2 - y) / 2
            val r = abs(radius)
            if (half == 0f || r < half * 0.999f) return to(x2, y2, z2)
            val height = kotlin.math.sqrt((r * r - half * half).coerceAtLeast(0f))
            val side = if (clockwise == radius > 0) -1 else 1
            cx = (x + x2) / 2 - side * height * (y2 - y) / (2 * half)
            cy = (y + y2) / 2 + side * height * (x2 - x) / (2 * half)
        }
        val r = hypot(x - cx, y - cy)
        val start = atan2(y - cy, x - cx)
        var sweep = atan2(y2 - cy, x2 - cx) - start
        val full = (2 * PI).toFloat()
        if (clockwise) while (sweep >= -1e-5f) sweep -= full else while (sweep <= 1e-5f) sweep += full
        val steps = ceil(abs(sweep) * maxOf(r, 1f).coerceAtMost(40f) / 2).toInt().coerceIn(2, 180)
        for (step in 1 until steps) {
            val part = step.toFloat() / steps
            to(cx + r * cos(start + sweep * part), cy + r * sin(start + sweep * part), z + (z2 - z) * part)
        }
        to(x2, y2, z2)
    }

    private fun note(comment: String, notes: MutableMap<String, String>) {
        if (notes.size > 40) return
        val text = comment.trim()
        fun take(key: String, vararg starts: String) {
            for (start in starts) if (text.startsWith(start, ignoreCase = true)) notes.putIfAbsent(key, text.drop(start.length).trim(' ', '=', ':'))
        }
        take("Time", "estimated printing time (normal mode)", "TIME:", "total estimated time", "model printing time:")
        take("Filament", "filament used [g]", "total filament used [g]", "Filament used", "total filament weight [g]")
        take("Slicer", "generated by", "Generated with", "Sliced by")
        if (notes.containsKey("Slicer") || text.startsWith("FLAVOR:")) notes.putIfAbsent("flavor", "printer")
    }
}
