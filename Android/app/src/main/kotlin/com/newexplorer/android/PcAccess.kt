package com.newexplorer.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.newexplorer.core.Cable
import com.newexplorer.core.PhoneLink
import com.newexplorer.core.PhoneServer
import com.newexplorer.core.SharedPlace
import java.io.File

/**
 * Lets the PCs that the person chose open this phone in NewExplorer Companion. Off for each PC until it is turned on.
 * Everything here runs on the main thread. The requests themselves are answered on the threads of [PhoneLink].
 */
class PcAccess(private val app: App) {
    private class Running(val server: Server, val link: PhoneLink)

    private val running = HashMap<String, Running>()
    /** What to say instead of the link's own state, by the server's id. */
    private val held = HashMap<String, String>()
    private var network: ConnectivityManager.NetworkCallback? = null
    private val awake by lazy {
        app.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NewExplorer:pc")
    }

    /** The screen that shows a state, told on the main thread. */
    var watcher: (() -> Unit)? = null

    val on: List<Server> get() = app.servers.all.filter { it.opens && it.pairing != null }

    fun possible(server: Server) = server.kind == Server.Kind.COMPANION && server.pairing != null && server.trust != null

    /** How it stands, for the person. */
    fun line(server: Server): String {
        val now = app.servers.all.firstOrNull { it.id == server.id }
        if (now?.opens != true) return "Off. The PC can’t open this phone."
        held[server.id]?.let { return it }
        return when (val state = running[server.id]?.link?.state) {
            PhoneLink.State.Ready -> "On. “${now.name}” can open this phone now, over ${if (Cable.reaches(now.trust)) "the USB cable" else "Wi-Fi"}."
            is PhoneLink.State.Waiting -> state.why
            else -> "Connecting to “${now.name}”…"
        }
    }

    /** The name of a PC that can open this phone at this moment. */
    val reached: String? get() = running.values.firstOrNull { it.link.state == PhoneLink.State.Ready }?.server?.name

    /** For the PC on the cable. */
    fun standing(server: Server) = when {
        app.servers.all.none { it.id == server.id && it.opens } -> "off"
        server.id in held -> "refused"
        else -> "on"
    }

    fun turn(server: Server, on: Boolean) {
        val now = app.servers.all.firstOrNull { it.id == server.id } ?: return
        app.servers.save(now.copy(opens = on))
        held -= server.id
        refresh()
    }

    /** What is shared changed. A copy that runs now began under the old choice, so it ends. */
    fun shareAgain() {
        running.values.toList().also { running.clear() }.forEach { background.execute { it.link.close() } }
        refresh()
    }

    /** Brings the links in line with the saved servers. [retry] also calls the PCs that couldn't be reached. */
    fun refresh(retry: Boolean = false) {
        val wanted = on.associateBy { it.id }
        for ((id, now) in running.toMap()) if (wanted[id] != now.server) {
            running -= id
            background.execute { now.link.close() }
        }
        if (retry) held.clear()
        for (server in wanted.values) {
            val now = running[server.id]
            if (now == null) { if (server.id !in held) start(server) } else if (retry) now.link.retry()
        }
        service(wanted.isNotEmpty())
        app.cable.shares()
        watcher?.invoke()
    }

    /** The USB cable came or went. */
    fun moved() {
        running.values.toList().forEach { now -> background.execute { now.link.move() } }
        // A PC that couldn't be reached over Wi-Fi may be on the cable.
        if (held.isNotEmpty()) refresh(retry = true) else watcher?.invoke()
        notice()
    }

    private fun start(server: Server) {
        val pairing = server.pairing ?: return
        val phone = PhoneServer(
            pairing.key, app.settings.phoneId, version(app), app.journal,
            photos = { if (app.settings.sharesPhotos && app.places.allowed) app.places.photos.shared else null },
            changed = ::changed, places = ::places,
        )
        lateinit var link: PhoneLink
        link = PhoneLink(
            server.address, server.trust ?: return, server.secret, if (server.hasGrant) null else pairing.key,
            app.settings.phoneId, phoneName(), version(app), phone, working = ::stayAwake,
        ) { state ->
            main {
                if (running[server.id]?.link !== link) return@main
                if (state == PhoneLink.State.Refused) turnedAway(server)
                watcher?.invoke()
                notice()
            }
        }
        running[server.id] = Running(server, link)
        link.start()
    }

    /** What the PC may open: what the person chose, and only what Android lets this app into. */
    private fun places(): List<SharedPlace> = buildList {
        if (!app.settings.sharesFiles) return@buildList
        val places = app.places
        if (places.allowed) {
            // Companion sends files here when no folder of the phone is open.
            val downloads = if (File(places.phone.root, "Download").isDirectory) "/Download" else "/"
            add(SharedPlace("internal", places.phone, start = true))
            add(SharedPlace("app_files", places.phone, "Downloads", downloads))
            places.drives().forEach { add(SharedPlace("card-${it.root.name}", it)) }
            add(SharedPlace("own", places.appFiles))
        } else {
            add(SharedPlace("app_files", places.appFiles, start = true))
        }
    }

    private fun changed(files: List<File>) {
        app.places.changed(files)
        main { if (app.work.running == null) app.work.changed?.invoke() }
    }

    /**
     * The PC turned this phone away: Disconnect or Revoke was pressed there, or its password is another one now. This phone
     * can't tell which, so it says both, and asks again now and then in case someone presses Connect.
     */
    private fun turnedAway(server: Server) {
        running -= server.id
        held[server.id] = "“${server.name}” doesn’t let this phone in. If it was disconnected there, press Connect for it in NewExplorer Companion. Otherwise pair again."
        app.cable.shares()
        later(60_000) { if (held.remove(server.id) != null) refresh() }
    }

    /** Only while the PC is reading or writing. Waiting for it costs no wake lock. */
    @Synchronized private fun stayAwake(on: Boolean) {
        if (on) awake.acquire(6 * 60 * 60 * 1000L) else if (awake.isHeld) awake.release()
    }

    private fun service(needed: Boolean) {
        val manager = app.getSystemService(ConnectivityManager::class.java)
        if (needed) {
            // Android allows this only while the app is on the screen, and that is where it is turned on.
            runCatching { app.startForegroundService(Intent(app, PcService::class.java)) }
            if (network == null) network = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = main { running.values.forEach { it.link.retry() } }
            }.also { runCatching { manager.registerDefaultNetworkCallback(it) } }
        } else {
            PcService.up?.finish()
            network?.let { runCatching { manager.unregisterNetworkCallback(it) } }
            network = null
        }
    }

    private fun notice() {
        if (on.isNotEmpty()) app.getSystemService(NotificationManager::class.java).notify(PcService.NUMBER, PcService.notification(app))
    }
}

fun phoneName() = "${Build.MANUFACTURER} ${Build.MODEL}".trim()

/** The notification that keeps the phone reachable for the PC while the app isn't on the screen, and turns it off. */
class PcService : Service() {
    private var latest = 0

    override fun onBind(intent: Intent?): IBinder? = null

    /** As in [WorkService.finish]. */
    fun finish() {
        stopSelf(latest)
    }

    override fun onDestroy() {
        up = null
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latest = startId
        up = this
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.channel_pc), NotificationManager.IMPORTANCE_LOW))
        val shown = notification(app)
        val may = runCatching {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NUMBER, shown, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(NUMBER, shown)
        }.isSuccess
        // Android ended the app to save power and starts the service again. The PC finds the phone again without a tap.
        if (intent == null) {
            if (!may) return START_NOT_STICKY.also { finish() }
            app.cable.look(ask = false)
            app.access.refresh()
        }
        if (intent?.action == OFF) app.access.on.forEach { app.access.turn(it, false) }
        if (app.access.on.isEmpty()) finish()
        return if (app.access.on.isEmpty()) START_NOT_STICKY else START_STICKY
    }

    companion object {
        const val NUMBER = 2
        const val OFF = "off"
        private const val CHANNEL = "pc"
        /** The service while it runs. */
        var up: PcService? = null
            private set

        fun notification(app: App): Notification {
            val servers = app.access.on
            val open = PendingIntent.getActivity(app, 0, Intent(app, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val off = PendingIntent.getService(app, 1, Intent(app, PcService::class.java).setAction(OFF), PendingIntent.FLAG_IMMUTABLE)
            return Notification.Builder(app, CHANNEL)
                .setSmallIcon(R.drawable.ic_pc)
                .setContentTitle("This phone can be opened on a PC")
                .setContentText(servers.firstOrNull()?.let(app.access::line).orEmpty())
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?, "Turn off", off).build())
                .build()
        }
    }
}
