package io.github.floydheld.makememories

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import kotlin.math.min

// Where a w×h picture goes in a view that keeps strips along its edges free for the photo info and the video bar (free holds their
// widths): centered on the whole view when that stays clear of them (unless inFree), otherwise centered in the rest of the view
fun fitRect(viewW: Float, viewH: Float, free: RectF, w: Float, h: Float, inFree: Boolean = false): RectF {
    var s = min(viewW / w, viewH / h)
    val centered = RectF((viewW - w * s) / 2, (viewH - h * s) / 2, (viewW + w * s) / 2, (viewH + h * s) / 2)
    if (!inFree && centered.left >= free.left && centered.top >= free.top && centered.right <= viewW - free.right && centered.bottom <= viewH - free.bottom) return centered
    val aw = viewW - free.left - free.right
    val ah = viewH - free.top - free.bottom
    s = min(aw / w, ah / h)
    return RectF(free.left + (aw - w * s) / 2, free.top + (ah - h * s) / 2, free.left + (aw + w * s) / 2, free.top + (ah + h * s) / 2)
}
// Fits its drawable (see fitRect) and zooms/pans with a matrix, never drawing over the free strips. Zoom and position are kept
// relative to the fitted photo, so the same zoom and spot can carry over to the next photo when comparing.
class ZoomImageView(context: Context, attrs: AttributeSet?) : androidx.appcompat.widget.AppCompatImageView(context, attrs) {
    // 1 = fitted
    var zoom = 1f
        private set
    // the photo point at the anchor (the fitted photo's center), as a fraction of the photo size
    private var cx = .5f
    private var cy = .5f
    // widths of the strips along the edges that stay free (photo info, video bar), and whether to center in the rest (see fitRect)
    private val free = RectF()
    private var inFree = false
    private var animator: ValueAnimator? = null

    // called whenever zoom or position changes
    var onZoom: (() -> Unit)? = null

    val isZoomed get() = zoom > 1.01f

    init {
        scaleType = ScaleType.MATRIX
    }

    // in this view's coordinates
    fun keepFree(strips: RectF, inFree: Boolean) {
        if (strips == free && inFree == this.inFree) return
        free.set(strips)
        this.inFree = inFree
        apply()
        invalidate()
    }

    // where the photo is visible, in this view's coordinates; null without a photo
    fun shownRect(): RectF? {
        val d = drawable ?: return null
        val r = RectF(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat())
        imageMatrix.mapRect(r)
        return if (r.intersect(area())) r else null
    }

    fun show(d: Drawable?, keepZoom: Boolean) {
        animator?.cancel()
        (drawable as? AnimatedImageDrawable)?.stop()
        setImageDrawable(d)
        (d as? AnimatedImageDrawable)?.start()
        if (!keepZoom) reset() else apply()
    }

    fun reset() {
        zoom = 1f
        cx = .5f
        cy = .5f
        apply()
    }

    // keeps the photo point under the focus where it is
    fun zoomBy(factor: Float, fx: Float, fy: Float) {
        val d = drawable ?: return
        if (width == 0) return
        val fit = fit(d)
        var s = fit.width() / d.intrinsicWidth * zoom
        val px = cx + (fx - fit.centerX()) / (s * d.intrinsicWidth)
        val py = cy + (fy - fit.centerY()) / (s * d.intrinsicHeight)
        zoom = (zoom * factor).coerceIn(1f, 8f)
        s = fit.width() / d.intrinsicWidth * zoom
        cx = px - (fx - fit.centerX()) / (s * d.intrinsicWidth)
        cy = py - (fy - fit.centerY()) / (s * d.intrinsicHeight)
        apply()
    }

    // dx/dy as GestureDetector.onScroll reports them: positive when the finger moves left/up
    fun panBy(dx: Float, dy: Float) {
        val d = drawable ?: return
        val s = fit(d).width() / d.intrinsicWidth * zoom
        cx += dx / (s * d.intrinsicWidth)
        cy += dy / (s * d.intrinsicHeight)
        apply()
    }

    // back to fitted, animated; browsing never is
    fun animateReset() = drawable?.let { animateZoom(1f, fit(it).centerX(), fit(it).centerY()) }

    private fun animateZoom(target: Float, fx: Float, fy: Float) {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(zoom, target).apply {
            duration = 220
            interpolator = DecelerateInterpolator()
            addUpdateListener { zoomBy(it.animatedValue as Float / zoom, fx, fy) }
            start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        apply()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.clipRect(area())
        super.onDraw(canvas)
    }

    // everything but the free strips
    private fun area() = RectF(free.left, free.top, width - free.right, height - free.bottom)

    private fun fit(d: Drawable) = fitRect(width.toFloat(), height.toFloat(), free, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat(), inFree)

    private fun apply() {
        val d = drawable ?: return
        if (width == 0 || d.intrinsicWidth <= 0) return
        val fit = fit(d)
        val area = area()
        val s = fit.width() / d.intrinsicWidth * zoom
        val w = d.intrinsicWidth * s
        val h = d.intrinsicHeight * s
        // a photo larger than the free area always covers it; a smaller one stays centered on its fitted place
        cx = if (w <= area.width()) .5f else cx.coerceIn((fit.centerX() - area.left) / w, 1 - (area.right - fit.centerX()) / w)
        cy = if (h <= area.height()) .5f else cy.coerceIn((fit.centerY() - area.top) / h, 1 - (area.bottom - fit.centerY()) / h)
        imageMatrix = Matrix().apply {
            setScale(s, s)
            postTranslate(fit.centerX() - cx * w, fit.centerY() - cy * h)
        }
        onZoom?.invoke()
    }
}

// Zooming and panning as ZoomImageView does it, for a view laid out at its fitted place (the video): it is scaled and moved by its own
// transformation, and the frame around it clips it to the free area while zoomed in. Zoom and position are kept relative to the fitted place.
class ViewZoom(private val view: View) {
    var zoom = 1f
        private set
    // the point at the fitted place's center, as a fraction of the view's size
    private var cx = .5f
    private var cy = .5f
    // the fitted place and the free area, in the parent's coordinates (see apply)
    private val fit = RectF()
    private val area = RectF()
    private var animator: ValueAnimator? = null

    // called whenever zoom or position changes
    var onZoom: (() -> Unit)? = null

    val isZoomed get() = zoom > 1.01f

    fun reset() {
        animator?.cancel()
        zoom = 1f
        cx = .5f
        cy = .5f
        apply()
    }

    // keeps the point under the focus where it is
    fun zoomBy(factor: Float, fx: Float, fy: Float) {
        if (fit.isEmpty) return
        val px = cx + (fx - fit.centerX()) / (fit.width() * zoom)
        val py = cy + (fy - fit.centerY()) / (fit.height() * zoom)
        zoom = (zoom * factor).coerceIn(1f, 8f)
        cx = px - (fx - fit.centerX()) / (fit.width() * zoom)
        cy = py - (fy - fit.centerY()) / (fit.height() * zoom)
        apply()
    }

    // dx/dy as GestureDetector.onScroll reports them: positive when the finger moves left/up
    fun panBy(dx: Float, dy: Float) {
        if (fit.isEmpty) return
        cx += dx / (fit.width() * zoom)
        cy += dy / (fit.height() * zoom)
        apply()
    }

    // back to fitted, animated
    fun animateReset() {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(zoom, 1f).apply {
            duration = 220
            interpolator = DecelerateInterpolator()
            addUpdateListener { zoomBy(it.animatedValue as Float / zoom, fit.centerX(), fit.centerY()) }
            start()
        }
    }

    // where it shows, in the parent's coordinates
    fun shownRect(): RectF {
        val w = fit.width() * zoom
        val h = fit.height() * zoom
        val left = fit.centerX() - cx * w
        val top = fit.centerY() - cy * h
        return RectF(left, top, left + w, top + h).also { if (isZoomed) it.intersect(area) }
    }

    // places it on its fitted place in the free area
    fun place(fit: RectF, area: RectF) {
        this.fit.set(fit)
        this.area.set(area)
        apply()
    }

    private fun apply() {
        if (fit.isEmpty) return
        val w = fit.width() * zoom
        val h = fit.height() * zoom
        // larger than the free area it always covers it; smaller it stays centered on its fitted place
        cx = if (w <= area.width()) .5f else cx.coerceIn((fit.centerX() - area.left) / w, 1 - (area.right - fit.centerX()) / w)
        cy = if (h <= area.height()) .5f else cy.coerceIn((fit.centerY() - area.top) / h, 1 - (area.bottom - fit.centerY()) / h)
        view.pivotX = 0f
        view.pivotY = 0f
        view.scaleX = zoom
        view.scaleY = zoom
        view.translationX = fit.centerX() - cx * w - fit.left
        view.translationY = fit.centerY() - cy * h - fit.top
        (view.parent as? View)?.clipBounds = if (isZoomed) Rect(area.left.toInt(), area.top.toInt(), area.right.toInt(), area.bottom.toInt()) else null
        onZoom?.invoke()
    }
}
