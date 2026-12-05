package io.github.floydheld.makememories

import kotlinx.coroutines.runBlocking
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.drawable.Drawable
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.attribute.BasicFileAttributes
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.max

val PHOTO_EXT = setOf("jpg", "jpeg", "heic", "heif", "png", "webp", "gif")
val VIDEO_EXT = setOf("mp4", "mov")

// One photo or video, on the phone (/storage/…) or on a share (smb://host/share/…)
class Media(path: String) {
    // changes when its folder is renamed (see MainActivity.onResume)
    @Volatile var path = path
    val name get() = path.substringAfterLast('/')
    val folder get() = path.substringBeforeLast('/').substringAfterLast('/')
    val ext get() = name.substringAfterLast('.', "").lowercase()
    val isVideo get() = ext in VIDEO_EXT
    @Volatile var meta: Meta? = null
}

class Meta(
    val date: LocalDateTime?,
    val lat: Double?,
    val lon: Double?,
    // size as displayed, after EXIF / video rotation
    val width: Int,
    val height: Int,
    val durationMs: Long,
    // dates in the metadata that couldn't be read, as they are written, for the info popup
    val unread: List<Pair<String, String>>,
    // everything else we know, for the info popup
    val details: List<Pair<String, String>>,
    // every readable date with where it comes from: metadata, file name, file dates (for the info popup, see dateText, and to pick from
    // when changing the taken date)
    val found: List<Pair<String, LocalDateTime>> = emptyList(),
    // the time of the GPS fix; it is shown in local time at the photo's position, which needs the place looked up (see gpsTime)
    val gpsUtc: Instant? = null,
    // where date comes from, like "Taken (EXIF)" (see resolveDate)
    val dateSource: String? = null,
) {
    // the date Immich goes by is in the file: the EXIF taken date of a photo, the recording date of a video
    val hasTaken get() = found.any { it.first == "Taken (EXIF)" || it.first == "Recorded (video)" }
}

// Result of loading a file: metadata, the decoded photo (null for videos) and an accent color picked from it
class Loaded(val meta: Meta, val drawable: Drawable?, val accent: Int?)

// The photo the gallery hands to the move window: what it read of it already and its picture, so the move window and its info popup needn't
// read them again
object Handed {
    var path: String? = null
    var meta: Meta? = null
    var picture: Drawable? = null
}

// File access for phone and SMB paths alike. Everything may block on the network: call it off the main thread.
// What a slow step is doing right now, for the text under its spinner: Storage and Smb report each step with say(),
// and whoever shows a spinner listens while running the work on its thread (see busy)
object Progress {
    private val sink = ThreadLocal<((String) -> Unit)?>()

    fun say(text: String) {
        sink.get()?.invoke(text)
    }

    private val heads = ThreadLocal<((String) -> Unit)?>()

    // the heading over the spinner, for how far a run of many steps has come ("Applying 3 / 12")
    fun head(text: String) {
        heads.get()?.invoke(text)
    }

    fun <T> listen(to: (String) -> Unit, heading: ((String) -> Unit)? = null, block: () -> T): T {
        sink.set(to)
        heads.set(heading)
        try {
            return block()
        } finally {
            sink.remove()
            heads.remove()
        }
    }

    // Steps the user waits for (see busy) are running. On a share everything goes through one connection, so background loading
    // (thumbnails, counts, the photos next to the shown one) waits meanwhile instead of slowing them down.
    val foreground = java.util.concurrent.atomic.AtomicInteger()

    suspend fun waitForForeground() {
        while (foreground.get() > 0) kotlinx.coroutines.delay(100)
    }
}

object Storage {
    fun isSmb(p: String) = p.startsWith("smb://")

    // ".thumbnails", ".DS_Store", Synology's "@eaDir", "#recycle", Windows' "Thumbs.db" and "desktop.ini": system leftovers, not content
    private fun hidden(p: String) = p.substringAfterLast('/').let { it.startsWith('.') || it.startsWith('@') || it.startsWith('#') || it.equals("Thumbs.db", true) || it.equals("desktop.ini", true) }

    // direct children: path and whether it is a folder
    private fun children(dir: String): List<Pair<String, Boolean>> =
        if (isSmb(dir)) Smb.list(dir).map { it.path to it.isDir } else File(dir).listFiles()?.map { it.path to it.isDirectory } ?: emptyList()

    // direct children with their sizes, for telling what is left in a folder (see junk)
    private fun entries(dir: String): List<Smb.Entry> =
        if (isSmb(dir)) Smb.list(dir) else File(dir).listFiles()?.map { Smb.Entry(it.path, it.isDirectory, if (it.isDirectory) 0 else it.length()) } ?: emptyList()

    // What is of no use in a folder without its photos, and goes along when it is deleted: system leftovers (see hidden), files programs make
    // for themselves (thumbnail caches, Picasa's notes, logs, temporary and partly downloaded files) and empty files. Of the folders only
    // thumbnail caches with all in them; other hidden ones like "#recycle" or ".stversions" can hold real files and are looked into.
    private fun junk(e: Smb.Entry) = if (e.isDir) e.path.substringAfterLast('/').lowercase() in CACHE_DIRS else hidden(e.path) || e.size == 0L || JUNK.matches(e.path.substringAfterLast('/'))
    private val JUNK = Regex("""(?i)thumbnails\.db|thumbcache_.*\.db|ehthumbs(_vista)?\.db|picasa\.ini|zbthumbnail\.info|~\$.*|.*~|.*\.(log|tmp|temp|part|crdownload)""")
    private val CACHE_DIRS = setOf("@eadir", ".@__thumb", ".thumbnails", ".appledouble")

    // The kept counts (see Prefs.counts) and lists (see Listings) follow each photo or video the app moves or deletes: by is -1 for one gone,
    // 1 for one come
    // (those in the trash aren't counted, see Trash)
    fun recount(p: String, by: Int) = synchronized(this) {
        if (Trash.isIn(p) || p.substringAfterLast('.', "").lowercase().let { it !in PHOTO_EXT && it !in VIDEO_EXT }) return@synchronized
        Listings.follow(p, by)
        val prefs = Prefs(Smb.context)
        val all = prefs.counts
        val video = Media(p).isVideo
        val year = yearOf(p)
        if (all.keys.none { p.startsWith("$it/") }) return@synchronized
        prefs.counts = all.mapValues { (src, years) ->
            if (!p.startsWith("$src/")) years else {
                val c = years[year] ?: (0 to 0)
                years + (year to if (video) c.first to max(0, c.second + by) else max(0, c.first + by) to c.second)
            }
        }
    }

    // a source's count, read in full (see Prefs.counts); those of sources that are gone are dropped
    fun keepCount(source: String, all: List<Media>) = synchronized(this) {
        val prefs = Prefs(Smb.context)
        val sources = prefs.sources
        val years = all.groupBy { yearOf(it.path) }.mapValues { (_, m) -> m.count { it.isVideo }.let { v -> m.size - v to v } }
        prefs.counts = prefs.counts.filterKeys { it in sources } + (source to years)
    }

    // Every photo and video below root, in name order (in each folder its subfolders first, then its own files). Optional, as it goes:
    // found hears about new ones in that order, before each subfolder and at the end of each folder, so they can be shown while reading on;
    // keepGoing is asked before each folder, false stops the scan.
    fun scan(root: String, found: ((List<Media>) -> Unit)? = null, keepGoing: () -> Boolean = { true }): List<Media> {
        val out = ArrayList<Media>()
        var told = 0
        fun tell() {
            if (found != null && told < out.size) found(out.subList(told, out.size).toList())
            told = out.size
        }
        fun walk(dir: String) {
            if (!keepGoing()) return
            Progress.say("Reading ${displayPath(dir)}\n${"%,d".format(out.size)} found so far")
            // its subfolders first, then its own files, each in name order (see comparePaths)
            for ((p, isDir) in children(dir).filterNot { hidden(it.first) }.sortedWith(compareBy<Pair<String, Boolean>> { !it.second }.then { a, b -> naturalCompare(a.first.substringAfterLast('/'), b.first.substringAfterLast('/')) })) {
                if (isDir) {
                    tell()
                    walk(p)
                } else if (p.substringAfterLast('.', "").lowercase().let { it in PHOTO_EXT || it in VIDEO_EXT }) out += Media(p)
            }
            tell()
        }
        // a folder on the phone that can't be listed (gone, or not allowed yet) is an error, not an empty source the start screen would leave out
        if (!isSmb(root) && File(root).listFiles() == null) error("can't read ${displayPath(root)}")
        walk(root)
        return out
    }

    // what is right in the folder, not in its subfolders: its photos and videos in name order, and how many folders
    fun contents(dir: String): Pair<List<String>, Int> {
        Progress.say("Reading ${displayPath(dir)}")
        val inside = children(dir).filterNot { hidden(it.first) }
        val media = inside.filter { (p, isDir) -> !isDir && p.substringAfterLast('.', "").lowercase().let { it in PHOTO_EXT || it in VIDEO_EXT } }.map { it.first }.sortedWith { a, b -> naturalCompare(a.substringAfterLast('/'), b.substringAfterLast('/')) }
        return media to inside.count { it.second }
    }

    // the subfolders whose names start with one of the prefixes; on a share the server picks them out, rather than listing them all
    fun subfolders(dir: String): List<String> {
        Progress.say("Reading ${displayPath(dir)}")
        return children(dir).filter { it.second && !hidden(it.first) }.map { it.first }.sortedWith(::naturalCompare)
    }

    // every file below the folder, hidden ones too
    fun files(dir: String): List<String> = children(dir).flatMap { (p, isDir) -> if (isDir) files(p) else listOf(p) }

    // the useless files (see junk) directly in a folder without files, and its hidden folders (which then hold nothing of use either), folders ending in "/"
    fun leftovers(dir: String) = entries(dir).filter { junk(it) || it.isDir && hidden(it.path) }.map { if (it.isDir) it.path + "/" else it.path }.sortedWith(::naturalCompare)

    // stops at the first file found, looking into all subfolders; useless ones (see junk) don't count, a folder holding only those is empty
    fun hasFiles(dir: String): Boolean = entries(dir).any { !junk(it) && (!it.isDir || hasFiles(it.path)) }

    fun exists(p: String): Boolean {
        Progress.say("Checking ${displayPath(p)}")
        return if (isSmb(p)) Smb.exists(p) else File(p).exists()
    }

    fun size(p: String) = if (isSmb(p)) Smb.size(p) else File(p).length()

    fun mkdirs(dir: String) {
        Progress.say("Making sure ${displayPath(dir)} exists")
        if (isSmb(dir)) Smb.mkdirs(dir) else File(dir).mkdirs()
    }

    // only for folders without files (see hasFiles); the useless ones in it go too (see junk)
    fun deleteFolder(dir: String) {
        Progress.say("Deleting ${displayPath(dir)}")
        if (isSmb(dir)) Smb.deleteDir(dir) else File(dir).deleteRecursively()
        Seen.removed(dir)
    }

    // RAW/JPG pairs, .xmp/.aae sidecars, live photo videos: files next to it with the same name and another extension
    fun related(path: String): List<String> {
        if (!Prefs(Smb.context).relatedFiles) return emptyList()
        val name = path.substringAfterLast('/')
        val base = name.substringBeforeLast('.') + "."
        Progress.say("Looking for files next to $name with the same name")
        // on a share the server picks them out, rather than listing a folder that may hold thousands of files
        val near = if (isSmb(path)) Smb.list(path.substringBeforeLast('/'), "$base*").map { it.path to it.isDir } else children(path.substringBeforeLast('/'))
        return near.filter { (p, isDir) -> !isDir && p != path && p.substringAfterLast('/').startsWith(base, ignoreCase = true) }.map { it.first }.sorted()
    }

    // Within one storage a rename (on a share it happens on the server). Between phone and share or between shares:
    // copy, check the copy, then delete the original. A broken connection leaves the original untouched.
    // checked: the caller made sure the target is free and its folder there, saving those trips
    fun move(from: String, to: String, checked: Boolean = false) {
        val name = from.substringAfterLast('/')
        // a new name that differs only in case: phone storage and shares ignore case, so to "exists" already, as from itself
        val caseOnly = to.equals(from, ignoreCase = true)
        if (!checked) {
            if (!caseOnly && exists(to)) error("${to.substringAfterLast('/')} already exists in ${to.substringBeforeLast('/').substringAfterLast('/')}")
            mkdirs(to.substringBeforeLast('/'))
        }
        Progress.say("Moving $name to ${displayPath(to.substringBeforeLast('/'))}")
        when {
            // renamed on the phone; renameTo would replace a file that is there
            !isSmb(from) && !isSmb(to) && (caseOnly || !File(to).exists()) && File(from).renameTo(File(to)) -> {}
            isSmb(from) && isSmb(to) && Smb.sameShare(from, to) -> Smb.rename(from, to)
            else -> {
                // a failed copy is deleted, but only once it was made: never a file that was there already
                var created = false
                try {
                    Progress.say("Copying $name to ${displayPath(to.substringBeforeLast('/'))}")
                    open(from).use { input ->
                        if (isSmb(to)) Smb.write(to, input) { created = true }
                        else {
                            if (!File(to).createNewFile()) error("${to.substringAfterLast('/')} already exists in ${to.substringBeforeLast('/').substringAfterLast('/')}")
                            created = true
                            File(to).outputStream().use { input.copyTo(it) }
                        }
                    }
                    Progress.say("Checking the copy of $name")
                    if (size(to) != size(from)) error("the copy of $name is incomplete")
                } catch (e: Exception) {
                    if (created) runCatching { deleteFile(to) }
                    throw e
                }
                // the copy keeps the original's modified date, which may be the photo's date
                times(from).modified.let { if (isSmb(to)) Smb.setModified(to, it) else File(to).setLastModified(it) }
                Progress.say("Deleting the original of $name")
                deleteFile(from)
            }
        }
        recount(from, -1)
        recount(to, 1)
    }

    // Whether the two files hold the same, byte for byte. Their sizes tell most apart; only files of one size are read, both in full.
    fun same(a: String, b: String): Boolean {
        val size = size(a)
        if (size != size(b)) return false
        val what = "Comparing ${a.substringAfterLast('/')} with the one in ${displayPath(b.substringBeforeLast('/'))}"
        Progress.say(what)
        open(a).use { x ->
            open(b).use { y ->
                val p = ByteArray(1 shl 20)
                val q = ByteArray(1 shl 20)
                var done = 0L
                while (true) {
                    val n = x.readNBytes(p, 0, p.size)
                    if (y.readNBytes(q, 0, q.size) != n || !java.util.Arrays.equals(p, 0, n, q, 0, n)) return false
                    if (n < p.size) return true
                    done += n
                    // a video takes a while
                    if (size > 16 * p.size) Progress.say("$what\n${done * 100 / size} %")
                }
            }
        }
    }

    // What tells two files of one name apart at a glance (see Shovel): the picture, at most side pixels long (a video's frame), the date the
    // gallery shows for it, its size in pixels, a video's length and the file's size
    class Glance(val picture: Bitmap?, val date: LocalDateTime?, val width: Int, val height: Int, val durationMs: Long, val bytes: Long)

    fun glance(path: String, side: Int): Glance {
        val m = Media(path)
        Progress.say("Reading ${displayPath(path)}")
        if (m.isVideo) {
            val meta = runCatching { videoMeta(m) }.getOrNull()
            return Glance(thumbnail(path, side), meta?.date, meta?.width ?: 0, meta?.height ?: 0, meta?.durationMs ?: 0, size(path))
        }
        val bytes = readBytes(path)
        var width = 0
        var height = 0
        val picture = runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { dec, info, _ ->
                width = info.size.width
                height = info.size.height
                val scale = side.toFloat() / max(width, height)
                if (scale < 1) dec.setTargetSize((width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1))
            }
        }.getOrNull()
        return Glance(picture, runCatching { photoMeta(m, bytes, width, height) }.getOrNull()?.date, width, height, 0, bytes.size.toLong())
    }

    fun open(p: String): InputStream =
        if (isSmb(p)) Smb.openRead(p).let { f -> object : FilterInputStream(f.inputStream) { override fun close() = super.close().also { f.close() } } } else File(p).inputStream()

    private fun deleteFile(p: String) {
        if (isSmb(p)) Smb.delete(p) else if (!File(p).delete()) error("couldn't delete ${p.substringAfterLast('/')}")
    }

    // folders renamed by the app, in order, old and new path: for screens that hold paths of their own (see MainActivity.onResume)
    val renamed: MutableList<Pair<String, String>> = java.util.Collections.synchronizedList(ArrayList())

    // Returns the phone paths of all files inside, before and after, so MediaStore can be told. What the app keeps that lies in it follows:
    // the source and destination folders, shortcuts, recent folders, marks and counts.
    fun renameFolder(from: String, to: String): List<String> {
        Progress.say("Renaming ${displayPath(from)} to ${to.substringAfterLast('/')}")
        if (!to.equals(from, ignoreCase = true) && exists(to)) error("${to.substringAfterLast('/')} already exists")
        mkdirs(to.substringBeforeLast('/'))
        if (isSmb(from) || isSmb(to)) {
            if (!isSmb(from) || !isSmb(to) || !Smb.sameShare(from, to)) error("folders can only be renamed within one share")
            Smb.rename(from, to)
        } else if (!File(from).renameTo(File(to))) error("couldn't rename ${from.substringAfterLast('/')}")
        val move = { p: String -> if (p == from || p.startsWith("$from/")) to + p.removePrefix(from) else p }
        // before the sources follow, as it goes by their old names
        Listings.renamed(from, to)
        synchronized(this) {
            val p = Prefs(Smb.context)
            // the kept count of a source the folder left or came into is no longer right: it is read in full again
            p.counts = p.counts.filterKeys { from.startsWith("$it/") == to.startsWith("$it/") }.mapKeys { move(it.key) }
            p.sources = p.sources.map(move)
            p.destinations = p.destinations.map { it.first to move(it.second) }
            p.shortcuts = p.shortcuts.map { it.first to move(it.second) }
            p.history = p.history.map { move(it.first) to it.second }
            p.lastRoot = p.lastRoot?.let(move)
            p.updateMarks { all -> all.map { Mark(move(it.path), it.to?.let(move)) } }
            renamed += from to to
        }
        Seen.renamed(from, to)
        if (isSmb(to)) return emptyList()
        return File(to).walk().filter { it.isFile }.flatMap { sequenceOf(it.path, from + it.path.removePrefix(to)) }.toList()
    }

    fun tellMediaStore(context: Context, paths: List<String>) {
        val local = paths.filterNot(::isSmb)
        if (local.isNotEmpty()) MediaScannerConnection.scanFile(context, local.toTypedArray(), null, null)
    }

    // Deletes for good (see Trash for what the app deletes); returns the paths that could not be deleted
    fun delete(context: Context, paths: List<String>): List<String> {
        val failed = paths.filter { p ->
            runCatching {
                if (exists(p)) {
                    Progress.say("Deleting ${displayPath(p)}")
                    deleteFile(p)
                    recount(p, -1)
                }
            }.isFailure
        }
        tellMediaStore(context, paths)
        return failed
    }

    fun readBytes(p: String) = if (isSmb(p)) Smb.readBytes(p) else File(p).readBytes()

    private fun readStart(p: String, max: Int) = if (isSmb(p)) Smb.readStart(p, max) else File(p).inputStream().use { it.readNBytes(max) }

    class Times(val modified: Long, val created: Long?)

    fun times(p: String): Times =
        if (isSmb(p)) Smb.times(p).let { Times(it.first, it.second) }
        else runCatching { Files.readAttributes(Paths.get(p), BasicFileAttributes::class.java).let { Times(it.lastModifiedTime().toMillis(), it.creationTime().toMillis()) } }
            .getOrElse { Times(File(p).lastModified(), null) }

    // videos are read in small pieces, also from shares
    private fun retriever(p: String) = MediaMetadataRetriever().apply { if (isSmb(p)) setDataSource(SmbMediaSource(p)) else setDataSource(p) }

    fun load(m: Media, maxSide: Int, wantAccent: Boolean): Loaded {
        if (m.isVideo) return Loaded(m.meta ?: videoMeta(m), null, null)
        val bytes = readBytes(m.path)
        val drawable = ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { dec, info, _ ->
            val scale = maxSide.toFloat() / max(info.size.width, info.size.height)
            if (scale < 1) dec.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
        }
        val accent = if (wantAccent) accentOf(bytes) else null
        return Loaded(photoMeta(m, bytes, drawable.intrinsicWidth, drawable.intrinsicHeight), drawable, accent)
    }

    // Prefers the small preview inside the EXIF block, so only the start of the file is read
    // previewOnly: a photo without a preview gets none, rather than reading the whole file
    fun thumbnail(path: String, size: Int, previewOnly: Boolean = false): Bitmap? = runCatching {
        if (path.substringAfterLast('.').lowercase() in VIDEO_EXT) {
            val r = retriever(path)
            try {
                r.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, size, size)
            } finally {
                r.release()
            }
        } else preview(path)
            ?: if (previewOnly) null else ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(readBytes(path)))) { dec, info, _ ->
                val scale = size.toFloat() / minOf(info.size.width, info.size.height)
                if (scale < 1) dec.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
            }
    }.getOrNull()

    // The small preview a camera stores in the photo's EXIF block, turned as the photo is; only the start of the file is read. Null when there
    // is none.
    fun preview(path: String): Bitmap? = runCatching {
        // the preview isn't turned by the orientation tag, so turn it here
        val exif = ExifInterface(ByteArrayInputStream(readStart(path, 128 * 1024)))
        exif.thumbnailBitmap?.let { Bitmap.createBitmap(it, 0, 0, it.width, it.height, android.graphics.Matrix().apply { postRotate(exif.rotationDegrees.toFloat()) }, true) }
    }.getOrNull()

    // a taken date can be added (not only changed): not to HEIC, see setHeifTaken
    fun canAddTaken(path: String) = path.substringAfterLast('.').lowercase() in setOf("jpg", "jpeg", "png", "webp", "mp4", "mov")

    // the metadata without decoding the picture: dates, position and details. The size is read from the header and scaled as load shows it on
    // this screen.
    fun readMeta(m: Media): Meta {
        if (m.isVideo) return videoMeta(m)
        val bytes = readBytes(m.path)
        val maxSide = Smb.context.resources.displayMetrics.let { max(it.widthPixels, it.heightPixels) }
        var width = 0
        var height = 0
        // the header is all that's wanted: decoding stops right after it
        runCatching {
            ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { _, info, _ ->
                val scale = maxSide.toFloat() / max(info.size.width, info.size.height)
                width = if (scale < 1) (info.size.width * scale).toInt().coerceAtLeast(1) else info.size.width
                height = if (scale < 1) (info.size.height * scale).toInt().coerceAtLeast(1) else info.size.height
                throw HeaderRead()
            }
        }
        return photoMeta(m, bytes, width, height)
    }

    private class HeaderRead : RuntimeException()

    // JPEG, PNG and WebP can take a new EXIF taken date: only the metadata is rewritten, the picture data stays as it is.
    // HEIC too, when it has a taken date already: the new one overwrites it in place (see setHeifTaken). Videos get their recording date
    // set in place (see setVideoRecorded).
    fun canSetTaken(path: String) = path.substringAfterLast('.').lowercase() in setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "mp4", "mov")

    // Where a photo was taken, from its metadata; a JPEG's is near its start, so only that is read
    fun position(path: String): Pair<Double, Double>? {
        if (path.substringAfterLast('.').lowercase() !in setOf("jpg", "jpeg")) return readMeta(Media(path)).let { m -> m.lat?.let { la -> m.lon?.let { la to it } } }
        return ExifInterface(ByteArrayInputStream(readStart(path, 128 * 1024))).latLong?.let { it[0] to it[1] }
    }

    // the EXIF taken date, or a video's recording date (in the phone's time zone, as shown), if the file has a readable one
    fun taken(path: String): LocalDateTime? = runCatching {
        if (path.substringAfterLast('.').lowercase() in VIDEO_EXT) return videoRecorded(path)?.let { LocalDateTime.ofInstant(it, ZoneId.systemDefault()) }
        val raw = if (path.substringAfterLast('.').lowercase() in setOf("heic", "heif")) heifTaken(path) else ExifInterface(ByteArrayInputStream(readBytes(path))).getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
        raw?.trim()?.let { LocalDateTime.parse(it, EXIF_DATE) }
    }.getOrNull()

    // Writes a new EXIF taken date; the file's modified date is kept, as it may be the photo's date
    fun setTaken(context: Context, path: String, taken: LocalDateTime) {
        val name = path.substringAfterLast('/')
        Progress.say("Writing the new date into $name")
        val modified = times(path).modified
        val ext = name.substringAfterLast('.').lowercase()
        // videos keep the time in UTC: the given one is in the phone's time zone, as it is shown
        if (ext in VIDEO_EXT) setVideoRecorded(path, taken.atZone(ZoneId.systemDefault()).toInstant(), ZoneId.systemDefault())
        else if (ext in setOf("heic", "heif")) setHeifTaken(path, taken.format(EXIF_DATE))
        else {
            val copy = File(context.cacheDir, "taken." + name.substringAfterLast('.')).apply { writeBytes(readBytes(path)) }
            ExifInterface(copy).apply {
                setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, taken.format(EXIF_DATE))
                saveAttributes()
            }
            Progress.say("Saving $name")
            replaceContents(path, copy.length(), copy.inputStream())
            copy.delete()
        }
        if (isSmb(path)) Smb.setModified(path, modified) else File(path).setLastModified(modified)
        tellMediaStore(context, listOf(path))
    }

    // Lossless rotation, the picture data is never re-encoded: JPEG through its EXIF orientation tag, HEIC through its irot property,
    // videos through their display matrix (see LosslessRotation.kt). Other formats can't be turned without re-encoding.
    fun canRotate(m: Media) = m.ext in setOf("jpg", "jpeg", "heic", "heif", "mp4", "mov")

    fun rotate(context: Context, m: Media, degrees: Int) {
        // the file's modified date may be the photo's date, so it is kept
        Progress.say("Rotating ${m.name}")
        val modified = times(m.path).modified
        when (m.ext) {
            "mp4", "mov" -> rotateVideo(m.path, degrees)
            "heic", "heif" -> rotateHeif(readBytes(m.path), degrees).let { replaceContents(m.path, it.size.toLong(), it.inputStream()) }
            else -> {
                val copy = File(context.cacheDir, "rotate.jpg").apply { writeBytes(readBytes(m.path)) }
                val exif = ExifInterface(copy)
                val orientation = when ((exif.rotationDegrees + degrees + 360) % 360) {
                    90 -> ExifInterface.ORIENTATION_ROTATE_90
                    180 -> ExifInterface.ORIENTATION_ROTATE_180
                    270 -> ExifInterface.ORIENTATION_ROTATE_270
                    else -> ExifInterface.ORIENTATION_NORMAL
                }
                exif.setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
                exif.saveAttributes()
                replaceContents(m.path, copy.length(), copy.inputStream())
                copy.delete()
            }
        }
        if (isSmb(m.path)) Smb.setModified(m.path, modified) else File(m.path).setLastModified(modified)
        ThumbStrip.forget(m.path)
        tellMediaStore(context, listOf(m.path))
    }

    // The new version (size bytes, read from input, which is closed after) is written next to the file first and only then takes its place
    fun replaceContents(path: String, size: Long, input: InputStream) {
        val next = "$path.rotating"
        if (isSmb(path)) {
            // one left from an attempt that broke off
            if (Smb.exists(next)) Smb.delete(next)
            input.use { Smb.write(next, it) }
            if (Smb.size(next) != size) {
                Smb.delete(next)
                error("upload incomplete")
            }
            // in one step, so the photo is never gone without the new version in its place
            val replaced = runCatching { Smb.rename(next, path, replace = true) }
            if (replaced.isFailure) {
                // The server refuses to replace a file that is open (a video still being read, by this app or another one), but lets the
                // open file itself be renamed: the old version steps aside, the new one takes its place, then the old one goes
                val old = "$path.replaced"
                runCatching {
                    if (Smb.exists(old)) Smb.delete(old)
                    Smb.rename(path, old)
                }.onFailure {
                    runCatching { Smb.delete(next) }
                    throw replaced.exceptionOrNull()!!
                }
                runCatching { Smb.rename(next, path) }.onFailure { e ->
                    runCatching { Smb.rename(old, path) }
                    runCatching { Smb.delete(next) }
                    throw e
                }
                // still open somewhere, it can stay until the next try (one left over is deleted then)
                runCatching { Smb.delete(old) }
            }
        } else {
            input.use { i -> File(next).outputStream().use { i.copyTo(it) } }
            if (!File(next).renameTo(File(path))) {
                File(next).delete()
                error("couldn't replace ${path.substringAfterLast('/')}")
            }
        }
    }
    private fun photoMeta(m: Media, bytes: ByteArray, width: Int, height: Int): Meta {
        val exif = ExifInterface(ByteArrayInputStream(bytes))
        val exifDates = listOf(
            "Taken (EXIF)" to ExifInterface.TAG_DATETIME_ORIGINAL,
            "Digitized (EXIF)" to ExifInterface.TAG_DATETIME_DIGITIZED,
            "Changed (EXIF)" to ExifInterface.TAG_DATETIME,
        ).mapNotNull { (label, tag) -> exif.getAttribute(tag)?.trim()?.takeIf { it.isNotEmpty() }?.let { label to it } }.let { found ->
            // Android's EXIF reader goes by the file's brand and skips files like AVIF saved as .heic; the taken date is then read directly,
            // the same way it is written (see setHeifTaken)
            if (m.ext !in setOf("heic", "heif") || found.any { it.first == "Taken (EXIF)" }) found else listOfNotNull(heifTaken(m.path)?.let { "Taken (EXIF)" to it }) + found
        }
        // the GPS time is in UTC, e.g. "2020:03:25" and "12:51:48.00"
        val gps = listOfNotNull(exif.getAttribute(ExifInterface.TAG_GPS_DATESTAMP)?.trim(), exif.getAttribute(ExifInterface.TAG_GPS_TIMESTAMP)?.trim()?.substringBefore('.')).joinToString(" ")
        val gpsUtc = runCatching { LocalDateTime.parse(gps, EXIF_DATE).toInstant(java.time.ZoneOffset.UTC) }.getOrNull()
        val metaDates = exifDates.map { (label, raw) -> Triple(label, runCatching { LocalDateTime.parse(raw, EXIF_DATE) }.getOrNull(), raw) }
        // the GPS time in local time at the position; only needed without a taken or digitized date, and then the place is looked up for its
        // time zone
        val position = exif.latLong
        val gpsLocal = if (gpsUtc == null || position == null || metaDates.any { (it.first == "Taken (EXIF)" || it.first == "Digitized (EXIF)") && it.second != null }) null
            else (Places.cachedZone(position[0], position[1]) ?: runBlocking { Places.lookUp(Smb.context, position[0], position[1]); Places.cachedZone(position[0], position[1]) })?.let { LocalDateTime.ofInstant(gpsUtc, it) }
        val (date, source, found) = resolveDate(m, metaDates, gpsLocal)
        val unread = metaDates.filter { it.second == null }.map { it.first to it.third } + listOfNotNull(gps.takeIf { it.isNotEmpty() && gpsUtc == null }?.let { "GPS time (UTC)" to it })
        val latLong = exif.latLong
        val tags = EXIF_TAGS.mapNotNull { tag -> exif.getAttribute(tag)?.trim()?.takeIf { it.isNotEmpty() && it.length < 120 }?.let { tag to it } }.toMutableList()
        // right after Make and Model: the camera's name from the alias table (as in the Immich descriptions); a model without one is
        // noted, and listed in the Immich settings to give it one
        val model = exif.getAttribute(ExifInterface.TAG_MODEL)?.trim().orEmpty()
        if (model.isNotEmpty()) {
            val prefs = Prefs(Smb.context)
            val alias = prefs.cameraAliases[model]
            if (alias == null && model !in prefs.unknownCameras) prefs.unknownCameras = prefs.unknownCameras + (model to exif.getAttribute(ExifInterface.TAG_MAKE)?.trim().orEmpty())
            val at = tags.indexOfLast { it.first == ExifInterface.TAG_MODEL || it.first == ExifInterface.TAG_MAKE }
            tags.add(at + 1, "Camera" to (alias ?: "$model (no alias yet)"))
        }
        val details = listOf("Size" to "${bytes.size / 1024} KB", "Shown at" to "$width × $height") + tags
        return Meta(date, latLong?.get(0), latLong?.get(1), width, height, 0, unread, details, found, gpsUtc, source)
    }

    // The shown date and where it comes from: the first of the taken date (a video's recording date), the digitized date, the GPS time (in
    // local time, gps), the date in the file name, the file's modified date. Changed (EXIF) is when some program last saved the file, so it
    // never counts. Also returns every date found with its source. metaDates: label, parsed date (null if unparsable), raw text
    private fun resolveDate(m: Media, metaDates: List<Triple<String, LocalDateTime?, String>>, gps: LocalDateTime?): Triple<LocalDateTime, String, List<Pair<String, LocalDateTime>>> {
        val nameDate = dateFromName(m.name)
        val t = times(m.path)
        val local = { ms: Long -> LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), ZoneId.systemDefault()) }
        val modified = local(t.modified)
        val read = metaDates.mapNotNull { (label, parsed, _) -> parsed?.let { label to it } }
        val (source, date) = listOfNotNull(read.firstOrNull { it.first == "Taken (EXIF)" || it.first == "Recorded (video)" }, read.firstOrNull { it.first == "Digitized (EXIF)" }, gps?.let { "GPS time" to it }, nameDate?.let { "In file name" to it })
            .firstOrNull() ?: ("File modified" to modified)
        val found = read + listOfNotNull(nameDate?.let { "In file name" to it }) + listOf("File modified" to modified) + listOfNotNull(t.created?.let { "File created" to local(it) })
        return Triple(date, source, found)
    }

    private fun videoMeta(m: Media): Meta {
        val r = retriever(m.path)
        try {
            val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rotation = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val (width, height) = if (rotation % 180 == 90) h to w else w to h
            val duration = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            // videos store UTC; shown in the phone's time zone. 1904 is the QuickTime "no date" value.
            val raw = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)
            val recorded = raw?.let { runCatching { LocalDateTime.ofInstant(Instant.from(VIDEO_DATE.parse(it)), ZoneId.systemDefault()) }.getOrNull() }?.takeIf { it.year > 1970 }
            val (date, source, found) = resolveDate(m, listOfNotNull(raw?.let { Triple("Recorded (video)", recorded, it) }), null)
            val unread = listOfNotNull(raw?.takeIf { recorded == null }?.let { "Recorded (video)" to it })
            val location = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION)?.let { Regex("""([+-]\d+(?:\.\d+)?)([+-]\d+(?:\.\d+)?)""").find(it) }
            val details = listOf("Size" to "${size(m.path) / 1024} KB", "Resolution" to "$width × $height", "Duration" to formatTime(duration)) +
                VIDEO_KEYS.mapNotNull { (key, label) -> r.extractMetadata(key)?.let { label to it } }
            return Meta(date, location?.groupValues?.get(1)?.toDouble(), location?.groupValues?.get(2)?.toDouble(), width, height, duration, unread, details, found, dateSource = source)
        } finally {
            r.release()
        }
    }

    // Picks the most common clearly colored hue of a tiny version of the photo and brightens it to work on dark backgrounds
    private fun accentOf(bytes: ByteArray): Int? = runCatching {
        val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { dec, _, _ ->
            dec.setTargetSize(32, 32)
            dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        val weight = FloatArray(12)
        val sumHue = FloatArray(12)
        val hsv = FloatArray(3)
        for (y in 0 until bmp.height) for (x in 0 until bmp.width) {
            Color.colorToHSV(bmp.getPixel(x, y), hsv)
            val w = hsv[1] * hsv[2]
            if (w < .12f) continue
            val bin = (hsv[0] / 30).toInt().coerceIn(0, 11)
            weight[bin] += w
            sumHue[bin] += hsv[0] * w
        }
        val best = weight.indices.maxBy { weight[it] }
        if (weight[best] == 0f) null else Color.HSVToColor(floatArrayOf(sumHue[best] / weight[best], .45f, .9f))
    }.getOrNull()
}

// Album folders: "2024.05.01 Rome", named for the day the event started (see eventFolder), or "07 Garden", numbered. range: the event's last
// day after the date, as written ("-03" in "2024.05.01-03 Rome"), or empty.
class EventFolder(val date: LocalDate, val dateText: String, private val rest: String, private val format: DateTimeFormatter, val nameStart: Int, private val range: String = "") {
    // The name with another date, written the way this one is. The event's last day stays for a day earlier in the same month, where it is
    // still right; else the name keeps only the date it starts on ("2024.05.01-03 Rome" for 30 April is "2024.04.30 Rome").
    fun redated(day: LocalDate) = day.format(format) + if (day < date && day.withDayOfMonth(1) == date.withDayOfMonth(1)) rest else rest.removePrefix(range)
}

// the date at the start of a folder's name: year, month, day apart (2024.05.01, 2024-5-1, 2024_05_01, 2024 05 01), together (20240501), or
// day, month, year (01.05.2024, 1. 5. 2024)
private val FOLDER_DATES = listOf(
    Regex("""^((?:19|20)\d\d)(\.\s?|[-_ ])(\d\d?)\2(\d\d?)(?!\d)"""),
    Regex("""^((?:19|20)\d\d)()(\d\d)(\d\d)(?!\d)"""),
    Regex("""^(\d\d?)(\.\s?|[-_ ])(\d\d?)\2((?:19|20)\d\d)(?!\d)"""),
)
// what may follow the date before the event's name: the event's last day ("2017.05.20-22 Rome", "2017.05.30-06.01 Rome"), a dot
// ("2017.10.21. Graz"), spaces, dashes and underscores
private val AFTER_FOLDER_DATE = Regex("""^(\s*-\s*\d\d?(?:[-._]\d\d?)?(?!\d))?\.?[\s_-]*""")

// The date a folder is named for, however it is written, or null when its name doesn't start with one
fun eventFolder(name: String): EventFolder? {
    val (i, m) = FOLDER_DATES.withIndex().firstNotNullOfOrNull { (i, r) -> r.find(name)?.let { i to it } } ?: return null
    val g = m.groupValues
    val (y, mo, d) = if (i < 2) Triple(g[1], g[3], g[4]) else Triple(g[4], g[3], g[1])
    val date = runCatching { LocalDate.of(y.toInt(), mo.toInt(), d.toInt()) }.getOrNull() ?: return null
    val s = g[2].replace(".", "'.'")
    val mm = if (mo.length == 1) "M" else "MM"
    val dd = if (d.length == 1) "d" else "dd"
    val end = m.range.last + 1
    val after = AFTER_FOLDER_DATE.find(name.substring(end))!!
    return EventFolder(date, name.take(end), name.substring(end), DateTimeFormatter.ofPattern(if (i < 2) "yyyy$s$mm$s$dd" else "$dd$s$mm${s}yyyy"), end + after.value.length, after.groupValues[1])
}

val NUMBERED_FOLDER = Regex("""^\d+ .+$""")
val FOLDER_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy.MM.dd")
// how every date with a time is shown
val DATE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy.MM.dd HH:mm")

private val EXIF_DATE = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")
private val VIDEO_DATE = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss[.SSS]X")
private val NAME_DATE = Regex("""(?<!\d)((?:19|20)\d\d)[-_.]?(0[1-9]|1[0-2])[-_.]?(0[1-9]|[12]\d|3[01])(?:[-_ T.]?([01]\d|2[0-3])[-_.:]?([0-5]\d)[-_.:]?([0-5]\d))?""")

// a year on its own in a name ("2024 Oktober.jpg", "Rome_2024.mp4"), not as part of a longer number
private val NAME_YEAR = Regex("""(?<!\d)((?:19|20)\d\d)(?!\d)""")
// a camera's file counter, not a year: IMG_2024.jpg, DSC02024.jpg, P1012024.jpg, GOPR2024.mp4
private val CAMERA_COUNTER = Regex("""(?i)^(img|dsc[nf]?|dscf|pict?|imag|cimg|hpim|mvi|mov|vid|gopr|gp|gh|dji|sam|pano|p\d{3})[_-]?\d*$""")

// the year of a file's name: of its date (see dateFromName), else a year on its own in it (a future one doesn't count); 0 when there is none
fun yearOf(path: String): Int {
    val name = path.substringAfterLast('/')
    dateFromName(name)?.let { return it.year }
    val base = name.substringBeforeLast('.')
    return NAME_YEAR.findAll(base).firstOrNull { y ->
        y.groupValues[1].toInt() <= LocalDate.now().year && !CAMERA_COUNTER.matches(base.take(y.range.last + 1))
    }?.groupValues?.get(1)?.toInt() ?: 0
}

// e.g. IMG_20240501_193200.jpg, PXL_20240501_173200123.mp4, 2024-05-01 19.32.00.jpg, IMG-20240501-WA0001.jpg
fun dateFromName(name: String): LocalDateTime? {
    val g = NAME_DATE.find(name)?.groupValues ?: return null
    return runCatching { LocalDateTime.of(g[1].toInt(), g[2].toInt(), g[3].toInt(), g[4].ifEmpty { "0" }.toInt(), g[5].ifEmpty { "0" }.toInt(), g[6].ifEmpty { "0" }.toInt()) }.getOrNull()
}

private val EXIF_TAGS = ExifInterface::class.java.fields
    // dates are listed separately
    .filter { it.name.startsWith("TAG_") && it.type == String::class.java && it.name !in setOf("TAG_MAKER_NOTE", "TAG_USER_COMMENT", "TAG_XMP", "TAG_DATETIME", "TAG_DATETIME_ORIGINAL", "TAG_DATETIME_DIGITIZED", "TAG_GPS_DATESTAMP", "TAG_GPS_TIMESTAMP") }
    .map { it.get(null) as String }.distinct()

private val VIDEO_KEYS = listOf(
    MediaMetadataRetriever.METADATA_KEY_MIMETYPE to "Type",
    MediaMetadataRetriever.METADATA_KEY_BITRATE to "Bitrate",
    MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE to "Frame rate",
    MediaMetadataRetriever.METADATA_KEY_LOCATION to "Location",
    MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION to "Rotation",
)

// Why a file or folder can't have that name, or null when it can. On a share also no \ : * ? " < > |, which the server refuses (a \ would
// even make folders of the name), and no dot or space at the end, which it drops.
fun badName(name: String, onShare: Boolean): String? = when {
    name.isBlank() -> "A name can't be empty"
    name == "." || name == ".." -> "A name can't be . or .."
    '/' in name || name.any { it < ' ' } -> "A name can't contain /"
    onShare && name.any { it in "\\:*?\"<>|" } -> "On a share a name can't contain \\ : * ? \" < > |"
    onShare && (name.endsWith('.') || name.endsWith(' ')) -> "On a share a name can't end in a dot or a space"
    else -> null
}

// a path as people read it: "Phone/DCIM/Camera" or "nas/photos/2024"
// a share by its name, as in settings, without the server's address
fun displayPath(p: String) = if (Storage.isSmb(p)) p.removePrefix("smb://").substringAfter('/') else "Phone" + p.removePrefix(android.os.Environment.getExternalStorageDirectory().path)

// "Trastevere, Rome": the district if there is one and the town, or the nearest larger place
fun android.location.Address.placeName() = listOfNotNull(subLocality, locality ?: subAdminArea ?: adminArea ?: countryName).distinct().joinToString(", ")

fun formatTime(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

// "IMG_2" before "IMG_10", case-insensitive
fun naturalCompare(a: String, b: String): Int {
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        if (a[i].isDigit() && b[j].isDigit()) {
            val si = i
            val sj = j
            while (i < a.length && a[i].isDigit()) i++
            while (j < b.length && b[j].isDigit()) j++
            val na = a.substring(si, i).trimStart('0')
            val nb = b.substring(sj, j).trimStart('0')
            if (na.length != nb.length) return na.length - nb.length
            val c = na.compareTo(nb)
            if (c != 0) return c
        } else {
            val c = a[i].lowercaseChar().compareTo(b[j].lowercaseChar())
            if (c != 0) return c
            i++
            j++
        }
    }
    return (a.length - i) - (b.length - j)
}

// Same order as the scan: folder by folder, in each its subfolders first, then its own files, natural order within each
fun comparePaths(a: String, b: String): Int {
    val pa = a.split('/')
    val pb = b.split('/')
    for (k in 0 until minOf(pa.size, pb.size)) {
        if (pa[k] == pb[k]) continue
        // a folder before a file
        val aDir = k < pa.size - 1
        val bDir = k < pb.size - 1
        if (aDir != bDir) return if (aDir) -1 else 1
        val c = naturalCompare(pa[k], pb[k])
        if (c != 0) return c
    }
    return pa.size - pb.size
}
