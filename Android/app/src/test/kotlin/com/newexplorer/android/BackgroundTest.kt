package com.newexplorer.android

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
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
import java.io.File

/** Choosing what lies behind the glass, and reading on it whatever that is. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = TestApp::class, qualifiers = "w411dp-h891dp-xxhdpi")
class BackgroundTest {
    @Before fun phone() {
        // Android asks where the shared storage is before it says whether the app may use it.
        org.robolectric.shadows.ShadowEnvironment.addExternalDir("shared")
        // The simple drawing of the tests takes anything for a picture unless it is told not to.
        org.robolectric.shadows.ShadowBitmapFactory.setAllowInvalidImageData(false)
    }

    /** Every color a photo can have, in steps. */
    private val colors = sequence {
        for (r in 0..255 step 15) for (g in 0..255 step 15) for (b in 0..255 step 15) yield(255 shl 24 or (r shl 16) or (g shl 8) or b)
    }

    private fun readable(context: Context) {
        val tone = Tone(context)
        val inks = listOf(R.color.words, R.color.quiet, R.color.accent, R.color.danger).map(context::color)
        for (color in colors) {
            val pane = Tone.over(context.color(R.color.pane_clear), tone.ground(color))
            val bar = Tone.over(context.color(R.color.glass), pane)
            val card = Tone.over(context.color(R.color.card), pane)
            val sheet = Tone.over(context.color(R.color.sheet), tone.behindSheet(color))
            for (ink in inks) for (ground in listOf(pane, bar, card, sheet)) {
                assertTrue("%08x on %08x over %08x: %.2f".format(ink, ground, color, Tone.contrast(ink, ground)), Tone.contrast(ink, ground) >= 4.5)
            }
        }
        // What reads well already keeps its color.
        val kept = colors.count { tone.ground(it) == it }
        assertTrue("$kept", kept > 500)
    }

    @Test fun wordsCanBeReadOverEveryColorInTheLight() = readable(app)
    @Test @Config(qualifiers = "w411dp-h891dp-night-xxhdpi") fun wordsCanBeReadOverEveryColorAtNight() = readable(app)

    @Test fun theNameOfTheAppStandsOutOnEveryBackground() {
        val dark = app.color(R.color.ink_dark)
        val bright = app.color(R.color.ink_bright)
        assertEquals(dark, Tone.Ink.on(IntArray(100) { -1 }, bright, dark).color)
        assertEquals(bright, Tone.Ink.on(IntArray(100) { 255 shl 24 }, dark, bright).color)
        // Black and white stripes suit neither, so a veil comes under the words.
        val stripes = IntArray(100) { if (it % 2 == 0) -1 else 255 shl 24 }
        assertTrue(Tone.Ink.on(stripes, dark, bright).veil > 0.3f)
        for (color in colors) {
            val ink = Tone.Ink.on(intArrayOf(color), dark, bright)
            val under = Tone.mix(color, if (ink.bright) 0 else 255, ink.veil)
            assertTrue("%08x on %08x".format(ink.color, color), Tone.contrast(ink.color, under) >= 4.5)
        }
    }

    @Test fun startsWithTheDefaultAndKeepsAChoice() {
        assertEquals(Background.HILLS, app.settings.background)
        val screen = Screen(MainActivity::class.java)
        screen.tap("Settings")
        screen.waitFor("Default")
        screen.tap("Background")
        screen.waitFor("Lagoon")
        screen.tap("Lagoon")
        assertEquals(Background.LAGOON, Settings(app).background)
        screen.until("the new background") { Glass.ground(screen.activity, 100, 200).own }
        screen.picture("40-background-lagoon")
        screen.tap("Default")
        assertEquals(Background.HILLS, Settings(app).background)
        screen.tap("Done")
        screen.waitFor("Internal storage")
    }

    @Test fun aNameFromAnotherVersionIsTheDefault() {
        app.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putString("background", "MOON").commit()
        assertEquals(Background.HILLS, app.settings.background)
    }

    @Test fun thePlainLookHasNoBackground() {
        app.settings.background = Background.BLOOM
        app.settings.solid = true
        val screen = Screen(MainActivity::class.java)
        assertFalse(Glass.ground(screen.activity, 100, 200).own)
        screen.tap("Settings")
        screen.waitFor("Off with the plain look")
        app.settings.solid = false
        Glass.stale()
        assertTrue(Glass.ground(screen.activity, 100, 200).own)
    }

    @Test fun keepsACopyOfAPhoto() {
        val photo = File(app.cacheDir, "mine.png")
        val made = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888)
        photo.outputStream().use { made.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val uri = Uri.parse("content://photos/1")
        shadowOf(app.contentResolver).registerInputStream(uri, photo.inputStream())
        assertFalse(OwnPhoto.exists(app))
        OwnPhoto.keep(app, uri)
        photo.delete()
        assertTrue(OwnPhoto.exists(app))
        assertEquals(300, OwnPhoto.get(app)!!.width)
        assertEquals(listOf<String>(), app.cacheDir.list()!!.filter { it.startsWith("background") })

        // Something that is no picture leaves the photo there is.
        val broken = Uri.parse("content://photos/2")
        shadowOf(app.contentResolver).registerInputStream(broken, "no picture".byteInputStream())
        val before = OwnPhoto.stamp(app)
        assertTrue(runCatching { OwnPhoto.keep(app, broken) }.isFailure)
        assertEquals(before, OwnPhoto.stamp(app))
    }

    @Test fun aLostPhotoIsTheDefault() {
        app.settings.background = Background.PHOTO
        assertFalse(OwnPhoto.exists(app))
        val screen = Screen(MainActivity::class.java)
        assertFalse(Glass.ground(screen.activity, 100, 200).own)
        screen.waitFor("Internal storage")
    }
}
