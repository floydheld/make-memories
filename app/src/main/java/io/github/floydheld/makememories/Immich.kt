package io.github.floydheld.makememories

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

// An API key, encrypted with Secret, and what it may do (see Immich.check). name is its user's, or the key's own without user.read; userId is null then.
// memories: the memories widget (see MemoryWidget); albums: the albums kept for the folders (see Albums)
// permissions: what Immich said the key may, "all" for everything (and on older servers, which don't say)
data class ImmichKey(val key: String, val name: String, val userId: String?, val rescan: Boolean, val describe: Boolean, val memories: Boolean = false, val albums: Boolean = false,
                     val permissions: List<String> = emptyList()) {
    // of the permissions a feature needs (see Immich.MEMORIES, ALBUMS), those the key lacks
    fun lacks(needed: List<String>) = if ("all" in permissions) emptyList() else needed.filter { it !in permissions }
}

// One of Immich's "on this day" memories: its id, the year it is from, and its photos: asset id and original path (empty for those not in an
// external library: the phone app's uploads are kept in folders by date, which say nothing)
data class ImmichMemory(val id: String, val year: Int, val assets: List<Pair<String, String>>)

// An album as Immich lists it: id, name, description, and its owner's user id
data class ImmichAlbum(val id: String, val name: String, val description: String, val owner: String)

// A photo in a folder kept as an album (see Albums): its asset id, file name and when it was taken as Immich has it, which stay the same
// when the folder is renamed (the id doesn't: Immich finds the file anew then)
data class AlbumAsset(val id: String, val name: String, val taken: String)

// Minimal Immich REST client. The URL may be given with or without "/api".
class Immich(url: String, private val key: String) {
    private val base = url.trim().trimEnd('/').let { if (it.endsWith("/api")) it else "$it/api" }

    private fun call(method: String, path: String, body: JSONObject? = null): String = String(request(method, path, body))

    private fun request(method: String, path: String, body: JSONObject? = null, timeout: Int = 30_000, accept: String = "application/json"): ByteArray {
        val c = URL(base + path).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = timeout
        c.readTimeout = 2 * timeout
        c.setRequestProperty("x-api-key", key)
        c.setRequestProperty("Accept", accept)
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
        }
        val code = c.responseCode
        if (code !in 200..299) error("Immich answered $code: ${c.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty().take(200)}")
        return c.inputStream.use { it.readBytes() }
    }

    // What the key may do, from its permissions: rescans need an admin's key with library.read and library.update; descriptions need asset.read
    // and asset.update, and user.read to tell the user's own assets from those of partners, which Immich lists too but won't let them change
    fun check(): ImmichKey {
        // older servers lack it; their keys may do everything
        val apiKey = runCatching { JSONObject(call("GET", "/api-keys/me")) }.getOrNull()
        val permissions = apiKey?.getJSONArray("permissions")?.let { a -> List(a.length()) { a.getString(it) } } ?: listOf("all")
        fun has(p: String) = "all" in permissions || p in permissions
        val me = if (has("user.read")) JSONObject(call("GET", "/users/me")) else null
        val rescan = has("library.read") && has("library.update") && (me?.optBoolean("isAdmin") ?: runCatching { libraries() }.isSuccess)
        val name = me?.optString("name")?.ifEmpty { me.optString("email") } ?: "Key \"${apiKey?.optString("name")}\""
        return ImmichKey(Secret.encrypt(key), name, me?.getString("id"), rescan, me != null && has("asset.read") && has("asset.update"),
            me != null && MEMORIES.all(::has), me != null && ALBUMS.all(::has), permissions)
    }

    // what the key may do; older servers lack /api-keys/me, their keys may do everything
    fun permissions(): Pair<String?, Set<String>> {
        val apiKey = runCatching { JSONObject(call("GET", "/api-keys/me")) }.getOrNull()
        return apiKey?.optString("name") to (apiKey?.getJSONArray("permissions")?.let { a -> List(a.length()) { a.getString(it) }.toSet() } ?: setOf("all"))
    }

    fun may(permissions: Set<String>, vararg needed: String) = "all" in permissions || needed.all { it in permissions }

    // Whose key it is, when it may search the assets and read its user (asset.read and user.read): their name and user id. Null when it may not.
    fun reader(): Pair<String, String>? {
        if (!may(permissions().second, "asset.read", "user.read")) return null
        val me = JSONObject(call("GET", "/users/me"))
        return me.optString("name").ifEmpty { me.optString("email") } to me.getString("id")
    }

    // Whose key it is, when it may do all that is needed (see MEMORIES, ALBUMS): their name and user id. Null when it may not.
    fun whoMay(needed: List<String>): Pair<String, String>? {
        if (!may(permissions().second, *needed.toTypedArray())) return null
        val me = JSONObject(call("GET", "/users/me"))
        return me.optString("name").ifEmpty { me.optString("email") } to me.getString("id")
    }

    // whether the server answers at all
    fun ping() = request("GET", "/server/ping", timeout = 10_000)

    // external libraries: id, name, and whose they are (their owner's user id)
    fun libraries(): List<Triple<String, String, String>> = JSONArray(call("GET", "/libraries")).let { a -> List(a.length()) { a.getJSONObject(it).let { o -> Triple(o.getString("id"), o.optString("name"), o.optString("ownerId")) } } }

    fun scan(libraryId: String) = call("POST", "/libraries/$libraryId/scan", JSONObject())

    // What Immich's job queues have to do, like "library" for rescans: by name, the jobs running and those waiting. Needs an admin's key with
    // queue.read on Immich 2.4 and newer, which call them queues, or job.read for the older /jobs, still there but deprecated. Fails with both answers.
    fun queues(): Map<String, Pair<Int, Int>> {
        val counts = { o: JSONObject -> o.optInt("active") to o.optInt("waiting") + o.optInt("delayed") }
        val newer = runCatching { JSONArray(call("GET", "/queues")) }
        newer.getOrNull()?.let { a -> return List(a.length()) { a.getJSONObject(it) }.mapNotNull { q -> (q.optJSONObject("statistics") ?: q.optJSONObject("jobCounts"))?.let { q.optString("name") to counts(it) } }.toMap() }
        val o = runCatching { JSONObject(call("GET", "/jobs")) }.getOrElse { error("/queues: ${newer.exceptionOrNull()?.message}; /jobs: ${it.message}") }
        return o.keys().asSequence().mapNotNull { k -> o.optJSONObject(k)?.optJSONObject("jobCounts")?.let { k to counts(it) } }.toMap()
    }

    // number of assets the user has, for the progress bar; null if Immich doesn't say
    fun total(): Int? = runCatching { JSONObject(call("GET", "/assets/statistics")).getInt("total") }.getOrNull()

    // one page of assets with their EXIF data; the second value is false on the last page
    fun page(page: Int, size: Int, withExif: Boolean = true): Pair<JSONArray, Boolean> {
        val assets = JSONObject(call("POST", "/search/metadata", JSONObject().put("page", page).put("size", size).put("withExif", withExif))).getJSONObject("assets")
        val items = assets.getJSONArray("items")
        return items to (!assets.isNull("nextPage") && items.length() > 0)
    }

    fun setDescription(assetId: String, description: String) = call("PUT", "/assets/$assetId", JSONObject().put("description", description))

    // Uploads the file like the phone app's backup does, archived so it stays out of the timeline (hidden ones aren't read by machine learning):
    // its id, and whether Immich had it already (by its checksum), as the asset it is
    fun upload(name: String, size: Long, input: java.io.InputStream, time: java.time.Instant): Pair<String, Boolean> {
        val boundary = "makememories" + java.util.UUID.randomUUID().toString().replace("-", "")
        val fields = mapOf("deviceAssetId" to "makememories-similar-" + java.util.UUID.randomUUID(), "deviceId" to "makememories", "fileCreatedAt" to time.toString(), "fileModifiedAt" to time.toString(), "filename" to name, "visibility" to "archive")
        val head = (fields.entries.joinToString("") { (k, v) -> "--$boundary\r\nContent-Disposition: form-data; name=\"$k\"\r\n\r\n$v\r\n" } +
            "--$boundary\r\nContent-Disposition: form-data; name=\"assetData\"; filename=\"${name.replace("\"", "")}\"\r\nContent-Type: application/octet-stream\r\n\r\n").toByteArray()
        val tail = "\r\n--$boundary--\r\n".toByteArray()
        val c = URL("$base/assets").openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.connectTimeout = 30_000
        c.readTimeout = 300_000
        c.doOutput = true
        c.setFixedLengthStreamingMode(head.size + size + tail.size)
        c.setRequestProperty("x-api-key", key)
        c.setRequestProperty("Accept", "application/json")
        c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        c.outputStream.use { out ->
            out.write(head)
            input.use { it.copyTo(out, 256 * 1024) }
            out.write(tail)
        }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        if (code !in 200..299) error("Immich answered $code: ${text.take(200)}")
        return JSONObject(text).let { it.getString("id") to (it.optString("status") == "duplicate") }
    }

    // whether machine learning has read the asset for the smart search yet; fails when that is turned off
    fun hasEmbedding(assetId: String) = runCatching { call("POST", "/search/smart", JSONObject().put("queryAssetId", assetId).put("size", 1)) }
        .fold({ true }) { if (it.message.orEmpty().contains("no embedding")) false else throw it }

    // whether the asset is still there (deleted ones in the trash count as gone)
    fun exists(assetId: String) = runCatching { JSONObject(call("GET", "/assets/$assetId")) }
        .fold({ !it.optBoolean("isTrashed") }) { if (it.message.orEmpty().let { e -> e.startsWith("Immich answered 400") || e.startsWith("Immich answered 404") }) false else throw it }

    // Assets as /search/metadata finds them: id, file name, and when taken
    private fun search(body: JSONObject): List<Triple<String, String, java.time.Instant?>> {
        val items = JSONObject(call("POST", "/search/metadata", body)).getJSONObject("assets").getJSONArray("items")
        return List(items.length()) { items.getJSONObject(it) }.map { o -> Triple(o.getString("id"), o.optString("originalFileName"), runCatching { java.time.Instant.parse(o.getString("fileCreatedAt")) }.getOrNull()) }
    }

    // The months photos were added in, newest first, each with how many: as text, which changes when photos are added (or taken out)
    fun addedMonths(): String = call("GET", "/timeline/buckets?$ADDED")

    // The n photos added last (uploaded, or found by a library scan), newest first, as the web app's "Recently added" lists them (its timeline
    // by the date added): asset id and the day taken ("2024-03-12", or "" when unknown). The newest months first (see addedMonths), until
    // there are enough.
    fun recentlyAdded(n: Int, months: String): List<Pair<String, String>> {
        val buckets = JSONArray(months)
        val found = ArrayList<Triple<String, java.time.Instant, String>>()
        for (i in 0 until buckets.length()) {
            if (found.size >= n) break
            val b = JSONObject(call("GET", "/timeline/bucket?$ADDED&timeBucket=" + Uri.encode(buckets.getJSONObject(i).getString("timeBucket"))))
            val ids = b.getJSONArray("id")
            for (j in 0 until ids.length()) {
                if (b.optJSONArray("isImage")?.optBoolean(j, true) == false) continue
                val added = runCatching { utc(b.getJSONArray("createdAt").getString(j)) }.getOrDefault(java.time.Instant.EPOCH)
                // taken in UTC, and the hours the place it was taken is ahead
                val taken = runCatching {
                    val ahead = b.optJSONArray("localOffsetHours")?.optDouble(j)?.takeIf { !it.isNaN() } ?: 0.0
                    utc(b.getJSONArray("fileCreatedAt").getString(j)).plusSeconds((ahead * 3600).toLong()).atOffset(java.time.ZoneOffset.UTC).toLocalDate().toString()
                }.getOrDefault("")
                found += Triple(ids.getString(j), added, taken)
            }
        }
        return found.sortedByDescending { it.second }.take(n).map { it.first to it.third }
    }

    // a time as the timeline gives it: in UTC, without saying so ("2026-01-20T15:24:40.737055"), or with an offset
    private fun utc(t: String): java.time.Instant = runCatching { java.time.OffsetDateTime.parse(t).toInstant() }
        .getOrElse { java.time.LocalDateTime.parse(t).toInstant(java.time.ZoneOffset.UTC) }

    // where the asset is in an external library ("" for those that aren't, as in memories)
    fun originalPath(assetId: String): String = JSONObject(call("GET", "/assets/$assetId")).let { if (it.has("libraryId") && it.isNull("libraryId")) "" else it.optString("originalPath") }

    // Immich's "on this day" memories shown on the day, those of other kinds (birthdays) left out
    fun memories(day: java.time.LocalDate): List<ImmichMemory> {
        val a = JSONArray(call("GET", "/memories?for=$day&type=on_this_day"))
        return List(a.length()) { a.getJSONObject(it) }.filter { it.optString("type") == "on_this_day" }.map { m ->
            val assets = m.getJSONArray("assets").let { x -> List(x.length()) { x.getJSONObject(it) } }
            ImmichMemory(m.getString("id"), m.getJSONObject("data").optInt("year"), assets.map { it.getString("id") to if (it.has("libraryId") && it.isNull("libraryId")) "" else it.optString("originalPath") })
        }
    }

    // the asset's preview image (a JPEG about 1440 pixels on its long side), with the edits made in Immich where the server knows them
    fun preview(assetId: String): ByteArray = runCatching { request("GET", "/assets/$assetId/thumbnail?size=preview&edited=true", timeout = 15_000, accept = "image/*") }
        .getOrElse { if (it.message.orEmpty().startsWith("Immich answered 400")) request("GET", "/assets/$assetId/thumbnail?size=preview", timeout = 15_000, accept = "image/*") else throw it }

    // The server's version, and the newest release Immich's own version check found (needs server.versionCheck), or null when there is none
    // or it may not be read: as "3.4.1", without the v
    fun version(): String = JSONObject(call("GET", "/server/version")).let { "${it.getInt("major")}.${it.getInt("minor")}.${it.getInt("patch")}" }
    fun release(): String? = runCatching { JSONObject(call("GET", "/server/version-check")).optString("releaseVersion").removePrefix("v").ifEmpty { null } }.getOrNull()

    // the albums the user may see, their own and those shared with them
    fun albums(): List<ImmichAlbum> = JSONArray(call("GET", "/albums")).let { a -> List(a.length()) { a.getJSONObject(it) } }.map { o ->
        // the owner: first among the album's users on newer servers, its own field on older ones
        val owner = o.optString("ownerId").ifEmpty { o.optJSONArray("albumUsers")?.optJSONObject(0)?.optJSONObject("user")?.optString("id").orEmpty() }
        ImmichAlbum(o.getString("id"), o.optString("albumName"), o.optString("description").takeIf { !o.isNull("description") }.orEmpty(), owner)
    }

    // the album's photos, all pages of them
    fun albumAssets(albumId: String): List<AlbumAsset> {
        val all = mutableListOf<AlbumAsset>()
        var page = 1
        while (true) {
            val assets = JSONObject(call("POST", "/search/metadata", JSONObject().put("albumIds", JSONArray().put(albumId)).put("page", page).put("size", 1000))).getJSONObject("assets")
            val items = assets.getJSONArray("items")
            for (i in 0 until items.length()) items.getJSONObject(i).let { all += AlbumAsset(it.getString("id"), it.optString("originalFileName"), it.optString("fileCreatedAt")) }
            if (assets.isNull("nextPage") || items.length() == 0) return all
            page++
        }
    }

    fun createAlbum(name: String, description: String, assetIds: Collection<String>): String =
        JSONObject(call("POST", "/albums", JSONObject().put("albumName", name).put("description", description).put("assetIds", JSONArray(assetIds)))).getString("id")

    fun renameAlbum(albumId: String, name: String, description: String) = call("PATCH", "/albums/$albumId", JSONObject().put("albumName", name).put("description", description))

    fun deleteAlbum(albumId: String) = call("DELETE", "/albums/$albumId")

    // in chunks, so a big folder doesn't make a request too big
    fun addToAlbum(albumId: String, assetIds: Collection<String>) = assetIds.chunked(1000).forEach { call("PUT", "/albums/$albumId/assets", JSONObject().put("ids", JSONArray(it))) }
    fun removeFromAlbum(albumId: String, assetIds: Collection<String>) = assetIds.chunked(1000).forEach { call("DELETE", "/albums/$albumId/assets", JSONObject().put("ids", JSONArray(it))) }

    // The asset taken at the time or right after it, else the last one before it; null when there is none
    fun nearest(time: java.time.Instant) = search(JSONObject().put("takenAfter", time.toString()).put("order", "asc").put("size", 1)).firstOrNull()
        ?: search(JSONObject().put("takenBefore", time.toString()).put("order", "desc").put("size", 1)).firstOrNull()

    // The photo itself, if Immich has it: of that name (in any case) and taken within a day of the time (its time zone may be read
    // otherwise), the one taken closest to it
    fun find(name: String, time: java.time.Instant) = search(JSONObject().put("originalFileName", name).put("takenAfter", time.minus(java.time.Duration.ofDays(1)).toString()).put("takenBefore", time.plus(java.time.Duration.ofDays(1)).toString()).put("size", 100))
        .filter { it.second.equals(name, ignoreCase = true) }.minByOrNull { it.third?.let { t -> java.time.Duration.between(t, time).abs() } ?: java.time.Duration.ofDays(2) }

    companion object {
        // what the memories widget needs: the memories and their previews, and whose key it is
        val MEMORIES = listOf("memory.read", "asset.view", "user.read")
        // what the widget needs to show the photos added last instead: searching them and their previews, and whose key it is
        val RECENT = listOf("asset.read", "asset.view", "user.read")
        // the timeline by the date added, as the web app's "Recently added": the user's own photos, stacks as one
        private const val ADDED = "visibility=timeline&withStacked=true&orderBy=createdAt&order=desc"
        // what keeping albums for the folders needs: the assets with their paths, the albums and their photos, and whose key it is
        val ALBUMS = listOf("asset.read", "user.read", "album.read", "album.create", "album.update", "album.delete", "albumAsset.create", "albumAsset.delete")

        // the web app's timeline, scrolled to the asset
        fun timelineUrl(url: String, assetId: String) = web(url) + "/photos?at=" + Uri.encode(assetId)

        // the web app's search for photos similar to the asset (its smart search, which needs machine learning on the server)
        fun similarUrl(url: String, assetId: String) = web(url) + "/search?query=" + Uri.encode(JSONObject().put("queryAssetId", assetId).toString())

        // the web app's archive, and an asset in it
        fun archiveUrl(url: String, assetId: String? = null) = web(url) + "/archive" + assetId?.let { "/photos/" + Uri.encode(it) }.orEmpty()

        private fun web(url: String) = url.trim().trimEnd('/').removeSuffix("/api")

        fun from(prefs: Prefs, key: ImmichKey): Immich? {
            val url = prefs.immichUrl?.takeIf { it.isNotBlank() } ?: return null
            return Secret.decrypt(key.key)?.let { Immich(url, it) }
        }
    }
}
