package com.newexplorer.android

import android.app.AppOpsManager
import android.content.ClipboardManager
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowEnvironment
import java.io.File
import java.io.RandomAccessFile

/** The menu of the home page, the pages behind it, and the trash from its buttons to the disk. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = TestApp::class, qualifiers = "w411dp-h891dp-xxhdpi")
class MenuTest {
    private val root get() = Environment.getExternalStorageDirectory()
    private val now = System.currentTimeMillis()

    /** Android's index: every file that isn't hidden, the newest first. */
    private inner class Index : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, columns: Array<String>?, where: String?, values: Array<String>?, order: String?): Cursor =
            MatrixCursor(columns ?: emptyArray()).apply {
                root.walkTopDown().onEnter { !it.name.startsWith(".") }.filter { it.isFile }.sortedByDescending { it.lastModified() }.forEach { file ->
                    addRow(arrayOf<Any>(file.path.hashCode().toLong() and 0xFFFFFFF, file.path, file.length(), file.lastModified() / 1000))
                }
            }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, where: String?, values: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<String>?) = 0
    }

    private fun file(path: String, size: Long, days: Int = 0) = File(root, path).apply {
        parentFile!!.mkdirs()
        // A large one with nothing in it takes no room on the disk of the test.
        RandomAccessFile(this, "rw").use { it.setLength(size) }
        setLastModified(now - days * 24 * 60 * 60 * 1000L)
    }

    private fun access(mode: Int) = shadowOf(app.getSystemService(AppOpsManager::class.java))
        .setMode("android:manage_external_storage", android.os.Process.myUid(), app.packageName, mode)

    @Before fun phone() {
        ShadowEnvironment.addExternalDir("shared")
        access(AppOpsManager.MODE_ALLOWED)
        app.settings.tabs = true
        file("Movies/holiday.mp4", 150_000_000)
        file("Movies/short.mp4", 90_000_000)
        file("Download/invoice.pdf", 3000, days = 200)
        file("Download/new.pdf", 4000, days = 5)
        file("Download/player.apk", 2_000_000, days = 120)
        file("Documents/plan.txt", 500, days = 300)
        ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, Index())
    }

    private fun main() = Screen(MainActivity::class.java).also { it.waitFor("Recents") }
    private fun Screen<MainActivity>.menu() {
        tap("Menu")
        until("the menu") { shows("PCs and servers") && !shows("Recents") }
    }
    @Suppress("DEPRECATION")
    private fun Screen<MainActivity>.back() = activity.onBackPressed()
    private fun Screen<MainActivity>.done() = until("the work") { app.work.running == null }

    @Test fun theIconOpensAMenuAndNotThePlaces() {
        val screen = main()
        screen.menu()
        for (words in listOf("Storage", "Clean up", "Trash", "PCs and servers", "Background", "Settings", "Help", "Version")) assertTrue(words, screen.shows(words))
        screen.waitFor("Empty")
        // Two are large, one of them old, and the installer is old too: each counts once.
        screen.waitFor("to look through")
        screen.picture("60-menu")
        screen.back()
        screen.waitFor("Recents")
        assertFalse(screen.activity.isFinishing)
        // Nothing got lost with it: every place is on the page or in the menu.
        for (words in listOf("Internal storage", "Photos", "App files", "Add a PC or server", "Downloads")) assertTrue(words, screen.shows(words))
    }

    @Test fun aFolderStillHasItsPlaces() {
        val screen = main()
        screen.tap("Browse the phone")
        screen.waitFor("Documents")
        screen.tap("Places for pane A")
        for (words in listOf("Open in pane A", "Internal storage", "Trash")) screen.waitFor(words)
    }

    @Test fun eachLineOpensWhatItSays() {
        val screen = main()
        for ((line, seen) in listOf("Settings" to "Plain look without glass", "PCs and servers" to "Scan the code of your PC", "Help" to "Connect a PC", "Background" to "Choose a photo")) {
            screen.menu()
            screen.tap(line)
            screen.waitFor(seen)
            (org.robolectric.shadows.ShadowDialog.getLatestDialog()).dismiss()
            screen.waitFor("Recents")
        }
    }

    @Test fun storageSaysWhatFillsThePhone() {
        val screen = main()
        screen.menu()
        screen.tap("Storage")
        screen.waitFor("What fills it")
        screen.waitFor("240 MB")
        screen.picture("61-storage")
        assertFalse(screen.shows("This folder is empty."))
        screen.tap("Videos")
        screen.waitFor("holiday.mp4")
        screen.back()
        screen.waitFor("What fills it")
        screen.back()
        screen.waitFor("Recents")
    }

    @Test fun cleansUpWithTheTrashInBetween() {
        val screen = main()
        screen.menu()
        screen.tap("Clean up")
        screen.waitFor("1 file, 150 MB")
        screen.waitFor("2 files, 2 MB")
        screen.picture("62-clean-up")
        screen.tap("Large files")
        screen.waitFor("holiday.mp4")
        assertFalse(screen.shows("short.mp4"))
        assertFalse(screen.shows("invoice.pdf"))
        screen.tap("holiday.mp4", long = true)
        screen.tap("Delete")
        screen.waitFor("Move “holiday.mp4” to the trash?")
        assertTrue(File(root, "Movies/holiday.mp4").exists())
        screen.tap("Move to trash")
        screen.done()
        assertFalse(File(root, "Movies/holiday.mp4").exists())
        assertEquals(150_000_000L, app.trash.size())
        screen.waitFor("Nothing to clean up here.")
        screen.back()
        screen.waitFor("None.")
        screen.waitFor("1 item, 150 MB")
    }

    @Test fun oldDownloadsAreOnlyThoseInDownloads() {
        assertEquals(listOf("invoice.pdf", "player.apk"), app.tidy.list(Heap.OLD.path).map { it.name })
        assertEquals(listOf("player.apk"), app.tidy.list(Heap.INSTALLERS.path).map { it.name })
        val now = app.library.summary()
        assertEquals(152_003_000L, now.tidy)
        assertEquals(Heaped(2, 2_003_000), now.heaps[Heap.OLD])
    }

    @Test fun putsBackWhatWasDeleted() {
        val screen = main()
        screen.tap("Documents")
        screen.tap("plan.txt", long = true)
        assertFalse(screen.shows("Delete"))
        screen.tap("Show in its folder")
        screen.until("the folder") { app.panes[0].location.path == "/Documents" && app.panes[0].rows.isNotEmpty() }
        screen.tap("plan.txt", long = true)
        screen.tap("Delete")
        screen.tap("Move to trash")
        screen.done()
        screen.waitFor("Moved “plan.txt” to the trash.")
        assertFalse(File(root, "Documents/plan.txt").exists())
        screen.tap("Back")
        while (!app.panes[0].location.isHome) screen.tap("Back")
        screen.menu()
        screen.waitFor("1 item, 500")
        screen.tap("Trash")
        screen.waitFor("plan.txt")
        screen.picture("63-trash")
        for (words in listOf("Put back", "Empty trash")) assertTrue(words, screen.shows(words))
        for (words in listOf("Paste here", "Cut")) assertFalse(words, screen.shows(words))
        screen.tap("plan.txt", long = true)
        screen.waitFor("Internal storage/Documents")
        screen.tap("Put back")
        screen.done()
        screen.waitFor("Put back “plan.txt” in Internal storage/Documents.")
        assertEquals(500L, File(root, "Documents/plan.txt").length())
        screen.waitFor("The trash is empty.")
    }

    @Test fun emptiesTheTrashOnlyAfterAYes() {
        for (name in listOf("Download/new.pdf", "Movies/short.mp4")) app.trash.put(File(root, name))
        val screen = main()
        screen.menu()
        screen.tap("Trash")
        screen.waitFor("new.pdf")
        screen.tap("Empty trash")
        screen.waitFor("all 2 items for good and frees 90 MB")
        screen.tap("Cancel")
        assertEquals(2, app.trash.items().size)
        screen.tap("Empty trash")
        screen.tap("Empty trash")
        screen.done()
        assertEquals(0, app.trash.items().size)
        assertTrue(File(root, "Download/invoice.pdf").exists())
    }

    @Test fun findsDuplicatesOnTheWholePhoneAndKeepsOne() {
        File(root, "Documents/plan.txt").writeText("the same words")
        File(root, "Documents/plan.txt").setLastModified(now - 1_000_000_000)
        for (path in listOf("Download/plan copy.txt", ".thumbs/plan.txt", "Android/data/app/plan.txt")) File(root, path).apply {
            parentFile!!.mkdirs()
            writeText("the same words")
        }
        val screen = main()
        screen.menu()
        screen.tap("Clean up")
        screen.tap("Duplicates")
        screen.waitFor("/Download/plan copy.txt")
        // Where apps keep their own things nothing is suggested.
        assertFalse(screen.shows("/.thumbs/plan.txt"))
        assertFalse(screen.shows("/Android/data"))
        screen.tap("Keep the oldest")
        screen.tap("Delete 1 (14 B)")
        screen.waitFor("Move 1 duplicate to the trash?")
        screen.tap("Move to trash")
        screen.done()
        assertTrue(File(root, "Documents/plan.txt").exists())
        assertFalse(File(root, "Download/plan copy.txt").exists())
        assertEquals("/Download/plan copy.txt", app.trash.items().single().from)
    }

    @Test fun withoutAccessItOffersOnlyWhatWorks() {
        access(AppOpsManager.MODE_ERRORED)
        File(app.places.appFiles.root, "own.txt").writeText("mine")
        val screen = Screen(MainActivity::class.java)
        screen.waitFor("Allow access to your files")
        screen.tap("Menu")
        screen.waitFor("PCs and servers")
        for (words in listOf("Storage", "Clean up")) assertFalse(words, words in screen.texts())
        app.trash.put(File(app.places.appFiles.root, "own.txt"))
        screen.tap("Trash")
        screen.waitFor("own.txt")
        screen.back()
        screen.menu()
        screen.tap("Allow access to your files")
        screen.until("Android's page") { shadowOf(screen.activity).nextStartedActivity?.action == "android.settings.MANAGE_APP_ALL_FILES_ACCESS_PERMISSION" }
    }

    @Test fun copiesDetailsWithoutAnyNameOfAFile() {
        val screen = main()
        screen.menu()
        screen.tap("Help")
        screen.tap("Copy details for a report")
        screen.waitFor("Copied")
        val text = app.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()
        assertTrue(text, "NewExplorer ${version(app)}" in text && "Android 14" in text && "tabs" in text)
        assertFalse(text, "holiday" in text || root.path in text)
    }

    // MARK: The finger

    private class Finger(private val view: View) {
        private val start = SystemClock.uptimeMillis()
        private var x = 0f
        private var y = 0f
        private var time = start
        fun at(action: Int, toX: Float, toY: Float) {
            x = toX
            y = toY
            time += 16
            MotionEvent.obtain(start, time, action, x, y, 0).let {
                view.dispatchTouchEvent(it)
                it.recycle()
            }
        }

        fun go(toX: Float, toY: Float, steps: Int = 8) {
            val fromX = x
            val fromY = y
            for (i in 1..steps) at(MotionEvent.ACTION_MOVE, fromX + (toX - fromX) * i / steps, fromY + (toY - fromY) * i / steps)
        }
    }

    private fun Screen<MainActivity>.swipe(fromX: Float, fromY: Float, toX: Float, toY: Float) = Finger(activity.window.decorView).run {
        at(MotionEvent.ACTION_DOWN, fromX, fromY)
        go(toX, toY)
        at(MotionEvent.ACTION_UP, toX, toY)
    }

    @Test fun aFingerPullsItOutAndPushesItAway() {
        val screen = main()
        val menu = screen.activity.menu
        // Up and down is for the page.
        screen.swipe(500f, 2000f, 520f, 1200f)
        assertFalse(menu.isOpen)
        screen.swipe(300f, 2000f, 1000f, 2010f)
        assertTrue(menu.isOpen)
        screen.until("the menu") { screen.shows("PCs and servers") && !screen.shows("Recents") }
        screen.swipe(900f, 1500f, 200f, 1490f)
        assertFalse(menu.isOpen)
        screen.waitFor("Recents")
    }

    @Test fun aTapBesideItClosesIt() {
        val screen = main()
        screen.menu()
        screen.until("its place") { screen.shows("PCs and servers") }
        val foot = screen.activity.window.decorView.let { it.width - 20f to it.height / 2f }
        screen.swipe(foot.first, foot.second, foot.first, foot.second)
        assertFalse(screen.activity.menu.isOpen)
        screen.waitFor("Recents")
    }

    @Test fun aServersFilesNeverGoToTheTrash() {
        val screen = main()
        val far = object : com.newexplorer.core.Backend by app.places.appFiles {
            override val identity = "server"
            override val title = "NAS"
            override fun shown(path: String) = app.places.appFiles.shown(path)
        }
        File(app.places.appFiles.root, "far.txt").writeText("x")
        app.panes[0].open(Location(far))
        screen.tap("far.txt", long = true)
        screen.tap("Delete")
        screen.waitFor("Only files on this phone go to the trash.")
        assertFalse(screen.shows("Move to trash"))
        screen.tap("Delete")
        screen.done()
        assertFalse(File(app.places.appFiles.root, "far.txt").exists())
        assertEquals(0, app.trash.items().size)
    }

    @Test @Config(qualifiers = "w411dp-h891dp-night-xxhdpi") fun hasADarkLook() {
        val screen = main()
        screen.menu()
        screen.picture("64-menu-dark")
    }
}
