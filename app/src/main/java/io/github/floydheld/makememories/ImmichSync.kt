package io.github.floydheld.makememories

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.io.File
import java.time.LocalDateTime

// The sync with Immich, started from the top of the settings, never by itself. One step after the other, those switched on in the Immich
// settings that a key may do (see Step): the libraries rescanned, and waited for, so the next steps see what it found; every photo's
// description set from its folder and camera; an album kept for each event folder (see Albums); the photos added last listed again for the
// widget (see Memories.fetchRecent). A step that fails doesn't keep the others from running. Runs as a foreground job so it keeps going with
// the screen off; what it does goes to the notification and to the settings, how each step went to Prefs.syncLast (see last).
class ImmichSync(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val prefs = Prefs(applicationContext)
    private var step = ""
    // which step it is, as "2 of 3"
    private var stepOf = ""

    override suspend fun doWork(): Result {
        val outcomes = LinkedHashMap<String, String>()
        report("Starting…")
        // stopped, the job is cancelled at its next suspension: what was done so far is kept all the same
        try {
            val steps = steps(prefs)
            for ((i, s) in steps.withIndex()) {
                if (isStopped) break
                step = s.label
                stepOf = "${i + 1} of ${steps.size}"
                report("")
                outcomes[s.label] = runCatching {
                    when (s) {
                        Step.RESCAN -> rescan()
                        Step.DESCRIBE -> describe()
                        Step.ALBUMS -> albums()
                        Step.RECENT -> Memories.fetchRecent(applicationContext, people(prefs, Step.RECENT).mapNotNull { it.userId }.toSet())
                    }
                }.getOrElse { if (it is CancellationException) throw it else "failed: ${it.message ?: it.javaClass.simpleName}" }
            }
        } finally {
            if (isStopped) outcomes[step] = "stopped"
            prefs.syncLast = JSONObject().put("at", LocalDateTime.now().withNano(0).toString().replace('T', ' ')).put("steps", JSONObject(outcomes as Map<*, *>)).toString()
        }
        return Result.success()
    }

    // what the step does now, with how far it got when it can tell
    private suspend fun report(text: String, done: Int = 0, total: Int = 0) {
        setProgress(workDataOf(KEY_STEP to if (stepOf.isEmpty()) step else "$step ($stepOf)", KEY_STATUS to text, KEY_DONE to done, KEY_TOTAL to total))
        setForeground(foregroundInfo(listOf(step, text).filter { it.isNotEmpty() }.joinToString(": "), done, total))
    }

    // The external libraries of the people chosen rescanned, then waited for until Immich has read what it found (its library, metadata and thumbnail queues are
    // empty), as far as a key may read its queues; at most two hours
    private suspend fun rescan(): String {
        val keys = prefs.immichKeys
        val api = keys.firstOrNull { it.rescan }?.let { Immich.from(prefs, it) } ?: error("the API key needs to be entered again")
        report("reading the libraries")
        val owners = people(prefs, Step.RESCAN).mapNotNull { it.userId }.toSet()
        val libraries = api.libraries().filter { it.third.isEmpty() || it.third in owners }
        if (libraries.isEmpty()) return "no external libraries of ${names(prefs, Step.RESCAN)}"
        val failed = libraries.filter { (id, name, _) -> report("starting $name"); runCatching { api.scan(id) }.isFailure }
        if (failed.size == libraries.size) error("no rescan could be started")
        val started = "${libraries.size - failed.size} ${if (libraries.size - failed.size == 1) "library" else "libraries"} rescanned" +
            if (failed.isNotEmpty()) ", ${failed.joinToString { it.second }} couldn't be" else ""
        // the queues may be read with another key than the one that may rescan
        val reader = keys.sortedByDescending { it.rescan }.firstNotNullOfOrNull { k -> Immich.from(prefs, k)?.takeIf { runCatching { it.queues() }.isSuccess } }
            ?: return "$started; not waited for, as no key may read Immich's queues (an admin's key with queue.read, or job.read before Immich 2.4)"
        var seen = false
        val until = System.currentTimeMillis() + 2 * 3600_000L
        var polls = 0
        while (!isStopped && System.currentTimeMillis() < until) {
            val queues = runCatching { reader.queues() }.getOrElse { return "$started; its progress couldn't be read any more: ${it.message}" }
            val doing = QUEUES.mapNotNull { (name, label) -> queues[name]?.takeIf { it.first + it.second > 0 }?.let { (running, waiting) -> "$label $running running, $waiting waiting" } }
            if (doing.isNotEmpty()) {
                seen = true
                report(doing.joinToString(" · "))
            } else if (seen || polls >= 5) return if (seen) "$started, all read" else "$started, nothing new found"
            else report("waiting for Immich to start")
            polls++
            delay(3000)
        }
        return if (isStopped) "stopped" else "$started; still reading after two hours, not waited for any longer"
    }

    // Sets every asset's description to "<folder path> (<camera>)", like ImmichTagger.cs, for each person with a key that may; existing
    // descriptions are overwritten. What it changes or can't goes to RESULTS, one JSON object per line, for the results screen.
    private suspend fun describe(): String {
        // one key per person, or their assets get done twice
        val keys = people(prefs, Step.DESCRIBE)
        val apis = keys.map { Immich.from(prefs, it) ?: error("the API key of ${it.name} needs to be entered again") }
        val aliases = prefs.cameraAliases
        val unknown = LinkedHashMap(prefs.unknownCameras)
        var seen = 0
        var updated = 0
        var unchanged = 0
        var failed = 0
        val errors = mutableListOf<String>()
        val total = apis.map { runCatching { it.total() }.getOrNull() }.takeIf { null !in it }?.sumOf { it!! } ?: 0
        suspend fun progress() = report("$seen${if (total > 0) " of $total" else ""} checked, $updated updated", seen, total)
        progress()
        File(applicationContext.filesDir, RESULTS).bufferedWriter().use { results -> for ((key, api) in keys.zip(apis)) try {
            var page = 1
            while (!isStopped) {
                val (items, more) = api.page(page, 1000)
                for (i in 0 until items.length()) {
                    if (isStopped) break
                    val asset = items.getJSONObject(i)
                    // a partner's: done with their key, if there is one
                    if (asset.optString("ownerId") != key.userId) continue
                    seen++
                    val exif = asset.optJSONObject("exifInfo") ?: continue
                    val folders = asset.optString("originalPath").split('/').filter { it.isNotEmpty() }
                    if (folders.size < 2) continue
                    val model = exif.optString("model").takeIf { !exif.isNull("model") }.orEmpty()
                    val make = exif.optString("make").takeIf { !exif.isNull("make") }.orEmpty()
                    if (model.isNotBlank() && model !in aliases) unknown[model] = make
                    val description = folders.dropLast(1).joinToString("/") + if (model.isNotBlank()) " (${aliases[model] ?: model})" else ""
                    val current = exif.optString("description").takeIf { !exif.isNull("description") }.orEmpty()
                    if (current == description) unchanged++
                    else {
                        val e = runCatching { api.setDescription(asset.getString("id"), description) }.exceptionOrNull()
                        if (e == null) updated++ else failed++
                        results.appendLine(JSONObject().put("person", key.name).put("id", asset.getString("id")).put("path", asset.optString("originalPath")).put("old", current).put("new", description).apply { if (e != null) put("error", e.message ?: e.javaClass.simpleName) }.toString())
                    }
                    if (seen % 50 == 0) {
                        results.flush()
                        progress()
                    }
                }
                if (!more) break
                page++
            }
        } catch (e: Exception) {
            errors += "${key.name}: ${e.message ?: e.javaClass.simpleName}"
        } }
        prefs.unknownCameras = unknown
        val counts = "$seen checked, $updated updated, $unchanged already right" + if (failed > 0) ", $failed failed" else ""
        if (errors.isNotEmpty()) error("$counts; ${errors.joinToString("; ")}")
        return counts
    }

    // the albums of each person with a key that may
    private suspend fun albums(): String {
        val keys = people(prefs, Step.ALBUMS)
        val counts = IntArray(4)
        val errors = mutableListOf<String>()
        for (key in keys) {
            val api = Immich.from(prefs, key)
            if (api == null) {
                errors += "${key.name}: the API key needs to be entered again"
                continue
            }
            runCatching { Albums.sync(api, key.userId!!, counts, ::isStopped) { report(if (keys.size > 1) "${key.name}: $it" else it) } }
                .onFailure { errors += "${key.name}: ${it.message ?: it.javaClass.simpleName}" }
        }
        val (created, renamed, changed, deleted) = counts.toList()
        val summary = "$created new, $renamed renamed, $changed updated, $deleted deleted"
        if (errors.isNotEmpty()) error("$summary; ${errors.joinToString("; ")}")
        return summary
    }

    private fun foregroundInfo(text: String, done: Int, total: Int): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Immich", NotificationManager.IMPORTANCE_LOW))
        val n: Notification = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle("Syncing with Immich")
            .setContentText(text)
            .setProgress(total, done, total <= 0)
            .setOngoing(true)
            .setSilent(true)
            .build()
        return ForegroundInfo(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    // The steps, in the order they run: what they are called in the settings, switched on or off there, whether a key may do it and what
    // it needs to, and what the step does. offered: the people it can be done for, by their key: for a rescan the owners of the libraries
    // (any key's), as the admin's key does it; else those whose own key may.
    enum class Step(val label: String, val title: String, val on: (Prefs) -> Boolean, val set: (Prefs, Boolean) -> Unit, val may: (Prefs) -> Boolean,
                    val needs: String, val about: String, val offered: (ImmichKey) -> Boolean) {
        RESCAN("Rescan", "Rescan the libraries", { it.syncRescan }, { p, v -> p.syncRescan = v }, { p -> p.immichKeys.any { it.rescan } },
            "an admin's key with library.read and library.update",
            "Immich looks for new, changed and deleted files in the external libraries of those chosen. The sync waits until Immich has read them, so the next steps see them; for that a key needs queue.read (job.read before Immich 2.4).",
            { true }),
        DESCRIBE("Descriptions", "Set the descriptions", { it.syncDescribe }, { p, v -> p.syncDescribe = v }, { p -> p.immichKeys.any { it.describe } },
            "a key with asset.read, asset.update and user.read",
            "Every photo of those chosen gets its folder path and camera as description, e.g. \"Family/2024/2024.05.01 Rome (Pixel 6a)\", overwriting existing ones. The cameras' names can be changed below.",
            { it.describe }),
        ALBUMS("Albums", "Keep an album for each event folder", { it.syncAlbums }, { p, v -> p.syncAlbums = v }, { p -> p.immichKeys.any { it.albums } },
            "a key with ${Immich.ALBUMS.joinToString(", ")}",
            "Each folder in a year folder, e.g. \"2024/2024.05.01 Rome\", gets an album named like it, with the photos of its subfolders too, in the Immich of each of those chosen. Their description marks them: photos follow the folder, a renamed folder renames its album, an album whose folder is gone is deleted. Other albums are never touched.",
            { it.albums }),
        RECENT("Photos added last", "Fetch the photos added last for the widget", { it.syncRecent }, { p, v -> p.syncRecent = v },
            { p -> p.immichKeys.any { it.userId != null && it.lacks(Immich.RECENT).isEmpty() } },
            "a key with ${Immich.RECENT.joinToString(", ")}",
            "Widgets showing the photos added last of those chosen get the newest right away, instead of the next morning.",
            { it.lacks(Immich.RECENT).isEmpty() }),
    }

    companion object {
        const val WORK_NAME = "immich-sync"
        const val KEY_STEP = "step"
        const val KEY_STATUS = "status"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val RESULTS = "immich-results.jsonl"
        private const val CHANNEL = "immich"
        private const val NOTIFICATION_ID = 1
        // the queues a rescan keeps busy, with how they are shown
        private val QUEUES = listOf("library" to "library", "metadataExtraction" to "metadata", "thumbnailGeneration" to "thumbnails")

        // the steps that would run now: switched on, a key may, and done for someone
        fun steps(prefs: Prefs) = Step.entries.filter { it.on(prefs) && it.may(prefs) && people(prefs, it).isNotEmpty() }

        // the people a step can be done for (see Step.offered), one key each
        fun offered(prefs: Prefs, step: Step) = prefs.immichKeys.filter { it.userId != null && step.offered(it) }.distinctBy { it.userId }

        // those of them it is done for: all but those switched off (see Prefs.syncSkip)
        fun people(prefs: Prefs, step: Step) = prefs.syncSkip(step.name).let { skip -> offered(prefs, step).filter { it.userId !in skip } }

        fun names(prefs: Prefs, step: Step) = people(prefs, step).joinToString(", ") { it.name }

        // what the sync does, for whom: "rescan for Jane, descriptions for Jane and Tom"
        fun summary(prefs: Prefs) = steps(prefs).joinToString(", ") { "${it.label.lowercase()} for ${names(prefs, it)}" }

        fun start(context: Context) = WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<ImmichSync>().setConstraints(Constraints(requiredNetworkType = NetworkType.CONNECTED)).build())

        fun stop(context: Context) = WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)

        // how the last sync went: when it ended, and each step with its outcome; null before the first
        fun last(prefs: Prefs): Pair<String, List<Pair<String, String>>>? = prefs.syncLast?.let { runCatching { JSONObject(it) }.getOrNull() }?.let { o ->
            val steps = o.getJSONObject("steps")
            o.optString("at") to steps.keys().asSequence().map { it to steps.getString(it) }.toList()
        }

        // The jobs the app ran before there was the sync, and the nightly albums, which are gone: forgotten, should they still be planned
        fun forgetOldJobs(context: Context) = WorkManager.getInstance(context).run {
            cancelUniqueWork("immich-albums-nightly")
            cancelUniqueWork("immich-albums")
            cancelUniqueWork("immich-descriptions")
        }
    }
}
