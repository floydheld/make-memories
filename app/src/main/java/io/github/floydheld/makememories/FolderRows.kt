package io.github.floydheld.makememories

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout

// The folders in the gallery's list of folders (see MainActivity.FolderList), one under another. fade: where they show, in its own
// coordinates: whole above the first, not at all below the second and fading in line by line between, but for the first folder, which
// always shows whole; null, all of them show. Where they don't show at all, they can't be tapped.
class FolderRows(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs) {
    var fade: Pair<Float, Float>? = null
        set(v) {
            if (field == v) return
            field = v
            invalidate()
        }
    private val mask = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        val f = fade
        if (f == null || indexOfChild(child) == 0 || child.bottom <= f.first) return super.drawChild(canvas, child, drawingTime)
        if (child.top >= f.second) return false
        val l = child.left.toFloat()
        val t = child.top.toFloat()
        val r = child.right.toFloat()
        val b = child.bottom.toFloat()
        val saved = canvas.saveLayer(l, t, r, b, null)
        val drawn = super.drawChild(canvas, child, drawingTime)
        mask.shader = LinearGradient(0f, f.first, 0f, f.second, Color.BLACK, Color.TRANSPARENT, Shader.TileMode.CLAMP)
        canvas.drawRect(l, t, r, b, mask)
        canvas.restoreToCount(saved)
        return drawn
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        // a touch where they don't show is left to the list around (to scroll it)
        val f = fade
        if (e.actionMasked == MotionEvent.ACTION_DOWN && f != null && e.y > f.second && getChildAt(0)?.let { e.y > it.bottom } != false) return false
        return super.dispatchTouchEvent(e)
    }
}
