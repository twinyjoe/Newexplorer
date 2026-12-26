package com.newexplorer.core

import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** A text as it is shown, with what is needed to save it the way it was. */
class TextFile(val text: String, private val charset: Charset, private val mark: ByteArray, private val windowsLines: Boolean, val cut: Boolean) {
    fun encode(edited: String): ByteArray {
        val lines = edited.replace("\r\n", "\n").let { if (windowsLines) it.replace("\n", "\r\n") else it }
        val encoder = charset.newEncoder().onUnmappableCharacter(CodingErrorAction.REPORT).onMalformedInput(CodingErrorAction.REPORT)
        val body = try {
            encoder.encode(java.nio.CharBuffer.wrap(lines))
        } catch (e: java.nio.charset.CharacterCodingException) {
            throw ExplorerError("This text has characters that its file format (${charset.name()}) can’t hold.", e)
        }
        return mark + ByteArray(body.remaining()).also { body.get(it) }
    }

    companion object {
        const val LIMIT = 10 shl 20
        const val PREVIEW = 2 shl 20

        /** Null when the bytes aren't text. */
        fun decode(data: ByteArray, cut: Boolean = false): TextFile? {
            fun starts(vararg head: Int) = data.size >= head.size && head.indices.all { data[it] == head[it].toByte() }
            val (charset, mark) = when {
                starts(0xEF, 0xBB, 0xBF) -> Charsets.UTF_8 to 3
                starts(0xFF, 0xFE) -> Charsets.UTF_16LE to 2
                starts(0xFE, 0xFF) -> Charsets.UTF_16BE to 2
                else -> null to 0
            }
            val body = data.copyOfRange(mark, data.size)
            if (charset == null && body.take(8192).any { it.toInt() == 0 }) return null
            val used = charset ?: if (strict(body, Charsets.UTF_8, cut) != null) Charsets.UTF_8 else charset("windows-1252")
            val raw = strict(body, used, cut) ?: String(body, used)
            val windows = "\r\n" in raw
            return TextFile(if (windows) raw.replace("\r\n", "\n") else raw, used, data.copyOf(mark), windows, cut)
        }

        private fun strict(data: ByteArray, charset: Charset, cut: Boolean): String? {
            // A text that was cut can end inside a character.
            for (less in 0..(if (cut) 3 else 0)) {
                if (less > data.size) break
                val decoder = charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                runCatching { return decoder.decode(ByteBuffer.wrap(data, 0, data.size - less)).toString() }
            }
            return null
        }

        private val extensions = (
            "txt text md markdown mdown mkd mkdn rst log cfg conf config ini toml yaml yml env properties json jsonl ndjson geojson " +
                "xml plist csv tsv gcode gco g nc cnc tap mpf sql sh bash zsh fish ps1 bat cmd py js mjs cjs ts tsx jsx swift c h cpp hpp " +
                "cc cxx m mm rs go java kt kts rb php lua pl r css scss less cmake gradle podspec html htm svg scad srt vtt"
            ).split(' ').toSet()
        private val names = setOf(
            "makefile", "dockerfile", "readme", "license", "copying", "authors", "changelog",
            ".gitignore", ".gitattributes", ".editorconfig", ".clang-format", ".env",
        )

        fun looksLikeText(name: String) = Names.extension(name) in extensions || name.lowercase() in names
    }
}

/** The parts of a Markdown text that the reader shows. */
sealed class MarkdownBlock {
    data class Heading(val level: Int, val text: List<Run>) : MarkdownBlock()
    data class Paragraph(val text: List<Run>) : MarkdownBlock()
    /** @param mark what stands before the item: "•", "3." or a box for a task */
    data class Item(val depth: Int, val mark: String, val text: List<Run>) : MarkdownBlock()
    data class Quote(val text: List<Run>) : MarkdownBlock()
    data class Code(val text: String) : MarkdownBlock()
    data class Table(val rows: List<List<List<Run>>>) : MarkdownBlock()
    object Rule : MarkdownBlock()

    data class Run(val text: String, val bold: Boolean = false, val italic: Boolean = false, val code: Boolean = false, val strike: Boolean = false, val link: String? = null)
}

object Markdown {
    private val heading = Regex("^ {0,3}(#{1,6})\\s+(.*?)\\s*#*\\s*$")
    private val rule = Regex("^ {0,3}([-*_])(\\s*\\1){2,}\\s*$")
    private val item = Regex("^(\\s*)([-*+]|\\d{1,9}[.)])\\s+(.*)$")
    private val task = Regex("^\\[([ xX])]\\s+(.*)$")
    private val fence = Regex("^ {0,3}(```+|~~~+).*$")
    private val divider = Regex("^\\s*\\|?\\s*:?-{1,}:?\\s*(\\|\\s*:?-{1,}:?\\s*)*\\|?\\s*$")

    fun parse(text: String): List<MarkdownBlock> {
        val out = ArrayList<MarkdownBlock>()
        val lines = text.replace("\r\n", "\n").split('\n')
        val open = ArrayList<String>()
        fun close() {
            if (open.isNotEmpty()) out += MarkdownBlock.Paragraph(runs(open.joinToString("\n") { it.trim() }))
            open.clear()
        }
        var i = 0
        while (i < lines.size) {
            val line = lines[i++]
            val mark = fence.find(line)?.groupValues?.get(1)
            when {
                mark != null -> {
                    close()
                    val code = ArrayList<String>()
                    while (i < lines.size && !lines[i].trim().let { it.startsWith(mark) && it.all { c -> c == mark[0] } }) code += lines[i++]
                    i++
                    out += MarkdownBlock.Code(code.joinToString("\n"))
                }
                line.isBlank() -> close()
                heading.matches(line) -> {
                    close()
                    val (marks, words) = heading.find(line)!!.destructured
                    out += MarkdownBlock.Heading(marks.length, runs(words))
                }
                rule.matches(line) -> {
                    close()
                    out += MarkdownBlock.Rule
                }
                line.trimStart().startsWith(">") -> {
                    close()
                    val quote = arrayListOf(line)
                    while (i < lines.size && lines[i].trimStart().startsWith(">")) quote += lines[i++]
                    out += MarkdownBlock.Quote(runs(quote.joinToString("\n") { it.trimStart().removePrefix(">").trim() }))
                }
                item.matches(line) -> {
                    close()
                    val (space, sign, words) = item.find(line)!!.destructured
                    val box = task.find(words)
                    val shown = when {
                        box != null -> if (box.groupValues[1] == " ") "☐" else "☑"
                        sign[0].isDigit() -> sign.dropLast(1) + "."
                        else -> "•"
                    }
                    var body = box?.groupValues?.get(2) ?: words
                    // Lines that belong to the item are indented further than its mark.
                    while (i < lines.size && lines[i].isNotBlank() && lines[i].length > space.length + 1 &&
                        lines[i].take(space.length + 2).isBlank() && !item.matches(lines[i]) && !fence.matches(lines[i])
                    ) body += "\n" + lines[i++].trim()
                    out += MarkdownBlock.Item(space.replace("\t", "    ").length / 2, shown, runs(body))
                }
                "|" in line && i < lines.size && "|" in lines[i] && divider.matches(lines[i]) && open.isEmpty() -> {
                    val rows = arrayListOf(cells(line))
                    i++
                    while (i < lines.size && "|" in lines[i] && lines[i].isNotBlank()) rows += cells(lines[i++])
                    out += MarkdownBlock.Table(rows)
                }
                else -> open += line
            }
        }
        close()
        return out
    }

    private fun cells(line: String) = line.trim().removePrefix("|").removeSuffix("|").replace("\\|", "\u0001").split('|')
        .map { runs(it.trim().replace('\u0001', '|')) }

    private val inline = Regex(
        "(?<!`)(`+)(?!`)(.+?)(?<!`)\\1(?!`)" + "|!?\\[([^\\[\\]]*)]\\(\\s*<?([^\\s)>]*)>?(?:\\s+\"[^\"]*\")?\\s*\\)" +
            "|\\*\\*(?=\\S)(.+?)(?<=\\S)\\*\\*|(?<!\\w)__(?=\\S)(.+?)(?<=\\S)__(?!\\w)|~~(?=\\S)(.+?)(?<=\\S)~~" +
            "|\\*(?=\\S)([^*]+?)(?<=\\S)\\*|(?<!\\w)_(?=\\S)([^_]+?)(?<=\\S)_(?!\\w)|<(https?://[^\\s>]+)>|\\\\([\\\\`*_{}\\[\\]()#+.!|~>-])",
        RegexOption.DOT_MATCHES_ALL,
    )

    internal fun runs(text: String, style: MarkdownBlock.Run = MarkdownBlock.Run(""), depth: Int = 0): List<MarkdownBlock.Run> {
        val out = ArrayList<MarkdownBlock.Run>()
        var at = 0
        fun plain(end: Int) {
            if (end > at) out += style.copy(text = text.substring(at, end))
        }
        fun inner(words: String, next: MarkdownBlock.Run) {
            if (depth > 8) out += next.copy(text = words) else out += runs(words, next, depth + 1)
        }
        for (match in inline.findAll(text)) {
            plain(match.range.first)
            at = match.range.last + 1
            val g = match.groups
            when {
                g[1] != null -> out += style.copy(text = g[2]!!.value.trim(), code = true)
                g[4] != null -> inner(g[3]!!.value.ifEmpty { g[4]!!.value }, style.copy(link = g[4]!!.value))
                g[5] != null -> inner(g[5]!!.value, style.copy(bold = true))
                g[6] != null -> inner(g[6]!!.value, style.copy(bold = true))
                g[7] != null -> inner(g[7]!!.value, style.copy(strike = true))
                g[8] != null -> inner(g[8]!!.value, style.copy(italic = true))
                g[9] != null -> inner(g[9]!!.value, style.copy(italic = true))
                g[10] != null -> out += style.copy(text = g[10]!!.value, link = g[10]!!.value)
                g[11] != null -> out += style.copy(text = g[11]!!.value)
            }
        }
        plain(text.length)
        return out
    }
}
