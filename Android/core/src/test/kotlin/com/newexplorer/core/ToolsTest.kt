package com.newexplorer.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ToolsTest {
    @get:Rule val temporary = TemporaryFolder()
    private val a by lazy { temporary.local("a") }
    private val b by lazy { temporary.local("b") }
    private val journal by lazy { Journal(File(temporary.root, "journal")) }

    @Test fun sortsNumbersAsNumbersAndFoldersFirst() {
        val names = listOf("img10.png", "IMG2.png", "img1.png", "z").map { Entry(it, "/$it", it == "z") }
        assertEquals(listOf("z", "img1.png", "IMG2.png", "img10.png"), Sort.apply(names, Sorting()).map { it.name })
        assertEquals(listOf("z", "img10.png", "IMG2.png", "img1.png"), Sort.apply(names, Sorting(SortKey.NAME, true)).map { it.name })
        assertTrue(Sort.names("file007", "file7") != 0)
    }

    @Test fun searchesSubfoldersWithoutHiddenWork() {
        a.makeFolder("/x")
        a.put("/x/Report.PDF", bytes(1))
        a.put("/x/.NX-put-report", bytes(1))
        val found = ArrayList<String>()
        Tools.search(a, "/", "report", Meter()) { found += it.path }
        assertEquals(listOf("/x/Report.PDF"), found)
        assertEquals(Measured(1, 1, 1), Tools.measure(a, a.list("/"), Meter()))
    }

    @Test fun findsDuplicatesByContent() {
        a.makeFolder("/d")
        a.put("/1", bytes(200_000))
        a.put("/d/2", bytes(200_000))
        a.put("/3", bytes(200_000, 2))
        // The same beginning, so only a whole read tells it apart.
        a.put("/4", bytes(200_000).also { it[199_999]++ })
        a.put("/5", bytes(9))
        a.put("/6", bytes(9))
        a.put("/empty1", ByteArray(0))
        a.put("/empty2", ByteArray(0))
        val groups = Tools.duplicates(a, "/", Meter()).groups
        assertEquals(listOf(listOf("/1", "/d/2"), listOf("/5", "/6")), groups.map { it.files.map(Entry::path) })
        assertEquals(200_000, groups[0].reclaimable)

        assertThrows(ExplorerError::class.java) { Tools.deleteDuplicates(a, groups[0], setOf("/1", "/d/2"), Meter()) }
        File(a.root, "6").writeText("changed!")
        assertEquals(emptyList<String>(), Tools.deleteDuplicates(a, groups[1], setOf("/6"), Meter()))
        assertThrows(ExplorerError::class.java) { Tools.deleteDuplicates(a, groups[1], setOf("/5"), Meter()) }
        assertEquals(listOf("/d/2"), Tools.deleteDuplicates(a, groups[0], setOf("/d/2"), Meter()))
        assertEquals(listOf("1", "3", "4", "5", "6", "d", "empty1", "empty2"), a.names())
    }

    @Test fun comparesFolders() {
        for (place in listOf(a, b)) place.makeFolder("/s")
        a.put("/s/same", bytes(5))
        b.put("/s/same", bytes(5))
        a.put("/edited", bytes(5, 1))
        b.put("/edited", bytes(5, 2))
        a.put("/left", bytes(1))
        b.put("/right", bytes(1))
        fun compare(contents: Boolean) = Tools.compare(a, "/", b, "/", contents, Meter()).associate { it.path to it.difference }
        assertEquals(Tools.Difference.DIFFERENT, compare(true)["edited"])
        assertEquals(Tools.Difference.SAME, compare(false)["edited"])
        assertEquals(Tools.Difference.SAME, compare(true)["s/same"])
        assertEquals(Tools.Difference.ONLY_LEFT, compare(true)["left"])
        assertEquals(Tools.Difference.ONLY_RIGHT, compare(true)["right"])
    }

    @Test fun renamesManyAndSwapsNames() {
        a.put("/a.txt", "a".toByteArray())
        a.put("/b.txt", "b".toByteArray())
        val rows = listOf(BatchRename.Row(a.stat("/a.txt")!!, "b.txt", null), BatchRename.Row(a.stat("/b.txt")!!, "a.txt", null))
        BatchRename().run(a, rows, journal)
        assertEquals("b", String(a.get("/a.txt")))
        assertEquals("a", String(a.get("/b.txt")))
        assertTrue(journal.open().isEmpty())
    }

    @Test fun plansNames() {
        val items = listOf("IMG 1.JPG", "IMG 2.JPG").map { Entry(it, "/$it", false) }
        assertEquals(
            listOf("Trip-img_007.JPG", "Trip-img_008.JPG"),
            BatchRename(find = " 1", replace = "", prefix = "Trip-", case = BatchRename.Case.LOWER, number = true, start = 7)
                .plan(items.map { it.copy(name = it.name.replace(" 2", " 1")) }, emptySet()).map { it.name },
        )
        assertTrue(BatchRename(find = "1", replace = "2").plan(items, emptySet()).all { it.problem != null })
        assertTrue(BatchRename(prefix = "x").plan(items, setOf("Ximg 1.jpg"))[0].problem != null)
        assertTrue(BatchRename(suffix = "?").plan(items, emptySet())[0].problem != null)
    }

    @Test fun aFailedBatchPutsAllNamesBack() {
        for (name in listOf("1", "2", "3")) a.put("/$name", name.toByteArray())
        var count = 0
        val failing = Meddling(a) { step, _ -> if (step == "rename" && ++count == 5) throw ExplorerError("no") }
        val rows = BatchRename(prefix = "n").plan(a.list("/").sortedBy { it.name }, emptySet())
        assertThrows(ExplorerError::class.java) { BatchRename().run(failing, rows, journal) }
        for (name in listOf("1", "2", "3")) assertArrayEquals(name.toByteArray(), a.get("/$name"))
        assertEquals(3, a.names().size)
        assertTrue(journal.open().isEmpty())
    }

    @Test fun readsAndWritesJson() {
        val value = mapOf("a" to listOf(1L, -2.5, null, true), "é\"\\\n" to mapOf("x" to "\u0001"))
        assertEquals(value, Json.parse(Json.write(value)))
        for (bad in listOf("", "{", "[1,]", "{\"a\"}", "\"\\x\"", "1 2", "[".repeat(1000))) {
            assertThrows(bad, ExplorerError::class.java) { Json.parse(bad) }
        }
    }

    @Test fun writesSizesInWords() {
        assertEquals("999 B", Bytes.size(999))
        assertEquals("1 KB", Bytes.size(1000))
        assertEquals("1.5 MB", Bytes.size(1_500_000))
        assertEquals("1 GB", Bytes.size(999_999_999))
    }
}
