package io.github.floydheld.makememories

import android.content.DialogInterface
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import androidx.core.text.scale
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The photos and videos in the trash (see Trash), the latest deleted first: each with its thumbnail, where it was and when it was deleted,
// and a button to put it back there. Below them Back and Empty, which deletes them all for good after asking. They are kept DAYS days.
class TrashActivity : AppCompatActivity() {
    private var items = listOf<Trash.Item>()
    private val adapter = Adapter()
    private val thumbs = object : android.util.LruCache<String, Thumb>(32 shl 20) {
        override fun sizeOf(key: String, value: Thumb) = maxOf(1, value.bitmap?.allocationByteCount ?: 0)
    }
    private class Thumb(val bitmap: Bitmap?)
    private val loading = HashSet<String>()
    private lateinit var summary: TextView
    private lateinit var empty: MaterialButton
    private val dp get() = resources.displayMetrics.density

    override fun onCreate(savedInstanceState: Bundle?) {
        AppTheme.applyTo(this)
        super.onCreate(savedInstanceState)
        summary = TextView(this).apply {
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
            setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
            text = "Looking into the trash…"
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(themeColor(com.google.android.material.R.attr.colorSurface))
            addView(LinearLayout(this@TrashActivity).apply {
                orientation = LinearLayout.VERTICAL
                // as the settings' pages have their names (see SettingsActivity.title)
                setPadding((20 * dp).toInt(), (28 * dp).toInt(), (20 * dp).toInt(), (12 * dp).toInt())
                addView(TextView(this@TrashActivity).apply {
                    setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_HeadlineLarge)
                    setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurface))
                    text = "Trash"
                })
                addView(summary, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (8 * dp).toInt() })
            })
            addView(RecyclerView(this@TrashActivity).apply {
                layoutManager = LinearLayoutManager(this@TrashActivity)
                adapter = this@TrashActivity.adapter
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(LinearLayout(this@TrashActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding((20 * dp).toInt(), (12 * dp).toInt(), (20 * dp).toInt(), (16 * dp).toInt())
                addView(MaterialButton(this@TrashActivity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = "Back"
                    setOnClickListener { finish() }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(MaterialButton(this@TrashActivity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).also { empty = it }.apply {
                    text = "Empty"
                    isEnabled = false
                    setOnClickListener { emptyAll() }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = (12 * dp).toInt() })
            })
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.updatePadding(b.left, b.top, b.right, b.bottom)
            insets
        }
        setContentView(root)
        window.hideStatusBarAndAwake()
        load()
    }

    private fun load() = lifecycleScope.launch {
        val (found, failed) = withContext(Dispatchers.IO) { Trash.list(Trash.roots(this@TrashActivity)) }
        show(found)
        if (failed.isNotEmpty()) summary.append("\nCouldn't look into " + failed.joinToString { displayPath(it.first) } + ": " + failed.first().second.message)
    }

    private fun show(list: List<Trash.Item>) {
        items = list
        adapter.notifyDataSetChanged()
        summary.text = if (items.isEmpty()) "Nothing. Photos and videos deleted by applying marks are kept here for ${Trash.DAYS} days."
            else "${items.size} kept for ${Trash.DAYS} days after they were deleted, then deleted for good. Each goes back to where it was."
        empty.isEnabled = items.isNotEmpty()
    }

    private fun restore(item: Trash.Item) = lifecycleScope.launch {
        val name = item.original.substringAfterLast('/')
        val to = busy(this@TrashActivity, "Putting $name back") { runCatching { Trash.restore(this@TrashActivity, item) } }
            .getOrElse { return@launch showError(this@TrashActivity, "Couldn't put $name back", it) }
        android.widget.Toast.makeText(this@TrashActivity, "${to.substringAfterLast('/')} is back in ${displayPath(to.substringBeforeLast('/'))}", android.widget.Toast.LENGTH_LONG).show()
        show(items - item)
    }

    private fun emptyAll() = lifecycleScope.launch {
        val n = items.size
        if (ask(this@TrashActivity, "Delete $n for good?", "They can't be put back after that.", "Delete", "Cancel") != DialogInterface.BUTTON_POSITIVE) return@launch
        val failed = busy(this@TrashActivity, "Deleting…") { items.filter { runCatching { Trash.purge(this@TrashActivity, it) }.isFailure } }
        show(failed)
        if (failed.isNotEmpty()) summary.append("\nCouldn't delete ${failed.size}.")
    }

    private class Holder(view: View, val thumb: ImageView, val text: TextView, val restore: ImageButton) : RecyclerView.ViewHolder(view)

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val thumb = ImageView(this@TrashActivity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                clipToOutline = true
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, 8 * dp)
                }
            }
            val text = TextView(this@TrashActivity).apply {
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
                setPadding((12 * dp).toInt(), 0, (12 * dp).toInt(), 0)
            }
            // a round button with the undo icon, as in the shovel window
            val restore = ImageButton(this@TrashActivity).apply {
                setImageResource(R.drawable.ic_undo)
                contentDescription = "Put it back"
                background = RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(themeColor(R.attr.mmSurfaceRaised))
                }, null)
            }
            val row = LinearLayout(this@TrashActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                setPadding((16 * dp).toInt(), (6 * dp).toInt(), (16 * dp).toInt(), (6 * dp).toInt())
                addView(thumb, LinearLayout.LayoutParams((64 * dp).toInt(), (64 * dp).toInt()))
                addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(restore, LinearLayout.LayoutParams((44 * dp).toInt(), (44 * dp).toInt()))
            }
            return Holder(row, thumb, text, restore)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            val faint = themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant)
            holder.text.text = buildSpannedString {
                append(item.original.substringAfterLast('/')).append("\n")
                scale(.85f) { color(faint) { append(displayPath(item.original.substringBeforeLast('/')) + "\ndeleted " + item.deleted.format(DATE_TIME)) } }
            }
            holder.restore.setOnClickListener { restore(item) }
            holder.thumb.contentDescription = item.original.substringAfterLast('/')
            val known = thumbs[item.path]
            holder.thumb.setImageBitmap(known?.bitmap)
            if (known != null || !loading.add(item.path)) return
            lifecycleScope.launch {
                val bmp = withContext(Dispatchers.IO) { runCatching { Storage.thumbnail(item.path, (128 * dp).toInt()) }.getOrNull() }
                loading.remove(item.path)
                thumbs.put(item.path, Thumb(bmp))
                items.indexOfFirst { it.path == item.path }.takeIf { it >= 0 }?.let { notifyItemChanged(it, Unit) }
            }
        }
    }

    private fun themeColor(attr: Int) = TypedValue().also { theme.resolveAttribute(attr, it, true) }.data
}
