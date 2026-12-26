package com.newexplorer.core

import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.common.KeyType
import net.schmizz.sshj.sftp.FileAttributes
import net.schmizz.sshj.sftp.FileMode
import net.schmizz.sshj.sftp.OpenMode
import net.schmizz.sshj.sftp.Response
import net.schmizz.sshj.sftp.SFTPClient
import net.schmizz.sshj.sftp.SFTPException
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import net.schmizz.sshj.userauth.UserAuthException
import net.schmizz.sshj.userauth.password.PasswordUtils
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Security
import java.util.EnumSet

/** @param privateKey an OpenSSH, PEM or PuTTY key as text. Null signs in with the password. */
data class SftpLogin(
    val host: String,
    val user: String,
    val password: String = "",
    val privateKey: String? = null,
    val port: Int = 22,
)

/** Files on an SSH server. [hostKey] is the server's saved fingerprint, `SHA256:…`, checked before anything is sent. */
class SftpBackend(private val login: SftpLogin, private val hostKey: String?, private val start: String = "/", name: String? = null) : Backend {
    override val title = name?.takeIf { it.isNotBlank() } ?: login.host
    override val identity = "sftp:${login.user}@${login.host.lowercase()}:${login.port}"
    override fun absolute(path: String) = real(path)

    private var ssh: SSHClient? = null
    private var sftp: SFTPClient? = null

    private fun real(path: String): String = Paths.parts(path).fold(start.trimEnd('/').ifEmpty { "/" }, Paths::child)

    @Synchronized private fun client(): SFTPClient {
        sftp?.let { if (ssh?.isConnected == true) return it }
        close()
        var seen: String? = null
        val next = SSHClient(DefaultConfig()).apply {
            connectTimeout = 8000
            timeout = 30_000
            addHostKeyVerifier(object : HostKeyVerifier {
                override fun verify(host: String, port: Int, key: PublicKey): Boolean {
                    seen = fingerprint(key)
                    return seen == hostKey
                }

                override fun findExistingAlgorithms(host: String, port: Int): List<String> = emptyList()
            })
        }
        try {
            words(title) {
                next.connect(login.host, login.port)
                val secret = PasswordUtils.createOneOff(login.password.toCharArray())
                if (login.privateKey == null) {
                    next.authPassword(login.user, login.password)
                } else {
                    next.authPublickey(login.user, next.loadKeys(login.privateKey, null, secret))
                }
                next.useCompression()
                sftp = next.newSFTPClient().apply { fileTransfer.preserveAttributes = false }
            }
        } catch (e: Exception) {
            runCatching { next.close() }
            val key = seen
            if (key != null && key != hostKey) throw UntrustedServer(login.host, key, hostKey)
            throw e
        }
        ssh = next
        return sftp!!
    }

    private fun <T> run(what: String, body: (SFTPClient) -> T): T = words(what.ifEmpty { title }) { body(client()) }

    private fun <T> words(what: String, body: () -> T): T {
        try {
            return body()
        } catch (_: UserAuthException) {
            throw SignInFailed("“$title” didn’t accept the sign-in.")
        } catch (e: SFTPException) {
            throw when (e.statusCode) {
                Response.StatusCode.NO_SUCH_FILE, Response.StatusCode.NO_SUCH_PATH -> ExplorerError("“$what” is no longer there.", e)
                Response.StatusCode.PERMISSION_DENIED -> ExplorerError("“$title” doesn’t allow this for “$what”.", e)
                Response.StatusCode.FILE_ALREADY_EXISTS -> ExplorerError("“$what” already exists.", e)
                else -> ExplorerError("“$title” answered with an error for “$what”.", e)
            }
        } catch (e: IOException) {
            throw ExplorerError("“$title” can’t be reached. Check the address and that it is on.", e)
        }
    }

    private fun entry(name: String, path: String, info: FileAttributes): Entry {
        val folder = info.type == FileMode.Type.DIRECTORY
        return Entry(name, path, folder, if (folder) null else info.size, info.mtime * 1000)
    }

    override fun list(path: String): List<Entry> = run(Paths.name(path)) { sftp ->
        sftp.ls(real(path)).filter { it.name != "." && it.name != ".." && '/' !in it.name }.mapNotNull {
            // A link shows what it points to. A broken one is left out.
            val info = if (it.attributes.type == FileMode.Type.SYMLINK) sftp.statExistence(it.path) else it.attributes
            info?.let { found -> entry(it.name, Paths.child(path, it.name), found) }
        }
    }

    override fun stat(path: String): Entry? = run(Paths.name(path)) { sftp ->
        sftp.statExistence(real(path))?.let { entry(Paths.name(path), path, it) }
    }

    override fun open(path: String, offset: Long): InputStream = run(Paths.name(path)) { sftp ->
        val file = sftp.open(real(path), EnumSet.of(OpenMode.READ))
        // Several requests are under way at once, so a slow line isn't waited for block by block.
        val input = file.ReadAheadRemoteFileInputStream(16, offset)
        object : InputStream() {
            override fun read(): Int = words(Paths.name(path)) { input.read() }
            override fun read(b: ByteArray, off: Int, len: Int): Int = words(Paths.name(path)) { input.read(b, off, len) }
            override fun close() {
                runCatching { input.close() }
                runCatching { file.close() }
            }
        }
    }

    override fun write(path: String, input: InputStream, size: Long?, modified: Long?, meter: Meter): String? {
        run(Paths.name(path)) { sftp ->
            sftp.open(real(path), EnumSet.of(OpenMode.WRITE, OpenMode.CREAT, OpenMode.EXCL)).use { file ->
                file.RemoteFileOutputStream(0, 16).use { Bytes.pump(input, it, meter) }
            }
            if (modified != null) runCatching {
                val seconds = modified / 1000
                sftp.setattr(real(path), FileAttributes.Builder().withAtimeMtime(seconds, seconds).build())
            }
        }
        return null
    }

    override fun makeFolder(path: String) = run(Paths.name(path)) { sftp ->
        if (sftp.statExistence(real(path)) != null) throw ExplorerError("“${Paths.name(path)}” already exists.")
        sftp.mkdir(real(path))
    }

    override fun rename(from: String, to: String) = run(Paths.name(from)) { sftp ->
        // Some servers replace without a word, so the name is looked up first.
        if (link(sftp, real(to)) != null) throw ExplorerError("“${Paths.name(to)}” already exists.")
        sftp.rename(real(from), real(to))
    }

    private fun link(sftp: SFTPClient, path: String): FileAttributes? = try {
        sftp.lstat(path)
    } catch (e: SFTPException) {
        if (e.statusCode == Response.StatusCode.NO_SUCH_FILE) null else throw e
    }

    override fun delete(path: String, meter: Meter) {
        if (Paths.parts(path).isEmpty()) throw ExplorerError("This folder can’t be deleted.")
        run(Paths.name(path)) { remove(it, real(path), meter) }
    }

    private fun remove(sftp: SFTPClient, path: String, meter: Meter) {
        meter.check()
        val info = link(sftp, path) ?: return
        if (info.type != FileMode.Type.DIRECTORY) {
            sftp.rm(path)
            return
        }
        sftp.ls(path).filter { it.name != "." && it.name != ".." }.forEach { remove(sftp, it.path, meter) }
        sftp.rmdir(path)
    }

    @Synchronized override fun close() {
        runCatching { sftp?.close() }
        runCatching { ssh?.close() }
        sftp = null
        ssh = null
    }

    companion object {
        /**
         * Android's own "BC" provider lacks what SSH needs. This one takes its name, at the end of the list, so everything
         * else, TLS for one, stays with Android's.
         */
        fun prepare() {
            Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
            Security.addProvider(BouncyCastleProvider())
        }

        /** As `ssh-keygen -l` shows it. */
        fun fingerprint(key: PublicKey): String {
            val blob = Buffer.PlainBuffer().apply { KeyType.fromKey(key).putPubKeyIntoBuffer(key, this) }.compactData
            val hash = MessageDigest.getInstance("SHA-256").digest(blob)
            return "SHA256:" + java.util.Base64.getEncoder().withoutPadding().encodeToString(hash)
        }
    }
}
