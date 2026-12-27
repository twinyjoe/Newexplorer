package com.newexplorer.android

import android.app.Activity
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.FrameMetrics
import android.view.Window

/** Keeps the app in step with the screen: as fast as the screen can show, and with simpler glass where the live one is too much. */
class Pace(private val activity: Activity) {
    private val late = Late()
    private val watcher = Window.OnFrameMetricsAvailableListener { _, frame, _ -> if (Build.VERSION.SDK_INT >= 31) look(frame) }

    /** Many phones show other apps at 60 pictures a second though they can do more, unless an app asks. */
    fun start() {
        @Suppress("DEPRECATION")
        val screen = activity.windowManager.defaultDisplay
        val now = screen.mode
        val best = screen.supportedModes.filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }.maxByOrNull { it.refreshRate }
        if (best != null && best.modeId != now.modeId) activity.window.attributes = activity.window.attributes.apply { preferredDisplayModeId = best.modeId }
        if (Glass.level(activity) == Glass.Level.LIVE) activity.window.addOnFrameMetricsAvailableListener(watcher, Handler(Looper.getMainLooper()))
    }

    fun stop() {
        // It isn't there when the glass wasn't live at the start.
        runCatching { activity.window.removeOnFrameMetricsAvailableListener(watcher) }
    }

    @android.annotation.TargetApi(31)
    private fun look(frame: FrameMetrics) {
        val chip = frame.getMetric(FrameMetrics.GPU_DURATION)
        val room = frame.getMetric(FrameMetrics.DEADLINE)
        if (frame.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L || chip <= 0 || room <= 0) return
        if (!late.add(chip > room)) return
        activity.app.settings.slowGlass = true
        stop()
        activity.window.decorView.let(::again)
    }

    private fun again(view: android.view.View) {
        view.invalidate()
        if (view is android.view.ViewGroup) for (i in 0 until view.childCount) again(view.getChildAt(i))
    }

    /** Says yes once a third of the last 180 pictures came too late, so one slow moment changes nothing. */
    class Late {
        private val last = BooleanArray(180)
        private var count = 0
        private var sum = 0

        fun add(late: Boolean): Boolean {
            val at = count % last.size
            if (count >= last.size && last[at]) sum--
            last[at] = late
            if (late) sum++
            count++
            return count >= last.size && sum * 3 >= last.size
        }
    }
}
