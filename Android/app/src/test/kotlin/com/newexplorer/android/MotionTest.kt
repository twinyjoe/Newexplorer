package com.newexplorer.android

import android.content.Context
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.math.pow

/** The numbers behind the motion and the glass, which a picture doesn't show. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApp::class)
class MotionTest {
    @Test fun aSpringStartsAndEndsWhereItShould() {
        for (spring in listOf(Motion.travel, Motion.quick, Motion.lively)) {
            assertEquals(0f, spring.getInterpolation(0f), 0.001f)
            assertEquals(1f, spring.getInterpolation(1f), 0f)
            assertEquals(1f, spring.getInterpolation(0.999f), 0.01f)
            assertTrue("${spring.millis} ms", spring.millis in 200..700)
        }
        // A folder doesn't swing past its place. The drop of the tabs does, a little.
        val folder = (0..100).maxOf { Motion.travel.getInterpolation(it / 100f) }
        val drop = (0..100).maxOf { Motion.lively.getInterpolation(it / 100f) }
        assertTrue("$folder", folder < 1.002f)
        assertTrue("$drop", drop > 1.01f && drop < 1.1f)
    }

    @Test fun aPushedPageGoesOnAtTheSpeedOfTheFinger() {
        // 200 pixels are left, and the finger had 1500 a second towards the goal.
        val after = Motion.travel.left(200f, 1500f, 0.01f)
        assertEquals(200f - 15f, after, 3f)
        assertEquals(200f, Motion.travel.left(200f, 1500f, 0f), 0.001f)
    }

    @Test fun withoutAnimationsEverythingIsThereAtOnce() {
        android.animation.ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, 0f)
        try {
            assertFalse(Motion.on)
            val seen = ArrayList<Float>()
            var ended = false
            assertNull(Motion.run(Motion.travel, 0f, 8f, end = { ended = true }) { seen += it })
            assertEquals(listOf(8f), seen)
            assertTrue(ended)
        } finally {
            android.animation.ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, 1f)
        }
    }

    @Test fun onlyALastingDelayMakesTheGlassSimpler() {
        val short = Pace.Late()
        repeat(1000) { assertFalse(short.add(it in 500..550)) }
        val long = Pace.Late()
        assertTrue((0 until 1000).any { long.add(it % 2 == 0) })
        // It isn't said before there is enough to go by.
        val start = Pace.Late()
        repeat(100) { assertFalse(start.add(true)) }
    }

    @Test fun datesInListsReadAsEverywhereElse() {
        val context = RuntimeEnvironment.getApplication()
        val dates = Dates(context)
        fun plain(text: String) = text.replace('\u202f', ' ')
        for (time in listOf(1_798_300_000_000, 1_700_000_000_000, 951_782_400_000)) assertEquals(plain(date(context, time)), plain(dates.words(time)))
        assertEquals("", dates.words(null))
        assertEquals("", dates.words(0))
    }

    // MARK: Reading on glass

    private fun light(color: Int): Double {
        fun part(value: Int) = (value / 255.0).let { if (it <= 0.03928) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * part(Color.red(color)) + 0.7152 * part(Color.green(color)) + 0.0722 * part(Color.blue(color))
    }

    private fun contrast(a: Int, b: Int): Double = listOf(light(a), light(b)).sorted().let { (dark, bright) -> (bright + 0.05) / (dark + 0.05) }

    private fun over(top: Int, under: Int): Int {
        val part = Color.alpha(top) / 255f
        fun mix(a: Int, b: Int) = (a * part + b * (1 - part)).toInt()
        return Color.rgb(mix(Color.red(top), Color.red(under)), mix(Color.green(top), Color.green(under)), mix(Color.blue(top), Color.blue(under)))
    }

    /** Every place of the landscape under a pane, and under a bar on that pane with a dark or a bright row blurred beneath it. */
    private fun readable(context: Context) {
        fun color(id: Int) = context.color(id)
        for (ground in listOf(R.color.sky_top, R.color.sky_middle, R.color.sky_low, R.color.sky_foot, R.color.hill_far, R.color.hill_near, R.color.hill_side)) {
            val pane = over(color(R.color.pane), color(ground))
            val name = context.resources.getResourceEntryName(ground)
            for (words in listOf(R.color.words, R.color.quiet, R.color.accent, R.color.danger)) {
                val what = context.resources.getResourceEntryName(words)
                assertTrue("$what on a pane over $name: ${contrast(color(words), pane)}", contrast(color(words), pane) >= 4.5)
                // Words that pass under a bar are thin, and a blur leaves about a fifth of their color.
                val row = over(color(R.color.words) and 0xFFFFFF or (51 shl 24), pane)
                val bar = over(color(R.color.glass), row)
                assertTrue("$what on a bar over $name: ${contrast(color(words), bar)}", contrast(color(words), bar) >= 4.5)
                assertTrue("$what on still glass", contrast(color(words), over(color(R.color.glass_still), pane)) >= 4.5)
                // A dialog lies on a blurred picture of a pane.
                assertTrue("$what on a sheet over $name", contrast(color(words), over(color(R.color.sheet), row)) >= 4.5)
            }
            val tabs = over(color(R.color.glass), color(ground))
            assertTrue("a tab over $name: ${contrast(color(R.color.quiet), tabs)}", contrast(color(R.color.quiet), tabs) >= 4.5)
            assertTrue("the open tab over $name", contrast(color(R.color.on_blob), over(color(R.color.blob), tabs)) >= 4.5)
        }
    }

    @Test fun wordsCanBeReadOnLightGlass() = readable(RuntimeEnvironment.getApplication())
    @Test @Config(qualifiers = "night") fun wordsCanBeReadOnDarkGlass() = readable(RuntimeEnvironment.getApplication())
}
