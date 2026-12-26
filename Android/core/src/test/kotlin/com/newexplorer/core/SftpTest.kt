package com.newexplorer.core

import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.sftp.server.SftpSubsystemFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.KeyPairGenerator
import java.util.Base64

class SftpTest {
    @get:Rule val temporary = TemporaryFolder()
    private val folder by lazy { temporary.newFolder("server") }
    private val passwords = ArrayList<String>()
    private val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val server = SshServer.setUpDefaultServer()

    @Before fun start() {
        server.host = "127.0.0.1"
        server.port = 0
        server.keyPairProvider = SimpleGeneratorHostKeyProvider()
        server.subsystemFactories = listOf(SftpSubsystemFactory())
        server.fileSystemFactory = VirtualFileSystemFactory(folder.toPath())
        server.setPasswordAuthenticator { user, password, _ ->
            passwords += password
            user == "amine" && password == "right"
        }
        server.setPublickeyAuthenticator { user, key, _ -> user == "amine" && key == keys.public }
        server.start()
    }

    @After fun stop() = server.stop(true)

    private fun login(password: String = "right", key: String? = null) = SftpLogin("127.0.0.1", "amine", password, key, server.port)

    private fun hostKey(): String = assertThrows(UntrustedServer::class.java) { SftpBackend(login(), null).use { it.list("/") } }.fingerprint

    @Test fun nothingIsSentBeforeTheHostKeyIsAccepted() {
        val seen = hostKey()
        assertTrue(seen, Regex("SHA256:[A-Za-z0-9+/]{43}").matches(seen))
        val changed = assertThrows(UntrustedServer::class.java) { SftpBackend(login(), "SHA256:other").use { it.list("/") } }
        assertEquals("SHA256:other", changed.saved)
        assertEquals(emptyList<String>(), passwords)
    }

    @Test fun files() = SftpBackend(login(), hostKey()).use {
        checkServer(it, folder, temporary.local("phone"), Journal(File(temporary.root, "journal")))
    }

    @Test fun aWrongPasswordSaysSo() {
        val key = hostKey()
        assertThrows(SignInFailed::class.java) { SftpBackend(login("wrong"), key).use { it.list("/") } }
    }

    @Test fun signsInWithAKey() {
        val pem = "-----BEGIN PRIVATE KEY-----\n" + Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(keys.private.encoded) +
            "\n-----END PRIVATE KEY-----\n"
        File(folder, "x").writeText("1")
        SftpBackend(login("", pem), hostKey()).use { assertEquals(listOf("x"), it.names()) }
    }

    @Test fun deletingALinkKeepsItsTarget() {
        File(folder, "keep").mkdir()
        File(folder, "keep/x").writeText("1")
        File(folder, "d").mkdir()
        java.nio.file.Files.createSymbolicLink(File(folder, "d/link").toPath(), File(folder, "keep").toPath())
        SftpBackend(login(), hostKey()).use { it.delete("/d") }
        assertEquals(listOf("keep"), folder.list()!!.toList())
        assertTrue(File(folder, "keep/x").exists())
    }
}
