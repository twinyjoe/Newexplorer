package com.newexplorer.core

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap

/** A folder tree of the phone that a paired PC may open. */
class SharedPlace(val id: String, val backend: LocalBackend, val title: String = backend.title, val folder: String = "/", val start: Boolean = false)

/** The phone's gallery as a PC reads it. The app fills this in, since only Android knows the pictures. */
interface SharedPhotos {
    class Album(val id: String, val title: String, val own: Boolean, val count: Int)
    class Photo(val id: String, val name: String, val video: Boolean, val modified: Long, val width: Int, val height: Int, val seconds: Double?)

    fun albums(): List<Album>
    /** The newest first. */
    fun photos(album: String): List<Photo>
    /** A JPEG whose longer side is about [pixels], or null when there is none. */
    fun picture(id: String, pixels: Int): ByteArray?
    /** The whole picture as JPEG, for one that Windows may not open. Null when the file itself is fine for that. */
    fun converted(id: String): ByteArray?
    fun file(id: String): File?
}

/**
 * Answers the requests that NewExplorer Companion sends to a phone it is paired with: `/_nx_usb/…`, as the iPhone app does
 * (`App/USBBridge.swift`). It never listens. [PhoneLink] hands it one connection after another.
 *
 * @param places read anew for each request, since a memory card may come and go
 * @param changed told about files that the PC added, changed or removed
 */
class PhoneServer(
    private val key: String,
    private val phone: String,
    private val version: String,
    private val journal: Journal,
    private val photos: () -> SharedPhotos?,
    private val changed: (List<File>) -> Unit = {},
    private val places: () -> List<SharedPlace>,
) : Closeable {
    /** Stamps and scopes hold for one run only, so a PC can't act on what it saw before a restart. */
    private val epoch = Journal.newId() + Journal.newId()
    private val running: MutableSet<Meter> = Collections.newSetFromMap(ConcurrentHashMap())
    private val uploads = ConcurrentHashMap<String, Upload>()
    @Volatile private var closed = false

    private class Upload(val meter: Meter, val name: String, val total: Long?) {
        @Volatile var state = "receiving"
    }

    /** Files being copied right now, in either direction. */
    val copying: Int get() = running.size

    init {
        require(key.length >= 32) { "The PC needs the key of a pairing" }
    }

    /** Ends every running copy. Half-made files go, and nothing more is answered. */
    override fun close() {
        closed = true
        running.forEach { it.cancel() }
    }

    private class Refusal(val code: Int, message: String) : Exception(message)

    private class Request(val method: String, val path: String, val query: Map<String, String>, val headers: Map<String, String>, val body: InputStream) {
        fun text(name: String) = query[name].orEmpty()
        val head get() = method == "HEAD"
    }

    // MARK: HTTP

    /** Answers one request and flushes. The caller closes the connection. */
    fun serve(input: InputStream, output: OutputStream) {
        val out = BufferedOutputStream(output, 64 * 1024)
        val source = BufferedInputStream(input, 64 * 1024)
        val request = try {
            read(source, out)
        } catch (e: Refusal) {
            text(out, e.code, e.message!!)
            return out.flush()
        } ?: return
        val answer = Answering(out, request.head)
        try {
            answer(request, answer)
        } catch (e: Refusal) {
            answer.fail(e.code, e.message!!)
        } catch (e: ExplorerError) {
            answer.fail(409, e.message!!)
        } catch (_: CancellationException) {
            answer.fail(409, "Cancelled. The phone kept nothing of it.")
        } catch (e: IOException) {
            // A file that couldn't be read is worth an answer. A connection that broke can't take one.
            answer.fail(500, "The phone couldn’t read or write this.")
        } catch (_: SecurityException) {
            answer.fail(403, "Android doesn’t allow this here.")
        } catch (_: OutOfMemoryError) {
            answer.fail(500, "This is too large for the memory of the phone.")
        }
        out.flush()
        // A refused file is still on its way. It is read to its end, or the PC would never see why.
        if (answer.refused) runCatching { drain(request.body) }
    }

    private fun drain(body: InputStream) {
        val buffer = ByteArray(64 * 1024)
        var left = 256L shl 20
        while (left > 0 && !closed) {
            val count = body.read(buffer)
            if (count < 0) return
            left -= count
        }
    }

    private class Answering(val out: OutputStream, val head: Boolean) {
        private var begun = false
        var refused = false
            private set

        fun begin(code: Int, type: String, size: Long?, extra: List<Pair<String, String>> = emptyList()) {
            begun = true
            val lines = StringBuilder("HTTP/1.1 $code ${REASONS[code] ?: "Status"}\r\nContent-Type: $type\r\n")
            if (size != null) lines.append("Content-Length: $size\r\n")
            extra.forEach { (name, value) -> lines.append(name).append(": ").append(value).append("\r\n") }
            lines.append("Cache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n")
            out.write(lines.toString().toByteArray(Charsets.ISO_8859_1))
        }

        fun bytes(code: Int, type: String, data: ByteArray) {
            begin(code, type, data.size.toLong())
            if (!head) out.write(data)
        }

        fun json(value: Any?, code: Int = 200) = bytes(code, "application/json; charset=utf-8", Json.write(value).toByteArray())

        fun fail(code: Int, message: String) {
            // Too late for words: the size was promised, so the PC sees that the rest is missing and drops it.
            if (begun) throw IOException("The answer broke off")
            refused = true
            bytes(code, "text/plain; charset=utf-8", message.toByteArray())
        }
    }

    private fun text(out: OutputStream, code: Int, message: String) = Answering(out, false).bytes(code, "text/plain; charset=utf-8", message.toByteArray())

    private fun read(input: InputStream, out: OutputStream): Request? {
        val head = java.io.ByteArrayOutputStream()
        var end = 0
        while (end < 4) {
            val next = input.read()
            if (next < 0) return null
            head.write(next)
            end = if (next == "\r\n\r\n"[end].code) end + 1 else if (next == '\r'.code) 1 else 0
            if (head.size() > 64 * 1024) throw Refusal(431, "This request is too long.")
        }
        val lines = String(head.toByteArray(), Charsets.UTF_8).split("\r\n").filter { it.isNotEmpty() }
        val first = lines.firstOrNull()?.split(' ').orEmpty()
        if (first.size != 3 || !first[2].startsWith("HTTP/1.")) throw Refusal(400, "This request can’t be read.")
        val headers = lines.drop(1).associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':', "").trim() }
        val query = first[1].substringAfter('?', "").split('&').filter { it.isNotEmpty() }
            .associate { decode(it.substringBefore('=')) to decode(it.substringAfter('=', "")) }
        val size = headers["content-length"]?.let { it.toLongOrNull()?.takeIf { n -> n >= 0 } ?: throw Refusal(400, "This request can’t be read.") }
        val body = when {
            headers["transfer-encoding"]?.lowercase() == "chunked" -> if (size == null) Chunks(input) else throw Refusal(400, "This request can’t be read.")
            "transfer-encoding" in headers -> throw Refusal(400, "This request can’t be read.")
            else -> Part(input, size ?: 0)
        }
        if (headers["expect"]?.lowercase() == "100-continue") {
            out.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray())
            out.flush()
        }
        return Request(first[0], decode(first[1].substringBefore('?').replace("+", "%2B")), query, headers, body)
    }

    private fun decode(text: String): String =
        try {
            java.net.URLDecoder.decode(text, "UTF-8")
        } catch (_: IllegalArgumentException) {
            throw Refusal(400, "This request can’t be read.")
        }

    /** A body of a known size. One that breaks off is an error, never a shorter file. */
    private class Part(input: InputStream, private var left: Long) : FilterInputStream(input) {
        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 255 }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left == 0L) return -1
            val count = `in`.read(b, off, minOf(len.toLong(), left).toInt())
            if (count < 0) throw IOException("The connection to the PC broke off")
            left -= count
            return count
        }

        override fun close() = Unit
    }

    private class Chunks(input: InputStream) : FilterInputStream(input) {
        private var left = 0L
        private var first = true
        private var over = false

        private fun line(): String {
            val out = StringBuilder()
            while (true) {
                val next = `in`.read()
                if (next < 0 || out.length > 200) throw IOException("The connection to the PC broke off")
                if (next == '\n'.code) return out.toString().trim()
                out.append(next.toChar())
            }
        }

        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 255 }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (over) return -1
            if (left == 0L) {
                if (!first && line().isNotEmpty()) throw IOException("A broken request")
                first = false
                left = line().substringBefore(';').trim().toLongOrNull(16)?.takeIf { it >= 0 } ?: throw IOException("A broken request")
                if (left == 0L) {
                    while (line().isNotEmpty()) Unit
                    over = true
                    return -1
                }
            }
            val count = `in`.read(b, off, minOf(len.toLong(), left).toInt())
            if (count < 0) throw IOException("The connection to the PC broke off")
            left -= count
            return count
        }

        override fun close() = Unit
    }

    // MARK: Requests

    private fun answer(request: Request, out: Answering) {
        if (closed) throw Refusal(403, "The phone no longer shares its files with this PC.")
        if (request.method == "GET" && request.path == "/_nx_usb/ping") return out.json(self() + ("features" to FEATURES.joinToString(",")))
        if (request.method == "GET" && request.path == "/_nx_usb/caps") return out.json(self() + ("features" to FEATURES))
        val offered = request.headers["x-nx-pin"] ?: request.headers["authorization"]?.takeIf { it.startsWith("Bearer ") }?.drop(7)
        if (!MessageDigest.isEqual(offered.orEmpty().toByteArray(), key.toByteArray())) {
            // The words that Companion knows as "this key no longer counts".
            throw Refusal(401, "Invalid or missing pairing PIN.")
        }
        request.query["server_epoch"]?.let { if (it != epoch) throw Refusal(409, "NewExplorer on the phone was started again. Refresh the folder.") }
        when (val name = "${if (request.head) "GET" else request.method} ${request.path.removePrefix("/_nx_usb/")}") {
            "GET roots" -> out.json(mapOf("roots" to roots()))
            "GET files/list" -> list(request, out)
            "GET files/search" -> search(request, out)
            "GET files/check" -> check(request, out)
            "GET files/download" -> download(request, out)
            "PUT files/upload" -> upload(request, out)
            "POST files/mkdir" -> makeFolder(request, out)
            "POST files/rename" -> rename(request, out)
            "DELETE files/item" -> delete(request, out)
            "GET upload-status" -> uploads[request.text("job")].let { found ->
                out.json(if (found == null) mapOf("state" to "unknown") else mapOf("state" to found.state, "bytes" to found.meter.bytes, "total" to found.total, "name" to found.name))
            }
            "POST upload-cancel" -> {
                val found = uploads[request.text("job")]
                found?.meter?.cancel()
                out.json(mapOf("ok" to true, "cancelled" to (found != null)))
            }
            "POST transfer-status" -> out.json(mapOf("ok" to true))
            else -> if (name.startsWith("GET photos/")) gallery(request, out) else throw Refusal(404, "The phone doesn’t know this request.")
        }
    }

    private fun self() = mapOf(
        "ok" to true, "app" to "NewExplorer", "version" to version, "requires_pin" to true, "server_epoch" to epoch, "phone_id" to phone,
    )

    private fun roots() = places().map { mapOf("id" to it.id, "title" to it.title, "is_photos" to false, "start" to it.start) } +
        if (photos() == null) emptyList() else listOf(mapOf("id" to "photos", "title" to "Photos", "is_photos" to true))

    // MARK: Files

    /** An item inside a shared place. [shown] is its path as the PC sees it. */
    private class Target(val place: SharedPlace, val shown: String) {
        val backend get() = place.backend
        val path get() = if (shown == "/") place.folder else place.folder.trimEnd('/') + shown
        val name get() = Paths.name(shown)
        val file get() = backend.file(path)
    }

    private fun target(request: Request, name: String = "path", item: Boolean = true): Target {
        val place = places().firstOrNull { it.id == request.text("root") } ?: throw Refusal(403, "The phone doesn’t share this place.")
        val parts = try {
            Paths.parts(request.query[name] ?: "/")
        } catch (_: ExplorerError) {
            throw Refusal(403, "This path isn’t allowed.")
        }
        if (parts.any { it.startsWith(Names.PREFIX, true) || '\u0000' in it }) throw Refusal(403, "This name is kept for NewExplorer.")
        if (item && parts.isEmpty()) throw Refusal(403, "This works on something inside the folder.")
        val target = Target(place, "/" + parts.joinToString("/"))
        // A link inside the place could lead out of it. The parent counts for an item that isn't there yet.
        val root = place.backend.file(place.folder).canonicalFile
        val real = target.file.let { if (it.exists()) it.canonicalFile else it.parentFile!!.canonicalFile }
        if (!real.toPath().startsWith(root.toPath())) throw Refusal(403, "This path leads out of the shared folder.")
        return target
    }

    private fun stamp(text: String): String = Bytes.hex(MessageDigest.getInstance("SHA-256").digest("$epoch|$text".toByteArray())).take(32)

    /** Changes when the item changes. Null when nothing is there. */
    private fun version(target: Target): String? = target.backend.revision(target.path)?.let { stamp("${target.file.path}|$it") }

    /** Names a folder itself, whatever is in it. The PC sends it back to say where it thinks it is. */
    private fun scope(place: SharedPlace, shown: String): String = stamp("folder|${Target(place, shown).file.path}")

    private fun checkScope(request: Request, target: Target) {
        val scope = request.query["scope"] ?: return
        val depth = request.query["depth"]?.let { it.toIntOrNull()?.takeIf { n -> n in 0..128 } ?: throw Refusal(409, "This folder is too deep.") } ?: 0
        var folder = Paths.parent(target.shown)
        repeat(depth) { folder = Paths.parent(folder) }
        if (scope(target.place, folder) != scope) throw Refusal(409, "The folder on the phone changed. Refresh it.")
        if (!Target(target.place, folder).file.isDirectory) throw Refusal(409, "This folder is no longer on the phone.")
    }

    private fun row(place: SharedPlace, shown: String, entry: Entry): Map<String, Any?> = mapOf(
        "name" to entry.name, "path" to Paths.child(shown, entry.name), "is_dir" to entry.isFolder, "size" to (entry.size ?: 0),
        "mtime" to (entry.modified ?: 0) / 1000.0, "in_cloud" to false,
        "version" to version(Target(place, Paths.child(shown, entry.name))).orEmpty(),
    )

    private fun list(request: Request, out: Answering) {
        val folder = target(request, item = false)
        val rows = folder.backend.shown(folder.path).sortedBy { it.name.lowercase() }.map { row(folder.place, folder.shown, it) }
        out.json(mapOf("entries" to rows, "scope" to scope(folder.place, folder.shown)))
    }

    private fun search(request: Request, out: Answering) = busy { meter ->
        val start = target(request, item = false)
        val words = request.text("q").trim()
        val found = ArrayList<Map<String, Any?>>()
        val folders = java.util.ArrayDeque(listOf(start.shown))
        var seen = 0
        while (words.isNotEmpty() && folders.isNotEmpty() && found.size < 500 && seen++ < 1500) {
            meter.check()
            val shown = folders.removeFirst()
            // Android keeps some folders to itself. A search goes past them.
            val entries = runCatching { start.backend.shown(Target(start.place, shown).path) }.getOrDefault(emptyList())
            for (entry in entries) {
                if (entry.isFolder && !java.nio.file.Files.isSymbolicLink(Target(start.place, Paths.child(shown, entry.name)).file.toPath())) folders += Paths.child(shown, entry.name)
                if (entry.name.contains(words, ignoreCase = true) && found.size < 500) {
                    found += row(start.place, shown, entry) + mapOf("scope" to scope(start.place, shown), "note" to shown)
                }
            }
        }
        out.json(mapOf("results" to found))
    }

    private fun check(request: Request, out: Answering) = busy { meter ->
        val target = target(request)
        checkScope(request, target)
        val entry = target.backend.stat(target.path)
        val answer = linkedMapOf("version" to if (entry == null) "" else version(target).orEmpty(), "folder" to (entry?.isFolder == true), "size" to (entry?.size ?: 0))
        // After a lost answer the PC asks whether its file arrived whole.
        if (request.text("digest") == "1" && entry?.isFolder == false) answer["sha256"] = target.backend.open(target.path).use { Bytes.sha256(it, meter) }
        out.json(answer)
    }

    /** Counts as a running copy, so turning PC access off ends it. */
    private fun <T> busy(meter: Meter = Meter(), body: (Meter) -> T): T {
        running += meter
        try {
            if (closed) throw CancellationException()
            return body(meter)
        } finally {
            running -= meter
        }
    }

    private fun download(request: Request, out: Answering) {
        val target = target(request)
        checkScope(request, target)
        val version = version(target) ?: throw Refusal(404, "“${target.name}” is no longer on the phone.")
        request.query["version"]?.let { if (it != version) throw Refusal(409, "“${target.name}” changed on the phone. Refresh the folder.") }
        if (target.file.isDirectory) throw Refusal(400, "A folder can’t be downloaded.")
        send(request, out, target.file, target.name, version) { version(target) == version }
    }

    /** @param version what names this file to the PC. A photo is named by its content, so [version] is null for one. */
    private fun send(request: Request, out: Answering, file: File, name: String, version: String? = null, unchanged: () -> Boolean = { true }) = busy { meter ->
        // The size and the bytes come from one open file, so a file that another app swaps can't mix two versions.
        file.inputStream().use { input ->
            val size = input.channel.size()
            val headers = ArrayList<Pair<String, String>>()
            headers += "Accept-Ranges" to "bytes"
            val (from, to) = range(request.headers["range"], size) ?: run {
                headers += "Content-Range" to "bytes */$size"
                out.begin(416, "text/plain; charset=utf-8", 0, headers)
                return@busy
            }
            if (request.headers["x-nx-want-version"] == "1") {
                headers += "X-NX-Version" to (version ?: file.inputStream().use { Bytes.sha256(it, meter.quiet()) }.take(32))
            }
            if (request.text("download") == "1") {
                val plain = name.map { if (it in ' '..'~' && it !in "\"\\") it else '_' }.joinToString("")
                headers += "Content-Disposition" to "attachment; filename=\"$plain\"; filename*=UTF-8''" + java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20")
            }
            val part = from != 0L || to != size
            if (part) headers += "Content-Range" to "bytes $from-${to - 1}/$size"
            out.begin(if (part) 206 else 200, Types.of(name), to - from, headers)
            if (request.head) return@busy
            input.channel.position(from)
            val buffer = ByteArray(Bytes.BUFFER)
            var left = to - from
            while (left > 0) {
                meter.check()
                val count = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                if (count < 0) throw IOException("The file became shorter")
                left -= count
                // The last bytes are held back when the file changed on the way, so the PC never takes a mix for a whole file.
                if (left == 0L && !unchanged()) throw IOException("The file changed")
                out.out.write(buffer, 0, count)
                meter.add(count.toLong())
            }
        }
    }

    /** The first byte and the one after the last. Null when nothing of the file is asked for. */
    private fun range(text: String?, size: Long): Pair<Long, Long>? {
        val asked = text?.trim()?.takeIf { it.startsWith("bytes=") && ',' !in it }?.drop(6) ?: return 0L to size
        val from = asked.substringBefore('-').trim().toLongOrNull()
        val last = asked.substringAfter('-', "").trim().toLongOrNull()
        return when {
            from == null && last == null -> 0L to size
            from == null -> if (last == 0L || size == 0L) null else maxOf(0, size - last!!) to size
            from >= size || last != null && last < from -> null
            else -> from to minOf(size, (last ?: (size - 1)) + 1)
        }
    }

    private fun upload(request: Request, out: Answering) {
        val target = target(request)
        checkScope(request, target)
        Names.check(target.name)
        if (!target.backend.writable) throw Refusal(403, "This place is read-only.")
        val digest = request.headers["x-nx-sha256"]?.lowercase()
        if (digest != null && (digest.length != 64 || digest.any { it !in '0'..'9' && it !in 'a'..'f' })) throw Refusal(400, "The PC’s checksum can’t be read.")
        if (!target.file.parentFile!!.isDirectory) throw Refusal(409, "This folder is no longer on the phone.")
        val there = target.backend.stat(target.path)
        if (there?.isFolder == true) throw Refusal(409, "A file can’t replace a folder.")
        // Read before it is compared, so a change after this is noticed when the new file takes its place.
        val revision = if (there == null) null else target.backend.revision(target.path)
        if (revision != null) {
            val overwrite = request.query["overwrite"]?.let { it == "1" || it == "true" } ?: false
            if (!overwrite) throw Refusal(412, "“${target.name}” is already on the phone.")
            val version = request.query["version"] ?: throw Refusal(412, "“${target.name}” is already on the phone. To replace it, use a newer NewExplorer Companion.")
            if (version != stamp("${target.file.path}|$revision")) throw Refusal(412, "“${target.name}” changed on the phone, so it was kept. Refresh the folder.")
        }
        val meter = Meter()
        val job = request.query["job"]?.takeIf { it.isNotEmpty() }
        val size = if (request.body is Part) request.headers["content-length"]?.toLongOrNull() ?: 0 else null
        val upload = Upload(meter, target.name, size)
        if (job != null && uploads.putIfAbsent(job, upload) != null) throw Refusal(409, "This file is already on its way.")
        try {
            busy(meter) {
                Transfer(journal, meter) { Answer(Choice.STOP) }.receive(request.body, size, digest, target.backend, target.path, revision)
            }
        } catch (e: WrongDigest) {
            throw Refusal(422, e.message!!)
        } finally {
            if (job != null) uploads.remove(job, upload)
        }
        tell(target)
        out.json(mapOf("ok" to true, "path" to target.shown, "size" to (target.backend.stat(target.path)?.size ?: 0)), if (there == null) 201 else 200)
    }

    private fun makeFolder(request: Request, out: Answering) {
        val target = target(request)
        checkScope(request, target)
        Names.check(target.name)
        val there = target.backend.stat(target.path)
        if (there != null) throw Refusal(if (there.isFolder) 409 else 412, if (there.isFolder) "This folder is already there." else "A file with this name is in the way.")
        target.backend.makeFolder(target.path)
        tell(target)
        out.json(mapOf("ok" to true), 201)
    }

    private fun rename(request: Request, out: Answering) {
        val from = target(request, "from")
        val to = target(request, "to")
        val version = version(from) ?: throw Refusal(404, "“${from.name}” is no longer on the phone.")
        request.query["version"]?.let { if (it != version) throw Refusal(409, "“${from.name}” changed on the phone. Refresh the folder.") }
        if (Paths.parent(from.shown) != Paths.parent(to.shown)) throw Refusal(400, "This only gives an item another name.")
        Names.check(to.name)
        if (from.shown != to.shown) {
            if (!from.name.equals(to.name, ignoreCase = true) && to.backend.stat(to.path) != null) throw Refusal(409, "“${to.name}” is already there.")
            from.backend.rename(from.path, to.path)
            tell(from, to)
        }
        out.json(mapOf("ok" to true))
    }

    private fun delete(request: Request, out: Answering) = busy { meter ->
        val target = target(request)
        val version = version(target) ?: throw Refusal(404, "“${target.name}” is no longer on the phone.")
        val seen = request.query["version"] ?: throw Refusal(400, "To delete on the phone, use a newer NewExplorer Companion.")
        if (seen != version) throw Refusal(409, "“${target.name}” changed on the phone, so it was kept. Refresh the folder.")
        target.backend.delete(target.path, meter)
        tell(target)
        out.begin(204, "text/plain; charset=utf-8", null)
    }

    private fun tell(vararg targets: Target) = changed(targets.map { it.file })

    // MARK: Photos

    private fun gallery(request: Request, out: Answering) {
        val photos = photos() ?: throw Refusal(403, "The phone doesn’t share its photos.")
        fun file(): File = photos.file(request.text("id"))?.takeIf { it.isFile } ?: throw Refusal(404, "This photo is no longer on the phone.")
        when (request.path.removePrefix("/_nx_usb/photos/")) {
            "albums" -> out.json(mapOf("albums" to photos.albums().map { mapOf("id" to it.id, "title" to it.title, "builtin" to it.own, "count" to it.count) }))
            "items" -> {
                val kind = request.text("kind")
                val words = request.text("q").trim()
                val all = photos.photos(request.query["album"] ?: "all").filter {
                    (kind != "photo" || !it.video) && (kind != "video" || it.video) && it.name.contains(words, ignoreCase = true)
                }
                val offset = (request.text("offset").toIntOrNull() ?: 0).coerceIn(0, all.size)
                val some = all.drop(offset).take((request.text("limit").toIntOrNull() ?: 120).coerceIn(1, 400))
                out.json(mapOf("total" to all.size, "has_more" to (offset + some.size < all.size), "items" to some.map {
                    linkedMapOf<String, Any?>(
                        "id" to it.id, "name" to it.name, "is_video" to it.video, "date" to it.modified / 1000.0, "width" to it.width, "height" to it.height,
                    ).apply { if (it.seconds != null) put("duration", it.seconds) }
                }))
            }
            "thumb" -> {
                file()
                val picture = photos.picture(request.text("id"), (request.text("size").toIntOrNull() ?: 320).coerceIn(64, 800))
                out.bytes(200, "image/jpeg", picture ?: throw Refusal(415, "There is no small picture of this one."))
            }
            "preview" -> {
                if (Types.of(file().name).startsWith("video/")) throw Refusal(415, "This is a video.")
                val picture = photos.picture(request.text("id"), (request.text("max").toIntOrNull() ?: 2048).coerceIn(256, 2048))
                out.bytes(200, "image/jpeg", picture ?: throw Refusal(415, "The phone can’t show this picture."))
            }
            "download" -> {
                val file = file()
                val jpeg = if (request.text("format") == "jpeg") photos.converted(request.text("id")) else null
                if (jpeg == null) return send(request, out, file, file.name)
                val version = Bytes.sha256(jpeg.inputStream()).take(32)
                out.begin(200, "image/jpeg", jpeg.size.toLong(), listOf("X-NX-Version" to version))
                if (!request.head) out.out.write(jpeg)
            }
            else -> throw Refusal(404, "The phone doesn’t know this request.")
        }
    }

    private companion object {
        /** Only what is really here. Companion then leaves the rest alone. */
        val FEATURES = listOf("photo-preview", "android")
        val REASONS = mapOf(
            200 to "OK", 201 to "Created", 204 to "No Content", 206 to "Partial Content", 400 to "Bad Request", 401 to "Unauthorized",
            403 to "Forbidden", 404 to "Not Found", 409 to "Conflict", 412 to "Precondition Failed", 415 to "Unsupported Media Type",
            416 to "Range Not Satisfiable", 422 to "Unprocessable Entity", 431 to "Request Header Fields Too Large", 500 to "Internal Server Error",
        )
    }
}

/** What a browser window needs to know to show a file. Anything else is only bytes. */
internal object Types {
    private val known = mapOf(
        "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "gif" to "image/gif", "webp" to "image/webp", "bmp" to "image/bmp",
        "heic" to "image/heic", "heif" to "image/heif", "avif" to "image/avif", "tif" to "image/tiff", "tiff" to "image/tiff", "dng" to "image/x-adobe-dng",
        "mp4" to "video/mp4", "m4v" to "video/mp4", "mov" to "video/quicktime", "webm" to "video/webm", "mkv" to "video/x-matroska", "3gp" to "video/3gpp", "avi" to "video/x-msvideo",
        "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "aac" to "audio/aac", "wav" to "audio/wav", "flac" to "audio/flac", "ogg" to "audio/ogg", "opus" to "audio/ogg",
        "pdf" to "application/pdf", "txt" to "text/plain; charset=utf-8", "md" to "text/plain; charset=utf-8", "csv" to "text/plain; charset=utf-8", "json" to "application/json",
    )

    fun of(name: String) = known[Names.extension(name)] ?: "application/octet-stream"
}
