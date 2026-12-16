package io.github.floydheld.makememories

import android.content.Context
import android.os.Environment
import android.os.storage.StorageManager
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

// Photos and videos the app deletes (see ApplyMarks) go to a trash folder on their own storage, so nothing is copied: on the phone at the
// top of its storage (internal or SD card), on a share at the top of the share. In it a folder for each time marks were applied, named for
// when (see run), with the files below it as they were placed below the top before ("DCIM/Camera/IMG_1.jpg"), which tells where they go
// back to (see restore). It is hidden (a dot in front), from the app and from galleries. After DAYS days they are deleted for good, the next
// time marks are applied, whatever they do, or the trash is shown (see clean).
object Trash {
    const val DAYS = 30L
    private const val NAME = ".makememories-trash"
    private val RUN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm.ss")

    // the name of the folder for one time marks are applied: now
    fun run(): String = LocalDateTime.now().format(RUN)

    // the top of the storage a file is on: the phone's storage volume, or the share
    fun root(p: String): String =
        if (Storage.isSmb(p)) "smb://" + p.removePrefix("smb://").split('/').take(2).joinToString("/")
        else Smb.context.getSystemService(StorageManager::class.java).getStorageVolume(File(p))?.directory?.path ?: Environment.getExternalStorageDirectory().path

    private fun dir(root: String) = "$root/$NAME"

    fun isIn(p: String) = "/$NAME/" in p

    // The files into their storage's trash, in the folder run; returns those that couldn't go there
    fun put(context: Context, paths: List<String>, run: String): List<String> {
        val failed = paths.filter { p ->
            runCatching {
                if (!Storage.exists(p)) return@runCatching
                val root = root(p)
                Progress.say("Putting ${p.substringAfterLast('/')} into the trash")
                if (!Storage.isSmb(p)) File(dir(root)).let { it.mkdirs(); File(it, ".nomedia").createNewFile() }
                Storage.move(p, "${dir(root)}/$run/${p.removePrefix("$root/")}")
            }.isFailure
        }
        Storage.tellMediaStore(context, paths)
        return failed
    }

    // A photo or video in the trash: where it is, where it was, when it was deleted, and the files deleted with it (see Storage.related)
    class Item(val path: String, val original: String, val deleted: LocalDateTime, val related: List<String>)

    // the storages that may have a trash: the phone's and the shares in settings
    fun roots(context: Context): List<String> =
        context.getSystemService(StorageManager::class.java).storageVolumes.mapNotNull { it.directory?.path } + Prefs(context).servers.map { it.root }

    // What is in the trash of these storages, the latest first, with those that couldn't be read (a share that can't be reached) and why.
    // Files that are there longer than DAYS go first (see clean).
    fun list(roots: List<String>): Pair<List<Item>, List<Pair<String, Throwable>>> {
        val items = ArrayList<Item>()
        val failed = ArrayList<Pair<String, Throwable>>()
        for (root in roots) runCatching {
            clean(root)
            if (!Storage.exists(dir(root))) return@runCatching
            for (run in Storage.subfolders(dir(root))) {
                val deleted = runCatching { LocalDateTime.parse(run.substringAfterLast('/'), RUN) }.getOrNull() ?: continue
                val files = Storage.files(run).filterNot { it.substringAfterLast('/').startsWith('.') }
                // a photo or video with the files of its name next to it; any other file on its own
                val media = files.filter { it.substringAfterLast('.', "").lowercase().let { e -> e in PHOTO_EXT || e in VIDEO_EXT } }.toSet()
                val taken = HashSet<String>()
                for (m in media) {
                    val base = m.substringBeforeLast('.') + "."
                    val related = files.filter { it != m && it !in media && it.startsWith(base, ignoreCase = true) }
                    taken += related
                    items += Item(m, "$root/" + m.removePrefix("$run/"), deleted, related)
                }
                for (f in files) if (f !in media && f !in taken) items += Item(f, "$root/" + f.removePrefix("$run/"), deleted, emptyList())
            }
        }.onFailure { failed += root to it }
        return items.sortedWith(compareByDescending<Item> { it.deleted }.thenComparator { a, b -> comparePaths(a.original, b.original) }) to failed
    }

    // Puts the file back where it was, with the files deleted with it; under another name ("IMG_1 (1).jpg") when its name is taken there by
    // now. Returns where it went.
    fun restore(context: Context, item: Item): String {
        val name = item.original.substringAfterLast('/')
        val folder = item.original.substringBeforeLast('/')
        val base = name.substringBeforeLast('.')
        val ext = name.removePrefix(base)
        val targets = { b: String -> listOf(item.path to "$folder/$b$ext") + item.related.map { it to "$folder/$b" + it.substringAfterLast('/').substring(base.length) } }
        val pairs = generateSequence(0) { it + 1 }.map { n -> targets(if (n == 0) base else "$base ($n)") }.first { p -> p.none { Storage.exists(it.second) } }
        Storage.mkdirs(folder)
        for ((from, to) in pairs) Storage.move(from, to, checked = true)
        Storage.tellMediaStore(context, pairs.map { it.second })
        dropEmpty(item.path)
        return pairs.first().second
    }

    // deleted for good, with the files deleted with it
    fun purge(context: Context, item: Item) {
        val failed = Storage.delete(context, listOf(item.path) + item.related)
        dropEmpty(item.path)
        if (failed.isNotEmpty()) error("couldn't delete ${failed.joinToString { it.substringAfterLast('/') }}")
    }

    // the folder of the time it was deleted, once nothing is left in it
    private fun dropEmpty(path: String) {
        val trash = path.substringBefore("/$NAME/") + "/$NAME"
        val run = trash + "/" + path.removePrefix("$trash/").substringBefore('/')
        runCatching { if (Storage.files(run).none { !it.substringAfterLast('/').startsWith('.') }) Storage.deleteFolder(run) }
    }

    // Deletes for good what is in the storage's trash longer than DAYS
    fun clean(root: String) {
        if (!Storage.exists(dir(root))) return
        val before = LocalDateTime.now().minusDays(DAYS)
        for (run in Storage.subfolders(dir(root)))
            if (runCatching { LocalDateTime.parse(run.substringAfterLast('/'), RUN) }.getOrNull()?.isBefore(before) == true) Storage.deleteFolder(run)
    }
}
