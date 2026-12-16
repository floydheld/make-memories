package io.github.floydheld.makememories

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

data class Server(val host: String, val share: String, val user: String, val password: String) {
    val root get() = "smb://$host/$share"
}

// A photo marked in the gallery: for moving into the folder to, or for deletion when to is null. Nothing happens to it until the mark is applied
// (see Shovel).
data class Mark(val path: String, val to: String?)

// A photo uploaded to Immich, archived, only to search for similar ones: whose Immich (user id), its asset id, file name, and when (ms)
data class ImmichUpload(val user: String, val asset: String, val name: String, val at: Long)

// Settings and the marks, kept in shared preferences
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences(AppTheme.PREFS, Context.MODE_PRIVATE)

    var sources: List<String>
        get() = readList("sources")
        set(v) = writeList("sources", v)

    // the marked photos, in the order they were marked
    var marks: List<Mark>
        // the first versions kept only those marked for deletion
        get() = if (sp.contains("marks")) parsed("marks", sp.getString("marks", "[]")!!) { raw -> JSONArray(raw).let { a -> List(a.length()) { a.getJSONObject(it).let { o -> Mark(o.getString("path"), o.optString("to").takeIf { t -> t.isNotEmpty() }) } } } } else readList("trash").map { Mark(it, null) }
        private set(v) = sp.edit {
            remove("trash")
            putString("marks", JSONArray(v.map { m -> JSONObject().put("path", m.path).apply { m.to?.let { put("to", it) } } }).toString())
        }

    // Changes the marks: one change at a time, as the job applying them (see ApplyMarks) drops each one done while the gallery may mark more
    fun updateMarks(change: (List<Mark>) -> List<Mark>) = synchronized(MARKS) { marks = change(marks) }

    // How many photos and videos each source holds, by the year in their names (0: none there), as last read in full and since kept up with
    // what the app moves and deletes (see Storage.recount): for the start screen, which reads a share in full only over a fast connection,
    // and for its years (see yearsOff)
    var counts: Map<String, Map<Int, Pair<Int, Int>>>
        get() = parsed("yearCounts", sp.getString("yearCounts", "{}")!!) { raw -> JSONObject(raw).let { o -> o.keys().asSequence().associateWith { src -> o.getJSONObject(src).let { y -> y.keys().asSequence().associate { it.toInt() to y.getJSONArray(it).let { a -> a.getInt(0) to a.getInt(1) } } } } } }
        set(v) = sp.edit {
            remove("counts")
            putString("yearCounts", JSONObject(v.mapValues { (_, years) -> JSONObject(years.entries.associate { (y, c) -> "$y" to JSONArray(listOf(c.first, c.second)) }) }).toString())
        }

    // The years switched off on the start screen: the gallery leaves out the photos and videos with such a year in their names (see
    // MainActivity.hiddenYears). Years not known before are on.
    var yearsOff: Set<Int>
        get() = readList("yearsOff").mapNotNull { it.toIntOrNull() }.toSet()
        set(v) = writeList("yearsOff", v.sorted().map { "$it" })

    // whether the gallery shows the photos marked for deletion, and those marked for moving, with the mark on them
    var showDeleted: Boolean
        get() = sp.getBoolean("showDeleted", true)
        set(v) = sp.edit { putBoolean("showDeleted", v) }

    var showMoved: Boolean
        get() = sp.getBoolean("showMoved", true)
        set(v) = sp.edit { putBoolean("showMoved", v) }

    // SMB logins; password is encrypted with Secret
    var servers: List<Server>
        get() = parsed("servers", sp.getString("servers", "[]")!!) { raw -> JSONArray(raw).let { a -> List(a.length()) { a.getJSONObject(it).let { o -> Server(o.getString("host"), o.getString("share"), o.getString("user"), o.getString("password")) } } } }
        set(v) = sp.edit { putString("servers", JSONArray(v.map { JSONObject().put("host", it.host).put("share", it.share).put("user", it.user).put("password", it.password) }).toString()) }

    // named folders photos get sorted into: name to path
    var destinations: List<Pair<String, String>>
        get() = parsed("destinations", sp.getString("destinations", "[]")!!) { raw -> JSONArray(raw).let { a -> List(a.length()) { a.getJSONObject(it).let { o -> o.getString("name") to o.getString("path") } } } }
        set(v) = sp.edit { putString("destinations", JSONArray(v.map { JSONObject().put("name", it.first).put("path", it.second) }).toString()) }

    // destination folders photos were last moved to and when (ms), most recent first; the move window shows those without a date of their own
    // (as many of them as fit on the screen). Every folder used, each once: the gallery's button for the last one
    // lists all the others. Read once for as long as it stays as it is, as the gallery asks for it on every photo.
    var history: List<Pair<String, Long>>
        // the first versions kept only the folders: those count as used now
        get() = if (sp.contains("recent")) sp.getString("recent", "[]")!!.let { raw ->
                parsed("recent", raw) { JSONArray(it).let { a -> List(a.length()) { a.getJSONArray(it).let { e -> e.getString(0) to e.getLong(1) } } } }
            }
            else System.currentTimeMillis().let { now -> readList("history").map { it to now } }
        set(v) = sp.edit {
            remove("history")
            putString("recent", JSONArray(v.distinctBy { it.first }.map { JSONArray().put(it.first).put(it.second) }).toString())
        }

    var lastRoot: String?
        get() = sp.getString("lastRoot", null)
        set(v) = sp.edit { putString("lastRoot", v) }

    var immichUrl: String?
        get() = sp.getString("immichUrl", null)
        set(v) = sp.edit { putString("immichUrl", v) }

    // the single key the first versions kept, encrypted with Secret; checked and moved to immichKeys when the Immich screen opens
    var immichKey: String?
        get() = sp.getString("immichKey", null)
        set(v) = sp.edit { if (v == null) remove("immichKey") else putString("immichKey", v) }

    // an API key per person
    var immichKeys: List<ImmichKey>
        get() = parsed("immichKeys", sp.getString("immichKeys", "[]")!!) { raw -> JSONArray(raw).let { a -> List(a.length()) { keyOf(a.getJSONObject(it)) } } }
        set(v) = sp.edit { putString("immichKeys", JSONArray(v.map(::keyJson)).toString()) }
    private fun keyOf(o: JSONObject) = ImmichKey(o.getString("key"), o.getString("name"), o.optString("userId").ifEmpty { null }, o.getBoolean("rescan"), o.getBoolean("describe"), o.optBoolean("memories"), o.optBoolean("albums"), o.optJSONArray("permissions")?.let { p -> List(p.length()) { p.getString(it) } }.orEmpty())
    private fun keyJson(k: ImmichKey) = JSONObject().put("key", k.key).put("name", k.name).put("userId", k.userId ?: "").put("rescan", k.rescan).put("describe", k.describe).put("memories", k.memories).put("albums", k.albums).put("permissions", JSONArray(k.permissions))

    // What the sync with Immich does (see ImmichSync), each switched on or off in the Immich settings: rescanning the libraries, setting the
    // descriptions, keeping an album for each event folder (as the switch for the albums was called before), and listing the photos added
    // last for the widget
    var syncRescan: Boolean
        get() = sp.getBoolean("syncRescan", true)
        set(v) = sp.edit { putBoolean("syncRescan", v) }
    var syncDescribe: Boolean
        get() = sp.getBoolean("syncDescribe", true)
        set(v) = sp.edit { putBoolean("syncDescribe", v) }
    var syncAlbums: Boolean
        get() = sp.getBoolean("immichAlbums", false)
        set(v) = sp.edit { putBoolean("immichAlbums", v) }
    var syncRecent: Boolean
        get() = sp.getBoolean("syncRecent", true)
        set(v) = sp.edit { putBoolean("syncRecent", v) }
    // the people (user ids) a step of the sync is not done for (see ImmichSync.people): a key added later is done for until switched off
    fun syncSkip(step: String): Set<String> = readList("syncSkip$step").toSet()
    fun setSyncSkip(step: String, users: Set<String>) = writeList("syncSkip$step", users.toList())
    // how the last sync went: when it ended, and each step's outcome (see ImmichSync.last)
    var syncLast: String?
        get() = sp.getString("syncLast", null)
        set(v) = sp.edit { putString("syncLast", v) }

    // whose Immich timeline the gallery's Immich button opens: their user id
    var immichTimeline: String?
        get() = sp.getString("immichTimeline", null)
        set(v) = sp.edit { if (v == null) remove("immichTimeline") else putString("immichTimeline", v) }

    // the photos uploaded to Immich only to search for similar ones (see MainActivity.similar), for deleting them there (see SettingsActivity)
    var immichUploads: List<ImmichUpload>
        get() = parsed("immichUploads", sp.getString("immichUploads", "[]")!!) { raw -> JSONArray(raw).let { a -> List(a.length()) { a.getJSONObject(it).let { o -> ImmichUpload(o.getString("user"), o.getString("asset"), o.optString("name"), o.optLong("at")) } } } }
        set(v) = sp.edit { putString("immichUploads", JSONArray(v.map { JSONObject().put("user", it.user).put("asset", it.asset).put("name", it.name).put("at", it.at) }).toString()) }

    // camera model -> name used in Immich descriptions
    var cameraAliases: Map<String, String>
        get() = sp.getString("cameraAliases", null)?.let { parsed("cameraAliases", it, ::readMap) } ?: DEFAULT_CAMERA_ALIASES
        set(v) = sp.edit { putString("cameraAliases", JSONObject(v).toString()) }

    // camera models found in Immich without an alias: model -> make
    var unknownCameras: Map<String, String>
        get() = parsed("unknownCameras", sp.getString("unknownCameras", "{}")!!, ::readMap)
        set(v) = sp.edit { putString("unknownCameras", JSONObject(v).toString()) }

    var theme: String?
        get() = sp.getString(AppTheme.KEY, null)
        set(v) = sp.edit { putString(AppTheme.KEY, v) }

    // folders offered below the move window's buttons: a name, where <year> stands for the year chosen there, and the destination it is in
    var shortcuts: List<Pair<String, String>>
        // the first version kept only the names: those go into the first destination
        get() = if (sp.contains("shortcuts")) parsed("shortcuts", sp.getString("shortcuts", "[]")!!) { raw -> JSONArray(raw).let { a -> List(a.length()) { i -> a.optJSONObject(i)?.let { o -> o.getString("name") to o.getString("destination") } ?: (a.getString(i) to destinations.firstOrNull()?.second.orEmpty()) } } }
            else emptyList()
        set(v) = sp.edit { putString("shortcuts", JSONArray(v.map { JSONObject().put("name", it.first).put("destination", it.second) }).toString()) }

    // photos per second while a side is held in the gallery
    var browseSpeed: Int
        get() = sp.getInt("browseSpeed", 5)
        set(v) = sp.edit { putInt("browseSpeed", v) }

    // how many times faster than normal a video winds while a side is held
    var videoSpeed: Int
        get() = sp.getInt("videoSpeed", 8)
        set(v) = sp.edit { putInt("videoSpeed", v) }

    // RAW files, sidecars and the like with the same name go along when a photo is moved, renamed or deleted; looking for them takes a trip to
    // the folder each time
    var relatedFiles: Boolean
        get() = sp.getBoolean("relatedFiles", true)
        set(v) = sp.edit { putBoolean("relatedFiles", v) }

    // the app picked with "Always" for editing photos and for videos (see MainActivity.edit): "action|package/activity|label", or null to ask
    var photoEditor: String?
        get() = sp.getString("photoEditor", null)
        set(v) = sp.edit { putString("photoEditor", v) }

    var videoEditor: String?
        get() = sp.getString("videoEditor", null)
        set(v) = sp.edit { putString("videoEditor", v) }

    // the levels of the place line shown (see PLACE_LEVELS)
    var placeLevels: Set<String>
        // the nearest town with distance and direction, which was a level of its own, is the town now
        get() = readList("placeLevels").map { if (it == "near") "town" else it }.toSet().takeIf { sp.contains("placeLevels") } ?: setOf("town", "feature")
        set(v) {
            writeList("placeLevels", PLACE_LEVELS.map { it.first }.filter { it in v })
            Places.levels = v
        }

    // Settings that are gone, dropped, as they would come along in exported settings: the app icon that could be chosen once, the accent color
    // from the photo, how long folders without a date stayed among the recent ones (they stay for good now). The shortcuts were "<year> misto"
    // and "<year> kids" in the first destination as long as none were set: those who had a destination then keep them, now that there are
    // none unless set.
    fun dropRetired() = sp.edit {
        remove("appIcon")
        remove("photoAccent")
        remove("recentDays")
        if (!sp.contains("shortcuts")) destinations.firstOrNull()?.let { (_, path) -> putString("shortcuts", JSONArray(listOf("<year> misto", "<year> kids").map { JSONObject().put("name", it).put("destination", path) }).toString()) }
    }

    // what the screen turns with (see MainActivity.applyTurn): "phone", as the phone is held; "left" or "right", as the phone is held lying on
    // that cheek
    var turnWith: String
        // "photo", turning only for a landscape photo, is gone
        get() = sp.getString("turnWith", "phone")!!.let { if (it == "photo") "phone" else it }
        set(v) = sp.edit { putString("turnWith", v) }

    // the line along the middle of the photo's top edge, telling which side is up (see MainActivity.placeLip)
    var showLip: Boolean
        get() = sp.getBoolean("showLip", true)
        set(v) = sp.edit { putBoolean("showLip", v) }

    // whether the tour was shown (see TourActivity), and the language it was read in last ("en", "es", "de", "fr"; null: not chosen yet).
    // This phone's own: not in a backup file, and kept when one is imported (see TOUR_KEYS).
    var tourSeen: Boolean
        get() = sp.getBoolean("tourSeen", false)
        set(v) = sp.edit { putBoolean("tourSeen", v) }

    var tourLanguage: String?
        get() = sp.getString("tourLanguage", null)
        set(v) = sp.edit { putString("tourLanguage", v) }

    // The SMB passwords and the Immich API keys in plain text, for a backup file, which seals them with a password of its own (see Secret.seal)
    fun secrets(): String = JSONObject()
        .put("servers", JSONArray(servers.mapNotNull { s -> Secret.decrypt(s.password)?.let { JSONObject().put("host", s.host).put("share", s.share).put("password", it) } }))
        .put("immichKeys", JSONArray(immichKeys.mapNotNull { k -> Secret.decrypt(k.key)?.let { keyJson(k.copy(key = it)) } })).toString()

    // What secrets gave, after importing the settings of the same file: the passwords to their shares, the API keys, each encrypted for this phone
    fun restoreSecrets(json: String) {
        val o = JSONObject(json)
        val passwords = o.getJSONArray("servers").let { a -> List(a.length()) { a.getJSONObject(it) } }.associate { "${it.getString("host")}/${it.getString("share")}".lowercase() to it.getString("password") }
        servers = servers.map { s -> passwords["${s.host}/${s.share}".lowercase()]?.let { s.copy(password = Secret.encrypt(it)) } ?: s }
        immichKeys = o.getJSONArray("immichKeys").let { a -> List(a.length()) { keyOf(a.getJSONObject(it)) } }.map { it.copy(key = Secret.encrypt(it.key)) }
    }

    // All settings as JSON for a backup file. The SMB passwords and the Immich API keys only sealed with the file's own password, when one was
    // given (sealed, see secrets): their encryption key here never leaves this phone.
    fun export(sealed: JSONObject? = null): String {
        val o = JSONObject().put("app", "make memories").put("version", 1)
        if (sealed != null) o.put("secrets", sealed)
        // in the order of the settings screen, then the rest
        val all = sp.all
        val order = listOf("servers", "sources", "destinations", "shortcuts", "browseSpeed", "videoSpeed", "relatedFiles", AppTheme.KEY, "showLip", "immichUrl", "syncRescan", "syncDescribe", "immichAlbums", "syncRecent", "cameraAliases", "unknownCameras", "lastRoot", "recent", "marks")
        for (k in order.filter { it in all } + (all.keys - order.toSet())) {
            val v = all[k]
            when {
                // the counts are only kept for the start screen, and are found again
                k == "immichKey" || k == "immichKeys" || k == "immichUploads" || k == "immichAlbumsLast" || k == "syncLast" || k == "counts" || k == "yearCounts" || k in TOUR_KEYS -> {}
                k == "servers" -> o.put(k, JSONArray(servers.map { JSONObject().put("host", it.host).put("share", it.share).put("user", it.user) }))
                v is Boolean || v is Int -> o.put(k, v)
                // lists and maps are stored as JSON text; in the file they are plain JSON, readable and editable
                v is String -> o.put(k, if (v.startsWith("[") || v.startsWith("{")) runCatching { JSONTokener(v).nextValue() }.getOrDefault(v) else v)
            }
        }
        return o.toString(2)
    }

    // Takes over the settings from a backup file. SMB passwords and the Immich API keys come after, if the file has them (see restoreSecrets).
    fun import(json: String) {
        val o = JSONObject(json)
        require(o.optString("app") == "make memories") { "this is not a make memories settings file" }
        val tour = sp.all.filterKeys { it in TOUR_KEYS }
        sp.edit {
            // replaces: what isn't in the file goes, but for what is this phone's own
            clear()
            for ((k, v) in tour) if (v is Boolean) putBoolean(k, v) else if (v is String) putString(k, v)
            for (k in o.keys()) when (k) {
                // the sealed passwords and keys are restored on their own (see restoreSecrets)
                "app", "version", "secrets", in TOUR_KEYS -> {}
                "servers" -> putString(k, JSONArray(o.getJSONArray(k).let { a -> List(a.length()) { a.getJSONObject(it).put("password", "") } }).toString())
                else -> when (val v = o.get(k)) {
                    is Boolean -> putBoolean(k, v)
                    is Int -> putInt(k, v)
                    else -> putString(k, v.toString())
                }
            }
        }
    }

    // a folder photos are marked to go to, as people read it: by its destination's name and the folders below it ("Family/2024/2024.05.01 Rome"),
    // without the server and share
    fun destinationLabel(to: String) = destinations.filter { to.startsWith(it.second + "/") }.maxByOrNull { it.second.length }?.let { it.first + to.removePrefix(it.second) } ?: displayPath(to)

    private fun readMap(json: String) = JSONObject(json).let { o -> o.keys().asSequence().associateWithTo(LinkedHashMap()) { o.getString(it) } }
    private fun readList(key: String) = parsed("list $key", sp.getString(key, "[]")!!) { raw -> JSONArray(raw).let { a -> List(a.length()) { a.getString(it) } } }
    private fun writeList(key: String, v: List<String>) = sp.edit { putString(key, JSONArray(v).toString()) }

    // What was read of a setting kept as JSON text, for as long as that text stays the same: the lists are asked for often, by every Prefs
    // made (see read). Not to be changed by those who get it.
    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> parsed(key: String, raw: String, parse: (String) -> T): T =
        read[key]?.takeIf { it.first == raw }?.second as T? ?: parse(raw).also { read[key] = raw to it }

    companion object {
        // see updateMarks
        private val MARKS = Any()
        // see tourSeen
        private val TOUR_KEYS = setOf("tourSeen", "tourLanguage")
        // see parsed
        private val read = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Any>>()
    }
}
