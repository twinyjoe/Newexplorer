package com.newexplorer.android

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.newexplorer.core.PairingLink

/** Two panes, or one at a time with tabs, and the bar of the running operation. */
class MainActivity : Activity() {
    private val actions by lazy { Actions(this) }
    private lateinit var root: LinearLayout
    private lateinit var panesBox: LinearLayout
    private lateinit var tabs: LinearLayout
    private lateinit var layoutButton: android.widget.ImageButton
    private lateinit var workBar: LinearLayout
    private lateinit var workTitle: TextView
    private lateinit var workLine: TextView
    private lateinit var workProgress: ProgressBar
    private lateinit var workPause: android.widget.ImageButton
    private lateinit var workStop: android.widget.ImageButton
    private lateinit var views: List<PaneView>
    private var question: AlertDialog? = null
    private var asked: Work.Question? = null
    private var hadAccess = false
    private var ticking = false

    override fun attachBaseContext(base: Context) = super.attachBaseContext(Settings.looked(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app.panes.forEach { it.hidden(app.settings.hidden) }
        root = column(this) {
            fitsSystemWindows = true
            addView(topBar())
            views = app.panes.map { PaneView(context, it, actions) }
            panesBox = LinearLayout(context)
            addView(panesBox, box(height = 0, weight = 1f))
            addView(workBar())
            tabs = row(context) {
                setBackgroundColor(context.color(R.color.canvas))
                setPadding(context.dp(6), 0, context.dp(6), context.dp(4))
            }
            addView(tabs)
        }
        setContentView(root)
        arrange()
        hadAccess = app.places.allowed
        if (savedInstanceState == null) take(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    private fun take(intent: Intent?) {
        val link = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.dataString ?: return
        intent.data = null
        val code = PairingLink.parse(link)
        if (code == null) tell(this, "This code can’t be used", "Scan the QR code in NewExplorer Companion on your PC, in Settings under Connections.")
        else actions.connections.found(app.panes[app.active], code)
    }

    private fun topBar() = row(this) {
        setPadding(context.dp(14), context.dp(2), context.dp(6), context.dp(2))
        addView(label(context, getString(R.string.app_name), 18f, bold = true).apply {
            setCompoundDrawables(context.icon(R.drawable.ic_panes, size = 22), null, null, null)
            compoundDrawablePadding = context.dp(10)
        }, box(0, weight = 1f))
        addView(iconButton(context, R.drawable.ic_link, "Connections") { actions.connections.show(app.panes[app.active]) })
        layoutButton = iconButton(context, R.drawable.ic_tabs, "Tabs") {
            app.settings.tabs = !app.settings.tabs
            arrange()
        }
        addView(layoutButton)
        addView(iconButton(context, R.drawable.ic_settings, "Settings") { actions.settings() })
    }

    /** The panes lie under each other on an upright phone and side by side on a turned one. */
    private fun arrange() {
        val one = app.settings.tabs
        val wide = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        panesBox.removeAllViews()
        panesBox.orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        val space = dp(6)
        views.forEachIndexed { index, view ->
            if (one && index != app.active) return@forEachIndexed
            val size = if (wide) box(0, FrameLayout.LayoutParams.MATCH_PARENT, 1f) else box(height = 0, weight = 1f)
            panesBox.addView(view, size.apply { setMargins(space, space / 2, space, space / 2) })
        }
        layoutButton.setImageDrawable(icon(if (one) R.drawable.ic_panes else R.drawable.ic_tabs))
        layoutButton.contentDescription = if (one) "Show two panes" else "Show tabs"
        tabs()
    }

    private fun tabs() {
        tabs.visibility = if (app.settings.tabs) View.VISIBLE else View.GONE
        if (!app.settings.tabs) return
        tabs.removeAllViews()
        app.panes.forEachIndexed { index, pane ->
            val open = index == app.active
            tabs.addView(label(this, "${pane.label}  ${pane.location.title()}", 14f, if (open) R.color.accent else R.color.quiet, open).oneLine().apply {
                gravity = Gravity.CENTER
                minHeight = dp(44)
                background = touchable(if (open) R.color.panel else 0)
                contentDescription = "Tab ${pane.label}, ${pane.location.title()}" + if (open) ", open" else ""
                setOnClickListener {
                    app.active = index
                    arrange()
                }
            }, box(0, weight = 1f).apply { setMargins(dp(3), 0, dp(3), 0) })
        }
    }

    fun activate(pane: Pane) {
        app.active = app.panes.indexOf(pane)
        // Its folder changes with this tap, so the tab gets the new name a moment later.
        if (app.settings.tabs) main { tabs() }
    }

    private fun workBar() = row(this) {
        workBar = this
        visibility = View.GONE
        setBackgroundColor(context.color(R.color.bar))
        setPadding(context.dp(14), context.dp(6), context.dp(6), context.dp(6))
        addView(column(context) {
            workTitle = label(context, "", 14f, bold = true).apply { maxLines = 3 }
            workProgress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
            workLine = label(context, "", 12f, R.color.quiet).oneLine()
            addView(workTitle)
            addView(workProgress, box(height = context.dp(14)))
            addView(workLine)
        }, box(0, weight = 1f))
        workPause = iconButton(context, R.drawable.ic_pause, "Pause") {
            app.work.running?.let { it.meter.pause(!it.meter.isPaused) }
            showWork()
        }
        workStop = iconButton(context, R.drawable.ic_close, "Cancel") {
            if (app.work.running == null) app.work.heard() else app.work.cancel()
            showWork()
        }
        addView(workPause)
        addView(workStop)
    }

    private fun showWork() {
        val running = app.work.running
        val message = app.work.message
        workBar.visibility = if (running == null && message == null) View.GONE else View.VISIBLE
        val busy = if (running == null) View.GONE else View.VISIBLE
        workProgress.visibility = busy
        workLine.visibility = busy
        workPause.visibility = busy
        workStop.contentDescription = if (running == null) "Close" else "Cancel"
        if (running == null) {
            workTitle.text = message
            return
        }
        workTitle.text = running.title
        workLine.text = listOf(running.line(), running.detail).filter { it.isNotEmpty() }.joinToString(" · ")
        workProgress.isIndeterminate = running.fraction == null && !running.meter.isPaused
        running.fraction?.let { workProgress.progress = (it * 1000).toInt() }
        workPause.setImageDrawable(icon(if (running.meter.isPaused) R.drawable.ic_play else R.drawable.ic_pause))
        workPause.contentDescription = if (running.meter.isPaused) "Resume" else "Pause"
        if (!ticking) {
            ticking = true
            tick()
        }
    }

    private fun tick() = later(400) {
        ticking = false
        if (app.work.watcher != null) showWork()
    }

    private fun work() {
        showWork()
        val next = app.work.question
        if (next === asked) return
        question?.dismiss()
        asked = next
        question = next?.let { actions.ask(it) }
    }

    override fun onResume() {
        super.onResume()
        app.work.watcher = ::work
        app.work.changed = { app.panes.forEach { it.load() } }
        app.cable.look()
        app.cable.offer = { actions.connections.access(it) }
        app.access.refresh(retry = true)
        // Android's page for access to all files gives no answer, so it is checked on the way back.
        val access = app.places.allowed
        if (access != hadAccess) {
            hadAccess = access
            if (access) for (pane in app.panes) if (pane.location.isHome) pane.load()
        }
        // Another app may have changed what is shown.
        if (app.work.running == null) app.panes.forEach { if (!it.location.isHome && it.loading == null && it.search.isEmpty()) it.load() }
        work()
    }

    override fun onPause() {
        app.work.watcher = null
        app.cable.offer = null
        super.onPause()
    }

    override fun onDestroy() {
        question?.dismiss()
        if (isFinishing) app.panes.forEach { it.view = null }
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        arrange()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == 1) app.panes.forEach { it.load() }
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        if (code == ScanActivity.REQUEST && result == RESULT_OK) data?.getStringExtra(ScanActivity.CODE)?.let { text ->
            PairingLink.parse(text)?.let { actions.connections.found(app.panes[app.active], it) }
        }
    }

    @Deprecated("Android's older way back, which works on every version this app runs on")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (!app.panes[app.active].goBack()) super.onBackPressed()
    }

    /** Asked with the first long copy, when it is plain what the notification is for. */
    fun askForNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }
    }

    fun hideKeyboard(view: View) {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(view.windowToken, 0)
        view.clearFocus()
    }
}
