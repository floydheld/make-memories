package io.github.floydheld.makememories

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Environment
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.text.TextUtils
import android.widget.BaseAdapter
import androidx.appcompat.content.res.AppCompatResources
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDialog
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.CircularProgressIndicator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Full-screen folder browser that never changes size. On top it can show the photo info, then "Up" and the folders, scrolling; below them,
// always in view where the thumb reaches, a separator, the current folder, its photos drifting by in a line of their own, and the buttons.
// With roots (name and folder, like the destinations) it never leaves them; without, it goes over phone storage and the SMB shares from
// settings. use: the button's word for picking the folder shown.
fun pickFolder(activity: AppCompatActivity, start: String?, roots: List<Pair<String, String>>?, header: View? = null, use: String = "Use this folder", onClosed: () -> Unit = {}, onPicked: (String) -> Unit) {
    val phone = Environment.getExternalStorageDirectory().path
    val tops = roots?.map { it.second } ?: (listOf(phone) + Prefs(activity).servers.map { it.root })
    // null: the list of locations (when there are several)
    var dir: String? = start?.takeIf { s -> tops.any { s == it || s.startsWith("$it/") } } ?: tops.singleOrNull()
    var entries = listOf<String>()
    // the list's lines that aren't folders: the way up, making a new folder here, and the word that there are no folders here
    val up = "\u0000up"
    val new = "\u0000new"
    val none = "\u0000none"
    val dp = activity.resources.displayMetrics.density
    val color = { attr: Int -> TypedValue().also { activity.theme.resolveAttribute(attr, it, true) }.data }

    val dialog = AppCompatDialog(activity)
    // what the list shows; entries is empty while the next folder loads, so taps wait, but the old rows stay until then
    var shown = listOf<String>()
    // what each folder holds right in it (not in its subfolders), found in the background while browsing and kept for coming back:
    // its photos and videos, for the count and the thumbnails, and how many folders
    class Found(val own: List<String>, val folders: Int)
    val media = HashMap<String, Found>()
    var counting: Job? = null
    fun label(p: String) = when {
        roots != null -> roots.firstOrNull { p == it.second || p.startsWith(it.second + "/") }?.let { it.first + p.removePrefix(it.second) } ?: p
        p == phone -> "Phone storage"
        p.startsWith("$phone/") -> "Phone storage" + p.removePrefix(phone)
        else -> p.removePrefix("smb://")
    }
    // A folder as a card like on the start screen: its name, its photos drifting by behind it, how many folders and photos are in it (see FolderRow)
    class Row(val view: View, val name: ScrollText, val count: Counts, val strip: ThumbStrip)
    // current: the folder on top, standing out: bigger, bolder, in the theme's accent color on a card tinted with it
    fun row(current: Boolean): Row {
        val accent = color(androidx.appcompat.R.attr.colorPrimary)
        val name = ScrollText(activity, if (current) 20f else 16f, if (current) accent else color(com.google.android.material.R.attr.colorOnSurface), if (current) 700 else 500)
        val count = Counts(activity, color(com.google.android.material.R.attr.colorSecondary), listOf(R.drawable.ic_folder, R.drawable.ic_picture))
        // all of the folder's photos, also those without a preview (see ThumbStrip.full)
        val strip = ThumbStrip(activity).apply { full = true }
        val view = FrameLayout(activity).apply {
            setPadding((12 * dp).toInt(), (3 * dp).toInt(), (12 * dp).toInt(), (3 * dp).toInt())
            addView(FolderRow(activity).apply {
                background = AppCompatResources.getDrawable(activity, R.drawable.field_bg)
                if (current) backgroundTintList = android.content.res.ColorStateList.valueOf(accent and 0xFFFFFF or 0x38000000)
                // a folder in the list can be tapped: the press shows on the card
                else {
                    foreground = activity.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground)).run { getDrawable(0).also { recycle() } }
                    isDuplicateParentStateEnabled = true
                }
                clipToOutline = true
                setPadding((16 * dp).toInt(), (8 * dp).toInt(), (16 * dp).toInt(), (8 * dp).toInt())
                minimumHeight = (60 * dp).toInt()
                addView(strip)
                addView(name)
                addView(count)
            })
        }
        return Row(view, name, count, strip)
    }
    // the current folder's photos in a line of their own below its card, twice as tall as a card's and drifting 4 times as fast; when it
    // has none, a word that it hasn't
    val bigStrip = ThumbStrip(activity).apply {
        speed = 16f
        draggable = true
        // the current folder's photos all, also those without a preview
        full = true
    }
    val noMedia = TextView(activity).apply {
        text = "No media in this folder"
        setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
        setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant))
        gravity = Gravity.CENTER
    }
    val bigLine = FrameLayout(activity).apply {
        addView(bigStrip, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(noMedia, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }
    fun fill(r: Row, folder: String, name: String, strip: ThumbStrip = r.strip, size: Int = (56 * dp).toInt()) {
        r.name.text = name
        val found = media[folder]
        r.count.set(found?.folders, found?.own?.size)
        if (found != null && found.own.isNotEmpty()) strip.show(folder, found.own, size) else strip.clear()
        if (strip == bigStrip) noMedia.isVisible = found != null && found.own.isEmpty()
    }
    // "Up", "New folder" and "No folders here" as plain text, the folders as cards
    val adapter = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(i: Int) = shown[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(i: Int) = if (shown[i].startsWith("\u0000")) 0 else 1

        override fun getView(i: Int, convert: View?, parent: ViewGroup): View {
            val e = shown[i]
            if (e.startsWith("\u0000")) return ((convert as? TextView) ?: TextView(activity).apply {
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleMedium)
                setPadding((20 * dp).toInt(), (14 * dp).toInt(), (20 * dp).toInt(), (14 * dp).toInt())
            }).apply {
                text = when (e) {
                    up -> "↑  Up"
                    new -> "+  New folder"
                    else -> "No folders here"
                }
                setTextColor(color(if (e == none) com.google.android.material.R.attr.colorOnSurfaceVariant else if (e == new) androidx.appcompat.R.attr.colorPrimary else com.google.android.material.R.attr.colorOnSurface))
            }
            val r = convert?.tag as? Row ?: row(current = false).also { it.view.tag = it }
            fill(r, e, if (dir == null) label(e) else e.substringAfterLast('/'))
            return r.view
        }
    }
    // the current folder on top, always in view, or what to do while choosing a location
    val here = row(current = true)
    val choose = TextView(activity).apply {
        text = "Choose a location"
        setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleMedium)
        setTextColor(color(androidx.appcompat.R.attr.colorPrimary))
        setPadding((16 * dp).toInt(), (12 * dp).toInt(), (16 * dp).toInt(), (10 * dp).toInt())
    }
    val path = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, (6 * dp).toInt(), 0, (6 * dp).toInt())
        addView(here.view)
        addView(choose)
    }
    val separator = View(activity).apply {
        setBackgroundColor(color(com.google.android.material.R.attr.colorOutline))
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (1 * dp).toInt().coerceAtLeast(1))
    }
    val list = ListView(activity).apply {
        this.adapter = adapter
        isStackFromBottom = true
        divider = null
        setPadding(0, 0, 0, (4 * dp).toInt())
        clipToPadding = false
        // no tap highlight: it would stay on the reused row while the next folder's contents come in
        selector = ColorDrawable(Color.TRANSPARENT)
    }
    // over the dimmed list while a folder takes longer than a moment to open, with what is happening below it
    val step = TextView(activity).apply {
        setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
        setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant))
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding((32 * dp).toInt(), (8 * dp).toInt(), (32 * dp).toInt(), 0)
    }
    val loading = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        visibility = View.GONE
        addView(CircularProgressIndicator(activity).apply { isIndeterminate = true })
        addView(step)
    }
    val useButton = MaterialButton(activity).apply { text = use }
    val cancel = MaterialButton(activity, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
        text = "Cancel"
        isAllCaps = false
    }
    val buttons = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END
        setPadding((12 * dp).toInt(), (4 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt())
        addView(cancel)
        addView(useButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = (8 * dp).toInt() })
    }
    header?.apply {
        setBackgroundColor(color(R.attr.mmSurfaceRaised))
        setPadding((20 * dp).toInt(), (16 * dp).toInt(), (20 * dp).toInt(), (14 * dp).toInt())
    }
    val folders = FrameLayout(activity).apply {
        addView(list)
        addView(loading, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }
    val content = LinearLayout(activity).apply { setBackgroundColor(color(com.google.android.material.R.attr.colorSurface)) }
    val left = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    val right = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    // Upright one above the other: the photo info, the folders, the current folder, its photos and the buttons. Sideways in two columns: the
    // photo info and the folders on the left, the rest on the right.
    fun arrange(wide: Boolean) {
        for (v in listOfNotNull(header, folders, separator, path, bigLine, buttons, left, right)) (v.parent as? ViewGroup)?.removeView(v)
        val margins = { lp: LinearLayout.LayoutParams -> lp.apply { setMargins((12 * dp).toInt(), 0, (12 * dp).toInt(), 0) } }
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        content.orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        val upper = if (wide) left else content
        val lower = if (wide) right else content
        header?.let { upper.addView(it) }
        upper.addView(folders, LinearLayout.LayoutParams(match, 0, 1f))
        if (wide) content.addView(left, LinearLayout.LayoutParams(0, match, 1f))
        content.addView(separator, if (wide) LinearLayout.LayoutParams((1 * dp).toInt().coerceAtLeast(1), match) else LinearLayout.LayoutParams(match, (1 * dp).toInt().coerceAtLeast(1)))
        lower.addView(path, LinearLayout.LayoutParams(match, wrap))
        lower.addView(bigLine, margins(if (wide) LinearLayout.LayoutParams(match, 0, 1f) else LinearLayout.LayoutParams(match, (180 * dp).toInt())))
        lower.addView(buttons, LinearLayout.LayoutParams(match, wrap))
        if (wide) content.addView(right, LinearLayout.LayoutParams(0, match, 1f))
    }
    arrange(activity.turn != 0)
    // turned with a screen that turns (see Turns), and with the phone while it does
    val frame = SidewaysFrame(activity, null).apply {
        turn = activity.turn
        follow = activity is Turns
        addView(content)
        onTurned = {
            arrange(it != 0)
            ViewCompat.requestApplyInsets(this)
        }
    }
    // with the photo info on top, its band takes the room at the top; turned, the screen's edges are the frame's to keep free
    ViewCompat.setOnApplyWindowInsetsListener(frame) { _, insets ->
        val b = insets.edges()
        if (frame.turn != 0) {
            frame.updatePadding(b.left, b.top, b.right, b.bottom)
            content.updatePadding(0, 0, 0, 0)
            header?.updatePadding(top = (16 * dp).toInt())
        } else {
            frame.updatePadding(0, 0, 0, 0)
            content.updatePadding(b.left, if (header == null) b.top else 0, b.right, b.bottom)
            header?.updatePadding(top = b.top + (16 * dp).toInt())
        }
        insets
    }
    dialog.setContentView(frame)
    dialog.window?.apply {
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        setBackgroundDrawable(null)
    }

    fun refresh() {
        val d = dir
        here.view.isVisible = d != null
        bigLine.isVisible = d != null
        choose.isVisible = d == null
        if (d != null) fill(here, d, label(d), bigStrip, (168 * dp).toInt())
        counting?.cancel()
        useButton.isEnabled = d != null
        // the old list stays, dimmed, until the new one is there, so nothing flashes empty; taps wait for it
        entries = emptyList()
        list.alpha = .4f
        activity.lifecycleScope.launch {
            val spin = launch {
                delay(500)
                loading.visibility = View.VISIBLE
            }
            val found = if (d == null) Result.success(tops) else runCatching { withContext(Dispatchers.IO) { Progress.listen({ say -> step.post { step.text = say } }) { Storage.subfolders(d) } } }
            // a folder that isn't there (yet), like the year folder the move window starts in: its parent instead
            if (d != null && d !in tops && found.getOrNull().isNullOrEmpty() && withContext(Dispatchers.IO) { runCatching { !Storage.exists(d) }.getOrDefault(false) }) {
                spin.cancel()
                if (dir == d) {
                    dir = d.substringBeforeLast('/')
                    refresh()
                }
                return@launch
            }
            val subs = found.getOrElse {
                showError(activity, "Can't open ${label(d!!)}", it)
                emptyList()
            }
            spin.cancel()
            if (dir != d) return@launch
            loading.visibility = View.GONE
            // up to the list of locations only when there are several; in a folder (not that list) it says when there are no folders, and
            // a new one can be made after them
            entries = (if (d != null && (d !in tops || tops.size > 1)) listOf(up) else emptyList()) + subs.ifEmpty { if (d != null) listOf(none) else emptyList() } + (if (d != null) listOf(new) else emptyList())
            shown = entries
            adapter.notifyDataSetChanged()
            list.setSelection(0)
            list.alpha = 1f
            // each folder's own contents (one listing each), the current one's for the card on top
            counting = activity.lifecycleScope.launch {
                val io = Dispatchers.IO.limitedParallelism(3)
                for (f in (listOfNotNull(d) + subs).filter { it !in media }) launch {
                    Progress.waitForForeground()
                    media[f] = withContext(io) { runCatching { Storage.contents(f).let { (own, folders) -> Found(own, folders) } }.getOrNull() } ?: return@launch
                    if (dir != d) return@launch
                    if (f == d) fill(here, d, label(d), bigStrip, (168 * dp).toInt()) else adapter.notifyDataSetChanged()
                }
            }
        }
    }
    list.setOnItemClickListener { _, _, pos, _ ->
        val e = entries.getOrNull(pos) ?: return@setOnItemClickListener
        val d = dir
        if (e == none) return@setOnItemClickListener
        // a new folder in this one, opened right away
        if (e == new) return@setOnItemClickListener d?.let { here -> activity.lifecycleScope.launch {
            val name = askText(activity, "New folder in ${label(here)}", "", null, "Create")?.trim()?.takeIf { it.isNotEmpty() } ?: return@launch
            if ('/' in name || name == "." || name == "..") return@launch showError(activity, "Can't use that name", IllegalArgumentException("A folder name can't contain / or be . or .."))
            val made = "$here/$name"
            busy(activity, "Creating $name") { runCatching { Storage.mkdirs(made) } }.onFailure { return@launch showError(activity, "Couldn't create $name", it) }
            if (dir != here) return@launch
            dir = made
            refresh()
        } }.let {}
        // the tapped card's press would stay on it, reused for another folder
        for (c in list.children) {
            c.isPressed = false
            c.jumpDrawablesToCurrentState()
        }
        dir = if (e != up) e else if (d == null || d in tops) null else d.substringBeforeLast('/')
        refresh()
    }
    // holding a folder renames it, its photos and all in it going along; what the app keeps of it follows (see Storage.renameFolder)
    list.setOnItemLongClickListener { _, _, pos, _ ->
        val e = entries.getOrNull(pos)
        val d = dir
        if (e == null || e.startsWith("\u0000") || d == null) return@setOnItemLongClickListener false
        activity.lifecycleScope.launch {
            val name = e.substringAfterLast('/')
            // an event folder's name after its date, ready to be typed over
            val newName = askText(activity, "Rename $name", name, (eventFolder(name)?.nameStart ?: 0) until name.length, "Rename")?.takeIf { it != name } ?: return@launch
            if ('/' in newName || newName == "." || newName == "..") return@launch showError(activity, "Can't use that name", IllegalArgumentException("A folder name can't contain / or be . or .."))
            val paths = busy(activity, "Renaming $name") { runCatching { Storage.renameFolder(e, "${e.substringBeforeLast('/')}/$newName") } }.getOrElse { return@launch showError(activity, "Couldn't rename $name", it) }
            Storage.tellMediaStore(activity, paths)
            media.remove(e)
            if (dir == d) refresh()
        }
        true
    }
    cancel.setOnClickListener { dialog.cancel() }
    useButton.setOnClickListener {
        dir?.let(onPicked)
        dialog.dismiss()
    }
    refresh()
    dialog.setOnDismissListener {
        counting?.cancel()
        onClosed()
    }
    dialog.show()
    dialog.window?.hideStatusBarAndAwake()
}
