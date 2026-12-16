package io.github.floydheld.makememories

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.graphics.drawable.Drawable
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.view.ContextThemeWrapper
import androidx.core.view.isVisible
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.io.File
import org.json.JSONObject
import com.google.android.material.checkbox.MaterialCheckBox
import android.Manifest
import android.os.Environment
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.view.View
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.activity.result.contract.ActivityResultContracts
import android.content.DialogInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider

class SettingsActivity : AppCompatActivity() {
    private lateinit var prefs: Prefs
    // what the page is built into (see build), and while a group or a tile is built, that (see group, pane)
    private lateinit var root: LinearLayout
    private lateinit var list: LinearLayout
    private lateinit var scroll: ScrollView
    // where the list was scrolled to before the activity was recreated, e.g. for a new theme; put back after the first build
    private var restoreScroll = 0
    // the sync with Immich on top of the Immich page (see syncPanel), kept across builds as it shows what is going on
    private val syncButton by lazy { MaterialButton(this).apply { setOnClickListener { if (syncing) ImmichSync.stop(this@SettingsActivity) else askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) } } }
    private val syncStatus by lazy { TextView(this).apply { setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium) } }
    private val syncProgress by lazy { LinearProgressIndicator(this).apply { isVisible = false } }
    private val resultsButton by lazy {
        MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Changed descriptions"
            setOnClickListener { startActivity(Intent(this@SettingsActivity, ImmichResultsActivity::class.java)) }
        }
    }
    private val syncPanel by lazy {
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(syncButton, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = (8 * dp).toInt() })
                addView(resultsButton)
            })
            addView(syncProgress, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = (8 * dp).toInt() })
            addView(syncStatus, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = (8 * dp).toInt() })
        }
    }
    private var syncing = false
    private var syncInfo: WorkInfo? = null
    // the notification shows how far the sync got; it runs without too
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ImmichSync.start(this) }
    private val dp get() = resources.displayMetrics.density
    private val accent get() = themeColor(androidx.appcompat.R.attr.colorPrimary)

    // the passwords and API keys sealed for the file being exported (see export), while its place is chosen
    private var sealed: JSONObject? = null

    private val exportFile = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val secrets = sealed
        sealed = null
        if (uri == null) return@registerForActivityResult
        runCatching { contentResolver.openOutputStream(uri)!!.use { it.write(prefs.export(secrets).toByteArray()) } }
            .onSuccess { Toast.makeText(this, if (secrets != null) "Settings exported, with the passwords and API keys" else "Settings exported, without passwords and API keys", Toast.LENGTH_LONG).show() }
            .onFailure { showError(this, "Couldn't export the settings", it) }
    }

    // Exporting: with the SMB passwords and Immich API keys, sealed with a password for the file typed twice, or without them
    private fun export() = lifecycleScope.launch {
        val has = prefs.servers.any { Secret.decrypt(it.password) != null } || prefs.immichKeys.isNotEmpty()
        if (has) {
            when (ask(this@SettingsActivity, "Passwords and API keys too?", "With them, the file gets a password of its own: they are encrypted with it, and it is asked for when the file is imported. Without them, they have to be entered again after importing.", "With them", "Without", "Cancel")) {
                DialogInterface.BUTTON_POSITIVE -> {
                    val password = askText(this@SettingsActivity, "Password for the file", "", null, "Next", password = true) ?: return@launch
                    val again = askText(this@SettingsActivity, "The password again", "", null, "Export", password = true) ?: return@launch
                    if (again != password) return@launch Toast.makeText(this@SettingsActivity, "The passwords differ. Nothing was exported.", Toast.LENGTH_LONG).show()
                    sealed = busy(this@SettingsActivity, "Encrypting…") { Secret.seal(prefs.secrets(), password) }
                }
                DialogInterface.BUTTON_NEGATIVE -> sealed = null
                else -> return@launch
            }
        }
        exportFile.launch("make-memories-settings-${java.time.LocalDate.now().format(FOLDER_DATE)}.json")
    }

    private val importFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val text = withContext(Dispatchers.IO) { runCatching { contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() } } }.getOrElse { return@launch showError(this@SettingsActivity, "Couldn't read the file", it) }
            val sealed = runCatching { JSONObject(text).optJSONObject("secrets") }.getOrNull()
            if (ask(this@SettingsActivity, "Replace all settings?", "The current settings are replaced by the ones in the file." + if (sealed != null) "" else " It has no passwords and API keys: they have to be entered again afterwards.", "Replace", "Cancel") != DialogInterface.BUTTON_POSITIVE) return@launch
            // the passwords and keys, with the file's password; asked again when wrong, left out when cancelled
            var secrets: String? = null
            while (sealed != null) {
                val password = askText(this@SettingsActivity, "The file's password", "", null, "Open", password = true) ?: break
                secrets = busy(this@SettingsActivity, "Decrypting…") { Secret.open(sealed, password) }
                if (secrets != null) break
                Toast.makeText(this@SettingsActivity, "Wrong password", Toast.LENGTH_SHORT).show()
            }
            runCatching {
                prefs.import(text)
                secrets?.let(prefs::restoreSecrets)
            }
                .onSuccess {
                    Toast.makeText(this@SettingsActivity, if (secrets != null) "Settings imported, with the passwords and API keys" else "Settings imported. Enter the SMB passwords (Edit) and the Immich API keys again.", Toast.LENGTH_LONG).show()
                    // the theme may have changed
                    recreate()
                }
                .onFailure { showError(this@SettingsActivity, "Couldn't import the settings", it) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        AppTheme.applyTo(this)
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        restoreScroll = savedInstanceState?.getInt(KEY_SCROLL) ?: 0
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * dp).toInt(), 0, (16 * dp).toInt(), (24 * dp).toInt())
        }
        list = root
        // the settings scroll; below them, always in view, the way back
        val screen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(themeColor(com.google.android.material.R.attr.colorSurface))
            scroll = ScrollView(this@SettingsActivity).apply { addView(root) }
            addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            // on with the tour, filled; back, quieter
            addView((if (chapter != null) MaterialButton(this@SettingsActivity) else MaterialButton(this@SettingsActivity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)).apply {
                text = if (chapter != null) "Continue the tour" else "Back"
                setOnClickListener { finish() }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { setMargins((20 * dp).toInt(), (4 * dp).toInt(), (20 * dp).toInt(), (12 * dp).toInt()) })
        }
        ViewCompat.setOnApplyWindowInsetsListener(screen) { v, insets ->
            val b = insets.edges()
            v.updatePadding(b.left, b.top, b.right, b.bottom)
            insets
        }
        setContentView(screen)
        window.hideStatusBarAndAwake()
        if (page == PAGE_IMMICH) WorkManager.getInstance(this).getWorkInfosForUniqueWorkLiveData(ImmichSync.WORK_NAME).observe(this) { infos -> showSync(infos.lastOrNull()) }
    }

    override fun onResume() {
        super.onResume()
        build()
        if (restoreScroll > 0) {
            val y = restoreScroll
            restoreScroll = 0
            scroll.post { scroll.scrollTo(0, y) }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_SCROLL, scroll.scrollY)
    }

    // The page shown: the main page with a card for each part, or one part (PAGE_*). Opened by the tour at the end of one of its chapters (see
    // TourActivity.Bridge.settings), the page of that chapter, and the way back is the way on with the tour.
    private val chapter by lazy { intent.getStringExtra(EXTRA_CHAPTER)?.takeIf { it in CHAPTERS } }
    private val page by lazy { intent.getStringExtra(EXTRA_PAGE) ?: chapter }

    private fun build() {
        list = root
        root.removeAllViews()
        when (page) {
            PAGE_LOCATIONS -> buildLocations()
            PAGE_IMMICH -> buildImmich()
            PAGE_YOURS -> buildYours()
            PAGE_ADVANCED -> buildAdvanced()
            PAGE_SHORTCUTS -> buildShortcuts()
            PAGE_SMB -> buildShares()
            PAGE_SOURCES -> buildSources()
            PAGE_DESTINATIONS -> buildDestinations()
            PAGE_PLACE -> buildPlace()
            else -> buildMain()
        }
    }

    private fun buildPlace() {
        title("Place line", "What the line under the date says about where a photo was taken, from the least precise to the most; also the name proposed for a new folder. Next to each, what it is at Neuschwanstein Castle, or at a random photo of yours.")
        placeLevels()
    }

    private fun buildShares() {
        title("Network locations", "Shares on a NAS or computer (SMB) that source and destination folders can be on: add one here before picking folders on it. Passwords are stored encrypted.")
        group {
            // after importing settings, passwords have to be entered again
            for (s in prefs.servers) item(R.drawable.ic_lan, "${s.host}/${s.share}", s.user.ifEmpty { "Guest" } + if (Secret.decrypt(s.password) == null) " · password needed: tap to enter it" else "",
                end = remove("${s.host}/${s.share}", "Folders on it can't be reached until it is added again. Nothing on it is deleted.") { prefs.servers = prefs.servers - s }) { editServer(s, null) }
            add("Add network location") { editServer(null, null) }
        }
    }

    private fun buildSources() {
        title("Source folders", "Photos to sort are shown from these folders and all their subfolders.")
        byPlace(prefs.sources, { it }) { s, rest ->
            item(R.drawable.ic_photo_library, rest.substringAfterLast('/').ifEmpty { "All of it" }, rest, end = remove(rest.substringAfterLast('/').ifEmpty { displayPath(s) }, "Its photos are no longer shown. Nothing is deleted.") { prefs.sources = prefs.sources - s }) {
                pickFolder(this, s, null, use = "Use this folder instead") { p ->
                    if (p == s || overlaps(p, except = s)) return@pickFolder
                    prefs.sources = prefs.sources.map { if (it == s) p else it }
                    build()
                }
            }
        }
        group {
            add("Add source folder") {
                pickFolder(this, null, null) { p ->
                    if (overlaps(p)) return@pickFolder
                    prefs.sources = prefs.sources + p
                    build()
                }
            }
        }
    }

    private fun buildDestinations() {
        title("Destination folders", "Your albums: photos are moved into these, as <year>/<yyyy.MM.dd event>. Each has a short name for the move window.")
        byPlace(prefs.destinations, { it.second }) { d, rest ->
            item(R.drawable.ic_folder_move, d.first, rest, end = remove(d.first, "It is no longer offered in the move window. Nothing in it is deleted.") { prefs.destinations = prefs.destinations - d }) { editDestination(d) }
        }
        group {
            add("Add destination folder") {
                pickFolder(this, null, null) { p ->
                    if (overlaps(p)) return@pickFolder
                    lifecycleScope.launch {
                        val name = askText(this@SettingsActivity, "Name for this destination", p.substringAfterLast('/'), null, "Add") ?: return@launch
                        prefs.destinations = prefs.destinations + (name to p)
                        build()
                    }
                }
            }
        }
    }

    // The shortcuts (see Prefs.shortcuts), under their destination
    private fun buildShortcuts() {
        title("Shortcuts", "Folders offered first in the move window, each in its destination's year folder, like \"<year> Mixed\": <year> stands for the photo's year. Without any, the move window shows none.")
        // under their destination, in the order the destinations show above; those of a destination no longer there last, under its folder
        val destinations = prefs.destinations.sortedWith(compareBy({ Storage.isSmb(it.second) }, { displayPath(it.second).substringBefore('/').lowercase() }))
        for ((dest, shortcuts) in prefs.shortcuts.groupBy { it.second }.entries.sortedBy { e -> destinations.indexOfFirst { it.second == e.key }.let { if (it < 0) Int.MAX_VALUE else it } })
            group(destinations.firstOrNull { it.second == dest }?.first ?: displayPath(dest)) {
                for (sc in shortcuts) item(R.drawable.ic_folder, sc.first, null, end = remove(sc.first, "It is no longer offered first in the move window. No folder is deleted.") { prefs.shortcuts = prefs.shortcuts - sc }) { editShortcut(sc) }
            }
        group {
            add("Add shortcut") {
                lifecycleScope.launch {
                    val destinations = prefs.destinations
                    if (destinations.isEmpty()) return@launch Toast.makeText(this@SettingsActivity, "Add a destination folder first", Toast.LENGTH_LONG).show()
                    val name = askText(this@SettingsActivity, "Folder name; <year> stands for the year", "<year> ", null, "Next")?.takeIf { '/' !in it } ?: return@launch
                    // which destination it goes into
                    val chosen = if (destinations.size == 1) 0 else chooseOne(this@SettingsActivity, "In which destination?", destinations.map { it.first }) ?: return@launch
                    prefs.shortcuts = (prefs.shortcuts + (name to destinations[chosen].second)).distinct()
                    build()
                }
            }
        }
    }

    // A shortcut's name, or (when there are several) the destination it is in; it keeps its place among the shortcuts
    private fun editShortcut(sc: Pair<String, String>) = lifecycleScope.launch {
        val destinations = prefs.destinations
        val inDest = destinations.firstOrNull { it.second == sc.second }?.first ?: displayPath(sc.second)
        val what = if (destinations.size < 2) 0 else chooseOne(this@SettingsActivity, sc.first, listOf("Name: ${sc.first}", "Destination: $inDest")) ?: return@launch
        val new = when (what) {
            0 -> {
                // what follows "<year> " selected, to type over
                val from = if (sc.first.startsWith("<year> ")) "<year> ".length else 0
                val name = askText(this@SettingsActivity, "Folder name; <year> stands for the year", sc.first, from until sc.first.length, "Save") ?: return@launch
                if ('/' in name || name.isBlank()) return@launch
                name to sc.second
            }
            else -> sc.first to destinations[chooseOne(this@SettingsActivity, "In which destination?", destinations.map { it.first }) ?: return@launch].second
        }
        prefs.shortcuts = prefs.shortcuts.map { if (it == sc) new else it }.distinct()
        build()
    }

    // A destination's name, or its folder: the shortcuts in it and the one used last go along to the new folder
    private fun editDestination(d: Pair<String, String>) = lifecycleScope.launch {
        when (chooseOne(this@SettingsActivity, d.first, listOf("Name: ${d.first}", "Folder: ${displayPath(d.second)}"))) {
            0 -> {
                val name = askText(this@SettingsActivity, "Name for this destination", d.first, d.first.indices, "Save") ?: return@launch
                prefs.destinations = prefs.destinations.map { if (it == d) name to it.second else it }
                build()
            }
            1 -> pickFolder(this@SettingsActivity, d.second, null, use = "Use this folder instead") { p ->
                if (p == d.second || overlaps(p, except = d.second)) return@pickFolder
                prefs.destinations = prefs.destinations.map { if (it == d) it.first to p else it }
                prefs.shortcuts = prefs.shortcuts.map { if (it.second == d.second) it.first to p else it }
                if (prefs.lastRoot == d.second) prefs.lastRoot = p
                build()
            }
        }
    }

    // The main page: a row for each part, as the tour has its chapters (see TourActivity), in their order; then the advanced settings and the
    // help. That access to all files is missing, first.
    private fun buildMain() {
        title("Settings")
        accessWarning()
        val sources = prefs.sources.size
        val destinations = prefs.destinations.size
        val keys = prefs.immichKeys.size
        val current = AppTheme.entries.firstOrNull { it.name == prefs.theme } ?: AppTheme.Moss
        group {
            item(R.drawable.ic_folder, "Locations", if (sources + destinations == 0) "Where your photos are, and where they go" else
                "${count(sources, "source folder")} · ${count(destinations, "destination")}", disc = true, end = chevron()) { open(PAGE_LOCATIONS) }
            item(R.drawable.ic_immich, "Immich", if (keys == 0) "Not connected" else "Connected · sync, albums, the widget", disc = true, tint = false, end = chevron()) { open(PAGE_IMMICH) }
            item(R.drawable.ic_face, "Make it yours", current.label, disc = true, end = patchesView(current, chevron = true)) { open(PAGE_YOURS) }
        }
        group {
            item(R.drawable.ic_tune, "Advanced", "Speeds, shortcuts, the place line, backup and more", disc = true, end = chevron()) { open(PAGE_ADVANCED) }
            item(R.drawable.ic_info, "Help", "The app explained in pictures", disc = true, end = chevron()) { TourActivity.open(this) }
        }
    }

    private fun count(n: Int, what: String) = "$n $what" + if (n == 1) "" else "s"

    private fun buildLocations() {
        title("Locations", "Where your photos are, where they go, and where deleted ones wait." +
            if (chapter != null) " Access to all files, a source folder and a destination folder are needed before the tour goes on." else "", "setup")
        accessWarning()
        val servers = prefs.servers
        // the network locations first, as folders on them can only be picked once they are added
        group {
            item(R.drawable.ic_lan, "Network locations", if (servers.isEmpty()) "None. Only for photos on a NAS or computer: add it here first."
                else servers.joinToString(", ") { "${it.host}/${it.share}" } + if (servers.any { Secret.decrypt(it.password) == null }) " · a password is needed" else "", end = chevron()) { open(PAGE_SMB) }
            item(R.drawable.ic_photo_library, "Source folders", prefs.sources.joinToString(", ") { displayPath(it) }.ifEmpty { "None yet: where the photos to sort are" }, end = chevron()) { open(PAGE_SOURCES) }
            item(R.drawable.ic_folder_move, "Destination folders", prefs.destinations.joinToString(", ") { it.first }.ifEmpty { "None yet: where your albums are" }, end = chevron()) { open(PAGE_DESTINATIONS) }
            item(R.drawable.ic_trash, "Trash", "Deleted photos and videos wait here ${Trash.DAYS} days to be put back", end = chevron()) { startActivity(Intent(this, TrashActivity::class.java)) }
        }
    }

    private fun buildImmich() {
        title("Immich", "Your own photo server: rescans, descriptions and albums from your folders, and the memories widget.", "immich")
        val keys = prefs.immichKeys
        if (keys.isNotEmpty()) group {
            pane {
                (syncPanel.parent as? android.view.ViewGroup)?.removeView(syncPanel)
                list.addView(syncPanel)
                showSync(syncInfo)
            }
        }
        val unknown = (prefs.unknownCameras - prefs.cameraAliases.keys).size
        group {
            item(R.drawable.ic_tune, "Connection and sync", if (keys.isEmpty()) "Not connected. Connect to sync with Immich (rescans, descriptions, albums) and for the memories widget."
                else listOf(count(keys.size, "API key"), "${prefs.cameraAliases.size} camera ${if (prefs.cameraAliases.size == 1) "alias" else "aliases"}").joinToString(" · ") +
                    (if (unknown > 0) " · $unknown ${if (unknown == 1) "camera has" else "cameras have"} no alias" else "") +
                    prefs.immichUploads.size.let { if (it > 0) " · $it uploaded for searches" else "" }, end = chevron()) { startActivity(Intent(this, ImmichActivity::class.java)) }
        }
    }

    private fun buildYours() {
        title("Make it yours", "The app's colors.", "yours")
        val current = AppTheme.entries.firstOrNull { it.name == prefs.theme } ?: AppTheme.Moss
        group { item(R.drawable.ic_face, "Theme", current.label, end = patchesView(current)) { chooseTheme(current) } }
    }

    // What most leave as it is, in groups
    private fun buildAdvanced() {
        title("Advanced", "Settings most people leave as they are.")
        group("Browsing") {
            slider("Holding a side of a photo", { v -> "${count(v, "photo")} a second" }, 1, 15, prefs.browseSpeed) { prefs.browseSpeed = it }
            slider("Holding a side of a video", { v -> "winds at ${v}×" }, 2, 30, prefs.videoSpeed) { prefs.videoSpeed = it }
            // the apps picked with "Always" for editing (see MainActivity.edit)
            for ((kind, app) in listOfNotNull(prefs.photoEditor?.let { "Photos" to it }, prefs.videoEditor?.let { "Videos" to it }))
                item(null, "$kind are edited with", app.substringAfterLast('|'), end = textButton("Ask again") { if (kind == "Photos") prefs.photoEditor = null else prefs.videoEditor = null; build() }, onClick = null)
        }
        group("Sorting") {
            val shortcuts = prefs.shortcuts.size
            item(null, "Shortcuts", if (shortcuts == 0) "None. Folders like \"<year> Mixed\" offered first in the move window" else count(shortcuts, "shortcut"), end = chevron()) { open(PAGE_SHORTCUTS) }
            switch("Files with the same name go along", "RAW files and sidecars are moved, renamed and deleted with their photo. Off saves reading the folder each time.", prefs.relatedFiles) { prefs.relatedFiles = it }
        }
        group("Look") {
            val levels = prefs.placeLevels
            item(null, "Place line", PLACE_LEVELS.filter { it.first in levels }.joinToString(" · ") { it.second }.ifEmpty { "Nothing: no place is shown" }, end = chevron()) { open(PAGE_PLACE) }
            switch("Line at the photo's top edge", "Shows which side is up.", prefs.showLip) { prefs.showLip = it }
        }
        group("Backup") {
            item(null, "Export settings", "All settings to a file, e.g. for a new phone. Passwords and API keys can go along, encrypted.") { export() }
            item(null, "Import settings", "All settings taken over from such a file") { importFile.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
        }
    }

    private fun open(page: String) = startActivity(Intent(this, SettingsActivity::class.java).putExtra(EXTRA_PAGE, page))

    // That access to all files is missing, as a row that asks for it
    private fun accessWarning() {
        if (Environment.isExternalStorageManager()) return
        val trash = themeColor(R.attr.mmTrash)
        group(color = trash and 0xFFFFFF or 0x30000000) {
            item(R.drawable.ic_warning, "Allow access to all files", "Without it the app can't show, move or delete photos.", tint = true, iconColor = trash, end = chevron()) {
                startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
            }
        }
    }

    // The sync's button, and what it is doing; when it isn't running, how the last one went, step by step, or what it will do
    private fun showSync(w: WorkInfo?) {
        syncInfo = w
        val was = syncing
        syncing = w?.state == WorkInfo.State.RUNNING || w?.state == WorkInfo.State.ENQUEUED
        val steps = ImmichSync.steps(prefs)
        syncButton.text = if (syncing) "Stop" else "Sync with Immich"
        syncButton.isEnabled = syncing || steps.isNotEmpty()
        syncProgress.isVisible = syncing
        // what the last descriptions changed, when they changed anything
        resultsButton.isVisible = !syncing && File(filesDir, ImmichSync.RESULTS).length() > 0
        val total = w?.progress?.getInt(ImmichSync.KEY_TOTAL, 0) ?: 0
        syncProgress.isIndeterminate = total <= 0
        if (total > 0) syncProgress.setProgressCompat((w?.progress?.getInt(ImmichSync.KEY_DONE, 0) ?: 0) * 100 / total, false)
        val last = ImmichSync.last(prefs)
        syncStatus.text = when {
            w?.state == WorkInfo.State.ENQUEUED -> "Waiting for a network connection…"
            syncing -> listOf(w!!.progress.getString(ImmichSync.KEY_STEP), w.progress.getString(ImmichSync.KEY_STATUS)).filter { !it.isNullOrEmpty() }.joinToString(": ").ifEmpty { "Starting…" }
            steps.isEmpty() -> "Nothing to sync: switch on what it does under Connection and sync."
            last == null -> "Does: " + ImmichSync.summary(prefs) + "."
            else -> "Last sync ${last.first}\n" + last.second.joinToString("\n") { "${it.first}: ${it.second}" }
        }
        // the cameras it found without an alias
        if (was && !syncing) build()
    }

    // A slider on a tile of its own: what it sets, on the right what it is set to (value, in words), the slider below
    private fun slider(title: String, value: (Int) -> String, from: Int, to: Int, now: Int, set: (Int) -> Unit) = pane {
        val shown = TextView(this).apply {
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelLarge)
            setTextColor(themeColor(androidx.appcompat.R.attr.colorPrimary))
            text = value(now)
        }
        list.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(TextView(context).apply {
                text = title
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge)
                setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurface))
            }, LinearLayout.LayoutParams(0, WRAP, 1f))
            addView(shown)
        })
        list.addView(Slider(this).apply {
            valueFrom = from.toFloat()
            valueTo = to.toFloat()
            stepSize = 1f
            this.value = now.coerceIn(from, to).toFloat()
            addOnChangeListener { _, v, _ ->
                set(v.toInt())
                shown.text = value(v.toInt())
            }
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = (2 * dp).toInt() })
    }

    // A row with a switch at its end; tapping anywhere on it switches
    private fun switch(title: String, about: String?, on: Boolean, set: (Boolean) -> Unit) {
        val s = MaterialSwitch(this).apply {
            isChecked = on
            setOnCheckedChangeListener { _, v -> set(v) }
        }
        item(null, title, about, end = s) { s.toggle() }
    }

    // The themes, each with its colors; the app takes the one chosen at once
    private fun chooseTheme(current: AppTheme) = lifecycleScope.launch {
        val themes = AppTheme.entries
        val pick = chooseOne(this@SettingsActivity, "Theme", themes.map { it.label }, row = { i, pick ->
            tapCard(TextView(this@SettingsActivity).apply {
                text = themes[i].label
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge)
                setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurface))
                if (themes[i] == current) setTypeface(typeface, android.graphics.Typeface.BOLD)
                setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, patches(themes[i]), null)
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding((16 * dp).toInt(), (10 * dp).toInt(), (16 * dp).toInt(), (10 * dp).toInt())
                setOnClickListener { pick() }
            })
        }) ?: return@launch
        if (pick < 0 || themes[pick] == current) return@launch
        prefs.theme = themes[pick].name
        recreate()
    }

    // Adds a share or changes one. The login is tried first and only saved when the share can be opened. When the server or share name
    // changes, the source and destination folders on it move along. Editing, an empty password keeps the saved one.
    private fun editServer(old: Server?, typed: Array<String>?) {
        val prefill = typed ?: old?.let { arrayOf(it.host, it.share, it.user, "") }
        val keep = old?.password?.let(Secret::decrypt) != null
        val fields = listOf("Server name or IP", "Share", "User", if (keep) "Password (empty keeps the saved one)" else "Password").mapIndexed { i, hint ->
            com.google.android.material.textfield.TextInputEditText(this).apply {
                this.hint = hint
                isSingleLine = true
                inputType = if (i == 3) android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD else android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
                prefill?.getOrNull(i)?.let(::setText)
            }
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((24 * dp).toInt(), (8 * dp).toInt(), (24 * dp).toInt(), 0)
            fields.forEach(::addView)
        }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(if (old != null) "Edit network location" else "Add network location (SMB share)")
            .setView(box)
            .setPositiveButton("Connect") { _, _ ->
                val v = fields.map { it.text.toString().trim() }.toTypedArray()
                // "smb://nas/", "\\nas" or "nas/photos" become host "nas"; a share "photos/sub" becomes "photos" (folders are picked later)
                val host = v[0].replace('\\', '/').removePrefix("smb:").trim('/').substringBefore('/')
                val share = v[1].replace('\\', '/').trim('/').substringBefore('/')
                val user = v[2]
                val password = fields[3].text.toString().ifEmpty { old?.password?.let(Secret::decrypt).orEmpty() }
                if (host.isEmpty() || share.isEmpty()) return@setPositiveButton editServer(old, v)
                lifecycleScope.launch {
                    val error = busy(this@SettingsActivity, "Connecting to $host…") { Smb.test(host, share, user, password) }
                    if (error != null) return@launch showError(this@SettingsActivity, "Couldn't connect to $host/$share", error) { editServer(old, v) }
                    val server = Server(host, share, user, Secret.encrypt(password))
                    prefs.servers = prefs.servers.filterNot { it == old || (it.host.equals(host, true) && it.share.equals(share, true)) } + server
                    if (old != null && old.root != server.root) {
                        val move = { p: String -> if (p == old.root || p.startsWith(old.root + "/")) server.root + p.removePrefix(old.root) else p }
                        prefs.sources = prefs.sources.map(move)
                        prefs.destinations = prefs.destinations.map { it.first to move(it.second) }
                        prefs.history = prefs.history.map { move(it.first) to it.second }
                        prefs.shortcuts = prefs.shortcuts.map { it.first to move(it.second) }
                        prefs.updateMarks { all -> all.map { Mark(move(it.path), it.to?.let(move)) } }
                        prefs.lastRoot = prefs.lastRoot?.let(move)
                    }
                    build()
                }
            }
            .setNegativeButton("Cancel", null)
            .show().window?.hideStatusBarAndAwake()
    }
    // A row: on the left, if given, an icon (disc: in a disc of the accent; tint false: in its own colors), its title and below it, if given,
    // what it holds; on the right end, if given (an arrow, a switch, a button). A row with onClick can be tapped. On the tiles of its group
    // (see group).
    private fun item(icon: Int?, title: String, summary: String?, disc: Boolean = false, tint: Boolean = true, iconColor: Int = accent, titleColor: Int = themeColor(com.google.android.material.R.attr.colorOnSurface),
                     end: View? = null, onClick: (() -> Unit)?) {
        list.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            minimumHeight = ((if (summary == null) 56 else 72) * dp).toInt()
            setPaddingRelative((16 * dp).toInt(), (12 * dp).toInt(), (if (end is ImageView || end == null) 16 else 12).let { (it * dp).toInt() }, (12 * dp).toInt())
            if (icon != null) addView(ImageView(context).apply {
                setImageResource(icon)
                if (tint) imageTintList = ColorStateList.valueOf(iconColor)
                if (disc) {
                    setPadding((9 * dp).toInt(), (9 * dp).toInt(), (9 * dp).toInt(), (9 * dp).toInt())
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(iconColor and 0xFFFFFF or 0x2E000000)
                    }
                }
            }, LinearLayout.LayoutParams(((if (disc) 42 else 24) * dp).toInt(), ((if (disc) 42 else 24) * dp).toInt()).apply { marginEnd = ((if (disc) 16 else 20) * dp).toInt() })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(context).apply {
                    text = title
                    setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge)
                    setTextColor(titleColor)
                })
                if (!summary.isNullOrEmpty()) addView(TextView(context).apply {
                    text = summary
                    setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
                    setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
                    maxLines = 3
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = (1 * dp).toInt() })
            }, LinearLayout.LayoutParams(0, WRAP, 1f))
            if (end != null) addView(end, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = (12 * dp).toInt() })
            if (onClick != null) setOnClickListener { onClick() }
        }, LinearLayout.LayoutParams(MATCH, WRAP))
    }

    // the row that adds to the list above it, in the accent
    private fun add(title: String, onClick: () -> Unit) = item(R.drawable.ic_add, title, null, titleColor = accent, onClick = onClick)

    // the arrow at the end of a row that opens a page
    private fun chevron() = ImageView(this).apply {
        setImageResource(R.drawable.ic_chevron_right)
        imageTintList = ColorStateList.valueOf(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
        layoutParams = LinearLayout.LayoutParams((24 * dp).toInt(), (24 * dp).toInt())
    }

    // a theme's colors at the end of its row; with chevron, the arrow after them, as the row opens a page
    private fun patchesView(t: AppTheme, chevron: Boolean = false) = LinearLayout(this).apply {
        gravity = android.view.Gravity.CENTER_VERTICAL
        addView(ImageView(context).apply { setImageDrawable(patches(t)) })
        if (chevron) addView(chevron(), LinearLayout.LayoutParams((24 * dp).toInt(), (24 * dp).toInt()).apply { marginStart = (12 * dp).toInt() })
    }

    // The button at the end of a row that removes what it shows, after asking (about: what that means)
    private fun remove(what: String, about: String, drop: () -> Unit) = ImageButton(this).apply {
        setImageResource(R.drawable.ic_close)
        imageTintList = ColorStateList.valueOf(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
        background = obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackgroundBorderless)).run { getDrawable(0).also { recycle() } }
        contentDescription = "Remove $what"
        minimumWidth = (40 * dp).toInt()
        minimumHeight = (40 * dp).toInt()
        setOnClickListener {
            lifecycleScope.launch {
                if (ask(this@SettingsActivity, "Remove $what?", about, "Remove", "Cancel") != DialogInterface.BUTTON_POSITIVE) return@launch
                drop()
                build()
            }
        }
    }

    // a small button at the end of a row
    private fun textButton(t: String, onClick: () -> Unit) = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
        text = t
        setOnClickListener { onClick() }
    }

    // Rows that belong together, with a header above them if given: each on a tile of its own, close together, rounded more at the group's
    // ends, so the group reads as one; a row that can be tapped shows it. What block adds goes into it (see list).
    private fun group(header: String? = null, color: Int = themeColor(R.attr.mmSurfaceRaised), block: () -> Unit) {
        if (header != null) section(header)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        list.addView(box, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = ((if (header != null) 8 else 16) * dp).toInt() })
        val outer = list
        list = box
        try { block() } finally { list = outer }
        val n = box.childCount
        for (i in 0 until n) {
            val v = box.getChildAt(i)
            val big = 22 * dp
            val small = 5 * dp
            val tile = { GradientDrawable().apply {
                val t = if (i == 0) big else small
                val b = if (i == n - 1) big else small
                cornerRadii = floatArrayOf(t, t, t, t, b, b, b, b)
                setColor(color)
            } }
            v.background = if (v.hasOnClickListeners()) RippleDrawable(ColorStateList.valueOf(themeColor(androidx.appcompat.R.attr.colorControlHighlight)), tile(), tile()) else tile()
            if (i > 0) (v.layoutParams as LinearLayout.LayoutParams).topMargin = (2 * dp).toInt()
        }
    }

    // a tile for what isn't a row, like the sync, with what block adds in it
    private fun pane(block: () -> Unit) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * dp).toInt(), (14 * dp).toInt(), (16 * dp).toInt(), (10 * dp).toInt())
        }
        list.addView(box, LinearLayout.LayoutParams(MATCH, WRAP))
        val outer = list
        list = box
        try { block() } finally { list = outer }
    }

    // Source and destination folders must never contain each other; except: the folder being replaced
    private fun overlaps(p: String, except: String? = null): Boolean {
        // SMB and the phone's storage ignore upper/lower case; doubled or trailing slashes don't make a different folder
        val norm = { s: String -> "/" + s.removePrefix("smb://").split('/').filter { it.isNotEmpty() }.joinToString("/").lowercase() }
        val a = norm(p)
        val clash = (prefs.sources + prefs.destinations.map { it.second }).filter { it != except }.firstOrNull { norm(it).let { b -> a == b || a.startsWith("$b/") || b.startsWith("$a/") } } ?: return false
        Toast.makeText(this, "${displayPath(p)} and ${displayPath(clash)} overlap: one is inside the other, or they are the same folder.", Toast.LENGTH_LONG).show()
        return true
    }

    // the photo the example is from (see placeLevels): its path and position; whether one is being looked for; why none was found
    private var sample: Triple<String, Double, Double>? = null
    private var sampling = false
    private var noSample: String? = null

    // The levels of the place line, each with what it is at a well-known spot, and the line they make there; or at a random photo of the
    // sources, picked with a button. So the settings need no location permission.
    private fun placeLevels() {
        val levels = prefs.placeLevels.toMutableSet()
        lateinit var boxes: List<MaterialCheckBox>
        group {
            boxes = PLACE_LEVELS.map { (k, label) ->
                MaterialCheckBox(this).apply {
                    text = label
                    isChecked = k in levels
                    setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge)
                    setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurface))
                }.also { box ->
                    list.addView(android.widget.FrameLayout(this).apply {
                        setPaddingRelative((8 * dp).toInt(), (6 * dp).toInt(), (16 * dp).toInt(), (6 * dp).toInt())
                        addView(box)
                    })
                }
            }
        }
        val preview = hint("").apply {
            setPaddingRelative((4 * dp).toInt(), 0, (4 * dp).toInt(), 0)
            (layoutParams as LinearLayout.LayoutParams).topMargin = (12 * dp).toInt()
        }
        val at = sample
        val show = {
            val parts = if (at == null) PLACE_EXAMPLE else Places.cachedParts(at.second, at.third)
            for ((box, level) in boxes.zip(PLACE_LEVELS)) box.text = level.second + parts?.get(level.first)?.let { "\n$it" }.orEmpty()
            preview.text = when {
                sampling -> "Looking for a photo that knows where it was taken…"
                // as Places.cachedDetail makes it
                at == null -> noSample.orEmpty() + "Shown at Neuschwanstein Castle: " + PLACE_LEVELS.mapNotNull { (k, _) -> PLACE_EXAMPLE[k]?.takeIf { k in levels } }.distinct().joinToString(", ").ifEmpty { PLACE_EXAMPLE_NAME }
                parts.isNullOrEmpty() -> "No place could be looked up for ${at.first.substringAfterLast('/')}. Is the phone offline?"
                else -> "Shown for ${at.first.substringAfterLast('/')} in ${displayPath(at.first.substringBeforeLast('/'))}: " + Places.cachedDetail(at.second, at.third).orEmpty()
            }
        }
        for ((box, level) in boxes.zip(PLACE_LEVELS)) box.setOnCheckedChangeListener { _, on ->
            if (on) levels += level.first else levels -= level.first
            prefs.placeLevels = levels
            show()
        }
        show()
        if (!sampling) button(if (at == null) "Show an example from a random photo" else "Another random photo") { pickSample() }
    }

    // A random photo of the sources (as last read, see Listings) that has a position, and its place looked up
    private fun pickSample() = lifecycleScope.launch {
        sampling = true
        noSample = null
        build()
        val photos = prefs.sources.flatMap { Listings.get(it).orEmpty() }.filter { it.substringAfterLast('.').lowercase() in PHOTO_EXT }.shuffled()
        // a few dozen at most, for some seconds: photos on a share take a moment each
        val found = withContext(Dispatchers.IO) {
            val until = System.currentTimeMillis() + 15_000
            photos.asSequence().take(40).takeWhile { System.currentTimeMillis() < until }.firstNotNullOfOrNull { p -> runCatching { Storage.position(p) }.getOrNull()?.let { Triple(p, it.first, it.second) } }
        }
        found?.let { Places.lookUp(this@SettingsActivity, it.second, it.third) }
        sampling = false
        // the last one stays when none was found
        if (found != null) sample = found
        noSample = when {
            found != null -> null
            photos.isEmpty() -> "No photos known yet: open a source on the start screen first.\n"
            else -> "None of the photos tried knows where it was taken.\n"
        }
        build()
    }

    // A theme's colors beside its name: its background, and on it its accent and, for a multi-color theme, its other colors
    private fun patches(t: AppTheme): Drawable {
        val th = ContextThemeWrapper(this, t.style).theme
        val color = { attr: Int -> android.util.TypedValue().also { th.resolveAttribute(attr, it, true) }.data }
        val surface = color(com.google.android.material.R.attr.colorSurface)
        val edge = color(com.google.android.material.R.attr.colorOnSurfaceVariant) and 0xFFFFFF or 0x55000000
        val colors = listOf(color(androidx.appcompat.R.attr.colorPrimary), color(com.google.android.material.R.attr.colorSecondary), color(R.attr.mmHighlight)).distinct()
        val r = 9 * dp
        val gap = 5 * dp
        val pad = 6 * dp
        return object : Drawable() {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            override fun draw(canvas: Canvas) {
                val b = RectF(bounds)
                paint.style = Paint.Style.FILL
                paint.color = surface
                canvas.drawRoundRect(b, b.height() / 2, b.height() / 2, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = dp
                paint.color = edge
                b.inset(dp / 2, dp / 2)
                canvas.drawRoundRect(b, b.height() / 2, b.height() / 2, paint)
                paint.style = Paint.Style.FILL
                colors.forEachIndexed { i, c ->
                    paint.color = c
                    canvas.drawCircle(bounds.left + pad + r + i * (2 * r + gap), bounds.exactCenterY(), r, paint)
                }
            }
            override fun getIntrinsicWidth() = (2 * pad + colors.size * 2 * r + (colors.size - 1) * gap).toInt()
            override fun getIntrinsicHeight() = (2 * (pad + r)).toInt()
            override fun setAlpha(alpha: Int) {}
            override fun setColorFilter(filter: ColorFilter?) {}
            @Deprecated("Deprecated in Java")
            override fun getOpacity() = PixelFormat.TRANSLUCENT
        }
    }

    // a group's name, above it, in the accent
    private fun section(title: String) {
        text(title, com.google.android.material.R.style.TextAppearance_Material3_TitleSmall).apply {
            setTextColor(accent)
            setPaddingRelative((16 * dp).toInt(), 0, 0, 0)
            (layoutParams as LinearLayout.LayoutParams).apply {
                topMargin = (28 * dp).toInt()
                bottomMargin = 0
            }
        }
    }

    // A page's name and what it is about; with tour (see tour/text.js), unless opened by the tour, beside the name a button to that chapter
    private fun title(name: String, about: String? = null, tour: String? = null) {
        list.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(TextView(context).apply {
                text = name
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_HeadlineLarge)
                setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurface))
            }, LinearLayout.LayoutParams(0, WRAP, 1f))
            if (tour != null && chapter == null) addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "Help"
                setIconResource(R.drawable.ic_info)
                iconSize = (18 * dp).toInt()
                contentDescription = "Help: the tour about $name"
                setOnClickListener { TourActivity.open(this@SettingsActivity, tour) }
            })
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply {
            topMargin = (28 * dp).toInt()
            marginStart = (4 * dp).toInt()
        })
        if (about != null) hint(about).apply {
            setPaddingRelative((4 * dp).toInt(), 0, (4 * dp).toInt(), 0)
            (layoutParams as LinearLayout.LayoutParams).topMargin = (8 * dp).toInt()
        }
    }

    // The folders in a group for each place they are on: the phone first, then the network locations by their names (see displayPath); in
    // their order within it. row gets the folder and its path there.
    private fun <T> byPlace(folders: List<T>, path: (T) -> String, row: (T, String) -> Unit) {
        for ((place, here) in folders.sortedWith(compareBy<T>({ Storage.isSmb(path(it)) }, { displayPath(path(it)).substringBefore('/').lowercase() })).groupBy { displayPath(path(it)).substringBefore('/') })
            group(place) {
                for (f in here) displayPath(path(f)).let { d -> row(f, if ('/' in d) d.substringAfter('/') else "/") }
            }
    }

    private fun hint(t: String) = text(t, com.google.android.material.R.style.TextAppearance_Material3_BodyMedium).apply { setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant)) }

    private fun text(t: String, style: Int) = TextView(this).apply {
        text = t
        setTextAppearance(style)
        list.addView(this, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = (6 * dp).toInt() })
    }

    private fun button(t: String, onClick: () -> Unit) {
        list.addView(MaterialButton(this).apply {
            text = t
            setOnClickListener { onClick() }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = (8 * dp).toInt() })
    }

    private fun themeColor(attr: Int) = android.util.TypedValue().also { theme.resolveAttribute(attr, it, true) }.data

    companion object {
        const val EXTRA_PAGE = "page"
        const val EXTRA_CHAPTER = "chapter"
        // the tour's chapters with a page of their own here (see tour/text.js), which the tour opens at their ends: their ids are the pages'
        private val CHAPTERS = setOf("setup", "immich", "yours")
        const val PAGE_LOCATIONS = "setup"
        const val PAGE_IMMICH = "immich"
        const val PAGE_YOURS = "yours"
        const val PAGE_SHORTCUTS = "shortcuts"
        const val PAGE_SMB = "smb"
        const val PAGE_SOURCES = "sources"
        const val PAGE_DESTINATIONS = "destinations"
        const val PAGE_PLACE = "place"
        const val PAGE_ADVANCED = "advanced"
        private const val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
        private const val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT
        private const val KEY_SCROLL = "scroll"
    }
}
