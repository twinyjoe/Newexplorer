package com.newexplorer.android

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.os.Build
import com.newexplorer.core.Cable
import com.newexplorer.core.CableLink
import com.newexplorer.core.Fingerprint
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * The USB cable to a PC where someone chose "Switch to USB" in NewExplorer Companion. Android tells the app when it is there
 * and asks the person before the app gets it. From then on the connections to that PC go over it ([Cable]), with the same
 * pairing as over Wi-Fi. Everything here runs on the main thread.
 */
class UsbCable(private val app: App) {
    private var link: CableLink? = null
    /** It was asked for once. Someone who said no isn't asked again until the cable is plugged in anew. */
    private var asked = false
    private var opening = false
    private var listening = false
    /** How often the cable ended by itself while it stayed plugged in. */
    private var failures = 0
    private val manager: UsbManager? get() = app.getSystemService(UsbManager::class.java)

    /** The PC that is on the cable now, or null. */
    val pc: String? get() = link?.takeIf { it.pc != null }?.pcName

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == UsbManager.ACTION_USB_ACCESSORY_DETACHED) {
                asked = false
                failures = 0
                link?.let { now -> background.execute { now.close() } }
                // The next one can be there before that is done.
                link = null
            } else {
                if (!intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                    app.work.say("NewExplorer may not use the USB cable. To be asked again, unplug it and plug it in.")
                }
                look()
            }
        }
    }

    /** The screen that can offer to let a PC open this phone. */
    var offer: ((Server) -> Unit)? = null
        set(value) {
            field = value
            offerNow()
        }
    private var offered: Server? = null

    /**
     * Takes the cable if a PC's NewExplorer is on it. Called when Android says so and whenever the app comes to the screen.
     * Without the screen it doesn't [ask].
     */
    fun look(ask: Boolean = true) {
        if (link != null || opening) return
        val manager = manager ?: return
        val pc = runCatching { manager.accessoryList }.getOrNull()?.firstOrNull { it.manufacturer == MAKER && it.model == MODEL } ?: return
        listen()
        if (manager.hasPermission(pc)) return open(manager, pc)
        if (asked || !ask) return
        asked = true
        val answer = Intent(ANSWER).setPackage(app.packageName)
        // Android writes its answer into it, so it can't be a fixed one.
        val kind = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        runCatching { manager.requestPermission(pc, PendingIntent.getBroadcast(app, 2, answer, kind)) }
    }

    private fun listen() {
        if (listening) return
        listening = true
        val what = IntentFilter(UsbManager.ACTION_USB_ACCESSORY_DETACHED).apply { addAction(ANSWER) }
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, what, Context.RECEIVER_NOT_EXPORTED) else app.registerReceiver(receiver, what)
    }

    private fun open(manager: UsbManager, pc: UsbAccessory) {
        opening = true
        background.execute {
            // Right after another app or an earlier start of this one let go of it, it can still be busy.
            var file = runCatching { manager.openAccessory(pc) }.getOrNull()
            for (again in 1..5) {
                if (file != null) break
                Thread.sleep(400)
                file = runCatching { manager.openAccessory(pc) }.getOrNull()
            }
            val got = file
            main {
                opening = false
                if (got == null) app.work.say("Android didn’t give NewExplorer the USB cable. Unplug it, plug it in again and open NewExplorer.")
                else begin(FileInputStream(got.fileDescriptor), FileOutputStream(got.fileDescriptor)) { got.close() }
            }
        }
    }

    internal fun begin(input: InputStream, output: OutputStream, close: () -> Unit) {
        link = CableLink(input, output, app.settings.phoneId, phoneName()) { now ->
            // At once, so the next connection already goes the right way.
            if (now.ended) runCatching(close)
            Cable.changed(now)
            main { changed(now) }
        }.also { it.start() }
        val begun = link
        later(12_000) {
            if (link === begun && begun?.pc == null) app.work.say("The PC doesn’t answer over the USB cable. Press Switch to USB in NewExplorer Companion, or unplug the cable and plug it in again.")
        }
    }

    private fun changed(now: CableLink) {
        if (now.ended && link === now) {
            link = null
            // Still plugged in, so it is worth another try or two.
            if (++failures <= 3) later(1500) { look() }
        }
        val pin = now.pc
        if (pin != null) {
            failures = 0
            val known = known(pin)
            app.work.say(when {
                known == null -> "The USB cable to “${now.pcName}” is ready. Pair with it in Connections."
                known.opens -> "Connected to “${known.name}” by USB cable."
                else -> "Connected to “${known.name}” by USB cable. It can’t open this phone, because that is off. Turn it on in Connections, under Open this phone on a PC."
            })
            // Someone who chose the cable on the PC most likely wants to see the phone there. Said once for each PC.
            if (known != null && !known.opens && app.access.possible(known) && app.settings.offerOnce(known.id)) {
                offered = known
                offerNow()
            }
        }
        app.access.moved()
        shares()
    }

    private fun known(pin: String) = app.servers.all.firstOrNull { it.kind == Server.Kind.COMPANION && Fingerprint.same(it.trust.orEmpty(), pin) }

    private fun offerNow() {
        val show = offer ?: return
        val server = offered ?: return
        offered = null
        show(server)
    }

    /** Tells the PC on the cable whether it may open this phone. Its window can't know otherwise why it sees no files. */
    fun shares() {
        val now = link ?: return
        val word = known(now.pc ?: return).let { if (it == null || !app.access.possible(it)) "unpaired" else app.access.standing(it) }
        background.execute { now.shares(word) }
    }

    private companion object {
        const val MAKER = "NewExplorer"
        const val MODEL = "Companion"
        const val ANSWER = "com.newexplorer.android.USB"
    }
}
