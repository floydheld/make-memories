package io.github.floydheld.makememories

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.RemoteViews
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.util.concurrent.TimeUnit

// The memories widget: a photo from Immich's "on this day" memories (those of the days around today when there are none), or a random one of
// the photos added last (as many as chosen), of the person whose API key was chosen when it was placed (see Feed). Under it how many years ago
// (or the day taken), and the event folder it is in. Tapping it opens that memory's slides in the Immich app (or the photo there); the buttons
// in its corner, all of today's memories one after another in the Immich app (as its memory lane at the top does), and Immich's timeline at
// the photo in the browser; those at its sides go back to the photos shown before and on again. A line on top tells when Immich can't be
// reached or a newer Immich is out. Each time the screen turns off it changes to another photo, kept on the phone beforehand, so the next unlock shows
// the new one right away (see MemoryWidgetService); a few are kept ready, also for when Immich can't be reached.
class MemoryWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        Memories.render(context, ids)
        MemoryWidgetService.start(context)
        MemoryWidgetWorker.runNow(context, newPhoto = false)
    }

    // the previous and next buttons (see Memories.go)
    override fun onReceive(context: Context, intent: Intent) {
        val forward = when (intent.action) {
            Memories.ACTION_NEXT -> true
            Memories.ACTION_PREV -> false
            else -> return super.onReceive(context, intent)
        }
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val done = goAsync()
        Memories.scope.launch {
            try { Memories.go(context.applicationContext, id, forward) } finally { done.finish() }
        }
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        Memories.render(context, intArrayOf(id))
    }

    override fun onEnabled(context: Context) {
        MemoryWidgetWorker.schedule(context)
    }

    override fun onDeleted(context: Context, ids: IntArray) {
        Memories.forget(context, ids)
    }

    override fun onDisabled(context: Context) {
        MemoryWidgetService.stop(context)
        WorkManager.getInstance(context).cancelUniqueWork(MemoryWidgetWorker.HOURLY)
    }
}

// What a widget shows: whose photos, and either Immich's memories (recent 0) or a random one of the `recent` photos added last. key: the folder
// its photos and state are kept in, shared by the widgets that show the same. Kept for each widget as "user" or "user|recent".
data class Feed(val user: String, val recent: Int = 0) {
    val key get() = if (recent > 0) "$user-recent$recent" else user
    fun pref() = if (recent > 0) "$user|$recent" else user
    companion object {
        fun of(v: String) = v.split('|').let { Feed(it[0], it.getOrNull(1)?.toIntOrNull() ?: 0) }
    }
}

object Memories {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    // photos kept ready on the phone, not shown yet today
    private const val READY = 3
    private const val VERSION_EVERY = 12 * 3600_000L
    // the photos added last are looked for once a day, in the morning from this hour on (listed again only when photos were added)
    private const val LIST_FROM_HOUR = 6
    // the photos shown before, to go back to with the previous button: at most so many
    private const val HISTORY = 20
    const val ACTION_PREV = "io.github.floydheld.makememories.widget.PREV"
    const val ACTION_NEXT = "io.github.floydheld.makememories.widget.NEXT"

    // a photo of a memory: the memory, the asset, the year it is from, the event folder it is in (see Albums.folderOf), or "". One of
    // the photos added last has no memory, and the day it was taken ("2024-03-12", or "").
    data class Photo(val memory: String, val asset: String, val year: Int, val folder: String, val taken: String = "") {
        fun json(): JSONObject = JSONObject().put("memory", memory).put("asset", asset).put("year", year).put("folder", folder).put("taken", taken)
        companion object {
            fun of(o: JSONObject) = Photo(o.getString("memory"), o.getString("asset"), o.getInt("year"), o.optString("folder"), o.optString("taken"))
        }
    }

    // What a feed's widgets show, kept in memories/<feed key>/state.json next to the photos: the day the photos were listed (for those added last
    // also the months they were added in then, see Immich.addedMonths), their photos, those shown that day, the one shown now, whether Immich
    // couldn't be reached last time, the newer Immich that is out, if any, and whether the photos are of that day's own memories (not of the days around it), so Immich's memory lane has them too.
    // back: those shown before, the last one last; forward: those gone back past, the next one first.
    private class State(var day: String = "", var photos: List<Photo> = emptyList(), var shown: MutableSet<String> = mutableSetOf(), var current: Photo? = null,
                        var unreachable: Boolean = false, var release: String = "", var versionAt: Long = 0, var ofTheDay: Boolean = false,
                        var months: String = "",
                        val back: MutableList<Photo> = mutableListOf(), val forward: MutableList<Photo> = mutableListOf()) {
        // shows p, the one shown so far kept to go back to
        fun moveOn(p: Photo) {
            current?.let { back += it }
            while (back.size > HISTORY) back.removeAt(0)
            current = p
        }

        fun json(): JSONObject = JSONObject().put("day", day).put("photos", JSONArray(photos.map { it.json() })).put("shown", JSONArray(shown.toList()))
            .put("current", current?.json()).put("unreachable", unreachable).put("release", release).put("versionAt", versionAt).put("ofTheDay", ofTheDay)
            .put("months", months).put("back", JSONArray(back.map { it.json() })).put("forward", JSONArray(forward.map { it.json() }))
        companion object {
            private fun photos(a: JSONArray?) = a?.let { List(it.length()) { i -> Photo.of(it.getJSONObject(i)) } }.orEmpty()
            // kept before ofTheDay was: the day's memories read again
            fun of(o: JSONObject) = State(if (o.has("ofTheDay")) o.optString("day") else "", photos(o.optJSONArray("photos")),
                o.optJSONArray("shown")?.let { a -> MutableList(a.length()) { a.getString(it) }.toMutableSet() } ?: mutableSetOf(),
                o.optJSONObject("current")?.let(Photo::of), o.optBoolean("unreachable"), o.optString("release"), o.optLong("versionAt"), o.optBoolean("ofTheDay"),
                o.optString("months"), photos(o.optJSONArray("back")).toMutableList(), photos(o.optJSONArray("forward")).toMutableList())
        }
    }

    // the widgets placed, each with what it shows
    private fun widgetPrefs(context: Context) = context.getSharedPreferences("widgets", Context.MODE_PRIVATE)
    fun widgets(context: Context): Map<Int, Feed> = widgetPrefs(context).all.mapNotNull { (k, v) -> k.toIntOrNull()?.let { id -> (v as? String)?.let { id to Feed.of(it) } } }.toMap()
        .filterKeys { it in AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, MemoryWidget::class.java)) }
    fun choose(context: Context, widget: Int, feed: Feed) {
        widgetPrefs(context).edit(commit = true) { putString(widget.toString(), feed.pref()) }
        tidy(context)
    }
    fun forget(context: Context, ids: IntArray) {
        widgetPrefs(context).edit(commit = true) { ids.forEach { remove(it.toString()) } }
        tidy(context)
    }

    // the photos of what no widget shows any more (its last one removed, or changed to show something else)
    private fun tidy(context: Context) {
        val used = widgets(context).values.map { it.key }.toSet()
        File(context.filesDir, "memories").listFiles()?.filter { it.isDirectory && it.name !in used }?.forEach { it.deleteRecursively() }
    }

    private fun dir(context: Context, key: String) = File(context.filesDir, "memories/$key").apply { mkdirs() }
    private fun file(context: Context, key: String, asset: String) = File(dir(context, key), "$asset.jpg")
    private fun load(context: Context, key: String) = runCatching { State.of(JSONObject(File(dir(context, key), "state.json").readText())) }.getOrElse { State() }
    private fun save(context: Context, key: String, s: State) {
        val tmp = File(dir(context, key), "state.json.new")
        tmp.writeText(s.json().toString())
        tmp.renameTo(File(dir(context, key), "state.json"))
    }

    // When the screen turns off: the next photo, while the phone stays awake for it
    fun onScreenOff(context: Context) {
        val wake = context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "makememories:widget").apply { acquire(60_000) }
        scope.launch {
            try { next(context.applicationContext, newPhoto = true) } finally { if (wake.isHeld) wake.release() }
        }
    }

    // For each feed with a widget: another photo when newPhoto, from those kept ready (or, with none, as soon as one is loaded); then its
    // photos listed when due, photos loaded to have a few ready, and Immich's version checked now and then
    suspend fun next(context: Context, newPhoto: Boolean) {
        for (feed in widgets(context).values.distinct()) lock.withLock { runCatching { step(context, feed, newPhoto) } }
    }

    // The widget's previous and next buttons, for all widgets showing the same: back through the photos shown before, and forward again
    // through them, then on to a new one (loaded first when none is ready)
    suspend fun go(context: Context, widget: Int, forward: Boolean) {
        val feed = widgets(context)[widget] ?: return
        lock.withLock {
            runCatching {
                val s = load(context, feed.key)
                fun there(p: Photo) = file(context, feed.key, p.asset).exists()
                if (forward) {
                    val p = generateSequence { s.forward.removeFirstOrNull() }.firstOrNull(::there)
                    if (p == null) {
                        save(context, feed.key, s)
                        return@runCatching step(context, feed, newPhoto = true)
                    }
                    s.moveOn(p)
                } else {
                    val p = generateSequence { s.back.removeLastOrNull() }.firstOrNull(::there) ?: return@runCatching
                    s.current?.let { s.forward.add(0, it) }
                    s.current = p
                }
                save(context, feed.key, s)
                render(context, feed)
            }
        }
    }

    // The sync's step for the photos added last (see ImmichSync): listed now for each widget that shows them, of the people (user ids)
    // chosen, rather than next morning
    suspend fun fetchRecent(context: Context, users: Set<String>): String {
        val feeds = widgets(context).values.filter { it.recent > 0 && it.user in users }.distinct()
        if (feeds.isEmpty()) return "no widget shows them"
        var failed = 0
        for (feed in feeds) lock.withLock {
            runCatching { step(context, feed, newPhoto = false, force = true) }
            if (load(context, feed.key).unreachable) failed++
        }
        if (failed > 0) error("Immich couldn't be reached for ${if (feeds.size == 1) "the widget" else "$failed of ${feeds.size} widgets"}")
        return feeds.joinToString(", ") { "the last ${it.recent}" } + " listed again"
    }

    // force: the photos listed now, whenever they were before
    private fun step(context: Context, feed: Feed, newPhoto: Boolean, force: Boolean = false) {
        val prefs = Prefs(context)
        val key = feed.key
        val s = load(context, key)
        val today = LocalDate.now().toString()
        // whether the photos listed are the ones to show: today's memories, or those added last (until listed again)
        fun listed() = if (feed.recent > 0) s.day.isNotEmpty() else s.day == today
        // today's memories as soon as the day begins; those added last once a day, in the morning (until then, yesterday's)
        val due = force || if (feed.recent > 0) s.day.isEmpty() || s.day != today && java.time.LocalTime.now().hour >= LIST_FROM_HOUR else s.day != today
        var picked = false
        if (newPhoto && listed()) picked = pick(context, key, s)
        if (picked) {
            save(context, key, s)
            render(context, feed)
        }
        val api = prefs.immichKeys.firstOrNull { it.userId == feed.user }?.let { Immich.from(prefs, it) }
        if (api == null) {
            // without its key, whatever is kept still changes
            if (newPhoto && !picked) pick(context, key, s)
            save(context, key, s)
            return render(context, feed)
        }
        // once Immich couldn't be reached, it isn't tried again this time, so the next time isn't kept waiting
        var reached = false
        var failed = false
        if (due) runCatching { if (feed.recent > 0) (recentlyAdded(api, feed.recent, s) ?: s.photos) to false else photosAround(api, LocalDate.now()) }.onSuccess { (photos, ofTheDay) ->
            // those added last that were shown stay shown when listed again; a new day's memories are all new
            if (feed.recent > 0) s.shown.retainAll(photos.map { it.asset }.toSet()) else s.shown.clear()
            s.day = today
            s.photos = photos
            s.ofTheDay = ofTheDay
            reached = true
        }.onFailure { failed = true; s.unreachable = true }
        if (newPhoto && !picked) {
            picked = pick(context, key, s)
            if (!picked && !failed) {
                val loaded = load(context, key, s, api, 1)
                if (loaded > 0) reached = true
                // can't be reached: those kept come again
                if (loaded < 0) {
                    failed = true
                    s.unreachable = true
                }
                if (loaded != 0) picked = pick(context, key, s)
            }
            // the day changed while Immich can't be reached: yesterday's photos rather than the same one again
            if (!picked && (!listed() || failed)) {
                s.unreachable = true
                pick(context, key, s)
            }
            save(context, key, s)
            render(context, feed)
        }
        if (!failed && listed()) {
            val ready = s.photos.count { it.asset !in s.shown && file(context, key, it.asset).exists() }
            if (ready < READY) load(context, key, s, api, READY - ready).let { if (it > 0) reached = true else if (it < 0) failed = true }
        }
        // the photos no longer listed aren't needed any more, but for those to go back and forth to; those shown already are kept, to come
        // again when Immich can't be reached
        val keep = (s.photos + s.back + s.forward + listOfNotNull(s.current)).map { "${it.asset}.jpg" }.toSet()
        dir(context, key).listFiles { f -> f.name.endsWith(".jpg") && f.name !in keep }?.forEach { it.delete() }
        if (!failed && System.currentTimeMillis() - s.versionAt > VERSION_EVERY) runCatching {
            val server = api.version()
            val newest = api.release() ?: latestRelease()
            s.release = newest?.takeIf { newer(it, server) }.orEmpty()
            s.versionAt = System.currentTimeMillis()
            reached = true
        }
        if (!reached && !failed) reached = runCatching { api.ping() }.isSuccess
        s.unreachable = !reached
        save(context, key, s)
        render(context, feed)
    }

    // A photo not shown yet today, from those kept ready; when all were shown (or Immich can't be reached for more), those kept come again, but
    // for the one shown now. The one shown so far is kept to go back to. False when none is ready.
    private fun pick(context: Context, key: String, s: State): Boolean {
        fun ready() = s.photos.filter { it.asset != s.current?.asset && it.asset !in s.shown && file(context, key, it.asset).exists() }
        var ready = ready()
        if (ready.isEmpty() && (s.unreachable || s.photos.all { it.asset in s.shown || it.asset == s.current?.asset })) {
            s.shown.clear()
            ready = ready()
        }
        val p = ready.randomOrNull() ?: return false
        s.forward.clear()
        s.moveOn(p)
        s.shown += p.asset
        return true
    }

    // Loads up to n previews of photos not shown yet: the number loaded, or -1 when Immich couldn't be reached
    private fun load(context: Context, key: String, s: State, api: Immich, n: Int): Int {
        var loaded = 0
        for (p in s.photos.filter { it.asset !in s.shown && !file(context, key, it.asset).exists() }.shuffled().take(n)) {
            val bytes = runCatching { api.preview(p.asset) }.getOrElse { return if (loaded > 0) loaded else -1 }
            // the timeline lists the photos added last without their paths: the event folder looked up now, once for each
            if (p.memory.isEmpty()) runCatching { folderName(api.originalPath(p.asset)) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { folder ->
                s.photos = s.photos.map { if (it.asset == p.asset) it.copy(folder = folder) else it }
            }
            val tmp = File(dir(context, key), "${p.asset}.new")
            tmp.writeBytes(bytes)
            tmp.renameTo(file(context, key, p.asset))
            loaded++
        }
        return loaded
    }

    private fun folderName(path: String) = Albums.folderOf(path)?.let(Albums::nameOf).orEmpty()

    // the photos of today's memories; with none, of the three days before and after (then false)
    private fun photosAround(api: Immich, today: LocalDate): Pair<List<Photo>, Boolean> {
        val days = listOf(today) + (1L..3L).flatMap { listOf(today.minusDays(it), today.plusDays(it)) }
        var memories = api.memories(today)
        val ofTheDay = memories.isNotEmpty()
        if (!ofTheDay) memories = days.drop(1).flatMap { api.memories(it) }.distinctBy { it.id }
        return memories.flatMap { m -> m.assets.map { (asset, path) -> Photo(m.id, asset, m.year, folderName(path)) } }.distinctBy { it.asset } to ofTheDay
    }

    // the n photos added last (see Immich.recentlyAdded); their event folders as found when they were loaded (see load). Null when none were
    // added or taken out since s was listed: the months they were added in are the same.
    private fun recentlyAdded(api: Immich, n: Int, s: State): List<Photo>? {
        val months = api.addedMonths()
        if (months == s.months && s.photos.isNotEmpty()) return null
        val folders = s.photos.associate { it.asset to it.folder }
        return api.recentlyAdded(n, months).map { (asset, taken) -> Photo("", asset, taken.take(4).toIntOrNull() ?: 0, folders[asset].orEmpty(), taken) }
            .also { s.months = months }
    }

    // the newest Immich release on GitHub, for keys that may not read Immich's own version check; as "3.4.1"
    private fun latestRelease(): String? = runCatching {
        val c = URL("https://api.github.com/repos/immich-app/immich/releases/latest").openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 15_000
        c.setRequestProperty("Accept", "application/vnd.github+json")
        JSONObject(c.inputStream.bufferedReader().use { it.readText() }).getString("tag_name").removePrefix("v")
    }.getOrNull()

    private fun newer(a: String, b: String): Boolean {
        val x = a.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val y = b.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) (x.getOrElse(i) { 0 }).compareTo(y.getOrElse(i) { 0 }).let { if (it != 0) return it > 0 }
        return false
    }

    fun render(context: Context, feed: Feed) = render(context, widgets(context).filterValues { it == feed }.keys.toIntArray())

    // a memory: how many years ago; one of the photos added last: the day taken. Then the event folder.
    fun label(p: Photo) = when {
        p.memory.isNotEmpty() -> (LocalDate.now().year - p.year).let { years -> "$years ${if (years == 1) "year" else "years"} ago" }
        else -> runCatching { LocalDate.parse(p.taken).format(java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM)) }.getOrDefault("")
    }.let { date -> listOf(date, p.folder).filter { it.isNotEmpty() }.joinToString(" · ") }

    fun render(context: Context, ids: IntArray) {
        val manager = AppWidgetManager.getInstance(context)
        val feeds = widgets(context)
        val prefs = Prefs(context)
        val url = prefs.immichUrl?.takeIf { it.isNotBlank() }
        for (id in ids) {
            val feed = feeds[id]
            val s = feed?.let { load(context, it.key) } ?: State()
            val views = RemoteViews(context.packageName, R.layout.widget_memory)
            val photo = s.current?.takeIf { file(context, feed!!.key, it.asset).exists() }
            val bitmap = photo?.let { decode(file(context, feed!!.key, it.asset), sizeOf(context, manager, id)) }
            if (bitmap != null) views.setImageViewBitmap(R.id.photo, bitmap)
            views.setViewVisibility(R.id.photo, if (bitmap != null) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.bottom, if (bitmap != null) View.VISIBLE else View.GONE)
            val hasKey = feed != null && prefs.immichKeys.any { it.userId == feed.user }
            val recent = (feed?.recent ?: 0) > 0
            views.setViewVisibility(R.id.empty, if (bitmap == null) View.VISIBLE else View.GONE)
            views.setTextViewText(R.id.empty, when {
                !hasKey -> "No API key for this widget. Hold it and choose one in its settings."
                s.day.isEmpty() -> if (recent) "Looking for the photos added last…" else "Looking for memories…"
                s.photos.isEmpty() -> if (recent) "No photos added in the last ten years" else "No memories around today"
                else -> "Loading…"
            })
            if (photo != null) views.setTextViewText(R.id.label, label(photo))
            val status = when {
                !hasKey -> ""
                s.unreachable -> "Immich can't be reached"
                s.release.isNotEmpty() -> "Immich ${s.release} is out"
                else -> ""
            }
            views.setTextViewText(R.id.status, status)
            views.setViewVisibility(R.id.status, if (status.isEmpty()) View.GONE else View.VISIBLE)
            fun open(uri: String, code: Int) = PendingIntent.getActivity(context, id * 4 + code, Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            // the memory's slides in the Immich app, or the photo added last there, else the app itself
            views.setOnClickPendingIntent(android.R.id.background, open(photo?.let { if (it.memory.isNotEmpty()) "immich://memory?id=${it.memory}" else "immich://asset?id=${it.asset}" } ?: "immich://", 0))
            if (photo != null && url != null) views.setOnClickPendingIntent(R.id.timeline, open(Immich.timelineUrl(url, photo.asset), 1))
            views.setViewVisibility(R.id.timeline, if (photo != null && url != null) View.VISIBLE else View.GONE)
            // all of today's memories in a row, as the Immich app's memory lane opens them (it has none when those shown are of the days around)
            val lane = photo != null && s.ofTheDay && s.day == LocalDate.now().toString()
            if (lane) views.setOnClickPendingIntent(R.id.lane, open("immich://memory", 3))
            views.setViewVisibility(R.id.lane, if (lane) View.VISIBLE else View.GONE)
            if (status.isNotEmpty() && !s.unreachable) views.setOnClickPendingIntent(R.id.status, open("https://github.com/immich-app/immich/releases/tag/v${s.release}", 2))
            // back to the photo shown before, when there is one kept; on to the next one, gone back past or new
            fun button(action: String) = PendingIntent.getBroadcast(context, id, Intent(context, MemoryWidget::class.java).setAction(action).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val back = photo != null && s.back.any { file(context, feed!!.key, it.asset).exists() }
            views.setOnClickPendingIntent(R.id.prev, button(ACTION_PREV))
            views.setOnClickPendingIntent(R.id.next, button(ACTION_NEXT))
            views.setViewVisibility(R.id.prev, if (back) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.next, if (photo != null) View.VISIBLE else View.GONE)
            manager.updateAppWidget(id, views)
        }
    }

    // the widget's longer side in pixels, so the photo is sharp but not bigger than needed
    private fun sizeOf(context: Context, manager: AppWidgetManager, id: Int): Int {
        val o = manager.getAppWidgetOptions(id)
        val dp = maxOf(o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH), o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)).takeIf { it > 0 } ?: 250
        return (dp * context.resources.displayMetrics.density).toInt().coerceIn(200, 1440)
    }

    // the photo at about the size given on its shorter side (the widget crops it to fill)
    private fun decode(f: File, size: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, bounds)
        var sample = 1
        while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= size) sample *= 2
        val b = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val scale = size.toFloat() / minOf(b.width, b.height)
        if (scale >= 1f) b else Bitmap.createScaledBitmap(b, (b.width * scale).toInt().coerceAtLeast(1), (b.height * scale).toInt().coerceAtLeast(1), true)
    }.getOrNull()
}

// Keeps the app running while there are widgets, to hear the screen turn off (which only a running app can), and change their photo then.
// Its notification is as quiet as can be; tapping it opens its settings, where it can be turned off (the service keeps running without).
class MemoryWidgetService : Service() {
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = Memories.onScreenOff(context)
    }

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Memories widget", NotificationManager.IMPORTANCE_MIN).apply {
            description = "Keeps the app ready to change the widget's photo when the screen turns off. Turn it off to hide it; the widget keeps working."
        })
        val settings = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName).putExtra(Settings.EXTRA_CHANNEL_ID, CHANNEL)
        val n: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle("Memories widget")
            .setContentText("A new photo each time the screen turns on. Tap to hide this.")
            .setContentIntent(PendingIntent.getActivity(this, 0, settings, PendingIntent.FLAG_IMMUTABLE))
            .setOngoing(true)
            .setSilent(true)
            .build()
        startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Memories.widgets(this).isEmpty()) stopSelf()
        return START_STICKY
    }

    override fun onDestroy() {
        unregisterReceiver(screenOff)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL = "widget"
        private const val NOTIFICATION_ID = 2

        // only while the app may start it: from its screens, the widget's setup, after a restart or an update
        fun start(context: Context) {
            if (Memories.widgets(context).isNotEmpty()) runCatching { context.startForegroundService(Intent(context, MemoryWidgetService::class.java)) }
        }

        fun stop(context: Context) { context.stopService(Intent(context, MemoryWidgetService::class.java)) }
    }
}

// starts MemoryWidgetService again after the phone restarted or the app was updated
class MemoryWidgetBoot : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            MemoryWidgetService.start(context)
            MemoryWidgetWorker.schedule(context)
        }
    }
}

// Loads the widget's photos when it is placed or updated, and once an hour, in case the service isn't running: a new photo then only while
// the screen is off, so it never changes before one's eyes
class MemoryWidgetWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val off = !applicationContext.getSystemService(PowerManager::class.java).isInteractive
        Memories.next(applicationContext, newPhoto = inputData.getBoolean(KEY_NEW, false) || off)
        return Result.success()
    }

    companion object {
        const val HOURLY = "memories-hourly"
        private const val NOW = "memories-now"
        private const val KEY_NEW = "new"

        fun runNow(context: Context, newPhoto: Boolean) = WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<MemoryWidgetWorker>().setInputData(workDataOf(KEY_NEW to newPhoto)).build())

        fun schedule(context: Context) = WorkManager.getInstance(context).enqueueUniquePeriodicWork(HOURLY, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<MemoryWidgetWorker>(1, TimeUnit.HOURS).setConstraints(Constraints(requiredNetworkType = NetworkType.CONNECTED)).build())
    }
}

// Placing the widget, or changing it (hold it, then its settings): what it shows (memories or the photos added last, see Feed), and whose,
// from the API keys that may (see Immich.MEMORIES, RECENT)
class MemoryWidgetSetup : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        AppTheme.applyTo(this)
        theme.applyStyle(R.style.Translucent, true)
        super.onCreate(savedInstanceState)
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) return finish()
        setResult(RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
        val prefs = Prefs(this)
        lifecycleScope.launch {
            val keys = prefs.immichKeys.filter { it.userId != null }.distinctBy { it.userId }
            if (prefs.immichUrl.isNullOrBlank() || keys.isEmpty()) {
                if (ask(this@MemoryWidgetSetup, "Memories widget", "Add Immich's address and your API key in the app first (Settings › Immich), then place the widget again.", "Open Immich settings", "Cancel") == android.content.DialogInterface.BUTTON_POSITIVE)
                    startActivity(Intent(this@MemoryWidgetSetup, ImmichActivity::class.java))
                return@launch finish()
            }
            // what it shows: the memories, or one of the photos added last
            val counts = listOf(20, 50, 100, 200, 500)
            val what = chooseOne(this@MemoryWidgetSetup, "What should it show?", listOf("Memories of this day in past years") + counts.map { "A random one of the last $it photos added" },
                message = "It changes to another photo each time the screen turns off.") ?: return@launch finish()
            val recent = if (what == 0) 0 else counts[what - 1]
            val needed = if (recent > 0) Immich.RECENT else Immich.MEMORIES
            val found = busy(this@MemoryWidgetSetup, "Checking the API keys…") { keys.map { k -> k to runCatching { Immich.from(prefs, k)?.whoMay(needed) } } }
            // Immich can't be reached now: the keys as they were when last tested
            val people = if (found.all { it.second.isFailure }) keys.filter { if (recent > 0) it.lacks(needed).isEmpty() else it.memories }.map { it.userId!! to it.name }
                else found.mapNotNull { (_, r) -> r.getOrNull()?.let { (name, user) -> user to name } }
            if (people.isEmpty()) {
                ask(this@MemoryWidgetSetup, "Memories widget", "No API key may read ${if (recent > 0) "the photos added last" else "memories and photos"} (${needed.joinToString(", ")}). Add those permissions to your key in Immich, then tap Save and test in the app's Immich settings.", "OK")
                return@launch finish()
            }
            val pick = chooseOne(this@MemoryWidgetSetup, "Whose photos?", people.map { it.second }, message = "The widget shows the photos of the person the API key belongs to.") ?: return@launch finish()
            Memories.choose(this@MemoryWidgetSetup, id, Feed(people[pick].first, recent))
            setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
            Memories.render(this@MemoryWidgetSetup, intArrayOf(id))
            MemoryWidgetService.start(this@MemoryWidgetSetup)
            MemoryWidgetWorker.schedule(this@MemoryWidgetSetup)
            MemoryWidgetWorker.runNow(this@MemoryWidgetSetup, newPhoto = true)
            finish()
        }
    }
}
