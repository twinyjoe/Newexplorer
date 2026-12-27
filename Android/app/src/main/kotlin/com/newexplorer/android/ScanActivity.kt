package com.newexplorer.android

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.widget.FrameLayout
import android.widget.TextView
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.newexplorer.core.PairingLink

/** Finds the text of a QR code in the grey part of a camera picture. */
object QrCode {
    fun read(grey: ByteArray, rowLength: Int, width: Int, height: Int): String? {
        val source = PlanarYUVLuminanceSource(grey, rowLength, height, 0, 0, width, height, false)
        return try {
            QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source)), mapOf(DecodeHintType.TRY_HARDER to true)).text
        } catch (_: ReaderException) {
            null
        }
    }
}

/** The camera, until it has seen the code of a PC. The pictures are looked at here and never kept. */
class ScanActivity : Activity() {
    private lateinit var preview: TextureView
    private lateinit var words: TextView
    private val thread = HandlerThread("camera").apply { start() }
    private val worker by lazy { Handler(thread.looper) }
    private var camera: CameraDevice? = null
    private var pictures: ImageReader? = null
    private var size = Size(1280, 720)
    private var done = false

    override fun attachBaseContext(base: Context) = super.attachBaseContext(Settings.looked(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        preview = TextureView(this)
        words = label(this, "Point the camera at the QR code in NewExplorer Companion, in Settings under Connections.", 16f, R.color.words).apply {
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(16), dp(20), dp(16))
        }
        val close = iconButton(this, R.drawable.ic_close, "Close") { finish() }
        val title = label(this, "Scan the code of your PC", 18f, bold = true)
        setContentView(screen({ ground ->
            title.setTextColor(ground.top.color)
            if (ground.own) close.drawable.setTint(ground.top.color)
            words.setTextColor(ground.foot.color)
        }) {
            addView(row(context) {
                addView(close)
                addView(title)
            })
            addView(FrameLayout(context).apply { addView(preview) }, box(height = 0, weight = 1f))
            addView(words)
        })
        preview.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(texture: SurfaceTexture, w: Int, h: Int) = start()
            override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, w: Int, h: Int) = turn()
            override fun onSurfaceTextureDestroyed(texture: SurfaceTexture) = true
            override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(Manifest.permission.CAMERA), 1)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) start()
        else words.text = "NewExplorer may not use the camera. Allow it in Android’s settings, or enter the PC’s address instead."
    }

    override fun onResume() {
        super.onResume()
        start()
    }

    override fun onPause() {
        stop()
        super.onPause()
    }

    override fun onDestroy() {
        thread.quitSafely()
        super.onDestroy()
    }

    private fun stop() {
        camera?.close()
        camera = null
        pictures?.close()
        pictures = null
    }

    @SuppressLint("MissingPermission")
    private fun start() {
        if (camera != null || !preview.isAvailable || checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        val manager = getSystemService(CameraManager::class.java)
        try {
            val id = manager.cameraIdList.firstOrNull { facing(manager, it) == CameraCharacteristics.LENS_FACING_BACK } ?: manager.cameraIdList.firstOrNull()
            if (id == null) {
                words.text = "This phone has no camera. Enter the PC’s address instead."
                return
            }
            val sizes = manager.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!.getOutputSizes(ImageFormat.YUV_420_888)
            // Large enough for a code on a screen across the desk, and small enough to look at several times a second.
            size = sizes.filter { it.width <= 1920 }.maxByOrNull { it.width * it.height } ?: sizes.last()
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    if (isFinishing || isDestroyed) return device.close()
                    camera = device
                    runCatching { look(device) }.onFailure { failed() }
                }

                override fun onDisconnected(device: CameraDevice) = stop()
                override fun onError(device: CameraDevice, error: Int) {
                    stop()
                    failed()
                }
            }, null)
        } catch (_: Exception) {
            failed()
        }
    }

    private fun facing(manager: CameraManager, id: String) = manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING)

    private fun failed() {
        words.text = "The camera didn’t start. Close other apps that use it, or enter the PC’s address instead."
    }

    @Suppress("DEPRECATION")
    private fun look(device: CameraDevice) {
        val screen = Surface(preview.surfaceTexture!!.apply { setDefaultBufferSize(size.width, size.height) })
        turn()
        val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2)
        pictures = reader
        reader.setOnImageAvailableListener({
            val image = it.acquireLatestImage() ?: return@setOnImageAvailableListener
            val plane = image.planes[0]
            val grey = ByteArray(plane.buffer.remaining()).also { bytes -> plane.buffer.get(bytes) }
            val length = plane.rowStride
            // The last row can be shorter than the others.
            val rows = minOf(image.height, (grey.size - image.width) / length + 1)
            image.close()
            QrCode.read(grey.copyOf(maxOf(grey.size, length * rows)), length, size.width, rows)?.let { text -> main { seen(text) } }
        }, worker)
        device.createCaptureSession(listOf(screen, reader.surface), object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) {
                if (camera !== device) return
                val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                    addTarget(screen)
                    addTarget(reader.surface)
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                }
                runCatching { session.setRepeatingRequest(request.build(), null, null) }.onFailure { failed() }
            }

            override fun onConfigureFailed(session: CameraCaptureSession) = failed()
        }, null)
    }

    /** The camera's picture lies on its side in an upright phone. It is turned and fills the view without being stretched. */
    @Suppress("DEPRECATION")
    private fun turn() {
        val w = preview.width.toFloat()
        val h = preview.height.toFloat()
        if (w == 0f || h == 0f) return
        val rotation = windowManager.defaultDisplay.rotation
        val upright = rotation == Surface.ROTATION_0 || rotation == Surface.ROTATION_180
        val picture = if (upright) RectF(0f, 0f, size.height.toFloat(), size.width.toFloat()) else RectF(0f, 0f, size.width.toFloat(), size.height.toFloat())
        val fill = maxOf(w / picture.width(), h / picture.height())
        val matrix = Matrix()
        matrix.setScale(picture.width() * fill / w, picture.height() * fill / h, w / 2, h / 2)
        if (!upright) {
            // On its side the view has already swapped the picture's edges.
            matrix.setScale(picture.height() * fill / w, picture.width() * fill / h, w / 2, h / 2)
            matrix.postRotate(if (rotation == Surface.ROTATION_90) -90f else 90f, w / 2, h / 2)
        }
        preview.setTransform(matrix)
    }

    private fun seen(text: String) {
        if (done) return
        if (PairingLink.parse(text) == null) {
            words.text = "This code isn’t from NewExplorer Companion. Its code is in Companion on your PC, in Settings under Connections."
            return
        }
        done = true
        setResult(RESULT_OK, Intent().putExtra(CODE, text))
        finish()
    }

    companion object {
        const val REQUEST = 7
        const val CODE = "code"
    }
}
