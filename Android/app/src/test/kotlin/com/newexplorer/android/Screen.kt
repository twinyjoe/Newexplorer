package com.newexplorer.android

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.ListView
import android.widget.TextView
import org.junit.Assert.assertTrue
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** The app with a fixed key in place of the Android Keystore, which exists only on a phone. */
class TestApp : App() {
    override val lock = object : Servers.Lock {
        private val key = SecretKeySpec(ByteArray(32) { 7 }, "AES")
        private fun cipher(mode: Int) = Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, key, GCMParameterSpec(128, ByteArray(12))) }
        override fun close(plain: ByteArray): ByteArray = cipher(Cipher.ENCRYPT_MODE).doFinal(plain)
        override fun open(locked: ByteArray): ByteArray = cipher(Cipher.DECRYPT_MODE).doFinal(locked)
    }
}

val app get() = RuntimeEnvironment.getApplication() as TestApp

/** Uses a screen the way a person does: by the words on it. */
class Screen<A : Activity>(type: Class<A>) {
    val control: ActivityController<A> = Robolectric.buildActivity(type).setup()
    val activity: A = control.get()

    /** Lets the app work until [done], and fails after a while with what was awaited. */
    fun until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (true) {
            shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
            if (done()) return
            assertTrue("$what didn’t happen. On the screen: ${texts()}", System.nanoTime() < end)
            Thread.sleep(5)
        }
    }

    private val dialog get() = (ShadowDialog.getLatestDialog() as? AlertDialog)?.takeIf { it.isShowing }

    /** The dialog in front, or else the screen itself. */
    private fun front(): View = dialog?.window?.decorView ?: activity.window.decorView

    private fun all(view: View = front()): Sequence<View> = sequence {
        if (view.visibility != View.VISIBLE) return@sequence
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(all(view.getChildAt(i)))
    }

    fun texts(): List<String> = all().filterIsInstance<TextView>().map { it.text.toString() }.filter { it.isNotBlank() }.toList()
    fun shows(words: String) = all().any { (it as? TextView)?.text?.contains(words) == true || it.contentDescription?.contains(words) == true }
    fun waitFor(words: String) = until("“$words”") { shows(words) }

    private fun named(view: View, words: String) = (view as? TextView)?.text?.toString() == words ||
        view.contentDescription?.toString().let { it == words || it?.startsWith("$words,") == true }

    /** What a finger on these words reaches: a row of a list, or the nearest thing around them that takes a tap. */
    private fun targets(words: String, long: Boolean): List<View> = all().filter { named(it, words) }.mapNotNull { found ->
        generateSequence(found) { it.parent as? View }.firstOrNull { view ->
            view.parent is ListView || view is CompoundButton || if (long) view.isLongClickable else view.hasOnClickListeners()
        }
    }.distinct().toList()

    /** Taps the [number]th thing with these words. */
    fun tap(words: String, number: Int = 0, long: Boolean = false) {
        until("“$words”") {
            if (targets(words, long).size <= number) scrollTo(words)
            targets(words, long).size > number
        }
        val view = targets(words, long)[number]
        val list = view.parent as? ListView
        if (list != null) {
            val at = list.getPositionForView(view)
            val id = list.adapter.getItemId(at)
            if (long) list.onItemLongClickListener!!.onItemLongClick(list, view, at, id) else list.performItemClick(view, at, id)
        } else {
            assertTrue("“$words” is off", view.isEnabled)
            if (long) view.performLongClick() else view.performClick()
        }
        settle()
    }

    /** Half a screen shows only some rows of a folder. */
    private fun scrollTo(words: String) = all().filterIsInstance<ListView>().toList().forEach { list ->
        val at = (0 until list.adapter.count).firstOrNull { named(list.adapter.getView(it, null, list), words) } ?: return@forEach
        list.setSelection(at)
        settle()
    }

    fun type(field: String, text: String) {
        (all().first { (it as? TextView)?.hint?.toString() == field || it.contentDescription == field } as TextView).text = text
        settle()
    }

    fun has(type: Class<out View>) = all().any(type::isInstance)

    fun typeInto(type: Class<out TextView>, text: String) {
        type.cast(all().first(type::isInstance))!!.text = text
        settle()
    }

    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(60, TimeUnit.MILLISECONDS)

    /** Draws the screen, with a dialog in front of it, for a person to look at: nosdk/build/apk/screens. */
    fun picture(name: String) {
        repeat(3) {
            settle()
            Thread.sleep(40)
        }
        val under = activity.window.decorView
        val bitmap = Bitmap.createBitmap(under.width, under.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        under.draw(canvas)
        dialog?.window?.decorView?.let { view ->
            canvas.drawColor(0x66000000)
            canvas.translate((under.width - view.width) / 2f, (under.height - view.height) / 2f)
            view.draw(canvas)
        }
        val folder = File(System.getProperty("nx.screens") ?: return).apply { mkdirs() }
        File(folder, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
