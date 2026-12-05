package io.github.floydheld.makememories

import android.content.DialogInterface
import android.content.Intent
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.view.Gravity
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.job
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import org.json.JSONArray
import org.json.JSONObject

// Picks where a photo goes, <destination>/<year>/<yyyy.MM.dd event> (or an existing <year>/<NN description>), and marks it for moving there
// (see Mark): a tap on a folder that matches its date, a recent one or a shortcut, one picked in the browser, or a new one (New folder). The
// year is the photo's: the gallery makes sure it has a taken date before this opens. The photo stays where it is until the mark is applied
// (see Shovel); folders renamed here are renamed right away.
class MoveActivity : AppCompatActivity(), Turns {
    // turned like the gallery, and with the phone while the screen turns with it: the content, its dialogs and popups turned 90° either way
    // (see Turns); then in two columns (land)
    private lateinit var frame: SidewaysFrame
    override val turn get() = frame.turn
    private var land = false

    private lateinit var prefs: Prefs
    private lateinit var path: String
    private var photoDate: LocalDate = LocalDate.now()
    private var photoTime: LocalDateTime? = null
    // where photoTime comes from, like "Taken (EXIF)"
    private var dateSource: String? = null
    private var place = ""
    private var lat = Double.NaN
    private var lon = Double.NaN
    // whether the file has an EXIF taken date; null until known (from the gallery, or read here)
    private var hasTaken: Boolean? = null
    // what the gallery or this screen read of the file and the gallery's picture of it, for the info popup; dropped when the file changes
    private var meta: Meta? = null
    private var picture: Drawable? = null
    // the photo info on top, and the one in the folder browser
    private lateinit var header: PhotoHeader
    private var browseHeader: PhotoHeader? = null
    private lateinit var roots: List<Pair<String, String>>
    // the destination used last, where the browser starts and a new folder goes unless another is chosen
    private lateinit var root: Pair<String, String>
    // the folders go by the photo's year
    private val year get() = photoDate.year
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        AppTheme.applyTo(this)
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        roots = prefs.destinations
        path = intent.getStringExtra(EXTRA_PATH) ?: return finish()
        if (roots.isEmpty()) {
            toast("Add a destination folder in settings first")
            startActivity(Intent(this, SettingsActivity::class.java))
            return finish()
        }
        // turned like the gallery: sideways in two columns, turned 90° (nothing to type, so no keyboard in the way)
        frame = SidewaysFrame(this, null).apply {
            turn = intent.getIntExtra(EXTRA_TURN, 0)
            follow = true
            onTurned = { if ((turn != 0) != land) inflate() }
        }
        setContentView(frame)
        window.hideStatusBarAndAwake()
        // the band with the photo info reaches up to the top edge; turned, the screen's edges are the frame's to keep free
        ViewCompat.setOnApplyWindowInsetsListener(frame) { _, insets ->
            val bars = insets.edges()
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val dp = resources.displayMetrics.density
            if (land) {
                frame.updatePadding(bars.left, bars.top, bars.right, bars.bottom)
                findViewById<View>(R.id.root).updatePadding(bottom = (12 * dp).toInt())
                findViewById<View>(R.id.headerBand).updatePadding(top = (16 * dp).toInt())
            } else {
                frame.updatePadding(0, 0, 0, 0)
                findViewById<View>(R.id.root).updatePadding(left = bars.left, right = bars.right, bottom = maxOf(bars.bottom, ime.bottom) + (12 * dp).toInt())
                findViewById<View>(R.id.headerBand).updatePadding(top = bars.top + (16 * dp).toInt())
            }
            insets
        }

        root = roots.firstOrNull { it.second == prefs.lastRoot } ?: roots[0]

        val name = path.substringAfterLast('/')
        val knownTime = intent.getStringExtra(EXTRA_DATE)?.let(LocalDateTime::parse) ?: dateFromName(name)
        dateSource = if (intent.hasExtra(EXTRA_DATE)) intent.getStringExtra(EXTRA_DATE_SOURCE) else if (knownTime != null) "In file name" else null
        place = intent.getStringExtra(EXTRA_PLACE).orEmpty()
        lat = intent.getDoubleExtra(EXTRA_LAT, Double.NaN)
        lon = intent.getDoubleExtra(EXTRA_LON, Double.NaN)
        if (intent.hasExtra(EXTRA_HAS_TAKEN)) hasTaken = intent.getBooleanExtra(EXTRA_HAS_TAKEN, false)
        if (Handed.path == path) {
            meta = Handed.meta
            picture = Handed.picture
        }
        Handed.picture = null
        inflate()
        showHeader(knownTime)
        lookUpPlace()
        // the gallery hadn't read the file yet: it is read here, for the date, whether that is in the file, and where it was taken
        if (hasTaken == null) lifecycleScope.launch {
            val meta = io { runCatching { Storage.readMeta(Media(path)) }.getOrNull() } ?: return@launch
            this@MoveActivity.meta = meta
            hasTaken = meta.hasTaken
            lat = meta.lat ?: Double.NaN
            lon = meta.lon ?: Double.NaN
            if (knownTime == null && meta.date != null) dateSource = meta.dateSource
            showHeader(meta.date.takeIf { knownTime == null } ?: photoTime)
            lookUpPlace()
        }
        lifecycleScope.launch {
            if (knownTime == null) {
                // no date from the photo or its name: the file date it is
                val modified = withContext(Dispatchers.IO) { runCatching { Storage.times(path).modified }.getOrNull() }
                val time = LocalDateTime.ofInstant(Instant.ofEpochMilli(modified ?: System.currentTimeMillis()), ZoneId.systemDefault())
                // unless reading the file found its date meanwhile
                if (photoTime == null) {
                    dateSource = "File modified"
                    showHeader(time)
                }
            }
            buildChips()
        }.also { chipsJob = it }
        // opened by the gallery's button for the folder used last, as its date needs a word first (see MainActivity.move): asked at once,
        // cancelling it leaves the choice here
        if (savedInstanceState == null) intent.getStringExtra(EXTRA_TO)?.let(::moveTo)
    }

    // the folder lists as last shown, by their chip group: their label and the folders, to show them again in the other layout
    private val chipLists = LinkedHashMap<Int, Pair<Int, List<String>>>()

    // The layout for how the screen is turned: upright, or sideways in two columns. When it turns, the other one comes in, showing the same.
    private fun inflate() {
        val again = frame.childCount > 0
        land = frame.turn != 0
        frame.removeAllViews()
        frame.addView(layoutInflater.inflate(if (land) R.layout.activity_move_land else R.layout.activity_move, frame, false))
        ViewCompat.requestApplyInsets(frame)
        header = header(findViewById(R.id.header))
        if (land) {
            // sideways the folders flow over the room left in both columns: in the left one below the photo info, in the right one above the
            // buttons (see ColumnFlow)
            val dp = resources.displayMetrics.density
            val left = findViewById<View>(R.id.leftColumn)
            val right = findViewById<View>(R.id.rightColumn)
            val band = findViewById<View>(R.id.headerBand)
            val buttons = findViewById<View>(R.id.buttons)
            val side = (20 * dp).toInt()
            findViewById<View>(R.id.columns).addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                findViewById<ColumnFlow>(R.id.flow).areas = listOf(
                    Rect(left.left + side, band.bottom + (4 * dp).toInt(), left.right - side, left.bottom - (12 * dp).toInt()),
                    Rect(right.left + side, (4 * dp).toInt(), right.right - side, buttons.top - (12 * dp).toInt()),
                )
            }
        } else {
            // as many recent folders as fit on the screen, but always two rows of them: whenever the sections are taller than their room, the
            // oldest one goes, one at a time; with two rows left, they scroll
            val sections = findViewById<ViewGroup>(R.id.sections)
            sections.getChildAt(0).addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                val recent = findViewById<FillRows>(R.id.recent)
                if (v.height <= sections.height || recent.rowCount <= 2) return@addOnLayoutChangeListener
                v.beforeDraw { if (recent.rowCount > 2) recent.removeViewAt(0) }
            }
        }
        findViewById<View>(R.id.cancel).setOnClickListener { finish() }
        // a destination (asked for when there are several), starting at the photo's year in it (or the destination itself when the year has no
        // folder yet), with the photo info on top; the folder picked is where the photo goes
        findViewById<View>(R.id.browse).setOnClickListener {
            lifecycleScope.launch {
                val r = if (roots.size == 1) roots[0] else roots.getOrNull(chooseOne(this@MoveActivity, "Browse which destination?", roots.map { it.first }) ?: return@launch) ?: return@launch
                browse("${r.second}/$year", r)
            }
        }
        findViewById<View>(R.id.newFolder).setOnClickListener { newFolder() }
        if (!again) return
        showHeader(photoTime)
        showShortcuts()
        for ((group, shown) in chipLists.toList()) showChips(group, shown.first, shown.second)
    }

    // renamed files (old, new, old, new…) and whether the file changed (taken date, rotation), for the gallery to follow
    private val renamed = mutableListOf<String>()
    private var changed = false

    // the photo info popup; changes made there carry over to this screen and, when it closes, to the gallery
    private fun info() = showPhotoInfo(this, path, accent, meta, picture, onRenamed = { pairs ->
        for ((from, to) in pairs) {
            renamed += listOf(from, to)
            if (from == path) path = to
        }
        // a mark it had stays with it
        prefs.updateMarks { all -> all.map { m -> pairs.firstOrNull { it.first == m.path }?.let { m.copy(path = it.second) } ?: m } }
        meta = null
        showHeader(photoTime)
        report(false)
    }, onRedated = ::redated)

    // marked: the photo was marked for moving (see Prefs.marks)
    private fun report(marked: Boolean) = setResult(RESULT_OK, Intent().putExtra(EXTRA_RENAMED, renamed.toTypedArray()).apply {
        if (changed) putExtra(EXTRA_CHANGED, path)
        putExtra(EXTRA_MARKED, marked)
    })

    private val accent by lazy { intent.getIntExtra(EXTRA_ACCENT, TypedValue().also { theme.resolveAttribute(androidx.appcompat.R.attr.colorPrimary, it, true) }.data) }

    // The photo info as in the gallery (see PhotoHeader); a tap on it opens the info popup, one on the "no date set" warning sets the date
    private fun header(view: View) = PhotoHeader(view).also {
        view.setOnClickListener { info() }
        if (Storage.canAddTaken(path)) it.noDate.setOnClickListener {
            lifecycleScope.launch {
                val meta = meta ?: busy(this@MoveActivity, "Reading ${path.substringAfterLast('/')}") { runCatching { Storage.readMeta(Media(path)) }.getOrNull() }
                changeTaken(this@MoveActivity, path, meta)?.let(::redated)
            }
        }
    }

    private fun showHeader(time: LocalDateTime?) {
        photoTime = time
        if (time != null) photoDate = time.toLocalDate()
        findViewById<TextView>(R.id.newFolder).text = "New folder in $year"
        // dots until the file is read and the place looked up
        val line = if (hasTaken == null) null else placeLine(lat.takeUnless { it.isNaN() }, lon.takeUnless { it.isNaN() }, Places.cachedDetail(lat, lon))
        for (h in listOfNotNull(header, browseHeader)) h.show(path, time, dateSource, line, hasTaken == false, accent)
    }

    // The taken date was set or changed: the year of the shortcuts and the matching folders follow it
    private fun redated(time: LocalDateTime) {
        changed = true
        hasTaken = true
        meta = null
        dateSource = if (Media(path).isVideo) "Recorded (video)" else "Taken (EXIF)"
        showHeader(time)
        showShortcuts()
        chipsJob?.cancel()
        chipsJob = lifecycleScope.launch { buildChips() }
        report(false)
    }

    private var chipsJob: Job? = null

    // The gallery may not have the place name yet: look it up from the photo's GPS position, for the header and a new folder's name
    private fun lookUpPlace() {
        if (place.isNotEmpty() || lat.isNaN() || lon.isNaN()) return
        lifecycleScope.launch {
            place = Places.lookUp(this@MoveActivity, lat, lon)
            showHeader(photoTime)
        }
    }

    // Below the shortcuts the folders matching the photo's date (see matching), then the recent ones, oldest first, so the one used last is last,
    // right above the buttons. Recent are only those that never show among the matching ones (no date of their own: "Scans", "2024.05.01 Rome/
    // day 2", "12 Kids"), used within the last days set in settings (see Prefs.recentDays). The matching ones show at once as last seen (see
    // Seen), with the folders marked photos go to that aren't made yet; a year folder never read before is read first, in the background,
    // without blocking the screen (on a slow or unreachable share this can take long), and each is read again once while the app runs, for
    // what changed elsewhere.
    private suspend fun buildChips() = coroutineScope {
        val loading = listOf(findViewById<View>(R.id.chipsLoading), findViewById(R.id.chipsLoadingText))
        // also when replaced by a newer search
        coroutineContext.job.invokeOnCompletion { runOnUiThread { loading.forEach { it.isVisible = false } } }
        val from = photoDate.minusDays(30)
        val to = photoDate.plusDays(7)
        val since = System.currentTimeMillis() - prefs.recentDays * 86_400_000L
        val used = prefs.history.filter { (f, at) -> at >= since && !canMatch(f) }.map { it.first }
        showShortcuts()
        showChips(R.id.recent, R.id.recentLabel, (used - shortcutFolders).reversed())
        // only the year folders of those dates are read, in full, as their folders' dates may be written in any way
        val dirs = roots.flatMap { (_, r) -> (from.year..to.year).map { "$r/$it" } }
        // folders photos are marked for that aren't made yet (until the marks are applied, see Shovel) match too, as the folders in their year folder
        val marked = prefs.marks.mapNotNull { it.to }.flatMap { t -> dirs.filter { t.startsWith("$it/") }.map { "$it/" + t.removePrefix("$it/").substringBefore('/') } }
        val show = { showChips(R.id.matches, R.id.matchLabel, matching((dirs.flatMap { Seen.known(it).orEmpty() } + marked).distinct(), from, to) - shortcutFolders) }
        show()
        val unread = dirs.filter { Seen.known(it) == null }
        val spin = if (unread.isEmpty()) null else launch {
            delay(500)
            loading.forEach { it.isVisible = true }
        }
        val again = dirs.filter { Seen.unchecked(it) }
        if (again.isNotEmpty()) {
            withContext(Dispatchers.IO) { again.map { async { Seen.read(it) } }.awaitAll() }
            spin?.cancel()
            loading.forEach { it.isVisible = false }
            show()
        }
    }

    // Of the folders in year folders: those with only the photo's year in their name ("2025 mixed") in its year folder, then the event folders
    // dated from a month before the photo to a week after it (as checkDates accepts them), oldest first
    private fun matching(folders: List<String>, from: LocalDate, to: LocalDate) = folders.mapNotNull { f ->
        val name = f.substringAfterLast('/')
        val d = eventFolder(name)?.date
        when {
            d != null -> if (d < from || d > to) null else f to d
            // as early as can be, so they come first
            f.substringBeforeLast('/').endsWith("/$year") && YEAR_FOLDER.find(name)?.groupValues?.get(1)?.toInt() == year -> f to LocalDate.MIN
            else -> null
        }
    }.sortedWith(compareBy({ it.second }, { it.first.substringAfterLast('/').lowercase() })).map { it.first }

    // whether the folder can show among the matching ones for some photo: right in a year folder of a destination, dated or named by a year
    private fun canMatch(f: String): Boolean {
        val r = roots.filter { f.startsWith(it.second + "/") }.maxByOrNull { it.second.length } ?: return false
        val parts = f.removePrefix(r.second + "/").split('/')
        return parts.size == 2 && parts[0].matches(Regex("""(19|20)\d\d""")) && (eventFolder(parts[1]) != null || YEAR_FOLDER.matches(parts[1]))
    }

    private fun showChips(group: Int, label: Int, folders: List<String>) {
        chipLists[group] = label to folders
        findViewById<View>(label).isVisible = folders.isNotEmpty()
        putChips(group, label, folders.map(::folderChip))
    }

    // the chips of a list below its label: upright in their own rows (the group), sideways into the flow over both columns
    private fun putChips(group: Int, label: Int, chips: List<View>) {
        val flow = findViewById<ColumnFlow?>(R.id.flow)
        if (flow != null) return flow.setChips(group, findViewById(label), chips)
        val rows = findViewById<ViewGroup>(group)
        rows.removeAllViews()
        rows.isVisible = chips.isNotEmpty()
        chips.forEach(rows::addView)
    }

    // tap moves there, hold renames the folder first
    // named by what is below the year folder: the event, and the folders inside it if it is one of those
    private fun folderChip(f: String) = roots.filter { f.startsWith(it.second + "/") }.maxByOrNull { it.second.length }.let { r ->
        val below = r?.let { f.removePrefix(it.second + "/").substringAfter('/') } ?: f.substringAfterLast('/')
        compactChip(if (roots.size > 1 && r != null) "${r.first} · $below" else below)
    }.apply {
        setOnClickListener { moveTo(f) }
        // holding it: rename it (then move there), or browse it
        setOnLongClickListener {
            lifecycleScope.launch {
                when (chooseOne(this@MoveActivity, f.substringAfterLast('/'), listOf("Rename, then move here", "Browse"))) {
                    0 -> renameThenMove(f)
                    1 -> browse(f, roots.filter { f.startsWith(it.second + "/") }.maxByOrNull { it.second.length } ?: root)
                }
            }
            true
        }
    }

    // The folder browser in the destination r, starting at start (or the nearest folder above it that is there), with the photo info on top;
    // the folder picked is where the photo goes. Upright, as it has a keyboard for new folders.
    private fun browse(start: String, r: Pair<String, String>) {
        val view = layoutInflater.inflate(R.layout.photo_header, null)
        browseHeader = header(view)
        showHeader(photoTime)
        // folders renamed there: the lists show them by their new names
        val renames = Storage.renamed.size
        pickFolder(this, start, listOf(r), view, use = "Move here", onClosed = {
            if (Storage.renamed.size != renames) {
                chipsJob?.cancel()
                chipsJob = lifecycleScope.launch { buildChips() }
            }
        }) { picked -> moveTo(picked) }
    }

    // is the photo's folder already an album folder, <year>/<event or numbered>?
    private fun fromFolder(): Boolean {
        val parent = path.substringBeforeLast('/').substringAfterLast('/')
        val grand = path.substringBeforeLast('/').substringBeforeLast('/').substringAfterLast('/')
        return grand.matches(Regex("""(19|20)\d\d""")) && (eventFolder(parent) != null || NUMBERED_FOLDER.matches(parent))
    }

    // A new folder in the photo's year: in which destination (when there are several) and its name, at first the photo's folder's when that is
    // an album folder already, else "<date> <place>", with the part after the date selected to type over
    private fun newFolder() {
        val dp = resources.displayMetrics.density
        var chosen = root
        val chips = ChipGroup(this).apply {
            isSingleSelection = true
            isSelectionRequired = true
            isVisible = roots.size > 1
            for (r in roots) addView(Chip(this@MoveActivity, null, R.attr.mmChoiceChipStyle).apply {
                text = r.first
                isCheckable = true
                isCheckedIconVisible = false
                id = View.generateViewId()
                isChecked = r == chosen
                setOnClickListener { chosen = r }
            })
        }
        val parent = path.substringBeforeLast('/').substringAfterLast('/')
        val suggested = if (fromFolder()) parent else photoDate.format(FOLDER_DATE) + " " + place
        val input = EditText(this).apply {
            background = AppCompatResources.getDrawable(context, R.drawable.field_bg)
            setPadding((14 * dp).toInt(), (14 * dp).toInt(), (14 * dp).toInt(), (14 * dp).toInt())
            hint = "${photoDate.format(FOLDER_DATE)} Event name"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_DONE
            // a long name wraps onto more lines, and the keyboard's key still moves (one line by its input type, so wrapping is turned on after)
            setHorizontallyScrolling(false)
            // always three lines tall; a longer name scrolls
            setLines(3)
            gravity = Gravity.TOP or Gravity.START
            setText(suggested)
            setSelection((eventFolder(suggested)?.nameStart ?: (suggested.indexOf(' ') + 1)).coerceIn(0, suggested.length), suggested.length)
        }
        val view = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((24 * dp).toInt(), (8 * dp).toInt(), (24 * dp).toInt(), 0)
            addView(chips)
            addView(TextView(this@MoveActivity).apply {
                text = "In the $year folder"
                setTextColor(TypedValue().also { theme.resolveAttribute(com.google.android.material.R.attr.colorOnSurfaceVariant, it, true) }.data)
                setPadding(0, (8 * dp).toInt(), 0, (6 * dp).toInt())
            })
            addView(input)
        }
        // as wide as the screen, but for a small margin; at the top, below the photo info (sideways a little below the edge), out of the
        // keyboard's way (see keepAboveKeyboard)
        val dialog = MaterialAlertDialogBuilder(this).setTitle("New folder").setView(view).setPositiveButton("Move", null).setNegativeButton("Cancel", null)
            .setBackgroundInsetStart((8 * dp).toInt()).setBackgroundInsetEnd((8 * dp).toInt()).setBackgroundInsetTop(0).setBackgroundInsetBottom(0).create()
        val band = findViewById<View>(R.id.headerBand)
        dialog.keepAboveKeyboard(if (land) (24 * dp).toInt() else IntArray(2).also { band.getLocationOnScreen(it) }[1] + band.height + (8 * dp).toInt())
        // "2024.05.01 Rome" or, for a folder inside it, "2024.05.01 Rome/day 2"
        val go = {
            val name = input.text.toString().trim().trim('/')
            val bad = if (name.isEmpty()) "Enter a folder name" else name.split('/').firstNotNullOfOrNull { badName(it, Storage.isSmb(chosen.second)) }
            if (bad != null) toast(bad)
            else {
                dialog.dismiss()
                moveTo("${chosen.second}/$year/$name")
            }
        }
        dialog.setOnShowListener { dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener { go() } }
        input.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) go()
            action == EditorInfo.IME_ACTION_DONE
        }
        dialog.show()
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.window?.hideStatusBarAndAwake()
        // the keyboard right away, to type the name
        input.requestFocus()
        input.post { dialog.window?.let { WindowCompat.getInsetsController(it, input).show(WindowInsetsCompat.Type.ime()) } }
    }

    // the folders the shortcuts stand for, which the other lists leave out
    private var shortcutFolders = setOf<String>()

    // first the shortcuts from settings, each in its destination, in the photo's year
    private fun showShortcuts() {
        // each folder once: not again when two shortcuts come out the same
        val shown = mutableSetOf<String>()
        shortcutFolders = shown
        val chips = mutableListOf<View>()
        for ((template, destination) in prefs.shortcuts) {
            val name = template.replace("<year>", year.toString())
            if (!shown.add("$destination/$year/$name")) continue
            val label = roots.firstOrNull { it.second == destination }?.first ?: displayPath(destination)
            chips += compactChip("$label · $name").apply { setOnClickListener { moveTo("$destination/$year/$name") } }
        }
        findViewById<View>(R.id.shortcutLabel).isVisible = chips.isNotEmpty()
        putChips(R.id.shortcuts, R.id.shortcutLabel, chips)
    }

    // a chip without the extra room for a finger around it, so lists of them stay short
    private fun compactChip(label: String) = Chip(this).apply {
        text = label
        setEnsureMinTouchTargetSize(false)
        chipMinHeight = 36 * resources.displayMetrics.density
    }

    private fun moveTo(folder: String) {
        if (busy) return
        busy = true
        lifecycleScope.launch {
            try {
                // photos need a taken date for Immich to date them right: without one, it is asked for first
                // the gallery knows when there is one; only then the file needn't be read
                if (Storage.canAddTaken(path) && hasTaken != true) {
                    val meta = this@MoveActivity.meta ?: io { Storage.readMeta(Media(path)) }
                    if (meta != null && !meta.hasTaken) offerTaken(this@MoveActivity, path, meta) { time ->
                        changed = true
                        hasTaken = true
                        this@MoveActivity.meta = null
                        dateSource = if (Media(path).isVideo) "Recorded (video)" else "Taken (EXIF)"
                        showHeader(time)
                        report(false)
                    } ?: return@launch
                }
                val f = checkDates(folder) ?: return@launch
                markMove(prefs, path, f)
                report(true)
                finish()
            } finally {
                busy = false
            }
        }
    }

    // Event folders carry the date the event started. A photo earlier, or more than a month later, doesn't fit: offer to change the folder's date
    // to the photo's (first, as up to a week earlier most likely means the event started earlier), the photo's to the folder's, or to move it as
    // it is. Returns the folder to use, or null to stop.
    private suspend fun checkDates(folder: String): String? {
        // the event folder is the first one in the path named for a date, however deep the destination's folders go; a folder inside it goes by
        // its date and moves along when it is renamed
        val parts = folder.split('/')
        val k = parts.indexOfFirst { eventFolder(it) != null }
        if (k < 0) return folder
        if (k < parts.size - 1) {
            val event = parts.take(k + 1).joinToString("/")
            return checkDates(event)?.let { it + folder.removePrefix(event) }
        }
        val event = eventFolder(folder.substringAfterLast('/')) ?: return folder
        val folderDate = event.date
        val days = ChronoUnit.DAYS.between(folderDate, photoDate)
        if (eventFits(folder, photoDate)) return folder
        val newName = event.redated(photoDate)
        val exists = io { Storage.exists(folder) } ?: return null
        // the photo's time of day stays
        val redate = folderDate.atTime(photoTime?.toLocalTime() ?: LocalTime.NOON)
        val photo = photoTime?.format(DATE_TIME) ?: photoDate.format(FOLDER_DATE)
        val message = if (days in -7..-1) "This photo is from $photo, ${-days} ${if (days == -1L) "day" else "days"} before ${event.dateText}. The folder date is the day the event started." else "This photo is from $photo, the folder from ${folderDate.format(FOLDER_DATE)}."
        val choices = listOfNotNull<Pair<String, suspend () -> String?>>(
            (if (exists) "Rename the folder to $newName" else "Use $newName instead") to {
                // in the photo's year folder when it is in a year folder, as renameFolder does
                val parent = folder.substringBeforeLast('/')
                if (exists) renameFolder(folder, newName) else if (parent.substringAfterLast('/').matches(Regex("""(19|20)\d\d"""))) "${parent.substringBeforeLast('/')}/${photoDate.year}/$newName" else "$parent/$newName"
            },
            ("Change the photo's date to ${redate.format(DATE_TIME)}" to suspend {
                val file = path.substringAfterLast('/')
                runCatching { busy(this, "Changing the date of $file") { Storage.setTaken(this, path, redate) } }.onFailure { showError(this, "Couldn't change the date of $file", it) }.getOrNull()?.let {
                    redated(redate)
                    folder
                }
            }).takeIf { Storage.canSetTaken(path) },
            "Move it to ${event.dateText} as it is" to { folder },
        )
        return choices[chooseOne(this, if (days < 0) "Earlier than the folder" else "Dates don't match", choices.map { it.first }, message = message) ?: return null].second()
    }

    // Renames the folder; when it is in a year folder and the new date is in another year, it moves to that one. Returns the new path, or null if
    // that failed.
    private suspend fun renameFolder(folder: String, newName: String): String? {
        val parent = folder.substringBeforeLast('/')
        val year = eventFolder(newName)?.date?.year
        val to = if (year != null && parent.substringAfterLast('/').matches(Regex("""(19|20)\d\d"""))) "${parent.substringBeforeLast('/')}/$year/$newName" else "$parent/$newName"
        if (to == folder) return folder
        // the recent folders and the photos marked for it follow (see Storage.renameFolder)
        val paths = io { Storage.renameFolder(folder, to) } ?: return null
        Storage.tellMediaStore(this, paths)
        return to
    }

    private fun renameThenMove(folder: String) {
        if (busy) return
        lifecycleScope.launch {
            val name = folder.substringAfterLast('/')
            if (io { Storage.exists(folder) } != true) return@launch toast("$name doesn't exist yet, so there is nothing to rename")
            val from = eventFolder(name)?.nameStart ?: (name.indexOf(' ') + 1)
            val newName = askText(this@MoveActivity, "Rename $name", name, from until name.length, "Rename and move") ?: return@launch
            badName(newName, Storage.isSmb(folder))?.let { return@launch toast(it) }
            renameFolder(folder, newName)?.let(::moveTo)
        }
    }

    // runs file or network work in the background; on failure shows the error and returns null
    private suspend fun <T> io(block: () -> T): T? = busy(this, null) { runCatching(block) }.onFailure { showError(this, "Couldn't access the folders", it) }.getOrNull()

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    companion object {
        const val EXTRA_PATH = "path"
        const val EXTRA_DATE = "date"
        const val EXTRA_DATE_SOURCE = "dateSource"
        const val EXTRA_PLACE = "place"
        const val EXTRA_MARKED = "marked"
        const val EXTRA_RENAMED = "renamed"
        const val EXTRA_CHANGED = "changed"
        const val EXTRA_HAS_TAKEN = "hasTaken"
        const val EXTRA_ACCENT = "accent"
        const val EXTRA_LAT = "lat"
        const val EXTRA_LON = "lon"
        const val EXTRA_TURN = "turn"
        // the folder to move it to right away, asking about its date (see checkDates)
        const val EXTRA_TO = "to"
    }
}

// Marks the photo for moving to the folder instead of what it was marked for before; the folder counts as used from now on, and its
// destination is where the move window starts next time
fun markMove(prefs: Prefs, path: String, folder: String) {
    prefs.updateMarks { all -> all.filter { it.path != path } + Mark(path, folder) }
    prefs.history = listOf(folder to System.currentTimeMillis()) + prefs.history
    prefs.destinations.filter { folder.startsWith(it.second + "/") }.maxByOrNull { it.second.length }?.let { prefs.lastRoot = it.second }
}

// Whether a photo from that day fits the event folder the folder is in or below, as it is: from the day the event started to a month later
// (see MoveActivity.checkDates); any day fits a folder that isn't in an event folder
fun eventFits(folder: String, date: LocalDate): Boolean {
    val event = folder.split('/').firstNotNullOfOrNull(::eventFolder) ?: return true
    return ChronoUnit.DAYS.between(event.date, date) in 0..30
}

// Whether the folder's own name carries a date or a year ("2024.05.01 Rome", "2024 Summer"); the gallery offers those without ("Herbst",
// "Scans", "day 2") for photos of any day (see MainActivity.fitting)
fun namesDate(folder: String) = folder.substringAfterLast('/').let { eventFolder(it) != null || YEAR_FOLDER.matches(it) }

// Whether a photo from that day may belong in the folder: in an event folder from a week before the event's date (it may have started earlier,
// see MoveActivity.checkDates) to a month after it, across the new year too; else in the year folder of its year (see yearFits)
fun mayBelong(folder: String, date: LocalDate, destinations: List<Pair<String, String>>): Boolean {
    val event = folder.split('/').firstNotNullOfOrNull(::eventFolder) ?: return yearFits(folder, date, destinations)
    return ChronoUnit.DAYS.between(event.date, date) in -7..30
}

// Whether a photo from that day belongs in the year folder (right below its destination) the folder is in: one of the same year; any day fits a
// folder that isn't in a year folder
fun yearFits(folder: String, date: LocalDate, destinations: List<Pair<String, String>>): Boolean {
    val r = destinations.filter { folder.startsWith(it.second + "/") }.maxByOrNull { it.second.length } ?: return true
    val year = folder.removePrefix(r.second + "/").substringBefore('/').takeIf { it.matches(Regex("""(19|20)\d\d""")) }?.toInt() ?: return true
    return year == date.year
}

// The folders in the destinations' year folders, as the move window found them (see MoveActivity.buildChips), kept on the phone: the
// destinations are an archive where little changes. What the app makes, renames or deletes there is kept up to date right away; each year
// folder is read again once while the app runs, in the background, for what changed elsewhere.
object Seen {
    private val file by lazy { File(Smb.context.filesDir, "seen-folders.json") }
    // year folder -> the folders in it
    private val folders by lazy {
        java.util.concurrent.ConcurrentHashMap<String, List<String>>().apply {
            runCatching { JSONObject(file.readText()).let { o -> o.keys().forEach { k -> o.getJSONArray(k).let { a -> put(k, List(a.length()) { a.getString(it) }) } } } }
        }
    }
    // the year folders read while the app runs
    private val checked = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun known(dir: String): List<String>? = folders[dir]
    fun unchecked(dir: String) = dir !in checked

    // reads it again; kept as it was when that doesn't work (offline)
    fun read(dir: String) {
        // a year folder that isn't there (yet) has none
        val found = runCatching { Storage.subfolders(dir) }.getOrNull() ?: emptyList<String>().takeIf { runCatching { !Storage.exists(dir) }.getOrDefault(false) } ?: return
        checked += dir
        if (folders.put(dir, found) != found) save()
    }

    // a folder made: it and the folders above it, as far as they are in a known year folder
    fun added(folder: String) {
        var changed = false
        for (dir in folders.keys) if (folder.startsWith("$dir/")) {
            val child = dir + "/" + folder.removePrefix("$dir/").substringBefore('/')
            folders.computeIfPresent(dir) { _, list -> if (child in list) list else (list + child).sortedWith(::naturalCompare).also { changed = true } }
        }
        if (changed) save()
    }

    fun renamed(from: String, to: String) {
        removed(from)
        added(to)
    }

    // a folder gone: out of its year folder, and when it is a year folder (or above one), those go
    fun removed(folder: String) {
        var changed = false
        for (dir in folders.keys) {
            if (dir == folder || dir.startsWith("$folder/")) changed = folders.remove(dir) != null || changed
            else folders.computeIfPresent(dir) { _, list -> if (folder in list) (list - folder).also { changed = true } else list }
        }
        if (changed) save()
    }

    @Synchronized private fun save() {
        val tmp = File(file.path + ".new")
        tmp.writeText(JSONObject(folders.mapValues { JSONArray(it.value) }).toString())
        tmp.renameTo(file)
    }
}

// a folder named by a year, maybe with more after it: "2025", "2025 mixed" (an event folder like "2025.05.01 Rome" matches too, so that is
// told apart first)
private val YEAR_FOLDER = Regex("""^((?:19|20)\d\d)(?:\D.*)?$""")
