package io.github.floydheld.makememories

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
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
    private val mandatory by lazy { first && prefs.sources.isEmpty() && prefs.destinations.isEmpty() }
    // where the page was (a chapter and a step, see tour.js), to go back there when the activity is made anew
    @Volatile private var at: String? = null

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
    private fun hex(c: Int) = String.format("#%06X", c and 0xFFFFFF)

    // What the page asks the app. Called on a thread of the WebView's own: what changes the screen goes to the main thread.
    private inner class Bridge {
        // How to show itself: the language chosen before (or none) and the phone's, whether it may be closed before its end, where it was
        // when made anew, the system's font scale for its text, the theme's colors, and every theme's for the page about them
        @JavascriptInterface
        fun config(): String {
            val themes = JSONArray(AppTheme.entries.map { t ->
                val th = ContextThemeWrapper(this@TourActivity, t.style).theme
                JSONObject().put("name", t.label).put("accent", hex(color(androidx.appcompat.R.attr.colorPrimary, th)))
                    .put("secondary", hex(color(com.google.android.material.R.attr.colorSecondary, th))).put("highlight", hex(color(R.attr.mmHighlight, th)))
                    .put("surface", hex(color(com.google.android.material.R.attr.colorSurface, th))).put("raised", hex(color(R.attr.mmSurfaceRaised, th)))
            })
            val colors = JSONObject()
                .put("accent", hex(color(androidx.appcompat.R.attr.colorPrimary)))
                .put("onAccent", hex(color(com.google.android.material.R.attr.colorOnPrimary)))
                .put("secondary", hex(color(com.google.android.material.R.attr.colorSecondary)))
                .put("surface", hex(color(com.google.android.material.R.attr.colorSurface)))
                .put("onSurface", hex(color(com.google.android.material.R.attr.colorOnSurface)))
                .put("muted", hex(color(com.google.android.material.R.attr.colorOnSurfaceVariant)))
                .put("outline", hex(color(com.google.android.material.R.attr.colorOutline)))
                .put("raised", hex(color(R.attr.mmSurfaceRaised)))
                .put("highlight", hex(color(R.attr.mmHighlight)))
                .put("trash", hex(getColor(R.color.trash)))
                .put("moved", hex(getColor(R.color.moved)))
            return JSONObject()
                .put("language", prefs.tourLanguage ?: "")
                .put("system", resources.configuration.locales[0].language)
                .put("first", first)
                .put("mandatory", mandatory)
                .put("at", at ?: "")
                .put("fontScale", resources.configuration.fontScale.toDouble())
                .put("colors", colors)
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
    }

    companion object {
        const val EXTRA_FIRST = "first"
        private const val KEY_AT = "at"

        fun open(activity: android.app.Activity) = activity.startActivity(Intent(activity, TourActivity::class.java))
    }
}
