package io.github.floydheld.makememories

import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs
import java.io.Closeable
import java.io.RandomAccessFile

// Lossless rotation for videos and HEIC photos, and a new taken date for HEIC photos and videos. Only that information in the file's container changes;
// the picture data is copied as it is. (JPEG is turned through its EXIF orientation tag, see Storage.rotate.)

// Reads and overwrites parts of a file in place, on the phone or on a share; only reads when not for writing
class Patchable(path: String, write: Boolean = true) : Closeable {
    private val local = if (Storage.isSmb(path)) null else RandomAccessFile(path, if (write) "rw" else "r")
    private val smb = if (!Storage.isSmb(path)) null else if (write) Smb.openReadWrite(path) else Smb.openRead(path)

    fun size(): Long = local?.length() ?: smb!!.fileInformation.standardInformation.endOfFile

    fun read(offset: Long, length: Int): ByteArray {
        val buf = ByteArray(minOf(length.toLong(), size() - offset).toInt().coerceAtLeast(0))
        var n = 0
        while (n < buf.size) {
            val r = if (local != null) local.run {
                seek(offset + n)
                read(buf, n, buf.size - n)
            } else smb!!.read(buf, offset + n, n, buf.size - n)
            if (r <= 0) break
            n += r
        }
        return buf.copyOf(n)
    }

    fun write(offset: Long, data: ByteArray) {
        if (local != null) {
            local.seek(offset)
            local.write(data)
        } else smb!!.write(data, offset)
    }

    override fun close() {
        local?.close()
        smb?.close()
    }
}

// ---- MP4 / MOV ----

// The rotation lives in each video track's header (tkhd) as a display matrix. Turning a video overwrites those 36 bytes in place;
// the large media data is never read. degrees: clockwise, a multiple of 90.
fun rotateVideo(path: String, degrees: Int) = Patchable(path).use { f ->
    val (start, data) = movieHeader(f)
    var turned = 0
    for (trak in boxes(data, 0, data.size, "trak")) {
        // only video tracks: mdia > hdlr with handler type "vide"
        val hdlr = boxes(data, trak.first, trak.last + 1, "mdia").firstOrNull()?.let { boxes(data, it.first, it.last + 1, "hdlr").firstOrNull() } ?: continue
        if (type(data, hdlr.first + 8) != "vide") continue
        val tkhd = boxes(data, trak.first, trak.last + 1, "tkhd").firstOrNull() ?: continue
        val m = tkhd.first + 4 + (if (data[tkhd.first].toInt() == 1) 32 else 20) + 16
        val a = s32(data, m)
        val b = s32(data, m + 4)
        val current = when {
            a == 0 && b > 0 -> 90
            a < 0 && b == 0 -> 180
            a == 0 && b < 0 -> 270
            else -> 0
        }
        f.write(start + m, displayMatrix((current + degrees + 360) % 360))
        turned++
    }
    if (turned == 0) error("no video track found")
}

// The movie's header (moov), found among the top-level boxes by jumping over the media data: where its contents start in the file, and them
private fun movieHeader(f: Patchable): Pair<Long, ByteArray> {
    val size = f.size()
    var pos = 0L
    while (pos + 8 <= size) {
        val h = f.read(pos, 16)
        var boxSize = u32(h, 0)
        var header = 8
        if (boxSize == 1L) {
            boxSize = u64(h, 8)
            header = 16
        } else if (boxSize == 0L) boxSize = size - pos
        if (type(h, 4) == "moov") return pos + header to f.read(pos + header, (boxSize - header).toInt())
        if (boxSize < header) error("the file's structure is broken")
        pos += boxSize
    }
    error("no movie header found")
}

// ---- MP4 / MOV recording date ----

// The recording time is in the movie header (mvhd) and in each track's (tkhd) and media's (mdhd) header, as seconds since 1904 in UTC.
// Phones may also keep it as text with their time zone: the QuickTime key com.apple.quicktime.creationdate, or ©day. A new date overwrites
// all of them in place (the text only where the new one has the same length, which it has in the usual forms); nothing moves.
private const val SECONDS_1904_TO_1970 = 2082844800L

// the recording time in the movie header; null when it has none (0)
fun videoRecorded(path: String): Instant? = runCatching {
    Patchable(path, write = false).use { f ->
        val (_, d) = movieHeader(f)
        val mvhd = boxes(d, 0, d.size, "mvhd").first()
        val seconds = if (d[mvhd.first].toInt() == 1) u64(d, mvhd.first + 4) else u32(d, mvhd.first + 4)
        seconds.takeIf { it > 0 }?.let { Instant.ofEpochSecond(it - SECONDS_1904_TO_1970) }
    }
}.getOrNull()

fun setVideoRecorded(path: String, time: Instant, zone: ZoneId) = Patchable(path).use { f ->
    val (start, d) = movieHeader(f)
    val seconds = time.epochSecond + SECONDS_1904_TO_1970
    // the headers: version 1 has 64-bit times, version 0 32-bit, right after version and flags
    val headers = boxes(d, 0, d.size, "mvhd") + boxes(d, 0, d.size, "trak").flatMap { trak ->
        boxes(d, trak.first, trak.last + 1, "tkhd") + boxes(d, trak.first, trak.last + 1, "mdia").flatMap { boxes(d, it.first, it.last + 1, "mdhd") }
    }
    if (headers.isEmpty()) error("no movie header found")
    for (h in headers) {
        val bytes = ByteArray(if (d[h.first].toInt() == 1) 8 else 4)
        putU(bytes, 0, seconds, bytes.size)
        f.write(start + h.first + 4, bytes)
    }
    // a date as text, rewritten in the same form ("2024-05-01T17:32:00+0200", with Z, or without a zone)
    fun rewrite(at: Int, length: Int) {
        if (length <= 0 || at + length > d.size) return
        val old = String(d, at, length, Charsets.US_ASCII)
        val m = Regex("""^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(Z|[+-]\d\d:?\d\d)?""").find(old) ?: return
        val suffix = m.groupValues[1]
        val local = if (suffix == "Z") time.atZone(ZoneOffset.UTC) else time.atZone(zone)
        val o = local.offset.totalSeconds
        val offset = "%s%02d%s%02d".format(if (o < 0) "-" else "+", abs(o) / 3600, if (':' in suffix) ":" else "", abs(o) / 60 % 60)
        val new = local.toLocalDateTime().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")) + when (suffix) {
            "" -> ""
            "Z" -> "Z"
            else -> offset
        }
        if (new.length == m.value.length) f.write(start + at, new.toByteArray(Charsets.US_ASCII))
    }
    // QuickTime keys: moov > meta > keys names them, ilst holds the values by their position in keys
    for (meta in boxes(d, 0, d.size, "meta")) {
        val keys = boxes(d, meta.first, meta.last + 1, "keys").firstOrNull() ?: continue
        val ilst = boxes(d, meta.first, meta.last + 1, "ilst").firstOrNull() ?: continue
        val names = boxes(d, keys.first + 8, keys.last + 1, null).map { String(d, it.first, it.last - it.first + 1, Charsets.US_ASCII) }
        val index = names.indexOf("com.apple.quicktime.creationdate") + 1
        if (index == 0) continue
        val item = boxes(d, ilst.first, ilst.last + 1, null).firstOrNull { u32(d, it.first - 4) == index.toLong() } ?: continue
        val data = boxes(d, item.first, item.last + 1, "data").firstOrNull() ?: continue
        rewrite(data.first + 8, data.last + 1 - data.first - 8)
    }
    // ©day in moov > udta: QuickTime style (length, language, text) or iTunes style (a data box)
    for (udta in boxes(d, 0, d.size, "udta")) for (day in boxes(d, udta.first, udta.last + 1, "\u00A9day")) {
        val data = boxes(d, day.first, day.last + 1, "data").firstOrNull()
        if (data != null) rewrite(data.first + 8, data.last + 1 - data.first - 8) else rewrite(day.first + 4, u16(d, day.first).toInt())
    }
}

// a, b, u, c, d, v, x, y, w as Android and QuickTime read them
private fun displayMatrix(degrees: Int): ByteArray {
    val one = 0x10000
    val (a, b, c, d) = when (degrees) {
        90 -> listOf(0, one, -one, 0)
        180 -> listOf(-one, 0, 0, -one)
        270 -> listOf(0, -one, one, 0)
        else -> listOf(one, 0, 0, one)
    }
    val out = ByteArray(36)
    for ((i, v) in listOf(a, b, 0, c, d, 0, 0, 0, 0x40000000).withIndex()) putU(out, i * 4, v.toLong() and 0xFFFFFFFFL, 4)
    return out
}

// ---- HEIC / HEIF ----

// HEIF keeps the rotation as an "irot" property of the main image (counter-clockwise quarter turns). If the image has one, one byte
// changes. Otherwise an irot property is added and linked to the image, and the pointers to the image data after it are moved by the
// few added bytes. Returns the new file contents. degrees: clockwise, a multiple of 90.
fun rotateHeif(file: ByteArray, degrees: Int): ByteArray {
    val bytes = file.copyOf()
    val meta = boxes(bytes, 0, bytes.size, "meta").firstOrNull() ?: error("no meta box")
    val inMeta = meta.first + 4 until meta.last + 1
    fun child(type: String, inside: IntRange) = boxes(bytes, inside.first, inside.last + 1, type).firstOrNull() ?: error("no $type box")
    val pitm = child("pitm", inMeta)
    val primary = if (bytes[pitm.first].toInt() == 0) u16(bytes, pitm.first + 4) else u32(bytes, pitm.first + 4)
    val iprp = child("iprp", inMeta)
    val ipco = child("ipco", iprp)
    val ipma = child("ipma", iprp)
    val properties = boxes(bytes, ipco.first, ipco.last + 1, null)
    val turns = degrees / 90

    // the primary image's entry in ipma
    val ipmaVersion = bytes[ipma.first].toInt()
    val wide = bytes[ipma.first + 3].toInt() and 1 == 1
    var p = ipma.first + 4
    val entries = u32(bytes, p)
    p += 4
    var countAt = -1
    var entryEnd = -1
    repeat(entries.toInt()) {
        val id = if (ipmaVersion < 1) u16(bytes, p).also { p += 2 } else u32(bytes, p).also { p += 4 }
        val count = bytes[p].toInt() and 0xFF
        val start = p + 1
        p = start + count * (if (wide) 2 else 1)
        if (id == primary) {
            countAt = start - 1
            entryEnd = p
            for (k in 0 until count) {
                val index = if (wide) u16(bytes, start + k * 2).toInt() and 0x7FFF else bytes[start + k].toInt() and 0x7F
                val prop = properties.getOrNull(index - 1) ?: continue
                if (type(bytes, prop.first - 4) == "irot") {
                    // already turned: change the angle in place
                    val angle = bytes[prop.first].toInt() and 3
                    bytes[prop.first] = ((bytes[prop.first].toInt() and 0xFC) or Math.floorMod(angle - turns, 4)).toByte()
                    return bytes
                }
            }
        }
    }
    if (countAt < 0) error("main image not found")

    // add an irot property at the end of ipco and link it to the main image, marked essential as the format requires
    val index = properties.size + 1
    if (!wide && index > 127) error("too many image properties")
    val irot = byteArrayOf(0, 0, 0, 9, 'i'.code.toByte(), 'r'.code.toByte(), 'o'.code.toByte(), 't'.code.toByte(), Math.floorMod(-turns, 4).toByte())
    val link = if (wide) byteArrayOf((0x80 or (index shr 8)).toByte(), index.toByte()) else byteArrayOf((0x80 or index).toByte())
    val firstInsert = ipco.last + 1
    val secondInsert = entryEnd
    val shiftFor = { offset: Long -> (if (offset >= firstInsert) irot.size else 0) + (if (offset >= secondInsert) link.size else 0) }
    shiftItemLocations(bytes, child("iloc", inMeta), shiftFor)
    bytes[countAt] = (bytes[countAt] + 1).toByte()
    for (box in listOf(meta, iprp, ipco)) grow(bytes, box, irot.size + if (box == ipco) 0 else link.size)
    grow(bytes, ipma, link.size)
    return ByteArrayOutputStream(bytes.size + irot.size + link.size).apply {
        write(bytes, 0, firstInsert)
        write(irot)
        write(bytes, firstInsert, secondInsert - firstInsert)
        write(link)
        write(bytes, secondInsert, bytes.size - secondInsert)
    }.toByteArray()
}

// Moves the file offsets in iloc that point behind the inserted bytes (items stored in the file, not in idat)
private fun shiftItemLocations(b: ByteArray, iloc: IntRange, shiftFor: (Long) -> Int) {
    val version = b[iloc.first].toInt()
    var p = iloc.first + 4
    val offsetSize = (b[p].toInt() shr 4) and 15
    val lengthSize = b[p].toInt() and 15
    val baseSize = (b[p + 1].toInt() shr 4) and 15
    val indexSize = if (version >= 1) b[p + 1].toInt() and 15 else 0
    p += 2
    val items = if (version < 2) u16(b, p).also { p += 2 } else u32(b, p).also { p += 4 }
    repeat(items.toInt()) {
        p += if (version < 2) 2 else 4
        var method = 0
        if (version >= 1) {
            method = u16(b, p).toInt() and 15
            p += 2
        }
        p += 2
        val baseAt = p
        val base = getU(b, p, baseSize)
        p += baseSize
        val extents = u16(b, p).toInt()
        p += 2
        val shiftBase = method == 0 && baseSize > 0 && base != 0L
        if (shiftBase) putU(b, baseAt, base + shiftFor(base), baseSize)
        repeat(extents) {
            p += indexSize
            val offset = getU(b, p, offsetSize)
            if (method == 0 && !shiftBase && offsetSize > 0) putU(b, p, offset + shiftFor(offset), offsetSize)
            p += offsetSize + lengthSize
        }
    }
}

// ---- HEIC / HEIF taken date ----

// HEIF keeps its EXIF block as an item of the file (type "Exif"), and iloc says where its bytes are. The taken date (DateTimeOriginal) is
// always 19 characters, so a new one overwrites the old in place: nothing moves, only those bytes are written. taken: "yyyy:MM:dd HH:mm:ss".
fun setHeifTaken(path: String, taken: String) = Patchable(path).use { f -> f.write(heifTakenAt(f), taken.toByteArray(Charsets.US_ASCII).copyOf(19)) }

// the taken date as written in the file, "yyyy:MM:dd HH:mm:ss", or null without one
fun heifTaken(path: String): String? = runCatching { Patchable(path, write = false).use { f -> String(f.read(heifTakenAt(f), 19), Charsets.US_ASCII) } }.getOrNull()

// where in the file the taken date's 19 characters are
private fun heifTakenAt(f: Patchable): Long {
    // the meta box, near the start of the file
    var at = 0L
    var metaAt = -1L
    var m = ByteArray(0)
    while (at + 8 <= f.size()) {
        val h = f.read(at, 16)
        var size = u32(h, 0)
        var header = 8
        if (size == 1L) {
            size = u64(h, 8)
            header = 16
        } else if (size == 0L) size = f.size() - at
        if (type(h, 4) == "meta") {
            metaAt = at + header
            m = f.read(metaAt, (size - header).toInt())
            break
        }
        if (size < header) error("the file's structure is broken")
        at += size
    }
    if (metaAt < 0) error("no meta box")
    fun child(type: String) = boxes(m, 4, m.size, type).firstOrNull() ?: error("no $type box")

    // the Exif item
    val iinf = child("iinf")
    val exifId = boxes(m, iinf.first + 4 + (if (m[iinf.first].toInt() == 0) 2 else 4), iinf.last + 1, "infe").firstNotNullOfOrNull { infe ->
        val version = m[infe.first].toInt()
        if (version < 2) return@firstNotNullOfOrNull null
        val idSize = if (version == 2) 2 else 4
        getU(m, infe.first + 4, idSize).takeIf { type(m, infe.first + 4 + idSize + 2) == "Exif" }
    } ?: error("this file has no EXIF block")

    // where its bytes are: in the file, or inside the meta box (idat)
    val iloc = child("iloc")
    val version = m[iloc.first].toInt()
    var p = iloc.first + 4
    val offsetSize = (m[p].toInt() shr 4) and 15
    val lengthSize = m[p].toInt() and 15
    val baseSize = (m[p + 1].toInt() shr 4) and 15
    val indexSize = if (version >= 1) m[p + 1].toInt() and 15 else 0
    p += 2
    val items = if (version < 2) u16(m, p).also { p += 2 } else u32(m, p).also { p += 4 }
    var start = -1L
    var length = 0L
    repeat(items.toInt()) {
        val id = if (version < 2) u16(m, p).also { p += 2 } else u32(m, p).also { p += 4 }
        var method = 0
        if (version >= 1) {
            method = u16(m, p).toInt() and 15
            p += 2
        }
        p += 2
        val base = getU(m, p, baseSize)
        p += baseSize
        val extents = u16(m, p).toInt()
        p += 2
        repeat(extents) { e ->
            p += indexSize
            val offset = getU(m, p, offsetSize)
            val size = getU(m, p + offsetSize, lengthSize)
            p += offsetSize + lengthSize
            if (id == exifId && e == 0) {
                start = when (method) {
                    0 -> base + offset
                    1 -> metaAt + child("idat").first + base + offset
                    else -> error("the EXIF block is stored in a way that can't be changed")
                }
                length = size
            }
        }
    }
    if (start < 0) error("the EXIF block couldn't be found")

    // in it: 4 bytes saying where the TIFF data starts, then the TIFF data with its directories
    val exif = f.read(start, minOf(length, 256L * 1024).toInt())
    val tiff = 4 + s32(exif, 0)
    val big = exif[tiff] == 'M'.code.toByte()
    fun u(at: Int, size: Int): Int = if (big) getU(exif, at, size).toInt() else (0 until size).sumOf { (exif[at + it].toInt() and 0xFF) shl (8 * it) }
    // the entry of a tag in the directory at offset ifd, as its position in exif
    fun entry(ifd: Int, tag: Int): Int? = (0 until u(tiff + ifd, 2)).map { tiff + ifd + 2 + it * 12 }.firstOrNull { u(it, 2) == tag }
    val exifIfd = entry(u(tiff + 4, 4), 0x8769)?.let { u(it + 8, 4) } ?: error("this file has no EXIF dates")
    val date = entry(exifIfd, 0x9003) ?: error("this file has no taken date that could be changed in place")
    if (u(date + 2, 2) != 2 || u(date + 4, 4) < 20) error("the taken date in this file has an unusual form")
    return start + tiff + u(date + 8, 4)
}

// ---- box helpers ----

// content ranges of the boxes of a type (any type when null) directly inside [from, to); for "any", the range starts after the type
private fun boxes(b: ByteArray, from: Int, to: Int, type: String?): List<IntRange> {
    val out = ArrayList<IntRange>()
    var p = from
    while (p + 8 <= to) {
        var size = u32(b, p)
        var header = 8
        if (size == 1L) {
            size = u64(b, p + 8)
            header = 16
        } else if (size == 0L) size = (to - p).toLong()
        if (size < header || p + size > to) break
        if (type == null || type(b, p + 4) == type) out += p + header until p + size.toInt()
        p += size.toInt()
    }
    return out
}

// enlarges a box's 32-bit size field; box is its content range
private fun grow(b: ByteArray, box: IntRange, by: Int) {
    val at = box.first - 8
    putU(b, at, u32(b, at) + by, 4)
}

private fun type(b: ByteArray, at: Int) = String(b, at, 4, Charsets.ISO_8859_1)
private fun u16(b: ByteArray, at: Int) = getU(b, at, 2)
private fun u32(b: ByteArray, at: Int) = getU(b, at, 4)
private fun u64(b: ByteArray, at: Int) = getU(b, at, 8)
private fun s32(b: ByteArray, at: Int) = getU(b, at, 4).toInt()

private fun getU(b: ByteArray, at: Int, size: Int): Long {
    var v = 0L
    for (i in 0 until size) v = (v shl 8) or (b[at + i].toLong() and 0xFF)
    return v
}

private fun putU(b: ByteArray, at: Int, value: Long, size: Int) {
    for (i in 0 until size) b[at + i] = (value shr (8 * (size - 1 - i))).toByte()
}
