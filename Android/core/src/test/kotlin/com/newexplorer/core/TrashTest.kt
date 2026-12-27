package com.newexplorer.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CancellationException

class TrashTest {
    @get:Rule val temporary = TemporaryFolder()
    private val phone by lazy { temporary.local("phone") }
    private val card by lazy { temporary.local("card") }
    private var card2: LocalBackend? = null
    private val trash by lazy { Trash { listOfNotNull(phone, card2 ?: card) } }
    private val journal by lazy { Journal(File(temporary.root, "journal")) }

    /** Everything on the drive, with what the app hides. */
    private fun everything(place: LocalBackend) = place.root.walkTopDown().filter { it.isFile }.map { it.relativeTo(place.root).path }.toList()

    @Test fun aFileGoesAndComesBackAsItWas() {
        phone.makeFolder("/Download")
        phone.put("/Download/a.txt", bytes(500))
        val before = phone.stat("/Download/a.txt")!!
        trash.put(phone.file("/Download/a.txt"), now = 77)
        assertEquals(emptyList<String>(), phone.names("/Download"))
        // No list and no search shows the trash.
        assertEquals(listOf("Download"), phone.shown("/").map { it.name })
        val item = trash.items().single()
        assertEquals("a.txt", item.entry.name)
        assertEquals("/Download/a.txt", item.from)
        assertEquals("phone/Download", item.home)
        assertEquals(77L, item.deleted)
        assertEquals(500L, trash.size())
        assertEquals("/Download/a.txt", trash.restore(item, journal))
        assertEquals(before, phone.stat("/Download/a.txt"))
        assertArrayEquals(bytes(500), phone.get("/Download/a.txt"))
        assertEquals(listOf("Download/a.txt"), everything(phone))
    }

    @Test fun aFolderKeepsEverythingInside() {
        phone.makeFolder("/Trip")
        phone.makeFolder("/Trip/Day 1")
        phone.put("/Trip/Day 1/x.jpg", bytes(300))
        phone.put("/Trip/.hidden", bytes(20))
        trash.put(phone.file("/Trip"))
        val item = trash.items().single()
        assertTrue(item.entry.isFolder)
        assertEquals(320L, item.entry.size)
        trash.restore(item, journal)
        assertEquals(listOf(".hidden", "Day 1"), phone.names("/Trip"))
        assertArrayEquals(bytes(300), phone.get("/Trip/Day 1/x.jpg"))
    }

    @Test fun twoWithOneNameStayApart() {
        phone.put("/a.txt", bytes(10, 1))
        trash.put(phone.file("/a.txt"), 1)
        phone.put("/a.txt", bytes(20, 2))
        trash.put(phone.file("/a.txt"), 2)
        assertEquals(listOf(20L, 10L), trash.items().map { it.entry.size })
        trash.items().reversed().forEach { trash.restore(it, journal) }
        assertArrayEquals(bytes(10, 1), phone.get("/a.txt"))
        assertArrayEquals(bytes(20, 2), phone.get("/a 2.txt"))
    }

    @Test fun neverReplacesWhatIsThereNow() {
        phone.makeFolder("/Trip")
        phone.put("/Trip/old", bytes(5))
        trash.put(phone.file("/Trip"))
        phone.makeFolder("/Trip")
        phone.put("/Trip/new", bytes(6))
        assertEquals("/Trip 2", trash.restore(trash.items().single(), journal))
        assertEquals(listOf("new"), phone.names("/Trip"))
        assertEquals(listOf("old"), phone.names("/Trip 2"))
    }

    @Test fun makesAFolderAgainThatIsGone() {
        phone.makeFolder("/a")
        phone.makeFolder("/a/b")
        phone.put("/a/b/c.txt", bytes(5))
        trash.put(phone.file("/a/b/c.txt"))
        phone.delete("/a")
        trash.restore(trash.items().single(), journal)
        assertArrayEquals(bytes(5), phone.get("/a/b/c.txt"))
    }

    @Test fun staysInTheTrashWhenItsFolderIsAFileNow() {
        phone.makeFolder("/a")
        phone.put("/a/c.txt", bytes(5))
        trash.put(phone.file("/a/c.txt"))
        phone.delete("/a")
        phone.put("/a", bytes(1))
        assertThrows(ExplorerError::class.java) { trash.restore(trash.items().single(), journal) }
        assertEquals(5L, trash.items().single().entry.size)
        assertArrayEquals(bytes(1), phone.get("/a"))
    }

    @Test fun eachDriveKeepsItsOwn() {
        phone.put("/p", bytes(1))
        card.put("/c", bytes(2))
        trash.put(phone.file("/p"))
        trash.put(card.file("/c"))
        assertEquals(setOf("phone", "card"), trash.items().map { it.home }.toSet())
        assertEquals(1, everything(card).count { it.endsWith("/c") })
        // The card is taken out and shows up at another place later.
        val moved = File(temporary.root, "elsewhere")
        assertTrue(card.root.renameTo(moved))
        assertEquals(listOf("p"), trash.items().map { it.entry.name })
        card2 = LocalBackend(moved, "card")
        trash.restore(trash.items().single { it.entry.name == "c" }, journal)
        assertArrayEquals(bytes(2), card2!!.get("/c"))
    }

    @Test fun whatIsOnNoDriveIsLeftAlone() {
        val other = temporary.local("phone2")
        other.put("/x", bytes(1))
        assertThrows(ExplorerError::class.java) { trash.put(other.file("/x")) }
        assertThrows(ExplorerError::class.java) { trash.put(phone.root) }
        assertThrows(ExplorerError::class.java) { trash.put(phone.file("/not there")) }
        assertEquals(listOf("x"), other.names())
        assertEquals(emptyList<String>(), everything(phone))
    }

    @Test fun aFileThatCantMoveStaysWhereItWas() {
        phone.put("/a.txt", bytes(9))
        // Something else has the name of the trash's folder.
        phone.root.resolve(".NX-trash").writeText("in the way")
        val failed = assertThrows(ExplorerError::class.java) { trash.put(phone.file("/a.txt")) }
        assertTrue(failed.message!!, "still where it was" in failed.message!!)
        assertArrayEquals(bytes(9), phone.get("/a.txt"))
        assertEquals(emptyList<Trash.Item>(), trash.items())
    }

    @Test fun anItemWithoutItsNoteIsShownAndComesBackToTheTop() {
        phone.makeFolder("/d")
        phone.put("/d/a.txt", bytes(4))
        trash.put(phone.file("/d/a.txt"))
        phone.root.resolve(".NX-trash").listFiles()!!.single { it.isFile }.writeText("{\"from")
        val item = trash.items().single()
        assertNull(item.from)
        assertNull(item.deleted)
        assertEquals("/a.txt", trash.restore(item, journal))
        assertArrayEquals(bytes(4), phone.get("/a.txt"))
    }

    @Test fun aForeignNoteCantLeadOutOfTheDrive() {
        for (from in listOf("/../card/a.txt", "/x/../../a.txt", "a.txt", "/.NX-old-1/a.txt", "/d/b.txt")) {
            phone.put("/a.txt", bytes(4))
            trash.put(phone.file("/a.txt"))
            phone.root.resolve(".NX-trash").listFiles()!!.single { it.isFile }.writeText(Json.write(mapOf("from" to from, "deleted" to 1L)))
            val item = trash.items().single()
            assertNull(from, item.from)
            trash.restore(item, journal)
            assertArrayEquals(bytes(4), phone.get("/a.txt"))
            phone.delete("/a.txt")
        }
        assertEquals(emptyList<String>(), everything(card))
    }

    @Test fun deletesForGoodOnlyWhatItIsAskedTo() {
        for (name in listOf("a", "b")) {
            phone.put("/$name", bytes(4))
            trash.put(phone.file("/$name"))
        }
        val (a, b) = trash.items().sortedBy { it.entry.name }
        trash.destroy(a)
        assertEquals(listOf("b"), trash.items().map { it.entry.name })
        trash.destroy(b)
        assertEquals(emptyList<String>(), everything(phone))
        phone.put("/keep", bytes(4))
        assertThrows(ExplorerError::class.java) { trash.destroy(Trash.Item(phone, phone.stat("/keep")!!, "/keep", 1)) }
        assertThrows(ExplorerError::class.java) { trash.restore(Trash.Item(phone, phone.stat("/keep")!!, "/keep", 1), journal) }
        assertEquals(listOf("keep"), everything(phone))
    }

    @Test fun aDeletionThatIsCancelledKeepsTheItemInTheTrash() {
        phone.makeFolder("/d")
        phone.put("/d/1", bytes(4))
        trash.put(phone.file("/d"))
        assertThrows(CancellationException::class.java) { trash.destroy(trash.items().single(), Meter().apply { cancel() }) }
        val item = trash.items().single()
        assertEquals("/d", item.from)
        trash.restore(item, journal)
        assertArrayEquals(bytes(4), phone.get("/d/1"))
    }

    @Test fun anEmptyTrashIsNoTrash() {
        assertEquals(0L, trash.size())
        assertFalse(phone.root.resolve(".NX-trash").exists())
    }

    @Test fun duplicatesGoWhereTheyAreSent() {
        phone.makeFolder("/d")
        phone.makeFolder("/.cache")
        for (path in listOf("/1", "/d/2", "/.cache/3")) phone.put(path, bytes(200))
        val group = Tools.duplicates(phone, "/", Meter()) { !it.name.startsWith(".") }.groups.single()
        assertEquals(listOf("/1", "/d/2"), group.files.map { it.path })
        assertEquals(listOf("/d/2"), Tools.deleteDuplicates(phone, group, setOf("/d/2"), Meter()) { trash.put(phone.file(it)) })
        assertEquals("/d/2", trash.items().single().from)
        assertArrayEquals(bytes(200), phone.get("/1"))
    }
}
