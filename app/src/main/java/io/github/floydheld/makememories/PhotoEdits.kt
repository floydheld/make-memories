package io.github.floydheld.makememories

import android.content.DialogInterface
import android.widget.DatePicker
import android.widget.TimePicker
import androidx.appcompat.app.AppCompatActivity
import android.graphics.Color
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import androidx.core.text.italic
import androidx.core.text.scale
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.suspendCancellableCoroutine
import java.time.format.DateTimeFormatter
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlin.coroutines.resume
import kotlin.math.abs

// Changes made from the photo info popup: renaming the file, and setting its EXIF taken date and time

// Asks for the new name; related files (RAW, sidecars, live photo video) follow, as set in settings (see Storage.related). Returns old and new path of everything renamed, or null.
suspend fun renamePhoto(activity: AppCompatActivity, path: String): List<Pair<String, String>>? {
    val name = path.substringAfterLast('/')
    val base = name.substringBeforeLast('.')
    val newName = askText(activity, "Rename $name", name, 0 until base.length, "Rename")?.takeIf { it != name } ?: return null
    badName(newName, Storage.isSmb(path))?.let {
        showError(activity, "Couldn't rename $name", IllegalArgumentException(it))
        return null
    }
    val folder = path.substringBeforeLast('/')
    val related = busy(activity, null) { runCatching { Storage.related(path) }.getOrDefault(emptyList()) }
    val newBase = newName.substringBeforeLast('.')
    val pairs = listOf(path to "$folder/$newName") + related.map { it to "$folder/$newBase" + it.substringAfterLast('/').substring(base.length) }
    val done = mutableListOf<Pair<String, String>>()
    runCatching { busy(activity, "Renaming…") { pairs.forEach { (from, to) -> Storage.move(from, to).also { done += from to to } } } }.onFailure { showError(activity, "Couldn't rename $name", it) }
    Storage.tellMediaStore(activity, done.flatMap { it.toList() })
    return done.takeIf { it.isNotEmpty() }
}

// Sets the EXIF taken date and time (a video's recording date): to one found elsewhere in the file, its name, the file dates or the GPS time,
// or to a picked one. Starts from the taken date, or the shown date when the file has none. Returns the new one, or null.
suspend fun changeTaken(activity: AppCompatActivity, path: String, meta: Meta?): LocalDateTime? {
    val name = path.substringAfterLast('/')
    // what was read of the file has it already; only without that the file is read
    val taken = if (meta != null) meta.found.firstOrNull { it.first == "Taken (EXIF)" || it.first == "Recorded (video)" }?.second else busy(activity, "Reading $name") { Storage.taken(path) }
    val current = taken ?: meta?.date ?: LocalDateTime.now()
    // the GPS time needs the time zone at the photo's position, which comes with the place
    val lat = meta?.lat
    val lon = meta?.lon
    if (meta?.gpsUtc != null && lat != null && lon != null) Places.lookUp(activity, lat, lon)
    // with a taken date, every other date found, each once (to the minute) with all its sources and how far it is from it (less than 2
    // minutes off counts as the same). Without one, as before moving it (see undatedChoices)
    val others = if (taken == null) undatedChoices(activity, meta)
        else dateChoices(meta).filter { (date, _) -> abs(Duration.between(current, date).seconds) >= 120 }
            .map { (date, sources) -> date to date.format(DATE_TIME) + apart(current, date).let { if (it.isEmpty()) "" else "  ($it)" } + "   " + sources }
    val kind = if (Media(path).isVideo) "Recording" else "Taken"
    val title = if (taken == null) "Set a date first" else "$kind ${current.format(DATE_TIME)}: change it to"
    val choice = chooseOne(activity, title, others.map { it.second } + PICK) ?: return null
    val new = if (choice < others.size) others[choice].first
    else LocalDateTime.of(pickDate(activity, current.toLocalDate()) ?: return null, pickTime(activity, current.toLocalTime()) ?: return null)
    if (new == current && taken != null) return null
    return runCatching { busy(activity, "Changing the date of $name") { Storage.setTaken(activity, path, new) }; new }.getOrElse {
        showError(activity, "Couldn't change the date of $name", it)
        null
    }
}

// The dates to choose from: every date found (metadata, file name, file dates, GPS time), and the file dates' days at 00:00 as well, as a file
// copied or saved later keeps only its day right at best. Each once (to the minute), with all its sources.
private fun dateChoices(meta: Meta?): List<Pair<LocalDateTime, String>> {
    val found = meta?.found.orEmpty() + listOfNotNull(gpsTime(meta))
    val days = found.filter { (source, date) -> (source == "File modified" || source == "File created") && date.toLocalTime() >= LocalTime.of(0, 1) }
        .map { (source, date) -> "$source (its day)" to date.toLocalDate().atStartOfDay() }
    return (found + days).groupBy { it.second.format(DATE_TIME) }.values.map { same -> same.first().second to same.joinToString(", ") { it.first } }
}

// The choices for a file without a taken date, each with its line and below it its sources in italics: first the days it may be from without a
// time (00:00), as found in its name or as the file dates' days, which a file copied or saved later keeps right at best; then every date
// found with its time. Each once, with all its sources, and how far it is from the date shown (the first one without it): the days only
// in whole days (months, years), as they have no time.
private fun undatedChoices(activity: AppCompatActivity, meta: Meta?): List<Pair<LocalDateTime, CharSequence>> {
    val found = meta?.found.orEmpty() + listOfNotNull(gpsTime(meta))
    val days = found.filter { (source, date) -> source == "In file name" || source == "File modified" || source == "File created" || date.toLocalTime() == LocalTime.MIDNIGHT }
        .groupBy({ it.second.toLocalDate() }, { it.first }).map { (day, sources) -> day.atStartOfDay() to sources }
    val timed = found.filter { it.second.toLocalTime() != LocalTime.MIDNIGHT }
        .groupBy({ it.second.format(DATE_TIME) }, { it }).values.map { same -> same.first().second to same.map { it.first } }
    val shown = meta?.date ?: days.firstOrNull()?.first ?: return emptyList()
    val faint = MaterialColors.getColor(activity, com.google.android.material.R.attr.colorOnSurfaceVariant, Color.GRAY)
    return (days.map { it to true } + timed.map { it to false }).map { (choice, timeless) ->
        val (date, sources) = choice
        val off = (if (timeless) apart(shown.toLocalDate().atStartOfDay(), date) else apart(shown, date)).takeIf { it.isNotEmpty() }?.let { "  ($it)" }.orEmpty()
        date to buildSpannedString {
            append(if (timeless) date.format(DAY) + " (no time)" else date.format(DATE_TIME)).append(off).append("\n")
            italic { scale(.85f) { color(faint) { append(sourceNames(sources)) } } }
        }
    }
}

// The sources of a date, short: "file name", "file modified/created" when both are the same, "GPS"
private fun sourceNames(sources: List<String>): String {
    val all = sources.distinct()
    val both = "File modified" in all && "File created" in all
    return all.filter { !(both && it == "File created") }.joinToString(", ") {
        when {
            both && it == "File modified" -> "file modified/created"
            it == "In file name" -> "file name"
            it.startsWith("GPS time") -> "GPS" + it.removePrefix("GPS time")
            else -> it.replaceFirstChar { c -> c.lowercase() }
        }
    }
}

private const val PICK = "Pick a date and time…"
private val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy.MM.dd")

// Before moving a photo that has no taken date: asks for one, from the dates found (file name, file dates, GPS time) or picked, and writes it.
// Returns true after setting it (newTaken gets it), null when cancelled or it couldn't be set: it isn't moved without one.
suspend fun offerTaken(activity: AppCompatActivity, path: String, meta: Meta?, newTaken: (LocalDateTime) -> Unit): Boolean? {
    val name = path.substringAfterLast('/')
    val lat = meta?.lat
    val lon = meta?.lon
    if (meta?.gpsUtc != null && lat != null && lon != null) Places.lookUp(activity, lat, lon)
    val found = undatedChoices(activity, meta)
    val choice = chooseOne(activity, "Set a date first", found.map { it.second } + PICK) ?: return null
    val start = meta?.date ?: LocalDateTime.now()
    val new = if (choice < found.size) found[choice].first
    else LocalDateTime.of(pickDate(activity, start.toLocalDate()) ?: return null, pickTime(activity, start.toLocalTime()) ?: return null)
    return runCatching { busy(activity, "Setting the date of $name") { Storage.setTaken(activity, path, new) } }.fold({ newTaken(new); true }, {
        showError(activity, "Couldn't set the date of $name", it)
        null
    })
}

// The date and the time, each turned with the screen like the app's other dialogs (see cardDialog): wheels to turn, as they fit there either way

private suspend fun pickDate(activity: AppCompatActivity, initial: LocalDate): LocalDate? = suspendCancellableCoroutine { cont ->
    val picker = (activity.layoutInflater.inflate(R.layout.date_wheels, null) as DatePicker).apply { updateDate(initial.year, initial.monthValue - 1, initial.dayOfMonth) }
    val dialog = cardDialog(activity, "Date", body = picker, positive = "Next", negative = "Cancel") { which -> if (cont.isActive) cont.resume(if (which == DialogInterface.BUTTON_POSITIVE) LocalDate.of(picker.year, picker.month + 1, picker.dayOfMonth) else null) }
    cont.invokeOnCancellation { dialog.dismiss() }
}

private suspend fun pickTime(activity: AppCompatActivity, initial: LocalTime): LocalTime? = suspendCancellableCoroutine { cont ->
    val picker = (activity.layoutInflater.inflate(R.layout.time_wheels, null) as TimePicker).apply {
        setIs24HourView(true)
        hour = initial.hour
        minute = initial.minute
    }
    val dialog = cardDialog(activity, "Time", body = picker, positive = "OK", negative = "Cancel") { which -> if (cont.isActive) cont.resume(if (which == DialogInterface.BUTTON_POSITIVE) LocalTime.of(picker.hour, picker.minute) else null) }
    cont.invokeOnCancellation { dialog.dismiss() }
}
