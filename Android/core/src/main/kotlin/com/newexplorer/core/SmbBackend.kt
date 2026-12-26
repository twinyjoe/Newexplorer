package com.newexplorer.core

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mserref.NtStatus
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.msfscc.fileinformation.FileAllInformation
import com.hierynomus.msfscc.fileinformation.FileBasicInformation
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.protocol.commons.EnumWithValue
import com.hierynomus.security.bc.BCSecurityProvider
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.auth.NtlmAuthenticator
import com.hierynomus.smbj.common.SMBRuntimeException
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import com.rapid7.client.dcerpc.mssrvs.ServerService
import com.rapid7.client.dcerpc.transport.SMBTransportFactories
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.EnumSet
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/** Where and as whom to sign in on a Windows PC, a Mac or a NAS. */
data class SmbLogin(val host: String, val user: String, val password: String, val domain: String = "", val port: Int = 445)

/** A shared folder of a Windows PC, a Mac or a NAS. */
class SmbBackend(private val login: SmbLogin, private val share: String, name: String? = null) : Backend {
    override val title = "${name?.takeIf { it.isNotBlank() } ?: login.host}/$share"
    override val identity = "smb:${login.host.lowercase()}:${login.port}/${share.lowercase()}"
    override val ignoresCase get() = true

    private var link: Link? = null

    @Synchronized private fun disk(): DiskShare {
        link?.let { if (it.connection.isConnected && it.disk?.isConnected == true) return it.disk!! }
        link?.close()
        link = null
        val next = Link.open(login)
        try {
            next.disk = words(share) { next.session.connectShare(share) } as? DiskShare
                ?: throw ExplorerError("“$share” isn’t a shared folder.")
        } catch (e: Throwable) {
            next.close()
            throw e
        }
        link = next
        return next.disk!!
    }

    /** Runs a request, once more on a new connection when the old one was lost before the request did anything. */
    private fun <T> run(what: String, again: Boolean = true, body: (DiskShare) -> T): T = try {
        words(what) { body(disk()) }
    } catch (e: Unreachable) {
        if (!again) throw e
        synchronized(this) {
            link?.close()
            link = null
        }
        words(what) { body(disk()) }
    }

    private fun raw(path: String) = Paths.parts(path).joinToString("\\")

    override fun list(path: String): List<Entry> = run(Paths.name(path).ifEmpty { share }) { disk ->
        disk.list(raw(path)).filter { it.fileName != "." && it.fileName != ".." }.map {
            val folder = has(it.fileAttributes, FileAttributes.FILE_ATTRIBUTE_DIRECTORY)
            Entry(it.fileName, Paths.child(path, it.fileName), folder, if (folder) null else it.endOfFile, it.lastWriteTime.toEpochMillis())
        }
    }

    private fun information(path: String): FileAllInformation? = run(Paths.name(path)) { disk ->
        try {
            disk.getFileInformation(raw(path))
        } catch (e: SMBApiException) {
            if (e.status in missing) null else throw e
        }
    }

    override fun stat(path: String): Entry? {
        if (path == "/") return Entry("", "/", true)
        val info = information(path) ?: return null
        val folder = info.standardInformation.isDirectory
        return Entry(
            Paths.name(path), path, folder, if (folder) null else info.standardInformation.endOfFile,
            info.basicInformation.lastWriteTime.toEpochMillis(),
        )
    }

    override fun revision(path: String): String? {
        val info = information(path) ?: return null
        val folder = info.standardInformation.isDirectory
        // The file's own number on the PC, so another file with the same size and date isn't taken for this one.
        val number = info.internalInformation.indexNumber
        val size = if (folder) null else info.standardInformation.endOfFile
        return "$folder|$size|${info.basicInformation.lastWriteTime.windowsTimeStamp}|$number"
    }

    override fun open(path: String, offset: Long): InputStream = run(Paths.name(path)) { disk ->
        val file = disk.openFile(
            raw(path), EnumSet.of(AccessMask.GENERIC_READ), null, EnumSet.of(SMB2ShareAccess.FILE_SHARE_READ),
            SMB2CreateDisposition.FILE_OPEN, null,
        )
        object : InputStream() {
            private var at = offset
            private val one = ByteArray(1)

            override fun read(): Int = if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 255

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                val count = words(Paths.name(path)) { file.read(b, at, off, minOf(len, 1 shl 20)) }
                if (count > 0) at += count
                return count
            }

            override fun close() {
                runCatching { file.close() }
            }
        }
    }

    override fun write(path: String, input: InputStream, size: Long?, modified: Long?, meter: Meter): String? {
        run(Paths.name(path), again = false) { disk ->
            disk.openFile(
                raw(path), EnumSet.of(AccessMask.GENERIC_WRITE, AccessMask.FILE_READ_ATTRIBUTES), null,
                EnumSet.noneOf(SMB2ShareAccess::class.java), SMB2CreateDisposition.FILE_CREATE,
                EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE),
            ).use { file ->
                val buffer = ByteArray(1 shl 20)
                var at = 0L
                while (true) {
                    meter.check()
                    val count = input.read(buffer)
                    if (count < 0) break
                    var sent = 0
                    while (sent < count) {
                        val more = file.write(buffer, at, sent, count - sent)
                        if (more <= 0) throw ExplorerError("“$title” stopped taking the file.")
                        sent += more.toInt()
                        at += more
                    }
                    meter.add(count.toLong())
                }
                file.flush()
                if (modified != null) {
                    val time = com.hierynomus.msdtyp.FileTime.ofEpochMillis(modified)
                    val keep = FileBasicInformation.DONT_SET
                    runCatching { file.setFileInformation(FileBasicInformation(keep, keep, time, keep, 0)) }
                }
            }
        }
        return null
    }

    override fun makeFolder(path: String) = run(Paths.name(path), again = false) { it.mkdir(raw(path)) }

    override fun rename(from: String, to: String) = run(Paths.name(from), again = false) { disk ->
        disk.open(
            raw(from), EnumSet.of(AccessMask.DELETE, AccessMask.FILE_READ_ATTRIBUTES), null, SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN, null,
        ).use { it.rename(raw(to), false) }
    }

    override fun delete(path: String, meter: Meter) {
        if (Paths.parts(path).isEmpty()) throw ExplorerError("This folder can’t be deleted.")
        remove(stat(path) ?: return, meter)
    }

    private fun remove(entry: Entry, meter: Meter) {
        meter.check()
        if (entry.isFolder) {
            val info = information(entry.path) ?: return
            // A link to another folder goes alone. What it points to stays.
            if (!has(info.basicInformation.fileAttributes, FileAttributes.FILE_ATTRIBUTE_REPARSE_POINT)) {
                list(entry.path).forEach { remove(it, meter) }
            }
            run(entry.name, again = false) { it.rmdir(raw(entry.path), false) }
        } else {
            run(entry.name, again = false) { it.rm(raw(entry.path)) }
        }
    }

    @Synchronized override fun close() {
        link?.close()
        link = null
    }

    private class Unreachable(host: String, cause: Throwable) :
        ExplorerError("“$host” can’t be reached. Check that it is on, on the same network and shares files.", cause)

    private fun <T> words(what: String, body: () -> T): T = words(login.host, what, body)

    private class Link(val connection: Connection, val session: Session, private val client: SMBClient) {
        var disk: DiskShare? = null

        fun close() {
            runCatching { disk?.close() }
            runCatching { session.close() }
            runCatching { connection.close(true) }
            runCatching { client.close() }
        }

        companion object {
            fun open(login: SmbLogin): Link {
                val config = SmbConfig.builder().withTimeout(30, TimeUnit.SECONDS).withSoTimeout(35, TimeUnit.SECONDS)
                    .withSocketFactory(QuickSockets)
                    // What smbj picks on Android by itself. Said here, the tests on a computer sign in the same way.
                    .withAuthenticators(NtlmAuthenticator.Factory()).withSecurityProvider(BCSecurityProvider()).build()
                val client = SMBClient(config)
                return try {
                    words(login.host, login.host) {
                        val connection = client.connect(login.host, login.port)
                        val who = if (login.user.isEmpty()) AuthenticationContext.guest()
                        else AuthenticationContext(login.user, login.password.toCharArray(), login.domain)
                        Link(connection, connection.authenticate(who), client)
                    }
                } catch (e: Throwable) {
                    client.close()
                    throw e
                }
            }
        }
    }

    /** A computer that is off answers within five seconds instead of minutes. */
    private object QuickSockets : SocketFactory() {
        override fun createSocket() = Socket()
        override fun createSocket(host: String, port: Int) = Socket().apply { connect(InetSocketAddress(host, port), 5000) }
        override fun createSocket(host: java.net.InetAddress, port: Int) =
            Socket().apply { connect(InetSocketAddress(host, port), 5000) }
        override fun createSocket(host: String, port: Int, from: java.net.InetAddress?, own: Int) = createSocket(host, port)
        override fun createSocket(host: java.net.InetAddress, port: Int, from: java.net.InetAddress?, own: Int) = createSocket(host, port)
    }

    companion object {
        private val missing = setOf(NtStatus.STATUS_OBJECT_NAME_NOT_FOUND, NtStatus.STATUS_OBJECT_PATH_NOT_FOUND, NtStatus.STATUS_NO_SUCH_FILE)

        private fun has(attributes: Long, one: FileAttributes) = EnumWithValue.EnumUtils.isSet(attributes, one)

        /** The shared folders of a computer, without the hidden ones of Windows (`C$`). */
        fun shares(login: SmbLogin): List<String> {
            val link = Link.open(login)
            try {
                return words(login.host, login.host) {
                    val service = ServerService(SMBTransportFactories.SRVSVC.getTransport(link.session))
                    // The lowest bits hold the kind: 0 is a folder, 1 a printer.
                    service.shares1.filter { it.type and 0xFFFF == 0 && !it.netName.endsWith("$") }.map { it.netName }.sorted()
                }
            } finally {
                link.close()
            }
        }

        private fun <T> words(host: String, what: String, body: () -> T): T {
            try {
                return body()
            } catch (e: SMBApiException) {
                throw when (e.status) {
                    NtStatus.STATUS_LOGON_FAILURE, NtStatus.STATUS_ACCOUNT_DISABLED,
                    NtStatus.STATUS_PASSWORD_EXPIRED,
                    -> SignInFailed("“$host” didn’t accept the user name or password. A Windows Hello PIN doesn’t work here.")
                    NtStatus.STATUS_ACCESS_DENIED -> ExplorerError("“$host” doesn’t allow this for “$what”.", e)
                    NtStatus.STATUS_OBJECT_NAME_COLLISION -> ExplorerError("“$what” already exists.", e)
                    NtStatus.STATUS_BAD_NETWORK_NAME -> ExplorerError("“$host” has no shared folder named “$what”.", e)
                    NtStatus.STATUS_SHARING_VIOLATION -> ExplorerError("“$what” is open in another program on “$host”.", e)
                    NtStatus.STATUS_DISK_FULL -> ExplorerError("“$host” doesn’t have enough space.", e)
                    in missing -> ExplorerError("“$what” is no longer there.", e)
                    else -> ExplorerError("“$host” answered with an error for “$what” (${e.status}).", e)
                }
            } catch (e: IOException) {
                throw Unreachable(host, e)
            } catch (e: SMBRuntimeException) {
                throw Unreachable(host, e)
            }
        }
    }
}
