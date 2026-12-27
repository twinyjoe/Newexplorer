package com.newexplorer.android

import android.app.AlertDialog
import android.widget.CheckBox
import com.newexplorer.core.Backend
import com.newexplorer.core.Bytes
import com.newexplorer.core.Entry
import com.newexplorer.core.LocalBackend
import com.newexplorer.core.Source
import com.newexplorer.core.Tools
import com.newexplorer.core.Trash
import java.io.File

/** Deleting, the trash, and what helps to make room. */
class Cleaning(private val screen: MainActivity, private val actions: Actions) {
    private val app = screen.app

    private fun open(pane: Pane, place: Backend, path: String = "/") {
        actions.activate(pane)
        pane.open(Location(place, path))
    }

    fun storage(pane: Pane) = open(pane, app.storage)
    fun tidy(pane: Pane) = open(pane, app.tidy)
    fun heap(pane: Pane, heap: Heap) = open(pane, app.tidy, heap.path)
    fun trash(pane: Pane) = open(pane, app.bin)

    // MARK: Deleting

    /** The file itself, when it is on this phone or on a drive in it. */
    private fun file(item: Source): File? = when (val backend = item.backend) {
        is LocalBackend -> backend.file(item.entry.path)
        is Found -> backend.file(item.entry.path)
        else -> null
    }

    private fun named(items: List<Source>) = if (items.size == 1) "“${items[0].entry.name}”" else count(items.size, "item")
    private fun inside(items: List<Source>) = if (items.any { it.entry.isFolder }) " with everything inside" else ""

    /** Files of this phone go to the trash. Those of a PC or a server have none that this app could bring them back from. */
    fun delete(items: List<Source>) {
        if (items.isEmpty()) return
        if (items[0].backend is Bin) return erase(items)
        val files = items.mapNotNull(::file)
        if (files.size < items.size || files.any { app.trash.place(it) == null }) return forGood(items, "Only files on this phone go to the trash.")
        val it = if (items.size == 1) "it" else "them"
        val shown = dialog(
            screen, "Move ${named(items)} to the trash?",
            "You can put $it back from there${inside(items)}. The space is free again when you empty the trash.",
        ) {
            setPositiveButton("Move to trash") { _, _ -> app.work.trash(files) }
            setNegativeButton("Cancel", null)
            setNeutralButton("Delete for good") { _, _ -> forGood(items, null) }
        }
        shown.getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(screen.color(R.color.danger))
    }

    private fun forGood(items: List<Source>, why: String?) = confirm(
        screen, "Delete ${named(items)}?",
        "This removes ${if (items.size == 1) "it" else "them"}${inside(items)} for good. ${why ?: "It can’t be undone."}", "Delete",
    ) {
        // A list from Android's index only looks. What is deleted is the file in its folder.
        app.work.delete(items.map { item ->
            if (item.backend !is Found) item
            else file(item)?.let(app.trash::place)?.let { (drive, path) -> Source(drive, item.entry.copy(path = path)) } ?: item
        })
    }

    // MARK: The trash

    private fun items(chosen: List<Source>): List<Trash.Item> = chosen.mapNotNull { app.bin.item(it.entry.path) }

    fun putBack(chosen: List<Source>) {
        app.work.restore(items(chosen))
    }

    private fun erase(chosen: List<Source>) = confirm(
        screen, "Delete ${named(chosen)} for good?", "This frees ${Bytes.size(chosen.sumOf { it.entry.size ?: 0 })} and can’t be undone.", "Delete",
    ) { app.work.erase(items(chosen)) }

    fun empty(pane: Pane) {
        val all = pane.rows.map { Source(app.bin, it) }
        if (all.isEmpty()) return
        confirm(
            screen, "Empty the trash?", "This deletes ${if (all.size == 1) named(all) else "all ${all.size} items"} for good and frees ${Bytes.size(all.sumOf { it.entry.size ?: 0 })}. It can’t be undone.", "Empty trash",
        ) { app.work.erase(items(all)) }
    }

    fun itemMenu(pane: Pane, entry: Entry) {
        val item = app.bin.item(entry.path) ?: return
        val one = listOf(Source(app.bin, entry))
        choices(screen, entry.name, listOf(
            Choice(R.drawable.ic_restore, "Put back", item.home) { putBack(one) },
            Choice(R.drawable.ic_select, "Select") { pane.toggle(entry) },
            Choice(R.drawable.ic_text, "Info") {
                tell(screen, entry.name, listOfNotNull(
                    if (entry.isFolder) "Folder" else Kind.mime(entry.name), entry.size?.let(Bytes::size),
                    if (item.from == null) "Where it was isn’t known any more. It goes back to the top of ${item.drive.title}." else "Was in ${item.home}",
                    date(screen, item.deleted).takeIf { it.isNotEmpty() }?.let { "Deleted $it" },
                ).joinToString("\n"))
            },
            Choice(R.drawable.ic_delete, "Delete for good", danger = true) { erase(one) },
        ))
    }

    fun menu(pane: Pane): List<Choice?> {
        val chosen = pane.chosen()
        return listOf(
            Choice(R.drawable.ic_checked, if (pane.selected.size == pane.rows.size && pane.rows.isNotEmpty()) "Select nothing" else "Select all") { pane.selectAll() },
        ) + (if (chosen.isEmpty()) emptyList() else listOf(Choice(R.drawable.ic_restore, "Put back ${count(chosen.size, "item")}") { putBack(chosen) })) + listOf(
            Choice(R.drawable.ic_refresh, "Refresh") { pane.load() },
            null,
            Choice(R.drawable.ic_help, "About the trash") { Help.trash(screen) },
        ) + (if (pane.rows.isEmpty()) emptyList() else listOf(Choice(R.drawable.ic_delete, "Empty trash", danger = true) { empty(pane) }))
    }

    // MARK: Duplicates

    /** On the whole phone, apart from what apps keep for themselves: a copy that is missing there could break one. */
    fun duplicates() = duplicates(app.places.phone, "/", app.places.phone.title) { !it.name.startsWith(".") && it.path != "/Android/data" && it.path != "/Android/obb" }

    fun duplicates(backend: Backend, path: String, title: String, wanted: (Entry) -> Boolean = { true }) =
        actions.waiting("Looking for duplicates in “$title”", { Tools.duplicates(backend, path, it, wanted) }) { report ->
            if (report.groups.isEmpty()) return@waiting tell(screen, "No duplicates", "No two files in “$title” have the same content.")
            val chosen = HashMap<Tools.Duplicates, MutableSet<String>>()
            val able = backend.writable || backend is Tidy
            lateinit var shown: AlertDialog
            fun update() {
                val files = chosen.values.sumOf { it.size }
                val bytes = chosen.entries.sumOf { (group, paths) -> paths.size * (group.files.first().size ?: 0) }
                shown.getButton(AlertDialog.BUTTON_POSITIVE).apply {
                    isEnabled = files > 0 && able
                    text = if (files == 0) "Delete" else "Delete $files (${Bytes.size(bytes)})"
                }
            }
            val sets = report.groups.take(200)
            val ticks = ArrayList<List<CheckBox>>()
            val view = page(screen) {
                addView(label(context, "Same content, whatever the name. At least one copy of each stays.", 14f, R.color.quiet))
                if (report.skipped > 0) addView(label(context, "${count(report.skipped, "item")} couldn’t be read.", 14f, R.color.quiet))
                if (report.groups.size > sets.size) addView(label(context, "These are the ${sets.size} largest of ${report.groups.size}. Look again afterwards for the others.", 14f, R.color.quiet))
                for (group in sets) {
                    addView(label(context, "${count(group.files.size, "copy", "copies")} of ${Bytes.size(group.files.first().size ?: 0)}", bold = true).apply { setPadding(0, context.dp(14), 0, 0) })
                    val boxes = ArrayList<CheckBox>()
                    for (file in group.files) boxes += check(context, (backend as? Found)?.file(file.path)?.path ?: file.path, false) { on ->
                        val paths = chosen.getOrPut(group) { HashSet() }
                        if (on) paths += file.path else paths -= file.path
                        // The last one that isn't ticked can't be.
                        boxes.forEach { box -> box.isEnabled = box.isChecked || paths.size < group.files.size - 1 }
                        update()
                    }.also { addView(it) }
                    ticks += boxes
                }
            }
            shown = dialog(screen, "Duplicate files", null, view) {
                setPositiveButton("Delete") { _, _ -> remove(backend, chosen.filter { it.value.isNotEmpty() }) }
                setNegativeButton("Close", null)
                if (able) setNeutralButton("Keep the oldest", null)
            }
            // Ticks the newer copies of each. They stay on the screen, to be looked through before anything goes.
            shown.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
                for (boxes in ticks) {
                    boxes.forEach { it.isChecked = false }
                    boxes.drop(1).forEach { it.isChecked = true }
                }
            }
            update()
        }

    private fun remove(backend: Backend, picked: Map<Tools.Duplicates, Set<String>>) {
        val number = picked.values.sumOf { it.size }
        fun file(path: String) = (backend as? LocalBackend)?.file(path) ?: (backend as? Found)?.file(path)
        val trash = picked.values.flatten().all { path -> file(path)?.let(app.trash::place) != null }
        val what = count(number, "duplicate")
        confirm(
            screen, if (trash) "Move $what to the trash?" else "Delete $what?",
            (if (trash) "You can put them back from there." else "This removes them for good.") + " Files that changed since the search are kept.",
            if (trash) "Move to trash" else "Delete",
        ) {
            app.work.start(if (trash) "Moving duplicates to the trash" else "Deleting duplicates") { operation ->
                val gone = ArrayList<String>()
                try {
                    for ((group, paths) in picked) Tools.deleteDuplicates(backend, group, paths, operation.meter) { path ->
                        if (trash) app.trash.put(file(path)!!) else backend.delete(path)
                        gone += path
                    }
                } finally {
                    app.places.changed(gone.mapNotNull(::file))
                }
                val kept = number - gone.size
                (if (trash) "Moved ${count(gone.size, "duplicate")} to the trash." else "Deleted ${count(gone.size, "duplicate")}.") + if (kept > 0) " Kept $kept that changed." else ""
            }
        }
    }
}
