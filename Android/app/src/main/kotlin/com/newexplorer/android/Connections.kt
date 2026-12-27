package com.newexplorer.android

import android.app.AlertDialog
import android.content.Intent
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import com.newexplorer.core.Backend
import com.newexplorer.core.CompanionBackend
import com.newexplorer.core.DavLogin
import com.newexplorer.core.ExplorerError
import com.newexplorer.core.PairAnswer
import com.newexplorer.core.Cable
import com.newexplorer.core.PairState
import com.newexplorer.core.Pairing
import com.newexplorer.core.PairingLink
import com.newexplorer.core.SignInFailed
import com.newexplorer.core.SmbBackend
import com.newexplorer.core.SmbLogin
import com.newexplorer.core.UntrustedServer
import com.newexplorer.core.WebDavBackend

/** Adding, opening and forgetting PCs and servers. */
class Connections(private val screen: MainActivity, private val actions: Actions) {
    private val app = screen.app

    /** Straight to the camera. */
    fun scan(pane: Pane) {
        actions.activate(pane)
        screen.startActivityForResult(Intent(screen, ScanActivity::class.java), ScanActivity.REQUEST)
    }

    fun show(pane: Pane) = choices(screen, "Connections", app.servers.all.map { server ->
        Choice(server.kind.icon, server.title, about(server), hold = { menu(pane, server) }) { open(pane, server) }
    } + (if (app.servers.all.isEmpty()) emptyList() else listOf(null)) + adding(pane) + null +
        Choice(R.drawable.ic_phone, "Open this phone on a PC", "Its files and photos, in NewExplorer Companion") { access() })

    private fun about(server: Server) = listOfNotNull(
        "On the USB cable".takeIf { server.kind == Server.Kind.COMPANION && Cable.reaches(server.trust) },
        "Can open this phone".takeIf { server.opens },
    ).joinToString(". ").ifEmpty { server.kind.title }

    // MARK: The PC opens this phone

    private fun access() {
        val able = app.servers.all.filter(app.access::possible)
        when {
            able.isEmpty() -> tell(screen, "Add the PC first", "Scan the QR code in NewExplorer Companion on your PC, in Settings under Connections. After that, the PC can open this phone if you let it.")
            able.size == 1 -> access(able[0])
            else -> choices(screen, "Open this phone on", able.map { Choice(R.drawable.ic_pc, it.title, if (it.opens) "On" else "Off") { access(it) } })
        }
    }

    /** Says what the PC can do before it is turned on, and how it stands afterwards. */
    fun access(server: Server) {
        val access = app.access
        val settings = app.settings
        val state = label(screen, access.line(server), bold = true).apply { setPadding(0, 0, 0, context.dp(10)) }
        fun isOn() = app.servers.all.firstOrNull { it.id == server.id }?.opens == true
        val shown = dialog(screen, "Open this phone on “${server.name}”", null, page(screen) {
            addView(state)
            addView(label(context, "NewExplorer Companion on the PC then shows this phone’s photos and files, over Wi-Fi or a USB cable. " +
                "Whoever sits at the PC can open, copy, add, replace, rename and delete files here until you turn this off.", 15f))
            addView(check(context, "Photos and videos", settings.sharesPhotos) {
                settings.sharesPhotos = it
                access.shareAgain()
            })
            addView(check(context, "Files on this phone", settings.sharesFiles) {
                settings.sharesFiles = it
                access.shareAgain()
            })
            if (!app.places.allowed) addView(label(context, "NewExplorer has no access to the phone’s files yet, so the PC sees only this app’s own.", 13f, R.color.danger))
        }) {
            setPositiveButton(if (isOn()) "Turn off" else "Turn on", null)
            setNegativeButton("Close", null)
        }
        val button = shown.getButton(AlertDialog.BUTTON_POSITIVE)
        access.watcher = {
            state.text = access.line(server)
            button.text = if (isOn()) "Turn off" else "Turn on"
        }
        shown.setOnDismissListener { access.watcher = null }
        button.setOnClickListener {
            val on = !isOn()
            access.turn(server, on)
            if (on) screen.askForNotifications()
        }
    }

    fun add(pane: Pane) = choices(screen, "Add a PC or server", adding(pane))

    private fun adding(pane: Pane): List<Choice> = listOf(
        Choice(R.drawable.ic_qr, "Scan the code of your PC", "It’s in NewExplorer Companion, in Settings under Connections") {
            screen.startActivityForResult(Intent(screen, ScanActivity::class.java), ScanActivity.REQUEST)
        },
        Choice(R.drawable.ic_pc, "Enter the PC’s address", "NewExplorer Companion, without a camera") { companion(pane) },
        Choice(R.drawable.ic_server, Server.Kind.SMB.title, "A shared folder of a PC, Mac or NAS") { smb(pane) },
        Choice(R.drawable.ic_server, Server.Kind.SFTP.title) { sftp(pane) },
        Choice(R.drawable.ic_globe, Server.Kind.WEBDAV.title) { webdav(pane) },
    )

    fun menu(pane: Pane, server: Server) = choices(screen, server.title, listOfNotNull(
        Choice(R.drawable.ic_next, "Open") { open(pane, server) },
        if (app.access.possible(server)) Choice(R.drawable.ic_phone, "Open this phone on the PC", if (server.opens) "On" else "Off") { access(server) } else null,
        Choice(R.drawable.ic_edit, "Rename in list") {
            ask(screen, "Name in the list", "Name", server.name, "Save") { typed ->
                if (typed.isBlank()) "Enter a name." else null.also {
                    app.servers.save((app.servers.all.firstOrNull { it.id == server.id } ?: server).copy(name = typed.trim()))
                    app.panes.forEach { if (it.location.isHome) it.load() }
                }
            }
        },
        Choice(R.drawable.ic_delete, "Forget", "Removes it and its password from this phone", danger = true) { forget(server) },
    ))

    private fun forget(server: Server) = confirm(screen, "Forget “${server.title}”?", "Files on it stay as they are.", "Forget") {
        app.servers.forget(server)
        app.access.refresh()
        app.panes.forEach { if (it.location.isHome) it.load() }
        val pairing = server.pairing ?: return@confirm
        // The PC is told too, so this phone's grant ends there. If it is off now, it can be removed in Companion's window.
        background.execute {
            runCatching { companion(server).use { it.revoke(pairing, app.settings.phoneId, phoneName(), version(app)) } }
        }
    }

    // MARK: Opening

    fun open(pane: Pane, server: Server) = connect(pane, server, save = false)

    /** Connects, asks about an unknown certificate or host key, and only then saves and shows the server. */
    private fun connect(pane: Pane, server: Server, save: Boolean, failed: ((Throwable) -> Unit)? = null, then: () -> Unit = {}) {
        actions.waiting("Connecting to ${server.title}", {
            val backend = server.backend()
            try {
                backend.list("/")
                backend
            } catch (e: Throwable) {
                backend.close()
                throw e
            }
        }, { problem ->
            when {
                problem is UntrustedServer -> trust(problem) { connect(pane, server.copy(trust = problem.fingerprint), true, failed, then) }
                problem is SignInFailed && server.kind == Server.Kind.COMPANION && server.pairing != null ->
                    dialog(screen, "The PC no longer trusts this phone", "It was removed in NewExplorer Companion on the PC, or the PC was set up again.") {
                        setPositiveButton("Pair again") { _, _ -> pairAgain(pane, server) }
                        setNegativeButton("Cancel", null)
                    }
                failed != null -> failed(problem)
                else -> tell(screen, "“${server.title}” didn’t open", words(problem))
            }
        }) { backend: Backend ->
            if (save) {
                app.servers.save(server)
                app.access.refresh(retry = true)
            }
            pane.open(Location(backend))
            then()
            // Interrupted copies on this server are finished or undone now that it can be reached.
            background.execute { recover(backend) }
        }
    }

    private fun recover(backend: Backend) {
        // SFTP names its files from the server's own top folder.
        val whole = if (backend is com.newexplorer.core.SftpBackend && backend.absolute("/") != "/") return else backend
        val kept = runCatching { app.journal.recover(whole) }.getOrDefault(emptyList())
        if (kept.isNotEmpty()) main { app.work.say("An earlier copy to “${backend.title}” was interrupted. The old version was kept as “${kept.first()}”.") }
    }

    private fun trust(server: UntrustedServer, yes: () -> Unit) {
        val changed = server.saved != null
        val message = (if (changed) "“${server.host}” now shows another key than before. That happens when it was set up again, but also when another computer answers in its place.\n\n"
        else "This is the first connection to “${server.host}”. Compare this fingerprint with the one the server shows.\n\n") + server.fingerprint
        val shown = dialog(screen, if (changed) "The server’s identity changed" else "Is this the right server?", message) {
            setPositiveButton(if (changed) "Trust the new one" else "Trust") { _, _ -> yes() }
            setNegativeButton("Cancel", null)
        }
        if (changed) shown.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(screen.color(R.color.danger))
    }

    // MARK: Forms

    /** A form that stays open until the server answers, so a typing mistake doesn't cost everything. */
    private fun form(title: String, build: LinearLayout.() -> Unit, connect: (AlertDialog) -> Unit) {
        val shown = dialog(screen, title, null, page(screen, build)) {
            setPositiveButton("Connect", null)
            setNegativeButton("Cancel", null)
        }
        shown.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { connect(shown) }
    }

    private fun EditText.need(what: String): Boolean {
        if (text.isNotBlank()) return true
        error = what
        requestFocus()
        return false
    }

    private fun words(field: EditText) = field.text.toString().trim()

    private fun submit(pane: Pane, form: AlertDialog, server: Server) {
        connect(pane, server, save = true, failed = { tell(screen, "“${server.title}” didn’t open", words(it)) })
        form.dismiss()
    }

    private fun smb(pane: Pane) {
        val host = field(screen, "Computer name or IP address", type = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val user = field(screen, "User name (empty for a guest)")
        val secret = field(screen, "Password", type = SECRET)
        val share = field(screen, "Shared folder")
        fun login() = SmbLogin(words(host), words(user), secret.text.toString())
        form("Network share (SMB)", {
            for (field in listOf(host, user, secret, share)) addView(field)
            addView(wordButton(context, R.drawable.ic_search, "Show shared folders") {
                if (!host.need("Enter the computer’s name or address.")) return@wordButton
                val login = login()
                actions.waiting("Asking ${login.host}", { SmbBackend.shares(login) }) { found ->
                    if (found.isEmpty()) tell(screen, "No shared folders", "“${login.host}” shares no folder with this user.")
                    else choices(screen, "Shared folders of ${login.host}", found.map { Choice(R.drawable.ic_folder, it) { share.setText(it) } })
                }
            })
            addView(label(context, "Use the password of the Windows account. A Windows Hello PIN doesn’t work here.", 13f, R.color.quiet))
        }) { form ->
            if (host.need("Enter the computer’s name or address.") && share.need("Enter the shared folder’s name.")) {
                submit(pane, form, Server(Server.Kind.SMB, "", words(host), share = words(share), user = words(user), secret = secret.text.toString()))
            }
        }
    }

    private fun sftp(pane: Pane) {
        val host = field(screen, "Host name or IP address", type = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val port = field(screen, "Port", "22", InputType.TYPE_CLASS_NUMBER)
        val user = field(screen, "User name")
        val secret = field(screen, "Password, or the key’s passphrase", type = SECRET)
        val key = field(screen, "Private key (optional, paste it here)", type = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS).apply { maxLines = 4 }
        val start = field(screen, "Folder to open", "/")
        form("SFTP / SSH", { for (field in listOf(host, port, user, secret, key, start)) addView(field) }) { form ->
            if (host.need("Enter the server’s address.") && user.need("Enter the user name.")) {
                submit(pane, form, Server(
                    Server.Kind.SFTP, "", words(host), words(port).toIntOrNull()?.takeIf { it in 1..65535 } ?: 22, words(start).trimEnd('/'), words(user),
                    secret.text.toString(), key.text.toString().trim().takeIf { it.isNotEmpty() }?.plus("\n"),
                ))
            }
        }
    }

    private fun webdav(pane: Pane) {
        val address = field(screen, "Address, such as https://nas:5006/home", type = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val user = field(screen, "User name (optional)")
        val secret = field(screen, "Password", type = SECRET)
        form("WebDAV server", { for (field in listOf(address, user, secret)) addView(field) }) { form ->
            val url = runCatching { WebDavBackend.address(words(address)) }.getOrElse {
                address.error = it.message
                return@form
            }
            val server = Server(Server.Kind.WEBDAV, url.host, url.text, user = words(user), secret = secret.text.toString())
            if (url.isHttps || server.user.isEmpty()) return@form submit(pane, form, server)
            confirm(screen, "Send the password unprotected?", "This address starts with http, so anyone on the network can read the password and the files.", "Connect anyway") {
                submit(pane, form, server)
            }
        }
    }

    // MARK: NewExplorer Companion

    private fun companion(pane: Pane) {
        val address = field(screen, "Address in Companion’s settings", "https://", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val token = field(screen, "Password, such as K7JK-8BAZ-577T", type = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        form("NewExplorer Companion", { for (field in listOf(address, token)) addView(field) }) { form ->
            val url = runCatching { WebDavBackend.address(words(address)) }.getOrElse {
                address.error = it.message
                return@form
            }
            if (!url.isHttps) {
                address.error = "The address starts with https."
                return@form
            }
            if (!token.need("Enter the password.")) return@form
            form.dismiss()
            val code = PairingLink(url.text, PairingLink.token(words(token)), "", "")
            // The certificate isn't known yet, so the first try only shows it. The password isn't sent.
            actions.waiting("Connecting to ${url.host}", {
                CompanionBackend(code.address, DavLogin.Token(code.token), null).use { it.info() }
                throw ExplorerError("This isn’t NewExplorer Companion’s own certificate. Use “WebDAV server” for it.")
            }, { problem ->
                if (problem is UntrustedServer) trust(problem) { found(pane, code.copy(fingerprint = problem.fingerprint)) }
                else tell(screen, "The PC didn’t answer", words(problem))
            }) { _: Unit -> }
        }
    }

    /** A code was scanned or typed: the phone asks the PC to trust it, and shows the digits to compare. */
    fun found(pane: Pane, code: PairingLink) {
        val known = app.servers.all.firstOrNull { it.kind == Server.Kind.COMPANION && it.trust?.let { pin -> com.newexplorer.core.Fingerprint.same(pin, code.fingerprint) } == true }
        val server = Server(Server.Kind.COMPANION, code.pcName, code.address, secret = code.token, trust = code.fingerprint, id = known?.id ?: com.newexplorer.core.Journal.newId(),
            // Pairing again with the same PC doesn't take back what the person allowed it.
            opens = known?.opens == true)
        pair(pane, server)
    }

    private fun pairAgain(pane: Pane, server: Server) = tell(
        screen, "Pair again", "Scan the QR code in NewExplorer Companion on “${server.title}”, in Settings under Connections, from “Add a PC or server” in pane ${pane.label}.",
    )

    private fun companion(server: Server) = server.backend() as CompanionBackend

    private fun pair(pane: Pane, server: Server) {
        val pairing = Pairing.new()
        val phone = app.settings.phoneId
        val version = version(app)
        actions.waiting("Connecting to ${server.title}", {
            companion(server).use {
                val info = it.info()
                info to it.offer(pairing, phone, phoneName(), version)
            }
        }) { (info, answer) ->
            val named = if (server.name.isBlank()) server.copy(name = info.pcName) else server
            compare(pane, named, pairing, answer)
        }
    }

    private fun compare(pane: Pane, server: Server, pairing: Pairing, first: PairAnswer) {
        // Worked out here, from what this phone knows. The PC's own digits are the ones on its screen.
        val digits = pairing.code(server.trust!!)
        var over = false
        val shown = dialog(screen, "Approve this phone on “${server.name}”", null, page(screen) {
            addView(label(context, "NewExplorer Companion on the PC shows this phone with six digits. Press Approve there if they are these:"))
            addView(label(context, "${digits.take(3)} ${digits.drop(3)}", 34f, R.color.accent, bold = true).apply {
                textAlignment = View.TEXT_ALIGNMENT_CENTER
                setPadding(0, context.dp(14), 0, context.dp(14))
                contentDescription = digits.toList().joinToString(" ")
            })
            addView(label(context, "Waiting for the PC…", 14f, R.color.quiet))
        }) {
            setNegativeButton("Cancel") { _, _ ->
                over = true
                background.execute { runCatching { companion(server).use { it.revoke(pairing, app.settings.phoneId, phoneName(), version(app)) } } }
            }
            setCancelable(false)
        }

        fun next(answer: PairAnswer) {
            if (over || screen.isDestroyed) return
            when (answer.state) {
                PairState.APPROVED -> {
                    shown.dismiss()
                    val grant = answer.grant ?: return tell(screen, "The PC gave no access", "Update NewExplorer Companion on the PC and try again.")
                    // From now on this phone uses its own grant, and the password from the code is forgotten.
                    val paired = server.copy(secret = grant, pairing = pairing)
                    connect(pane, paired, save = true) { access(paired) }
                }
                // Companion before Build 76 asks nobody. It knows this phone's key now, and the phone keeps the PC's password.
                PairState.OLD -> {
                    shown.dismiss()
                    val paired = server.copy(pairing = pairing)
                    connect(pane, paired, save = true) { access(paired) }
                }
                PairState.REVOKED -> {
                    shown.dismiss()
                    tell(screen, "The PC declined", "Someone pressed Decline on “${server.name}”. Scan the code again to ask once more.")
                }
                else -> later(1500) {
                    if (over) return@later
                    Job.start({ companion(server).use { it.pairingState(pairing, app.settings.phoneId, phoneName(), version(app)) } }, { next(answer) }) { next(it) }
                }
            }
        }
        next(first)
    }
}
