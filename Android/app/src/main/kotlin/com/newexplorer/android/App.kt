package com.newexplorer.android

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.newexplorer.core.Entry
import com.newexplorer.core.ExplorerError
import com.newexplorer.core.Journal
import com.newexplorer.core.LocalBackend
import com.newexplorer.core.Meter
import com.newexplorer.core.SftpBackend
import com.newexplorer.core.Source
import com.newexplorer.core.Trash
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** What was copied or cut and waits for Paste. */
class Shelf(val items: List<Source>, val move: Boolean)

/** The files that the viewer goes through, and the one it shows. */
class Viewing(val items: List<Source>, val index: Int)

open class App : Application() {
    /** What the saved passwords are locked with. A test has no Android Keystore and brings its own. */
    internal open val lock: Servers.Lock get() = Servers.KeystoreLock

    lateinit var journal: Journal
        private set
    lateinit var settings: Settings
        private set
    lateinit var servers: Servers
        private set
    lateinit var places: Places
        private set
    val work = Work(this)
    val access by lazy { PcAccess(this) }
    val cable by lazy { UsbCable(this) }
    val thumbnails by lazy { Thumbnails(this) }
    val library by lazy { Library(this, places) }
    val trash by lazy { Trash { places.volumes() } }
    val bin by lazy { Bin(this) }
    val tidy by lazy { Tidy(this) }
    val storage by lazy { StoragePlace(this) }

    /** What the home page and the menu said last, so they say it at once the next time. */
    @Volatile var summary: Library.Summary? = null
    @Volatile var trashed: Trashed? = null

    /** Looks at the whole phone again. Never on the main thread. */
    fun count() {
        summary = library.summary()
        trashed = bin.weigh()
    }

    /** Both panes live here, so turning the phone or a new look keeps their folders. */
    val panes = listOf(Pane("A"), Pane("B"))
    var active = 0
    var shelf: Shelf? = null
    var viewing: Viewing? = null

    override fun onCreate() {
        super.onCreate()
        SftpBackend.prepare()
        settings = Settings(this)
        settings.applyLook(this)
        journal = Journal(File(filesDir, "operations.journal"))
        servers = Servers(this, lock)
        places = Places(this)
        // Read ahead, so the first screen doesn't wait for it.
        if (settings.background == Background.PHOTO) background.execute { OwnPhoto.get(this) }
        // Copies that a crash or an empty battery ended are finished or undone before anything new starts.
        background.execute {
            File(cacheDir, OPENED).deleteRecursively()
            val kept = runCatching { journal.recover(LocalBackend(File("/"), "")) }.getOrDefault(emptyList())
            if (kept.isNotEmpty()) main { work.say("An earlier copy was interrupted. The old version was kept as “${kept.first()}”.") }
        }
    }

    /** Files from servers and archives that were opened. Emptied at every start. */
    fun openedFolder() = File(cacheDir, "$OPENED/${Journal.newId()}").apply { mkdirs() }

    private companion object {
        const val OPENED = "opened"
    }
}

val Context.app get() = applicationContext as App

private val hand = Handler(Looper.getMainLooper())

/** Lists, connections and searches. Long copies have a thread of their own in [Work]. */
val background: ExecutorService = Executors.newCachedThreadPool()

fun main(body: () -> Unit) {
    hand.post(body)
}

fun later(delay: Long, body: () -> Unit) {
    hand.postDelayed(body, delay)
}

/** A task off the main thread. Its answer is dropped once it was cancelled. */
class Job(val meter: Meter = Meter()) {
    @Volatile var over = false
        private set

    fun cancel() {
        over = true
        meter.cancel()
    }

    companion object {
        fun <T> start(body: (Meter) -> T, failed: (Throwable) -> Unit = {}, done: (T) -> Unit): Job {
            val job = Job()
            background.execute {
                val result = runCatching { body(job.meter) }
                main {
                    if (!job.over) {
                        job.over = true
                        result.fold(done) { if (it !is CancellationException) failed(it) }
                    }
                }
            }
            return job
        }
    }
}

/** What to tell the person. Only words written for them are passed on as they are. */
fun words(problem: Throwable): String = when (problem) {
    is ExplorerError -> problem.message.orEmpty()
    is OutOfMemoryError -> "This file is too large for the memory of this phone."
    is SecurityException -> "Android doesn’t allow this here."
    else -> "Something went wrong (${problem.javaClass.simpleName})."
}

class Settings(context: Context) {
    private val store = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    enum class Look(val title: String) { SYSTEM("Same as the phone"), LIGHT("Light"), DARK("Dark") }

    var look: Look
        get() = Look.values().getOrElse(store.getInt("look", 0)) { Look.SYSTEM }
        set(value) = store.edit().putInt("look", value.ordinal).apply()

    /** What lies behind the glass. One that this version doesn't know counts as the default. */
    var background: Background
        get() = store.getString("background", null).let { name -> Background.values().firstOrNull { it.name == name } } ?: Background.HILLS
        set(value) = store.edit().putString("background", value.name).apply()
    var hidden: Boolean
        get() = store.getBoolean("hidden", false)
        set(value) = store.edit().putBoolean("hidden", value).apply()
    var tabs: Boolean
        get() = store.getBoolean("tabs", false)
        set(value) = store.edit().putBoolean("tabs", value).apply()

    /** No glass, for people who read better on a plain ground. The iPhone app has the setting of the whole phone for it. */
    var solid: Boolean
        get() = store.getBoolean("solid", false)
        set(value) = store.edit().putBoolean("solid", value).remove("slowGlass").apply()

    /** The app found out that this phone is too slow for live glass. See [Pace]. */
    var slowGlass: Boolean
        get() = store.getBoolean("slowGlass", false)
        set(value) = store.edit().putBoolean("slowGlass", value).apply()

    /** What a PC gets that may open this phone. */
    var sharesPhotos: Boolean
        get() = store.getBoolean("sharesPhotos", true)
        set(value) = store.edit().putBoolean("sharesPhotos", value).apply()
    var sharesFiles: Boolean
        get() = store.getBoolean("sharesFiles", true)
        set(value) = store.edit().putBoolean("sharesFiles", value).apply()

    /** True the first time for this PC: whether it may open the phone is asked once over the cable, and then left alone. */
    fun offerOnce(pc: String): Boolean {
        val before = store.getStringSet("offered", null).orEmpty()
        if (pc in before) return false
        store.edit().putStringSet("offered", before + pc).apply()
        return true
    }

    /** This phone as a PC knows it. Made once and kept. */
    val phoneId: String
        get() = store.getString("phone", null) ?: (Journal.newId() + Journal.newId()).also { store.edit().putString("phone", it).apply() }

    fun applyLook(context: Context) {
        if (Build.VERSION.SDK_INT >= 31) {
            val manager = context.getSystemService(android.app.UiModeManager::class.java)
            manager.setApplicationNightMode(
                when (look) {
                    Look.SYSTEM -> android.app.UiModeManager.MODE_NIGHT_AUTO
                    Look.LIGHT -> android.app.UiModeManager.MODE_NIGHT_NO
                    Look.DARK -> android.app.UiModeManager.MODE_NIGHT_YES
                },
            )
        }
    }

    /** Android 8 to 11 have no setting for one app, so each screen starts with its own. */
    fun looked(base: Context): Context {
        if (Build.VERSION.SDK_INT >= 31 || look == Look.SYSTEM) return base
        val config = android.content.res.Configuration(base.resources.configuration)
        val night = if (look == Look.DARK) android.content.res.Configuration.UI_MODE_NIGHT_YES else android.content.res.Configuration.UI_MODE_NIGHT_NO
        config.uiMode = config.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv() or night
        return base.createConfigurationContext(config)
    }

    companion object {
        /** Before the app object is ready, a screen reads the look from the same file. */
        fun looked(base: Context) = Settings(base).looked(base)
    }
}

fun kindIcon(entry: Entry): Int = if (entry.isFolder) R.drawable.ic_folder else when (Kind.of(entry.name)) {
    Kind.IMAGE -> R.drawable.ic_image
    Kind.VIDEO -> R.drawable.ic_video
    Kind.SOUND -> R.drawable.ic_music
    Kind.PDF -> R.drawable.ic_pdf
    Kind.ARCHIVE -> R.drawable.ic_archive
    Kind.MODEL -> R.drawable.ic_cube
    Kind.TOOLPATH -> R.drawable.ic_toolpath
    Kind.DRAWING -> R.drawable.ic_drawing
    Kind.MARKDOWN, Kind.TEXT -> R.drawable.ic_text
    Kind.OTHER -> R.drawable.ic_file
}
