package com.newexplorer.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Goes through the app by its words, and checks what happened on the disk. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi", application = TestApp::class)
class ScreensTest {
    private val folder get() = app.places.appFiles.root

    private fun photo(name: String) {
        val bitmap = Bitmap.createBitmap(1200, 800, Bitmap.Config.ARGB_8888)
        val paint = Paint().apply { shader = LinearGradient(0f, 0f, 0f, 800f, 0xFF2B6CB0.toInt(), 0xFFF6AD55.toInt(), Shader.TileMode.CLAMP) }
        Canvas(bitmap).apply {
            drawRect(0f, 0f, 1200f, 800f, paint)
            drawCircle(850f, 420f, 90f, Paint().apply { color = 0xFFFFF3C4.toInt() })
        }
        File(folder, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
    }

    @Before fun files() {
        // Android asks where the shared storage is before it says whether the app may use it.
        org.robolectric.shadows.ShadowEnvironment.addExternalDir("shared")
        File(folder, "Project/Drawings").mkdirs()
        File(folder, "Backup").mkdirs()
        File(folder, "Project/plan.txt").writeText("First line\nSecond line\n")
        File(folder, "Notes.md").writeText(
            """
            # Garden shed
            The **walls** are 18 mm plywood. See [the plan](https://example.org/plan) and `cut-list.csv`.

            ## To do
            - Measure the door
            - [x] Order screws
            - [ ] Paint
            > Check the roof angle first.

            | Part | Size | Count |
            |---|---|---|
            | Wall | 2400 × 1200 | 4 |
            | Roof | 1800 × 900 | 2 |

            ```
            cut 2400x1200 --count 4
            ```
            """.trimIndent(),
        )
        File(folder, "settings.json").writeText("{\n  \"name\": \"shed\",\n  \"width\": 2400\n}\n")
        photo("Sunset.jpg")
        File(folder, "square.dxf").writeText(DXF)
        File(folder, ".hidden").writeText("x")
    }

    private fun main() = Screen(MainActivity::class.java)

    private fun Screen<MainActivity>.openFiles(both: Boolean = false) {
        tap("App files")
        if (both) tap("App files")
        until("the folder") { app.panes.take(if (both) 2 else 1).all { it.rows.isNotEmpty() } }
    }

    @Test fun startsWithPlacesAndAsksForAccess() {
        val rules = app.getSystemService(android.app.AppOpsManager::class.java)
        shadowOf(rules).setMode("android:manage_external_storage", android.os.Process.myUid(), app.packageName, android.app.AppOpsManager.MODE_ERRORED)
        val screen = main()
        screen.waitFor("Allow access to your files")
        assertTrue(screen.shows("Add a PC or server"))
        screen.picture("01-start")
        screen.tap("Allow access to your files")
        assertEquals("android.settings.MANAGE_APP_ALL_FILES_ACCESS_PERMISSION", shadowOf(screen.activity).nextStartedActivity.action)
    }

    @Test fun showsFoldersInBothPanes() {
        val screen = main()
        screen.openFiles(both = true)
        assertFalse(screen.shows(".hidden"))
        screen.picture("02-two-panes")
        screen.tap("Project", 1)
        screen.waitFor("plan.txt")
        screen.tap("Select")
        screen.tap("Sunset.jpg")
        screen.tap("Notes.md")
        screen.picture("03-selected")
        screen.tap("Send")
        screen.until("the copy") { app.work.running == null && File(folder, "Project/Sunset.jpg").exists() && File(folder, "Project/Notes.md").exists() }
        assertTrue(File(folder, "Sunset.jpg").exists())
        screen.picture("04-sent")
    }

    @Test fun movesWithCutAndPaste() {
        val screen = main()
        screen.openFiles()
        screen.tap("settings.json", long = true)
        screen.picture("05-file-menu")
        screen.tap("Cut")
        screen.tap("Backup")
        screen.waitFor("This folder is empty.")
        screen.tap("Paste 1 item here")
        screen.until("the move") { app.work.running == null && File(folder, "Backup/settings.json").exists() }
        assertFalse(File(folder, "settings.json").exists())
        screen.waitFor("settings.json")
    }

    @Test fun asksBeforeItReplaces() {
        File(folder, "Backup/Notes.md").writeText("older")
        val screen = main()
        screen.openFiles()
        screen.tap("Notes.md", long = true)
        screen.tap("Copy")
        screen.tap("Backup")
        screen.tap("Paste 1 item here")
        screen.waitFor("“Notes.md” is already there")
        screen.picture("06-replace-question")
        screen.tap("Replace")
        screen.until("the copy") { app.work.running == null }
        assertTrue(File(folder, "Backup/Notes.md").readText().startsWith("# Garden shed"))
        assertEquals(1, File(folder, "Backup").list()!!.size)
    }

    @Test fun deletesOnlyAfterAYes() {
        val screen = main()
        screen.openFiles()
        screen.tap("Project", long = true)
        screen.tap("Delete")
        screen.waitFor("for good")
        screen.picture("07-delete-question")
        screen.tap("Cancel")
        assertTrue(File(folder, "Project/plan.txt").exists())
        screen.tap("Project", long = true)
        screen.tap("Delete")
        screen.tap("Delete")
        screen.until("the deletion") { app.work.running == null && !File(folder, "Project").exists() }
    }

    @Test fun makesRenamesCompressesAndOpensAnArchive() {
        val screen = main()
        screen.openFiles()
        screen.tap("More")
        screen.picture("08-folder-menu")
        screen.tap("New folder")
        screen.type("Name", "Ordner é")
        screen.tap("Create")
        screen.waitFor("Ordner é")
        assertTrue(File(folder, "Ordner é").isDirectory)
        screen.tap("Project", long = true)
        screen.tap("Compress to ZIP")
        screen.picture("09-compress")
        if (!File(folder, "Project.zip").exists() && screen.shows("Compress")) screen.tap("Compress")
        screen.until("the ZIP") { app.work.running == null && File(folder, "Project.zip").exists() }
        screen.tap("Project.zip")
        screen.until("the archive") { app.panes[0].location.backend is com.newexplorer.core.ArchiveBackend && app.panes[0].rows.isNotEmpty() }
        screen.tap("Project")
        screen.waitFor("plan.txt")
        screen.picture("10-in-a-zip")
    }

    @Test fun searchesInSubfolders() {
        val screen = main()
        screen.openFiles()
        screen.tap("Subfolders")
        screen.type("Search this location", "plan")
        screen.waitFor("plan.txt")
        screen.picture("11-search")
    }

    @Test fun offersEveryKindOfServer() {
        val screen = main()
        screen.tap("Connections")
        screen.picture("12-connections")
        screen.tap("Network share (SMB)")
        screen.picture("13-smb-form")
        screen.tap("Cancel")
        screen.tap("Connections")
        screen.tap("SFTP / SSH")
        screen.picture("14-sftp-form")
        screen.tap("Cancel")
        screen.tap("Settings")
        screen.picture("15-settings")
    }

    @Test fun keepsServersLocked() {
        app.servers.save(Server(Server.Kind.SMB, "Office", "10.0.0.5", share = "Work", user = "sam", secret = "long secret"))
        val stored = app.getSharedPreferences("servers", 0).getString("list", null)!!
        assertFalse("long secret" in stored || "long secret" in String(android.util.Base64.decode(stored, 0)))
        assertEquals("long secret", Servers(app, app.lock).all.single().secret)
        val screen = main()
        screen.waitFor("Office/Work")
        screen.tap("Office/Work", long = true)
        screen.tap("Forget")
        screen.tap("Forget")
        assertTrue(app.servers.all.isEmpty())
    }

    @Test @Config(qualifiers = "w891dp-h411dp-land-xxhdpi") fun putsPanesSideBySideWhenTurned() {
        val screen = main()
        screen.openFiles(both = true)
        screen.picture("16-turned")
    }

    @Test @Config(qualifiers = "w411dp-h891dp-night-xxhdpi") fun hasADarkLook() {
        val screen = main()
        screen.openFiles(both = true)
        screen.tap("Select")
        screen.tap("Sunset.jpg")
        screen.picture("17-dark")
    }

    @Test fun showsOnePaneWithTabs() {
        val screen = main()
        screen.openFiles()
        screen.tap("Show tabs")
        screen.picture("18-tabs")
        screen.tap("B  NewExplorer")
        screen.waitFor("Add a PC or server")
        assertEquals(1, app.active)
    }

    @Test @Config(qualifiers = "w320dp-h568dp-xhdpi") fun fitsASmallPhone() {
        RuntimeEnvironment.setFontScale(1.3f)
        val screen = main()
        screen.openFiles(both = true)
        screen.tap("Select")
        screen.tap("Sunset.jpg")
        screen.picture("19-small-large-text")
    }

    // MARK: Viewers

    private fun view(name: String): Screen<ViewerActivity> {
        val entries = app.places.appFiles.list("/").filter { !it.isFolder && !it.name.startsWith(".") }.sortedBy { it.name }
        app.viewing = Viewing(entries.map { com.newexplorer.core.Source(app.places.appFiles, it) }, entries.indexOfFirst { it.name == name })
        return Screen(ViewerActivity::class.java)
    }

    @Test fun showsMarkdown() {
        val screen = view("Notes.md")
        screen.waitFor("Garden shed")
        screen.waitFor("2400 × 1200")
        screen.picture("20-markdown")
        screen.tap("Source")
        screen.waitFor("# Garden shed")
    }

    @Test fun showsAPictureAndGoesToTheNextFile() {
        val screen = view("Sunset.jpg")
        screen.waitFor("2 of 4")
        screen.until("the picture") { screen.has(PictureView::class.java) }
        screen.picture("21-picture")
        screen.tap("Next file")
        screen.waitFor("settings.json")
        screen.waitFor("width")
    }

    @Test fun showsADrawing() {
        val screen = view("square.dxf")
        screen.until("the drawing") { screen.has(DrawingView::class.java) }
        screen.picture("22-drawing")
        screen.tap("Layers")
        screen.picture("23-layers")
    }

    @Test fun editsText() {
        val screen = view("settings.json")
        screen.waitFor("width")
        screen.picture("24-text")
        screen.tap("Edit text")
        screen.typeInto(android.widget.EditText::class.java, "{}\n")
        screen.picture("25-edit")
        screen.tap("Save")
        screen.until("the save") { File(folder, "settings.json").readText() == "{}\n" }
        screen.waitFor("Edit text")
    }

    @Test fun neverSavesOverAChangeMadeMeanwhile() {
        val screen = view("settings.json")
        screen.waitFor("width")
        screen.tap("Edit text")
        screen.typeInto(android.widget.EditText::class.java, "mine")
        File(folder, "settings.json").writeText("changed by another app, longer than before")
        screen.tap("Save")
        screen.waitFor("Not saved")
        screen.picture("26-not-saved")
        assertEquals("changed by another app, longer than before", File(folder, "settings.json").readText())
    }

    @Test fun showsAModelAndAToolpath() {
        File(folder, "part.stl").writeText(
            "solid part\nfacet normal 0 0 1\nouter loop\nvertex 0 0 0\nvertex 30 0 0\nvertex 0 20 5\nendloop\nendfacet\nendsolid part\n",
        )
        File(folder, "part.gcode").writeText("G90\nM82\nG1 Z0.2 F600\nG1 X10 Y0 E1\nG1 X10 Y10 E2\nG0 X0 Y0\nG1 Z0.4\nG1 X10 Y0 E3\nG1 X10 Y10 E4\n")
        val model = view("part.stl")
        model.until("the model") { model.has(ModelView::class.java) }
        assertTrue(model.shows("triangles"))
        model.tap("Views")
        model.tap("Top")
        model.control.pause().stop().destroy()
        val path = view("part.gcode")
        path.until("the toolpath") { path.has(ModelView::class.java) }
        path.waitFor("Layer 2 of 2")
        path.picture("27-toolpath-controls")
        path.tap("Travel moves")
        path.tap("Code")
        path.waitFor("G90")
        path.tap("Preview")
        path.until("the toolpath") { path.has(ModelView::class.java) }
    }

    @Test fun saysWhatIsWrongWithAFile() {
        File(folder, "broken.stl").writeText("not a model")
        File(folder, "data.bin").writeBytes(ByteArray(500) { (it * 37).toByte() })
        val broken = view("broken.stl")
        broken.waitFor("Open with another app")
        broken.until("a reason") { broken.texts().any { it.endsWith(".") } }
        val other = view("data.bin")
        other.waitFor("no viewer for this kind of file")
        other.picture("28-no-viewer")
    }

    @Test fun addsAWebDavServerAndCopiesFromIt() {
        MockWebServer().use { server ->
            fun entry(path: String, more: String) = "<d:response><d:href>$path</d:href><d:propstat><d:prop>$more</d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"
            val folderXml = entry("/dav/", "<d:resourcetype><d:collection/></d:resourcetype>")
            val fileXml = entry("/dav/report.txt", "<d:resourcetype/><d:getcontentlength>5</d:getcontentlength><d:getetag>\"1\"</d:getetag>")
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val name = request.path!!.trimEnd('/')
                    return when {
                        request.method == "GET" -> MockResponse().setBody("hello").setHeader("ETag", "\"1\"")
                        request.method != "PROPFIND" -> MockResponse().setResponseCode(405)
                        name == "/dav" || name == "/dav/report.txt" -> MockResponse().setResponseCode(207).setHeader("Content-Type", "application/xml")
                            .setBody("<?xml version=\"1.0\"?><d:multistatus xmlns:d=\"DAV:\">${if (name == "/dav") folderXml else ""}$fileXml</d:multistatus>")
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            server.start()
            val screen = main()
            screen.tap("Connections")
            screen.tap("WebDAV server")
            screen.type("Address, such as https://nas:5006/home", "http://127.0.0.1:${server.port}/dav")
            screen.tap("Connect")
            screen.waitFor("report.txt")
            screen.picture("29-webdav")
            assertEquals(1, app.servers.all.size)
            screen.tap("App files")
            screen.until("the folder") { app.panes[1].rows.isNotEmpty() }
            screen.tap("report.txt", long = true)
            screen.tap("Copy")
            screen.tap("Paste 1 item here", 1)
            screen.until("the copy") { app.work.running == null && File(folder, "report.txt").exists() }
            assertEquals("hello", File(folder, "report.txt").readText())
        }
    }

    private companion object {
        fun line(x1: Int, y1: Int, x2: Int, y2: Int, layer: String, color: Int) =
            listOf("0", "LINE", "8", layer, "62", "$color", "10", "$x1", "20", "$y1", "11", "$x2", "21", "$y2").joinToString("\n") + "\n"

        val DXF = "0\nSECTION\n2\nENTITIES\n" + line(0, 0, 200, 0, "Walls", 7) + line(200, 0, 200, 120, "Walls", 7) + line(200, 120, 0, 120, "Walls", 7) +
            line(0, 120, 0, 0, "Walls", 7) + line(0, 0, 200, 120, "Help", 1) +
            "0\nCIRCLE\n8\nHoles\n62\n5\n10\n60\n20\n60\n40\n25\n0\nTEXT\n8\nWords\n62\n3\n10\n110\n20\n90\n40\n10\n1\nShed 200 x 120\n0\nENDSEC\n0\nEOF\n"
    }
}
