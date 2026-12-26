package com.newexplorer.core

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.HttpURLConnection
import java.net.URI

/**
 * Against the real Companion of this repository. Build it with `cargo build --manifest-path Companion/Cargo.toml` and
 * name the program in `NX_COMPANION`. Without it these tests are skipped.
 */
class CompanionTest {
    @get:Rule val temporary = TemporaryFolder()
    private val folder by lazy { temporary.newFolder("shared") }
    private lateinit var process: Process
    private var port = 0
    private var window = 0
    private val token = "K7JK-8BAZ-577T"

    @Before fun start() {
        val program = System.getenv("NX_COMPANION").orEmpty()
        assumeTrue("NX_COMPANION isn't set", program.isNotEmpty())
        val ready = File(temporary.root, "ready")
        val home = temporary.newFolder("home")
        process = ProcessBuilder(
            program, "--root", folder.path, "--bind", "127.0.0.1", "--port", "0", "--ui-port", "0", "--token", token,
            "--ready-file", ready.path, "--no-browser", "--usb",
        ).redirectErrorStream(true).redirectOutput(File(temporary.root, "log")).apply { environment()["HOME"] = home.path }.start()
        val until = System.currentTimeMillis() + 10_000
        while (!ready.exists() || !ready.readText().endsWith("\n")) {
            assertTrue(File(temporary.root, "log").readText(), process.isAlive && System.currentTimeMillis() < until)
            Thread.sleep(20)
        }
        val said = ready.readLines().associate { it.substringBefore('=') to it.substringAfter('=').toInt() }
        port = said.getValue("PORT")
        window = said["UI_PORT"] ?: 0
    }

    @After fun stop() {
        if (::process.isInitialized) process.destroyForcibly().waitFor()
    }

    private val address get() = "https://127.0.0.1:$port"
    private val fingerprint by lazy {
        assertThrows(UntrustedServer::class.java) { CompanionBackend(address, DavLogin.Token(token), null).use { it.list("/") } }.fingerprint
    }

    private fun companion(login: DavLogin = DavLogin.Token(token)) = CompanionBackend(address, login, fingerprint, "MSI")

    @Test fun files() = companion().use {
        checkServer(it, folder, temporary.local("phone"), Journal(File(temporary.root, "journal")))
    }

    @Test fun theCertificateIsCheckedBeforeTheToken() {
        assertTrue(File(temporary.root, "log").readText().contains(fingerprint))
        val other = fingerprint.replaceRange(0, 2, if (fingerprint.startsWith("00")) "11" else "00")
        val problem = assertThrows(UntrustedServer::class.java) {
            CompanionBackend(address, DavLogin.Token(token), other).use { it.list("/") }
        }
        assertEquals(fingerprint, problem.fingerprint)
        assertThrows(SignInFailed::class.java) { companion(DavLogin.Token("WRONG")).use { it.list("/") } }
    }

    @Test fun describesItselfAndSearches() = companion().use {
        File(folder, "a/b").mkdirs()
        File(folder, "a/b/Plan été.dxf").writeText("x")
        val info = it.info()
        assertEquals("shared", info.folder)
        assertTrue(info.version, info.version.startsWith("2."))
        val found = ArrayList<Entry>()
        Tools.search(it, "/", "plan", Meter()) { entry -> found += entry }
        assertEquals(listOf("/a/b/Plan été.dxf"), found.map { entry -> entry.path })
        assertEquals("x", String(it.get(found[0].path)))
    }

    @Test fun aLargeFileGoesInPieces() = companion().use {
        val data = bytes(21_000_001)
        val meter = Meter()
        val sha = it.write("/big.bin", data.inputStream(), data.size.toLong(), null, meter)
        assertEquals(Bytes.sha256(data.inputStream()), sha)
        assertEquals(data.size.toLong(), meter.bytes)
        assertArrayEquals(data, File(folder, "big.bin").readBytes())
    }

    @Test fun cancelTakesTheHalfCopyAway() = companion().use {
        val meter = Meter()
        val input = object : java.io.InputStream() {
            override fun read(): Int {
                if (meter.bytes >= 8 shl 20) meter.cancel()
                return 7
            }
        }
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            it.write("/big.bin", input.buffered(1 shl 20), 40_000_000, null, meter)
        }
        assertEquals(emptyList<String>(), folder.list()!!.toList())
    }

    @Test fun aFileThatGrewIsRefused() = companion().use {
        assertThrows(ExplorerError::class.java) { it.write("/x", bytes(11).inputStream(), 10, null, Meter()) }
        assertThrows(ExplorerError::class.java) { it.write("/x", bytes(9).inputStream(), 10, null, Meter()) }
        assertEquals(emptyList<String>(), folder.list()!!.toList())
    }

    private fun window(method: String, path: String, cookie: String?, body: String? = null): HttpURLConnection =
        (URI("http://127.0.0.1:$window$path").toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = method
            if (cookie != null) setRequestProperty("Cookie", cookie)
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                outputStream.use { it.write(body.toByteArray()) }
            }
        }

    @Test fun pairsWithTheSameCodeOnBothSides() {
        val pairing = Pairing.new()
        companion().use {
            val asked = it.offer(pairing, "phone-1", "Joe’s Pixel", "0.1.81")
            assertEquals(PairState.PENDING, asked.state)
            assertEquals(pairing.code(fingerprint), asked.code)
            assertNull(asked.grant)
            assertEquals(PairState.UNKNOWN, it.pairingState(Pairing.new(), "phone-1", "x", "1").state)
        }
        // Someone presses Approve in Companion's window.
        val cookie = window("GET", "/app/", null).getHeaderField("Set-Cookie").substringBefore(';')
        val shown = window("GET", "/_nx_ui/trust", cookie).inputStream.use { String(it.readBytes()) }
        assertTrue(shown, "Joe’s Pixel" in shown && pairing.code(fingerprint) in shown)
        val approved = window("POST", "/_nx_ui/trust", cookie, """{"action":"approve","pairing_id":"${pairing.id}"}""").responseCode
        assumeTrue("Off Windows, Companion can't keep keys, so it approves nobody", approved == 200)
        val answer = companion().use { it.pairingState(pairing, "phone-1", "x", "1") }
        assertEquals(PairState.APPROVED, answer.state)
        File(folder, "x").writeText("1")
        companion(DavLogin.Token(answer.grant!!)).use {
            assertEquals(listOf("x"), it.names())
            assertEquals(PairState.REVOKED, it.revoke(pairing, "phone-1", "x", "1").state)
        }
        assertThrows(SignInFailed::class.java) { companion(DavLogin.Token(answer.grant!!)).use { it.list("/") } }
    }
}

class PairingTest {
    @Test fun readsTheCodeOfThePc() {
        val pin = "ab".repeat(32)
        val link = PairingLink.parse("nxcompanion://pair?v=1&url=https%3A%2F%2F192.168.1.20%3A8088&token=k7jk8baz577t&fp=$pin&name=MSI%20PC")!!
        assertEquals(PairingLink("https://192.168.1.20:8088", "K7JK-8BAZ-577T", "AB:".repeat(31) + "AB", "MSI PC"), link)
        for (bad in listOf(
            "https://example.com", "nxcompanion://pair?url=http://x&token=a&fp=$pin", "nxcompanion://pair?url=https://x&token=a&fp=ab",
            "nxcompanion://pair?url=https://x&fp=$pin", "", "nxcompanion://other?url=https://x&token=a&fp=$pin",
        )) assertNull(bad, PairingLink.parse(bad))
    }

    /** The same example as in Companion's own tests of `trust.rs`, worked out there. */
    @Test fun codesHaveSixDigits() {
        repeat(50) { assertTrue(Regex("[0-9]{6}").matches(Pairing.new().code("AB".repeat(32)))) }
        val pairing = Pairing("p", "k")
        assertEquals(pairing.code("ab:".repeat(32)), pairing.code("AB".repeat(32)))
    }
}
