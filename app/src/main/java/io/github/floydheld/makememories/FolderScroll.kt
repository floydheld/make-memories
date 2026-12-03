package io.github.floydheld.makememories

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.widget.ScrollView

// The gallery's list of folders (see MainActivity.FolderList): a ScrollView that tells when a finger goes down on it and when the last one
// leaves it, also where a folder in it takes the touch
class FolderScroll(context: Context, attrs: AttributeSet?) : ScrollView(context, attrs) {
    var onTouching: ((Boolean) -> Unit)? = null

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> onTouching?.invoke(true)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> onTouching?.invoke(false)
        }
        return super.dispatchTouchEvent(e)
    }
}
