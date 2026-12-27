package com.newexplorer.android

import android.content.Context
import android.view.View
import android.widget.FrameLayout

/** Holds the page that is shown, and leads to the one beside it: under a finger, or by a button. */
class Leaf(context: Context) : FrameLayout(context) {
    var page = FrameLayout(context)
        private set
    private var beside: FrameLayout? = null
    private var side = 0
    private var run: Motion.Run? = null
    private var moved = 0f

    /** Makes the page that lies one to the right (1) or to the left (-1). Null when there is none. */
    var neighbour: ((Int) -> FrameLayout?)? = null

    /** Told as soon as it is sure that the page turns. [page] is the new one then. */
    var turned: ((Int) -> Unit)? = null

    init {
        addView(page)
    }

    private val step get() = width + context.dp(16).toFloat()

    /** The finger has moved the page by [way] since it began. */
    fun drag(way: Float) {
        run?.finish()
        val to = if (way < 0) 1 else -1
        if (to != side || beside == null) {
            beside?.let(::removeView)
            side = to
            beside = neighbour?.invoke(to)?.also { addView(it) }
        }
        // At the first and the last file the page gives way, but only a little.
        moved = if (beside == null) way * 0.28f else way.coerceIn(-step, step)
        page.translationX = moved
        beside?.translationX = moved + side * step
    }

    /** The finger let go, still moving at [speed] pixels a second. */
    fun release(speed: Float) {
        val next = beside
        val quick = context.dp(420)
        val goes = next != null && speed * side < quick && (speed * side < -quick || Math.abs(moved) > width * 0.4f)
        if (goes) return go(side, next!!, moved, speed)
        val old = page
        run = Motion.run(Motion.travel, moved, 0f, speed, end = {
            run = null
            beside?.let(::removeView)
            beside = null
            old.translationX = 0f
        }) {
            old.translationX = it
            beside?.translationX = it + side * step
        }
        moved = 0f
    }

    /** Turns to the next page without a finger. It is empty, and the caller fills it. */
    fun turn(by: Int) {
        run?.finish()
        val next = FrameLayout(context)
        addView(next)
        go(by, next, 0f, 0f)
    }

    private fun go(by: Int, next: FrameLayout, from: Float, speed: Float) {
        val old = page
        page = next
        beside = null
        moved = 0f
        turned?.invoke(by)
        run = Motion.run(Motion.travel, from, -by * step, speed, end = {
            run = null
            next.translationX = 0f
            removeView(old)
        }) {
            old.translationX = it
            next.translationX = it + by * step
        }
    }

    /** Ends what is moving, as when the screen closes. */
    fun rest() {
        run?.finish()
    }

    override fun onDetachedFromWindow() {
        rest()
        super.onDetachedFromWindow()
    }
}
