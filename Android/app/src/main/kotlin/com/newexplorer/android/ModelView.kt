package com.newexplorer.android

import android.annotation.SuppressLint
import android.content.Context
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import com.newexplorer.core.Mesh
import com.newexplorer.core.Toolpath
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.sqrt

/** Where the eye is. One finger turns the model, two move it, a pinch zooms and a double tap fits it back. */
class Eye(bounds: FloatArray) {
    val middle = FloatArray(3) { (bounds[it] + bounds[it + 3]) / 2 }
    val radius = (sqrt((0..2).sumOf { val d = (bounds[it + 3] - bounds[it]).toDouble(); d * d }).toFloat() / 2).coerceAtLeast(1e-4f)
    @Volatile private var turn = START_TURN
    @Volatile private var tilt = START_TILT
    @Volatile private var zoom = 1f
    @Volatile private var moveX = 0f
    @Volatile private var moveY = 0f

    fun fit() {
        turn = START_TURN
        tilt = START_TILT
        zoom = 1f
        moveX = 0f
        moveY = 0f
    }

    fun look(turn: Float, tilt: Float) {
        this.turn = turn
        this.tilt = tilt
    }

    fun turn(dx: Float, dy: Float) {
        turn = (turn + dx * 0.4f) % 360
        tilt = (tilt + dy * 0.4f).coerceIn(-90f, 90f)
    }

    fun move(dx: Float, dy: Float, height: Int) {
        moveX += dx / height * 2.4f / zoom
        moveY -= dy / height * 2.4f / zoom
    }

    fun zoom(by: Float) {
        zoom = (zoom * by).coerceIn(0.2f, 60f)
    }

    /** From the model's own units to the screen. [view] gets the turn alone, for the light. */
    fun matrix(out: FloatArray, view: FloatArray, width: Int, height: Int) {
        val side = width.toFloat() / height
        // The model fills the shorter side.
        val half = 1.2f / zoom * maxOf(1f, 1f / side)
        val flat = FloatArray(16)
        Matrix.orthoM(flat, 0, -half * side, half * side, -half, half, -50f, 50f)
        Matrix.setIdentityM(view, 0)
        Matrix.rotateM(view, 0, tilt - 90f, 1f, 0f, 0f)
        Matrix.rotateM(view, 0, turn, 0f, 0f, 1f)
        val place = FloatArray(16)
        Matrix.setIdentityM(place, 0)
        Matrix.translateM(place, 0, moveX, moveY, 0f)
        val turned = FloatArray(16)
        Matrix.multiplyMM(turned, 0, place, 0, view, 0)
        Matrix.scaleM(turned, 0, 1 / radius, 1 / radius, 1 / radius)
        Matrix.translateM(turned, 0, -middle[0], -middle[1], -middle[2])
        Matrix.multiplyMM(out, 0, flat, 0, turned, 0)
    }

    private companion object {
        const val START_TURN = -30f
        const val START_TILT = 25f
    }
}

/** What the graphics chip draws. All its calls come from its own thread. */
private abstract class Scene(private val eye: Eye, private val ground: Int) : GLSurfaceView.Renderer {
    protected var program = 0
    protected val matrix = FloatArray(16)
    protected val view = FloatArray(16)
    private var width = 1
    private var height = 1

    protected abstract val shaders: Pair<String, String>
    protected abstract fun load()
    protected abstract fun draw()

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor((ground shr 16 and 255) / 255f, (ground shr 8 and 255) / 255f, (ground and 255) / 255f, 1f)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        fun shader(kind: Int, code: String) = GLES20.glCreateShader(kind).also {
            GLES20.glShaderSource(it, code)
            GLES20.glCompileShader(it)
            val state = IntArray(1)
            GLES20.glGetShaderiv(it, GLES20.GL_COMPILE_STATUS, state, 0)
            check(state[0] != 0) { GLES20.glGetShaderInfoLog(it) }
        }
        program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, shader(GLES20.GL_VERTEX_SHADER, shaders.first))
        GLES20.glAttachShader(program, shader(GLES20.GL_FRAGMENT_SHADER, shaders.second))
        GLES20.glLinkProgram(program)
        // Android throws the chip's memory away when the app leaves the screen, so it is filled again each time.
        load()
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = w
        height = h
        GLES20.glViewport(0, 0, w, h)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        GLES20.glUseProgram(program)
        eye.matrix(matrix, view, width, height)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "place"), 1, false, matrix, 0)
        draw()
    }

    protected fun buffer(bytes: ByteBuffer): Int {
        val name = IntArray(1)
        GLES20.glGenBuffers(1, name, 0)
        bytes.position(0)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, name[0])
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, bytes.limit(), bytes, GLES20.GL_STATIC_DRAW)
        return name[0]
    }
}

private class MeshScene(private val mesh: Mesh, eye: Eye, ground: Int) : Scene(eye, ground) {
    private val buffers = ArrayList<Pair<Int, Int>>()

    override val shaders = Pair(
        "uniform mat4 place; uniform mat4 turn; attribute vec3 spot; attribute vec3 side; varying vec3 facing;" +
            "void main() { gl_Position = place * vec4(spot, 1.0); facing = (turn * vec4(side, 0.0)).xyz; }",
        // Lit from both sides, because many files have some triangles the wrong way round.
        "precision mediump float; varying vec3 facing;" +
            "void main() { vec3 n = normalize(facing); float light = 0.35 + 0.5 * abs(dot(n, normalize(vec3(0.3, 0.5, 0.8)))) + 0.15 * abs(n.y);" +
            "gl_FragColor = vec4(vec3(0.62, 0.70, 0.80) * light * 1.15, 1.0); }",
    )

    /** In parts of 60 000 triangles, so no large piece of memory is needed twice. Each corner takes 16 bytes. */
    override fun load() {
        buffers.clear()
        val part = 60_000
        val corners = mesh.corners
        var from = 0
        while (from < mesh.triangles) {
            val count = minOf(part, mesh.triangles - from)
            val bytes = ByteBuffer.allocateDirect(count * 48).order(ByteOrder.nativeOrder())
            for (t in from until from + count) {
                val o = t * 9
                val ax = corners[o + 3] - corners[o]
                val ay = corners[o + 4] - corners[o + 1]
                val az = corners[o + 5] - corners[o + 2]
                val bx = corners[o + 6] - corners[o]
                val by = corners[o + 7] - corners[o + 1]
                val bz = corners[o + 8] - corners[o + 2]
                val nx = ay * bz - az * by
                val ny = az * bx - ax * bz
                val nz = ax * by - ay * bx
                val size = sqrt(nx * nx + ny * ny + nz * nz).let { if (it > 0) 127 / it else 0f }
                for (corner in 0..2) {
                    for (axis in 0..2) bytes.putFloat(corners[o + corner * 3 + axis])
                    bytes.put((nx * size).toInt().toByte()).put((ny * size).toInt().toByte()).put((nz * size).toInt().toByte()).put(0)
                }
            }
            buffers += buffer(bytes) to count * 3
            from += count
        }
    }

    override fun draw() {
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "turn"), 1, false, view, 0)
        val spot = GLES20.glGetAttribLocation(program, "spot")
        val side = GLES20.glGetAttribLocation(program, "side")
        GLES20.glEnableVertexAttribArray(spot)
        GLES20.glEnableVertexAttribArray(side)
        for ((name, count) in buffers) {
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, name)
            GLES20.glVertexAttribPointer(spot, 3, GLES20.GL_FLOAT, false, 16, 0)
            GLES20.glVertexAttribPointer(side, 3, GLES20.GL_BYTE, true, 16, 12)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, count)
        }
    }
}

private class PathScene(private val path: Toolpath, eye: Eye, ground: Int, private val low: Float, private val high: Float) : Scene(eye, ground) {
    @Volatile var layer = path.layers.size - 1
    @Volatile var travel = false
    private val parts = ArrayList<Triple<Int, Int, Int>>()
    private val travelParts = ArrayList<Triple<Int, Int, Int>>()

    override val shaders = Pair(
        "uniform mat4 place; uniform vec2 heights; attribute vec3 spot; varying float high;" +
            "void main() { gl_Position = place * vec4(spot, 1.0); high = clamp((spot.z - heights.x) * heights.y, 0.0, 1.0); }",
        "precision mediump float; uniform vec4 tint; varying float high;" +
            "void main() { vec3 c = mix(vec3(0.10, 0.45, 0.90), vec3(0.98, 0.55, 0.12), high); gl_FragColor = vec4(mix(c, tint.rgb, tint.a), 1.0); }",
    )

    override fun load() {
        load(path.lines, parts)
        load(path.travel, travelParts)
    }

    /** [out] gets the buffer, the number of its first move, and how many it holds. */
    private fun load(moves: FloatArray, out: ArrayList<Triple<Int, Int, Int>>) {
        out.clear()
        val part = 100_000
        var from = 0
        while (from < moves.size / 6) {
            val count = minOf(part, moves.size / 6 - from)
            val bytes = ByteBuffer.allocateDirect(count * 24).order(ByteOrder.nativeOrder())
            bytes.asFloatBuffer().put(moves, from * 6, count * 6)
            out += Triple(buffer(bytes), from, count)
            from += count
        }
    }

    override fun draw() {
        GLES20.glLineWidth(2f)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(program, "heights"), low, if (high > low) 1 / (high - low) else 0f)
        val tint = GLES20.glGetUniformLocation(program, "tint")
        val now = path.layers.getOrNull(layer) ?: return
        val start = path.layers.getOrNull(layer - 1)?.linesEnd ?: 0
        GLES20.glUniform4f(tint, 0f, 0f, 0f, 0f)
        draw(parts, 0, start)
        // The layer that was reached stands out from the ones below it.
        if (layer < path.layers.size - 1) GLES20.glUniform4f(tint, 0.85f, 0.1f, 0.2f, 1f)
        draw(parts, start, now.linesEnd)
        if (travel) {
            GLES20.glUniform4f(tint, 0.55f, 0.6f, 0.65f, 1f)
            draw(travelParts, 0, now.travelEnd)
        }
    }

    private fun draw(parts: List<Triple<Int, Int, Int>>, from: Int, to: Int) {
        val spot = GLES20.glGetAttribLocation(program, "spot")
        GLES20.glEnableVertexAttribArray(spot)
        for ((name, first, count) in parts) {
            val a = maxOf(from, first)
            val b = minOf(to, first + count)
            if (a >= b) continue
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, name)
            GLES20.glVertexAttribPointer(spot, 3, GLES20.GL_FLOAT, false, 12, 0)
            GLES20.glDrawArrays(GLES20.GL_LINES, (a - first) * 2, (b - a) * 2)
        }
    }
}

/** A 3D model or a toolpath that can be turned. */
@SuppressLint("ViewConstructor")
class ModelView private constructor(context: Context, bounds: FloatArray, scene: (Eye, Int) -> Scene) : GLSurfaceView(context) {
    constructor(context: Context, mesh: Mesh) : this(context, mesh.bounds, { eye, ground -> MeshScene(mesh, eye, ground) })
    constructor(context: Context, path: Toolpath) : this(context, bounds(path), { eye, ground -> bounds(path).let { PathScene(path, eye, ground, it[2], it[5]) } })

    private val eye = Eye(bounds)
    private val scene = scene(eye, context.color(R.color.panel))
    private var lastX = 0f
    private var lastY = 0f
    private var fingers = 0
    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            eye.zoom(d.scaleFactor)
            requestRender()
            return true
        }
    })
    private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            eye.fit()
            requestRender()
            return true
        }
    })

    init {
        setEGLContextClientVersion(2)
        setEGLConfigChooser(8, 8, 8, 0, 16, 0)
        setRenderer(this.scene)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    fun look(turn: Float, tilt: Float) {
        eye.fit()
        eye.look(turn, tilt)
        requestRender()
    }

    fun layer(index: Int) {
        (scene as? PathScene)?.layer = index
        requestRender()
    }

    fun travel(show: Boolean) {
        (scene as? PathScene)?.travel = show
        requestRender()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        pinch.onTouchEvent(event)
        taps.onTouchEvent(event)
        val count = event.pointerCount
        val x = (0 until count).sumOf { event.getX(it).toDouble() }.toFloat() / count
        val y = (0 until count).sumOf { event.getY(it).toDouble() }.toFloat() / count
        // The middle jumps when a finger comes or goes. That isn't a move.
        if (event.actionMasked == MotionEvent.ACTION_MOVE && count == fingers) {
            if (count == 1) eye.turn(x - lastX, y - lastY) else eye.move(x - lastX, y - lastY, height)
            requestRender()
        }
        fingers = if (event.actionMasked == MotionEvent.ACTION_POINTER_UP) 0 else count
        lastX = x
        lastY = y
        return true
    }

    private companion object {
        fun bounds(path: Toolpath) = Mesh(path.lines).bounds
    }
}
