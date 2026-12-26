package com.newexplorer.core

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.InputStream
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * What the QR code on Companion's Home page holds:
 * `nxcompanion://pair?v=1&url=https://…&token=…&fp=<64 hex digits>&name=<PC name>`.
 */
data class PairingLink(val address: String, val token: String, val fingerprint: String, val pcName: String) {
    companion object {
        fun parse(text: String): PairingLink? {
            val uri = runCatching { URI(text.trim()) }.getOrNull() ?: return null
            if (!uri.scheme.equals("nxcompanion", true) || !uri.host.equals("pair", true)) return null
            val values = uri.rawQuery.orEmpty().split('&').mapNotNull {
                val key = it.substringBefore('=')
                val value = runCatching { URLDecoder.decode(it.substringAfter('=', "").replace("+", "%2B"), "UTF-8") }.getOrNull()
                value?.let { key to value.trim() }
            }.toMap()
            val address = values["url"].orEmpty()
            val target = runCatching { URI(address) }.getOrNull()
            if (target == null || !target.scheme.equals("https", true) || target.host.isNullOrEmpty()) return null
            val token = token(values["token"].orEmpty())
            val pin = Fingerprint.plain(values["fp"].orEmpty())
            if (token.isEmpty() || pin.length != 64) return null
            return PairingLink(address, token, pin.chunked(2).joinToString(":"), values["name"].orEmpty().take(64))
        }

        /** The token as the PC shows it (`K7JK-8BAZ-577T`), however it was typed. */
        fun token(typed: String): String {
            val plain = typed.trim().uppercase().filter { it != '-' && it != ' ' }
            val usual = plain.length == 12 && plain.all { it in 'A'..'Z' || it in '0'..'9' }
            return if (usual) plain.chunked(4).joinToString("-") else typed.trim()
        }
    }
}

/** What a paired phone keeps about one PC. [id] and [key] prove the pairing. The PC adds the grant once it approved. */
data class Pairing(val id: String, val key: String) {
    /** The six digits that both sides show. */
    fun code(fingerprint: String): String {
        val text = "NX76-pair|$id|$key|${Fingerprint.plain(fingerprint)}"
        val hash = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        val number = (0..3).fold(0L) { n, i -> (n shl 8) or (hash[i].toLong() and 255) } % 1_000_000
        return number.toString().padStart(6, '0')
    }

    companion object {
        fun new() = Pairing(random(16), random(32))

        private fun random(bytes: Int) = Bytes.hex(ByteArray(bytes).also { SecureRandom().nextBytes(it) })
    }
}

/** [OLD] is Companion before Build 76: it asks nobody, keeps the phone's key at once, and gives no grant. */
enum class PairState { PENDING, APPROVED, REVOKED, UNKNOWN, OLD }

data class PairAnswer(val state: PairState, val code: String?, val grant: String?)

data class CompanionInfo(val pcName: String, val folder: String, val version: String, val features: Set<String>)

/**
 * The folder that NewExplorer Companion shares from a Windows PC, over HTTPS with the certificate from its QR code.
 * The requests are the iPhone app's own (`Companion/src/server.rs`), so the PC needs no change.
 */
class CompanionBackend(
    address: String,
    login: DavLogin,
    val fingerprint: String?,
    name: String? = null,
) : WebDavBackend(address, login, fingerprint, name) {
    override val identity = "companion:" + (fingerprint?.let(Fingerprint::plain) ?: super.identity)
    override val ignoresCase get() = true

    private fun api(path: String, vararg query: Pair<String, String>) = url("/_nx/v1/$path").newBuilder().apply {
        query.forEach { (key, value) -> addQueryParameter(key, value) }
    }.build()

    private fun json(request: Request, what: String): Map<String, Any?> = send(request).use {
        if (!it.isSuccessful) fail(it, what)
        Json.obj(String(Bytes.readSome(it.body!!.byteStream(), 64 shl 20, "The PC’s answer")))
    }

    fun info(): CompanionInfo {
        val caps = json(request(api("caps")).build(), title)
        if (caps["protocol"] != 1L) throw ExplorerError("“$title” isn’t a NewExplorer Companion that this app knows.")
        val features = (caps["features"] as? List<*>).orEmpty().filterIsInstance<String>().toSet()
        return CompanionInfo(caps["hostname"].toString(), caps["root_name"].toString(), caps["version"].toString(), features)
    }

    // MARK: Pairing

    private fun pairing(path: String, pairing: Pairing, phone: String, name: String, version: String): PairAnswer {
        val request = request(api(path))
            .header("X-NX-Pairing-Id", pairing.id).header("X-NX-Phone-Key", pairing.key)
            .header("X-NX-Phone-Id", phone).header("X-NX-Phone-Name", java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20"))
            .header("X-NX-Phone-Version", version)
            .post(ByteArray(0).toRequestBody()).build()
        send(request).use { response ->
            if (response.code == 204) return PairAnswer(PairState.OLD, null, null)
            val body = runCatching { Json.obj(response.body!!.string()) }.getOrNull()
            val state = when (body?.get("state")) {
                "pending" -> PairState.PENDING
                "approved" -> PairState.APPROVED
                "revoked" -> PairState.REVOKED
                "unknown" -> PairState.UNKNOWN
                else -> fail(response, title)
            }
            val grant = (body["share_grant"] as? String)?.takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
            return PairAnswer(state, body["code"] as? String, grant)
        }
    }

    /** Asks the PC to trust this phone. Someone has to press Approve on the PC, after comparing the code. */
    fun offer(pairing: Pairing, phone: String, name: String, version: String) = pairing("phone-key", pairing, phone, name, version)

    fun pairingState(pairing: Pairing, phone: String, name: String, version: String) = pairing("pairing", pairing, phone, name, version)

    fun revoke(pairing: Pairing, phone: String, name: String, version: String) = pairing("pairing/revoke", pairing, phone, name, version)

    // MARK: Files

    override fun list(path: String): List<Entry> {
        val answer = json(request(api("list", "path" to path)).build(), Paths.name(path).ifEmpty { title })
        return (answer["entries"] as? List<*>).orEmpty().mapNotNull { row ->
            val item = row as? Map<*, *> ?: return@mapNotNull null
            val name = item["name"] as? String ?: return@mapNotNull null
            entry(item, name, Paths.child(path, name))
        }
    }

    override fun stat(path: String): Entry? {
        if (path == "/") return Entry("", "/", true)
        send(request(api("stat", "path" to path)).build()).use {
            if (it.code == 404) return null
            if (!it.isSuccessful) fail(it, Paths.name(path))
            // The PC gives the name as it is on the disk, which may have other capitals.
            val item = Json.obj(it.body!!.string())
            val name = item["name"] as? String ?: Paths.name(path)
            return entry(item, name, Paths.child(Paths.parent(path), name))
        }
    }

    private fun entry(item: Map<*, *>, name: String, path: String): Entry {
        val folder = item["is_dir"] == true
        val seconds = (item["mtime"] as? Number)?.toDouble()
        return Entry(name, path, folder, if (folder) null else (item["size"] as? Number)?.toLong(), seconds?.let { Math.round(it * 1000) })
    }

    // The PC's own stamp of a file (X-NX-Revision). It has none for folders.
    override fun revision(path: String): String? {
        val entry = stat(path) ?: return null
        if (entry.isFolder) return "true|null|${entry.modified}"
        send(request(url(path)).head().build()).use {
            if (it.code == 404) return null
            if (!it.isSuccessful) fail(it, entry.name)
            return it.header("X-NX-Revision") ?: super.revision(path)
        }
    }

    /** The PC checks the version and swaps the files itself, so nothing can come between. Folders go the usual way. */
    override fun replace(from: String, to: String, revision: String): Boolean {
        if (revision.length != 64) return false
        val request = request(url(from)).header("Destination", url(to).toString()).header("Overwrite", "T")
            .header("X-NX-Dest-Revision", revision).method("MOVE", null).build()
        send(request).use {
            if (it.code == 409 || it.code == 412) throw ExplorerError("“${Paths.name(to)}” changed in the meantime, so it was kept.")
            if (!it.isSuccessful) fail(it, Paths.name(to))
        }
        return true
    }

    /**
     * In pieces, each at its own offset. The PC compares the whole file's SHA-256 before it keeps it. A piece whose answer
     * got lost is sent again to the same place, and a lost final answer is asked for instead of guessed.
     */
    override fun write(path: String, input: InputStream, size: Long?, modified: Long?, meter: Meter): String? {
        if (size == null) return super.write(path, input, null, modified, meter)
        val start = Json.write(mapOf("path" to path, "size" to size, "overwrite" to false))
        val upload = json(request(api("upload/init")).post(start.toRequestBody(JSON)).build(), Paths.name(path))
        val id = upload["id"] as? String ?: throw ExplorerError("“$title” didn’t start the copy.")
        if (id.any { !it.isLetterOrDigit() && it != '-' }) throw ExplorerError("“$title” didn’t start the copy.")
        val piece = ((upload["chunk_size"] as? Number)?.toLong() ?: 0).coerceIn(256 * 1024L, 8L shl 20).toInt()
        var committed = false
        try {
            val sha = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(piece)
            var offset = 0L
            while (offset < size) {
                meter.check()
                val count = fill(input, buffer, minOf(piece.toLong(), size - offset).toInt())
                if (count == 0) throw ExplorerError("The file became shorter while it was being copied.")
                sha.update(buffer, 0, count)
                patiently(meter) {
                    val request = request(api("upload/$id", "offset" to offset.toString()))
                        .put(buffer.toRequestBody(BINARY, 0, count)).build()
                    val written = json(request, Paths.name(path))["written"] as? Number
                    if (written?.toLong() != count.toLong()) throw ExplorerError("“$title” didn’t take a piece of the file.")
                }
                offset += count
                meter.add(count.toLong())
            }
            if (input.read() >= 0) throw ExplorerError("The file became longer while it was being copied.")
            val digest = Bytes.hex(sha.digest())
            meter.stage = "Checking"
            commit(id, digest, meter)
            committed = true
            return digest
        } finally {
            meter.stage = null
            if (!committed) runCatching { send(request(api("upload/$id")).delete().build()).close() }
        }
    }

    private fun fill(input: InputStream, buffer: ByteArray, wanted: Int): Int {
        var count = 0
        while (count < wanted) {
            val more = input.read(buffer, count, wanted - count)
            if (more < 0) break
            count += more
        }
        return count
    }

    private fun commit(id: String, digest: String, meter: Meter) {
        val slow = client.newBuilder().readTimeout(10, java.util.concurrent.TimeUnit.MINUTES).build()
        val request = request(api("upload/$id/commit")).post(Json.write(mapOf("sha256" to digest)).toRequestBody(JSON)).build()
        val answer = try {
            slow.newCall(request).execute().use {
                if (!it.isSuccessful) fail(it, title)
                Json.obj(it.body!!.string())
            }
        } catch (_: java.io.IOException) {
            // The PC may have finished although its answer got lost.
            patiently(meter) {
                val state = json(request(api("upload/$id/status")).build(), title)
                mapOf("sha256" to state["commit_sha256"])
            }
        }
        if (!(answer["sha256"] as? String).equals(digest, ignoreCase = true)) {
            throw ExplorerError("The copy on “$title” couldn’t be confirmed. Nothing was replaced.")
        }
    }

    /** Tries again while the connection is away, for about a minute. An answer from the PC, even a refusal, is final. */
    private fun <T> patiently(meter: Meter, body: () -> T): T {
        var wait = 500L
        while (true) {
            try {
                return body()
            } catch (e: ExplorerError) {
                if (e.cause !is java.io.IOException || wait > 16_000) throw e
                meter.stage = "Reconnecting"
                var left = wait
                while (left > 0) {
                    meter.check()
                    Thread.sleep(100)
                    left -= 100
                }
                meter.stage = null
                wait *= 2
            }
        }
    }

    /** Searches on the PC, which is much faster than reading every folder from here. */
    fun search(path: String, words: String): List<Entry> {
        val answer = json(request(api("search", "path" to path, "q" to words, "limit" to "500")).build(), words)
        return (answer["results"] as? List<*>).orEmpty().mapNotNull { row ->
            val item = row as? Map<*, *> ?: return@mapNotNull null
            val name = item["name"] as? String ?: return@mapNotNull null
            val parent = (item["parent"] as? String).orEmpty().trim('/')
            entry(item, name, Paths.child(if (parent.isEmpty()) "/" else "/$parent", name))
        }
    }

    /** The picture that Windows shows for a file, as JPEG, or null when there is none. */
    fun thumbnail(path: String, pixels: Int): ByteArray? =
        send(request(api("thumb", "path" to path, "px" to pixels.toString())).build()).use {
            if (it.isSuccessful) Bytes.readSome(it.body!!.byteStream(), 4 shl 20, "The picture") else null
        }

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
        val BINARY = "application/octet-stream".toMediaType()
    }
}
