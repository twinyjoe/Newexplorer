package com.newexplorer.core

import java.io.Closeable
import java.io.InputStream
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** A problem with words the person can read as they are. */
open class ExplorerError(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Not enough room for a copy, which was found out before it began. */
class NoSpace(message: String) : ExplorerError(message)

/** Raised when the person picks Stop in the "name already exists" question. */
class TransferStopped : Exception()

/** The certificate or host key of a server isn't the one that was saved, or none was saved yet. */
class UntrustedServer(val host: String, val fingerprint: String, val saved: String?) : ExplorerError(
    if (saved == null) "Check the fingerprint of $host before connecting."
    else "The identity of $host changed. Nothing was sent to it.",
)

class SignInFailed(message: String) : ExplorerError(message)

/** A move inside one place that has to be a copy, such as from the phone to its memory card. */
class OtherDrive : ExplorerError("These are on different drives.")

/** An archive needs a password, or the one given is wrong. */
class PasswordNeeded(val wrong: Boolean) : ExplorerError(if (wrong) "The password is wrong." else "This archive needs a password.")

/** One row of a folder. [path] is absolute inside its [Backend] and starts with "/". */
data class Entry(
    val name: String,
    val path: String,
    val isFolder: Boolean,
    val size: Long? = null,
    /** Milliseconds since 1970. */
    val modified: Long? = null,
) {
    /** A hidden item that a running or interrupted operation of NewExplorer made. */
    val isWorking: Boolean get() = name.startsWith(Names.PREFIX)
}

/** Bytes done and the Cancel and Pause flags, shared with a running operation. */
class Meter private constructor(private val parent: Meter?, private val quiet: Boolean) {
    constructor() : this(null, false)

    private val done = AtomicLong()
    private val stopped = AtomicBoolean()
    private val paused = AtomicBoolean()

    val bytes: Long get() = done.get()
    val isCancelled: Boolean get() = stopped.get() || parent?.isCancelled == true
    val isPaused: Boolean get() = paused.get() || parent?.isPaused == true

    /** What the operation is doing now, such as "Checking". Null while it copies. */
    @Volatile var stage: String? = null

    fun add(count: Long) {
        done.addAndGet(count)
        if (!quiet) parent?.add(count)
    }

    fun cancel() = stopped.set(true)

    fun pause(on: Boolean) = paused.set(on)

    /** Throws when cancelled. While paused it waits here, so no more bytes move. */
    fun check() {
        while (isPaused && !isCancelled) Thread.sleep(50)
        if (isCancelled || Thread.currentThread().isInterrupted) throw CancellationException("Cancelled")
    }

    /** Passes Cancel and Pause on, but keeps its bytes to itself. */
    fun quiet() = Meter(this, true)
}

/** A place that holds files: this phone, an archive or a server. Every call may block, so never call one on the main thread. */
interface Backend : Closeable {
    /** The name shown in the address, such as "Internal storage" or "MSI/shared". */
    val title: String

    /** Tells two backends of the same place apart from different places, so a move there is a rename. */
    val identity: String

    val writable: Boolean get() = true

    /** One name for one item, however it was reached: the same in every [Backend] with this [identity]. */
    fun absolute(path: String): String = path

    /** True where "A.txt" and "a.txt" are the same file. */
    val ignoresCase: Boolean get() = false

    /** Everything in a folder, with the hidden items of [Entry.isWorking]. */
    fun list(path: String): List<Entry>

    /** What the person sees in a folder. */
    fun shown(path: String): List<Entry> = list(path).filterNot { it.isWorking }

    /** Null when nothing is there. Any doubt is an error, never a null. */
    fun stat(path: String): Entry?

    /** Changes whenever the item changes. Null when the place can't tell. */
    fun revision(path: String): String? = stat(path)?.let { "${it.isFolder}|${it.size}|${it.modified}" }

    fun open(path: String, offset: Long = 0): InputStream

    /**
     * Writes a new file. It never replaces one, and [path] is always a hidden name made by [Transfer].
     * Returns the SHA-256 the place itself worked out from what it stored, or null when it can't.
     */
    fun write(path: String, input: InputStream, size: Long?, modified: Long?, meter: Meter): String?

    fun makeFolder(path: String)

    /** Renames or moves inside this place. Fails when [to] exists, and with [OtherDrive] when it can't be a rename. */
    fun rename(from: String, to: String)

    /**
     * Puts the file [from] in the place of the file [to] in one step, if [to] is still at [revision]. False when this place
     * has no such step, and then nothing was done.
     */
    fun replace(from: String, to: String, revision: String): Boolean = false

    /** Deletes a file, or a folder with everything in it. Never follows a link. */
    fun delete(path: String, meter: Meter = Meter())

    override fun close() {}
}

object Paths {
    fun child(parent: String, name: String) = if (parent == "/") "/$name" else "$parent/$name"
    fun name(path: String) = path.trimEnd('/').substringAfterLast('/')
    fun parent(path: String): String = path.trimEnd('/').substringBeforeLast('/').ifEmpty { "/" }

    /** The parts of a path, without empty ones and without `.` or `..`. */
    fun parts(path: String): List<String> = path.split('/').filter { it.isNotEmpty() }.also { parts ->
        if (parts.any { it == "." || it == ".." }) throw ExplorerError("This path isn't allowed.")
    }

    fun isInside(item: String, folder: String) =
        item != folder && item.startsWith(if (folder == "/") "/" else "$folder/")
}

object Names {
    /** Hidden names this app makes while it works. They are never shown and never copied. */
    const val PREFIX = ".NX-"

    fun check(name: String): String {
        if (name.isBlank() || name == "." || name == ".." || '/' in name || '\u0000' in name) {
            throw ExplorerError("“$name” can’t be used as a name.")
        }
        if (name.toByteArray().size > 255) throw ExplorerError("This name is too long.")
        if (name.startsWith(PREFIX)) throw ExplorerError("Names that start with $PREFIX are kept for NewExplorer.")
        return name
    }

    private val reserved = setOf("CON", "PRN", "AUX", "NUL") + (1..9).flatMap { listOf("COM$it", "LPT$it") }

    /** A name Windows and Android's shared storage take: their forbidden characters become `_`. */
    fun portable(name: String): String {
        var out = name.map { if (it in "\\:*?\"<>|" || it < ' ') '_' else it }.joinToString("").trimEnd('.', ' ')
        if (out.isEmpty()) out = "_"
        if (out.substringBefore('.').uppercase() in reserved) out = "_$out"
        return out
    }

    /** "photo.jpg" becomes "photo 2.jpg", then "photo 3.jpg". A folder keeps its whole name. */
    fun unique(name: String, isFolder: Boolean, taken: (String) -> Boolean): String {
        if (!taken(name)) return name
        var type = if (isFolder) "" else name.substringAfterLast('.', "")
        if (type.length > 12 || type.any { !it.isLetterOrDigit() } || type.length + 1 >= name.length) type = ""
        val base = if (type.isEmpty()) name else name.dropLast(type.length + 1)
        return generateSequence(2) { it + 1 }
            .map { if (type.isEmpty()) "$base $it" else "$base $it.$type" }
            .first { !taken(it) }
    }

    fun extension(name: String) = name.substringAfterLast('.', "").lowercase()
}
