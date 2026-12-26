package com.newexplorer.core

import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

object Bytes {
    const val BUFFER = 256 * 1024

    fun hex(bytes: ByteArray): String {
        val digits = "0123456789abcdef"
        val out = StringBuilder(bytes.size * 2)
        for (b in bytes) out.append(digits[(b.toInt() shr 4) and 15]).append(digits[b.toInt() and 15])
        return out.toString()
    }

    /** Copies everything and returns the number of bytes. */
    fun pump(input: InputStream, output: OutputStream, meter: Meter): Long {
        val buffer = ByteArray(BUFFER)
        var total = 0L
        while (true) {
            meter.check()
            val count = input.read(buffer)
            if (count < 0) return total
            output.write(buffer, 0, count)
            total += count
            meter.add(count.toLong())
        }
    }

    /** The digests of a stream as lower-case hex, in the order of [algorithms]. */
    fun digests(input: InputStream, meter: Meter, vararg algorithms: String): List<String> {
        val all = algorithms.map { MessageDigest.getInstance(it) }
        val buffer = ByteArray(BUFFER)
        while (true) {
            meter.check()
            val count = input.read(buffer)
            if (count < 0) return all.map { hex(it.digest()) }
            all.forEach { it.update(buffer, 0, count) }
            meter.add(count.toLong())
        }
    }

    fun sha256(input: InputStream, meter: Meter = Meter()) = digests(input, meter, "SHA-256").single()

    /** At most [limit] bytes. Fails when there is more, so a broken file can't fill the memory. */
    fun readSome(input: InputStream, limit: Int, what: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return out.toByteArray()
            if (out.size() + count > limit) throw ExplorerError("$what is larger than ${size(limit.toLong())}.")
            out.write(buffer, 0, count)
        }
    }

    fun size(bytes: Long): String {
        if (bytes < 1000) return "$bytes B"
        var value = bytes / 1000.0
        for (unit in listOf("KB", "MB", "GB")) {
            if (value < 999.5) return format(value) + " " + unit
            value /= 1000
        }
        return format(value) + " TB"
    }

    private fun format(value: Double) =
        if (value >= 99.95) Math.round(value).toString() else String.format(java.util.Locale.ROOT, "%.1f", value).removeSuffix(".0")
}
