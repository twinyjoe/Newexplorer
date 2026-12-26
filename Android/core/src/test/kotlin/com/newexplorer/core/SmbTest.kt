package com.newexplorer.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.ServerSocket
import java.net.Socket

/** Against a real Samba server, when `smbd` and `smbpasswd` are installed. Skipped without them. */
class SmbTest {
    @get:Rule val temporary = TemporaryFolder()
    private val folder by lazy { temporary.newFolder("shared") }
    private var process: Process? = null
    private var port = 0
    private val user = System.getProperty("user.name")

    @Before fun start() {
        val smbd = listOf("/usr/sbin/smbd", "/usr/local/sbin/smbd").firstOrNull { File(it).canExecute() }
        assumeTrue("Samba isn't installed", smbd != null)
        port = ServerSocket(0).use { it.localPort }
        val state = temporary.newFolder("state")
        val config = File(temporary.root, "smb.conf")
        config.writeText(
            """
            [global]
            server role = standalone server
            smb ports = $port
            interfaces = 127.0.0.1
            bind interfaces only = yes
            private dir = $state
            lock directory = $state
            state directory = $state
            cache directory = $state
            pid directory = $state
            ncalrpc dir = $state/rpc
            log file = $state/log
            passdb backend = smbpasswd:$state/smbpasswd
            load printers = no
            disable spoolss = yes
            [Shared]
            path = $folder
            read only = no
            [hidden$]
            path = $folder
            """.trimIndent(),
        )
        val add = ProcessBuilder("smbpasswd", "-c", config.path, "-L", "-s", "-a", user).redirectErrorStream(true).start()
        add.outputStream.use { it.write("right\nright\n".toByteArray()) }
        val said = String(add.inputStream.readBytes())
        assumeTrue("Samba took no password: $said", add.waitFor() == 0)
        process = ProcessBuilder(smbd, "-F", "-s", config.path).redirectErrorStream(true)
            .redirectOutput(File(temporary.root, "smbd.log")).start()
        val until = System.currentTimeMillis() + 10_000
        while (runCatching { Socket("127.0.0.1", port).close() }.isFailure) {
            assumeTrue("Samba didn't start", process!!.isAlive && System.currentTimeMillis() < until)
            Thread.sleep(50)
        }
    }

    @After fun stop() {
        process?.descendants()?.forEach { it.destroy() }
        process?.destroy()
        process?.waitFor()
    }

    private fun login(password: String = "right") = SmbLogin("127.0.0.1", user, password, port = port)

    @Test fun files() = SmbBackend(login(), "Shared").use {
        checkServer(it, folder, temporary.local("phone"), Journal(File(temporary.root, "journal")))
    }

    @Test fun listsShares() = assertEquals(listOf("Shared"), SmbBackend.shares(login()))

    @Test fun saysWhatIsWrong() {
        assertThrows(SignInFailed::class.java) { SmbBackend.shares(login("wrong")) }
        assertThrows(ExplorerError::class.java) { SmbBackend(login(), "None").use { it.list("/") } }
        assertThrows(ExplorerError::class.java) { SmbBackend(login().copy(port = 1), "Shared").use { it.list("/") } }
    }

    @Test fun aLostConnectionComesBackForReading() = SmbBackend(login(), "Shared").use {
        File(folder, "x").writeText("1")
        assertEquals(listOf("x"), it.names())
        process!!.children().forEach { child -> child.destroyForcibly() }
        Thread.sleep(500)
        assertEquals(listOf("x"), it.names())
    }
}
