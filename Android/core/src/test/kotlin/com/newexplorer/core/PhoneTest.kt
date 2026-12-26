package com.newexplorer.core

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URLEncoder
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

private fun q(text: String) = URLEncoder.encode(text, "UTF-8")

class FakePhotos(private val folder: File) : SharedPhotos {
    private val files get() = folder.listFiles()!!.sortedBy { it.name }
    override fun albums() = listOf(SharedPhotos.Album("all", "All", true, files.size), SharedPhotos.Album("album:7", "Camera", false, 1))
    override fun photos(album: String) = files.mapIndexed { index, file ->
        SharedPhotos.Photo("$index", file.name, file.name.endsWith("mp4"), file.lastModified(), 40, 30, if (file.name.endsWith("mp4")) 2.5 else null)
    }
    override fun picture(id: String, pixels: Int) = "small $id $pixels".toByteArray()
    override fun converted(id: String) = if (file(id)!!.name.endsWith("heic")) "as jpeg".toByteArray() else null
    override fun file(id: String) = files.getOrNull(id.toInt())
}

/** The server alone, asked through streams, with everything that Companion would never send. */
class PhoneServerTest {
    @get:Rule val temporary = TemporaryFolder()
    private val key = "k".repeat(64)
    private val shared by lazy { temporary.newFolder("shared") }
    private val journal by lazy { Journal(File(temporary.root, "journal")) }
    private val told = CopyOnWriteArrayList<File>()
    private val server by lazy {
        PhoneServer(key, "phone-1", "0.1.83", journal, { null }, { told += it }) { listOf(SharedPlace("phone", LocalBackend(shared, "Phone"), start = true)) }
    }

    private class Got(val code: Int, val headers: Map<String, String>, val data: ByteArray) {
        val json get() = Json.obj(String(data))
        val text get() = String(data)
    }

    private fun raw(input: InputStream): Got {
        val out = ByteArrayOutputStream()
        server.serve(input, out)
        val all = out.toByteArray()
        val text = String(all, Charsets.ISO_8859_1)
        val end = text.indexOf("\r\n\r\n")
        val lines = text.substring(0, end).split("\r\n")
        return Got(lines[0].split(' ')[1].toInt(), lines.drop(1).associate { it.substringBefore(": ").lowercase() to it.substringAfter(": ") }, all.copyOfRange(end + 4, all.size))
    }

    private fun ask(line: String, body: ByteArray = ByteArray(0), vararg headers: String, pin: String = key): Got =
        raw(("$line HTTP/1.1\r\nHost: x\r\nX-NX-Pin: $pin\r\nContent-Length: ${body.size}\r\n" + headers.joinToString("") { "$it\r\n" } + "\r\n").toByteArray().inputStream().let { java.io.SequenceInputStream(it, body.inputStream()) })

    private fun row(path: String): Map<*, *> = (ask("GET /_nx_usb/files/list?root=phone&path=${q(Paths.parent(path))}").json["entries"] as List<*>).map { it as Map<*, *> }.first { it["path"] == path }
    private fun hidden() = shared.walk().filter { it.name.startsWith(Names.PREFIX) }.toList()

    @Test fun nothingWithoutTheKey() {
        File(shared, "a.txt").writeText("secret")
        for (pin in listOf("", "123456", "k".repeat(63), "x".repeat(64))) {
            for (line in listOf("GET /_nx_usb/roots", "GET /_nx_usb/files/download?root=phone&path=/a.txt", "PUT /_nx_usb/files/upload?root=phone&path=/b", "DELETE /_nx_usb/files/item?root=phone&path=/a.txt")) {
                val got = ask(line, pin = pin)
                assertEquals(401, got.code)
                assertFalse("secret" in got.text)
            }
        }
        // Who it is may be asked by anyone who holds the connection, and says nothing about the files.
        assertEquals("phone-1", ask("GET /_nx_usb/ping", pin = "").json["phone_id"])
        assertEquals(listOf("a.txt"), shared.list()!!.toList())
    }

    @Test fun aPathStaysInItsPlace() {
        File(temporary.root, "outside.txt").writeText("secret")
        Files.createSymbolicLink(File(shared, "way out").toPath(), temporary.root.toPath())
        File(shared, ".NX-put-1").writeText("half")
        for (path in listOf("/../outside.txt", "/%2e%2e/outside.txt", "/x/../../outside.txt", "/way%20out/outside.txt", "/.NX-put-1", "/.nx-put-1")) {
            for (line in listOf("GET /_nx_usb/files/download?root=phone&path=$path", "PUT /_nx_usb/files/upload?root=phone&overwrite=1&path=$path", "GET /_nx_usb/files/check?root=phone&path=$path", "POST /_nx_usb/files/mkdir?root=phone&path=$path/new")) {
                val got = ask(line, "x".toByteArray())
                assertEquals("$line: ${got.text}", 403, got.code)
            }
        }
        assertEquals(403, ask("GET /_nx_usb/files/list?root=other&path=/").code)
        assertEquals(403, ask("DELETE /_nx_usb/files/item?root=phone&path=/").code)
        assertEquals("secret", File(temporary.root, "outside.txt").readText())
        assertFalse(".NX-" in ask("GET /_nx_usb/files/list?root=phone&path=/").text)
        assertEquals(403, ask("GET /_nx_usb/photos/albums").code)
    }

    @Test fun readsInParts() {
        val data = bytes(700_000)
        File(shared, "Plan é.bin").writeBytes(data)
        val path = "/_nx_usb/files/download?root=phone&path=${q("/Plan é.bin")}"
        val whole = ask("GET $path&download=1", headers = arrayOf("X-NX-Want-Version: 1"))
        assertArrayEquals(data, whole.data)
        assertEquals(row("/Plan é.bin")["version"], whole.headers["x-nx-version"])
        assertTrue("Plan%20%C3%A9.bin" in whole.headers["content-disposition"]!!)
        val part = ask("GET $path", headers = arrayOf("Range: bytes=699990-"))
        assertEquals(206, part.code)
        assertEquals("bytes 699990-699999/700000", part.headers["content-range"])
        assertArrayEquals(data.copyOfRange(699_990, 700_000), part.data)
        assertArrayEquals(data.copyOfRange(10, 21), ask("GET $path", headers = arrayOf("Range: bytes=10-20")).data)
        assertArrayEquals(data.copyOfRange(699_995, 700_000), ask("GET $path", headers = arrayOf("Range: bytes=-5")).data)
        assertEquals(416, ask("GET $path", headers = arrayOf("Range: bytes=700000-")).code)
        assertEquals(0, ask("HEAD $path").data.size)
        assertEquals("700000", ask("HEAD $path").headers["content-length"])
        assertEquals(404, ask("GET /_nx_usb/files/download?root=phone&path=/no").code)
    }

    @Test fun keepsOnlyWhatArrivedWhole() {
        val data = bytes(300_000)
        val sum = Bytes.sha256(data.inputStream())
        val path = "/_nx_usb/files/upload?root=phone&path=/new.bin"
        assertEquals(422, ask("PUT $path", data, "X-NX-SHA256: ${"0".repeat(64)}").code)
        assertEquals(400, ask("PUT $path", data, "X-NX-SHA256: abc").code)
        // The connection breaks after half of it.
        val half = java.io.SequenceInputStream("PUT $path HTTP/1.1\r\nX-NX-Pin: $key\r\nContent-Length: 300000\r\n\r\n".toByteArray().inputStream(), data.copyOf(150_000).inputStream())
        assertEquals(500, raw(half).code)
        assertEquals(emptyList<String>(), shared.list()!!.toList())
        assertEquals(201, ask("PUT $path", data, "X-NX-SHA256: $sum", "Expect: 100-continue").code.let { if (it == 100) 201 else it })
        assertArrayEquals(data, File(shared, "new.bin").readBytes())
        val chunks = "PUT /_nx_usb/files/upload?root=phone&path=/c.txt HTTP/1.1\r\nX-NX-Pin: $key\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n6;x=1\r\n world\r\n0\r\n\r\n"
        assertEquals(201, raw(chunks.toByteArray().inputStream()).code)
        assertEquals("hello world", File(shared, "c.txt").readText())
        assertEquals(500, raw(chunks.replace("c.txt", "d.txt").dropLast(12).toByteArray().inputStream()).code)
        assertEquals(listOf("c.txt", "new.bin"), shared.list()!!.sorted())
        assertEquals(emptyList<Journal.Record>(), journal.open())
        assertEquals(listOf("new.bin", "c.txt"), told.map { it.name })
    }

    @Test fun replacesOnlyWhatThePcSaw() {
        val file = File(shared, "a.txt").apply { writeText("old") }
        val path = "/_nx_usb/files/upload?root=phone&path=/a.txt"
        val version = row("/a.txt")["version"]
        assertEquals(412, ask("PUT $path", "new".toByteArray()).code)
        assertEquals(412, ask("PUT $path&version=$version", "new".toByteArray()).code)
        // Companion before Build 74 says only "overwrite".
        assertEquals(412, ask("PUT $path&overwrite=1", "new".toByteArray()).code)
        file.writeText("changed on the phone")
        assertEquals(412, ask("PUT $path&overwrite=1&version=$version", "new".toByteArray()).code)
        assertEquals("changed on the phone", file.readText())
        assertEquals(200, ask("PUT $path&overwrite=1&version=${row("/a.txt")["version"]}", "new".toByteArray()).code)
        assertEquals("new", file.readText())
        // It changes while the new one is still coming.
        val late = row("/a.txt")["version"]
        val body = object : InputStream() {
            var left = 3
            override fun read(): Int {
                if (left == 2) file.writeText("written meanwhile")
                return if (left-- > 0) 'x'.code else -1
            }
        }
        assertEquals(409, raw(java.io.SequenceInputStream("PUT $path&overwrite=1&version=$late HTTP/1.1\r\nX-NX-Pin: $key\r\nContent-Length: 3\r\n\r\n".toByteArray().inputStream(), body)).code)
        assertEquals("written meanwhile", file.readText())
        assertEquals(emptyList<File>(), hidden())
    }

    @Test fun deletesAndRenamesOnlyWhatThePcSaw() {
        val file = File(shared, "a.txt").apply { writeText("old") }
        File(shared, "b.txt").writeText("b")
        val version = row("/a.txt")["version"]
        assertEquals(400, ask("DELETE /_nx_usb/files/item?root=phone&path=/a.txt").code)
        file.writeText("changed")
        assertEquals(409, ask("DELETE /_nx_usb/files/item?root=phone&path=/a.txt&version=$version").code)
        assertEquals(409, ask("POST /_nx_usb/files/rename?root=phone&from=/a.txt&to=/c.txt&version=$version").code)
        assertEquals(409, ask("POST /_nx_usb/files/rename?root=phone&from=/a.txt&to=/b.txt").code)
        assertEquals("changed", file.readText())
        assertEquals("b", File(shared, "b.txt").readText())
        assertEquals(200, ask("POST /_nx_usb/files/rename?root=phone&from=/a.txt&to=/c.txt&version=${row("/a.txt")["version"]}").code)
        assertEquals(204, ask("DELETE /_nx_usb/files/item?root=phone&path=/c.txt&version=${row("/c.txt")["version"]}").code)
        assertEquals(listOf("b.txt"), shared.list()!!.toList())
        // The folder that the PC has open isn't this one.
        assertEquals(409, ask("PUT /_nx_usb/files/upload?root=phone&path=/x&scope=${"0".repeat(32)}", "x".toByteArray()).code)
        val scope = ask("GET /_nx_usb/files/list?root=phone&path=/").json["scope"]
        assertEquals(201, ask("POST /_nx_usb/files/mkdir?root=phone&path=/new&scope=$scope&depth=0").code)
        assertEquals(201, ask("PUT /_nx_usb/files/upload?root=phone&path=/new/x&scope=$scope&depth=1", "x".toByteArray()).code)
        assertEquals(409, ask("POST /_nx_usb/files/mkdir?root=phone&path=/new&scope=$scope").code)
        assertEquals(409, ask("GET /_nx_usb/roots?server_epoch=old").code)
    }

    @Test fun turningItOffEndsACopy() {
        File(shared, "a.txt").writeText("old")
        val version = row("/a.txt")["version"]
        val body = object : InputStream() {
            var count = 0
            override fun read(): Int = 7.also { if (++count == 1000) server.close() }
        }
        val path = "/_nx_usb/files/upload?root=phone&path=/a.txt&overwrite=1&version=$version"
        val got = raw(java.io.SequenceInputStream("PUT $path HTTP/1.1\r\nX-NX-Pin: $key\r\nContent-Length: 90000000\r\n\r\n".toByteArray().inputStream(), body))
        assertEquals(409, got.code)
        assertEquals("old", File(shared, "a.txt").readText())
        assertEquals(emptyList<File>(), hidden())
        assertEquals(403, ask("GET /_nx_usb/roots").code)
    }

    @Test fun aFileThatChangesOnTheWayIsNeverWhole() {
        val file = File(shared, "a.bin").apply { writeBytes(bytes(600_000)) }
        var sent = 0
        val out = object : java.io.OutputStream() {
            override fun write(b: Int) = Unit
            override fun write(b: ByteArray, off: Int, len: Int) {
                sent += len
                if (sent in 1..400_000) file.setLastModified(1_000_000)
            }
        }
        val input = "GET /_nx_usb/files/download?root=phone&path=/a.bin HTTP/1.1\r\nX-NX-Pin: $key\r\n\r\n".toByteArray().inputStream()
        val broke = runCatching { server.serve(input, out) }.exceptionOrNull()
        assertTrue("$broke", broke is IOException)
        assertTrue(sent < 600_000)
    }
}

/** The whole way: Companion's own window opens the phone through the connection that the phone left there. */
abstract class PhoneRules(private val program: String) {
    @get:Rule val temporary = TemporaryFolder()
    protected lateinit var pc: RealCompanion
    protected val onPc by lazy { temporary.newFolder("pc") }
    protected val onPhone by lazy { temporary.newFolder("phone") }
    protected val gallery by lazy { temporary.newFolder("gallery") }
    protected val pairing = Pairing.new()
    protected var link: PhoneLink? = null
    protected val states = CopyOnWriteArrayList<PhoneLink.State>()
    private val using = CopyOnWriteArrayList<Boolean>()
    protected var old = false
    /** What this phone has for the PC once it is paired. */
    protected var grant = ""

    @Before fun start() {
        pc = begin()
        File(gallery, "1.jpg").writeBytes(bytes(50_000))
        File(gallery, "2.heic").writeBytes(bytes(9_000))
        File(gallery, "3.mp4").writeBytes(bytes(900_000))
    }

    /** Another way to the PC than its address on the network. */
    protected open val way = "Wi-Fi"
    protected open val address get() = pc.address
    protected open fun begin() = RealCompanion.start(program, temporary.root, onPc)

    @After open fun stop() {
        link?.close()
        if (::pc.isInitialized) pc.close()
    }

    private fun link(key: String = pairing.key): PhoneLink {
        val offer = CompanionBackend(address, DavLogin.Token(pc.token), pc.fingerprint).use { it.offer(pairing, "phone-1", "Joe’s Pixel", "0.1.83") }
        old = offer.state == PairState.OLD
        grant = if (old) pc.token else {
            assumeTrue("Off Windows, Companion can't keep keys, so it approves nobody", pc.approve(pairing))
            CompanionBackend(address, DavLogin.Token(pc.token), pc.fingerprint).use { it.pairingState(pairing, "phone-1", "Joe’s Pixel", "0.1.83") }.grant!!
        }
        val server = PhoneServer(key, "phone-1", "0.1.83", Journal(File(temporary.root, "journal")), { FakePhotos(gallery) }) {
            listOf(SharedPlace("app_files", LocalBackend(onPhone, "Downloads")), SharedPlace("internal", LocalBackend(onPhone, "Internal storage"), start = true))
        }
        return PhoneLink(address, pc.fingerprint, grant, if (old) key else null, "phone-1", "Joe’s Pixel", "0.1.83", server, working = { using += it }) { states += it }.start().also { link = it }
    }

    protected fun until(what: String, seconds: Int = 15, done: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (!done()) {
            assertTrue("$what\n${pc.log()}", System.currentTimeMillis() < end)
            Thread.sleep(50)
        }
    }

    protected fun connected() {
        link()
        until("The PC never saw the phone") { pc.window("GET", "/_nx_ui/status").json.let { it["usb_state"] == "connected" && it["pin_set"] == true && (old || it["browse_id"] != "" && it["browse_reachable"] == true) } }
    }

    private val browse get() = (pc.window("GET", "/_nx_ui/status").json["browse_id"] as? String)?.let { mapOf("X-NX-Browse" to it) }.orEmpty()
    protected fun phone(method: String, path: String, body: ByteArray? = null) = pc.window(method, "/api/iphone/_nx_usb/$path", body, browse)
    protected fun rows(path: String = "/") = (phone("GET", "files/list?root=internal&path=${q(path)}").json["entries"] as List<*>).map { it as Map<*, *> }

    protected fun job(started: RealCompanion.Reply, answer: String? = null): Map<*, *> {
        assertEquals(started.text, 200, started.code)
        val id = started.json["id"] ?: started.json["job"]
        var last: Map<*, *> = emptyMap<String, Any>()
        until("The job didn't end: $last") {
            val all = Json.parse(pc.window("GET", "/_nx_ui/jobs").text).let { it as? List<*> ?: (it as Map<*, *>)["jobs"] as List<*> }
            last = all.map { it as Map<*, *> }.first { it["id"] == id }
            if (last["state"] in listOf("asking", "conflict", "waiting") && answer != null) pc.window("POST", "/_nx_ui/jobs/answer?id=$id", mapOf("choice" to answer, "all" to false))
            last["state"] in listOf("done", "failed", "error", "cancelled")
        }
        return last
    }

    @Test fun showsFilesAndPhotos() {
        File(onPhone, "DCIM").mkdirs()
        File(onPhone, "DCIM/Plan été.txt").writeText("hello")
        File(onPhone, ".NX-put-1").writeText("half")
        connected()
        assertTrue(PhoneLink.State.Ready in states)
        assertTrue(pc.window("GET", "/_nx_ui/status").json["usb_detail"].toString().contains("Joe’s Pixel over $way"))
        val roots = (phone("GET", "roots").json["roots"] as List<*>).map { (it as Map<*, *>)["title"] }
        assertEquals(listOf("Downloads", "Internal storage", "Photos"), roots)
        assertEquals(listOf("DCIM"), rows().map { it["name"] })
        val found = (phone("GET", "files/search?root=internal&path=/&q=plan").json["results"] as List<*>).map { (it as Map<*, *>)["path"] }
        assertEquals(listOf("/DCIM/Plan été.txt"), found)
        assertEquals("hello", phone("GET", "files/download?root=internal&path=${q("/DCIM/Plan été.txt")}").text)
        assertEquals(3, (phone("GET", "photos/items?album=all&offset=0&limit=120&kind=all&q=").json["items"] as List<*>).size)
        assertEquals("small 0 320", phone("GET", "photos/thumb?id=0&size=320").text)
        assertArrayEquals(bytes(900_000), phone("GET", "photos/download?id=2&format=original").data)
        assertArrayEquals(bytes(50_000), pc.window("GET", "/_nx_ui/iphone-photo?id=0", headers = browse).data)
        if (!old) assertEquals("small 1 2048", pc.window("GET", "/_nx_ui/iphone-photo-preview?id=1", headers = browse).text)
        // More at once than the phone keeps connections.
        val all = (1..24).map { java.util.concurrent.CompletableFuture.supplyAsync({ phone("GET", "photos/thumb?id=0&size=${100 + it}").code }, java.util.concurrent.Executors.newCachedThreadPool()) }
        assertEquals(setOf(200), all.map { it.get() }.toSet())
    }

    @Test fun savesToThePc() {
        val big = bytes(12_000_000)
        File(onPhone, "big.bin").writeBytes(big)
        connected()
        val row = rows().single()
        val items = listOf(
            mapOf("kind" to "file", "root" to "internal", "path" to "/big.bin", "name" to "big.bin", "version" to row["version"], "scope" to phone("GET", "files/list?root=internal&path=/").json["scope"]),
            mapOf("kind" to "photo", "id" to "1", "name" to "2.heic", "format" to "jpeg"), mapOf("kind" to "photo", "id" to "2", "name" to "3.mp4", "format" to "original"),
        )
        val saved = pc.window("POST", "/_nx_ui/save-from-iphone", mapOf("items" to items), browse)
        assertEquals(saved.text, 200, saved.code)
        assertArrayEquals(big, File(onPc, "big.bin").readBytes())
        assertEquals("as jpeg", File(onPc, "2.jpg").readText())
        assertArrayEquals(bytes(900_000), File(onPc, "3.mp4").readBytes())
    }

    @Test fun takesFilesFromThePc() {
        val big = bytes(9_000_000, 3)
        File(onPc, "Trip/in").mkdirs()
        File(onPc, "Trip/in/big.bin").writeBytes(big)
        File(onPc, "a.txt").writeText("from the pc")
        connected()
        val scope = phone("GET", "files/list?root=internal&path=/").json["scope"]
        fun send(answer: String? = null) = job(pc.window("POST", "/_nx_ui/send-to-iphone", mapOf(
            "root" to "internal", "folder" to "/", "scope" to scope, "files" to listOf(File(onPc, "Trip").path, File(onPc, "a.txt").path).let { if (answer == null) it else it.drop(1) },
        )), answer)
        assertEquals("done", send()["state"])
        assertArrayEquals(big, File(onPhone, "Trip/in/big.bin").readBytes())
        assertEquals("from the pc", File(onPhone, "a.txt").readText())
        File(onPhone, "a.txt").writeText("changed on the phone")
        val again = send("replace")
        if (old) {
            // This version can't say which file it means, so the phone keeps its own.
            assertTrue("$again", "newer NewExplorer Companion" in "$again")
            assertEquals("changed on the phone", File(onPhone, "a.txt").readText())
        } else {
            assertEquals("$again", "done", again["state"])
            assertEquals("from the pc", File(onPhone, "a.txt").readText())
        }
        assertEquals(listOf("Trip", "a.txt"), onPhone.list()!!.sorted())
    }

    @Test fun changesThePhone() {
        connected()
        assertEquals(201, phone("POST", "files/mkdir?root=internal&path=/New").code)
        assertEquals(201, phone("PUT", "files/upload?root=internal&path=/New/x.txt&overwrite=1&job=j1&index=1&count=1", "dropped".toByteArray()).code)
        assertEquals(200, phone("POST", "files/rename?root=internal&from=/New/x.txt&to=${q("/New/y é.txt")}").code)
        assertEquals("dropped", File(onPhone, "New/y é.txt").readText())
        assertEquals(400, phone("DELETE", "files/item?root=internal&path=/New").code)
        assertEquals(204, phone("DELETE", "files/item?root=internal&path=/New&version=${rows().single()["version"]}").code)
        assertEquals(0, onPhone.list()!!.size)
    }

    @Test fun offMeansOff() {
        connected()
        link!!.close()
        assertEquals(PhoneLink.State.Closed, states.last())
        until("A request never ended") { using.isEmpty() || !using.last() && using.count { it } == using.count { !it } }
        until("The PC still sees the phone", 30) { pc.window("GET", "/_nx_ui/status").json["usb_state"] != "connected" }
        assertTrue(phone("GET", "roots").code >= 400)
    }

    @Test fun anotherKeyGetsNothing() {
        link(key = "z".repeat(64))
        until("The PC never saw the phone") { pc.window("GET", "/_nx_ui/status").json["usb_state"] == "connected" }
        if (!old) assertEquals(401, phone("GET", "roots").code)
        if (old) assertEquals(200, phone("GET", "roots").code)
    }

    protected fun revokedOnThePc(action: String) {
        connected()
        assertEquals(200, pc.trust(action, pairing).code)
        until("The link goes on after $action") { states.last() == PhoneLink.State.Refused }
        assertTrue(phone("GET", "roots").code >= 400)
    }
}

/** The Companion of this branch. */
class PhoneTest : PhoneRules("NX_COMPANION") {
    @Test fun revokeOnThePc() = revokedOnThePc("revoke")
    @Test fun disconnectOnThePc() = revokedOnThePc("disconnect")
}

/** The one that people can download now, 2.0.71. */
class PublishedCompanionTest : PhoneRules("NX_COMPANION_71")
