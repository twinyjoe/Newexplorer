package com.newexplorer.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CancellationException

class TransferTest {
    @get:Rule val temporary = TemporaryFolder()

    private val journalFile by lazy { File(temporary.root, "journal") }
    private val journal by lazy { Journal(journalFile) }
    private val a by lazy { temporary.local("a") }
    private val b by lazy { temporary.local("b") }

    /** A place on another drive: a rename between [a] and it isn't possible. */
    private fun away(real: Backend = b) = object : Backend by real {
        override val identity = "away"
        override fun shown(path: String) = real.shown(path)
    }

    private fun transfer(meter: Meter = Meter(), ask: (Clash) -> Answer = ::never) = Transfer(journal, meter, ask)

    private fun source(path: String, from: Backend = a) = Source(from, from.stat(path)!!)

    private fun nothingLeft(vararg places: Backend) {
        for (place in places) Tools.walk(object : Backend by place {
            override fun shown(path: String) = place.list(path)
        }, "/", Meter()) { assertTrue("${it.path} was left", !it.isWorking) }
        assertTrue(journal.open().isEmpty())
        assertEquals("", journalFile.takeIf { it.exists() }?.readText().orEmpty())
    }

    @Test fun copiesAFolderWithEverythingInIt() {
        a.makeFolder("/Trip")
        a.makeFolder("/Trip/empty")
        a.put("/Trip/été 1.jpg", bytes(700_000))
        a.put("/Trip/none.txt", ByteArray(0))
        val meter = Meter()
        val done = transfer(meter).run(listOf(source("/Trip")), b, "/", move = false)
        assertEquals(listOf("Trip"), done.names)
        assertEquals(listOf("empty", "none.txt", "été 1.jpg"), b.names("/Trip"))
        assertArrayEquals(bytes(700_000), b.get("/Trip/été 1.jpg"))
        assertEquals(1_700_000_000_000, b.stat("/Trip/été 1.jpg")!!.modified)
        assertEquals(700_000, meter.bytes)
        assertEquals(3, a.names("/Trip").size)
        nothingLeft(a, b)
    }

    @Test fun movesOnOneDriveByRenaming() {
        a.put("/x.bin", bytes(10))
        transfer().run(listOf(source("/x.bin")), b, "/", move = true)
        assertEquals(emptyList<String>(), a.names())
        assertEquals(listOf("x.bin"), b.names())
        nothingLeft(a, b)
    }

    @Test fun movesToAnotherDriveAndDeletesTheSourceLast() {
        a.makeFolder("/d")
        a.put("/d/x.bin", bytes(300_000))
        transfer().run(listOf(source("/d")), away(), "/", move = true)
        assertEquals(emptyList<String>(), a.names())
        assertArrayEquals(bytes(300_000), b.get("/d/x.bin"))
        nothingLeft(a, b)
    }

    @Test fun movingIntoItsOwnFolderChangesNothing() {
        a.put("/x", bytes(3))
        val outcome = transfer().run(listOf(source("/x")), a, "/", move = true)
        assertEquals(1, outcome.skipped.size)
        assertEquals(listOf("x"), a.names())
    }

    @Test fun aFolderNeverGoesIntoItself() {
        a.makeFolder("/d")
        a.makeFolder("/d/e")
        for (move in listOf(true, false)) for (target in listOf("/d", "/d/e")) {
            assertThrows(ExplorerError::class.java) { transfer().run(listOf(source("/d")), a, target, move) }
        }
        // The same folder seen from another starting point.
        val inside = LocalBackend(File(a.root, "d"), "d")
        assertThrows(ExplorerError::class.java) { transfer().run(listOf(source("/d")), inside, "/e", move = false) }
        assertEquals(listOf("e"), a.names("/d"))
        nothingLeft(a)
    }

    @Test fun keepBothSkipAndStop() {
        a.put("/x.txt", bytes(5, 1))
        b.put("/x.txt", bytes(5, 2))
        assertEquals(listOf("x 2.txt"), transfer { Answer(Choice.KEEP_BOTH) }.run(listOf(source("/x.txt")), b, "/", false).names)
        assertEquals(0, transfer { Answer(Choice.SKIP) }.run(listOf(source("/x.txt")), b, "/", false).names.size)
        assertThrows(TransferStopped::class.java) { transfer { Answer(Choice.STOP) }.run(listOf(source("/x.txt")), b, "/", false) }
        assertArrayEquals(bytes(5, 2), b.get("/x.txt"))
        assertEquals(listOf("x 2.txt", "x.txt"), b.names())
        nothingLeft(a, b)
    }

    @Test fun aCopyBesideItselfCanOnlyKeepBoth() {
        a.put("/x.txt", bytes(5))
        var why: String? = null
        val done = transfer {
            why = it.whyNotReplace
            Answer(Choice.KEEP_BOTH)
        }.run(listOf(source("/x.txt")), a, "/", false)
        assertEquals("This is the same item.", why)
        assertEquals(listOf("x 2.txt"), done.names)
        assertThrows(ExplorerError::class.java) { transfer { Answer(Choice.REPLACE) }.run(listOf(source("/x.txt")), a, "/", false) }
        assertArrayEquals(bytes(5), a.get("/x.txt"))
    }

    @Test fun replaces() {
        for (move in listOf(false, true)) for (to in listOf(b, away())) {
            a.put("/x.txt", bytes(50, 1))
            if (b.stat("/x.txt") == null) b.put("/x.txt", bytes(60, 2))
            transfer { Answer(Choice.REPLACE) }.run(listOf(source("/x.txt")), to, "/", move)
            assertArrayEquals(bytes(50, 1), b.get("/x.txt"))
            assertEquals(!move, a.stat("/x.txt") != null)
            a.delete("/x.txt")
        }
        nothingLeft(a, b)
    }

    @Test fun aFileNeverReplacesAFolder() {
        a.put("/x", bytes(5))
        b.makeFolder("/x")
        b.put("/x/keep", bytes(5))
        assertThrows(ExplorerError::class.java) { transfer { Answer(Choice.REPLACE) }.run(listOf(source("/x")), b, "/", false) }
        assertEquals(listOf("keep"), b.names("/x"))
    }

    @Test fun aFileThatChangedDuringTheQuestionIsKept() {
        a.put("/x.txt", bytes(50, 1))
        b.put("/x.txt", bytes(60, 2))
        assertThrows(ExplorerError::class.java) {
            transfer {
                File(b.root, "x.txt").writeText("edited meanwhile")
                Answer(Choice.REPLACE)
            }.run(listOf(source("/x.txt")), b, "/", move = true)
        }
        assertEquals("edited meanwhile", String(b.get("/x.txt")))
        assertArrayEquals(bytes(50, 1), a.get("/x.txt"))
        nothingLeft(a, b)
    }

    @Test fun replaceAllHoldsOnlyForWhatWasThereWhenItWasChosen() {
        for (name in listOf("1", "2", "3")) {
            a.put("/$name", bytes(9, 1))
            b.put("/$name", bytes(8, 2))
        }
        val asked = ArrayList<String>()
        val transfer = transfer {
            asked += it.existing.name
            if (it.existing.name == "1") {
                File(b.root, "3").writeText("edited meanwhile")
                Answer(Choice.REPLACE, forAll = true)
            } else {
                Answer(Choice.SKIP)
            }
        }
        transfer.run(listOf("/1", "/2", "/3").map { source(it) }, b, "/", false)
        assertEquals(listOf("1", "3"), asked)
        assertArrayEquals(bytes(9, 1), b.get("/2"))
        assertEquals("edited meanwhile", String(b.get("/3")))
    }

    @Test fun aNameThatAppearsMeanwhileIsNotReplaced() {
        a.put("/x", bytes(5, 1))
        val busy = Meddling(b) { step, _ -> if (step == "write") File(b.root, "x").writeText("other") }
        assertThrows(ExplorerError::class.java) { transfer().run(listOf(source("/x")), busy, "/", false) }
        assertEquals("other", String(b.get("/x")))
        nothingLeft(a, b)
    }

    @Test fun cancelLeavesNothingBehind() {
        a.put("/big", bytes(3_000_000))
        b.put("/big", bytes(10))
        val meter = Meter()
        val slow = object : Backend by a {
            override val identity = "elsewhere"
            override fun open(path: String, offset: Long) = object : java.io.FilterInputStream(a.open(path, offset)) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (meter.bytes > 500_000) meter.cancel()
                    return super.read(b, off, len)
                }
            }
        }
        assertThrows(CancellationException::class.java) {
            transfer(meter) { Answer(Choice.REPLACE) }.run(listOf(Source(slow, a.stat("/big")!!)), b, "/", move = true)
        }
        assertArrayEquals(bytes(10), b.get("/big"))
        assertArrayEquals(bytes(3_000_000), a.get("/big"))
        nothingLeft(a, b)
    }

    @Test fun aSourceThatChangesDuringTheCopyIsRefused() {
        a.put("/x", bytes(600_000))
        val source = object : Backend by a {
            override val identity = "elsewhere"
            override fun open(path: String, offset: Long) = a.open(path, offset).also { File(a.root, "x").appendText("more") }
        }
        assertThrows(ExplorerError::class.java) { transfer().run(listOf(Source(source, a.stat("/x")!!)), b, "/", true) }
        assertEquals(emptyList<String>(), b.names())
        assertEquals(600_004L, a.stat("/x")!!.size)
        nothingLeft(a, b)
    }

    @Test fun aMoveKeepsASourceThatChangedAfterTheCopy() {
        a.makeFolder("/d")
        a.put("/d/x", bytes(10))
        val to = Meddling(away()) { step, _ -> if (step == "rename") a.put("/d/new", bytes(3)) }
        val problem = assertThrows(ExplorerError::class.java) { transfer().run(listOf(source("/d")), to, "/", true) }
        assertTrue(problem.message!!.contains("original changed"))
        assertEquals(listOf("new", "x"), a.names("/d"))
        assertEquals(listOf("x"), b.names("/d"))
    }

    @Test fun damagedBytesAreNoticedBeforeAMoveDeletesAnything() {
        a.put("/x", bytes(1000))
        val bad = object : Backend by b {
            override val identity = "away"
            override fun write(path: String, input: java.io.InputStream, size: Long?, modified: Long?, meter: Meter): String? {
                val data = input.readBytes()
                data[500] = (data[500] + 1).toByte()
                b.write(path, data.inputStream(), size, modified, meter)
                return null
            }
        }
        assertThrows(ExplorerError::class.java) { transfer().run(listOf(source("/x")), bad, "/", true) }
        assertEquals(emptyList<String>(), b.names())
        assertArrayEquals(bytes(1000), a.get("/x"))
        nothingLeft(a, b)
    }

    @Test fun aFailedReplacePutsTheOldVersionBack() {
        a.put("/x", bytes(5, 1))
        b.put("/x", bytes(6, 2))
        val broken = Meddling(b) { step, path -> if (step == "rename" && "put-" in path) throw ExplorerError("The drive is gone.") }
        assertThrows(ExplorerError::class.java) { transfer { Answer(Choice.REPLACE) }.run(listOf(source("/x")), broken, "/", false) }
        assertArrayEquals(bytes(6, 2), b.get("/x"))
        nothingLeft(a, b)
    }

    /** Stops as a crash would: no cleaning up happens, and the next launch reads the journal from the disk. */
    private class Crash : Error()

    private fun crashAt(wanted: (String, String) -> Boolean): Journal {
        val crashing = object : Backend by b {
            var dead = false
            fun step(name: String, path: String) {
                if (wanted(name, path)) dead = true
                if (dead) throw Crash()
            }
            override fun stat(path: String): Entry? { step("stat", path); return b.stat(path) }
            override fun rename(from: String, to: String) { step("rename", from); b.rename(from, to) }
            override fun delete(path: String, meter: Meter) { step("delete", path); b.delete(path, meter) }
        }
        // The very last step, deleting the old version, doesn't stop the copy when it fails.
        runCatching { transfer { Answer(Choice.REPLACE) }.run(listOf(source("/x")), crashing, "/", false) }
            .onFailure { assertTrue(it.toString(), it is Crash) }
        assertTrue(crashing.dead)
        return Journal(journalFile)
    }

    @Test fun aRelaunchCleansUpAfterACrash() {
        val whole = LocalBackend(File("/"), "")
        a.put("/x", bytes(5, 1))
        // While the copy was being written.
        b.put("/x", bytes(6, 2))
        val first = crashAt { step, path -> step == "stat" && "put-" in path }
        assertEquals(1, first.open().size)
        assertEquals(2, b.names().size)
        first.recover(whole)
        assertEquals(listOf("x"), b.names())
        assertArrayEquals(bytes(6, 2), b.get("/x"))
        assertTrue(Journal(journalFile).open().isEmpty())
    }

    @Test fun aRelaunchRestoresTheOldVersionWhenTheNewOneNeverCame() {
        a.put("/x", bytes(5, 1))
        b.put("/x", bytes(6, 2))
        val next = crashAt { step, path -> step == "rename" && "put-" in path }
        assertNull(b.stat("/x"))
        next.recover(LocalBackend(File("/"), ""))
        assertArrayEquals(bytes(6, 2), b.get("/x"))
        assertEquals(listOf("x"), b.names())
    }

    @Test fun aRelaunchRemovesTheOldVersionOnceTheNewOneIsIn() {
        a.put("/x", bytes(5, 1))
        b.put("/x", bytes(6, 2))
        val next = crashAt { step, path -> step == "delete" && "old-" in path }
        next.recover(LocalBackend(File("/"), ""))
        assertArrayEquals(bytes(5, 1), b.get("/x"))
        assertEquals(listOf("x"), b.names())
    }

    @Test fun aRelaunchNeverTouchesHiddenItemsItDidNotNote() {
        b.put("/.NX-put-somebody", bytes(4))
        journal.recover(LocalBackend(File("/"), ""))
        assertEquals(listOf(".NX-put-somebody"), b.names())
        assertEquals(emptyList<Entry>(), b.shown("/"))
    }

    @Test fun aMoveNeverDeletesAnUnfinishedCopy() {
        a.makeFolder("/d")
        a.put("/d/.NX-old-1", bytes(4))
        assertThrows(ExplorerError::class.java) { transfer().run(listOf(source("/d")), away(), "/", true) }
        assertEquals(listOf(".NX-old-1"), a.names("/d"))
        assertEquals(emptyList<String>(), b.names())
    }

    @Test fun namesThatWindowsRefusesAreChanged() {
        assertEquals("a_b_.txt", Names.portable("a:b?.txt"))
        assertEquals("_con.txt", Names.portable("con.txt"))
        assertEquals("x", Names.portable("x. "))
        for (bad in listOf("", "..", "a/b", ".NX-x")) assertThrows(ExplorerError::class.java) { Names.check(bad) }
        assertEquals("a.tar 2.gz", Names.unique("a.tar.gz", false) { it == "a.tar.gz" })
        assertEquals("v1.5 3", Names.unique("v1.5", true) { it in listOf("v1.5", "v1.5 2") })
        assertEquals(".env 2", Names.unique(".env", false) { it == ".env" })
    }

    @Test fun pathsCannotLeaveTheirFolder() {
        assertThrows(ExplorerError::class.java) { a.file("/../b") }
        assertThrows(ExplorerError::class.java) { a.delete("/") }
    }

    @Test fun deletingALinkKeepsWhatItPointsTo() {
        b.put("/keep", bytes(4))
        a.makeFolder("/d")
        java.nio.file.Files.createSymbolicLink(File(a.root, "d/link").toPath(), b.root.toPath())
        a.delete("/d")
        assertEquals(listOf("keep"), b.names())
        assertEquals(emptyList<String>(), a.names())
    }
}
