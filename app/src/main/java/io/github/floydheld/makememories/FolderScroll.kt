package io.github.floydheld.makememories

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.VelocityTracker
import android.widget.ScrollView
import kotlin.math.abs

// The gallery's list of folders (see MainActivity.FolderList): a ScrollView that tells when a finger goes down on it and when the last one
// leaves it, also where a folder in it takes the touch, and when it is flicked hard (faster than HARD dp/s) at its end the way it is flicked
// (up at the end of the list, down at its start): onHardFling gets the velocity (more than 0 flicked up) and says whether it took care of
// it, else it scrolls on as flung. floor: how far up it is scrolled at least, its start (0: its top edge); it stops there, without
// stretching, also when flung
class FolderScroll(context: Context, attrs: AttributeSet?) : ScrollView(context, attrs) {
    var onTouching: ((Boolean) -> Unit)? = null
    var onHardFling: ((Int) -> Boolean)? = null
    var floor = 0
    private var tracker: VelocityTracker? = null

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        if (t < floor) {
            // a fling ends here
            smoothScrollBy(0, 0)
            scrollTo(l, floor)
            return
        }
        super.onScrollChanged(l, t, oldl, oldt)
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        val t = tracker ?: VelocityTracker.obtain().also { tracker = it }
        if (e.actionMasked == MotionEvent.ACTION_DOWN) t.clear()
        // in the list's own coordinates, as it scrolls (the events come so, wherever the list was moved)
        t.addMovement(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> onTouching?.invoke(true)
            MotionEvent.ACTION_UP -> {
                t.computeCurrentVelocity(1000)
                val v = -t.yVelocity.toInt()
                onTouching?.invoke(false)
                val atEnd = if (v > 0) !canScrollVertically(1) else scrollY <= floor
                if (atEnd && abs(v) > HARD * resources.displayMetrics.density && onHardFling?.invoke(v) == true) {
                    // taken care of: no tap and no fling of its own
                    val cancel = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                    super.dispatchTouchEvent(cancel)
                    cancel.recycle()
                    return true
                }
            }
            MotionEvent.ACTION_CANCEL -> onTouching?.invoke(false)
        }
        return super.dispatchTouchEvent(e)
    }

    companion object {
        const val HARD = 3000
    }
}
