package io.github.floydheld.makememories

import android.content.Context
import android.graphics.PointF
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout

// Holds one child and, when turned, lays it out with width and height swapped and turned 90°: clockwise (turn 90), so it reads upright when
// the phone is held with its left side down, or counterclockwise (turn -90) for its right side down. Instant, no animation. Touch events follow
// the rotation.
class SidewaysFrame(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
    // turned right now, by 90 or -90 (0 when not): only while the frame is taller than wide; with the screen really in landscape the content
    // fits as it is. onTurned hears about each change, after the layout pass.
    var turned = 0
        private set(v) {
            if (field == v) return
            field = v
            beforeDraw { onTurned?.invoke(field) }
        }
    var onTurned: ((Int) -> Unit)? = null

    // how the child is to be turned: 0, 90 or -90
    var turn = 0
        set(v) {
            if (field != v) {
                field = v
                requestLayout()
            }
        }

    // turn as the phone is held (see Tilt), for as long as it shows
    var follow = false
        set(v) {
            field = v
            listen()
        }
    private val tilted = { t: Int -> turn = t }

    private fun listen() {
        if (follow && isAttachedToWindow && windowVisibility == VISIBLE) Tilt.listen(context, tilted) else Tilt.stop(tilted)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        listen()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        listen()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        Tilt.stop(tilted)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        val aw = w - paddingLeft - paddingRight
        val ah = h - paddingTop - paddingBottom
        turned = if (h > w) turn else 0
        getChildAt(0)?.measure(MeasureSpec.makeMeasureSpec(if (turned != 0) ah else aw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(if (turned != 0) aw else ah, MeasureSpec.EXACTLY))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val child: View = getChildAt(0) ?: return
        child.layout(paddingLeft, paddingTop, paddingLeft + child.measuredWidth, paddingTop + child.measuredHeight)
        child.pivotX = 0f
        child.pivotY = 0f
        child.rotation = turned.toFloat()
        // after turning around its top-left corner the child sits left of the frame (or above it, turned the other way); move it back by its
        // new width (or height)
        child.translationX = if (turned == 90) child.measuredHeight.toFloat() else 0f
        child.translationY = if (turned == -90) child.measuredWidth.toFloat() else 0f
    }

    // where a point in the child is in the frame, and back
    private fun toFrame(x: Float, y: Float): PointF {
        val c = getChildAt(0) ?: return PointF(x, y)
        return when (turned) {
            90 -> PointF(c.measuredHeight - y, x)
            -90 -> PointF(y, c.measuredWidth - x)
            else -> PointF(x, y)
        }.apply { offset(paddingLeft.toFloat(), paddingTop.toFloat()) }
    }

    private fun fromFrame(p: PointF): PointF {
        val c = getChildAt(0) ?: return p
        val x = p.x - paddingLeft
        val y = p.y - paddingTop
        return when (turned) {
            90 -> PointF(y, c.measuredHeight - x)
            -90 -> PointF(c.measuredWidth - y, x)
            else -> PointF(x, y)
        }
    }

    // A point or a rect in the child of another frame at the same place and of the same size, as it is in this one's child: the photo, which
    // may be turned another way than what is shown over it and the touches
    fun pointFrom(other: SidewaysFrame, x: Float, y: Float) = fromFrame(other.toFrame(x, y))

    // a rect in the frame (which fills the screen, like the others) as it is in the child
    fun rectFromFrame(r: RectF): RectF {
        val a = fromFrame(PointF(r.left, r.top))
        val b = fromFrame(PointF(r.right, r.bottom))
        return RectF(minOf(a.x, b.x), minOf(a.y, b.y), maxOf(a.x, b.x), maxOf(a.y, b.y))
    }

    // a rect in the child as it is in the frame
    fun rectToFrame(r: RectF): RectF {
        val a = toFrame(r.left, r.top)
        val b = toFrame(r.right, r.bottom)
        return RectF(minOf(a.x, b.x), minOf(a.y, b.y), maxOf(a.x, b.x), maxOf(a.y, b.y))
    }

    fun rectFrom(other: SidewaysFrame, r: RectF): RectF {
        val a = pointFrom(other, r.left, r.top)
        val b = pointFrom(other, r.right, r.bottom)
        return RectF(minOf(a.x, b.x), minOf(a.y, b.y), maxOf(a.x, b.x), maxOf(a.y, b.y))
    }
}

// Holds one child at its own size and, when turned (by 90 or -90, see SidewaysFrame), shows it turned, taking up its turned size: for small
// things like the "no date set" warning in the info box, which stays upright while the photo below is sideways. A width or height the
// child's layout params give in pixels it gets as it is (the gallery's list of folders, see MainActivity.FolderList).
class TurnFrame(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
    var turn = 0
        set(v) {
            if (field != v) {
                field = v
                requestLayout()
            }
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val child = getChildAt(0) ?: return setMeasuredDimension(0, 0)
        fun spec(size: Int?) = if (size != null && size >= 0) MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY) else MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        child.measure(spec(child.layoutParams?.width), spec(child.layoutParams?.height))
        setMeasuredDimension(if (turn != 0) child.measuredHeight else child.measuredWidth, if (turn != 0) child.measuredWidth else child.measuredHeight)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val child = getChildAt(0) ?: return
        child.layout(0, 0, child.measuredWidth, child.measuredHeight)
        child.pivotX = 0f
        child.pivotY = 0f
        child.rotation = turn.toFloat()
        child.translationX = if (turn == 90) child.measuredHeight.toFloat() else 0f
        child.translationY = if (turn == -90) child.measuredWidth.toFloat() else 0f
    }
}
