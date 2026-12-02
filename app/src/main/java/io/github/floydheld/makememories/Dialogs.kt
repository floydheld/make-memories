package io.github.floydheld.makememories

import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.button.MaterialButton
import android.graphics.drawable.ColorDrawable
import android.app.Dialog
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.GradientDrawable
import android.content.res.ColorStateList
import android.view.View
import android.app.Activity
import android.widget.ScrollView
import androidx.core.text.color
import android.content.DialogInterface
import android.content.Intent
import android.os.Build
import android.graphics.Color
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.CircularProgressIndicator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

// Runs the block off the main thread. When it takes longer than a moment, a spinner covers the screen until it is done, and taps wait.
// Under it the text, if any (the work can change it as it goes, see Progress.head), and below that what is happening right now, as Storage
// and Smb report it (see Progress).
suspend fun <T> busy(activity: Activity, text: String?, block: () -> T): T = coroutineScope {
    val content = activity.findViewById<ViewGroup>(android.R.id.content)
    val dp = activity.resources.displayMetrics.density
    val step = TextView(activity).apply {
        setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
        setTextColor(MaterialColors.getColor(activity, com.google.android.material.R.attr.colorOnSurfaceVariant, Color.GRAY))
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(0, (8 * dp).toInt(), 0, 0)
        // always as tall, however long the step's text, so the spinner and the text above it stay where they are
        setLines(4)
        ellipsize = TextUtils.TruncateAt.END
    }
    // the text, which the work can change as it goes (see Progress.head)
    val title = TextView(activity).apply {
        this.text = text
        visibility = if (text == null) View.GONE else View.VISIBLE
        setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge)
        setPadding(0, (16 * dp).toInt(), 0, 0)
    }
    val overlay = FrameLayout(activity).apply {
        isClickable = true
        isFocusable = true
        alpha = 0f
        setBackgroundColor(MaterialColors.getColor(activity, com.google.android.material.R.attr.colorSurface, Color.BLACK) and 0xFFFFFF or 0xCC000000.toInt())
        addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding((32 * dp).toInt(), 0, (32 * dp).toInt(), 0)
            addView(CircularProgressIndicator(activity).apply { isIndeterminate = true })
            addView(title)
            addView(step)
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }
    // turned with the screen (see Turns)
    val turn = activity.turn
    val holder = SidewaysFrame(activity, null).apply {
        this.turn = turn
        follow = activity is Turns
        addView(overlay)
    }
    val show = launch {
        delay(500)
        content.addView(holder, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        overlay.animate().alpha(1f)
    }
    Progress.foreground.incrementAndGet()
    try {
        withContext(Dispatchers.IO) { Progress.listen({ say -> step.post { step.text = say } }, { head -> title.post { title.text = head; title.visibility = View.VISIBLE } }, block) }
    } finally {
        Progress.foreground.decrementAndGet()
        show.cancel()
        content.removeView(holder)
    }
}

// A dialog of the app's own, like Android's: a card with a title, a message and/or a view (scrolling when they don't fit) and up to three
// buttons, the neutral one on the left. Unlike Android's it turns with the photo on screens that do (see Turns), unless upright. onClose hears
// the button that closed it (DialogInterface.BUTTON_POSITIVE, _NEGATIVE, _NEUTRAL), null when it was cancelled.
fun cardDialog(activity: Activity, title: String, message: CharSequence? = null, body: View? = null, positive: String? = null, negative: String? = null, neutral: String? = null, upright: Boolean = false, onClose: (Int?) -> Unit = {}): Dialog {
    val dp = activity.resources.displayMetrics.density
    val color = { attr: Int -> MaterialColors.getColor(activity, attr, Color.GRAY) }
    val dialog = Dialog(activity)
    var which: Int? = null
    val turn = if (upright) 0 else activity.turn
    val button = { text: String, code: Int ->
        MaterialButton(activity, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            this.text = text
            isAllCaps = false
            setOnClickListener {
                which = code
                dialog.dismiss()
            }
        }
    }
    val content = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        if (message != null) addView(TextView(activity).apply {
            text = message
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
            setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant))
            setTextIsSelectable(true)
        })
        if (body != null) addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { if (message != null) topMargin = (12 * dp).toInt() })
    }
    val card = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        // taps on the card don't close it
        isClickable = true
        background = GradientDrawable().apply {
            cornerRadius = 28 * dp
            setColor(color(R.attr.mmSurfaceRaised))
        }
        setPadding((24 * dp).toInt(), (24 * dp).toInt(), (16 * dp).toInt(), (12 * dp).toInt())
        addView(TextView(activity).apply {
            text = title
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_HeadlineSmall)
            setTextColor(color(com.google.android.material.R.attr.colorOnSurface))
            setPadding(0, 0, (8 * dp).toInt(), (16 * dp).toInt())
        })
        if (message != null || body != null) addView(ScrollView(activity).apply {
            addView(content)
            setPadding(0, 0, (8 * dp).toInt(), 0)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        addView(LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(0, (8 * dp).toInt(), 0, 0)
            if (neutral != null) {
                addView(button(neutral, DialogInterface.BUTTON_NEUTRAL))
                addView(View(activity), LinearLayout.LayoutParams(0, 0, 1f))
            }
            if (negative != null) addView(button(negative, DialogInterface.BUTTON_NEGATIVE))
            if (positive != null) addView(button(positive, DialogInterface.BUTTON_POSITIVE))
        })
    }
    // across the screen's short edge, but for a small margin, upright and sideways alike
    val width = activity.resources.displayMetrics.let { minOf(it.widthPixels, it.heightPixels) } - (16 * dp).toInt()
    val frame = FrameLayout(activity).apply {
        setOnClickListener { dialog.cancel() }
        addView(card, FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER).apply { setMargins(0, (8 * dp).toInt(), 0, (8 * dp).toInt()) })
    }
    dialog.setContentView(SidewaysFrame(activity, null).apply {
        this.turn = turn
        follow = !upright && activity is Turns
        addView(frame)
    })
    dialog.setOnDismissListener { onClose(which) }
    dialog.window?.apply {
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        setDimAmount(.6f)
    }
    dialog.show()
    dialog.window?.hideStatusBarAndAwake()
    return dialog
}

// An error in a popup, readable in full, with the whole chain of causes. Share sends it with the stack trace, app version and device, for reporting.
fun showError(activity: Activity, title: String, error: Throwable, onClose: () -> Unit = {}) {
    val chain = generateSequence(error) { it.cause }.take(10).toList()
    val blocked = !LocalNetwork.granted(activity) && chain.any { it is java.net.SocketTimeoutException || it is java.net.ConnectException || it is java.net.NoRouteToHostException }
    val causes = (if (blocked) "${LocalNetwork.HINT}\n\n" else "") + chain.joinToString("\n") { "${it.javaClass.simpleName}: ${it.message.orEmpty()}" }
    cardDialog(activity, title, causes, positive = "OK", neutral = "Share") { which ->
        if (which == DialogInterface.BUTTON_NEUTRAL) {
            val version = runCatching { activity.packageManager.getPackageInfo(activity.packageName, 0).versionName }.getOrNull()
            val report = "$title\n\nmake memories $version, Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}\n\n${error.stackTraceToString()}"
            activity.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, "make memories: $title").putExtra(Intent.EXTRA_TEXT, report), "Share the error"))
        }
        onClose()
    }
}

// Shows a dialog and waits for the answer: DialogInterface.BUTTON_POSITIVE, _NEGATIVE or _NEUTRAL, or null when dismissed
suspend fun ask(activity: Activity, title: String, message: String?, positive: String, negative: String? = null, neutral: String? = null): Int? = suspendCancellableCoroutine { cont ->
    val dialog = cardDialog(activity, title, message, positive = positive, negative = negative, neutral = neutral) { if (cont.isActive) cont.resume(it) }
    cont.invokeOnCancellation { dialog.dismiss() }
}

// A list with checkboxes, all checked at first. Returns the checked indices, or null when cancelled.
suspend fun chooseMany(activity: Activity, title: String, items: List<String>, button: String): List<Int>? = suspendCancellableCoroutine { cont ->
    val boxes = items.map { item -> MaterialCheckBox(activity).apply {
        text = item
        isChecked = true
    } }
    val list = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        boxes.forEach { addView(it) }
    }
    val dialog = cardDialog(activity, title, body = list, positive = button, negative = "Keep") { which ->
        if (cont.isActive) cont.resume(if (which == DialogInterface.BUTTON_POSITIVE) items.indices.filter { boxes[it].isChecked } else null)
    }
    cont.invokeOnCancellation { dialog.dismiss() }
}

// Makes the view a card to tap, so it looks like it can be: tinted and outlined in the accent color, rounded, the press showing on it
fun <V : View> tapCard(view: V): V = view.apply {
    val dp = resources.displayMetrics.density
    val accent = MaterialColors.getColor(context, androidx.appcompat.R.attr.colorPrimary, Color.GRAY)
    background = GradientDrawable().apply {
        cornerRadius = 12 * dp
        setColor(accent and 0xFFFFFF or 0x1F000000)
        setStroke((1 * dp).toInt().coerceAtLeast(1), accent and 0xFFFFFF or 0x66000000)
    }
    foreground = RippleDrawable(ColorStateList.valueOf(accent and 0xFFFFFF or 0x40000000), null, GradientDrawable().apply {
        cornerRadius = 12 * dp
        setColor(Color.WHITE)
    })
    isClickable = true
}

// A list to pick one from, each choice a card to tap (tapCard): its text, or what row makes of it (given the index and what picks it).
// The index, -1 for the neutral button, or null when cancelled. upright: also over a photo shown sideways (see cardDialog). message: below the title.
suspend fun chooseOne(activity: Activity, title: String, items: List<CharSequence>, neutral: String? = null, upright: Boolean = false, message: String? = null, row: ((Int, () -> Unit) -> View)? = null): Int? = suspendCancellableCoroutine { cont ->
    val dp = activity.resources.displayMetrics.density
    var picked: Int? = null
    lateinit var dialog: Dialog
    val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    for (i in items.indices) {
        val pick = {
            picked = i
            dialog.dismiss()
        }
        column.addView(row?.invoke(i, pick) ?: tapCard(TextView(activity).apply {
            text = items[i]
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge)
            setTextColor(MaterialColors.getColor(activity, com.google.android.material.R.attr.colorOnSurface, Color.WHITE))
            setPadding((16 * dp).toInt(), (14 * dp).toInt(), (16 * dp).toInt(), (14 * dp).toInt())
            setOnClickListener { pick() }
        }), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = (8 * dp).toInt() })
    }
    dialog = cardDialog(activity, title, message, body = column, negative = "Cancel", neutral = neutral, upright = upright) { which ->
        if (which == DialogInterface.BUTTON_NEUTRAL) picked = -1
        if (cont.isActive) cont.resume(picked)
    }
    cont.invokeOnCancellation { dialog.dismiss() }
}

// A dialog for typing stays put, at the top, its card "top" from the screen's top edge, where the keyboard doesn't reach: left to Android, it
// is moved up when the keyboard comes, and its buttons' touch areas could end up above where they show (seen on Android 17). Before show().
fun Dialog.keepAboveKeyboard(top: Int, state: Int = WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED) {
    window?.run {
        setSoftInputMode(state or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        setGravity(Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        attributes = attributes.apply { y = top }
    }
}

// One-line text input; the text in "select" is preselected, ready to be typed over. above: shown over the input, scrolling with it where the
// room is short; the keyboard then only comes with a tap on the input, so it doesn't push what is shown out of sight. Null when cancelled.
// password: hidden as it is typed
suspend fun askText(activity: Activity, title: String, initial: String, select: IntRange?, button: String, above: View? = null, password: Boolean = false): String? = suspendCancellableCoroutine { cont ->
    val dp = activity.resources.displayMetrics.density
    val input = EditText(activity).apply {
        setText(initial)
        inputType = InputType.TYPE_CLASS_TEXT or if (password) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        isSingleLine = true
        if (select != null) setSelection(select.first, select.last + 1) else setSelection(initial.length)
    }
    val box = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding((24 * dp).toInt(), (8 * dp).toInt(), (24 * dp).toInt(), 0)
        if (above != null) addView(above, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = (8 * dp).toInt() })
        addView(input)
    }
    var answer: String? = null
    val dialog = MaterialAlertDialogBuilder(activity)
        .setTitle(title)
        .setView(if (above == null) box else ScrollView(activity).apply { addView(box) })
        .setPositiveButton(button) { _, _ -> answer = input.text.toString().trim().takeIf { it.isNotEmpty() } }
        .setNegativeButton("Cancel", null)
        .setOnDismissListener { if (cont.isActive) cont.resume(answer) }
        // no room above and below the card: the window is where it shows (see keepAboveKeyboard)
        .apply { if (above == null) setBackgroundInsetTop(0).setBackgroundInsetBottom(0) }
        .create()
    if (above == null) dialog.keepAboveKeyboard(activity.resources.displayMetrics.heightPixels / 10, WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
    else dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    dialog.show()
    dialog.window?.hideStatusBarAndAwake()
    if (above == null) input.requestFocus()
    cont.invokeOnCancellation { dialog.dismiss() }
}

// Offers to delete folders on a share that no longer hold any real file, not even in their subfolders (see Storage.hasFiles), together with the parents that held nothing else,
// up to but never including the root (a source folder). Folders on the phone are never offered.
// Lists every folder that goes and the useless files left in them (see Storage.junk), so it is clear what is deleted. Returns the deleted folders.
suspend fun offerEmptyFolders(activity: Activity, folders: Collection<String>, roots: List<String>): List<String> {
    val (tops, lines) = busy(activity, null) {
        val chains = folders.mapNotNull { f ->
            val root = roots.firstOrNull { f == it || f.startsWith("$it/") }?.takeIf { Storage.isSmb(it) } ?: return@mapNotNull null
            generateSequence(f) { it.substringBeforeLast('/') }
                .takeWhile { it.startsWith("$root/") }
                .takeWhile { d -> runCatching { Storage.exists(d) && !Storage.hasFiles(d) }.getOrDefault(false) }
                .toList().takeIf { it.isNotEmpty() }
        }
        // deleting the topmost folder of each chain takes everything inside with it
        val tops = chains.map { it.last() }.distinct().let { t -> t.filter { a -> t.none { b -> b != a && a.startsWith("$b/") } } }.sortedWith(::comparePaths)
        // each folder that goes, with its leftovers indented below it
        val lines = ArrayList<String>()
        fun walk(dir: String) {
            lines += displayPath(dir)
            runCatching { Storage.leftovers(dir) }.getOrDefault(emptyList()).forEach { lines += "      " + it.removePrefix("$dir/") }
            runCatching { Storage.subfolders(dir) }.getOrDefault(emptyList()).forEach(::walk)
        }
        tops.forEach(::walk)
        tops to lines
    }
    if (tops.isEmpty()) return emptyList()
    val count = lines.count { !it.startsWith(" ") }
    val title = if (count == 1) "Delete the empty folder?" else "Delete $count empty folders?"
    if (ask(activity, title, lines.joinToString("\n"), "Delete", "Keep") != DialogInterface.BUTTON_POSITIVE) return emptyList()
    // checked again: something may have put files there while the question was open
    val deleted = busy(activity, "Deleting…") { tops.filter { runCatching { !Storage.hasFiles(it) && run { Storage.deleteFolder(it); !Storage.exists(it) } }.getOrDefault(false) } }
    return deleted
}