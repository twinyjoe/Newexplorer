package com.newexplorer.android

import android.app.AlertDialog
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.TextView
import com.newexplorer.core.Answer
import com.newexplorer.core.ArchiveBackend
import com.newexplorer.core.Backend
import com.newexplorer.core.BatchRename
import com.newexplorer.core.Bytes
import com.newexplorer.core.Choice as Reply
import com.newexplorer.core.Entry
import com.newexplorer.core.LocalBackend
import com.newexplorer.core.Meter
import com.newexplorer.core.Names
import com.newexplorer.core.PasswordNeeded
import com.newexplorer.core.Paths
import com.newexplorer.core.SortKey
import com.newexplorer.core.Sorting
import com.newexplorer.core.Source
import com.newexplorer.core.Tools
import com.newexplorer.core.Transfer
import java.io.File

/** What the buttons and menus of the main screen do. */
class Actions(val screen: MainActivity) {
    private val app = screen.app
    val connections = Connections(screen, this)
    val backgrounds = Backgrounds(screen)

    fun activate(pane: Pane) = screen.activate(pane)
    fun moved() = screen.moved()
    fun hideKeyboard(view: View) = screen.hideKeyboard(view)

    private fun other(pane: Pane) = app.panes.first { it !== pane }

    private fun failed(problem: Throwable) = tell(screen, "This didn’t work", words(problem))

    // MARK: Places

    /** The list that a pane shows before it opens anything. */
    fun home(pane: Pane): List<Choice> = buildList {
        if (!app.places.allowed) {
            add(Choice(R.drawable.ic_phone, "Allow access to your files", "Android asks once, on its own page") { app.places.askAccess(screen) })
        }
        for (place in app.places.list()) add(Choice(place.icon, place.title) { pane.open(Location(place.backend, place.path)) })
        for (server in app.servers.all) {
            add(Choice(server.kind.icon, server.title, server.kind.title, hold = { connections.menu(pane, server) }) { connections.open(pane, server) })
        }
        add(Choice(R.drawable.ic_add, "Add a PC or server") { connections.add(pane) })
    }

    /** The places of the home page. Downloads is among its categories. */
    fun places(pane: Pane): List<Choice> = home(pane).filter { it.icon != R.drawable.ic_folder && it.title != "Allow access to your files" }

    fun library(pane: Pane, group: Library.Group) {
        activate(pane)
        pane.open(Location(app.library, "/${group.name.lowercase()}"))
    }

    /** From the home page into the folders: the phone's own storage, or without a permission what the app may see. */
    fun browse(pane: Pane) {
        activate(pane)
        pane.open(Location(if (app.places.allowed) app.places.phone else app.places.appFiles))
    }

    fun downloads(pane: Pane) {
        activate(pane)
        val folder = File(app.places.phone.root, "Download")
        if (folder.isDirectory) pane.open(Location(app.places.phone, "/Download")) else pane.open(Location(app.places.phone))
    }

    fun openRecent(pane: Pane, files: List<Source>, index: Int) {
        activate(pane)
        val item = files[index]
        if (Kind.of(item.entry.name) == Kind.ARCHIVE) return openArchive(pane, item, null)
        val shown = files.filter { Kind.of(it.entry.name) != Kind.ARCHIVE }
        show(Viewing(shown, shown.indexOf(item).coerceAtLeast(0)))
    }

    fun recentMenu(pane: Pane, item: Source) {
        activate(pane)
        menu(pane, item, inPane = false)
    }

    fun placesMenu(pane: Pane) {
        activate(pane)
        choices(screen, "Open in pane ${pane.label}", home(pane))
    }

    // MARK: Menus

    fun paneMenu(pane: Pane) {
        activate(pane)
        val at = pane.location
        val backend = at.backend
        if (backend == null) return choices(screen, null, home(pane))
        val chosen = pane.chosen()
        choices(screen, null, listOfNotNull(
            Choice(R.drawable.ic_checked, if (pane.selected.size == pane.rows.size && pane.rows.isNotEmpty()) "Select nothing" else "Select all") { pane.selectAll() },
            if (backend.writable) Choice(R.drawable.ic_add, "New folder") { newFolder(pane) } else null,
            Choice(R.drawable.ic_layers, "Sort by", sortName(pane.sorting)) { sortMenu(pane) },
            Choice(R.drawable.ic_refresh, "Refresh") { pane.load() },
            Choice(R.drawable.ic_panes, "Open this folder in pane ${other(pane).label}") { other(pane).open(at) },
        ) + (if (chosen.isEmpty()) emptyList() else listOf(null) + many(pane, chosen)) + listOfNotNull(
            null,
            Choice(R.drawable.ic_copy, "Find duplicate files") { duplicates(backend, at.path, at.title()) },
            if (other(pane).location.isHome) null else Choice(R.drawable.ic_panes, "Compare with pane ${other(pane).label}") { compare(pane, other(pane)) },
        ))
    }

    /** For all ticked items together. */
    private fun many(pane: Pane, chosen: List<Source>): List<Choice?> {
        val writable = pane.location.backend?.writable == true
        return listOfNotNull(
            if (writable && chosen.size > 1) Choice(R.drawable.ic_edit, "Rename ${chosen.size} items") { batchRename(pane, chosen) } else null,
            Choice(R.drawable.ic_archive, "Compress to ZIP", count(chosen.size, "item")) { compress(pane, chosen) },
            Choice(R.drawable.ic_share, "Share") { share(chosen) },
        )
    }

    fun itemMenu(pane: Pane, entry: Entry) {
        menu(pane, Source(pane.location.backend ?: return, entry), inPane = true)
    }

    private fun menu(pane: Pane, item: Source, inPane: Boolean) {
        val backend = item.backend
        val entry = item.entry
        val writable = backend.writable
        val kind = if (entry.isFolder) null else Kind.of(entry.name)
        choices(screen, entry.name, listOfNotNull(
            if (entry.isFolder) Choice(R.drawable.ic_panes, "Open in pane ${other(pane).label}") { other(pane).open(Location(backend, entry.path)) }
            else Choice(R.drawable.ic_send, "Open with another app") { openWith(item) },
            if (inPane) Choice(R.drawable.ic_select, "Select") { pane.toggle(entry) } else null,
            Choice(R.drawable.ic_copy, "Copy") { shelve(listOf(item), move = false) },
            if (writable) Choice(R.drawable.ic_cut, "Cut") { shelve(listOf(item), move = true) } else null,
            if (writable) Choice(R.drawable.ic_edit, "Rename") { rename(pane, item) } else null,
            if (kind == Kind.ARCHIVE) Choice(R.drawable.ic_archive, "Extract here") { extract(pane, item) } else null,
            if ((backend is Found || !inPane) && !entry.isFolder) Choice(R.drawable.ic_folder_open, "Show in its folder") { showInFolder(pane, item) } else null,
            Choice(R.drawable.ic_archive, "Compress to ZIP") { compress(pane, listOf(item)) },
            if (entry.isFolder) null else Choice(R.drawable.ic_share, "Share") { share(listOf(item)) },
            Choice(R.drawable.ic_text, "Info") { info(item) },
            if (writable) Choice(R.drawable.ic_delete, "Delete", danger = true) { delete(listOf(item)) } else null,
        ))
    }

    private fun showInFolder(pane: Pane, item: Source) {
        val file = (item.backend as? Found)?.file(item.entry.path) ?: (item.backend as? LocalBackend)?.file(item.entry.path)
        val folder = file?.parentFile ?: return
        val phone = app.places.phone
        val path = folder.path.removePrefix(phone.root.path)
        if (path == folder.path) pane.open(Location(LocalBackend(folder, folder.name))) else pane.open(Location(phone, path.ifEmpty { "/" }))
    }

    private fun sortName(sorting: Sorting) = when (sorting.key) {
        SortKey.NAME -> if (sorting.descending) "Name, Z to A" else "Name, A to Z"
        SortKey.DATE -> if (sorting.descending) "Newest first" else "Oldest first"
        SortKey.SIZE -> if (sorting.descending) "Largest first" else "Smallest first"
        SortKey.KIND -> "Kind"
    }

    private fun sortMenu(pane: Pane) = choices(screen, "Sort by", listOf(
        Sorting(SortKey.NAME), Sorting(SortKey.NAME, true), Sorting(SortKey.DATE, true), Sorting(SortKey.DATE),
        Sorting(SortKey.SIZE, true), Sorting(SortKey.SIZE), Sorting(SortKey.KIND),
    ).map { Choice(if (it == pane.sorting) R.drawable.ic_checked else R.drawable.ic_unchecked, sortName(it)) { pane.sort(it) } })

    // MARK: Opening

    fun openFile(pane: Pane, entry: Entry) {
        val backend = pane.location.backend ?: return
        if (Kind.of(entry.name) == Kind.ARCHIVE) return openArchive(pane, Source(backend, entry), null)
        val files = pane.rows.filter { !it.isFolder && Kind.of(it.name) != Kind.ARCHIVE }
        show(Viewing(files.map { Source(backend, it) }, files.indexOf(entry).coerceAtLeast(0)))
    }

    private fun show(what: Viewing) {
        app.viewing = what
        screen.startActivity(Intent(screen, ViewerActivity::class.java))
        screen.glide(R.anim.file_in, R.anim.list_out)
    }

    private fun openArchive(pane: Pane, item: Source, password: String?, ready: File? = null) {
        fetch("Opening ${item.entry.name}", listOf(item), ready?.let { listOf(it) }) { (file) ->
            waiting("Opening ${item.entry.name}", { ArchiveBackend(file, password, item.entry.name) }, { problem ->
                if (problem is PasswordNeeded) password(item.entry.name, problem.wrong) { openArchive(pane, item, it, file) } else failed(problem)
            }) { pane.open(Location(it)) }
        }
    }

    private fun password(name: String, wrong: Boolean, then: (String) -> Unit) =
        ask(screen, "Password for “$name”", "Password", act = "Open", type = SECRET, message = if (wrong) "The password was wrong." else null) {
            if (it.isEmpty()) "Enter the password." else null.also { _ -> then(it) }
        }

    /** Shows that something takes a while and can be cancelled. */
    fun <T> waiting(title: String, body: (Meter) -> T, failed: (Throwable) -> Unit = ::failed, done: (T) -> Unit) {
        var shown: AlertDialog? = null
        val job = Job.start(body, {
            shown?.dismiss()
            failed(it)
        }) {
            shown?.dismiss()
            done(it)
        }
        // Quick work shows nothing at all.
        later(350) {
            if (!job.over && !screen.isFinishing) shown = dialog(screen, title, null, android.widget.ProgressBar(screen).apply { setPadding(0, 0, 0, screen.dp(16)) }) {
                setNegativeButton("Cancel") { _, _ -> job.cancel() }
                setCancelable(false)
            }
        }
    }

    /** Files on this phone for things that aren't: a server's or an archive's file is copied to the app's own cache. */
    private fun fetch(title: String, items: List<Source>, ready: List<File>? = null, done: (List<File>) -> Unit) {
        if (ready != null) return done(ready)
        waiting(title, { meter -> items.map { onPhone(app, it, meter) } }, done = done)
    }

    fun openWith(item: Source) = fetch("Opening ${item.entry.name}", listOf(item)) { (file) ->
        val uri = FilesProvider.lend(file, item.entry.name)
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, Kind.mime(item.entry.name)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { screen.startActivity(Intent.createChooser(view, item.entry.name)) }.onFailure { failed(it) }
    }

    fun share(items: List<Source>) {
        val files = items.filter { !it.entry.isFolder }
        if (files.isEmpty()) return tell(screen, "Folders can’t be shared", "Compress the folder to a ZIP file first.")
        fetch("Preparing ${count(files.size, "file")}", files) { ready ->
            val uris = ArrayList(ready.mapIndexed { index, file -> FilesProvider.lend(file, files[index].entry.name) })
            val kinds = files.map { Kind.mime(it.entry.name) }.distinct()
            val intent = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
            else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            intent.type = kinds.singleOrNull() ?: "*/*"
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            // The chooser passes the right to read on only for what is in the clip.
            intent.clipData = ClipData.newRawUri(null, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it as Uri)) } }
            screen.startActivity(Intent.createChooser(intent, null))
        }
    }

    // MARK: Copy, cut, paste, send

    fun shelve(pane: Pane, move: Boolean) = shelve(pane.chosen(), move).also { pane.selectMode(false) }

    private fun shelve(items: List<Source>, move: Boolean) {
        if (items.isEmpty()) return
        app.shelf = Shelf(items, move)
        refreshBars()
    }

    private fun refreshBars() = app.panes.forEach { it.view?.invoke(null) }

    fun paste(pane: Pane) {
        val shelf = app.shelf ?: return
        val to = pane.location.backend ?: return
        activate(pane)
        screen.askForNotifications()
        app.work.copy(shelf.items, to, pane.location.path, shelf.move) {
            // What was moved is no longer where it was.
            if (shelf.move && app.shelf === shelf) app.shelf = null
            refreshBars()
        }
    }

    fun send(pane: Pane) {
        val target = other(pane)
        val to = target.location.backend
        val items = pane.chosen()
        if (to == null || !to.writable) return tell(screen, "Choose where to send it", "Open the folder in pane ${target.label} first. Send copies there in one tap.")
        screen.askForNotifications()
        if (app.work.copy(items, to, target.location.path, move = false)) pane.selectMode(false)
    }

    fun delete(pane: Pane) = delete(pane.chosen())

    private fun delete(items: List<Source>) {
        if (items.isEmpty()) return
        val what = if (items.size == 1) "“${items[0].entry.name}”" else count(items.size, "item")
        val folders = items.count { it.entry.isFolder }
        val more = if (folders == 0) "" else " with everything inside"
        confirm(screen, "Delete $what?", "This removes ${if (items.size == 1) "it" else "them"}$more for good. There is no recycle bin.", "Delete") { app.work.delete(items) }
    }

    fun ask(question: Work.Question): AlertDialog {
        val clash = question.clash
        fun about(entry: Entry) = listOfNotNull(entry.size?.let(Bytes::size), date(screen, entry.modified).ifEmpty { null }).joinToString(", ").ifEmpty { "folder" }
        var all = false
        val view = page(screen) {
            addView(label(context, "There: ${about(clash.existing)}\nNew: ${about(clash.incoming)}", 15f))
            clash.whyNotReplace?.let { addView(label(context, "Replace is off. $it", 14f, R.color.quiet).apply { setPadding(0, context.dp(8), 0, 0) }) }
            if (clash.more > 0) addView(check(context, "Do the same for the next ${clash.more}", false) { all = it })
        }
        val shown = dialog(screen, "“${clash.existing.name}” is already there", null, view) {
            setCancelable(false)
            setPositiveButton("Keep both") { _, _ -> question.reply(Answer(Reply.KEEP_BOTH, all)) }
            if (clash.whyNotReplace == null) setNegativeButton("Replace") { _, _ -> question.reply(Answer(Reply.REPLACE, all)) }
            setNeutralButton("Skip") { _, _ -> question.reply(Answer(Reply.SKIP, all)) }
        }
        shown.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(screen.color(R.color.danger))
        return shown
    }

    // MARK: Names

    private fun newFolder(pane: Pane) {
        val (backend, path) = pane.location
        ask(screen, "New folder", "Name", act = "Create") { typed ->
            val name = typed.trim()
            problem(name) ?: null.also {
                waiting("Creating “$name”", { backend!!.makeFolder(Paths.child(path, name)) }) { pane.load() }
            }
        }
    }

    private fun problem(name: String): String? = runCatching { Names.check(name) }.exceptionOrNull()?.message
        ?: if (Names.portable(name) != name) "This name has a character that can’t be used." else null

    private fun rename(pane: Pane, item: Source) = ask(screen, "Rename", "Name", item.entry.name, "Rename") { typed ->
        val name = typed.trim()
        if (name == item.entry.name) null else problem(name) ?: null.also {
            waiting("Renaming", {
                item.backend.rename(item.entry.path, Paths.child(Paths.parent(item.entry.path), name))
                (item.backend as? LocalBackend)?.let { phone ->
                    app.places.changed(listOf(phone.file(item.entry.path), phone.file(Paths.child(Paths.parent(item.entry.path), name))))
                }
            }) { pane.load() }
        }
    }

    private fun batchRename(pane: Pane, items: List<Source>) {
        val entries = items.map { it.entry }
        val backend = items[0].backend
        if (entries.map { Paths.parent(it.path) }.distinct().size > 1) return tell(screen, "These are in different folders", "Rename the items of one folder at a time.")
        val others = pane.rows.filter { it.path !in pane.selected }.map { it.name }.toSet()
        var plan = BatchRename()
        val preview = label(screen, "", 13f, R.color.quiet)
        lateinit var shown: AlertDialog
        fun rows() = plan.plan(entries, others)
        fun update() {
            val rows = rows()
            preview.text = rows.take(4).joinToString("\n") { "${it.entry.name}  →  ${it.name}" + (it.problem?.let { why -> "\n    $why" } ?: "") } +
                if (rows.size > 4) "\n…" else ""
            shown.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = rows.any { it.changed } && rows.all { it.problem == null }
        }
        fun android.widget.EditText.told(change: (String) -> Unit) = apply {
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: android.text.Editable) {
                    change(s.toString())
                    update()
                }
            })
        }
        val view = page(screen) {
            addView(field(context, "Find").told { plan = plan.copy(find = it) })
            addView(field(context, "Replace with").told { plan = plan.copy(replace = it) })
            addView(field(context, "Put before the name").told { plan = plan.copy(prefix = it) })
            addView(field(context, "Put after the name").told { plan = plan.copy(suffix = it) })
            addView(check(context, "Number them (_001, _002 …)", false) {
                plan = plan.copy(number = it)
                update()
            })
            addView(check(context, "Small letters", false) {
                plan = plan.copy(case = if (it) BatchRename.Case.LOWER else BatchRename.Case.KEEP)
                update()
            })
            addView(preview)
        }
        shown = dialog(screen, "Rename ${items.size} items", null, view) {
            setPositiveButton("Rename") { _, _ ->
                val rows = rows()
                pane.selectMode(false)
                waiting("Renaming", { plan.run(backend, rows, app.journal) }, {
                    failed(it)
                    pane.load()
                }) { pane.load() }
            }
            setNegativeButton("Cancel", null)
        }
        update()
    }

    // MARK: Archives

    /** Where a new ZIP or an extracted folder goes: here if possible, otherwise into the other pane. */
    private fun target(pane: Pane): Pair<Backend, String>? {
        for (candidate in listOf(pane, other(pane))) {
            val (backend, path) = candidate.location
            if (backend != null && backend.writable) return backend to path
        }
        tell(screen, "There is no folder for the result", "Open a folder in the other pane first.")
        return null
    }

    private fun compress(pane: Pane, items: List<Source>) {
        val (to, folder) = target(pane) ?: return
        val first = items[0].entry
        val suggested = (if (items.size > 1) pane.location.title() else if (first.isFolder) first.name else first.name.substringBeforeLast('.')) + ".zip"
        ask(screen, "Compress to ZIP", "Name", suggested, "Compress") { typed ->
            val name = typed.trim().let { if (it.endsWith(".zip", true)) it else "$it.zip" }
            problem(name) ?: null.also {
                pane.selectMode(false)
                app.work.start("Compressing ${count(items.size, "item")}") { operation ->
                    val folderHere = app.openedFolder()
                    try {
                        val file = File(folderHere, name)
                        ArchiveBackend.compress(items, file, operation.meter)
                        val here = LocalBackend(folderHere, "New")
                        put(listOf(Source(here, here.stat("/$name")!!)), to, folder, operation)
                    } finally {
                        folderHere.deleteRecursively()
                    }
                }
            }
        }
    }

    private fun put(items: List<Source>, to: Backend, folder: String, operation: Operation): String {
        val outcome = Transfer(app.journal, operation.meter.quiet()) { Answer(Reply.KEEP_BOTH) }.run(items, to, folder, move = false)
        if (to is LocalBackend) app.places.changed(outcome.names.map { to.file(Paths.child(folder, it)) })
        return "“${outcome.names.first()}” is ready in ${if (folder == "/") to.title else Paths.name(folder)}."
    }

    private fun extract(pane: Pane, item: Source, password: String? = null, ready: File? = null) {
        val (to, folder) = target(pane) ?: return
        fetch("Opening ${item.entry.name}", listOf(item), ready?.let { listOf(it) }) { (file) ->
            waiting("Opening ${item.entry.name}", { ArchiveBackend(file, password, item.entry.name) }, { problem ->
                if (problem is PasswordNeeded) password(item.entry.name, problem.wrong) { extract(pane, item, it, file) } else failed(problem)
            }) { archive ->
                val name = item.entry.name.substringBeforeLast('.').removeSuffix(".tar")
                val started = app.work.start("Extracting “${item.entry.name}”") { operation ->
                    archive.use {
                        operation.total = archive.everything.sumOf { it.size ?: 0 }
                        val top = Entry(name, "/", true)
                        val outcome = Transfer(app.journal, operation.meter) { Answer(Reply.KEEP_BOTH) }.run(listOf(Source(archive, top)), to, folder, move = false)
                        "Extracted to “${outcome.names.first()}”."
                    }
                }
                if (!started) archive.close()
            }
        }
    }

    // MARK: Info

    fun info(item: Source) {
        val entry = item.entry
        val rows = StringBuilder()
        rows.append(if (entry.isFolder) "Folder" else Kind.mime(entry.name)).append('\n')
        entry.size?.let { rows.append("${Bytes.size(it)} (${"%,d".format(it)} bytes)\n") }
        date(screen, entry.modified).takeIf { it.isNotEmpty() }?.let { rows.append("Changed $it\n") }
        rows.append("In ${item.backend.title}${Paths.parent(entry.path).let { if (it == "/") "" else it }}")
        val more = label(screen, "", 14f, R.color.quiet).apply { setTextIsSelectable(true) }
        val view = page(screen) {
            addView(label(context, rows, 15f).apply { setTextIsSelectable(true) })
            addView(more)
        }
        var job: Job? = null
        fun sums() {
            more.text = "Working out checksums…"
            job = Job.start({ meter -> item.backend.open(entry.path).use { Bytes.digests(it, meter, "SHA-256", "MD5") } }, { more.text = words(it) }) { (sha, md5) ->
                more.text = "\nSHA-256\n$sha\n\nMD5\n$md5"
            }
        }
        val shown = dialog(screen, entry.name, null, view) {
            setPositiveButton("Close", null)
            if (!entry.isFolder && (entry.size ?: 0) > 64_000_000) setNeutralButton("Checksums", null)
            setOnDismissListener { job?.cancel() }
        }
        shown.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
            it.visibility = View.GONE
            sums()
        }
        if (entry.isFolder) {
            more.text = "Counting…"
            job = Job.start({ Tools.measure(item.backend, listOf(entry), it) }, { more.text = words(it) }) {
                more.text = "\n${Bytes.size(it.bytes)} in ${count(it.files, "file")} and ${count(it.folders - 1, "folder")}"
            }
        } else if ((entry.size ?: 0) <= 64_000_000) {
            sums()
        }
    }

    // MARK: Duplicates and comparing

    private fun duplicates(backend: Backend, path: String, title: String) =
        waiting("Looking for duplicates in “$title”", { Tools.duplicates(backend, path, it) }) { report ->
            if (report.groups.isEmpty()) return@waiting tell(screen, "No duplicates", "No two files in “$title” have the same content.")
            val chosen = HashMap<Tools.Duplicates, MutableSet<String>>()
            lateinit var shown: AlertDialog
            fun update() {
                val files = chosen.values.sumOf { it.size }
                val bytes = chosen.entries.sumOf { (group, paths) -> paths.size * (group.files.first().size ?: 0) }
                shown.getButton(AlertDialog.BUTTON_POSITIVE).apply {
                    isEnabled = files > 0 && backend.writable
                    text = if (files == 0) "Delete" else "Delete $files (${Bytes.size(bytes)})"
                }
            }
            val view = page(screen) {
                addView(label(context, "Same content, whatever the name. At least one copy of each stays.", 14f, R.color.quiet))
                if (report.skipped > 0) addView(label(context, "${count(report.skipped, "item")} couldn’t be read.", 14f, R.color.quiet))
                for (group in report.groups.take(200)) {
                    addView(label(context, "${count(group.files.size, "copy", "copies")} of ${Bytes.size(group.files.first().size ?: 0)}", bold = true).apply { setPadding(0, context.dp(14), 0, 0) })
                    val boxes = ArrayList<CheckBox>()
                    for (file in group.files) boxes += check(context, file.path, false) { on ->
                        val paths = chosen.getOrPut(group) { HashSet() }
                        if (on) paths += file.path else paths -= file.path
                        // The last one that isn't ticked can't be.
                        boxes.forEach { box -> box.isEnabled = box.isChecked || paths.size < group.files.size - 1 }
                        update()
                    }.also { addView(it) }
                }
            }
            shown = dialog(screen, "Duplicate files", null, view) {
                setPositiveButton("Delete") { _, _ ->
                    val picked = chosen.filter { it.value.isNotEmpty() }
                    confirm(screen, "Delete ${count(picked.values.sumOf { it.size }, "duplicate")}?", "This removes them for good. Files that changed since the search are kept.", "Delete") {
                        app.work.start("Deleting duplicates") { operation ->
                            val gone = picked.flatMap { (group, paths) -> Tools.deleteDuplicates(backend, group, paths, operation.meter) }
                            if (backend is LocalBackend) app.places.changed(gone.map(backend::file))
                            val kept = picked.values.sumOf { it.size } - gone.size
                            "Deleted ${count(gone.size, "duplicate")}." + if (kept > 0) " Kept $kept that changed." else ""
                        }
                    }
                }
                setNegativeButton("Close", null)
            }
            update()
        }

    private fun compare(left: Pane, right: Pane) {
        val a = left.location
        val b = right.location
        fun run(contents: Boolean) = waiting("Comparing", { Tools.compare(a.backend!!, a.path, b.backend!!, b.path, contents, it) }) { all ->
            val different = all.filter { it.difference != Tools.Difference.SAME }
            if (different.isEmpty()) {
                val how = if (contents) "Every file has the same content." else "Names and sizes are the same. Contents weren’t read."
                return@waiting tell(screen, "The folders match", how)
            }
            val view = page(screen) {
                for ((kind, title) in listOf(
                    Tools.Difference.DIFFERENT to "Different", Tools.Difference.ONLY_LEFT to "Only in ${left.label} · ${a.title()}", Tools.Difference.ONLY_RIGHT to "Only in ${right.label} · ${b.title()}",
                )) {
                    val rows = different.filter { it.difference == kind }
                    if (rows.isEmpty()) continue
                    addView(label(context, "$title (${rows.size})", bold = true).apply { setPadding(0, context.dp(12), 0, context.dp(2)) })
                    addView(label(context, rows.take(300).joinToString("\n") { it.path } + if (rows.size > 300) "\n…" else "", 14f))
                }
            }
            dialog(screen, count(different.size, "difference"), null, view) { setPositiveButton("Close", null) }
        }
        dialog(screen, "Compare the two panes", "By name and size is quick. By content reads every file on both sides.") {
            setPositiveButton("Content") { _, _ -> run(true) }
            setNegativeButton("Name and size") { _, _ -> run(false) }
            setNeutralButton("Cancel", null)
        }
    }

    // MARK: Settings

    fun settings() {
        val settings = app.settings
        lateinit var shown: AlertDialog
        val view = page(screen) {
            addView(label(context, "Look", bold = true))
            for (look in Settings.Look.values()) addView(TextView(context).apply {
                text = look.title
                textSize = 16f
                setTextColor(context.color(R.color.words))
                gravity = android.view.Gravity.CENTER_VERTICAL
                setCompoundDrawables(context.icon(if (look == settings.look) R.drawable.ic_checked else R.drawable.ic_unchecked), null, null, null)
                compoundDrawablePadding = context.dp(12)
                minHeight = context.dp(44)
                background = context.touchable()
                setOnClickListener {
                    shown.dismiss()
                    settings.look = look
                    settings.applyLook(context)
                    screen.recreate()
                }
            }, box(ViewGroup.LayoutParams.MATCH_PARENT))
            addView(row(context) {
                background = context.touchable()
                minimumHeight = context.dp(56)
                addView(column(context) {
                    addView(label(context, "Background", bold = true))
                    addView(label(context, if (settings.solid) "Off with the plain look" else settings.background.title, 14f, R.color.quiet))
                }, box(0, weight = 1f))
                addView(android.widget.ImageView(context).apply { setImageDrawable(context.icon(R.drawable.ic_next, R.color.quiet, 18)) }, box(context.dp(18), context.dp(18)))
                setOnClickListener {
                    shown.dismiss()
                    backgrounds.show()
                }
                on(!settings.solid)
            }, box(ViewGroup.LayoutParams.MATCH_PARENT))
            addView(line(context))
            addView(check(context, "Plain look without glass", settings.solid) { on ->
                shown.dismiss()
                settings.solid = on
                screen.recreate()
            })
            addView(check(context, "Show hidden files", settings.hidden) { on ->
                settings.hidden = on
                app.panes.forEach { it.hidden(on) }
            })
            addView(label(context, "NewExplorer for Android ${version(context)}", 13f, R.color.quiet).apply { setPadding(0, context.dp(12), 0, 0) })
        }
        shown = dialog(screen, "Settings", null, view) { setPositiveButton("Close", null) }
    }
}

fun version(context: android.content.Context): String = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

/** The file itself when it is on this phone, otherwise a copy of it in the app's cache. */
fun onPhone(app: App, item: Source, meter: Meter): File {
    val backend = item.backend
    if (backend is LocalBackend) return backend.file(item.entry.path)
    if (backend is Found) backend.file(item.entry.path)?.let { return it }
    val file = File(app.openedFolder(), Names.portable(item.entry.name))
    try {
        backend.open(item.entry.path).use { input -> file.outputStream().use { Bytes.pump(input, it, meter) } }
        val size = item.entry.size
        if (size != null && size != file.length()) throw com.newexplorer.core.ExplorerError("“${item.entry.name}” didn’t arrive completely.")
    } catch (e: Throwable) {
        file.parentFile?.deleteRecursively()
        throw e
    }
    return file
}
