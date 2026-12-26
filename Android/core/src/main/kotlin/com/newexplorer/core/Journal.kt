package com.newexplorer.core

import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * Remembers the hidden items that a copy or a replacement makes, so that a copy ended by a crash or an empty battery
 * is cleaned up or undone later. Only items written here are ever touched, never everything with a hidden name.
 */
class Journal(private val file: File) {
    /**
     * @param temporary a half-made copy ([backup] is false) or the old version of a file that is being replaced
     * @param final where a backup belongs. Null for a copy.
     * @param published the new version is in place, so the old one may go
     */
    data class Record(
        val id: String,
        val place: String,
        val temporary: String,
        val backup: Boolean = false,
        val final: String? = null,
        val published: Boolean = false,
    )

    private val records = LinkedHashMap<String, Record>()
    /** Records that a running operation of this launch still needs. */
    private val live = HashSet<String>()

    init {
        val lines = if (file.isFile) file.readLines() else emptyList()
        for (line in lines) {
            // A line cut short by a crash was never acted on: each one is on the disk before its step starts.
            val row = runCatching { Json.obj(line) }.getOrNull() ?: continue
            val record = Record(
                row["id"] as? String ?: continue,
                row["place"] as? String ?: continue,
                row["temporary"] as? String ?: continue,
                row["backup"] == true,
                row["final"] as? String,
                row["published"] == true,
            )
            if (Paths.name(record.temporary).startsWith(Names.PREFIX)) records[record.id] = record
        }
    }

    @Synchronized fun begin(backend: Backend, temporary: String, final: String? = null): Record {
        val record = Record(newId(), backend.identity, backend.absolute(temporary), final != null, final?.let(backend::absolute))
        records[record.id] = record
        live += record.id
        save()
        return record
    }

    @Synchronized fun published(record: Record) {
        records[record.id] = record.copy(published = true)
        save()
    }

    @Synchronized fun finish(record: Record) {
        records -= record.id
        live -= record.id
        save()
    }

    /** The operation is over, but its hidden item couldn't be removed. [recover] tries again. */
    @Synchronized fun release(record: Record) {
        live -= record.id
    }

    @Synchronized fun open(): List<Record> = records.values.filter { it.id !in live }

    /**
     * Finishes what earlier operations left in the place that [backend] shows. [backend] must take absolute paths.
     * Returns the names of old versions that were kept because it isn't certain that the new one is complete.
     */
    fun recover(backend: Backend): List<String> {
        val kept = ArrayList<String>()
        for (record in open().filter { it.place == backend.identity }) {
            val done = runCatching { settle(backend, record)?.let(kept::add) }.isSuccess
            if (done) finish(record)
        }
        return kept
    }

    private fun settle(backend: Backend, record: Record): String? {
        if (backend.stat(record.temporary) == null) return null
        val final = record.final
        if (!record.backup || final == null || record.published) {
            backend.delete(record.temporary)
            return null
        }
        if (backend.stat(final) == null) {
            backend.rename(record.temporary, final)
            return null
        }
        // Something is at the final name and nothing says it is the finished new version, so both stay.
        val parent = Paths.parent(final)
        val name = Names.unique(Paths.name(final), isFolder = false) { backend.stat(Paths.child(parent, it)) != null }
        backend.rename(record.temporary, Paths.child(parent, name))
        return name
    }

    private fun save() {
        val next = File(file.path + ".new")
        file.parentFile?.mkdirs()
        FileOutputStream(next).use { out ->
            for (r in records.values) {
                val row = mapOf(
                    "id" to r.id, "place" to r.place, "temporary" to r.temporary,
                    "backup" to r.backup, "final" to r.final, "published" to r.published,
                )
                out.write((Json.write(row) + "\n").toByteArray())
            }
            out.fd.sync()
        }
        if (!next.renameTo(file)) throw ExplorerError("NewExplorer couldn’t note this step, so nothing was changed.")
    }

    companion object {
        fun newId(): String = UUID.randomUUID().toString().replace("-", "").take(16)
    }
}
