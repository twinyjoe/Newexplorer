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
import android.view.Window
import android.view.WindowInsetsController
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.newexplorer.core.PairingLink

/** A page of the app: the landscape from edge to edge, and on it a column that keeps clear of Android's own bars. */
fun Activity.screen(inked: (Glass.Ground) -> Unit = {}, build: LinearLayout.() -> Unit): Page {
    // The older flags, because they work the same on every version this app runs on.
    @Suppress("DEPRECATION")
    window.decorView.systemUiVisibility = window.decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
        View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
    Glass.stale()
    return Page(this, inked).apply {
        background = Glass.Backdrop(context)
        addView(column(context) {
            fitsSystemWindows = true
            clipChildren = false
            build()
        })
    }
}

/** The ground of a page. It tells what stands directly on the background which ink suits it there. */
class Page(private val activity: Activity, private val inked: (Glass.Ground) -> Unit) : FrameLayout(activity) {
    fun ink() {
        if (width == 0 || height == 0) return
        val ground = Glass.ground(context, width, height)
        ink(activity.window, ground)
        inked(ground)
    }

    /** Android's clock and buttons are dark on a bright ground. */
    fun ink(window: Window, ground: Glass.Ground = Glass.ground(context, width, height)) {
        @Suppress("DEPRECATION")
        fun flag(on: Boolean, flag: Int) = window.decorView.run { systemUiVisibility = if (on) systemUiVisibility or flag else systemUiVisibility and flag.inv() }
        @Suppress("DEPRECATION")
        flag(!ground.top.bright, View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR)
        @Suppress("DEPRECATION")
        flag(!ground.foot.bright, View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR)
        if (Build.VERSION.SDK_INT >= 30) window.insetsController?.setSystemBarsAppearance(
            (if (ground.top.bright) 0 else WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS) or
                (if (ground.foot.bright) 0 else WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS),
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) {
        super.onSizeChanged(w, h, oldW, oldH)
        ink()
    }
}

/** How the next page comes and this one goes, in the place of the phone's own way. */
@Suppress("DEPRECATION")
fun Activity.glide(comes: Int, goes: Int) = overridePendingTransition(comes, goes)

/** The two tabs, with a drop of glass that flows to the open one. */
class Tabs(context: Context, tap: (Int) -> Unit) : FrameLayout(context) {
    private val glass = GlassBar(context)
    private val drop = View(context)
    private val names = List(2) { index ->
        label(context, "", 14f).oneLine().apply {
            gravity = Gravity.CENTER
            minHeight = context.dp(48)
            setPadding(context.dp(14), 0, context.dp(14), 0)
            setOnClickListener { tap(index) }
            Motion.press(this, 0.95f)
        }
    }
    private var open = 0
    private var place = 0f
    private var run: Motion.Run? = null

    init {
        drop.background = context.touchable(R.color.blob, 20)
        glass.addView(FrameLayout(context).apply {
            addView(drop, LayoutParams(0, context.dp(40), Gravity.CENTER_VERTICAL))
            addView(row(context) { names.forEach { addView(it, box(0, weight = 1f)) } }, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(48)))
            addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ -> if (right - left != oldRight - oldLeft) post { flow(place) } }
        }, box(height = context.dp(48)))
        addView(glass)
        clipChildren = false
    }

    fun show(titles: List<Pair<String, String>>, active: Int, move: Boolean) {
        titles.forEachIndexed { index, (letter, title) ->
            val chosen = index == active
            names[index].apply {
                val words = "$letter  $title"
                if (text.toString() != words) text = words
                setTextColor(context.color(if (chosen) R.color.on_blob else R.color.quiet))
                typeface = if (chosen) android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL) else android.graphics.Typeface.DEFAULT
                contentDescription = "Tab $letter, $title" + if (chosen) ", open" else ""
            }
        }
        if (active == open && place == active.toFloat()) return
        if (active == open && run != null) return
        open = active
        run?.stop()
        if (move && isLaidOut) run = Motion.run(Motion.lively, place, active.toFloat(), end = { run = null }, step = ::flow) else flow(active.toFloat())
    }

    /** On its way the drop is drawn out, and it gathers again where it stops. */
    private fun flow(to: Float) {
        place = to
        val room = (drop.parent as View).width
        if (room == 0) return
        val half = room / 2f
        val edge = context.dp(4)
        if (drop.layoutParams.width != (half - 2 * edge).toInt()) drop.layoutParams = drop.layoutParams.apply { width = (half - 2 * edge).toInt() }
        val mirrored = layoutDirection == View.LAYOUT_DIRECTION_RTL
        drop.translationX = (if (mirrored) -1 else 1) * (to * half + edge)
        val between = 1 - Math.abs(2 * (to.coerceIn(0f, 1f) - 0.5f))
        drop.scaleX = 1 + 0.16f * between
        drop.scaleY = 1 - 0.10f * between
    }
}

/** Two panes, or one at a time with tabs, and the bar of the running operation. */
class MainActivity : Activity() {
    private val actions by lazy { Actions(this) }
    private lateinit var panes: Panes
    private lateinit var name: TextView
    private lateinit var tabs: Tabs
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
    private val pace = Pace(this)
    lateinit var menu: SideMenu
        private set

    override fun attachBaseContext(base: Context) = super.attachBaseContext(Settings.looked(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app.panes.forEach { it.hidden(app.settings.hidden) }
        val page = screen(::ink) {
            addView(topBar())
            views = app.panes.map { PaneView(context, it, actions) }
            panes = Panes(context, views[0], views[1])
            addView(panes, box(height = 0, weight = 1f).apply { setMargins(dp(6), dp(4), dp(6), dp(6)) })
            addView(workBar(), box().apply { setMargins(dp(6), 0, dp(6), dp(6)) })
            tabs = Tabs(context) { index ->
                app.active = index
                arrange()
            }
            addView(tabs, box().apply { setMargins(dp(6), 0, dp(6), dp(6)) })
        }
        menu = SideMenu(this, actions)
        page.addView(menu)
        setContentView(page)
        arrange(move = false)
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

    /** The name of the app stands on the background itself. */
    private fun ink(ground: Glass.Ground) {
        name.setTextColor(ground.top.color)
        name.compoundDrawables[0]?.setTint(ground.top.color)
    }

    private fun topBar() = row(this) {
        setPadding(context.dp(14), context.dp(4), context.dp(6), context.dp(4))
        clipToPadding = false
        name = label(context, getString(R.string.app_name), 20f, bold = true).apply {
            setCompoundDrawables(context.icon(R.drawable.ic_panes, color = R.color.words, size = 22), null, null, null)
            compoundDrawablePadding = context.dp(10)
        }
        addView(name, box(0, weight = 1f))
        addView(GlassBar(context, corner = 22).apply { buttons() }, box(LinearLayout.LayoutParams.WRAP_CONTENT, context.dp(44)))
    }

    private fun LinearLayout.buttons() {
        addView(iconButton(context, R.drawable.ic_link, "Connections") { actions.connections.show(app.panes[app.active]) })
        layoutButton = iconButton(context, R.drawable.ic_tabs, "Tabs") {
            app.settings.tabs = !app.settings.tabs
            arrange()
        }
        addView(layoutButton)
        addView(iconButton(context, R.drawable.ic_settings, "Settings") { actions.settings() })
    }

    /** The panes lie under each other on an upright phone and side by side on a turned one. */
    private fun arrange(move: Boolean = true) {
        val one = app.settings.tabs
        panes.beside = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        panes.show(!one, app.active, move)
        views.forEach { it.alone = one }
        val says = if (one) "Show two panes" else "Show tabs"
        if (layoutButton.contentDescription != says) {
            layoutButton.setImageDrawable(icon(if (one) R.drawable.ic_panes else R.drawable.ic_tabs))
            layoutButton.contentDescription = says
        }
        tabs(move)
    }

    private fun tabs(move: Boolean = true) {
        if (move) Motion.reveal(tabs, app.settings.tabs) else tabs.visibility = if (app.settings.tabs) View.VISIBLE else View.GONE
        if (app.settings.tabs) tabs.show(app.panes.map { it.label to if (it.location.isHome) "Home" else it.location.title() }, app.active, move)
    }

    fun activate(pane: Pane) {
        app.active = app.panes.indexOf(pane)
        moved()
    }

    /** A pane went somewhere, also by a way back. Its tab gets the new name a moment later, when the pane is there. */
    fun moved() {
        if (app.settings.tabs) main { if (!isDestroyed) tabs() }
    }

    private fun workBar() = GlassBar(this).apply {
        workBar = this
        visibility = View.GONE
        setPadding(context.dp(16), context.dp(8), context.dp(6), context.dp(8))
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
        val shown = running != null || message != null
        if (!shown) return Motion.reveal(workBar, false)
        val busy = if (running == null) View.GONE else View.VISIBLE
        workProgress.visibility = busy
        workLine.visibility = busy
        workPause.visibility = busy
        workStop.contentDescription = if (running == null) "Close" else "Cancel"
        if (running == null) {
            workTitle.text = message
            return Motion.reveal(workBar, true)
        }
        workTitle.text = running.title
        workLine.text = listOf(running.line(), running.detail).filter { it.isNotEmpty() }.joinToString(" · ")
        workProgress.isIndeterminate = running.fraction == null && !running.meter.isPaused
        running.fraction?.let { workProgress.progress = (it * 1000).toInt() }
        workPause.setImageDrawable(icon(if (running.meter.isPaused) R.drawable.ic_play else R.drawable.ic_pause))
        workPause.contentDescription = if (running.meter.isPaused) "Resume" else "Pause"
        Motion.reveal(workBar, true)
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

    override fun onStart() {
        super.onStart()
        pace.start()
    }

    override fun onStop() {
        pace.stop()
        super.onStop()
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
        actions.backgrounds.close()
        views.forEach { it.keep() }
        if (isFinishing) app.panes.forEach { it.view = null }
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        arrange(move = false)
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
        if (code == Backgrounds.REQUEST && result == RESULT_OK) data?.data?.let(actions.backgrounds::take)
    }

    @Deprecated("Android's older way back, which works on every version this app runs on")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (menu.isOpen) return menu.close()
        if (!app.panes[app.active].goBack()) super.onBackPressed()
    }

    /** Asked with the first long copy, when it is plain what the notification is for. */
    fun askForNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }
    }

    fun showKeyboard(view: View) {
        getSystemService(InputMethodManager::class.java).showSoftInput(view, 0)
    }

    fun hideKeyboard(view: View) {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(view.windowToken, 0)
        view.clearFocus()
    }
}
