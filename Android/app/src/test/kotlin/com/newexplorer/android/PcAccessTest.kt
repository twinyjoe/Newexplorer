package com.newexplorer.android

import android.app.AppOpsManager
import android.app.NotificationManager
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Environment

import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import com.newexplorer.core.FakeCable
import com.newexplorer.core.RealCompanion
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** From the PC's code to the phone's files in Companion's window, with Companion's own program as the PC. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi", application = TestApp::class)
class PcAccessTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var pc: RealCompanion

    @Suppress("DEPRECATION")
    @Before fun files() {
        org.robolectric.shadows.ShadowEnvironment.addExternalDir("shared")
        shadowOf(app.getSystemService(AppOpsManager::class.java))
            .setMode("android:manage_external_storage", android.os.Process.myUid(), app.packageName, AppOpsManager.MODE_ALLOWED)
        val storage = Environment.getExternalStorageDirectory()
        File(storage, "Download").mkdirs()
        File(storage, "Download/ticket.txt").writeText("Seat 12")
        val photo = File(storage, "DCIM/Camera/beach.jpg").apply { parentFile!!.mkdirs() }
        photo.outputStream().use { Bitmap.createBitmap(1200, 800, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it) }
        Gallery.photo = photo
        Robolectric.setupContentProvider(Gallery::class.java, "media")
    }

    /** Android's list of photos, with one in it. */
    class Gallery : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, columns: Array<out String>?, where: String?, args: Array<out String>?, order: String?): Cursor {
            val row = mapOf(
                "_id" to 41L, "_display_name" to photo.name, "_data" to photo.path, "_size" to photo.length(), "date_modified" to 1_700_000_000L,
                "media_type" to 1, "width" to 1200, "height" to 800, "duration" to 0L,
            )
            return MatrixCursor(columns!!).apply { addRow(columns.map { row.getValue(it) }) }
        }

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, where: String?, args: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<out String>?) = 0

        companion object {
            lateinit var photo: File
        }
    }

    @After fun stop() {
        app.servers.all.forEach { app.access.turn(it, false) }
        if (::pc.isInitialized) pc.close()
    }

    private fun Screen<MainActivity>.pair(approve: Boolean) {
        tap("Connections")
        tap("Enter the PC’s address")
        type("Address in Companion’s settings", pc.address)
        type("Password, such as K7JK-8BAZ-577T", pc.token)
        tap("Connect")
        tap("Trust")
        if (approve) {
            waitFor("Waiting for the PC")
            val devices = Regex("\"pairing_id\":\"([^\"]+)\"").find(pc.window("GET", "/_nx_ui/trust").text)!!
            assertEquals(200, pc.window("POST", "/_nx_ui/trust", mapOf("action" to "approve", "pairing_id" to devices.groupValues[1])).code)
        }
        waitFor("Off. The PC can’t open this phone.")
    }

    private fun status() = pc.window("GET", "/_nx_ui/status").json
    private fun phone(method: String, path: String, body: ByteArray? = null) = pc.window(method, "/api/iphone/_nx_usb/$path", body)

    private fun opens(program: String, approve: Boolean) {
        val onPc = temporary.newFolder("pc")
        pc = RealCompanion.start(program, temporary.root, onPc)
        val screen = Screen(MainActivity::class.java)
        screen.pair(approve)
        assertFalse(status()["usb_state"] == "connected")
        screen.picture("40-pc-off-$program")
        screen.tap("Turn on")
        screen.waitFor("can open this phone now")
        screen.picture("41-pc-on-$program")
        screen.until("the PC to see the phone") { status()["usb_state"] == "connected" }
        val note = shadowOf(app.getSystemService(NotificationManager::class.java)).getNotification(PcService.NUMBER)
        assertEquals("This phone can be opened on a PC", note.extras.getCharSequence("android.title").toString())

        val roots = (phone("GET", "roots").json["roots"] as List<*>).map { (it as Map<*, *>)["title"] }
        assertEquals(listOf("Internal storage", "Downloads", "App files", "Photos"), roots)
        assertEquals("Seat 12", phone("GET", "files/download?root=internal&path=/Download/ticket.txt").text)
        assertEquals(201, phone("PUT", "files/upload?root=app_files&path=/from-pc.txt&overwrite=1", "hello".toByteArray()).code)
        assertEquals("hello", File(app.places.phone.root, "Download/from-pc.txt").readText())
        val photos = phone("GET", "photos/items?album=pictures&offset=0&limit=120&kind=all&q=").json["items"] as List<*>
        assertEquals("beach.jpg", (photos.single() as Map<*, *>)["name"])
        val small = phone("GET", "photos/thumb?id=41&size=320").data
        assertEquals(320, BitmapFactory.decodeByteArray(small, 0, small.size).width)
        assertTrue((phone("GET", "photos/albums").json["albums"] as List<*>).any { (it as Map<*, *>)["title"] == "Camera" })

        // Only what was ticked.
        screen.tap("Photos and videos")
        screen.until("the photos to go") { phone("GET", "photos/albums").code == 403 }
        screen.tap("Photos and videos")

        // The saved list keeps it, and turning it off ends it for the PC.
        assertTrue(Servers(app, app.lock).all.single().opens)
        screen.tap("Turn off")
        screen.waitFor("Off. The PC can’t open this phone.")
        screen.until("the PC to lose the phone") { phone("GET", "roots").code >= 400 }
        assertTrue(app.access.on.isEmpty())
    }

    @Test fun opensOnThisCompanion() = opens("NX_COMPANION", approve = true)
    @Test fun opensOnThePublishedCompanion() = opens("NX_COMPANION_71", approve = false)

    @Test fun thePcCanEndIt() {
        pc = RealCompanion.start("NX_COMPANION", temporary.root, temporary.newFolder("pc"))
        val screen = Screen(MainActivity::class.java)
        screen.pair(approve = true)
        screen.tap("Turn on")
        screen.waitFor("can open this phone now")
        val id = Regex("\"pairing_id\":\"([^\"]+)\"").find(pc.window("GET", "/_nx_ui/trust").text)!!.groupValues[1]
        fun press(action: String) = assertEquals(200, pc.window("POST", "/_nx_ui/trust", mapOf("action" to action, "pairing_id" to id)).code)
        for (action in listOf("disconnect", "connect", "revoke")) {
            press(action)
            if (action == "connect") app.access.refresh(retry = true)
            screen.waitFor(if (action == "connect") "can open this phone now" else "doesn’t let this phone in")
        }
        screen.picture("43-pc-refused")
        screen.tap("Turn off")
        screen.waitFor("Off. The PC can’t open this phone.")
    }

    @Test fun usesTheCable() {
        val cable = FakeCable { input, output -> main { app.cable.begin(input, output) {} } }
        try {
            pc = RealCompanion.start("NX_COMPANION", temporary.root, temporary.newFolder("pc"), "--cable-loopback", "${cable.port}")
            val screen = Screen(MainActivity::class.java)
            screen.pair(approve = true)
            screen.tap("Turn on")
            screen.waitFor("can open this phone now, over Wi-Fi.")
            cable.plugIn()
            screen.waitFor("can open this phone now, over the USB cable.")
            screen.picture("44-pc-cable")
            fun used() = (pc.window("GET", "/_nx_ui/status").json["cable"] as Map<*, *>)["used"] == true
            screen.until("the PC to use the cable") { used() && phone("GET", "photos/albums").code == 200 }
            cable.pullOut()
            screen.waitFor("can open this phone now, over Wi-Fi.")
            screen.until("Wi-Fi to take over") { !used() && phone("GET", "photos/albums").code == 200 }
        } finally {
            cable.close()
        }
    }

    /** What happened on the first real phone: the cable worked, and nobody said that opening the phone was off. */
    @Test fun offersToTurnItOnOverTheCable() {
        val cable = FakeCable { input, output -> main { app.cable.begin(input, output) {} } }
        try {
            pc = RealCompanion.start("NX_COMPANION", temporary.root, temporary.newFolder("pc"), "--cable-loopback", "${cable.port}")
            val screen = Screen(MainActivity::class.java)
            screen.pair(approve = true)
            screen.tap("Close")
            fun note() = (pc.window("GET", "/_nx_ui/status").json["cable"] as Map<*, *>)["note"].toString()
            cable.plugIn()
            screen.waitFor("Off. The PC can’t open this phone.")
            screen.until("the PC to say what to press") { "doesn't let this PC open its files" in note() }
            screen.tap("Turn on")
            screen.waitFor("can open this phone now, over the USB cable.")
            screen.until("the PC to be content") { note() == "" && phone("GET", "photos/albums").code == 200 }
            screen.tap("Turn off")
            screen.until("the PC to say it again") { "doesn't let this PC open its files" in note() }
            screen.tap("Close")
            // It was asked once. From now on only the line says it.
            cable.pullOut()
            screen.until("the end of the cable") { app.cable.pc == null }
            cable.plugIn()
            screen.waitFor("It can’t open this phone, because that is off.")
        } finally {
            cable.close()
        }
    }

    /** Nothing but the person turns it off: not starting again, not pairing again, not a new name. */
    @Test fun staysOn() {
        pc = RealCompanion.start("NX_COMPANION", temporary.root, temporary.newFolder("pc"))
        val screen = Screen(MainActivity::class.java)
        screen.pair(approve = true)
        screen.tap("Turn on")
        screen.waitFor("can open this phone now")
        screen.tap("Close")
        val id = app.servers.all.single().id
        fun press(action: String) {
            val pairing = Regex("\"pairing_id\":\"([^\"]+)\"[^}]*\"state\":\"pending\"|\"pairing_id\":\"([^\"]+)\"").findAll(pc.window("GET", "/_nx_ui/trust").text)
                .map { it.groupValues.drop(1).first(String::isNotEmpty) }.toList()
            pairing.forEach { pc.window("POST", "/_nx_ui/trust", mapOf("action" to action, "pairing_id" to it)) }
        }
        press("revoke")
        screen.until("the PC to turn the phone away") { app.access.line(app.servers.all.single()).contains("doesn’t let this phone in") }
        screen.tap("Connections")
        screen.tap("Enter the PC’s address")
        screen.type("Address in Companion’s settings", pc.address)
        screen.type("Password, such as K7JK-8BAZ-577T", pc.token)
        screen.tap("Connect")
        screen.tap("Trust")
        screen.waitFor("Waiting for the PC")
        press("approve")
        screen.waitFor("can open this phone now")
        assertEquals(id, app.servers.all.single().id)
        assertTrue(Servers(app, app.lock).all.single().opens)
    }

    /** Android's own part: the PC shows up as an accessory, and the person is asked once. */
    @Test fun takesOnlyThisPcFromAndroid() {
        val manager = app.getSystemService(UsbManager::class.java)
        fun accessory(maker: String) = UsbAccessory::class.java.declaredConstructors.first { it.parameterCount == 6 && it.parameterTypes[5] == String::class.java }
            .apply { isAccessible = true }.newInstance(maker, "Companion", "", "1", "", "R5") as UsbAccessory
        shadowOf(manager).setAttachedUsbAccessory(accessory("Someone"))
        app.cable.look()
        assertEquals(0, shadowOf(app).registeredReceivers.count { it.intentFilter.hasAction(UsbManager.ACTION_USB_ACCESSORY_DETACHED) })
        val pc = accessory("NewExplorer")
        shadowOf(manager).setAttachedUsbAccessory(pc)
        repeat(2) { app.cable.look() }
        assertEquals(1, shadowOf(app).registeredReceivers.count { it.intentFilter.hasAction(UsbManager.ACTION_USB_ACCESSORY_DETACHED) })
        shadowOf(manager).grantPermission(pc)
        // This accessory is an empty file, so the cable is over at once. That must not hurt the app.
        app.cable.look()
        Thread.sleep(1000)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(null, app.cable.pc)
    }

    @Test fun saysWhatIsMissing() {
        val screen = Screen(MainActivity::class.java)
        screen.tap("Connections")
        screen.picture("42-connections")
        screen.tap("Open this phone on a PC")
        screen.waitFor("Add the PC first")
    }
}
