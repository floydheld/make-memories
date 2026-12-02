package io.github.floydheld.makememories

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.OvalShape
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatImageButton

// A round button with no background, for lying right on the photo: its icon in a thin circle of the icon's tint (white without one), both with a soft shadow below them, so they
// show on light and dark photos alike. Pressed, the circle fills with a ripple.
class RingButton(context: Context, attrs: AttributeSet?) : AppCompatImageButton(context, attrs) {
    private val dp = resources.displayMetrics.density
    // the ring and icon as drawn, and their shadow, made again when the size, icon or tint changes
    private var drawn: Bitmap? = null
    private var shadow: Bitmap? = null
    private val shift = IntArray(2)
    private val shadowPaint = Paint().apply { color = 0xAA000000.toInt() }

    init {
        background = RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), null, ShapeDrawable(OvalShape()))
    }

    override fun setImageDrawable(drawable: Drawable?) {
        super.setImageDrawable(drawable)
        drawn = null
        invalidate()
    }

    override fun setImageTintList(tint: ColorStateList?) {
        super.setImageTintList(tint)
        drawn = null
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        drawn = null
    }

    override fun onDraw(canvas: Canvas) {
        if (width == 0 || height == 0) return
        val bitmap = drawn ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { b ->
            val c = Canvas(b)
            // room around the ring for the shadow's blur
            val r = minOf(width, height) / 2f - (RIM + 0.75f) * dp
            c.drawCircle(width / 2f, height / 2f, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1.5f * dp
                color = imageTintList?.defaultColor ?: 0xEEFFFFFF.toInt()
            })
            drawable?.let { d ->
                val bounds = d.copyBounds()
                val s = (24 * dp).toInt()
                d.setBounds((width - s) / 2, (height - s) / 2, (width + s) / 2, (height + s) / 2)
                d.draw(c)
                d.bounds = bounds
            }
            drawn = b
            shadow = b.extractAlpha(Paint().apply { maskFilter = BlurMaskFilter(2.5f * dp, BlurMaskFilter.Blur.NORMAL) }, shift)
        }
        shadow?.let { canvas.drawBitmap(it, shift[0].toFloat(), shift[1] + 1.5f * dp, shadowPaint) }
        canvas.drawBitmap(bitmap, 0f, 0f, null)
    }

    companion object {
        // how far in from the button's edges the ring's outer edge lies, in dp: the room for the shadow's blur
        const val RIM = 3.25f
    }
}
