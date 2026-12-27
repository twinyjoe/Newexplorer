package com.newexplorer.android

import android.content.Context
import android.graphics.Typeface
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.method.LinkMovementMethod
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.URLSpan
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.HorizontalScrollView
import com.newexplorer.core.MarkdownBlock

/** One block of a Markdown text, as it is read. */
fun Context.view(block: MarkdownBlock): View {
    fun words(runs: List<MarkdownBlock.Run>, size: Float = 16f) = label(this, styled(runs), size).apply {
        setLineSpacing(0f, 1.25f)
        setPadding(0, dp(5), 0, dp(5))
        if (runs.any { it.link != null }) movementMethod = LinkMovementMethod.getInstance() else setTextIsSelectable(true)
    }
    return when (block) {
        is MarkdownBlock.Heading -> words(block.text.map { it.copy(bold = true) }, floatArrayOf(26f, 22f, 19f, 17f, 16f, 15f)[block.level - 1]).apply { setPadding(0, dp(16), 0, dp(4)) }
        is MarkdownBlock.Paragraph -> words(block.text)
        is MarkdownBlock.Item -> words(listOf(MarkdownBlock.Run(block.mark + "  ")) + block.text).apply {
            setPadding(dp(8 + 18 * block.depth), dp(2), 0, dp(2))
            (this.text as? Spannable)?.setSpan(LeadingMarginSpan.Standard(0, dp(18)), 0, this.text.length, 0)
        }
        is MarkdownBlock.Quote -> row(this) {
            addView(View(context).apply { setBackgroundColor(context.color(R.color.accent)) }, box(context.dp(3), MATCH_PARENT))
            addView(words(block.text).apply {
                setTextColor(context.color(R.color.quiet))
                setPadding(context.dp(12), context.dp(4), 0, context.dp(4))
            }, box(0, weight = 1f))
        }
        is MarkdownBlock.Code -> HorizontalScrollView(this).apply {
            background = context.touchable(R.color.canvas, 8)
            addView(label(context, block.text, 13f).apply {
                typeface = Typeface.MONOSPACE
                setPadding(context.dp(12), context.dp(10), context.dp(12), context.dp(10))
                setTextIsSelectable(true)
            })
        }
        is MarkdownBlock.Table -> HorizontalScrollView(this).apply {
            addView(android.widget.TableLayout(context).apply {
                block.rows.forEachIndexed { index, cells ->
                    addView(android.widget.TableRow(context).apply {
                        if (index % 2 == 0) setBackgroundColor(context.color(R.color.canvas))
                        for (cell in cells) addView(words(if (index == 0) cell.map { it.copy(bold = true) } else cell, 14f).apply {
                            maxWidth = context.dp(260)
                            setPadding(context.dp(8), context.dp(6), context.dp(12), context.dp(6))
                        })
                    })
                }
            })
        }
        MarkdownBlock.Rule -> line(this).apply { layoutParams = box(height = dp(1)).apply { setMargins(0, dp(12), 0, dp(12)) } }
    }
}

private fun Context.styled(runs: List<MarkdownBlock.Run>): CharSequence {
    val out = SpannableStringBuilder()
    for (run in runs) {
        val start = out.length
        out.append(run.text)
        fun span(what: Any) = out.setSpan(what, start, out.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (run.bold) span(StyleSpan(Typeface.BOLD))
        if (run.italic) span(StyleSpan(Typeface.ITALIC))
        if (run.strike) span(StrikethroughSpan())
        if (run.code) {
            span(TypefaceSpan("monospace"))
            span(RelativeSizeSpan(0.9f))
            span(BackgroundColorSpan(color(R.color.canvas)))
        }
        // Only addresses that a browser opens. A link to another file stays plain text.
        if (run.link?.startsWith("http") == true) span(URLSpan(run.link)) else if (run.link != null) span(ForegroundColorSpan(color(R.color.accent)))
    }
    return out
}
