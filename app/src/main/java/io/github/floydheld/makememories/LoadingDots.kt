package io.github.floydheld.makememories

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.sin

// Three dots bouncing one after the other, in place of a line of text that is still on its way. Takes textSize and textColor like InfoText.
// the text attributes are read by their place in the list asked for, which lint takes for a mistake
@android.annotation.SuppressLint("ResourceType")
class LoadingDots(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line: Float

    init {
        val a = context.obtainStyledAttributes(attrs, intArrayOf(android.R.attr.textSize, android.R.attr.textColor))
        line = a.getDimension(0, android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 14f, resources.displayMetrics)) * 1.2f
        paint.color = a.getColor(1, 0xFFFFFFFF.toInt())
        a.recycle()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(resolveSize((24 * dp).toInt() + paddingLeft + paddingRight, widthMeasureSpec), resolveSize(line.toInt() + paddingTop + paddingBottom, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val t = SystemClock.uptimeMillis() / 160.0
        val r = 2 * dp
        for (i in 0..2) {
            // each dot rises a little after the one before it
            val lift = maxOf(0.0, sin(t - i * 0.9)).toFloat() * line * .25f
            canvas.drawCircle(paddingLeft + r + i * 8 * dp, paddingTop + line * .65f - lift, r, paint)
        }
        if (isShown) postInvalidateOnAnimation()
    }
}
