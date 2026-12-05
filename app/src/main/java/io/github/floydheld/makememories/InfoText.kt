package io.github.floydheld.makememories

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.view.View
import kotlin.math.roundToInt

// One line of info text. When it doesn't fit it scrolls to a little past its end and back, like the folder names (see ScrollText); turned, or
// with cutMiddle, it is shortened in the middle instead.
// the text attributes are read by their place in the list asked for, which lint takes for a mistake
@android.annotation.SuppressLint("ResourceType")
class InfoText(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private var start = 0L

    var text = ""
        set(v) {
            if (field != v) {
                field = v
                start = 0
                requestLayout()
                invalidate()
            }
        }

    // the most of the row's width it takes, e.g. .5f for half
    var maxShare = 1f

    // shortened in the middle when it doesn't fit, instead of scrolling
    var cutMiddle = false
        set(v) {
            field = v
            invalidate()
        }

    // at the end of its room when it is shorter, instead of at the start
    var alignEnd = false
        set(v) {
            field = v
            invalidate()
        }

    var color: Int
        get() = paint.color
        set(v) {
            paint.color = v
            invalidate()
        }

    // turned 90° clockwise (90) or counterclockwise (-90), for the video times when the video is shown sideways; it then takes up as much
    // height as the text is long
    var turn = 0
        set(v) {
            if (field != v) {
                field = v
                requestLayout()
                invalidate()
            }
        }

    init {
        val a = context.obtainStyledAttributes(attrs, intArrayOf(android.R.attr.textSize, android.R.attr.textColor))
        paint.textSize = a.getDimension(0, android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 14f, resources.displayMetrics))
        paint.color = a.getColor(1, 0xFFFFFFFF.toInt())
        a.recycle()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val fm = paint.fontMetrics
        val long = paint.measureText(text).roundToInt() + paddingLeft + paddingRight
        val short = (fm.descent - fm.ascent).roundToInt() + paddingTop + paddingBottom
        if (turn != 0) setMeasuredDimension(resolveSize(short, widthMeasureSpec), resolveSize(long, heightMeasureSpec))
        else setMeasuredDimension(resolveSize(long, widthMeasureSpec).let { w -> if (maxShare < 1f && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) minOf(w, (MeasureSpec.getSize(widthMeasureSpec) * maxShare).roundToInt()) else w }, resolveSize(short, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        if (turn == 90) canvas.translate(width.toFloat(), 0f)
        if (turn == -90) canvas.translate(0f, height.toFloat())
        canvas.rotate(turn.toFloat())
        val room = ((if (turn != 0) height else width) - paddingLeft - paddingRight).toFloat()
        if (turn != 0 || cutMiddle) {
            val cut = TextUtils.ellipsize(text, paint, room, TextUtils.TruncateAt.MIDDLE).toString()
            val x = if (alignEnd) room - paint.measureText(cut) else 0f
            return canvas.drawText(cut, paddingLeft + x, paddingTop - paint.fontMetrics.ascent, paint)
        }
        val over = paint.measureText(text) - room
        var x = if (alignEnd && over < 0) -over else 0f
        if (over > 0) {
            if (start == 0L) start = SystemClock.uptimeMillis()
            x = -bounce(over, start, resources.displayMetrics.density)
            postInvalidateOnAnimation()
        }
        canvas.clipRect(paddingLeft, 0, width - paddingRight, height)
        canvas.drawText(text, paddingLeft + x, paddingTop - paint.fontMetrics.ascent, paint)
    }
}
