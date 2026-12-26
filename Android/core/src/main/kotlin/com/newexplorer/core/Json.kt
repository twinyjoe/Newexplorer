package com.newexplorer.core

/** Reads and writes the small JSON texts of Companion and of this app's own records. */
object Json {
    fun parse(text: String): Any? = Reader(text).document()

    @Suppress("UNCHECKED_CAST")
    fun obj(text: String): Map<String, Any?> =
        parse(text) as? Map<String, Any?> ?: throw ExplorerError("The answer couldn’t be read.")

    fun write(value: Any?): String = StringBuilder().also { put(it, value) }.toString()

    private fun put(out: StringBuilder, value: Any?) {
        when (value) {
            null, is Boolean, is Number -> out.append(value)
            is Map<*, *> -> {
                out.append('{')
                value.entries.forEachIndexed { index, (key, item) ->
                    if (index > 0) out.append(',')
                    put(out, key.toString())
                    out.append(':')
                    put(out, item)
                }
                out.append('}')
            }
            is Iterable<*> -> {
                out.append('[')
                value.forEachIndexed { index, item ->
                    if (index > 0) out.append(',')
                    put(out, item)
                }
                out.append(']')
            }
            else -> {
                out.append('"')
                for (c in value.toString()) when {
                    c == '"' || c == '\\' -> out.append('\\').append(c)
                    c < ' ' || c == '\u2028' || c == '\u2029' -> out.append(String.format("\\u%04x", c.code))
                    else -> out.append(c)
                }
                out.append('"')
            }
        }
    }

    private class Reader(private val text: String) {
        private var at = 0
        private var depth = 0

        fun document(): Any? {
            val value = value()
            space()
            if (at != text.length) fail()
            return value
        }

        private fun fail(): Nothing = throw ExplorerError("The answer couldn’t be read.")

        private fun space() {
            while (at < text.length && text[at] in " \t\r\n") at++
        }

        private fun peek(): Char = if (at < text.length) text[at] else fail()

        private fun take(c: Char) {
            if (peek() != c) fail()
            at++
        }

        private fun value(): Any? {
            space()
            return when (peek()) {
                '{' -> nested {
                    val out = LinkedHashMap<String, Any?>()
                    items('}') {
                        space()
                        val key = string()
                        space()
                        take(':')
                        out[key] = value()
                    }
                    out
                }
                '[' -> nested { ArrayList<Any?>().also { out -> items(']') { out.add(value()) } } }
                '"' -> string()
                't' -> word("true", true)
                'f' -> word("false", false)
                'n' -> word("null", null)
                else -> number()
            }
        }

        private fun <T> nested(body: () -> T): T {
            if (++depth > 64) fail()
            at++
            return body().also { depth-- }
        }

        private inline fun items(end: Char, item: () -> Unit) {
            space()
            if (peek() == end) {
                at++
                return
            }
            while (true) {
                item()
                space()
                if (peek() == end) break
                take(',')
            }
            at++
        }

        private fun word(word: String, value: Any?): Any? {
            if (!text.startsWith(word, at)) fail()
            at += word.length
            return value
        }

        private fun number(): Number {
            val start = at
            while (at < text.length && (text[at].isDigit() || text[at] in "+-.eE")) at++
            val word = text.substring(start, at)
            return word.toLongOrNull() ?: word.toDoubleOrNull() ?: fail()
        }

        private fun string(): String {
            take('"')
            val out = StringBuilder()
            while (true) {
                val c = peek()
                at++
                when (c) {
                    '"' -> return out.toString()
                    '\\' -> {
                        val e = peek()
                        at++
                        out.append(
                            when (e) {
                                'n' -> '\n'
                                't' -> '\t'
                                'r' -> '\r'
                                'b' -> '\b'
                                'f' -> '\u000c'
                                'u' -> {
                                    if (at + 4 > text.length) fail()
                                    at += 4
                                    (text.substring(at - 4, at).toIntOrNull(16) ?: fail()).toChar()
                                }
                                '"', '\\', '/' -> e
                                else -> fail()
                            },
                        )
                    }
                    else -> out.append(c)
                }
            }
        }
    }
}
