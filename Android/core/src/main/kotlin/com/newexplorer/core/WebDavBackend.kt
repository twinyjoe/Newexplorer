package com.newexplorer.core

import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import org.w3c.dom.Element
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import javax.xml.parsers.DocumentBuilderFactory

/** The fingerprint of a certificate as Companion shows it: upper-case pairs joined by colons. */
object Fingerprint {
    fun of(der: ByteArray): String =
        Bytes.hex(MessageDigest.getInstance("SHA-256").digest(der)).uppercase().chunked(2).joinToString(":")

    fun plain(text: String) = text.uppercase().filter { it.isDigit() || it in 'A'..'F' }

    fun same(a: String, b: String) = plain(a).length == 64 && plain(a) == plain(b)
}

/**
 * Accepts a certificate that the system trusts for this host, or exactly the one that was saved. Anything else ends the
 * connection before a password is sent, and says which fingerprint was seen.
 */
internal class PinnedTls(private val host: String, private val pin: String?) : X509TrustManager {
    private val system = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        .apply { init(null as java.security.KeyStore?) }.trustManagers.filterIsInstance<X509TrustManager>().first()

    @Volatile var refused: UntrustedServer? = null
        private set

    @Volatile private var systemTrusted = false

    val socketFactory: javax.net.ssl.SSLSocketFactory =
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(this@PinnedTls), null) }.socketFactory

    /** The name in the certificate counts for a public one. A pinned one is known by itself. */
    val hostnames = HostnameVerifier { name, session ->
        !systemTrusted || okhttp3.internal.tls.OkHostnameVerifier.verify(name, session)
    }

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
        val seen = Fingerprint.of(chain[0].encoded)
        if (pin != null) {
            systemTrusted = false
            if (Fingerprint.same(pin, seen)) return
            refused = UntrustedServer(host, seen, pin)
            throw CertificateException("Another certificate than the saved one")
        }
        try {
            system.checkServerTrusted(chain, authType)
            systemTrusted = true
        } catch (e: CertificateException) {
            refused = UntrustedServer(host, seen, null)
            throw e
        }
    }

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException()
    override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers
}

/** How a WebDAV server knows the person. */
sealed class DavLogin {
    object None : DavLogin()
    class Password(val user: String, val password: String) : DavLogin()
    /** Companion's pairing token, or the grant it gave this phone. */
    class Token(val token: String) : DavLogin()

    internal val header: String?
        get() = when (this) {
            None -> null
            is Password -> Credentials.basic(user, password, Charsets.UTF_8)
            is Token -> "Bearer $token"
        }
}

/** A folder on a WebDAV server. [CompanionBackend] adds what NewExplorer Companion can do beyond that. */
open class WebDavBackend(
    address: String,
    login: DavLogin,
    pin: String? = null,
    name: String? = null,
) : Backend {
    protected val base: HttpUrl = parse(address)
    private val tls = if (base.isHttps) PinnedTls(base.host, pin) else null
    private val authorization = login.header

    protected val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        // A redirect could carry the password to another server.
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(true)
        .apply {
            if (tls != null) {
                // Over the USB cable while this PC is on it.
                if (pin != null) socketFactory(Cable.sockets(pin))
                sslSocketFactory(tls.socketFactory, tls)
                hostnameVerifier(tls.hostnames)
            }
        }
        .build()

    override val title: String = name?.takeIf { it.isNotBlank() } ?: base.host
    override val identity: String = "dav:${base.scheme}://${base.host}:${base.port}${base.encodedPath.trimEnd('/')}"

    protected fun url(path: String, folder: Boolean = false): HttpUrl = base.newBuilder().apply {
        // The base ends with an empty part, which the first name takes.
        if (base.pathSegments.last().isEmpty()) removePathSegment(base.pathSize - 1)
        Paths.parts(path).forEach { addPathSegment(it) }
        if (folder) addPathSegment("")
    }.build()

    protected fun request(url: HttpUrl) = Request.Builder().url(url).header("User-Agent", "NewExplorer-Android").apply {
        if (authorization != null) header("Authorization", authorization)
    }

    @Volatile private var turn = Cable.turn

    protected fun send(request: Request): Response = try {
        val now = Cable.turn
        if (now != turn) {
            turn = now
            client.connectionPool.evictAll()
        }
        client.newCall(request).execute()
    } catch (e: IOException) {
        tls?.refused?.let { throw it }
        throw ExplorerError("“$title” can’t be reached. Check that it is on and on the same network.", e)
    }

    protected fun fail(response: Response, what: String): Nothing {
        val said = runCatching { response.peekBody(400).string() }.getOrDefault("")
            .takeIf { response.header("Content-Type").orEmpty().startsWith("text/plain") }.orEmpty().trim()
        throw when (response.code) {
            401 -> SignInFailed("“$title” didn’t accept the sign-in.")
            403 -> ExplorerError("“$title” doesn’t allow this.")
            404 -> ExplorerError("“$what” is no longer there.")
            412 -> ExplorerError(said.ifEmpty { "“$what” already exists or changed meanwhile." })
            423 -> ExplorerError("“$what” is in use on “$title”.")
            507 -> ExplorerError("“$title” doesn’t have enough space.")
            in 300..399 -> ExplorerError("“$title” points to another address. Enter that address instead.")
            else -> ExplorerError("“$title” answered with an error (${response.code}) for “$what”." + if (said.isEmpty()) "" else " $said")
        }
    }

    private fun properties(path: String, depth: Int): List<Entry>? {
        val body = """<?xml version="1.0" encoding="utf-8"?><D:propfind xmlns:D="DAV:"><D:prop><D:resourcetype/>""" +
            "<D:getcontentlength/><D:getlastmodified/></D:prop></D:propfind>"
        val request = request(url(path, folder = depth == 1)).header("Depth", depth.toString())
            .method("PROPFIND", body.toRequestBody("application/xml; charset=utf-8".toMediaType())).build()
        send(request).use { response ->
            if (response.code == 404) return null
            if (response.code != 207) fail(response, Paths.name(path).ifEmpty { title })
            val text = Bytes.readSome(response.body!!.byteStream(), 64 shl 20, "The folder’s list")
            return DavXml.read(text, base, path, response.request.url)
        }
    }

    override fun list(path: String): List<Entry> =
        properties(path, 1)?.filter { it.path != path } ?: throw ExplorerError("This folder is no longer there.")

    override fun stat(path: String): Entry? {
        if (path == "/") return Entry("", "/", true)
        return properties(path, 0)?.firstOrNull()?.copy(name = Paths.name(path), path = path)
    }

    override fun open(path: String, offset: Long): InputStream {
        val request = request(url(path)).header("Accept-Encoding", "identity")
        if (offset > 0) request.header("Range", "bytes=$offset-")
        val response = send(request.build())
        if (response.code != (if (offset > 0) 206 else 200)) response.use { fail(it, Paths.name(path)) }
        val length = response.header("Content-Length")?.toLongOrNull()
        return object : FilterInputStream(response.body!!.byteStream()) {
            private var got = 0L

            override fun read(): Int = super.read().also { if (it >= 0) got++ else ended() }
            override fun read(b: ByteArray, off: Int, len: Int): Int =
                super.read(b, off, len).also { if (it >= 0) got += it else ended() }

            private fun ended() {
                if (length != null && got != length) throw ExplorerError("The connection to “$title” ended too early.")
            }

            override fun close() = response.close()
        }
    }

    override fun write(path: String, input: InputStream, size: Long?, modified: Long?, meter: Meter): String? {
        val request = request(url(path)).header("If-None-Match", "*").put(StreamBody(input, size, meter)).build()
        send(request).use { if (!it.isSuccessful) fail(it, Paths.name(path)) }
        return null
    }

    override fun makeFolder(path: String) {
        send(request(url(path)).method("MKCOL", null).build()).use {
            if (it.code == 405) throw ExplorerError("“${Paths.name(path)}” already exists.")
            if (!it.isSuccessful) fail(it, Paths.name(path))
        }
    }

    override fun rename(from: String, to: String) {
        val request = request(url(from)).header("Destination", url(to).toString()).header("Overwrite", "F")
            .method("MOVE", null).build()
        send(request).use {
            if (it.code == 412) throw ExplorerError("“${Paths.name(to)}” already exists.")
            if (!it.isSuccessful || it.code == 207) fail(it, Paths.name(from))
        }
    }

    override fun delete(path: String, meter: Meter) {
        if (Paths.parts(path).isEmpty()) throw ExplorerError("This folder can’t be deleted.")
        meter.check()
        send(request(url(path)).delete().build()).use {
            if (it.code == 207) throw ExplorerError("Some items in “${Paths.name(path)}” couldn’t be deleted.")
            if (!it.isSuccessful && it.code != 404) fail(it, Paths.name(path))
        }
    }

    override fun close() {
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    internal class StreamBody(private val input: InputStream, private val size: Long?, private val meter: Meter) : RequestBody() {
        override fun contentType() = "application/octet-stream".toMediaType()
        override fun contentLength() = size ?: -1
        // The source can be read only once, so OkHttp must not send it again by itself.
        override fun isOneShot() = true
        override fun writeTo(sink: BufferedSink) {
            Bytes.pump(input, sink.outputStream(), meter)
        }
    }

    /** An address as the app needs it: complete, and without a password in it. */
    data class Address(val text: String, val host: String, val isHttps: Boolean)

    companion object {
        fun address(typed: String): Address = parse(typed).let { Address(it.toString(), it.host, it.isHttps) }

        internal fun parse(address: String): HttpUrl {
            val text = address.trim().let { if ("://" in it) it else "https://$it" }
            val url = text.toHttpUrlOrNull() ?: throw ExplorerError("This address isn’t complete.")
            return url.newBuilder().query(null).fragment(null).username("").password("").apply {
                if (url.pathSegments.last().isNotEmpty()) addPathSegment("")
            }.build()
        }
    }
}

internal object DavXml {
    private const val DAV = "DAV:"

    fun read(xml: ByteArray, base: HttpUrl, path: String, asked: HttpUrl): List<Entry> {
        // A server has no reason to send a document type, and one could make the parser read local files.
        if ("<!DOCTYPE" in String(xml, Charsets.ISO_8859_1).take(4096).uppercase()) throw ExplorerError("The folder’s list couldn’t be read.")
        val document = try {
            DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                isExpandEntityReferences = false
            }.newDocumentBuilder().parse(xml.inputStream())
        } catch (e: Exception) {
            throw ExplorerError("The folder’s list couldn’t be read.", e)
        }
        val root = base.pathSegments.filter { it.isNotEmpty() }
        val rows = document.getElementsByTagNameNS(DAV, "response")
        return (0 until rows.length).mapNotNull { index ->
            val row = rows.item(index) as Element
            val href = row.text("href") ?: return@mapNotNull null
            val parts = asked.resolve(href.trim())?.pathSegments?.filter { it.isNotEmpty() } ?: return@mapNotNull null
            // An answer about something outside the folder that was asked for is left out.
            if (parts.take(root.size) != root) return@mapNotNull null
            val own = parts.drop(root.size)
            if (own.any { '/' in it || it == "." || it == ".." }) return@mapNotNull null
            val item = "/" + own.joinToString("/")
            if (item != path.trimEnd('/').ifEmpty { "/" } && Paths.parent(item) != path.trimEnd('/').ifEmpty { "/" }) return@mapNotNull null
            val folder = row.getElementsByTagNameNS(DAV, "collection").length > 0
            Entry(
                own.lastOrNull().orEmpty(), item, folder,
                if (folder) null else row.text("getcontentlength")?.trim()?.toLongOrNull(),
                row.text("getlastmodified")?.let(::date),
            )
        }
    }

    private fun Element.text(name: String): String? = getElementsByTagNameNS(DAV, name).item(0)?.textContent

    fun date(text: String): Long? =
        runCatching { ZonedDateTime.parse(text.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { Instant.parse(text.trim()).toEpochMilli() }.getOrNull()
}
