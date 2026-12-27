package com.newexplorer.android

import android.content.Context
import android.view.View
import android.view.ViewGroup

/**
 * Holds the two panes. They lie under each other, or beside each other on a turned phone, or one fills all the room while the other
 * waits at its side. Going from one to the other moves them there.
 */
class Panes(context: Context, private val a: View, private val b: View) : ViewGroup(context) {
    /** 1 with both panes, 0 with one. */
    private var split = 1f
    /** Which pane is shown while there is one: 0 the first, 1 the second. */
    private var turn = 0f
    private var splitting: Motion.Run? = null
    private var turning: Motion.Run? = null

    var beside = false
        set(value) {
            field = value
            requestLayout()
        }

    init {
        clipChildren = false
        addView(a)
        addView(b)
    }

    fun show(both: Boolean, active: Int, move: Boolean) {
        val goal = if (both) 1f else 0f
        val at = active.toFloat()
        if (!move) {
            splitting?.stop()
            turning?.stop()
            split = goal
            turn = at
            place()
            return
        }
        if (split != goal || splitting != null) {
            // With both on the screen nobody sees which one is active, so it is just set.
            if (split == 1f) turn = at
            splitting?.stop()
            splitting = Motion.run(Motion.travel, split, goal, end = { splitting = null; place() }) {
                split = it.coerceIn(0f, 1f)
                place()
            }
        }
        if (turn != at && split != 1f) {
            turning?.stop()
            turning = Motion.run(Motion.travel, turn, at, end = { turning = null; slide() }) {
                turn = it
                slide()
            }
        } else if (split == 1f) turn = at
    }

    private fun place() {
        slide()
        requestLayout()
    }

    /** The way between the tabs costs no layout. */
    private fun slide() {
        val gap = context.dp(12)
        val aside = 1 - split
        val mirrored = if (layoutDirection == LAYOUT_DIRECTION_RTL) -1 else 1
        for ((view, own) in listOf(a to 0f, b to 1f)) {
            // While the screen splits, the second one grows out of the edge. It comes from the side only when there is one pane.
            view.translationX = if (split > 0f) 0f else (own - turn) * (width + gap) * aside * mirrored
            val active = Math.round(turn).toFloat() == own
            view.alpha = if (active || split == 0f) 1f else (split * 2).coerceIn(0f, 1f)
            view.visibility = if (split > 0f || turning != null && Math.abs(own - turn) < 1f || active) View.VISIBLE else View.INVISIBLE
        }
    }

    override fun onMeasure(wide: Int, high: Int) {
        val w = MeasureSpec.getSize(wide)
        val h = MeasureSpec.getSize(high)
        setMeasuredDimension(w, h)
        if (split == 0f) {
            // Both have the whole room, so the one that waits is ready to slide in.
            for (view in listOf(a, b)) view.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
            return
        }
        val gap = context.dp(8)
        val room = (if (beside) w else h) - gap * split
        val other = room * split / (1 + split)
        val first = if (Math.round(turn) == 0) room - other else other
        for ((view, size) in listOf(a to first, b to room - first)) {
            val exact = MeasureSpec.makeMeasureSpec(Math.round(size).coerceAtLeast(0), MeasureSpec.EXACTLY)
            if (beside) view.measure(exact, MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
            else view.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), exact)
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, bottom: Int) {
        val w = r - l
        val h = bottom - t
        val mirrored = layoutDirection == LAYOUT_DIRECTION_RTL
        if (split == 0f) {
            a.layout(0, 0, w, h)
            b.layout(0, 0, w, h)
        } else if (beside) {
            val (left, right) = if (mirrored) b to a else a to b
            left.layout(0, 0, left.measuredWidth, h)
            right.layout(w - right.measuredWidth, 0, w, h)
        } else {
            a.layout(0, 0, w, a.measuredHeight)
            b.layout(0, h - b.measuredHeight, w, h)
        }
        if (changed) slide()
    }
}
