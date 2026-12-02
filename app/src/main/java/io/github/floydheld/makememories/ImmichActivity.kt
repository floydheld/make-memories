package io.github.floydheld.makememories

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.launch

// The Immich settings: the connection, what the sync does (it is started on top of the settings, see ImmichSync), the photos uploaded for
// similar searches, and the camera aliases for the descriptions
class ImmichActivity : AppCompatActivity() {
    private lateinit var prefs: Prefs
    private lateinit var list: LinearLayout
    private lateinit var url: TextInputEditText
    private lateinit var key: TextInputEditText
    private val dp get() = resources.displayMetrics.density

    override fun onCreate(savedInstanceState: Bundle?) {
        AppTheme.applyTo(this)
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (16 * dp).toInt(), (20 * dp).toInt(), (32 * dp).toInt())
        }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(themeColor(com.google.android.material.R.attr.colorSurface))
            addView(list)
        }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val b = Insets.max(insets.edges(), insets.getInsets(WindowInsetsCompat.Type.ime()))
            v.updatePadding(b.left, b.top, b.right, b.bottom)
            insets
        }
        setContentView(scroll)
        window.hideStatusBarAndAwake()

        url = TextInputEditText(this).apply {
            hint = "Immich address, e.g. http://192.168.1.10:2283"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
            setText(prefs.immichUrl.orEmpty())
        }
        key = TextInputEditText(this).apply {
            hint = "Add an API key"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSingleLine = true
        }
        build()
        if (prefs.immichKey != null) saveAndTest()
    }

    private fun build() {
        list.removeAllViews()
        text("Immich", com.google.android.material.R.style.TextAppearance_Material3_HeadlineSmall)

        section("Connection")
        hint("An API key for each person, created in Immich under Account settings › API keys. Each key is tested for what it may do, and stored encrypted. The memories widget needs ${Immich.MEMORIES.joinToString(", ")}. After changing a key's permissions in Immich, tap Save and test.")
        list.addView(url)
        val keys = prefs.immichKeys
        for (k in keys) {
            val can = listOfNotNull("rescans".takeIf { k.rescan }, "descriptions".takeIf { k.describe }, "albums".takeIf { k.albums }, "memories widget".takeIf { k.memories },
                "photos added last".takeIf { k.userId != null && k.lacks(Immich.RECENT).isEmpty() }).joinToString(", ").ifEmpty { "nothing this app does" }
            row("${k.name}\n$can", "Remove" to {
                prefs.immichKeys = prefs.immichKeys - k
                build()
            })
        }
        list.addView(key)
        button("Save and test") { saveAndTest() }

        // what the sync on top of the settings does
        section("Sync")
        hint("Started with the button at the top of the settings, never by itself. It does these one after the other:")
        for (step in ImmichSync.Step.entries) {
            val people = ImmichSync.offered(prefs, step)
            val may = step.may(prefs) && people.isNotEmpty()
            // for whom, each person switched on or off; only while the step is
            val whom = com.google.android.material.chip.ChipGroup(this).apply {
                for (k in people) addView(com.google.android.material.chip.Chip(this@ImmichActivity).apply {
                    setChipDrawable(com.google.android.material.chip.ChipDrawable.createFromAttributes(context, null, 0, com.google.android.material.R.style.Widget_Material3_Chip_Filter))
                    text = k.name
                    isCheckable = true
                    isChecked = k.userId !in prefs.syncSkip(step.name)
                    setOnCheckedChangeListener { _, on ->
                        val skip = prefs.syncSkip(step.name)
                        prefs.setSyncSkip(step.name, if (on) skip - k.userId!! else skip + k.userId!!)
                    }
                })
                isVisible = may && step.on(prefs)
            }
            list.addView(com.google.android.material.materialswitch.MaterialSwitch(this).apply {
                text = step.title
                isChecked = may && step.on(prefs)
                isEnabled = may
                setOnCheckedChangeListener { _, on ->
                    step.set(prefs, on)
                    whom.isVisible = on
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = (12 * dp).toInt() })
            list.addView(whom)
            hint(if (may) step.about else "Needs ${step.needs}.")
        }

        // the photos uploaded only to search for similar ones, to delete them in Immich
        prefs.immichUploads.size.takeIf { it > 0 }?.let { n ->
            section("Uploaded for similar searches ($n)")
            hint("Photos from the phone uploaded to Immich's archive only to search for similar ones. Delete them there when you like.")
            button("Show them…") { showUploads() }
        }

        // the aliases are only used in the descriptions
        if (keys.none { it.describe }) return
        val unknown = prefs.unknownCameras - prefs.cameraAliases.keys
        if (unknown.isNotEmpty()) {
            section("Cameras without an alias (${unknown.size})")
            hint("Found by the descriptions. Without an alias the model name is used as is.")
            for ((model, make) in unknown) {
                row("$make $model".trim(), "Search" to { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode("$make $model")))) }, "Add alias" to { editAlias(model, model) })
            }
        }

        val aliases = prefs.cameraAliases
        section("Camera aliases (${aliases.size})")
        hint("The names the descriptions give the cameras. Tap one to change it.")
        button("Add alias") {
            lifecycleScope.launch {
                val model = askText(this@ImmichActivity, "Camera model as in the EXIF data", "", null, "Next") ?: return@launch
                editAlias(model, model)
            }
        }
        for ((model, alias) in aliases.entries.sortedBy { it.key.lowercase() }) {
            row("$model  →  $alias", "Remove" to {
                prefs.cameraAliases = prefs.cameraAliases - model
                build()
            }).setOnClickListener { editAlias(model, alias) }
        }
    }

    // The photos uploaded to Immich's archive only to search for similar ones (see MainActivity.similar), to delete them there: each opens
    // in the archive, as does the whole archive. Those gone from Immich (or in its trash) are forgotten first.
    private fun showUploads(): Unit = lifecycleScope.launch {
        val url = prefs.immichUrl?.takeIf { it.isNotBlank() } ?: return@launch toast("Set Immich's address first")
        val keys = prefs.immichKeys
        val gone = busy(this@ImmichActivity, "Looking in Immich…") {
            prefs.immichUploads.filter { u -> keys.firstOrNull { it.userId == u.user }?.let { Immich.from(prefs, it) }?.let { api -> runCatching { !api.exists(u.asset) }.getOrDefault(false) } ?: false }.toSet()
        }
        if (gone.isNotEmpty()) prefs.immichUploads = prefs.immichUploads - gone
        val uploads = prefs.immichUploads.sortedByDescending { it.at }
        if (uploads.isEmpty()) {
            build()
            ask(this@ImmichActivity, "Uploaded for searches", "They are all gone from Immich already.", "OK")
            return@launch
        }
        val names = keys.associate { it.userId to it.name }
        val format = java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm")
        val people = uploads.map { it.user }.distinct().size > 1
        val items = uploads.map { u -> "${u.name}\n" + listOfNotNull(names[u.user]?.takeIf { people }, java.time.Instant.ofEpochMilli(u.at).atZone(java.time.ZoneId.systemDefault()).format(format)).joinToString(" · ") }
        val message = "Uploaded to Immich's archive only to search for similar photos. Delete them there when you like (select them in the archive, then delete); they leave this list once they are gone." + if (gone.isNotEmpty()) " ${gone.size} deleted already." else ""
        val pick = chooseOne(this@ImmichActivity, "Uploaded for searches", items, neutral = "Open the archive", message = message) ?: return@launch
        val target = if (pick < 0) Immich.archiveUrl(url) else Immich.archiveUrl(url, uploads[pick].asset)
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target))) }.onFailure { toast("No browser to open Immich in") }
        build()
    }.let {}

    private fun editAlias(model: String, current: String) = lifecycleScope.launch {
        val alias = askText(this@ImmichActivity, "Alias for $model", current, current.indices, "Save") ?: return@launch
        prefs.cameraAliases = prefs.cameraAliases + (model to alias)
        prefs.unknownCameras = prefs.unknownCameras - model
        build()
    }

    // tests the saved keys again too, for a new address or changed permissions; nothing is saved unless all pass
    private val askLocalNetwork = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { test() }

    private fun saveAndTest() = if (LocalNetwork.granted(this)) test() else askLocalNetwork.launch(LocalNetwork.PERMISSION)

    private fun test() {
        val address = url.text.toString().trim()
        val typed = key.text.toString().trim()
        val all = (prefs.immichKeys.mapNotNull { Secret.decrypt(it.key) } + listOfNotNull(prefs.immichKey?.let(Secret::decrypt), typed.ifEmpty { null })).distinct()
        if (address.isEmpty() || all.isEmpty()) return toast("Enter the address and an API key")
        lifecycleScope.launch {
            val tested = busy(this@ImmichActivity, "Testing the API keys…") { runCatching { all.map { Immich(address, it).check() } } }
            tested.onFailure { return@launch showError(this@ImmichActivity, "Couldn't connect to Immich", it) }
            prefs.immichUrl = address
            prefs.immichKeys = tested.getOrThrow()
            prefs.immichKey = null
            key.setText("")
            build()
            toast(if (typed.isNotEmpty()) "Added ${prefs.immichKeys[all.indexOf(typed)].name}" else "All keys work")
        }
    }

    private fun section(title: String) = text(title, com.google.android.material.R.style.TextAppearance_Material3_TitleMedium).apply {
        setTextColor(themeColor(com.google.android.material.R.attr.colorSecondary))
        (layoutParams as LinearLayout.LayoutParams).topMargin = (28 * dp).toInt()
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

    // a line of text with small text buttons on the right
    private fun row(text: String, vararg actions: Pair<String, () -> Unit>): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(TextView(this).apply {
            this.text = text
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        for ((label, action) in actions) row.addView(MaterialButton(this, null, android.R.attr.borderlessButtonStyle).apply {
            isAllCaps = false
            this.text = label
            setOnClickListener { action() }
        })
        list.addView(row)
        return row
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private fun themeColor(attr: Int) = TypedValue().also { theme.resolveAttribute(attr, it, true) }.data
}
