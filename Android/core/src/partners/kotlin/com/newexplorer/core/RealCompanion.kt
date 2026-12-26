package com.newexplorer.core

import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import java.io.Closeable
import java.io.File
import java.net.HttpURLConnection
import java.net.URI

/** Companion's own program, with its window's requests made by the test. */
class RealCompanion private constructor(private val process: Process, private val log: File, port: Int, private val window: Int) : Closeable {
    val token = TOKEN
    val address = "https://127.0.0.1:$port"
    val fingerprint by lazy {
        assertThrows(UntrustedServer::class.java) { CompanionBackend(address, DavLogin.Token(token), null).use { it.list("/") } }.fingerprint
    }
    private val cookie by lazy { connection("GET", "/app/").getHeaderField("Set-Cookie").substringBefore(';') }

    class Reply(val code: Int, val data: ByteArray, val headers: Map<String, String>) {
        val text get() = String(data)
        val json get() = Json.obj(text)
    }

    private fun connection(method: String, path: String) =
        (URI("http://127.0.0.1:$window$path").toURL().openConnection() as HttpURLConnection).apply { requestMethod = method }

    /** What the window asks for a click. Files of the phone are under `/api/iphone`. */
    fun window(method: String, path: String, body: Any? = null, headers: Map<String, String> = emptyMap()): Reply = connection(method, path).run {
        setRequestProperty("Cookie", cookie)
        headers.forEach { (name, value) -> setRequestProperty(name, value) }
        val data = body as? ByteArray ?: body?.let { Json.write(it).toByteArray() }
        if (data != null) {
            doOutput = true
            setFixedLengthStreamingMode(data.size)
            setRequestProperty("Content-Type", if (body is ByteArray) "application/octet-stream" else "application/json")
            outputStream.use { it.write(data) }
        }
        val code = responseCode
        val answer = (if (code < 400) inputStream else errorStream)?.use { it.readBytes() } ?: ByteArray(0)
        Reply(code, answer, headerFields.filterKeys { it != null }.map { (name, values) -> name.lowercase() to values[0] }.toMap())
    }

    /** Someone presses Approve. */
    fun approve(pairing: Pairing) = trust("approve", pairing).code == 200

    fun trust(action: String, pairing: Pairing) = window("POST", "/_nx_ui/trust", mapOf("action" to action, "pairing_id" to pairing.id))

    fun log() = log.readText()

    override fun close() {
        process.destroyForcibly().waitFor()
    }

    companion object {
        private const val TOKEN = "K7JK-8BAZ-577T"

        /** Starts the program named in the environment variable [variable], or skips the test. */
        fun start(variable: String, folder: File, shared: File, vararg more: String): RealCompanion {
            val program = System.getenv(variable).orEmpty()
            assumeTrue("$variable isn't set", program.isNotEmpty())
            val ready = File(folder, "ready")
            val log = File(folder, "log")
            val process = ProcessBuilder(
                program, "--root", shared.path, "--bind", "127.0.0.1", "--port", "0", "--ui-port", "0", "--token", TOKEN,
                "--ready-file", ready.path, "--no-browser", "--usb", *more,
            ).redirectErrorStream(true).redirectOutput(log).apply { environment()["HOME"] = File(folder, "home").apply { mkdirs() }.path }.start()
            val until = System.currentTimeMillis() + 10_000
            while (!ready.exists() || !ready.readText().endsWith("\n")) {
                assertTrue(log.readText(), process.isAlive && System.currentTimeMillis() < until)
                Thread.sleep(20)
            }
            val said = ready.readLines().associate { it.substringBefore('=') to it.substringAfter('=').toInt() }
            return RealCompanion(process, log, said.getValue("PORT"), said["UI_PORT"] ?: 0)
        }
    }
}
