package io.github.floydheld.makememories

import android.content.DialogInterface
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.text.bold
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import androidx.core.text.italic
import androidx.core.text.scale
import androidx.core.view.ViewCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.core.view.isVisible
import com.google.android.material.progressindicator.LinearProgressIndicator
import androidx.work.WorkInfo
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

// The marked photos (see Mark) in a window filling the screen, over the gallery, turned with a photo shown sideways (see Turns): each with its thumbnail, where it
// goes (nothing for one to delete) and its file's name, a button to unmark it and one to carry its mark out right away; below them Back, Undo all and Apply all, without
// asking again. Applying only asks where the folder has a file of that name already (see apply). The gallery hears of every change
// (changed), with the files that left their place and where each went (null when deleted), and when the window closes (closed). It lies in
// the activity's content, not in a window of its own, so the spinner (see busy) shows over it. Back closes it, leaving the marks as they are.
class Shovel(private val activity: AppCompatActivity, private val changed: (List<Pair<String, String?>>) -> Unit, private val closed: () -> Unit) {
    private val prefs = Prefs(activity)
    private companion object {
        // how often the job's progress is shown anew (see tick), ms
        const val TICK = 300L
    }
    private val dp = activity.resources.displayMetrics.density
    private val color = { attr: Int -> MaterialColors.getColor(activity, attr, Color.GRAY) }
    private val marks = prefs.marks.toMutableList()
    // the thumbnails read (null for one that couldn't be), as many as fit in 32 MB: the ones scrolled past long ago are read again when needed
    private class Thumb(val bitmap: Bitmap?)
    private val thumbs = object : android.util.LruCache<String, Thumb>(32 shl 20) {
        override fun sizeOf(key: String, value: Thumb) = maxOf(1, value.bitmap?.allocationByteCount ?: 0)
    }
    // those being read
    private val loading = HashSet<String>()
    private val adapter = Adapter()
    private val content = activity.findViewById<ViewGroup>(android.R.id.content)
    // the room for the camera cutout at the top (see edges)
    private var edgeTop = 0

    // Moved down below the tour's card and shorter by that while one of its chapters is tried out (see TryRoom), as the gallery below
    fun makeRoom() {
        if (!::view.isInitialized) return
        val top = if (TryRoom.top > 0) 0 else edgeTop
        if (view.paddingTop != top) view.updatePadding(top = top)
        (view.layoutParams as? ViewGroup.MarginLayoutParams)?.let { if (it.topMargin != TryRoom.top) view.layoutParams = it.apply { topMargin = TryRoom.top } }
    }
    private lateinit var view: View
    private val title = TextView(activity).apply {
        setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_HeadlineSmall)
        setPadding((20 * dp).toInt(), (16 * dp).toInt(), (20 * dp).toInt(), (12 * dp).toInt())
    }
    // asking about the marks before they are carried out (see apply)
    private var working = false
    // the job carrying them out is running (see showJob)
    private var jobRunning = false
    private val jobBar = LinearProgressIndicator(activity)
    private val jobText = TextView(activity).apply { setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium) }
    private val jobBox = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        isVisible = false
        setPadding((20 * dp).toInt(), 0, (20 * dp).toInt(), (12 * dp).toInt())
        addView(jobBar)
        addView(LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(jobText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(MaterialButton(activity, null, android.R.attr.borderlessButtonStyle).apply {
                text = "Stop"
                isAllCaps = false
                setOnClickListener { ApplyMarks.stop(activity) }
            })
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (8 * dp).toInt() })
    }
    private lateinit var back: MaterialButton
    private lateinit var undoAll: MaterialButton
    private lateinit var applyAll: MaterialButton

    init {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(color(com.google.android.material.R.attr.colorSurface))
            addView(title)
            addView(jobBox)
            addView(RecyclerView(activity).apply {
                layoutManager = LinearLayoutManager(activity)
                adapter = this@Shovel.adapter
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding((20 * dp).toInt(), (12 * dp).toInt(), (20 * dp).toInt(), (16 * dp).toInt())
                // closes the window, as Back does, leaving the marks as they are
                addView(MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).also { back = it }.apply {
                    text = "Back"
                    // on one line: the three share the width, so less room at the sides
                    maxLines = 1
                    updatePadding(left = (8 * dp).toInt(), right = (8 * dp).toInt())
                    setOnClickListener { close() }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).also { undoAll = it }.apply {
                    text = "Undo all"
                    maxLines = 1
                    updatePadding(left = (8 * dp).toInt(), right = (8 * dp).toInt())
                    setOnClickListener { if (!working && !jobRunning) unmark(marks.toList()) }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = (12 * dp).toInt() })
                addView(MaterialButton(activity).also { applyAll = it }.apply {
                    text = "Apply all"
                    maxLines = 1
                    updatePadding(left = (8 * dp).toInt(), right = (8 * dp).toInt())
                    setOnClickListener { apply(marks.toList()) }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = (12 * dp).toInt() })
            })
        }
        view = SidewaysFrame(activity, null).apply {
            turn = activity.turn
            follow = true
            // touches don't reach the gallery below
            isClickable = true
            addView(root)
        }
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val b = insets.edges()
            edgeTop = b.top
            v.updatePadding(b.left, b.top, b.right, b.bottom)
            makeRoom()
            insets
        }
        updateTitle()
        content.addView(view, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        ViewCompat.requestApplyInsets(view)
    }

    // the marks are being looked into or carried out: the window stays open till that is done
    val applying get() = working || jobRunning

    // not while marks are being carried out (see applying)
    fun close() {
        if (applying || view.parent == null) return
        content.removeView(view)
        closed()
    }

    private fun updateTitle() {
        title.text = "Marked (${marks.size})"
    }

    // the marks left as they are now
    private fun refresh() {
        val now = prefs.marks
        marks.clear()
        marks += now
        adapter.notifyDataSetChanged()
        updateTitle()
    }

    private fun unmark(list: List<Mark>) {
        prefs.updateMarks { all -> all - list.toSet() }
        changed(emptyList())
        refresh()
        if (marks.isEmpty()) close()
    }

    // Carries out the marks, in their order: each photo with its related files (see Storage.related) deleted, or moved into its folder. The names
    // there are checked here first, so after that it goes through without questions, as a job of its own that goes on when the app is left
    // (see ApplyMarks); this window shows how far it got. A name taken there (or by a photo going there before this one) is looked into before
    // anything is asked: the very same file, byte for byte, needn't be moved, so for all of those together it asks to delete the ones here;
    // another file is shown next to this one with the question what to keep (see clash). Marks whose photo is gone already are forgotten first. What
    // couldn't be carried out, and the folders left empty, are shown once the job is done (see MainActivity.applied).
    private fun apply(list: List<Mark>) {
        if (working) return
        // one run at a time
        if (jobRunning) return notify("Wait until the marks being applied are done")
        working = true
        activity.lifecycleScope.launch {
            try {
                val list = prefs.marks.toSet().let { now -> list.filter { it in now } }
                val names = HashMap<Mark, String>()
                // names taken in the folders by photos going there before this one, and which photo that is
                val going = HashMap<String, String>()
                // their folders have the very same file under their name, or get it with another mark (those are in early too)
                val twins = ArrayList<Mark>()
                val early = HashSet<Mark>()
                // at their place already
                val home = ArrayList<Mark>()
                // deleted instead, as another file of their name is kept; and those replacing the file there, with its size when asked
                val drops = HashSet<Mark>()
                val replaces = HashMap<Mark, Long>()
                val (gone, there) = busy(activity, "Checking the folders…") {
                    runCatching {
                        val gone = list.filterNot { Storage.exists(it.path) }.toSet()
                        gone to list.filter { m -> m !in gone && m.to != null && Storage.exists("${m.to}/${m.path.substringAfterLast('/')}") }.toSet()
                    }
                }.getOrElse { return@launch showError(activity, "Couldn't access the folders", it) }
                if (gone.isNotEmpty()) prefs.updateMarks { all -> all - gone }
                for (m in list) {
                    if (m in gone) continue
                    val to = m.to ?: continue
                    val name = m.path.substringAfterLast('/')
                    val other = going["$to/$name"] ?: "$to/$name".takeIf { m in there }
                    if (other == null) names[m] = name
                    // marked for the folder it is in: the file there is itself, and must not go as a copy of it
                    else if (other.equals(m.path, ignoreCase = true)) {
                        home += m
                        continue
                    } else {
                        // big enough to look at closely too (see enlarge)
                        val side = (1.5f * activity.resources.displayMetrics.let { maxOf(it.widthPixels, it.heightPixels) }).toInt()
                        val both = busy(activity, "Comparing $name") { runCatching { if (Storage.same(m.path, other)) null else Storage.glance(m.path, side) to Storage.glance(other, side) } }.getOrElse { return@launch showError(activity, "Couldn't compare $name with the one in ${other.substringBeforeLast('/').substringAfterLast('/')}", it) }
                        val inFolder = other == "$to/$name"
                        if (both == null) {
                            twins += m
                            if (!inFolder) early += m
                            continue
                        }
                        val where = { p: String -> p.substringBeforeLast('/').substringAfterLast('/') }
                        val theirs = if (inFolder) "In ${where(other)}" else "From ${where(other)}"
                        val title = if (inFolder) "$name is already in ${where(other)}" else "Another $name goes to ${to.substringAfterLast('/')} too"
                        when (val answer = clash(title, name, to, going.keys, "From ${where(m.path)}" to both.first, theirs to both.second, if (inFolder) "the one in ${where(other)}" else "the other one") ?: continue) {
                            is Clash.Both -> names[m] = answer.name
                            Clash.Drop -> {
                                drops += m
                                continue
                            }
                            Clash.Replace -> {
                                names[m] = name
                                if (inFolder) replaces[m] = both.second.bytes
                                else list.firstOrNull { it.path == other }?.let { o ->
                                    // the other one was to replace the one there: now this one does
                                    drops += o
                                    replaces.remove(o)?.let { replaces[m] = it }
                                }
                            }
                        }
                    }
                    going["$to/${names[m]}"] = m.path
                }
                if (twins.isNotEmpty()) {
                    val one = twins.singleOrNull()
                    val title = if (one == null) "${twins.size} files needn't be moved" else "${one.path.substringAfterLast('/')} needn't be moved"
                    val why = if (one == null) "Their folders have the very same files already, byte for byte" + (if (early.isEmpty()) "" else ", or get them with another mark") + ". Delete these?"
                        else if (one in early) "Another mark takes the very same file, byte for byte, to ${one.to!!.substringAfterLast('/')}. Delete this one?"
                        else "${one.to!!.substringAfterLast('/')} has the very same file already, byte for byte. Delete this one?"
                    if (ask(activity, title, why + "\n\n" + twins.joinToString("\n") { displayPath(it.path) }, "Delete", "Keep") != DialogInterface.BUTTON_POSITIVE) twins.clear()
                    // should the one there be gone by then, it is moved after all
                    for (t in twins) names[t] = t.path.substringAfterLast('/')
                }
                val todo = list.filter { it !in gone && (it.to == null || it in names || it in drops) }
                if (gone.isNotEmpty()) notify("${gone.size} marked ${if (gone.size == 1) "file was" else "files were"} moved or deleted outside the app")
                if (home.isNotEmpty()) {
                    prefs.updateMarks { all -> all - home.toSet() }
                    notify(if (home.size == 1) "${home[0].path.substringAfterLast('/')} is in ${home[0].to!!.substringAfterLast('/')} already" else "${home.size} are in their folders already")
                }
                if (gone.isNotEmpty() || home.isNotEmpty()) {
                    changed(emptyList())
                    refresh()
                }
                if (todo.isEmpty()) {
                    if (marks.isEmpty()) close()
                    return@launch
                }
                ApplyMarks.start(activity, todo.map { ApplyMarks.Step(it, names[it], it in twins, it in drops, replaces[it] ?: -1) })
                // shown at once, before the job tells
                showJob(null, starting = true)
            } finally {
                working = false
            }
        }
    }

    // How far the job carrying out the marks got (see ApplyMarks), on top; meanwhile the marks can't be applied or undone. starting: it was
    // just handed over, and hasn't told anything yet.
    fun showJob(w: WorkInfo?, starting: Boolean = false) {
        jobRunning = starting || ApplyMarks.running(w)
        jobBox.isVisible = jobRunning
        showProgress(w)
        for (b in listOf(back, undoAll, applyAll)) b.isEnabled = !jobRunning
        // the marks carried out so far leave the list
        refresh()
        ui.removeCallbacks(tick)
        if (jobRunning) ui.postDelayed(tick, TICK)
    }

    // The bar and text telling how far the job got: as it is now when it runs in this app (see ApplyMarks.now), else as WorkManager last
    // told (w)
    private fun showProgress(w: WorkInfo?) {
        val now = ApplyMarks.now ?: w?.progress?.let { p -> p.getString(ApplyMarks.KEY_COUNT)?.let { ApplyMarks.Now(it, p.getString(ApplyMarks.KEY_WHAT).orEmpty(), p.getInt(ApplyMarks.KEY_DONE, 0), p.getInt(ApplyMarks.KEY_TOTAL, 0)) } }
        val total = now?.total ?: 0
        jobBar.isIndeterminate = total <= 0
        if (now != null && total > 0) jobBar.setProgressCompat(now.done * 100 / total, true)
        jobText.text = (if (now != null) "Applying ${now.count}: ${now.what}" else "Applying…") + "\nIt goes on when you leave the app."
    }

    // while the job runs, its progress and the marks left are shown anew a few times a second, as WorkManager tells late
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            if (!jobRunning || view.parent == null) return
            showProgress(null)
            if (prefs.marks.size != marks.size) refresh()
            ui.postDelayed(this, TICK)
        }
    }

    // the job is done (see MainActivity.applied): the marks it left, and the window closed when there are none
    fun afterJob() {
        showJob(null)
        refresh()
        if (marks.isEmpty()) close()
    }

    // what to do with a photo whose name is taken (see clash)
    private sealed class Clash {
        // it goes under this name, next to the other one
        class Both(val name: String) : Clash()
        // only the other one is kept: this one is deleted
        object Drop : Clash()
        // only this one is kept, under its name: the other one is deleted
        object Replace : Clash()
    }

    // The question for a photo whose name is taken in the folder (there, or by another photo going there), with both side by side (see sideBySide),
    // mine first, tap one to look at it closely (see enlarge): keep both, this one as "name (1).jpg" (the pencil changes that), keep only the
    // other one (that: how it is called in the text) or only this one. Null when skipped: it stays marked.
    private suspend fun clash(title: String, name: String, folder: String, going: Set<String>, mine: Pair<String, Storage.Glance>, theirs: Pair<String, Storage.Glance>, that: String): Clash? {
        val base = name.substringBeforeLast('.')
        val ext = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        val taken = { n: String -> "$folder/$n" in going || Storage.exists("$folder/$n") }
        var free = busy(activity, null) { runCatching { generateSequence(1) { it + 1 }.map { "$base ($it)$ext" }.first { !taken(it) } } }.getOrElse { showError(activity, "Couldn't access the folders", it); return null }
        val faint = color(com.google.android.material.R.attr.colorOnSurfaceVariant)
        val card = { first: String, second: String ->
            buildSpannedString {
                append(first).append("\n")
                italic { scale(.85f) { color(faint) { append(second) } } }
            }
        }
        val row = { text: CharSequence, pick: () -> Unit ->
            tapCard(TextView(activity).apply {
                this.text = text
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge)
                setTextColor(color(com.google.android.material.R.attr.colorOnSurface))
                setPadding((16 * dp).toInt(), (12 * dp).toInt(), (16 * dp).toInt(), (12 * dp).toInt())
                setOnClickListener { pick() }
            })
        }
        return suspendCancellableCoroutine { cont ->
            var answer: Clash? = null
            lateinit var dialog: android.app.Dialog
            val pick = { a: Clash ->
                answer = a
                dialog.dismiss()
            }
            val both = row(card("Keep both", "this one as $free")) { pick(Clash.Both(free)) }
            val rename = ImageButton(activity).apply {
                setImageResource(R.drawable.ic_edit)
                contentDescription = "Another name"
                background = RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), null, null)
                setOnClickListener {
                    activity.lifecycleScope.launch {
                        while (true) {
                            val n = askText(activity, "Name for this one", free, 0 until free.length - ext.length, "Use this name") ?: return@launch
                            badName(n, Storage.isSmb(folder))?.let {
                                notify(it)
                                continue
                            }
                            if (n != free && !busy(activity, null) { runCatching { !taken(n) }.getOrDefault(false) }) {
                                notify("$n is there too")
                                continue
                            }
                            free = n
                            both.text = card("Keep both", "this one as $free")
                            return@launch
                        }
                    }
                }
            }
            val body = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(sideBySide(mine, theirs))
                val gap = { LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (8 * dp).toInt() } }
                addView(FrameLayout(activity).apply {
                    addView(both, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                    addView(rename, FrameLayout.LayoutParams((48 * dp).toInt(), (48 * dp).toInt(), Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = (4 * dp).toInt() })
                }, gap().apply { topMargin = (16 * dp).toInt() })
                // room for the pencil
                both.updatePadding(right = (52 * dp).toInt())
                addView(row(card("Keep only $that", "this one goes to the trash")) { pick(Clash.Drop) }, gap())
                addView(row(card("Keep only this one", "$that goes to the trash")) { pick(Clash.Replace) }, gap())
            }
            dialog = cardDialog(activity, title, body = body, negative = "Skip") { if (cont.isActive) cont.resume(answer) }
            cont.invokeOnCancellation { dialog.dismiss() }
        }
    }

    // Two files of one name next to each other, to tell them apart: each one's picture (a tap shows it big, see enlarge), where it is, its date,
    // its size in pixels (a video's length too), the file's size and its quality (see quality), in bold what the other has otherwise. With all
    // of that alike, it says that they still differ.
    private fun sideBySide(left: Pair<String, Storage.Glance>, right: Pair<String, Storage.Glance>): View {
        val lines = { g: Storage.Glance -> listOf(g.date?.format(DATE_TIME).orEmpty(), "${g.width} × ${g.height}" + if (g.durationMs > 0) "  ${formatTime(g.durationMs)}" else "", "%,d KB".format(g.bytes / 1024), quality(g)) }
        val strong = color(com.google.android.material.R.attr.colorOnSurface)
        val column = { side: Pair<String, Storage.Glance>, other: Storage.Glance ->
            LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(ImageView(activity).apply {
                    setImageBitmap(side.second.picture)
                    contentDescription = side.first
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    if (side.second.picture != null) setOnClickListener { enlarge(if (side === left) listOf(left, right) else listOf(right, left), lines) }
                    background = GradientDrawable().apply {
                        cornerRadius = 8 * dp
                        setColor(color(com.google.android.material.R.attr.colorSurface))
                    }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (150 * dp).toInt()))
                addView(TextView(activity).apply {
                    setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
                    setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant))
                    setPadding(0, (6 * dp).toInt(), 0, 0)
                    text = buildSpannedString {
                        append(side.first)
                        for ((mine, theirs) in lines(side.second).zip(lines(other))) {
                            append("\n")
                            if (mine != theirs) bold { color(strong) { append(mine) } } else append(mine)
                        }
                    }
                })
            }
        }
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(column(left, right.second), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(column(right, left.second), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = (12 * dp).toInt() })
            })
            if (lines(left.second) == lines(right.second)) addView(TextView(activity).apply {
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
                setTextColor(strong)
                setPadding(0, (6 * dp).toInt(), 0, 0)
                text = "They aren't the same file, though: something inside differs."
            })
        }
    }

    // How much of the file each pixel has, telling a copy squeezed smaller (as messengers send them) from the original: for a photo in bits
    // per pixel, for a video in Mbit per second; blank without its size in pixels or its length
    private fun quality(g: Storage.Glance): String = when {
        g.durationMs > 0 -> "quality %.1f Mbit/s".format(g.bytes * 8.0 / g.durationMs / 1000)
        g.width > 0 && g.height > 0 -> "quality %.2f bits/pixel".format(g.bytes * 8.0 / (g.width.toLong() * g.height))
        else -> ""
    }

    // The first of the two pictures over the whole screen (turned with the photo, see Turns), to look at closely: pinched or double-tapped
    // to zoom, dragged when zoomed in; "Show other" switches to the other one at once, at the same zoom and spot, to compare them; below it
    // where it is and what lines (see sideBySide) tell of it. Back or Close goes back to the question.
    private fun enlarge(two: List<Pair<String, Storage.Glance>>, lines: (Storage.Glance) -> List<String>) {
        val dialog = android.app.Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        var at = 0
        val image = ZoomImageView(activity, null).apply { setBackgroundColor(Color.BLACK) }
        val caption = TextView(activity).apply {
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
            setTextColor(Color.WHITE)
            setShadowLayer(4 * dp, 0f, 0f, Color.BLACK)
        }
        val show = {
            val (where, g) = two[at]
            image.show(android.graphics.drawable.BitmapDrawable(activity.resources, g.picture), keepZoom = true)
            caption.text = buildSpannedString {
                bold { append(where) }
                // each on one line, the lines wrapping between them
                append("\n").append(lines(g).filter { it.isNotEmpty() }.joinToString("  ·  ") { it.replace(' ', '\u00A0') })
            }
        }
        val scale = android.view.ScaleGestureDetector(activity, object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: android.view.ScaleGestureDetector): Boolean {
                image.zoomBy(d.scaleFactor, d.focusX, d.focusY)
                return true
            }
        })
        val gestures = android.view.GestureDetector(activity, object : android.view.GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: android.view.MotionEvent) = true
            override fun onScroll(e1: android.view.MotionEvent?, e2: android.view.MotionEvent, dx: Float, dy: Float): Boolean {
                if (!scale.isInProgress) image.panBy(dx, dy)
                return true
            }
            override fun onDoubleTap(e: android.view.MotionEvent): Boolean {
                if (image.isZoomed) image.animateReset() else image.zoomBy(3f, e.x, e.y)
                return true
            }
        })
        image.setOnTouchListener { _, e ->
            scale.onTouchEvent(e)
            gestures.onTouchEvent(e)
            true
        }
        val button = { text: String, click: () -> Unit ->
            MaterialButton(activity).apply {
                this.text = text
                isAllCaps = false
                setOnClickListener { click() }
            }
        }
        val bar = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * dp).toInt(), (12 * dp).toInt(), (16 * dp).toInt(), (16 * dp).toInt())
            setBackgroundColor(0x99000000.toInt())
            addView(caption)
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                addView(button("Close") { dialog.dismiss() }.apply { setTextColor(Color.WHITE) }.also {
                    it.backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
                })
                addView(button("Show other") {
                    at = 1 - at
                    show()
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = (8 * dp).toInt() })
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (8 * dp).toInt() })
        }
        dialog.setContentView(SidewaysFrame(activity, null).apply {
            turn = activity.turn
            follow = activity is Turns
            setBackgroundColor(Color.BLACK)
            ViewCompat.setOnApplyWindowInsetsListener(this) { v, insets ->
                val b = insets.edges()
                v.updatePadding(b.left, b.top, b.right, b.bottom)
                insets
            }
            addView(FrameLayout(activity).apply {
                addView(image, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                addView(bar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
            })
        })
        show()
        dialog.show()
        dialog.window?.hideStatusBarAndAwake()
    }

    private fun notify(text: String) = android.widget.Toast.makeText(activity, text, android.widget.Toast.LENGTH_LONG).show()

    private class Holder(view: View, val thumb: ImageView, val text: TextView, val undo: ImageButton, val go: ImageButton) : RecyclerView.ViewHolder(view)

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = marks.size

        // a round button with just its icon
        private fun round(icon: Int) = ImageButton(activity).apply {
            setImageResource(icon)
            background = RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color(R.attr.mmSurfaceRaised))
            }, null)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val thumb = ImageView(activity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                clipToOutline = true
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, 8 * dp)
                }
            }
            val text = TextView(activity).apply {
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
                setPadding((12 * dp).toInt(), 0, (12 * dp).toInt(), 0)
            }
            val undo = round(R.drawable.ic_undo).apply { contentDescription = "Undo the mark" }
            val go = round(R.drawable.ic_thumb_up)
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                setPadding((16 * dp).toInt(), (6 * dp).toInt(), (16 * dp).toInt(), (6 * dp).toInt())
                addView(thumb, LinearLayout.LayoutParams((64 * dp).toInt(), (64 * dp).toInt()))
                addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(undo, LinearLayout.LayoutParams((44 * dp).toInt(), (44 * dp).toInt()))
                addView(go, LinearLayout.LayoutParams((44 * dp).toInt(), (44 * dp).toInt()).apply { marginStart = (8 * dp).toInt() })
            }
            return Holder(row, thumb, text, undo, go)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val m = marks[position]
            // where it goes (nothing for one to delete), and below it which file it is
            holder.text.text = buildSpannedString {
                m.to?.let { append(prefs.destinationLabel(it)).append("\n") }
                scale(.85f) { color(color(com.google.android.material.R.attr.colorOnSurfaceVariant)) { append(m.path.substringAfterLast('/')) } }
            }
            holder.go.setImageResource(if (m.to == null) R.drawable.ic_trash else R.drawable.ic_thumb_up)
            holder.go.imageTintList = if (m.to == null) null else ColorStateList.valueOf(color(androidx.appcompat.R.attr.colorPrimary))
            holder.go.contentDescription = if (m.to == null) "Delete it now" else "Move it now"
            holder.undo.setOnClickListener { if (!working) unmark(listOf(m)) }
            holder.go.setOnClickListener { apply(listOf(m)) }
            for (b in listOf(holder.undo, holder.go)) {
                b.isEnabled = !jobRunning
                b.alpha = if (jobRunning) 0.38f else 1f
            }
            holder.thumb.contentDescription = m.path.substringAfterLast('/')
            val known = thumbs[m.path]
            holder.thumb.setImageBitmap(known?.bitmap)
            // read once, also while the list is shown anew for each mark the job carries out; then the row shows it, wherever it is now
            if (known != null || !loading.add(m.path)) return
            activity.lifecycleScope.launch {
                val bmp = withContext(Dispatchers.IO) { runCatching { Storage.thumbnail(m.path, (128 * dp).toInt()) }.getOrNull() }
                loading.remove(m.path)
                thumbs.put(m.path, Thumb(bmp))
                // with a payload, so the row stays as it is but for its picture, rather than fading over into another one
                marks.indexOfFirst { it.path == m.path }.takeIf { it >= 0 }?.let { notifyItemChanged(it, Unit) }
            }
        }
    }
}
