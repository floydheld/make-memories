package io.github.floydheld.makememories

import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

// Every photo and video of each source as last read in full (see Storage.scan), kept on the phone: a share is never read again by itself,
// only when its refresh button on the start screen is pressed; a folder on the phone is read again each time the start screen opens. What the app moves, deletes or renames is kept up to date (see Storage.recount
// and Storage.renameFolder); what changes elsewhere shows after a refresh. One file per source: its path on the first line, then the files
// in scan order.
object Listings {
    private val dir by lazy { File(Smb.context.filesDir, "listings").apply { mkdirs() } }
    // source -> its files, loaded when first asked for; null when it was never read in full
    private val lists = HashMap<String, MutableList<String>?>()
    private val dirty = HashSet<String>()
    private val saver = Executors.newSingleThreadScheduledExecutor()
    private var pending: ScheduledFuture<*>? = null

    private fun file(source: String) = File(dir, MessageDigest.getInstance("SHA-1").digest(source.toByteArray()).joinToString("") { "%02x".format(it) } + ".txt")

    private fun load(source: String): MutableList<String>? = lists.getOrPut(source) {
        runCatching { file(source).readLines() }.getOrNull()?.takeIf { it.firstOrNull() == source }?.drop(1)?.toMutableList()
    }

    // the files as last read, or null when the source was never read in full
    @Synchronized fun get(source: String): List<String>? = load(source)?.toList()

    // read in full just now
    @Synchronized fun keep(source: String, paths: List<String>) {
        lists[source] = paths.toMutableList()
        changed(source)
    }

    // A photo or video the app moved or deleted (by -1) or that came (by 1): into its source's list, in its place in scan order
    @Synchronized fun follow(p: String, by: Int) {
        if (p.substringAfterLast('.', "").lowercase().let { it !in PHOTO_EXT && it !in VIDEO_EXT }) return
        for (source in Prefs(Smb.context).sources) if (p.startsWith("$source/")) {
            val list = load(source) ?: continue
            // natural order can take two names as the same ("a.jpg", "A.jpg"): then it is looked for by name
            val at = list.binarySearch(p, ::scanOrder)
            val there = if (at >= 0 && list[at] == p) at else list.indexOf(p)
            if (by < 0 && there >= 0) list.removeAt(there)
            else if (by > 0 && there < 0) list.add(if (at >= 0) at else -at - 1, p)
            else continue
            changed(source)
        }
    }

    // A folder renamed: the files in it follow, into whichever source they are in now (sources follow too, see Storage.renameFolder)
    @Synchronized fun renamed(from: String, to: String) {
        val move = { p: String -> if (p == from || p.startsWith("$from/")) to + p.removePrefix(from) else p }
        val sources = Prefs(Smb.context).sources
        val all = sources.flatMap { s -> listOf(s, move(s)) }.distinct().mapNotNull { s -> load(s)?.let { s to it } }
        if (all.none { (s, list) -> move(s) != s || list.any { move(it) != it } }) return
        val files = all.flatMap { it.second }.map(move).distinct()
        for ((s, _) in all) lists.remove(s)?.let { dirty += s }
        for (s in all.map { move(it.first) }.distinct()) {
            lists[s] = files.filter { it.startsWith("$s/") }.sortedWith(::scanOrder).toMutableList()
            changed(s)
        }
        // the old names' files are gone
        for ((s, _) in all) if (move(s) != s) file(s).delete()
    }

    // saved a moment later, so many moves in a row write the file once
    private fun changed(source: String) {
        dirty += source
        pending?.cancel(false)
        pending = saver.schedule(::save, 1, TimeUnit.SECONDS)
    }

    @Synchronized private fun save() {
        for (s in dirty) {
            val list = lists[s] ?: continue
            val tmp = File(file(s).path + ".new")
            tmp.bufferedWriter().use { w ->
                w.write(s)
                for (p in list) w.write("\n" + p)
            }
            tmp.renameTo(file(s))
        }
        dirty.clear()
    }

    // as Storage.scan lists them: in each folder its subfolders first, then its own files, each in natural order
    private fun scanOrder(a: String, b: String): Int {
        val pa = a.split('/')
        val pb = b.split('/')
        val k = (0 until minOf(pa.size, pb.size)).firstOrNull { pa[it] != pb[it] } ?: return pa.size - pb.size
        val aFile = k == pa.lastIndex
        val bFile = k == pb.lastIndex
        if (aFile != bFile) return if (aFile) 1 else -1
        return naturalCompare(pa[k], pb[k])
    }
}
