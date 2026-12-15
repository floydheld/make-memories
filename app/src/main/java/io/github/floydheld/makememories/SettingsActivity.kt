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
    private lateinit var list: LinearLayout
    private lateinit var scroll: ScrollView
    // where the list was scrolled to before the activity was recreated, e.g. for a new theme; put back after the first build
    private var restoreScroll = 0
    // the sync with Immich on top of the main page (see syncPanel), kept across builds as it shows what is going on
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
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (16 * dp).toInt(), (20 * dp).toInt(), (32 * dp).toInt())
        }
        // the settings scroll; below them, always in view, the way back
        val screen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(themeColor(com.google.android.material.R.attr.colorSurface))
            scroll = ScrollView(this@SettingsActivity).apply { addView(list) }
            addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(MaterialButton(this@SettingsActivity).apply {
                text = "Back"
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
        if (page == null) WorkManager.getInstance(this).getWorkInfosForUniqueWorkLiveData(ImmichSync.WORK_NAME).observe(this) { infos -> showSync(infos.lastOrNull()) }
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

    // the page shown: the settings, or the SMB shares, the folders or the place line in a window of their own (see PAGE_SMB, PAGE_FOLDERS, PAGE_PLACE)
    private val page by lazy { intent.getStringExtra(EXTRA_PAGE) }

    private fun build() {
        list.removeAllViews()
        when (page) {
            PAGE_SMB -> buildShares()
            PAGE_FOLDERS -> buildFolders()
            PAGE_PLACE -> buildPlace()
            else -> buildMain()
        }
    }

    private fun buildPlace() {
        text("Place line", com.google.android.material.R.style.TextAppearance_Material3_HeadlineSmall)
        hint("What the line under the date says about where a photo was taken, from the least precise to the most; also the name proposed for a new folder. Next to each, what it is at Neuschwanstein Castle, or at a random photo of yours.")
        placeLevels()
    }

    private fun buildShares() {
        text("SMB shares", com.google.android.material.R.style.TextAppearance_Material3_HeadlineSmall)
        hint("Network shares that source and destination folders can be on. Passwords are stored encrypted.")
        // after importing settings, passwords have to be entered again
        for (s in prefs.servers) row("${s.user} @ ${s.host}/${s.share}" + if (Secret.decrypt(s.password) == null) "\n· password needed, tap Edit" else "", "Edit" to { editServer(s, null) }, "Remove" to { prefs.servers = prefs.servers - s })
        button("Add SMB share") { editServer(null, null) }
    }

    private fun buildFolders() {
        text("Folders", com.google.android.material.R.style.TextAppearance_Material3_HeadlineSmall)
        section("Source folders")
        hint("Photos are shown from these folders and all their subfolders.")
        byPlace(prefs.sources, { it }) { s, rest -> row(rest, "Edit" to {
            pickFolder(this, s, null, use = "Use this folder instead") { p ->
                if (p == s || overlaps(p, except = s)) return@pickFolder
                prefs.sources = prefs.sources.map { if (it == s) p else it }
                build()
            }
        }, "Remove" to { prefs.sources = prefs.sources - s }) }
        button("Add folder") {
            pickFolder(this, null, null) { p ->
                if (overlaps(p)) return@pickFolder
                prefs.sources = prefs.sources + p
                build()
            }
        }

        section("Destination folders")
        hint("Photos are moved into these, as <year>/<yyyy.MM.dd event>. Each has a short name for the move screen.")
        byPlace(prefs.destinations, { it.second }) { d, rest -> row(if (rest == d.first) d.first else "${d.first}\n$rest", "Edit" to { editDestination(d) }, "Remove" to { prefs.destinations = prefs.destinations - d }) }
        button("Add folder") {
            pickFolder(this, null, null) { p ->
                if (overlaps(p)) return@pickFolder
                lifecycleScope.launch {
                    val name = askText(this@SettingsActivity, "Name for this destination", p.substringAfterLast('/'), null, "Add") ?: return@launch
                    prefs.destinations = prefs.destinations + (name to p)
                    build()
                }
            }
        }

        section("Shortcuts")
        hint("Folders offered first in the move window, each in its destination's year folder. <year> stands for the year chosen there.")
        // under their destination, in the order the destinations show above; those of a destination no longer there last, under its folder
        val destinations = prefs.destinations.sortedWith(compareBy({ Storage.isSmb(it.second) }, { displayPath(it.second).substringBefore('/').lowercase() }))
        for ((dest, shortcuts) in prefs.shortcuts.groupBy { it.second }.entries.sortedBy { e -> destinations.indexOfFirst { it.second == e.key }.let { if (it < 0) Int.MAX_VALUE else it } }) {
            group(destinations.firstOrNull { it.second == dest }?.first ?: displayPath(dest))
            for (sc in shortcuts) row(sc.first, "Edit" to { editShortcut(sc) }, "Remove" to { prefs.shortcuts = prefs.shortcuts - sc })
        }
        button("Add shortcut") {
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

    // The main page, what is used most on top: the sync with Immich, the folders, browsing, the place line, the look, then the backup and the tour. Storage
    // access only when it is missing, first.
    private fun buildMain() {
        text("Settings", com.google.android.material.R.style.TextAppearance_Material3_HeadlineSmall)

        if (!Environment.isExternalStorageManager()) {
            section("Storage access")
            hint("Access to all files is needed to show, move and delete photos.")
            button("Allow access") { startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))) }
        }

        section("Immich")
        val keys = prefs.immichKeys
        if (keys.isNotEmpty()) {
            (syncPanel.parent as? android.view.ViewGroup)?.removeView(syncPanel)
            list.addView(syncPanel)
            showSync(syncInfo)
        }
        val unknown = (prefs.unknownCameras - prefs.cameraAliases.keys).size
        card("Connection and sync", if (keys.isEmpty()) "Not connected. Connect to sync with Immich (rescans, descriptions, albums) and for the memories widget."
            else listOf("${keys.size} API ${if (keys.size == 1) "key" else "keys"}", "${prefs.cameraAliases.size} camera aliases").joinToString(" · ") +
                (if (unknown > 0) " · $unknown ${if (unknown == 1) "camera has" else "cameras have"} no alias" else "") +
                prefs.immichUploads.size.let { if (it > 0) " · $it uploaded for searches" else "" }) { startActivity(Intent(this, ImmichActivity::class.java)) }

        // the shares and the folders each in a window of their own
        section("Folders")
        val servers = prefs.servers.size
        pageCard(PAGE_FOLDERS, "Source and destination folders", "${prefs.sources.size} source ${if (prefs.sources.size == 1) "folder" else "folders"}, ${prefs.destinations.size} ${if (prefs.destinations.size == 1) "destination" else "destinations"}, ${prefs.shortcuts.size} shortcuts")
        card("Deleted", "Photos and videos deleted by applying marks, kept ${Trash.DAYS} days to put them back") { startActivity(Intent(this, TrashActivity::class.java)) }
        pageCard(PAGE_SMB, "SMB shares", if (servers == 0) "None yet: folders on a NAS or computer" else "$servers ${if (servers == 1) "share" else "shares"}" + if (prefs.servers.any { Secret.decrypt(it.password) == null }) " · a password is needed" else "")

        section("Browsing")
        slider({ v -> "Holding a side goes through $v ${if (v == 1) "photo" else "photos"} per second" }, 1, 15, prefs.browseSpeed) { prefs.browseSpeed = it }
        slider({ v -> "On a video it winds at ${v}× speed" }, 2, 30, prefs.videoSpeed) { prefs.videoSpeed = it }
        slider({ v -> "Folders without a date stay among the recent ones in the move window for $v ${if (v == 1) "day" else "days"} after they were used" }, 1, 60, prefs.recentDays) { prefs.recentDays = it }
        switch("Move, rename and delete files with the same name along", "RAW files and sidecars. Off saves reading the folder each time.", prefs.relatedFiles) { prefs.relatedFiles = it }
        // the apps picked with "Always" for editing (holding the middle of a photo)
        prefs.photoEditor?.let { row("Photos are edited with ${it.substringAfterLast('|')}", "Ask again" to { prefs.photoEditor = null }) }
        prefs.videoEditor?.let { row("Videos are edited with ${it.substringAfterLast('|')}", "Ask again" to { prefs.videoEditor = null }) }

        val levels = prefs.placeLevels
        pageCard(PAGE_PLACE, "Place line", PLACE_LEVELS.filter { it.first in levels }.joinToString(" · ") { it.second }.ifEmpty { "Nothing: no place is shown" })

        section("Look")
        val current = AppTheme.entries.firstOrNull { it.name == prefs.theme } ?: AppTheme.Moss
        card("Theme", current.label, patches(current)) { chooseTheme(current) }
        switch("Accent color from the current photo", null, prefs.photoAccent) { prefs.photoAccent = it }
        switch("Line at the photo's top edge", "Shows which side is up.", prefs.showLip) { prefs.showLip = it }

        section("Backup")
        hint("All settings to a file, or taken over from one, e.g. on a new phone. The SMB passwords and Immich API keys can go along, encrypted with a password for the file.")
        list.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "Export"
                setOnClickListener { export() }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = (8 * dp).toInt() })
            addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "Import"
                setOnClickListener { importFile.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
            })
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = (8 * dp).toInt() })

        section("Help")
        card("Tour", "The app explained in pictures, chapter by chapter · English, Español, Deutsch, Français") { TourActivity.open(this) }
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

    // A slider with what it is set to above it, in words
    private fun slider(label: (Int) -> String, from: Int, to: Int, value: Int, set: (Int) -> Unit) {
        val text = TextView(this).apply {
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge)
            this.text = label(value)
        }
        list.addView(text, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = (8 * dp).toInt() })
        list.addView(Slider(this).apply {
            valueFrom = from.toFloat()
            valueTo = to.toFloat()
            stepSize = 1f
            this.value = value.coerceIn(from, to).toFloat()
            addOnChangeListener { _, v, _ ->
                set(v.toInt())
                text.text = label(v.toInt())
            }
        })
    }

    // A switch, with what it does in smaller letters below
    private fun switch(title: String, about: String?, on: Boolean, set: (Boolean) -> Unit) {
        list.addView(MaterialSwitch(this).apply {
            text = if (about == null) title else androidx.core.text.buildSpannedString {
                append(title)
                append("\n")
                append(about, android.text.style.TextAppearanceSpan(this@SettingsActivity, com.google.android.material.R.style.TextAppearance_Material3_BodyMedium), 0)
                setSpan(android.text.style.ForegroundColorSpan(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant)), length - about.length, length, 0)
            }
            isChecked = on
            setOnCheckedChangeListener { _, v -> set(v) }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = (4 * dp).toInt() })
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

    // a line of text with small buttons on the right; the list is rebuilt after each action
    private fun row(text: String, vararg actions: Pair<String, () -> Unit>) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(TextView(this).apply {
            this.text = text
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { gravity = android.view.Gravity.CENTER_VERTICAL })
        for ((label, action) in actions) row.addView(MaterialButton(this, null, android.R.attr.borderlessButtonStyle).apply {
            isAllCaps = false
            this.text = label
            setOnClickListener {
                action()
                build()
            }
        })
        list.addView(row)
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
            .setTitle(if (old != null) "Edit SMB share" else "Add SMB share")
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
    // a card to tap, opening a page of the settings in a window of its own, with what is on it
    private fun pageCard(page: String, title: String, summary: String) = card(title, summary) { startActivity(Intent(this, SettingsActivity::class.java).putExtra(EXTRA_PAGE, page)) }

    // a card to tap: its title, below it what it holds, and on the right, if given, a picture of it
    private fun card(title: String, summary: String, end: Drawable? = null, onClick: () -> Unit) {
        list.addView(tapCard(TextView(this).apply {
            text = androidx.core.text.buildSpannedString {
                append(title, android.text.style.TextAppearanceSpan(this@SettingsActivity, com.google.android.material.R.style.TextAppearance_Material3_TitleMedium), 0)
                append("\n")
                append(summary, android.text.style.ForegroundColorSpan(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant)), 0)
            }
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
            setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurface))
            setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, end, null)
            compoundDrawablePadding = (12 * dp).toInt()
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding((16 * dp).toInt(), (14 * dp).toInt(), (16 * dp).toInt(), (14 * dp).toInt())
            setOnClickListener { onClick() }
        }), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = (8 * dp).toInt() })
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
        val boxes = PLACE_LEVELS.map { (k, label) ->
            MaterialCheckBox(this).apply {
                text = label
                isChecked = k in levels
                list.addView(this)
            }
        }
        val preview = hint("")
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

    private fun section(title: String) {
        text(title, com.google.android.material.R.style.TextAppearance_Material3_TitleMedium).apply {
            setTextColor(themeColor(com.google.android.material.R.attr.colorSecondary))
            (layoutParams as LinearLayout.LayoutParams).topMargin = (28 * dp).toInt()
        }
    }

    // The folders under where they are, each place once as a header: the phone first, then the SMB shares by their names (see displayPath);
    // in their order within it. row gets the folder and its path there.
    private fun <T> byPlace(folders: List<T>, path: (T) -> String, row: (T, String) -> Unit) {
        var place: String? = null
        for (f in folders.sortedWith(compareBy<T>({ Storage.isSmb(path(it)) }, { displayPath(path(it)).substringBefore('/').lowercase() }))) {
            val d = displayPath(path(f))
            if (d.substringBefore('/') != place) {
                place = d.substringBefore('/')
                group(d.substringBefore('/'))
            }
            row(f, if ('/' in d) d.substringAfter('/') else "/")
        }
    }

    // a header over the rows that belong together, like the shortcuts of one destination
    private fun group(title: String) {
        text(title, com.google.android.material.R.style.TextAppearance_Material3_LabelLarge).apply {
            setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
            (layoutParams as LinearLayout.LayoutParams).topMargin = (14 * dp).toInt()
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
        const val PAGE_SMB = "smb"
        const val PAGE_FOLDERS = "folders"
        const val PAGE_PLACE = "place"
        private const val KEY_SCROLL = "scroll"
    }
}
