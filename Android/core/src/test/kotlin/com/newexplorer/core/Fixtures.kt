package com.newexplorer.core

import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InputStream
import kotlin.random.Random

fun bytes(size: Int, seed: Int = 1) = Random(seed).nextBytes(size)

fun Backend.put(path: String, data: ByteArray) {
    write(path, data.inputStream(), data.size.toLong(), 1_700_000_000_000, Meter())
}

fun Backend.get(path: String): ByteArray = open(path).use { it.readBytes() }

fun Backend.names(path: String = "/") = list(path).map { it.name }.sorted()

fun TemporaryFolder.local(name: String) = LocalBackend(newFolder(name), name)

/** The repository, for the sample files of the iPhone app and Companion. */
val repository = File(System.getProperty("nx.repo") ?: "../..")

fun never(clash: Clash): Answer = throw AssertionError("Nobody should be asked about ${clash.existing.name}")

/** Runs [before] ahead of a step, to change things at the worst moment or to break off. */
class Meddling(private val real: Backend, private val before: (String, String) -> Unit) : Backend by real {
    override fun shown(path: String) = real.shown(path)
    override fun rename(from: String, to: String) {
        before("rename", from)
        real.rename(from, to)
    }

    override fun delete(path: String, meter: Meter) {
        before("delete", path)
        real.delete(path, meter)
    }

    override fun write(path: String, input: InputStream, size: Long?, modified: Long?, meter: Meter): String? {
        before("write", path)
        return real.write(path, input, size, modified, meter)
    }
}
