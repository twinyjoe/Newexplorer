package com.newexplorer.android

import android.app.AppOpsManager
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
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

/** The page that a single pane shows while nothing is open in it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = TestApp::class, qualifiers = "w411dp-h891dp-xxhdpi")
class HomeTest {
    private val root get() = Environment.getExternalStorageDirectory()
    private val files = ArrayList<File>()

    /** Android's index, as far as the app asks for it. */
    private inner class Index : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, columns: Array<String>?, where: String?, values: Array<String>?, order: String?): Cursor =
            MatrixCursor(columns ?: emptyArray()).apply {
                files.forEachIndexed { i, file -> addRow(arrayOf<Any>(i.toLong(), file.path, file.length(), 1_798_300_000L - i)) }
            }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, where: String?, values: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<String>?) = 0
    }

    private fun file(path: String, size: Int) = File(root, path).apply {
        parentFile!!.mkdirs()
        writeBytes(ByteArray(size))
        files += this
    }

    private fun access(mode: Int) = shadowOf(app.getSystemService(AppOpsManager::class.java))
        .setMode("android:manage_external_storage", android.os.Process.myUid(), app.packageName, mode)

    @Before fun phone() {
        ShadowEnvironment.addExternalDir("shared")
        access(AppOpsManager.MODE_ALLOWED)
        app.settings.tabs = true
        file("Download/lease.pdf", 3000)
        file("Download/song.mp3", 2000)
        file("Documents/plan.txt", 500)
        file("Documents/.secret/hidden.txt", 9000)
        file("Backup/old.zip", 700)
        ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, Index())
    }

    private fun home() = Screen(MainActivity::class.java)

    @Test fun saysWhatIsOnThePhone() {
        val now = app.library.summary()
        assertEquals(5000L, now.downloads)
        assertEquals(3500L, now.sizes[Library.Group.DOCUMENTS])
        assertEquals(2000L, now.sizes[Library.Group.AUDIO])
        assertEquals(700L, now.sizes[Library.Group.ARCHIVES])
        assertEquals(0L, now.sizes[Library.Group.VIDEOS])
        // The hidden one counts nowhere.
        assertEquals(listOf("lease.pdf", "song.mp3", "plan.txt", "old.zip"), now.recent.map { it.entry.name })
        assertEquals("/Download/lease.pdf", now.recent[0].entry.path)
    }

    @Test fun showsItsPartsAndOpensThem() {
        val screen = home()
        for (words in listOf("Search your files", "Recents", "Categories", "Places", "Internal storage", "Add a PC or server")) screen.waitFor(words)
        screen.waitFor("lease.pdf")
        screen.waitFor("3.5 KB")
        screen.picture("50-home")
        screen.tap("Documents")
        screen.waitFor("plan.txt")
        assertFalse(screen.shows("song.mp3"))
        assertEquals("Documents", app.panes[0].location.title())
        screen.tap("Back")
        screen.waitFor("Recents")
        assertTrue(app.panes[0].location.isHome)
        screen.waitFor("Tab A, Home")
        screen.tap("Browse the phone")
        screen.waitFor("Backup")
        screen.waitFor("Tab A, Internal storage")
    }

    @Test fun findsAFileInAnyFolder() {
        val screen = home()
        screen.tap("Search your files")
        screen.waitFor("old.zip")
        screen.type("Search this location", "PLAN")
        screen.until("the search") { screen.shows("plan.txt") && !screen.shows("old.zip") }
        // Where it is, because names repeat.
        screen.waitFor("Documents")
        screen.tap("Back")
        screen.waitFor("old.zip")
    }

    @Test fun aRecentFileHasTheWholeMenu() {
        val screen = home()
        screen.waitFor("lease.pdf")
        screen.tap("More for plan.txt")
        for (words in listOf("Copy", "Rename", "Share", "Show in its folder", "Delete")) screen.waitFor(words)
        assertFalse(screen.shows("Select"))
        screen.tap("Show in its folder")
        screen.until("the folder") { app.panes[0].location.path == "/Documents" }
    }

    @Test fun bothTabsHaveAPageOfTheirOwn() {
        val screen = home()
        screen.waitFor("Recents")
        screen.tap("Audio")
        screen.waitFor("song.mp3")
        screen.tap("Tab B, Home")
        screen.waitFor("Recents")
        screen.tap("Tab A, Audio")
        screen.waitFor("song.mp3")
        screen.tap("Back")
        screen.waitFor("Recents")
    }

    @Test fun twoPanesKeepTheirLists() {
        val screen = home()
        screen.waitFor("Recents")
        screen.tap("Show two panes")
        screen.until("the lists") { !screen.shows("Recents") }
        screen.waitFor("Internal storage")
        screen.waitFor("Downloads")
        screen.tap("Show tabs")
        screen.waitFor("Recents")
    }

    @Test fun withoutAccessItAsksAndStillWorks() {
        access(AppOpsManager.MODE_ERRORED)
        val screen = home()
        screen.waitFor("Allow access to your files")
        assertFalse(screen.shows("Categories"))
        screen.tap("Allow access to your files")
        assertEquals("android.settings.MANAGE_APP_ALL_FILES_ACCESS_PERMISSION", shadowOf(screen.activity).nextStartedActivity.action)
        screen.tap("App files")
        screen.waitFor("This folder is empty.")
    }

    @Test fun aSavedPcIsOneTapAway() {
        app.servers.save(Server(Server.Kind.SMB, "Office", "10.0.0.5", share = "Work", user = "sam", secret = "long secret"))
        val screen = home()
        screen.waitFor("Office/Work")
        screen.tap("Office/Work", long = true)
        screen.tap("Forget")
        screen.tap("Forget")
        screen.until("the card to go") { !screen.shows("Office/Work") }
    }

    @Test fun anEmptyPhoneHasNoRecents() {
        files.clear()
        val screen = home()
        screen.waitFor("Nothing yet")
        screen.until("no recents") { !screen.shows("Recents") }
        screen.waitFor("Categories")
    }

    @Test @Config(qualifiers = "w411dp-h891dp-night-xxhdpi") fun hasADarkLook() {
        val screen = home()
        screen.waitFor("lease.pdf")
        screen.picture("51-home-dark")
    }
}
