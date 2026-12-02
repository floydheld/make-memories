package io.github.floydheld.makememories

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.text.DateFormat
import java.util.Date

// What the last description run changed and what it couldn't (see ImmichSync.describe): per photo the new description and the one it had, filtered
// by outcome and person. Tapping one opens it in Immich.
class ImmichResultsActivity : AppCompatActivity() {
    private class Change(val person: String, val id: String, val path: String, val old: String, val new: String, val error: String?)

    private var all = listOf<Change>()
    private var shown = listOf<Change>()
    // null for all
    private var failed: Boolean? = null
    private var person: String? = null
    private lateinit var root: LinearLayout
    private lateinit var summary: TextView
    private lateinit var filters: LinearLayout
    private val adapter = Adapter()
    private val dp get() = resources.displayMetrics.density

    override fun onCreate(savedInstanceState: Bundle?) {
        AppTheme.applyTo(this)
        super.onCreate(savedInstanceState)
        val file = File(filesDir, ImmichSync.RESULTS)
        summary = TextView(this).apply {
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
            setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
            text = "Loading…"
        }
        filters = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(themeColor(com.google.android.material.R.attr.colorSurface))
            addView(LinearLayout(this@ImmichResultsActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((20 * dp).toInt(), (16 * dp).toInt(), (20 * dp).toInt(), (8 * dp).toInt())
                addView(TextView(this@ImmichResultsActivity).apply {
                    setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_HeadlineSmall)
                    text = "Descriptions changed"
                })
                addView(summary)
                addView(filters)
            })
            addView(RecyclerView(this@ImmichResultsActivity).apply {
                layoutManager = LinearLayoutManager(this@ImmichResultsActivity)
                adapter = this@ImmichResultsActivity.adapter
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.updatePadding(b.left, b.top, b.right, b.bottom)
            insets
        }
        setContentView(root)
        window.hideStatusBarAndAwake()

        lifecycleScope.launch {
            all = withContext(Dispatchers.IO) {
                runCatching { file.readLines() }.getOrDefault(emptyList()).mapNotNull { line ->
                    // the last line can be cut off while a run writes it
                    runCatching { JSONObject(line).let { Change(it.getString("person"), it.getString("id"), it.getString("path"), it.getString("old"), it.getString("new"), it.optString("error").ifEmpty { null }) } }.getOrNull()
                }
            }
            val failures = all.count { it.error != null }
            summary.text = "Last run, ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(file.lastModified()))}: ${all.size - failures} updated, $failures failed. Photos that already had the right description aren't listed. Tap one to see it in Immich."
            chips(listOf("All (${all.size})" to null, "Updated (${all.size - failures})" to false, "Failed ($failures)" to true)) { failed = it }
            val people = all.map { it.person }.distinct()
            if (people.size > 1) chips(listOf<Pair<String, String?>>("Everyone" to null) + people.map { p -> "$p (${all.count { it.person == p }})" to p }) { person = it }
            filter()
        }
    }

    // a row of filter chips, one always chosen, the first at first
    private fun <T> chips(options: List<Pair<String, T>>, choose: (T) -> Unit) {
        filters.addView(ChipGroup(this).apply {
            isSingleSelection = true
            isSelectionRequired = true
            for ((i, option) in options.withIndex()) addView(Chip(this@ImmichResultsActivity, null, R.attr.mmChoiceChipStyle).apply {
                text = option.first
                isCheckable = true
                isCheckedIconVisible = false
                id = View.generateViewId()
                isChecked = i == 0
                setOnClickListener {
                    choose(option.second)
                    filter()
                }
            })
        })
    }

    private fun filter() {
        shown = all.filter { (failed == null || (it.error != null) == failed) && (person == null || it.person == person) }
        adapter.notifyDataSetChanged()
    }

    private fun open(c: Change) {
        val base = Prefs(this).immichUrl?.trim()?.trimEnd('/')?.removeSuffix("/api") ?: return
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("$base/photos/${c.id}"))) }
    }

    private class Holder(view: View, val name: TextView, val new: TextView, val old: TextView) : RecyclerView.ViewHolder(view)

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        private val several get() = all.distinctBy { it.person }.size > 1

        override fun getItemCount() = shown.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val text = { style: Int -> TextView(this@ImmichResultsActivity).apply { setTextAppearance(style) } }
            val name = text(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall)
            val new = text(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
            val old = text(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
            val row = LinearLayout(this@ImmichResultsActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                setPadding((20 * dp).toInt(), (8 * dp).toInt(), (20 * dp).toInt(), (8 * dp).toInt())
                background = TypedValue().also { theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }.let { getDrawable(it.resourceId) }
                addView(name)
                addView(new)
                addView(old)
            }
            return Holder(row, name, new, old)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val c = shown[position]
            holder.name.text = c.path.substringAfterLast('/') + if (several) " · ${c.person}" else ""
            holder.new.text = c.new
            holder.old.text = c.error?.let { "Failed: $it" } ?: if (c.old.isEmpty()) "had none" else "was: ${c.old}"
            holder.old.setTextColor(themeColor(if (c.error != null) androidx.appcompat.R.attr.colorError else com.google.android.material.R.attr.colorOnSurfaceVariant))
            holder.itemView.setOnClickListener { open(c) }
        }
    }

    private fun themeColor(attr: Int) = TypedValue().also { theme.resolveAttribute(attr, it, true) }.data
}
