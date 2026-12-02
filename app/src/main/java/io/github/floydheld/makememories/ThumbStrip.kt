package io.github.floydheld.makememories

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.util.LruCache
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import kotlin.math.floor
import kotlin.math.min

// All of a folder's photos and videos in name order, as a row of thumbnails behind its name, right before its count (see FolderRow). They
// fade in on the right and slowly drift to the left, where they fade out. Thumbnails load one by one just ahead of what shows, taking turns
// with the other rows on screen, and the row waits whenever the next one isn't there yet. When all fit, they come to rest at the right.
class ThumbStrip(context: Context) : View(context) {
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val mask = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private var maskWidth = -1
    private var folder: String? = null
    private var media = listOf<String>()
    private var size = 0
    // loaded thumbnails by position in the row (past the last one comes a gap, then it starts over), with when they came in; null for files without one
    private val loaded = HashMap<Int, Pair<Bitmap?, Long>>()
    // how far the row has moved left; it starts with the first one where the fade behind the count begins, so it fades in right away
    private var offset = Float.NaN
    private var last = 0L
    // how fast the row drifts, in dp a second
    var speed = 4f
    // photos without a small preview in their EXIF block are read in full for their thumbnail; otherwise they are left out, which saves
    // reading whole files for a row of little pictures
    var full = false
    // the row can be pulled along by hand; it drifts on by itself 3 seconds after letting go
    var draggable = false
    // the mark of a marked photo (see Mark), shown small at the top of its thumbnail
    var marked: (String) -> Mark? = { null }
    private val markBack = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x99000000.toInt() }
    private val trashIcon by lazy { AppCompatResources.getDrawable(context, R.drawable.ic_trash)!!.mutate() }
    private val thumbIcon by lazy { AppCompatResources.getDrawable(context, R.drawable.ic_thumb_up)!!.mutate().apply { setTint(MaterialColors.getColor(this@ThumbStrip, androidx.appcompat.R.attr.colorPrimary)) } }
    private var touchX = 0f
    private var heldUntil = 0L
    private var given = 0
    // the same folder again (with more or fewer found by now) goes on where it is
    fun show(folder: String, media: List<String>, size: Int) {
        if (folder == this.folder && media.size == given) return
        given = media.size
        val same = folder == this.folder && size == this.size
        this.folder = folder
        this.media = if (full) media else media.filter { it !in noPreview }
        this.size = size
        loaded.clear()
        if (!same) {
            offset = Float.NaN
            last = 0
        }
        invalidate()
    }

    fun clear() {
        folder = null
        media = emptyList()
        loaded.clear()
        invalidate()
    }

    // as tall as the card it is in, never taller: it takes no height of its own
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else 0)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        strips += this
        if (loop?.isActive != true) loop = MainScope().launch { load() }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        strips -= this
        last = 0
    }

    // the thumbnails are as tall as the row but for 3 dp above and below, and 2 dp apart
    private val side get() = height - 6 * dp
    private val step get() = side + 2 * dp
    private val fits get() = media.size * step <= width
    // between the last one and the first one when the row starts over: half a thumbnail
    private val gap get() = side / 2
    // where the k-th one starts: each round of them is followed by the gap
    private fun at(k: Int) = k * step + k / media.size * gap
    // the one at x, or the last one before it when x is in a gap
    private fun index(x: Float): Int {
        val round = media.size * step + gap
        val r = floor(x / round)
        return r.toInt() * media.size + min(floor((x - r * round) / step).toInt(), media.size - 1)
    }
    private fun lastShown() = index(offset + width).let { if (fits) min(it, media.size - 1) else it }

    // The next one this row needs: what shows and the next two, in order. Forgets the ones that drifted out.
    private fun wanted(): Int? {
        if (media.isEmpty() || width == 0 || offset.isNaN()) return null
        val from = index(offset).coerceAtLeast(0)
        val to = if (fits) media.size - 1 else lastShown() + 2
        loaded.keys.removeAll { it < from - 1 || it > to }
        return (from..to).firstOrNull { it !in loaded }
    }

    private suspend fun loadOne(k: Int) {
        // emptied while the turn waited (see load)
        if (media.isEmpty()) return
        val f = folder
        val path = media[k % media.size]
        val cached = cache.get(path)
        val fromCache = cached != null
        val size = size
        val bmp = cached ?: withContext(Dispatchers.IO) { fromDisk(path, size) ?: Storage.thumbnail(path, size, previewOnly = !full)?.also { toDisk(path, size, it) } }?.also { cache.put(path, it) }
        if (folder != f) return
        // no preview: left out of the row, which closes up (the others shown come back from the cache)
        if (bmp == null && !full && !Media(path).isVideo) {
            withContext(Dispatchers.IO) { noPreview(path) }
            media = media - path
            loaded.clear()
            invalidate()
            return
        }
        // only new ones fade in: those from the cache were shown before, and come back right away when the row closes up or starts over
        loaded[k] = bmp to if (fromCache) 0L else SystemClock.uptimeMillis()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (media.isEmpty() || width == 0 || height == 0) return
        updateMask()
        val now = SystemClock.uptimeMillis()
        val step = step
        // when all fit they come to rest at the right
        val rest = -(width - FADE * dp - media.size * step)
        // the first one starts half way into the fade on the right
        if (offset.isNaN()) offset = (-(width - FADE * dp / 2)).let { if (fits) min(it, rest) else it }
        val next = lastShown() + 1
        // move only while the next one is there to come in, and not while held by hand
        val held = now < heldUntil
        val moving = !held && if (fits) offset < rest && (next >= media.size || next in loaded) else next in loaded
        if (moving && last != 0L) {
            offset += (now - last) / 1000f * speed * dp
            if (fits) offset = min(offset, rest)
        }
        last = now
        val layer = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)
        var fading = false
        for (k in index(offset).coerceAtLeast(0)..lastShown()) {
            val (b, at) = loaded[k] ?: continue
            if (b == null) continue
            // the middle square of the picture
            val crop = min(b.width, b.height)
            val src = Rect((b.width - crop) / 2, (b.height - crop) / 2, (b.width + crop) / 2, (b.height + crop) / 2)
            val x = at(k) - offset
            paint.alpha = ((now - at) / 300f * 255).toInt().coerceIn(0, 255)
            if (paint.alpha < 255) fading = true
            canvas.drawBitmap(b, src, RectF(x, 3 * dp, x + side, 3 * dp + side), paint)
            marked(media[k % media.size])?.let { mark ->
                val r = side * .18f
                val cx = x + side / 2
                val cy = 3 * dp + 2 * dp + r
                markBack.alpha = paint.alpha * 0x99 / 255
                canvas.drawCircle(cx, cy, r, markBack)
                val icon = if (mark.to == null) trashIcon else thumbIcon
                icon.setBounds((cx - r * .62f).toInt(), (cy - r * .62f).toInt(), (cx + r * .62f).toInt(), (cy + r * .62f).toInt())
                icon.alpha = paint.alpha
                icon.draw(canvas)
            }
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), mask)
        canvas.restoreToCount(layer)
        if (moving || fading || held) postInvalidateOnAnimation() else last = 0
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!draggable || media.isEmpty() || offset.isNaN()) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchX = e.x
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            // not further back than where the first one comes in at the right
            MotionEvent.ACTION_MOVE -> {
                offset = (offset + touchX - e.x).coerceAtLeast(-(width - FADE * dp / 2))
                touchX = e.x
            }
        }
        heldUntil = SystemClock.uptimeMillis() + if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) 3000 else 60_000
        invalidate()
        return true
    }

    // Fading in at the right edge and out at the left, over FADE dp each
    private fun updateMask() {
        if (maskWidth == width) return
        maskWidth = width
        val w = width.toFloat()
        val f = min(FADE * dp / w, .5f)
        mask.shader = LinearGradient(0f, 0f, w, 0f, intArrayOf(0, 0xFF000000.toInt(), 0xFF000000.toInt(), 0), floatArrayOf(0f, f, 1 - f, 1f), Shader.TileMode.CLAMP)
    }

    companion object {
        private const val FADE = 32
        // thumbnails by file, for coming back to a folder
        private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
        }
        private val strips = LinkedHashSet<ThumbStrip>()
        // Thumbnails are also kept on the phone, in the app's cache folder, by file and size: once made they come back right away, also after the
        // app ended. Those of a file the app rotates or an editing app changes are made again (see forget).
        private val dir by lazy { File(Smb.context.cacheDir, "thumbs").apply { mkdirs() } }
        private fun key(path: String) = MessageDigest.getInstance("SHA-1").digest(path.toByteArray()).joinToString("") { "%02x".format(it) }
        private fun file(path: String, size: Int) = File(dir, "${key(path)}_$size.jpg")
        private fun fromDisk(path: String, size: Int): Bitmap? = file(path, size).takeIf { it.isFile }?.let { BitmapFactory.decodeFile(it.path) }
        private fun toDisk(path: String, size: Int, bmp: Bitmap) = runCatching {
            val f = file(path, size)
            val tmp = File(f.path + ".new")
            tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            tmp.renameTo(f)
        }
        // photos found to have no preview, so they aren't asked again; kept on the phone as well, one per line
        private val noPreviewFile by lazy { File(Smb.context.filesDir, "no-preview.txt") }
        private val noPreview by lazy { java.util.concurrent.ConcurrentHashMap.newKeySet<String>().apply { runCatching { addAll(noPreviewFile.readLines().filter { it.isNotEmpty() }) } } }
        private fun noPreview(path: String) {
            if (noPreview.add(path)) runCatching { synchronized(noPreviewFile) { noPreviewFile.appendText(path + "\n") } }
        }

        // the file was changed (rotated, edited): its thumbnails are made again
        fun forget(path: String) {
            cache.remove(path)
            val k = key(path) + "_"
            dir.listFiles { f -> f.name.startsWith(k) }?.forEach { it.delete() }
            if (noPreview.remove(path)) runCatching { synchronized(noPreviewFile) { noPreviewFile.writeText(noPreview.joinToString("") { it + "\n" }) } }
        }
        private var loop: Job? = null

        // The rows on screen take turns: each gets its next thumbnail, one at a time, then the next round. Waits while the user waits for something else.
        private suspend fun load() {
            while (strips.isNotEmpty()) {
                val round = strips.mapNotNull { s -> s.wanted()?.let { s to it } }
                if (round.isEmpty()) {
                    delay(200)
                    continue
                }
                for ((s, k) in round) {
                    Progress.waitForForeground()
                    s.loadOne(k)
                }
            }
        }
    }
}
