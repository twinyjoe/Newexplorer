package com.newexplorer.android

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** The few building blocks that every screen uses, so colors and sizes are decided in one place. */

fun Context.dp(value: Int): Int = Math.round(value * resources.displayMetrics.density)
fun Context.color(id: Int): Int = getColor(id)

fun Context.icon(id: Int, color: Int = R.color.accent, size: Int = 24): Drawable =
    getDrawable(id)!!.mutate().apply {
        setTint(getColor(color))
        setBounds(0, 0, dp(size), dp(size))
    }

/** A ground that shows a touch. */
fun Context.touchable(fill: Int = 0, corner: Int = 10): Drawable {
    fun shape(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(corner).toFloat()
    }
    return RippleDrawable(ColorStateList.valueOf(color(R.color.pressed)), if (fill == 0) null else shape(color(fill)), shape(-1))
}

fun column(context: Context, build: LinearLayout.() -> Unit = {}) = LinearLayout(context).apply {
    orientation = LinearLayout.VERTICAL
    build()
}

fun row(context: Context, build: LinearLayout.() -> Unit = {}) = LinearLayout(context).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    build()
}

fun box(width: Int = MATCH_PARENT, height: Int = WRAP_CONTENT, weight: Float = 0f) = LinearLayout.LayoutParams(width, height, weight)

fun label(context: Context, text: CharSequence, size: Float = 16f, color: Int = R.color.words, bold: Boolean = false) = TextView(context).apply {
    this.text = text
    textSize = size
    setTextColor(context.color(color))
    if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
}

fun TextView.oneLine(where: TextUtils.TruncateAt = TextUtils.TruncateAt.MIDDLE) = apply {
    isSingleLine = true
    ellipsize = where
}

/** A picture that is a button. [says] is what a screen reader reads out, so it always has words. */
fun iconButton(context: Context, icon: Int, says: String, color: Int = R.color.accent, tap: (View) -> Unit) = ImageButton(context).apply {
    setImageDrawable(context.icon(icon, color))
    background = context.touchable(corner = 22)
    Motion.press(this, 0.86f)
    contentDescription = says
    tooltipText = says
    val space = context.dp(10)
    setPadding(space, space, space, space)
    scaleType = ImageView.ScaleType.CENTER_INSIDE
    layoutParams = box(context.dp(44), context.dp(44))
    setOnClickListener(tap)
}

/** A button of the bars: a picture with its word. */
fun wordButton(context: Context, icon: Int, word: String, color: Int = R.color.accent, tap: (View) -> Unit) = TextView(context).apply {
    text = word
    textSize = 15f
    setTextColor(context.color(color))
    setCompoundDrawables(context.icon(icon, color, 20), null, null, null)
    compoundDrawablePadding = context.dp(6)
    gravity = Gravity.CENTER_VERTICAL
    background = context.touchable(corner = 22)
    Motion.press(this)
    setPadding(context.dp(10), 0, context.dp(10), 0)
    minHeight = context.dp(44)
    isSingleLine = true
    setOnClickListener(tap)
}

/** Draws a view and everything in it once more. */
fun View.redraw() {
    invalidate()
    if (this is ViewGroup) for (i in 0 until childCount) getChildAt(i).redraw()
}

fun View.on(enabled: Boolean) {
    val goal = if (enabled) 1f else 0.35f
    if (isEnabled == enabled && alpha == goal) return
    val seen = isEnabled != enabled && isLaidOut && Motion.on
    isEnabled = enabled
    if (seen) animate().alpha(goal).duration = 160 else alpha = goal
}

fun line(context: Context) = View(context).apply {
    setBackgroundColor(context.color(R.color.hairline))
    layoutParams = box(height = maxOf(1, context.dp(1) / 2))
}

fun field(context: Context, hint: String, text: String = "", type: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) =
    EditText(context).apply {
        this.hint = hint
        contentDescription = hint
        inputType = type
        setText(text)
        setSelection(this.text.length)
        textSize = 16f
        minHeight = context.dp(48)
    }

const val SECRET = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD

fun check(context: Context, words: String, on: Boolean, changed: (Boolean) -> Unit) = CheckBox(context).apply {
    text = words
    textSize = 15f
    isChecked = on
    minHeight = context.dp(44)
    setOnCheckedChangeListener { _, now -> changed(now) }
}

/** A page of a dialog, with room at its sides. */
fun page(context: Context, build: LinearLayout.() -> Unit) = ScrollView(context).apply {
    addView(column(context) {
        setPadding(context.dp(24), context.dp(8), context.dp(24), context.dp(4))
        build()
    })
}

fun dialog(context: Context, title: String, message: CharSequence? = null, view: View? = null, build: AlertDialog.Builder.() -> Unit): AlertDialog =
    AlertDialog.Builder(context).setTitle(title).apply {
        if (message != null) setMessage(message)
        if (view != null) setView(view)
        build()
    }.create().also { it.glass(menu = false) }

/** Shows a dialog on a sheet of glass. A menu lies at the foot of the screen, where a thumb reaches it. */
fun AlertDialog.glass(menu: Boolean, dim: Float = 0.32f): Glass.Sheet {
    val window = window!!
    val screen = generateSequence(context) { (it as? android.content.ContextWrapper)?.baseContext }.firstNotNullOfOrNull { it as? Activity }
    val space = context.dp(if (menu) 8 else 20)
    val sheet = Glass.Sheet(window.decorView, space, context.dp(if (menu) 30 else 26).toFloat())
    window.setBackgroundDrawable(sheet)
    if (dim == 0f) window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND) else window.setDimAmount(dim)
    window.setWindowAnimations(if (menu) R.style.Motion_Menu else R.style.Motion_Question)
    if (menu) window.setGravity(Gravity.BOTTOM)
    if (screen != null) Glass.look(screen) { sheet.show(it) }
    show()
    for (which in listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL)) getButton(which)?.isAllCaps = false
    if (menu) window.setLayout(MATCH_PARENT, WRAP_CONTENT)
    return sheet
}

fun tell(context: Context, title: String, message: CharSequence) {
    dialog(context, title, message) { setPositiveButton("OK", null) }
}

/** Asks before something that can't be undone. */
fun confirm(context: Context, title: String, message: String, act: String, yes: () -> Unit) {
    val shown = dialog(context, title, message) {
        setPositiveButton(act) { _, _ -> yes() }
        setNegativeButton("Cancel", null)
    }
    shown.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(context.color(R.color.danger))
}

/** One question with one field. [accept] returns what is wrong with the answer, or null to take it. */
fun ask(context: Context, title: String, hint: String, text: String = "", act: String = "OK", type: Int = InputType.TYPE_CLASS_TEXT, message: String? = null, accept: (String) -> String?) {
    val input = field(context, hint, text, type or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
    val dot = text.lastIndexOf('.')
    if (dot > 0 && type == InputType.TYPE_CLASS_TEXT) input.setSelection(0, dot) else input.selectAll()
    val shown = dialog(context, title, message, FrameLayout(context).apply {
        setPadding(context.dp(20), context.dp(8), context.dp(20), 0)
        addView(input)
    }) {
        setPositiveButton(act, null)
        setNegativeButton("Cancel", null)
    }
    shown.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    input.requestFocus()
    // Set here, so a wrong answer keeps the dialog open.
    shown.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val problem = accept(input.text.toString())
        if (problem == null) shown.dismiss() else input.error = problem
    }
}

class Choice(val icon: Int, val title: String, val detail: String? = null, val danger: Boolean = false, val hold: (() -> Unit)? = null, val tap: () -> Unit)

/** A list of things to do, from a button or a held row. Null draws a line. */
fun choices(context: Context, title: String?, items: List<Choice?>) {
    lateinit var shown: AlertDialog
    val list = column(context) {
        setPadding(context.dp(8), context.dp(8), context.dp(8), context.dp(8))
        for (item in items) {
            if (item == null) {
                addView(line(context).apply { (layoutParams as ViewGroup.MarginLayoutParams).setMargins(0, context.dp(4), 0, context.dp(4)) })
                continue
            }
            val tint = if (item.danger) R.color.danger else R.color.accent
            addView(row(context) {
                background = context.touchable(corner = 16)
                minimumHeight = context.dp(50)
                setPadding(context.dp(14), context.dp(4), context.dp(14), context.dp(4))
                addView(ImageView(context).apply { setImageDrawable(context.icon(item.icon, tint)) }, box(context.dp(24), context.dp(24)))
                addView(column(context) {
                    setPadding(context.dp(16), 0, 0, 0)
                    addView(label(context, item.title, color = if (item.danger) R.color.danger else R.color.words).oneLine())
                    if (item.detail != null) addView(label(context, item.detail, 13f, R.color.quiet).oneLine())
                }, box(0, weight = 1f))
                setOnClickListener {
                    shown.dismiss()
                    item.tap()
                }
                item.hold?.let { hold ->
                    setOnLongClickListener {
                        shown.dismiss()
                        hold()
                        true
                    }
                }
            })
        }
    }
    val builder = AlertDialog.Builder(context).setView(ScrollView(context).apply { addView(list) })
    if (title != null) builder.setTitle(title)
    shown = builder.create()
    shown.glass(menu = true)
}

fun date(context: Context, time: Long?): String = if (time == null || time <= 0) "" else android.text.format.DateUtils.formatDateTime(
    context, time,
    android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_SHOW_YEAR or
        android.text.format.DateUtils.FORMAT_ABBREV_MONTH or android.text.format.DateUtils.FORMAT_SHOW_TIME,
)

fun count(number: Int, one: String, many: String = one + "s") = "$number ${if (number == 1) one else many}"
