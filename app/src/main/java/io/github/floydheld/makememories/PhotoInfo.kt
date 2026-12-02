package io.github.floydheld.makememories

import android.app.Dialog
import android.content.Context
import android.view.MotionEvent
import android.widget.LinearLayout
import android.net.Uri
import android.content.Intent
import android.os.Environment
import android.location.Geocoder
import android.location.Location
import android.location.Address
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Gravity
import android.widget.FrameLayout
import android.util.AttributeSet
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.widget.ImageView
import android.widget.TextView
import kotlinx.coroutines.Job
import androidx.appcompat.app.AppCompatActivity
import androidx.core.text.bold
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

// The photo info popup (layout photo_info), the same in every screen: in the gallery it lies over the photo and turns with it, elsewhere it
// is a full-screen dialog (showPhotoInfo). Name, place, every date found and all details, with dots where something is still being read or
// looked up. Its buttons rename the file and edit the date or time it was taken (see PhotoEdits.kt).

// Place names and time zones by position, each looked up once
// What a place line can be made of, from the least precise to the most, as the line shows them (see Places.detail), with the setting's label
val PLACE_LEVELS = listOf(
    "country" to "Country",
    "state" to "State",
    "district" to "District (Bezirk)",
    "town" to "Town",
    "part" to "Part of town",
    "street" to "Street and house number",
    "feature" to "Place name from the address",
)

// What each level is at a well-known spot, Neuschwanstein Castle, as the phone's address lookup gives it; for the example in the settings (unless a random photo is picked there). And
// the short name there, shown when no level is chosen (see Places.cachedDetail).
val PLACE_EXAMPLE = mapOf(
    "country" to "Germany",
    "state" to "Bavaria",
    "district" to "Ostallgäu",
    "town" to "Schwangau",
    "part" to "Hohenschwangau",
    "street" to "Neuschwansteinstraße 20",
    "feature" to "Neuschwanstein Castle",
)
const val PLACE_EXAMPLE_NAME = "Hohenschwangau, Schwangau"

object Places {
    // the levels shown (see PLACE_LEVELS and Prefs.placeLevels)
    @Volatile var levels = setOf("town", "feature")

    // failedAt: when the lookup didn't get through (offline); it is tried again a minute later
    // name: short, for folder names ("Innere Stadt, Wien"); parts: what is known there for each level of PLACE_LEVELS
    private data class Spot(val name: String, val zone: ZoneId, val failedAt: Long? = null, val parts: Map<String, String> = emptyMap())
    // also used from background threads (see Storage.photoMeta). Kept on the phone, as places don't change: only those found (not the ones that
    // couldn't be reached)
    private val spots by lazy {
        java.util.concurrent.ConcurrentHashMap<String, Spot>().apply {
            runCatching {
                val o = JSONObject(placesFile.readText())
                for (k in o.keys()) o.getJSONObject(k).let { s ->
                    val parts = s.getJSONObject("parts").let { p -> p.keys().asSequence().associateWith { p.getString(it) } }
                    put(k, Spot(s.getString("name"), ZoneId.of(s.getString("zone")), null, parts))
                }
            }
        }
    }
    private val placesFile by lazy { java.io.File(Smb.context.filesDir, "places.json") }

    @Synchronized private fun savePlaces() {
        val o = JSONObject()
        for ((k, s) in spots) if (s.failedAt == null) o.put(k, JSONObject().put("name", s.name).put("zone", s.zone.id).put("parts", JSONObject(s.parts)))
        val tmp = java.io.File(placesFile.path + ".new")
        tmp.writeText(o.toString())
        tmp.renameTo(placesFile)
    }
    private val pending = java.util.concurrent.ConcurrentHashMap<String, Deferred<Spot>>()

    private fun key(lat: Double, lon: Double) = "%.3f,%.3f".format(Locale.ROOT, lat, lon)

    private fun spot(lat: Double, lon: Double) = spots[key(lat, lon)]?.takeIf { s -> s.failedAt.let { it == null || System.currentTimeMillis() - it < 60_000 } }


    fun cachedZone(lat: Double, lon: Double): ZoneId? = spot(lat, lon)?.zone

    // as shown: the levels chosen, least precise first ("Wien, Innere Stadt, Stephansdom"); the short name when none of them is known there
    fun cachedDetail(lat: Double, lon: Double): String? = spot(lat, lon)?.let { s -> PLACE_LEVELS.mapNotNull { (k, _) -> s.parts[k]?.takeIf { k in levels } }.distinct().joinToString(", ").ifEmpty { s.name } }

    // The levels the phone's address lookup knows there (see PLACE_LEVELS), each from the most precise address that has it. The place name: a
    // named place, never a street or an address.
    private fun describe(near: List<Address>): Map<String, String> {
        val names = near.flatMap { x -> listOfNotNull(x.locality, x.subLocality, x.subAdminArea, x.adminArea, x.countryName, x.postalCode, x.thoroughfare) }
        val feature = near.firstNotNullOfOrNull { x -> x.featureName?.takeIf { f -> f.any(Char::isLetter) && f.none(Char::isDigit) && f !in names && x.thoroughfare?.let { f.startsWith(it) } != true } }
        val first = { f: (Address) -> String? -> near.firstNotNullOfOrNull { x -> f(x)?.takeIf { it.isNotBlank() } } }
        return mapOf("country" to first { it.countryName }, "state" to first { it.adminArea }, "district" to first { it.subAdminArea }, "town" to first { it.locality }, "part" to first { it.subLocality }, "street" to first { x -> x.thoroughfare?.let { listOfNotNull(it, x.subThoroughfare).joinToString(" ") } }, "feature" to feature)
            .mapNotNull { (k, v) -> v?.let { k to it } }.toMap()
    }

    // every level known there, for the example in the settings
    fun cachedParts(lat: Double, lon: Double): Map<String, String>? = spot(lat, lon)?.parts

    // Looks the place up and keeps it; what the place line says there (see cachedDetail), "" when no place is known there
    suspend fun lookUp(context: Context, lat: Double, lon: Double): String {
        val k = key(lat, lon)
        if (spot(lat, lon) != null) return cachedDetail(lat, lon).orEmpty()
        val spot = pending.getOrPut(k) {
            MainScope().async(Dispatchers.IO) {
                val geocoder = Geocoder(context.applicationContext)
                @Suppress("DEPRECATION")
                val found = if (Geocoder.isPresent()) runCatching { geocoder.getFromLocation(lat, lon, 5).orEmpty() } else Result.success(emptyList())
                val near = found.getOrNull().orEmpty()
                val address = near.firstOrNull()
                val parts = if (near.isEmpty()) emptyMap() else describe(near)
                // looked up again a minute later when something couldn't be reached
                Spot(address?.placeName().orEmpty(), zoneAt(address?.countryCode, lon), if (found.isFailure) System.currentTimeMillis() else null, parts)
            }
        }.await()
        spots[k] = spot
        pending.remove(k)
        if (spot.failedAt == null) withContext(Dispatchers.IO) { runCatching { savePlaces() } }
        return cachedDetail(lat, lon).orEmpty()
    }

    // The time zone there: the country's; of a country with several, the one whose offset fits the longitude best; without a country, the
    // offset the longitude suggests
    private fun zoneAt(country: String?, lon: Double): ZoneId {
        val guess = (lon / 15).roundToInt().coerceIn(-12, 14)
        val now = Instant.now()
        val zones = country?.let { android.icu.util.TimeZone.getAvailableIDs(it) }.orEmpty().mapNotNull { runCatching { ZoneId.of(it) }.getOrNull() }
        return zones.minByOrNull { abs(it.rules.getStandardOffset(now).totalSeconds - guess * 3600) } ?: ZoneOffset.ofHours(guess)
    }
}

// The GPS time in local time at the photo's position, once its time zone is known; in UTC when the photo has no position
fun gpsTime(meta: Meta?): Pair<String, LocalDateTime>? {
    val utc = meta?.gpsUtc ?: return null
    val lat = meta.lat
    val lon = meta.lon
    if (lat == null || lon == null) return "GPS time (UTC)" to LocalDateTime.ofInstant(utc, ZoneOffset.UTC)
    return Places.cachedZone(lat, lon)?.let { "GPS time" to LocalDateTime.ofInstant(utc, it) }
}

// The popup's dates: every source that has the shown date (or is less than 2 minutes off, which counts as the same), below it that date in
// bold; then for each other date its sources, below them the date and, in bold, how far it is from the shown one in its largest whole unit
// ("-2 years" for two and a half years earlier); last what couldn't be read
fun dateText(meta: Meta): CharSequence = buildSpannedString {
    val date = meta.date
    if (date != null) {
        val all = meta.found + listOfNotNull(gpsTime(meta))
        val shown = date.format(DATE_TIME)
        val groups = all.groupBy({ if (abs(Duration.between(date, it.second).seconds) < 120) shown else it.second.format(DATE_TIME) }, { it.first })
        append(groups[shown].orEmpty().joinToString(", ")).append("\n")
        bold { append(shown) }
        append("\n")
        for ((value, sources) in groups - shown) {
            append("\n").append(sources.joinToString(", ")).append("\n").append(value).append("  ")
            bold { append(apart(date, all.first { it.second.format(DATE_TIME) == value }.second)) }
            append("\n")
        }
    }
    for ((k, v) in meta.unread) {
        bold { append(k) }
        append("  ").append(v).append("\n")
    }
}

// How far "other" is from "from", in its largest whole unit: "-2 years" for two and a half years earlier; "" when less than a minute
fun apart(from: LocalDateTime, other: LocalDateTime) = listOf(ChronoUnit.YEARS to "year", ChronoUnit.MONTHS to "month", ChronoUnit.DAYS to "day", ChronoUnit.HOURS to "hour", ChronoUnit.MINUTES to "minute")
    .map { (unit, name) -> unit.between(from, other) to name }.firstOrNull { it.first != 0L }
    ?.let { (n, name) -> "${if (n > 0) "+" else ""}$n $name${if (n == 1L || n == -1L) "" else "s"}" }.orEmpty()

// Makes the "no date set" sign (layout no_date) as tall as its own three lines of text, so its size never depends on the file name or turning
fun fitWarning(warning: View) {
    val icon = warning.findViewById<View>(R.id.noDateIcon)
    val h = (warning.findViewById<ViewGroup>(R.id.noDateText).getChildAt(0) as TextView).lineHeight * 3
    icon.layoutParams = icon.layoutParams.apply { width = h; height = h }
}

// What the place line says, once the file is read (until then dots): null while the place is looked up (dots), "no GPS" without a
// position, the place name, or the position itself where no place name is known
fun placeLine(lat: Double?, lon: Double?, place: String?): String? = when {
    lat == null || lon == null -> "no GPS"
    place == null -> null
    place.isEmpty() -> "%.4f, %.4f".format(Locale.ROOT, lat, lon)
    else -> place
}

// The photo info of layout photo_header, the same in the gallery, the move window and the folder browser. place: what placeLine says (dots
// for null); noDate: shows the "no date set" warning. hang: the warning hangs out below it, over what lies there (the gallery's photo), so
// the info box is only as tall as its two lines of text, and lies over the info text at the right, which takes the whole width; else it
// is as tall as the warning and beside the text.
class PhotoHeader(val view: View, hang: Boolean = false) {
    private val folder = view.findViewById<InfoText>(R.id.infoFolder)
    private val dot = view.findViewById<InfoText>(R.id.infoDot).apply { text = "  ·  " }
    private val name = view.findViewById<InfoText>(R.id.infoName)
    private val date = view.findViewById<InfoText>(R.id.infoDate)
    private val place = view.findViewById<InfoText>(R.id.infoPlace)
    private val placeDots = view.findViewById<View>(R.id.infoPlaceLoading)
    val noDate: View = view.findViewById(R.id.infoNoDate)
    private val noDateHang = view.findViewById<Overhang>(R.id.infoNoDateHang)
    private val dateRow = view.findViewById<View>(R.id.infoDateRow)
    private val hangs = hang

    init {
        fitWarning(noDate)
        folder.maxShare = .5f
        place.cutMiddle = true
        place.alignEnd = true
        if (hang) {
            noDateHang.hangs = true
            noDateHang.layoutParams = (noDateHang.layoutParams as LinearLayout.LayoutParams).apply {
                gravity = Gravity.TOP
                marginStart = 0
            }
            // small, its three lines about as tall as the two of the info, and on the backdrop, so the info text it lies over doesn't show
            // through
            (noDate.findViewById<ViewGroup>(R.id.noDateText).getChildAt(0) as TextView).textSize = 10f
            fitWarning(noDate)
            val dp = view.resources.displayMetrics.density
            noDate.setPadding((8 * dp).toInt(), 0, 0, (2 * dp).toInt())
            noDate.setBackgroundColor(android.util.TypedValue().also { view.context.theme.resolveAttribute(R.attr.mmBackdrop, it, true) }.data)
            // turned with the photo it gets another width
            noDate.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ -> if (r - l != or - ol) view.post { keepClear() } }
        }
    }

    // source: where the date comes from (see resolveDate), shown after it
    fun show(path: String, time: LocalDateTime?, source: String?, placeLine: String?, noDate: Boolean, accent: Int) {
        folder.text = path.substringBeforeLast('/').substringAfterLast('/')
        folder.color = accent
        dot.color = accent
        name.text = path.substringAfterLast('/')
        name.color = accent
        date.text = time?.format(DATE_TIME)?.let { it + source?.let { s -> "   $s" }.orEmpty() } ?: ""
        date.isVisible = date.text.isNotEmpty()
        place.text = placeLine.orEmpty()
        place.isVisible = placeLine != null
        placeDots.isVisible = placeLine == null
        noDateHang.isVisible = noDate
        keepClear()
    }

    // the place at the right keeps clear of the warning lying over the info (hang); the name above may run under it
    private fun keepClear() {
        val end = if (hangs && noDateHang.isVisible) noDate.width.takeIf { it > 0 } ?: View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED).let { u ->
            noDate.measure(u, u)
            noDate.measuredWidth
        } else 0
        if (dateRow.paddingEnd != end) dateRow.setPaddingRelative(0, 0, end, 0)
    }
}

// Holds one child, which lies over what is around it while hangs is set: it then takes no room at all, and the child is drawn with its top
// right corner at its place, over what lies to the left and below (the views around it must not clip it: clipChildren and clipToPadding off
// up to one large enough to hold it). Else it is an ordinary frame.
class Overhang(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
    var hangs = false
        set(v) {
            if (field != v) {
                field = v
                requestLayout()
            }
        }

    init {
        clipChildren = false
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (!hangs) return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        getChildAt(0)?.measure(unspecified, unspecified)
        setMeasuredDimension(0, 0)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        if (!hangs) return super.onLayout(changed, l, t, r, b)
        getChildAt(0)?.let { it.layout(-it.measuredWidth, 0, 0, it.measuredHeight) }
    }
}

// Fills the popup's views. place: what placeLine says; meta: null while the file is read (reading) or when it couldn't be
class PhotoInfo(val view: View) {
    private val name = view.findViewById<TextView>(R.id.popupName)
    private val place = view.findViewById<TextView>(R.id.popupPlace)
    private val placeDots = view.findViewById<View>(R.id.popupPlaceDots)
    private val camera = view.findViewById<TextView>(R.id.popupCamera)
    private val text = view.findViewById<TextView>(R.id.popupText)
    private val textDots = view.findViewById<View>(R.id.popupTextDots)
    val rename: View = view.findViewById(R.id.popupRename)
    val date: TextView = view.findViewById(R.id.popupDate)
    // at most a third of the popup's height, so the text still has room when the popup is turned sideways
    private val thumb = view.findViewById<ImageView>(R.id.popupThumb).also { t -> view.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ -> if (bottom - top > 0 && t.maxHeight != (bottom - top) / 3) t.beforeDraw { t.maxHeight = (bottom - top) / 3 } } }
    private var thumbPath: String? = null
    private var thumbJob: Job? = null
    private val noDate = view.findViewById<View>(R.id.popupNoDate).apply {
        setOnClickListener { if (date.isEnabled) date.performClick() }
        fitWarning(this)
    }

    // In portrait the photo is on top of the details and the buttons in two rows below; in landscape (also a popup turned sideways) the details
    // take the left and the photo and the buttons, one above the other, a narrow column on the right
    private var landscape: Boolean? = null
    init {
        view.addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
            val wide = r - l > b - t
            if (r - l > 0 && wide != landscape) view.beforeDraw { if (wide != landscape) arrange(wide) }
        }
    }

    private fun arrange(wide: Boolean) {
        landscape = wide
        val dp = view.resources.displayMetrics.density
        val card = view.findViewById<LinearLayout>(R.id.popupCard)
        val scroll = view.findViewById<View>(R.id.popupScroll)
        val side = view.findViewById<LinearLayout>(R.id.popupSide)
        val texts = view.findViewById<LinearLayout>(R.id.popupTexts)
        card.orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        view.findViewById<View>(R.id.popupSpacer).isVisible = wide
        scroll.layoutParams = if (wide) LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f) else LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        side.layoutParams = if (wide) LinearLayout.LayoutParams((168 * dp).toInt(), ViewGroup.LayoutParams.MATCH_PARENT).apply { marginStart = (16 * dp).toInt() } else LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        (thumb.parent as ViewGroup).removeView(thumb)
        if (wide) side.addView(thumb, 0, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        else texts.addView(thumb, 0, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = (12 * dp).toInt() })
        // the buttons: side by side, or stacked
        val row = view.findViewById<LinearLayout>(R.id.popupRow)
        row.orientation = if (wide) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        for (i in 0 until row.childCount) row.getChildAt(i).layoutParams = if (wide) LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            else LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) marginStart = (8 * dp).toInt() }
    }

    // a tap anywhere but on the buttons
    fun onClose(close: () -> Unit) {
        for (v in listOf(view, view.findViewById(R.id.popupCard), view.findViewById(R.id.popupTexts), view.findViewById(R.id.popupSide), thumb)) v.setOnClickListener { close() }
        // on the texts around it, a tap near "Open map" (see mapArea) opens the map; anywhere else it closes
        for (v in listOf(name, place, camera, text)) v.setOnTouchListener { v, e ->
            if (e.actionMasked == MotionEvent.ACTION_UP) {
                val at = mapAt
                val p = Rect(e.x.toInt(), e.y.toInt(), e.x.toInt(), e.y.toInt()).also { texts.offsetDescendantRectToMyCoords(v, it) }
                if (at != null && mapArea()?.contains(p.left.toFloat(), p.top.toFloat()) == true) runCatching { view.context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:${at.first},${at.second}?q=${at.first},${at.second}"))) }
                else close()
            }
            true
        }
    }

    // the photo's position when "Open map" shows, and where that is in the place line
    private var mapAt: Pair<Double, Double>? = null
    private var mapText = 0..0

    // the column of texts; taps are placed in it (not on the screen, as the popup may be turned)
    private val texts = view.findViewById<ViewGroup>(R.id.popupTexts)

    // In the texts' column, where a tap opens the map: "Open map" and around it, three times as tall and a line's height wider on each side,
    // so it is easy to hit
    private fun mapArea(): RectF? {
        val l = place.layout ?: return null
        if (!place.isVisible) return null
        val line = l.getLineForOffset(mapText.first)
        val h = l.getLineBottom(line) - l.getLineTop(line)
        val r = Rect(place.totalPaddingLeft + l.getPrimaryHorizontal(mapText.first).toInt(), place.totalPaddingTop + l.getLineTop(line), place.totalPaddingLeft + l.getLineRight(line).toInt(), place.totalPaddingTop + l.getLineBottom(line))
        texts.offsetDescendantRectToMyCoords(place, r)
        return RectF((r.left - h).toFloat(), (r.top - h).toFloat(), (r.right + h).toFloat(), (r.bottom + h).toFloat())
    }

    // The photo small on top: the shown picture when there is one (a photo in the gallery), else read in the background (a video's frame,
    // or on the other screens). again: read anew, after the file changed.
    fun thumb(path: String, picture: Drawable?, again: Boolean = false) {
        // a portrait picture is trimmed to its middle square, so it doesn't take the whole height
        val square = { b: Bitmap -> if (b.height > b.width) Bitmap.createBitmap(b, 0, (b.height - b.width) / 2, b.width, b.width) else b }
        (picture as? BitmapDrawable)?.bitmap?.let {
            thumbJob?.cancel()
            thumbPath = path
            thumb.setImageBitmap(square(it))
            thumb.isVisible = true
            return
        }
        if (path == thumbPath && !again) return
        // another file: the last one's picture goes right away, so it isn't shown for this one while reading (or when it has none)
        if (path != thumbPath) {
            thumb.setImageDrawable(null)
            thumb.isVisible = false
        }
        thumbPath = path
        thumbJob?.cancel()
        thumbJob = MainScope().launch {
            val bmp = withContext(Dispatchers.IO) { runCatching { Storage.thumbnail(path, 720) }.getOrNull() }
            if (thumbPath != path) return@launch
            thumb.setImageBitmap(bmp?.let(square))
            thumb.isVisible = bmp != null
        }
    }

    fun show(path: String, placeLine: String?, meta: Meta?, reading: Boolean, accent: Int) {
        // where it is: the server and share (or the phone), the source or destination folder it is in, the folders below that, then its name
        val base = if (Storage.isSmb(path)) path.split('/').take(4).joinToString("/") else Environment.getExternalStorageDirectory().path
        val dir = path.substringBeforeLast('/')
        val prefs = Prefs(view.context)
        val top = (prefs.sources + prefs.destinations.map { it.second }).filter { dir == it || dir.startsWith("$it/") }.maxByOrNull { it.length } ?: base
        name.text = buildSpannedString {
            for (line in listOf(if (Storage.isSmb(path)) displayPath(base) else "Phone", top.removePrefix(base).trim('/'), dir.removePrefix(top).trim('/')).filter { it.isNotEmpty() }) append(line).append("\n")
            bold { append(path.substringAfterLast('/')) }
        }
        // the place, and right after it "Open map": the position in the phone's map app (see onClose)
        val lat = meta?.lat
        val lon = meta?.lon
        mapAt = if (placeLine != null && lat != null && lon != null) lat to lon else null
        place.text = if (mapAt != null) buildSpannedString {
            append(placeLine).append("   ")
            mapText = length until length + 8
            bold { color(accent) { append("Open map") } }
        } else placeLine.orEmpty()
        place.isVisible = placeLine != null
        placeDots.isVisible = placeLine == null && (reading || meta != null)
        // the camera's name (see photoMeta) below the place, not among the details
        val cameraName = meta?.details?.firstOrNull { it.first == "Camera" }?.second
        camera.text = cameraName.orEmpty()
        camera.isVisible = cameraName != null
        textDots.isVisible = meta == null && reading
        text.isVisible = !textDots.isVisible
        text.text = buildSpannedString {
            append("\n")
            bold { color(accent) { append("Dates") } }
            append("\n")
            if (meta != null) append(dateText(meta))
            append("\n")
            bold { color(accent) { append("Details") } }
            append("\n")
            for ((k, v) in meta?.details.orEmpty().filter { it.first != "Camera" }) {
                bold { append(k) }
                append("  ").append(v).append("\n")
            }
        }
        // "Set" when the file has no taken date yet; a photo then gets a warning, as Immich can't date it right
        val hasTaken = meta?.hasTaken == true
        noDate.isVisible = meta != null && !hasTaken
        date.text = if (hasTaken) "Edit date" else "Set date"
        // a HEIC photo's taken date can only be changed, not added (see setHeifTaken)
        val editable = Storage.canSetTaken(path) && (hasTaken || meta == null || Storage.canAddTaken(path))
        date.isEnabled = editable
    }
}

// The popup as a dialog, for screens other than the gallery. Opens right away with what the screen knows of the file already (known, picture),
// else reads it meanwhile. It stays open after a change and shows the file as it is then; the screen hears about changes through the callbacks.
fun showPhotoInfo(activity: AppCompatActivity, path: String, accent: Int, known: Meta? = null, picture: Drawable? = null, onRenamed: (List<Pair<String, String>>) -> Unit = {}, onRedated: (LocalDateTime) -> Unit = {}) {
    val root = LayoutInflater.from(activity).inflate(R.layout.photo_info, null).apply { visibility = View.VISIBLE }
    val info = PhotoInfo(root)
    val dialog = Dialog(activity).apply {
        // turned with the screen it is shown on (see Turns)
        val turn = activity.turn
        setContentView(SidewaysFrame(activity, null).apply {
            this.turn = turn
            follow = activity is Turns
            addView(root)
        })
        window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        window?.setBackgroundDrawable(null)
    }
    info.onClose { dialog.dismiss() }
    var file = path
    var meta: Meta? = null
    var place: String? = null
    fun show(reading: Boolean) = info.show(file, meta?.let { placeLine(it.lat, it.lon, place) }, meta, reading, accent)
    // (again) after a change: a new name or taken date, so the picture stays
    suspend fun read() {
        meta = null
        show(true)
        meta = withContext(Dispatchers.IO) { runCatching { Storage.readMeta(Media(file)) }.getOrNull() }
        val lat = meta?.lat
        val lon = meta?.lon
        place = if (lat != null && lon != null) Places.cachedDetail(lat, lon) else null
        show(false)
        if (lat == null || lon == null || place != null) return
        Places.lookUp(activity, lat, lon)
        place = Places.cachedDetail(lat, lon)
        show(false)
    }
    info.rename.setOnClickListener {
        activity.lifecycleScope.launch {
            val pairs = renamePhoto(activity, file) ?: return@launch
            pairs.firstOrNull { it.first == file }?.let { file = it.second }
            onRenamed(pairs)
            read()
        }
    }
    info.date.setOnClickListener {
        activity.lifecycleScope.launch {
            val new = changeTaken(activity, file, meta) ?: return@launch
            onRedated(new)
            read()
        }
    }
    dialog.show()
    dialog.window?.hideStatusBarAndAwake()
    info.thumb(file, picture)
    if (known == null) return activity.lifecycleScope.launch { read() }.let {}
    meta = known
    place = known.lat?.let { lat -> known.lon?.let { lon -> Places.cachedDetail(lat, lon) } }
    show(false)
    val lat = known.lat
    val lon = known.lon
    if (lat != null && lon != null && place == null) activity.lifecycleScope.launch {
        Places.lookUp(activity, lat, lon)
        place = Places.cachedDetail(lat, lon)
        show(false)
    }
}
