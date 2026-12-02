package io.github.floydheld.makememories

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.os.SystemClock
import android.text.TextPaint
import android.util.TypedValue
import android.view.View
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// A folder's line, on the start screen and in the folder picker: its name (and more lines under it) on the left, taking all the room the
// count on the right leaves; a name that doesn't fit scrolls (ScrollText). Behind them its photos drift by (ThumbStrip): at most a third of
// the screen wide, right before the count, fading out as they reach it. Children: the strip, the names, the count.
class FolderRow(context: Context) : ViewGroup(context) {
    private val dp = resources.displayMetrics.density

    init {
        // the photos take the whole height, the padding is for the texts
        clipToPadding = false
    }
    private val gap = (12 * dp).roundToInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val (strip, names, count) = List(3) { getChildAt(it) }
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        count.measure(unspecified, unspecified)
        val room = max(0, width - paddingLeft - paddingRight - count.measuredWidth - gap)
        names.measure(MeasureSpec.makeMeasureSpec(room, MeasureSpec.EXACTLY), unspecified)
        val height = max(minimumHeight, max(names.measuredHeight, count.measuredHeight) + paddingTop + paddingBottom)
        // up to where the count begins, having faded out by then
        strip.measure(MeasureSpec.makeMeasureSpec(min(resources.displayMetrics.widthPixels / 3, room + gap), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val (strip, names, count) = List(3) { getChildAt(it) }
        val middle = (b - t) / 2
        names.layout(paddingLeft, middle - names.measuredHeight / 2, paddingLeft + names.measuredWidth, middle + names.measuredHeight / 2 + names.measuredHeight % 2)
        val countRight = r - l - paddingRight
        val countLeft = countRight - count.measuredWidth
        count.layout(countLeft, middle - count.measuredHeight / 2, countRight, middle + count.measuredHeight / 2 + count.measuredHeight % 2)
        strip.layout(countLeft - strip.measuredWidth, 0, countLeft, b - t)
    }
}

// Counts on lines of their own, each with a little icon after it: folders and photos in the folder picker, photos and videos on the start screen.
// marks: the icons (and their tints, null for the icon's own colors) of counts in a column of their own left of those, each only when there is
// any (see setMarks), so the others stay as they are: on the start screen how many of the folder's photos are marked to move and to delete, as
// on the marks button.
class Counts(context: Context, private val color: Int, icons: List<Int>, marks: List<Pair<Int, Int?>> = emptyList()) : LinearLayout(context) {
    private fun line(icon: Int, tint: Int?) = TextView(context).apply {
        setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall)
        setTextColor(color)
        gravity = Gravity.END
        val size = (textSize * 1.1f).roundToInt()
        setCompoundDrawablesRelative(null, null, AppCompatResources.getDrawable(context, icon)!!.mutate().apply { tint?.let { setTint(it) }; setBounds(0, 0, size, size) }, null)
        compoundDrawablePadding = (5 * resources.displayMetrics.density).roundToInt()
    }
    private fun column(of: List<View>) = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.END
        of.forEach { addView(it, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.END }) }
    }
    private val lines = icons.map { line(it, color) }
    private val markLines = marks.map { (icon, tint) -> line(icon, tint).apply { visibility = GONE } }
    private val markColumn = column(markLines).apply { visibility = GONE }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        if (markLines.isNotEmpty()) addView(markColumn, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = (14 * resources.displayMetrics.density).roundToInt() })
        addView(column(lines))
    }

    // in the order of the icons; null while not known yet. hideZero: leave out the lines with nothing to count
    // texts instead of numbers; a line without one is left out
    fun setText(vararg values: String?) {
        for ((line, v) in lines.zip(values.toList())) {
            line.text = v.orEmpty()
            line.visibility = if (v == null) GONE else VISIBLE
        }
    }

    fun set(vararg values: Int?, hideZero: Boolean = false) {
        for ((line, v) in lines.zip(values.toList())) {
            line.text = v?.let { "%,d".format(it) } ?: "…"
            line.visibility = if (hideZero && v == 0) GONE else VISIBLE
        }
    }

    // the marked counts, in the order of their icons; those at 0 are left out, and their column when all are
    fun setMarks(vararg values: Int) {
        for ((line, v) in markLines.zip(values.toList())) {
            line.text = "%,d".format(v)
            line.visibility = if (v > 0) VISIBLE else GONE
        }
        markColumn.visibility = if (markLines.any { it.visibility == VISIBLE }) VISIBLE else GONE
    }
}

// How far text that is "over" too long is scrolled now, since it started: to 15 dp past its end, so it is clear where it ends (not past its
// start), and back, over and over at 30 dp a second
fun bounce(over: Float, start: Long, dp: Float): Float {
    val far = over + 15 * dp
    // the time for one way, and where in the round trip it is
    val oneWay = far / (30 * dp) * 1000
    val t = (SystemClock.uptimeMillis() - start) % (2 * oneWay.toLong().coerceAtLeast(1))
    return far * (1 - abs(1 - t / oneWay))
}

// One line of text that, when it doesn't fit, scrolls to a little past its end and back to its start, over and over, without pausing
class ScrollText(context: Context, sizeSp: Float, color: Int, weight: Int = 400) : View(context) {
    private val dp = resources.displayMetrics.density
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sizeSp, resources.displayMetrics)
        this.color = color
        typeface = Typeface.create(Typeface.DEFAULT, weight, false)
    }
    private var start = 0L

    var text = ""
        set(v) {
            if (field == v) return
            field = v
            start = 0
            requestLayout()
            invalidate()
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val fm = paint.fontMetrics
        setMeasuredDimension(resolveSize(paint.measureText(text).roundToInt(), widthMeasureSpec), resolveSize((fm.descent - fm.ascent).roundToInt(), heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val over = paint.measureText(text) - width
        var x = 0f
        if (over > 0) {
            if (start == 0L) start = SystemClock.uptimeMillis()
            x = -bounce(over, start, dp)
            postInvalidateOnAnimation()
        }
        canvas.clipRect(0, 0, width, height)
        canvas.drawText(text, x, -paint.fontMetrics.ascent, paint)
    }
}

// Chips (or other views) in rows, 6 dp apart, each row stretched to the whole width: the room a row leaves is shared out among its chips
class FillRows(context: Context, attrs: AttributeSet? = null) : ViewGroup(context, attrs) {
    private val gap = (6 * resources.displayMetrics.density).roundToInt()
    private val rows = mutableListOf<List<View>>()
    // as last laid out
    val rowCount get() = rows.size

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        rows.clear()
        var row = mutableListOf<View>()
        var used = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            c.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            if (row.isNotEmpty() && used + gap + c.measuredWidth > width) {
                rows += row
                row = mutableListOf()
                used = 0
            }
            used += (if (row.isEmpty()) 0 else gap) + c.measuredWidth
            row += c
        }
        if (row.isNotEmpty()) rows += row
        var height = 0
        for (r in rows) {
            // what is left in the row, split evenly; the first ones get the odd pixels
            val left = width - r.sumOf { it.measuredWidth } - gap * (r.size - 1)
            r.forEachIndexed { k, c -> c.measure(MeasureSpec.makeMeasureSpec(c.measuredWidth + left / r.size + if (k < left % r.size) 1 else 0, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(c.measuredHeight, MeasureSpec.EXACTLY)) }
            height += r.maxOf { it.measuredHeight }
        }
        height += gap * (rows.size - 1).coerceAtLeast(0) + paddingTop + paddingBottom
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), resolveSize(height, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        var y = paddingTop
        for (row in rows) {
            var x = paddingLeft
            for (c in row) {
                c.layout(x, y, x + c.measuredWidth, y + c.measuredHeight)
                x += c.measuredWidth + gap
            }
            y += row.maxOf { it.measuredHeight } + gap
        }
    }
}
