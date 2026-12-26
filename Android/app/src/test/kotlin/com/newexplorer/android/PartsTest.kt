package com.newexplorer.android

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.newexplorer.core.Mesh
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Parts of the screens that need a camera or a graphics chip on a phone, as far as they can be tried without one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApp::class)
class PartsTest {
    @Test fun readsTheCodeInACameraPicture() {
        val text = "nxcompanion://pair?address=https%3A%2F%2F192.168.1.20%3A8765%2F&pc=Office"
        val code = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 420, 420)
        // A code lying askew in a dim picture, in rows that are longer than the picture is wide.
        val (row, width, height) = Triple(1088, 1080, 720)
        val grey = ByteArray(row * height) { 90 }
        for (y in 0 until height) for (x in 0 until width) {
            val dx = x - 540
            val dy = y - 360
            val cx = (dx * 0.94 + dy * 0.34).toInt() + 210
            val cy = (-dx * 0.34 + dy * 0.94).toInt() + 210
            if (cx in 0 until 420 && cy in 0 until 420) grey[y * row + x] = if (code[cx, cy]) 35 else 120
        }
        assertEquals(text, QrCode.read(grey, row, width, height))
        assertNull(QrCode.read(ByteArray(row * height) { 90 }, row, width, height))
    }

    @Test fun aModelFitsTheScreenFromEverySide() {
        // Far from its zero point, as parts of a larger model often are.
        val mesh = Mesh(floatArrayOf(1000f, 1000f, 500f, 1200f, 1000f, 500f, 1200f, 1100f, 560f))
        val eye = Eye(mesh.bounds)
        val out = FloatArray(16)
        val view = FloatArray(16)
        for ((width, height) in listOf(1080 to 2100, 2100 to 1080)) for (turn in 0..350 step 35) for (tilt in -90..90 step 30) {
            eye.look(turn.toFloat(), tilt.toFloat())
            eye.matrix(out, view, width, height)
            for (corner in 0 until 3) {
                val p = FloatArray(3) { mesh.corners[corner * 3 + it] }
                for (axis in 0..2) {
                    val at = out[axis] * p[0] + out[axis + 4] * p[1] + out[axis + 8] * p[2] + out[axis + 12]
                    assertTrue("$at", at in -1f..1f)
                }
            }
        }
    }

    @Test fun looksAtAModelTheRightWayUp() {
        val eye = Eye(floatArrayOf(-1f, -1f, -1f, 1f, 1f, 1f))
        val out = FloatArray(16)
        eye.look(0f, 0f)
        eye.matrix(out, FloatArray(16), 1000, 1000)
        // From the front, what is high in the model is high on the screen, and its right is on the right.
        assertTrue(out[9] > 0 && Math.abs(out[8]) < 1e-6 && out[0] > 0)
        eye.look(0f, 90f)
        eye.matrix(out, FloatArray(16), 1000, 1000)
        assertTrue(out[5] > 0 && Math.abs(out[9]) < 1e-6 && out[0] > 0)
        // What is nearer covers what is farther: the depth falls towards the eye.
        assertTrue(out[10] < 0)
    }

    @Test fun knowsWhatOpensAFile() {
        val expected = mapOf(
            "a.JPG" to Kind.IMAGE, "a.mp4" to Kind.VIDEO, "a.flac" to Kind.SOUND, "a.pdf" to Kind.PDF, "a.tar.gz" to Kind.ARCHIVE, "a.iso" to Kind.ARCHIVE,
            "a.stl" to Kind.MODEL, "a.3mf" to Kind.MODEL, "a.gcode.3mf" to Kind.TOOLPATH, "a.nc" to Kind.TOOLPATH, "a.dxf" to Kind.DRAWING,
            "README.md" to Kind.MARKDOWN, "a.kt" to Kind.TEXT, "a.bin" to Kind.OTHER, "noending" to Kind.OTHER,
        )
        for ((name, kind) in expected) assertEquals(name, kind, Kind.of(name))
    }

    /** Android ends the app when such a service goes before it has shown its notification. */
    @Test fun aServiceShowsItselfBeforeItStops() {
        for (type in listOf(WorkService::class.java, PcService::class.java)) {
            val service = org.robolectric.Robolectric.buildService(type).create().startCommand(0, 1).get()
            val shadow = org.robolectric.Shadows.shadowOf(service)
            assertTrue(shadow.lastForegroundNotification != null)
            assertTrue(shadow.isStoppedBySelf)
        }
    }
}
