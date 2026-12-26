package com.newexplorer.core

import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ArchiveTest {
    @get:Rule val temporary = TemporaryFolder()
    private val out by lazy { temporary.local("out") }

    private fun make(name: String, vararg command: String): File {
        val folder = File(temporary.root, "in").apply { mkdirs() }
        File(folder, "sub/été").mkdirs()
        File(folder, "sub/été/data.bin").writeBytes(bytes(300_000))
        File(folder, "a.txt").writeText("hello")
        val file = File(temporary.root, name)
        val run = runCatching { ProcessBuilder(command.map { if (it == "OUT") file.path else it }).directory(folder).redirectErrorStream(true).start() }
        assumeTrue("${command[0]} isn't installed", run.isSuccess)
        val said = run.getOrThrow().inputStream.readBytes()
        assertEquals(String(said), 0, run.getOrThrow().waitFor())
        return file
    }

    private fun check(archive: ArchiveBackend): Unit = archive.use {
        assertEquals(listOf("a.txt", "sub"), it.names())
        assertEquals("hello", String(it.get("/a.txt")))
        val journal = Journal(File(temporary.root, "journal"))
        Transfer(journal, Meter(), ::never).run(listOf(Source(it, it.stat("/sub")!!)), out, "/", move = false)
        assertArrayEquals(bytes(300_000), out.get("/sub/été/data.bin"))
        assertThrows(ExplorerError::class.java) { it.delete("/a.txt") }
        assertThrows(ExplorerError::class.java) {
            Transfer(journal, Meter(), ::never).run(listOf(Source(it, it.stat("/a.txt")!!)), out, "/", move = true)
        }
    }

    @Test fun tar() = check(ArchiveBackend(make("x.tar", "tar", "cf", "OUT", "a.txt", "sub")))
    @Test fun tgz() = check(ArchiveBackend(make("x.tgz", "tar", "czf", "OUT", "a.txt", "sub")))
    @Test fun tarBz2() = check(ArchiveBackend(make("x.tar.bz2", "tar", "cjf", "OUT", "a.txt", "sub")))
    @Test fun tarXz() = check(ArchiveBackend(make("x.tar.xz", "tar", "cJf", "OUT", "a.txt", "sub")))
    @Test fun iso() = check(ArchiveBackend(make("x.iso", "genisoimage", "-quiet", "-J", "-R", "-o", "OUT", ".")))
    @Test fun isoJolietOnly() = check(ArchiveBackend(make("x.iso", "genisoimage", "-quiet", "-input-charset", "utf-8", "-J", "-o", "OUT", ".")))

    @Test fun zipMadeByTheApp() {
        val from = temporary.local("from")
        from.makeFolder("/sub")
        from.makeFolder("/sub/été")
        from.makeFolder("/sub/leer")
        from.put("/sub/été/data.bin", bytes(300_000))
        from.put("/a.txt", "hello".toByteArray())
        val file = File(temporary.root, "made.zip")
        ArchiveBackend.compress(from.list("/").map { Source(from, it) }, file, Meter())
        java.util.zip.ZipFile(file).use { assertEquals("hello", String(it.getInputStream(it.getEntry("a.txt")).readBytes())) }
        check(ArchiveBackend(file))
        assertTrue(out.stat("/sub/leer")!!.isFolder)
    }

    @Test fun zipWithPassword() {
        for (method in listOf(EncryptionMethod.AES, EncryptionMethod.ZIP_STANDARD)) {
            val file = File(temporary.root, "$method.zip")
            ZipFile(file, "pässword".toCharArray()).use { zip ->
                val settings = ZipParameters().apply {
                    isEncryptFiles = true
                    encryptionMethod = method
                    fileNameInZip = "a.txt"
                }
                zip.addStream("hello".toByteArray().inputStream(), settings)
            }
            assertEquals(false, assertThrows(PasswordNeeded::class.java) { ArchiveBackend(file) }.wrong)
            assertEquals(true, assertThrows(PasswordNeeded::class.java) { ArchiveBackend(file, "other") }.wrong)
            ArchiveBackend(file, "pässword").use { assertEquals("hello", String(it.get("/a.txt"))) }
        }
    }

    @Test fun sevenZip() {
        for (password in listOf(null, "secret")) {
            val file = File(temporary.root, "$password.7z")
            SevenZOutputFile(file, password?.toCharArray()).use { archive ->
                for ((name, data) in listOf("a.txt" to "hello".toByteArray(), "sub/été/data.bin" to bytes(300_000))) {
                    val source = File(temporary.root, "s").apply { writeBytes(data) }
                    archive.putArchiveEntry(archive.createArchiveEntry(source, name))
                    archive.write(data)
                    archive.closeArchiveEntry()
                }
            }
            if (password != null) {
                assertEquals(false, assertThrows(PasswordNeeded::class.java) { ArchiveBackend(file) }.wrong)
                assertEquals(true, assertThrows(PasswordNeeded::class.java) { ArchiveBackend(file, "other") }.wrong)
                out.delete("/sub")
            }
            check(ArchiveBackend(file, password))
        }
    }

    @Test fun namesInAnArchiveStayInside() {
        val file = File(temporary.root, "evil.zip")
        ZipOutputStream(file.outputStream()).use { zip ->
            for (name in listOf("../up.txt", "ok/../../up.txt", "/abs.txt", "win\\dir\\x.txt", "a", "a/b", "good.txt")) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(1)
                zip.closeEntry()
            }
        }
        ArchiveBackend(file).use {
            assertEquals(listOf("a", "abs.txt", "good.txt", "win"), it.names())
            assertEquals(listOf("x.txt"), it.names("/win/dir"))
        }
    }

    @Test fun damagedArchivesSaySo() {
        for (name in listOf("x.zip", "x.7z", "x.rar", "x.tar", "x.iso", "x.tar.gz")) {
            val file = File(temporary.root, name).apply { writeBytes(bytes(90_000)) }
            assertThrows(name, ExplorerError::class.java) { ArchiveBackend(file).close() }
        }
        val zip = File(temporary.root, "cut.zip")
        ArchiveBackend.compress(listOf(Source(out.also { it.put("/f", bytes(50_000)) }, out.stat("/f")!!)), zip, Meter())
        zip.writeBytes(zip.readBytes().copyOf(20_000))
        assertThrows(ExplorerError::class.java) { ArchiveBackend(zip).close() }
    }
}
