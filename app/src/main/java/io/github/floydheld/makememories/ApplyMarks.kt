package io.github.floydheld.makememories

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

// Carries out the marks the shovel window checked and asked about (see Shovel.apply), as a job of its own: it goes on when the app is left
// or the screen is off, with a notification telling how far it got. Each photo with its related files (see Storage.related) is deleted, into
// the trash (see Trash), or moved into its folder under the name chosen there. Each mark carried out is unmarked right away, so marks left
// after a stop are those still to do. What it moved and what it couldn't goes to RESULT, for the app to show when it is next in front (see
// MainActivity.applied).
class ApplyMarks(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    // One mark to carry out: name, the name in its folder (null for one to delete); twin: its folder has the very same file under that name
    // already (or gets it with another mark), and the delete was agreed to. drop: another file of its name is kept instead, so it is deleted
    // with its related files. replaces: the size of the other file there under that name, which goes (with its related files) for this one;
    // -1 for none.
    class Step(val mark: Mark, val name: String?, val twin: Boolean, val drop: Boolean = false, val replaces: Long = -1) {
        fun json(): JSONObject = JSONObject().put("path", mark.path).put("to", mark.to).put("name", name).put("twin", twin).put("drop", drop).put("replaces", replaces)
        companion object {
            fun of(o: JSONObject) = Step(Mark(o.getString("path"), o.optString("to").takeIf { !o.isNull("to") && it.isNotEmpty() }), o.optString("name").takeIf { !o.isNull("name") }, o.optBoolean("twin"),
                o.optBoolean("drop"), o.optLong("replaces", -1))
        }
    }

    override suspend fun doWork(): Result {
        val context = applicationContext
        val prefs = Prefs(context)
        val plan = runCatching { JSONArray(File(context.filesDir, PLAN).readText()).let { a -> List(a.length()) { Step.of(a.getJSONObject(it)) } } }.getOrElse { return Result.failure() }
        val moved = ArrayList<Pair<String, String?>>()
        // the folder in the trash for the files deleted this time (see Trash)
        val run = Trash.run()
        val problems = ArrayList<String>()
        var done = 0
        try {
            for ((i, step) in plan.withIndex()) {
                if (isStopped) break
                val m = step.mark
                val name = m.path.substringAfterLast('/')
                report("${i + 1} / ${plan.size}", "$name ${if (m.to == null || step.drop) "to the trash" else "to ${m.to.substringAfterLast('/')}"}", i, plan.size)
                // a mark undone meanwhile stays where it is
                if (m !in prefs.marks) continue
                var finished = false
                withContext(Dispatchers.IO) {
                    runCatching {
                        if (!Storage.exists(m.path)) {
                            finished = true
                            error("it was moved or deleted outside the app")
                        }
                        val related = Storage.related(m.path)
                        val to = m.to
                        val delete = { paths: List<String> ->
                            val failed = Trash.put(context, paths, run)
                            for (p in paths) if (p !in failed) moved += p to null
                            if (m.path !in failed) finished = true
                            if (failed.isNotEmpty()) error("couldn't delete ${failed.joinToString { it.substringAfterLast('/') }}")
                        }
                        if (to == null || step.drop) delete(listOf(m.path) + related)
                        else if (step.twin && Storage.exists("$to/$name")) {
                            // the question was open meanwhile
                            if (Storage.size("$to/$name") != Storage.size(m.path)) error("the one in ${to.substringAfterLast('/')} changed meanwhile")
                            // related files the folder hasn't yet go there; those it has must be the same too
                            val dest = { p: String -> "$to/${p.substringAfterLast('/')}" }
                            val (has, lacks) = related.partition { Storage.exists(dest(it)) }
                            has.firstOrNull { !Storage.same(it, dest(it)) }?.let { error("${it.substringAfterLast('/')} is there too, but not the same") }
                            for (p in lacks) {
                                Storage.move(p, dest(p), checked = true)
                                moved += p to dest(p)
                            }
                            delete(listOf(m.path) + has)
                        } else {
                            val newName = step.name ?: name
                            // related files follow the photo's new name: IMG_1.CR2 -> IMG_1 (1).CR2
                            val oldBase = name.substringBeforeLast('.')
                            val newBase = newName.substringBeforeLast('.')
                            val pairs = listOf(m.path to "$to/$newName") + related.map { it to "$to/$newBase" + it.substringAfterLast('/').substring(oldBase.length) }
                            // the one there goes first, with its related files; only the one seen when it was asked
                            if (step.replaces >= 0 && Storage.exists("$to/$newName")) {
                                if (Storage.size("$to/$newName") != step.replaces) error("the one in ${to.substringAfterLast('/')} changed meanwhile")
                                val old = listOf("$to/$newName") + Storage.related("$to/$newName")
                                val failed = Trash.put(context, old, run)
                                for (p in old) if (p !in failed) moved += p to null
                                if (failed.isNotEmpty()) error("couldn't delete ${failed.joinToString { it.substringAfterLast('/') }} in ${to.substringAfterLast('/')}")
                            }
                            // the name was free when it was chosen; something may have come meanwhile
                            pairs.firstOrNull { Storage.exists(it.second) }?.let { error("${it.second.substringAfterLast('/')} is already there") }
                            Storage.mkdirs(to)
                            for ((from, dest) in pairs) {
                                Storage.move(from, dest, checked = true)
                                moved += from to dest
                                if (from == m.path) finished = true
                            }
                            Seen.added(to)
                        }
                    }.onFailure { problems += "$name: ${it.message}" }
                    // here, before the job may hear it was stopped meanwhile (which it does on its way back from here): a photo moved must
                    // not stay marked
                    if (finished) {
                        prefs.updateMarks { all -> all - m }
                        done++
                    }
                }
            }
            // what is in any trash longer than Trash.DAYS goes for good now, whatever was applied: the phone's and the shares' (one that can't be
            // reached is left for next time)
            withContext(Dispatchers.IO) { Trash.roots(context).forEach { runCatching { Trash.clean(it) } } }
        } finally {
            now = null
            Storage.tellMediaStore(context, moved.flatMap { listOfNotNull(it.first, it.second) })
            File(context.filesDir, PLAN).delete()
            val result = JSONObject().put("done", done).put("stopped", isStopped).put("problems", JSONArray(problems))
                .put("moved", JSONArray(moved.map { JSONArray().put(it.first).put(it.second ?: JSONObject.NULL) }))
            File(context.filesDir, RESULT).writeText(result.toString())
        }
        return Result.success()
    }

    private suspend fun report(count: String, what: String, done: Int, total: Int) {
        now = Now(count, what, done, total)
        setProgress(workDataOf(KEY_COUNT to count, KEY_WHAT to what, KEY_DONE to done, KEY_TOTAL to total))
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Applying marks", NotificationManager.IMPORTANCE_LOW))
        val n: Notification = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle("Applying marks $count")
            .setContentText(what)
            .setProgress(total, done, false)
            .setOngoing(true)
            .setSilent(true)
            // tapped, the app comes to the front with the shovel window (see MainActivity.onCreate)
            .setContentIntent(applicationContext.packageManager.getLaunchIntentForPackage(applicationContext.packageName)?.let {
                PendingIntent.getActivity(applicationContext, 0, it, PendingIntent.FLAG_IMMUTABLE)
            })
            .build()
        setForeground(ForegroundInfo(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC))
    }

    // What a finished run did: the files that left their place and where each went (null when deleted), how many marks were carried out,
    // whether it was stopped before the end, and what couldn't be done
    class Outcome(val moved: List<Pair<String, String?>>, val done: Int, val stopped: Boolean, val problems: List<String>)

    // How far the job got, as it tells the notification: the step it is at ("3 / 12"), what it does there, how many steps are done, of how
    // many
    class Now(val count: String, val what: String, val done: Int, val total: Int)

    companion object {
        // How far the running job got (see Now), right away for the shovel window in the same app: what the job tells WorkManager reaches
        // it late, many steps behind when they go fast. Null while none runs.
        @Volatile var now: Now? = null
        const val WORK_NAME = "apply-marks"
        const val KEY_COUNT = "count"
        const val KEY_WHAT = "what"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        private const val PLAN = "marks-plan.json"
        private const val RESULT = "marks-result.json"
        private const val CHANNEL = "marks"
        private const val NOTIFICATION_ID = 3

        fun start(context: Context, plan: List<Step>) {
            File(context.filesDir, PLAN).writeText(JSONArray(plan.map { it.json() }).toString())
            WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<ApplyMarks>().build())
        }

        fun stop(context: Context) = WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)

        fun running(w: WorkInfo?) = w?.state == WorkInfo.State.RUNNING || w?.state == WorkInfo.State.ENQUEUED || w?.state == WorkInfo.State.BLOCKED

        // the run that finished, once: its result is gone after this
        fun takeOutcome(context: Context): Outcome? {
            val f = File(context.filesDir, RESULT)
            val o = runCatching { JSONObject(f.readText()) }.getOrNull() ?: return null
            f.delete()
            val moved = o.getJSONArray("moved").let { a -> List(a.length()) { a.getJSONArray(it).let { p -> p.getString(0) to p.optString(1).takeIf { _ -> !p.isNull(1) } } } }
            return Outcome(moved, o.optInt("done"), o.optBoolean("stopped"), o.getJSONArray("problems").let { a -> List(a.length()) { a.getString(it) } })
        }
    }
}
