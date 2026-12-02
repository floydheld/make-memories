package io.github.floydheld.makememories

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import com.google.android.material.chip.Chip
import kotlin.math.abs
import kotlin.math.roundToInt

// The move window's folders sideways (see activity_move_land.xml): its labels, chips and the loading line flow over the areas set from outside
// (the left column below the photo info, then the right one above the buttons), in reading order, as in newspaper columns. They are filled from
// the end, so the last ones sit right above the buttons and the first ones go up into the left column only when the right one is full. Chips
// go in rows like FillRows (stretched to the area's width), everything else takes a line of its own. A label isn't left alone at the bottom of
// one area with its chips at the top of the next. When even the left area is too short, it scrolls (starting at the top).
class ColumnFlow(context: Context, attrs: AttributeSet? = null) : ViewGroup(context, attrs) {
    private val gap = (6 * resources.displayMetrics.density).roundToInt()
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    // where the flow goes, in its own coordinates, first to last in reading order
    var areas: List<Rect> = emptyList()
        set(v) {
            if (v == field) return
            field = v
            requestLayout()
        }

    // the chips put in after a view by key (see setChips)
    private val groups = HashMap<Any, List<View>>()

    // Puts chips right after the view after (a label), in place of those put in with the same key before
    fun setChips(key: Any, after: View, chips: List<View>) {
        groups.remove(key)?.forEach(::removeView)
        groups[key] = chips
        val at = indexOfChild(after) + 1
        chips.forEachIndexed { i, c -> addView(c, at + i) }
        // shown from the top again
        scroll = Int.MAX_VALUE
    }

    // a line: its views, its height with the room around it, and which area it is in
    private class Line(val views: List<View>, val chips: Boolean, val height: Int)
    private class Placed(val view: View, val x: Int, val y: Int, val area: Int)
    private val placed = mutableListOf<Placed>()
    // how far the first area's content reaches above its top; it scrolls by up to that much
    private var overflow = 0
    private var scroll = Int.MAX_VALUE

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
        placed.clear()
        overflow = 0
        val items = (0 until childCount).map(::getChildAt).filter { it.visibility != GONE }
        if (areas.isEmpty()) return items.forEach { it.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY)) }
        var a = areas.lastIndex
        // the lines of the area being filled, bottom up
        var lines = mutableListOf<Line>()
        var bottom = areas[a].bottom
        var i = items.lastIndex
        val finish = {
            var y = areas[a].bottom
            for (line in lines) {
                y -= line.height
                place(line, areas[a], y, a)
            }
            if (a == 0) overflow = maxOf(0, areas[0].top - y)
        }
        while (i >= 0) {
            val area = areas[a]
            val w = area.width()
            val v = items[i]
            // the next line up: the chips that fit in a row next to each other (ending with this one), or this view alone
            val line = if (v is Chip) {
                val row = mutableListOf<View>()
                var used = 0
                var k = i
                while (k >= 0 && items[k] is Chip) {
                    val c = items[k]
                    c.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                    if (row.isNotEmpty() && used + gap + c.measuredWidth > w) break
                    used += (if (row.isEmpty()) 0 else gap) + c.measuredWidth
                    row.add(0, c)
                    k--
                }
                Line(row, true, row.maxOf { it.measuredHeight } + gap)
            } else {
                val lp = v.layoutParams as FrameLayout.LayoutParams
                v.measure(MeasureSpec.makeMeasureSpec(w - lp.leftMargin - lp.rightMargin, if (lp.width == LayoutParams.MATCH_PARENT) MeasureSpec.EXACTLY else MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                Line(listOf(v), false, lp.topMargin + v.measuredHeight + lp.bottomMargin)
            }
            if (a > 0 && bottom - line.height < area.top && lines.isNotEmpty()) {
                // full: on to the area before. A label goes along with the row of its chips below it
                if (!line.chips && lines.last().chips) i += lines.removeAt(lines.lastIndex).views.size
                finish()
                a--
                lines = mutableListOf()
                bottom = areas[a].bottom
                continue
            }
            lines += line
            bottom -= line.height
            i -= line.views.size
        }
        finish()
        scroll = scroll.coerceIn(0, overflow)
    }

    private fun place(line: Line, area: Rect, top: Int, a: Int) {
        if (line.chips) {
            val r = line.views
            val left = area.width() - r.sumOf { it.measuredWidth } - gap * (r.size - 1)
            var x = area.left
            r.forEachIndexed { k, c ->
                c.measure(MeasureSpec.makeMeasureSpec(c.measuredWidth + left / r.size + if (k < left % r.size) 1 else 0, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(c.measuredHeight, MeasureSpec.EXACTLY))
                placed += Placed(c, x, top, a)
                x += c.measuredWidth + gap
            }
        } else {
            val v = line.views[0]
            val lp = v.layoutParams as FrameLayout.LayoutParams
            val x = if (lp.gravity and Gravity.HORIZONTAL_GRAVITY_MASK == Gravity.CENTER_HORIZONTAL) area.left + (area.width() - v.measuredWidth) / 2 else area.left + lp.leftMargin
            placed += Placed(v, x, top + lp.topMargin, a)
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (p in placed) {
            p.view.layout(p.x, p.y, p.x + p.view.measuredWidth, p.y + p.view.measuredHeight)
            p.view.translationY = 0f
        }
        scrolled()
    }

    // the first area's views moved down by how far it is scrolled
    private fun scrolled() {
        for (p in placed) if (p.area == 0) p.view.translationY = scroll.toFloat()
    }

    // dragging up or down in the first area scrolls it, when its content doesn't fit
    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var dragging = false

    private fun inFirst(x: Float) = areas.isNotEmpty() && x < (areas.getOrNull(1)?.left ?: width)

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downY = e.y
                lastY = e.y
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> if (overflow > 0 && inFirst(downX) && abs(e.y - downY) > slop && abs(e.y - downY) > abs(e.x - downX)) {
                dragging = true
                lastY = e.y
            }
        }
        return dragging
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downY = e.y
                lastY = e.y
                return overflow > 0 && inFirst(e.x)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && abs(e.y - downY) > slop) dragging = true
                if (dragging) {
                    scroll = (scroll + (e.y - lastY).roundToInt()).coerceIn(0, overflow)
                    lastY = e.y
                    scrolled()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragging = false
        }
        return true
    }

    override fun generateLayoutParams(attrs: AttributeSet) = FrameLayout.LayoutParams(context, attrs)
    override fun generateDefaultLayoutParams() = FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
    override fun generateLayoutParams(p: LayoutParams) = FrameLayout.LayoutParams(p)
    override fun checkLayoutParams(p: LayoutParams) = p is FrameLayout.LayoutParams
}
