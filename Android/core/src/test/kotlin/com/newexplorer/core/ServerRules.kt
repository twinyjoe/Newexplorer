package com.newexplorer.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import java.io.File

/** What every server has to do the same way, so [Transfer] can rely on it. [folder] is the server's folder on this disk. */
fun checkServer(server: Backend, folder: File, local: LocalBackend, journal: Journal) {
    val names = listOf("ü ä+%23&'x.bin", "plain.txt")
    local.makeFolder("/Trip")
    local.put("/Trip/${names[0]}", bytes(1_300_000))
    local.put("/Trip/${names[1]}", ByteArray(0))
    fun transfer(ask: (Clash) -> Answer = ::never) = Transfer(journal, Meter(), ask)
    fun there(path: String) = Source(server, server.stat(path)!!)

    transfer().run(listOf(Source(local, local.stat("/Trip")!!)), server, "/", move = false)
    assertArrayEquals(bytes(1_300_000), File(folder, "Trip/${names[0]}").readBytes())
    assertEquals(names.sorted(), server.names("/Trip").sorted())
    assertEquals(1_300_000L, server.stat("/Trip/${names[0]}")!!.size)
    assertArrayEquals(bytes(1_300_000).copyOfRange(1_200_000, 1_300_000), server.open("/Trip/${names[0]}", 1_200_000).use { it.readBytes() })

    assertNull(server.stat("/nothing"))
    assertNull(server.revision("/nothing"))
    assertThrows(ExplorerError::class.java) { server.list("/nothing") }
    assertThrows(ExplorerError::class.java) { server.open("/nothing").close() }
    assertThrows(ExplorerError::class.java) { server.makeFolder("/Trip") }
    assertThrows(ExplorerError::class.java) { server.rename("/Trip/${names[0]}", "/Trip/${names[1]}") }
    assertEquals(0L, server.stat("/Trip/${names[1]}")!!.size)

    val before = server.revision("/Trip/${names[1]}")
    assertNotNull(before)
    assertEquals(before, server.revision("/Trip/${names[1]}"))
    File(folder, "Trip/${names[1]}").writeText("edited on the server")
    assertNotEquals(before, server.revision("/Trip/${names[1]}"))

    // Replace, Keep both, and a file edited while the question is open.
    local.put("/plain.txt", "new".toByteArray())
    val item = listOf(Source(local, local.stat("/plain.txt")!!))
    assertThrows(ExplorerError::class.java) {
        transfer {
            File(folder, "Trip/${names[1]}").writeText("edited again on the server")
            Answer(Choice.REPLACE)
        }.run(item, server, "/Trip", move = true)
    }
    assertEquals("edited again on the server", File(folder, "Trip/${names[1]}").readText())
    assertNotNull(local.stat("/plain.txt"))
    assertEquals(listOf("plain 2.txt"), transfer { Answer(Choice.KEEP_BOTH) }.run(item, server, "/Trip", move = false).names)
    transfer { Answer(Choice.REPLACE) }.run(item, server, "/Trip", move = true)
    assertEquals("new", File(folder, "Trip/${names[1]}").readText())
    assertNull(local.stat("/plain.txt"))

    // A move on the server is a rename. A move back is a copy, a check and a deletion.
    server.makeFolder("/Other")
    transfer().run(listOf(there("/Trip")), server, "/Other", move = true)
    assertEquals(listOf("Other"), server.names())
    transfer { Answer(Choice.REPLACE) }.run(listOf(there("/Other/Trip")), local, "/", move = true)
    assertArrayEquals(bytes(1_300_000), local.get("/Trip/${names[0]}"))
    assertEquals(emptyList<String>(), server.names("/Other"))

    server.makeFolder("/Other/deep")
    server.put("/Other/deep/x", bytes(10))
    server.delete("/Other")
    assertEquals(emptyList<String>(), server.names())
    assertEquals(emptyList<String>(), folder.list()!!.toList())
    assertEquals(emptyList<Journal.Record>(), journal.open())
}
