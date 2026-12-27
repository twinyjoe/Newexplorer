package com.newexplorer.android

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.StateListAnimator
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.view.View
import android.view.ViewGroup
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The one way things move in this app. Everything follows a spring, as in the iPhone app (`Motion` in App/Seaglass.swift).
 * When the person has turned animations off in Android, everything is at its place at once.
 */
object Motion {
    val on: Boolean get() = ValueAnimator.areAnimatorsEnabled()

    /** @param response how long one swing would take, in seconds. @param damping 1 comes to rest without passing its goal. */
    class Spring(response: Float, private val damping: Float) : TimeInterpolator {
        private val pull = 2 * PI / response
        private val loss = damping * pull
        private val swing = pull * sqrt(maxOf(1e-6, 1.0 - damping * damping))

        /** Until less than a thousandth of the way is left. */
        val millis: Long = (-ln(0.001) / loss * 1000).toLong()

        /** How much of [distance] is left after [seconds], for something that already had [speed] a second towards its goal. */
        fun left(distance: Float, speed: Float, seconds: Float): Float {
            val push = (loss * distance - speed) / swing
            return (exp(-loss * seconds) * (distance * cos(swing * seconds) + push * sin(swing * seconds))).toFloat()
        }

        override fun getInterpolation(part: Float): Float = if (part >= 1f) 1f else 1f - left(1f, 0f, part * millis / 1000f)
    }

    /** Folders, pages, panes. */
    val travel = Spring(0.40f, 0.95f)
    /** Ticks, bars, rows that make room. */
    val quick = Spring(0.30f, 0.92f)
    /** Small things that may swing past their place a little. */
    val lively = Spring(0.42f, 0.70f)

    /** Something that is moving. [finish] puts it at its goal at once, [stop] leaves it where it is. */
    class Run internal constructor(private val animator: ValueAnimator) {
        internal var stopped = false
        fun finish() = animator.end()
        fun stop() {
            stopped = true
            animator.cancel()
        }
    }

    /** Calls [step] with every place between [from] and [to]. [speed] is a second's way of a finger that just let go. */
    fun run(spring: Spring, from: Float = 0f, to: Float = 1f, speed: Float = 0f, end: () -> Unit = {}, step: (Float) -> Unit): Run? {
        if (!on || from == to && speed == 0f) {
            step(to)
            end()
            return null
        }
        val animator = ValueAnimator.ofFloat(0f, 1f)
        val run = Run(animator)
        animator.duration = spring.millis
        animator.interpolator = null
        animator.addUpdateListener {
            val part = it.animatedFraction
            step(if (part >= 1f) to else to - spring.left(to - from, speed, part * spring.millis / 1000f))
        }
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (!run.stopped) end()
            }
        })
        step(from)
        animator.start()
        return run
    }

    /** A view of a column that comes and goes by making room, so nothing under it jumps. */
    fun reveal(view: View, show: Boolean) {
        val before = view.getTag(R.id.reveal) as? Reveal
        if (before == null && show == (view.visibility == View.VISIBLE) || before?.show == show) return
        before?.run?.stop()
        val parent = view.parent as? View
        if (!on || parent == null || parent.width == 0) return settle(view, show)
        val from = if (view.visibility == View.VISIBLE) view.height else 0
        view.visibility = View.VISIBLE
        val margins = view.layoutParams as ViewGroup.MarginLayoutParams
        val room = parent.width - parent.paddingLeft - parent.paddingRight - margins.leftMargin - margins.rightMargin
        view.measure(View.MeasureSpec.makeMeasureSpec(room, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val full = view.measuredHeight.coerceAtLeast(1)
        val state = Reveal(show)
        view.setTag(R.id.reveal, state)
        state.run = run(quick, from.toFloat(), if (show) full.toFloat() else 0f, end = { settle(view, show) }) {
            view.layoutParams = view.layoutParams.apply { height = it.toInt().coerceAtLeast(1) }
            view.alpha = (it / full).coerceIn(0f, 1f)
        }
    }

    private fun settle(view: View, show: Boolean) {
        view.setTag(R.id.reveal, null)
        view.alpha = 1f
        view.visibility = if (show) View.VISIBLE else View.GONE
        view.layoutParams = view.layoutParams.apply { height = ViewGroup.LayoutParams.WRAP_CONTENT }
    }

    private class Reveal(val show: Boolean) {
        var run: Run? = null
    }

    /** A button gives way under the finger and springs back. */
    fun press(view: View, to: Float = 0.9f) {
        fun scale(value: Float, time: Long, curve: TimeInterpolator) = AnimatorSet().apply {
            playTogether(ObjectAnimator.ofFloat(view, View.SCALE_X, value), ObjectAnimator.ofFloat(view, View.SCALE_Y, value))
            duration = time
            interpolator = curve
        }
        view.stateListAnimator = StateListAnimator().apply {
            addState(intArrayOf(android.R.attr.state_pressed, android.R.attr.state_enabled), scale(to, 90, android.view.animation.DecelerateInterpolator()))
            addState(intArrayOf(), scale(1f, lively.millis, lively))
        }
    }
}
