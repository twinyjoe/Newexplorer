package com.newexplorer.android
import android.graphics.Bitmap
import android.graphics.Canvas
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ScreensTest {
    @Test fun main() {
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val v = a.window.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        File(System.getProperty("nx.screens")!!).mkdirs()
        File(System.getProperty("nx.screens")!!, "main.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
