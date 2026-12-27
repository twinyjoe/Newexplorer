package com.newexplorer.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.newexplorer.core.Answer
import com.newexplorer.core.Backend
import com.newexplorer.core.Bytes
import com.newexplorer.core.Choice as Reply
import com.newexplorer.core.Clash
import com.newexplorer.core.LocalBackend
import com.newexplorer.core.Meter
import com.newexplorer.core.NoSpace
import com.newexplorer.core.Source
import com.newexplorer.core.Tools
import com.newexplorer.core.Transfer
import com.newexplorer.core.TransferStopped
import com.newexplorer.core.Trash
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture

/** A copy, move or deletion that is running. The person starts one at a time. */
class Operation(val title: String) {
    val meter = Meter()
    @Volatile var total: Long? = null
    @Volatile var detail = ""
    private val started = System.nanoTime()
    private var paused = 0L

    val fraction: Float? get() = total?.takeIf { it > 0 }?.let { (meter.bytes.toFloat() / it).coerceIn(0f, 1f) }

    fun line(): String {
        val stage = if (meter.isPaused) "Paused" else meter.stage
        val seconds = (System.nanoTime() - started) / 1e9
        val sum = Bytes.size(meter.bytes) + (total?.let { " of ${Bytes.size(it)}" } ?: "")
        val speed = if (seconds > 1 && meter.bytes > 0 && stage == null) " · ${Bytes.size((meter.bytes / seconds).toLong())}/s" else ""
        return (stage ?: sum) + speed
    }
}

/** Runs one long operation at a time, and holds its questions until a screen can show them. */
class Work(private val app: App) {
    /** The open question about a name that is already there. */
    class Question(val clash: Clash, val moving: Boolean, internal val answer: CompletableFuture<Answer> = CompletableFuture()) {
        fun reply(answer: Answer) = this.answer.complete(answer)
    }

    var running: Operation? = null
        private set
    var question: Question? = null
        private set
    var message: String? = null
        private set

    /** The screen in front. It is told on the main thread. */
    var watcher: (() -> Unit)? = null

    /** Told after an operation changed something, so lists can be read again. */
    var changed: (() -> Unit)? = null

    fun say(text: String) {
        message = text
        watcher?.invoke()
    }

    fun heard() {
        message = null
    }

    /** Starts [body] on its own thread. False when something else is still running. */
    fun start(title: String, body: (Operation) -> String?): Boolean {
        if (running != null) {
            say("Wait until “${running!!.title}” is done, or cancel it.")
            return false
        }
        val operation = Operation(title)
        running = operation
        message = null
        // From here on Android keeps the app alive while it isn't on the screen.
        runCatching { app.startForegroundService(Intent(app, WorkService::class.java)) }
        watcher?.invoke()
        Thread({
            val said = try {
                body(operation)
            } catch (_: CancellationException) {
                "Cancelled. Nothing was left half-done."
            } catch (_: TransferStopped) {
                "Stopped."
            } catch (e: NoSpace) {
                val held = runCatching { app.trash.size() }.getOrDefault(0)
                words(e) + if (held > 0) " The trash holds ${Bytes.size(held)}, which it gives back when you empty it." else ""
            } catch (e: Throwable) {
                words(e)
            }
            main {
                running = null
                question = null
                message = said
                WorkService.up?.finish()
                changed?.invoke()
                watcher?.invoke()
            }
        }, "operation").start()
        return true
    }

    fun cancel() {
        running?.meter?.cancel()
        question?.reply(Answer(Reply.STOP))
    }

    private fun ask(clash: Clash): Answer {
        val next = Question(clash, clash.moving)
        main {
            question = next
            watcher?.invoke()
        }
        val answer = next.answer.get()
        main {
            if (question === next) question = null
            watcher?.invoke()
        }
        return answer
    }

    fun copy(items: List<Source>, to: Backend, folder: String, move: Boolean, then: () -> Unit = {}): Boolean {
        val verb = if (move) "Moving" else "Copying"
        return start("$verb ${count(items.size, "item")}") { operation ->
            // The sum is only for the bar, so a copy never waits for a slow server to count.
            if (items.all { it.backend is LocalBackend || !it.entry.isFolder }) {
                operation.total = items.sumOf { Tools.measure(it.backend, listOf(it.entry), operation.meter).bytes }
            }
            val transfer = Transfer(app.journal, operation.meter, ::ask)
            transfer.onItem = { index, entry -> operation.detail = if (items.size > 1) "${index + 1} of ${items.size} · ${entry.name}" else entry.name }
            try {
                val outcome = transfer.run(items, to, folder, move)
                main(then)
                if (to is LocalBackend) app.places.changed(outcome.names.map { to.file("$folder/$it") })
                if (move) app.places.changed(items.mapNotNull { (it.backend as? LocalBackend)?.file(it.entry.path) })
                val done = "${if (move) "Moved" else "Copied"} ${count(outcome.done.size, "item")} to ${place(to, folder)}."
                if (outcome.skipped.isEmpty()) done else done + " Skipped ${outcome.skipped.size}."
            } catch (e: CancellationException) {
                throw e
            }
        }
    }

    fun delete(items: List<Source>): Boolean = start("Deleting ${count(items.size, "item")}") { operation ->
        items.forEachIndexed { index, item ->
            operation.detail = "${index + 1} of ${items.size} · ${item.entry.name}"
            item.backend.delete(item.entry.path, operation.meter)
        }
        app.places.changed(items.mapNotNull { (it.backend as? LocalBackend)?.file(it.entry.path) })
        "Deleted ${count(items.size, "item")}."
    }

    /** Goes through [items] and tells Android afterwards which files changed, also when it was stopped halfway. */
    private fun <T> each(items: List<T>, name: (T) -> String, operation: Operation, body: (T) -> File?) {
        val changed = ArrayList<File>()
        try {
            items.forEachIndexed { index, item ->
                operation.meter.check()
                operation.detail = if (items.size > 1) "${index + 1} of ${items.size} · ${name(item)}" else name(item)
                body(item)?.let(changed::add)
            }
        } finally {
            app.places.changed(changed)
        }
    }

    private fun <T> named(items: List<T>, name: (T) -> String) = if (items.size == 1) "“${name(items[0])}”" else count(items.size, "item")

    fun trash(files: List<File>): Boolean = start("Moving ${count(files.size, "item")} to the trash") { operation ->
        each(files, File::getName, operation) {
            app.trash.put(it)
            it
        }
        "Moved ${named(files, File::getName)} to the trash."
    }

    fun restore(items: List<Trash.Item>): Boolean = start("Putting back ${count(items.size, "item")}") { operation ->
        var beside = 0
        each(items, { it.entry.name }, operation) { item ->
            val path = app.trash.restore(item, app.journal, operation.meter)
            if (item.from != null && path != item.from) beside++
            item.drive.file(path)
        }
        val back = "Put back ${named(items) { it.entry.name }}" + if (items.size == 1) " in ${items[0].home}." else "."
        back + if (beside > 0) " ${if (items.size == 1) "It" else "$beside"} got a new name, because the old one is taken." else ""
    }

    fun erase(items: List<Trash.Item>): Boolean = start("Deleting ${count(items.size, "item")}") { operation ->
        each(items, { it.entry.name }, operation) {
            app.trash.destroy(it, operation.meter)
            null
        }
        "Deleted ${named(items) { it.entry.name }} for good."
    }

    private fun place(backend: Backend, folder: String) = if (folder == "/") backend.title else folder.substringAfterLast('/')
}

/** Shows the running operation as a notification, which also keeps it going while the app isn't on the screen. */
class WorkService : Service() {
    private var awake: PowerManager.WakeLock? = null
    private var latest = 0

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * Android ends the whole app when a service like this is stopped before it has shown its notification. A small copy is
     * done sooner than that, so the service stops only itself, and only when no newer start is on its way.
     */
    fun finish() {
        stopSelf(latest)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latest = startId
        up = this
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.channel_operations), NotificationManager.IMPORTANCE_LOW))
        val first = notification()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(1, first)
        if (awake == null) {
            awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NewExplorer:operation")
                .apply { acquire(6 * 60 * 60 * 1000L) }
            tick(manager)
        }
        return START_NOT_STICKY
    }

    private fun tick(manager: NotificationManager) {
        if (awake == null) return
        if (app.work.running == null) return finish()
        manager.notify(1, notification())
        later(1000) { tick(manager) }
    }

    private fun notification(): Notification {
        val operation = app.work.running
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val asking = app.work.question != null
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_copy)
            .setContentTitle(if (asking) "NewExplorer has a question" else operation?.title ?: "NewExplorer")
            .setContentText(if (asking) "A file with this name is already there." else operation?.line().orEmpty())
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .apply { operation?.fraction?.let { setProgress(1000, (it * 1000).toInt(), false) } ?: setProgress(0, 0, true) }
            .build()
    }

    override fun onDestroy() {
        up = null
        awake?.let { if (it.isHeld) it.release() }
        awake = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "operations"
        /** The service while it runs. */
        var up: WorkService? = null
            private set
    }
}
