package io.github.floydheld.makememories

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.Environment
import android.util.Base64
import android.util.Log
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.updatePadding
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

// The tour: the app explained in moving pictures and few words, in English, Spanish, German or French, chapter by chapter (setup, browsing,
// sorting, applying, editing, Immich, making it yours). Shown once on the first start (see MainActivity.onResume): there it is gone through to
// its end when nothing is set up yet (back at its start leaves the app, and it shows again next time), else it can be closed. Any time again
// from the settings. A page of the app's own (assets/tour) in a WebView, as its pictures are drawn and moved with HTML and CSS; it hears
// the app through the bridge below (MM in its scripts): the theme's colors, the language, and when it is done.
class TourActivity : AppCompatActivity() {
    private lateinit var prefs: Prefs
    private lateinit var web: WebView
    // shown by itself on the first start, and whether it has to be gone through to its end then
    private val first by lazy { intent.getBooleanExtra(EXTRA_FIRST, false) }
    // the chapter to open at (see tour/text.js), from a section of the settings; null: the contents
    private val chapter by lazy { intent.getStringExtra(EXTRA_CHAPTER) }
    // the chapter just tried out in the gallery (see EXTRA_TRY): the tour goes on after it
    private val after by lazy { intent.getStringExtra(EXTRA_AFTER) }
    private val mandatory by lazy { first && prefs.sources.isEmpty() && prefs.destinations.isEmpty() }
    // where the page was (a chapter and a step, see tour.js), to go back there when the activity is made anew
    @Volatile private var at: String? = null
    // the settings of a chapter (see SettingsActivity.EXTRA_CHAPTER): back from them, the tour goes on
    // the settings of a chapter (see SettingsActivity.EXTRA_CHAPTER): back from them, the tour goes on, in the theme chosen there if it was
    private val chapterSettings = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val colors = colors()
        web.setBackgroundColor(android.graphics.Color.parseColor(colors.getString("surface")))
        web.evaluateJavascript("tour.colors($colors); tour.settingsDone()", null)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        AppTheme.applyTo(this)
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        at = savedInstanceState?.getString(KEY_AT)
        web = WebView(this).apply {
            setBackgroundColor(color(com.google.android.material.R.attr.colorSurface))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            // the pictures are laid out to the pixel: the text below them grows with the system's font size instead (see fontScale)
            settings.textZoom = 100
            settings.minimumFontSize = 1
            settings.minimumLogicalFontSize = 1
            settings.setSupportZoom(false)
            // the page is in the app's assets, which load without file access
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            isVerticalScrollBarEnabled = false
            overScrollMode = WebView.OVER_SCROLL_NEVER
            addJavascriptInterface(Bridge(), "MM")
            // it never leaves its own page
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            }
            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                    if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR) Log.w("Tour", "${m.message()} (${m.sourceId()}:${m.lineNumber()})")
                    return true
                }
            }
        }
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) WebView.setWebContentsDebuggingEnabled(true)
        ViewCompat.setOnApplyWindowInsetsListener(web) { v, insets ->
            val b = insets.edges()
            v.updatePadding(b.left, b.top, b.right, b.bottom)
            insets
        }
        setContentView(web)
        window.hideStatusBarAndAwake()
        // back goes back a step in the page; at its start it leaves
        onBackPressedDispatcher.addCallback(this) { web.evaluateJavascript("tour.back()") { if (it != "true") leave() } }
        web.loadUrl("file:///android_asset/tour/index.html")
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_AT, at)
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }

    // Leaving before the end: on the first start with nothing set up the app closes (the tour shows again next time), else it counts as seen
    private fun leave() {
        if (mandatory) return finishAffinity()
        prefs.tourSeen = true
        finish()
    }

    private fun color(attr: Int, theme: android.content.res.Resources.Theme = this.theme) = TypedValue().also { theme.resolveAttribute(attr, it, true) }.data

    // The colors of the theme chosen in the settings for the page, also when it was chosen while the tour is open (see chapterSettings)
    private fun colors(): JSONObject {
        val th = ContextThemeWrapper(this, (AppTheme.entries.firstOrNull { it.name == prefs.theme } ?: AppTheme.Moss).style).theme
        return JSONObject()
            .put("accent", hex(color(androidx.appcompat.R.attr.colorPrimary, th)))
            .put("onAccent", hex(color(com.google.android.material.R.attr.colorOnPrimary, th)))
            .put("secondary", hex(color(com.google.android.material.R.attr.colorSecondary, th)))
            .put("surface", hex(color(com.google.android.material.R.attr.colorSurface, th)))
            .put("onSurface", hex(color(com.google.android.material.R.attr.colorOnSurface, th)))
            .put("muted", hex(color(com.google.android.material.R.attr.colorOnSurfaceVariant, th)))
            .put("outline", hex(color(com.google.android.material.R.attr.colorOutline, th)))
            .put("raised", hex(color(R.attr.mmSurfaceRaised, th)))
            .put("highlight", hex(color(R.attr.mmHighlight, th)))
            .put("trash", hex(getColor(R.color.trash)))
            .put("moved", hex(getColor(R.color.moved)))
    }
    private fun hex(c: Int) = String.format("#%06X", c and 0xFFFFFF)

    // What the page asks the app. Called on a thread of the WebView's own: what changes the screen goes to the main thread.
    private inner class Bridge {
        // How to show itself: the language chosen before (or none) and the phone's, whether it may be closed before its end, the chapter to
        // open at, where it was when made anew, the system's font scale for its text, the theme's colors, and every theme's for the page about them
        @JavascriptInterface
        fun config(): String {
            val themes = JSONArray(AppTheme.entries.map { t ->
                val th = ContextThemeWrapper(this@TourActivity, t.style).theme
                JSONObject().put("name", t.label).put("accent", hex(color(androidx.appcompat.R.attr.colorPrimary, th)))
                    .put("secondary", hex(color(com.google.android.material.R.attr.colorSecondary, th))).put("highlight", hex(color(R.attr.mmHighlight, th)))
                    .put("surface", hex(color(com.google.android.material.R.attr.colorSurface, th))).put("raised", hex(color(R.attr.mmSurfaceRaised, th)))
            })
            return JSONObject()
                .put("language", prefs.tourLanguage ?: "")
                .put("system", resources.configuration.locales[0].language)
                .put("first", first)
                .put("mandatory", mandatory)
                .put("chapter", chapter ?: "")
                .put("after", after ?: "")
                .put("at", at ?: "")
                .put("fontScale", resources.configuration.fontScale.toDouble())
                .put("colors", colors())
                .put("themes", themes)
                .toString()
        }

        // the app's logo, as on the start screen, small
        @JavascriptInterface
        fun logo(): String {
            val bitmap = BitmapFactory.decodeResource(resources, R.drawable.logo_m)
            val small = Bitmap.createScaledBitmap(bitmap, 320, 320 * bitmap.height / bitmap.width, true)
            val bytes = ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 88, it) }.toByteArray()
            return "data:image/jpeg;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
        }

        @JavascriptInterface
        fun setLanguage(language: String) {
            prefs.tourLanguage = language
        }

        @JavascriptInterface
        fun at(where: String) {
            at = where
        }

        // read to its end
        @JavascriptInterface
        fun done() = runOnUiThread {
            prefs.tourSeen = true
            finish()
        }

        // its close button, before the end
        @JavascriptInterface
        fun close() = runOnUiThread { leave() }

        // the settings of a chapter, to set what it showed (see tour/text.js)
        @JavascriptInterface
        fun settings(chapter: String) = runOnUiThread { chapterSettings.launch(Intent(this@TourActivity, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_CHAPTER, chapter)) }

        // Trying out a chapter (sorting, applying) in the gallery, with the user's own photos: the gallery comes to the front (the settings and
        // this close), with a card telling what to try and the way back to the tour (see MainActivity.trying)
        @JavascriptInterface
        fun tryIt(chapter: String) = runOnUiThread {
            startActivity(Intent(this@TourActivity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_TRY, chapter).putExtra(EXTRA_FIRST, first))
            finish()
        }

        // whether what has to be set for the chapter is set, so the tour may go on: for the setup access to all files, a source folder and a
        // destination folder; nothing for the others
        @JavascriptInterface
        fun ready(chapter: String) = chapter != "setup" || (Environment.isExternalStorageManager() && prefs.sources.isNotEmpty() && prefs.destinations.isNotEmpty())
    }

    companion object {
        const val EXTRA_FIRST = "first"
        const val EXTRA_CHAPTER = "chapter"
        const val EXTRA_TRY = "try"
        const val EXTRA_AFTER = "after"

        // The card in the gallery while a chapter is tried out (see MainActivity.tryView), in the tour's language
        fun tryText(language: String?, key: String) = (TRY[language] ?: TRY.getValue("en")).getValue(key)
        private val TRY = mapOf(
            "en" to mapOf(
                "sortTitle" to "Try it: sort a few photos",
                "sortBody" to "Swipe up to pick an album, swipe down to mark for deletion, or tap the folder's button below the photo. Nothing is moved or deleted until you apply the marks, and you don't have to.",
                "applyTitle" to "Try it: your marks",
                "applyBody" to "Undo single marks or all of them, or apply them. You don't have to apply now: the marks wait for you.",
                "applyNone" to "Nothing is marked yet. Mark a photo or two (swipe up or down), then open the menu ⋮ and tap the marks button.",
                "continue" to "Continue the tour"),
            "es" to mapOf(
                "sortTitle" to "Pruébalo: ordena unas fotos",
                "sortBody" to "Desliza hacia arriba para elegir un álbum, hacia abajo para marcar para borrar, o toca el botón de la carpeta bajo la foto. Nada se mueve ni se borra hasta que apliques las marcas, y no tienes por qué hacerlo.",
                "applyTitle" to "Pruébalo: tus marcas",
                "applyBody" to "Deshaz marcas sueltas o todas, o aplícalas. No hace falta aplicarlas ahora: las marcas te esperan.",
                "applyNone" to "Aún no hay nada marcado. Marca una o dos fotos (desliza hacia arriba o abajo), luego abre el menú ⋮ y toca el botón de las marcas.",
                "continue" to "Seguir con el recorrido"),
            "de" to mapOf(
                "sortTitle" to "Probier’s aus: sortiere ein paar Fotos",
                "sortBody" to "Wisch nach oben, um ein Album zu wählen, nach unten, um zum Löschen zu markieren, oder tippe auf den Ordnerknopf unter dem Foto. Verschoben oder gelöscht wird erst, wenn du die Markierungen ausführst, und das musst du nicht.",
                "applyTitle" to "Probier’s aus: deine Markierungen",
                "applyBody" to "Mach einzelne oder alle Markierungen rückgängig, oder führ sie aus. Ausführen musst du jetzt nicht: Die Markierungen warten auf dich.",
                "applyNone" to "Noch ist nichts markiert. Markiere ein, zwei Fotos (nach oben oder unten wischen), öffne dann das Menü ⋮ und tippe auf den Markierungsknopf.",
                "continue" to "Weiter mit der Tour"),
            "fr" to mapOf(
                "sortTitle" to "Essayez\u202f: triez quelques photos",
                "sortBody" to "Glissez vers le haut pour choisir un album, vers le bas pour marquer à supprimer, ou touchez le bouton du dossier sous la photo. Rien n’est déplacé ni supprimé tant que vous n’appliquez pas les marques, et rien ne vous y oblige.",
                "applyTitle" to "Essayez\u202f: vos marques",
                "applyBody" to "Annulez des marques une à une ou toutes, ou appliquez-les. Rien ne presse\u202f: les marques vous attendent.",
                "applyNone" to "Rien n’est encore marqué. Marquez une ou deux photos (glissez vers le haut ou le bas), puis ouvrez le menu ⋮ et touchez le bouton des marques.",
                "continue" to "Continuer la visite"),
        )
        private const val KEY_AT = "at"

        fun open(activity: android.app.Activity, chapter: String? = null) = activity.startActivity(Intent(activity, TourActivity::class.java).putExtra(EXTRA_CHAPTER, chapter))
    }
}
