package com.newexplorer.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

/** A phone, a cable and the Companion of this branch. */
abstract class CableRules : PhoneRules("NX_COMPANION") {
    protected val links = CopyOnWriteArrayList<CableLink>()
    protected val cable = FakeCable { input, output ->
        links += CableLink(input, output, "phone-1", "Joe’s Pixel") { now ->
            Cable.changed(now)
            link?.move()
        }.start()
    }
    override val way = "USB"

    override fun begin(): RealCompanion {
        cable.plugIn()
        return RealCompanion.start("NX_COMPANION", temporary.root, onPc, "--cable-loopback", "${cable.port}").also { pc = it; onCable() }
    }

    protected fun onCable() = until("The cable was never ready") { Cable.reaches(pc.fingerprint) }
    protected fun status() = pc.window("GET", "/_nx_ui/status").json

    override fun stop() {
        cable.close()
        links.forEach { it.close() }
        super.stop()
    }
}

/** Everything that the PC does with a phone over Wi-Fi, with no network between them at all. */
class CablePhoneTest : CableRules() {
    override val address get() = "https://127.0.0.1:1"

    @Test fun revokeOnThePc() = revokedOnThePc("revoke")
    @Test fun disconnectOnThePc() = revokedOnThePc("disconnect")

    @Test fun thePhoneOpensThePc() {
        CompanionBackend(address, DavLogin.Token(pc.token), pc.fingerprint).use {
            checkServer(it, onPc, temporary.local("phone-files"), Journal(File(temporary.root, "journal-2")))
        }
        // Another certificate is another PC, and that one isn't on the cable.
        val other = pc.fingerprint.replaceRange(0, 2, if (pc.fingerprint.startsWith("00")) "11" else "00")
        assertThrows(ExplorerError::class.java) { CompanionBackend(address, DavLogin.Token(pc.token), other).use { it.list("/") } }
    }

    @Test fun nothingGoesUnprotected() {
        Cable.socket(pc.fingerprint).use {
            it.connect(InetSocketAddress("127.0.0.1", 1), 1000)
            it.soTimeout = 5000
            it.getOutputStream().write("GET /_nx/v1/caps HTTP/1.1\r\nHost: pc\r\nAuthorization: Bearer ${pc.token}\r\n\r\n".toByteArray())
            assertEquals(-1, try { it.getInputStream().read() } catch (_: IOException) { -1 })
        }
        assertTrue(Cable.reaches(pc.fingerprint))
    }

    /** Nothing takes over here, so Companion waits for the phone and goes on where it was. */
    @Test fun pulledOutAndPutBack() {
        val big = bytes(60_000_000, 8)
        File(onPhone, "big.bin").writeBytes(big)
        connected()
        val row = rows().single()
        val item = mapOf("kind" to "file", "root" to "internal", "path" to "/big.bin", "name" to "big.bin", "version" to row["version"], "scope" to phone("GET", "files/list?root=internal&path=/").json["scope"])
        cable.pullAt = cable.bytes + 20_000_000
        val saving = java.util.concurrent.CompletableFuture.supplyAsync {
            pc.window("POST", "/_nx_ui/save-from-iphone", mapOf("items" to listOf(item)), mapOf("X-NX-Browse" to status()["browse_id"].toString()))
        }
        until("The cable was never pulled out") { !Cable.reaches(pc.fingerprint) }
        Thread.sleep(3000)
        assertFalse(saving.isDone)
        assertFalse(File(onPc, "big.bin").exists())
        val before = cable.bytes
        cable.plugIn()
        val saved = saving.get(60, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(saved.text, 200, saved.code)
        assertArrayEquals(big, File(onPc, "big.bin").readBytes())
        assertArrayEquals(big, File(onPhone, "big.bin").readBytes())
        assertTrue("It began anew: ${cable.bytes - before}", cable.bytes - before < 50_000_000)
        assertEquals(listOf("big.bin"), onPc.list()!!.toList())
    }

    @Test fun pulledOutWhileThePhoneMovesWithNoOtherWay() {
        val phoneFiles = temporary.local("phone-files")
        val big = bytes(60_000_000, 9)
        File(temporary.root, "phone-files/big.bin").writeBytes(big)
        CompanionBackend(address, DavLogin.Token(pc.token), pc.fingerprint).use { server ->
            server.list("/")
            cable.pullAt = cable.bytes + 20_000_000
            assertThrows(ExplorerError::class.java) {
                Transfer(Journal(File(temporary.root, "journal-3")), Meter(), ::never).run(listOf(Source(phoneFiles, phoneFiles.stat("/big.bin")!!)), server, "/", move = true)
            }
        }
        assertArrayEquals(big, File(temporary.root, "phone-files/big.bin").readBytes())
        assertFalse(File(onPc, "big.bin").exists())
    }

    /** The cable alone shows no files. The PC's window has to say what is missing, and stop saying it. */
    @Test fun thePcSaysWhyItSeesNoFiles() {
        onCable()
        fun note() = (status()["cable"] as Map<*, *>)["note"].toString()
        for ((word, says) in listOf("off" to "then Turn on.", "unpaired" to "isn't paired", "refused" to "Manage trust")) {
            links.last().shares(word)
            until("The PC doesn't say it: $word") { says in note() }
        }
        links.last().shares("on")
        until("The PC still says it") { note() == "" }
        connected()
        until("The PC has no name for the phone") { status().let { it["phone_kind"] == "android" && it["phone_name"] != "" && note() == "" } }
    }

    @Test fun startingTheAppAgainStartsTheCableAgain() {
        connected()
        assertEquals(true, (status()["cable"] as Map<*, *>)["used"])
        val first = links.single()
        // Android ended the app: its half of everything is gone, and the PC doesn't know yet.
        cable.appAgain()
        until("The new app never got the cable") { links.size == 2 && Cable.reaches(pc.fingerprint) }
        assertFalse(first === links[1])
        link!!.move()
        until("The PC never saw the phone again") { phone("GET", "roots").code == 200 }
    }
}

/** The phone is on the Wi-Fi too. */
class CableAndWifiTest : CableRules() {
    private fun by(route: String) = until("The phone isn't connected by $route: ${status()}", 30) {
        status().let { "over $route" in it["usb_detail"].toString() && (it["cable"] as Map<*, *>)["used"] == (route == "USB") } && phone("GET", "roots").code == 200
    }

    @Test fun wifiTakesOverAndGivesBack() {
        File(onPhone, "a.txt").writeText("still here")
        connected()
        by("USB")
        cable.pullOut()
        by("Wi-Fi")
        assertEquals("still here", phone("GET", "files/download?root=internal&path=/a.txt").text)
        val before = cable.bytes
        cable.plugIn()
        onCable()
        by("USB")
        phone("GET", "files/download?root=internal&path=/a.txt")
        assertTrue(cable.bytes > before)
        assertFalse(PhoneLink.State.Refused in states)
    }

    /** After fifteen seconds without a word from the PC the phone gives the cable up. It takes it again once the PC speaks. */
    @Test fun aSilentCableIsNotUsed() {
        connected()
        by("USB")
        cable.stuck = true
        until("The phone still waits for the cable", 25) { !Cable.reaches(pc.fingerprint) }
        by("Wi-Fi")
        cable.stuck = false
        onCable()
        by("USB")
    }

    private fun halves(folder: File) = folder.walk().filter { it.isFile }.map { it.name }.toList()

    @Test fun pulledOutWhileThePcSaves() {
        val big = bytes(60_000_000, 5)
        File(onPhone, "big.bin").writeBytes(big)
        connected()
        by("USB")
        val row = rows().single()
        val item = mapOf("kind" to "file", "root" to "internal", "path" to "/big.bin", "name" to "big.bin", "version" to row["version"], "scope" to phone("GET", "files/list?root=internal&path=/").json["scope"])
        cable.pullAt = cable.bytes + 20_000_000
        val saved = pc.window("POST", "/_nx_ui/save-from-iphone", mapOf("items" to listOf(item)), mapOf("X-NX-Browse" to status()["browse_id"].toString()))
        // Wi-Fi may have finished it. Whatever the answer, a file of that name is the whole file.
        val there = File(onPc, "big.bin")
        println("saving with the cable pulled out: ${saved.code} ${saved.text.take(200)}")
        assertEquals(saved.text, saved.code == 200, there.exists())
        if (there.exists()) assertArrayEquals(big, there.readBytes())
        assertArrayEquals(big, File(onPhone, "big.bin").readBytes())
        by("Wi-Fi")
        assertEquals(200, pc.window("POST", "/_nx_ui/save-from-iphone", mapOf("items" to listOf(item)), mapOf("X-NX-Browse" to status()["browse_id"].toString())).code)
        assertTrue(onPc.listFiles()!!.any { it.length() == big.size.toLong() && it.readBytes().contentEquals(big) })
    }

    @Test fun pulledOutWhileThePcSends() {
        val big = bytes(60_000_000, 6)
        File(onPc, "big.bin").writeBytes(big)
        connected()
        by("USB")
        val scope = phone("GET", "files/list?root=internal&path=/").json["scope"]
        cable.pullAt = cable.bytes + 20_000_000
        val end = job(pc.window("POST", "/_nx_ui/send-to-iphone", mapOf("root" to "internal", "folder" to "/", "scope" to scope, "files" to listOf(File(onPc, "big.bin").path))))
        println("sending with the cable pulled out: $end")
        assertEquals("$end", end["state"] == "done", File(onPhone, "big.bin").exists())
        if (File(onPhone, "big.bin").exists()) assertArrayEquals(big, File(onPhone, "big.bin").readBytes())
        until("Something half stayed on the phone") { halves(onPhone).all { it == "big.bin" } }
        assertArrayEquals(big, File(onPc, "big.bin").readBytes())
    }

    @Test fun pulledOutWhileThePhoneMoves() {
        val phoneFiles = temporary.local("phone-files")
        val big = bytes(60_000_000, 7)
        File(temporary.root, "phone-files/big.bin").writeBytes(big)
        CompanionBackend(address, DavLogin.Token(pc.token), pc.fingerprint).use { server ->
            server.list("/")
            cable.pullAt = cable.bytes + 20_000_000
            val journal = Journal(File(temporary.root, "journal-3"))
            val result = runCatching { Transfer(journal, Meter(), ::never).run(listOf(Source(phoneFiles, phoneFiles.stat("/big.bin")!!)), server, "/", move = true).names }
            println("moving with the cable pulled out: $result")
        }
        // Either it arrived whole and left the phone, or it never left.
        val left = File(temporary.root, "phone-files/big.bin")
        val arrived = File(onPc, "big.bin")
        assertTrue(left.exists() || arrived.exists())
        for (one in listOf(left, arrived)) if (one.exists()) assertArrayEquals(big, one.readBytes())
    }
}
