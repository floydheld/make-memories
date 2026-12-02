package io.github.floydheld.makememories

// An Immich album for each folder in a year folder ("…/2024/2024.05.01 Rome", its subfolders included) of an external library, named like the folder. Its description
// marks it (see mark) with the folder's path, so it is kept in sync: photos added and removed with the folder, renamed along with the folder
// (the album whose folder is gone goes to the new folder holding most of its photos, by their names and dates), deleted when the folder is
// gone. Albums without the mark are never touched; photos added to a marked one by hand are taken out again. A step of the sync with Immich
// (see ImmichSync), for each key that may (see ImmichKey.albums), on its user's own photos only; never by itself.
object Albums {
    // counts: created, renamed, changed, deleted; stopped: whether the sync was stopped, to end at the next step
    suspend fun sync(api: Immich, user: String, counts: IntArray, stopped: () -> Boolean, status: suspend (String) -> Unit) {
        // the folders and their photos, from all of the user's photos
        val folders = HashMap<String, MutableList<AlbumAsset>>()
        var page = 1
        var seen = 0
        while (!stopped()) {
            status("reading photos ($seen)")
            val (items, more) = api.page(page, 1000, withExif = false)
            for (i in 0 until items.length()) {
                val a = items.getJSONObject(i)
                seen++
                // only the external libraries' files: those the phone app uploads are kept in folders by date too, but aren't events
                if (a.optString("ownerId") != user || (a.has("libraryId") && a.isNull("libraryId")) || a.optBoolean("isOffline") || a.optBoolean("isTrashed")) continue
                val folder = folderOf(a.optString("originalPath")) ?: continue
                folders.getOrPut(folder) { mutableListOf() } += AlbumAsset(a.getString("id"), a.optString("originalFileName"), a.optString("fileCreatedAt"))
            }
            if (!more) break
            page++
        }
        if (stopped()) return
        status("reading albums")
        // the marked albums by their folder; another one with the same folder (made twice somehow) counts as gone
        val marked = api.albums().filter { it.owner == user }.mapNotNull { a -> folderIn(a.description)?.let { it to a } }
        val albums = HashMap<String, ImmichAlbum>()
        val extra = mutableListOf<ImmichAlbum>()
        for ((folder, album) in marked) if (folder in folders && folder !in albums) albums[folder] = album else extra += album
        // what is in an album, read once
        val contents = HashMap<String, List<AlbumAsset>>()
        fun contentOf(album: ImmichAlbum) = contents.getOrPut(album.id) { api.albumAssets(album.id) }
        fun photo(a: AlbumAsset) = a.name.lowercase() + "|" + a.taken

        // albums whose folder is gone: renamed with it, else deleted
        val fresh = folders.keys.filterTo(HashSet()) { it !in albums }
        for (album in extra) {
            if (stopped()) return
            status("checking \"${album.name}\"")
            val had = contentOf(album).mapTo(HashSet(), ::photo)
            val best = fresh.map { f -> f to folders.getValue(f).count { photo(it) in had } }.maxByOrNull { it.second }
            if (best != null && best.second > 0 && best.second * 2 >= had.size) {
                fresh -= best.first
                api.renameAlbum(album.id, nameOf(best.first), mark(best.first))
                albums[best.first] = album.copy(name = nameOf(best.first))
                counts[1]++
            } else {
                api.deleteAlbum(album.id)
                counts[3]++
            }
        }

        // each folder's album made, or its photos and name brought up to date
        for ((folder, photos) in folders.entries.sortedBy { it.key }) {
            if (stopped()) return
            val ids = photos.mapTo(HashSet()) { it.id }
            val album = albums[folder]
            if (album == null) {
                status("making \"${nameOf(folder)}\"")
                api.createAlbum(nameOf(folder), mark(folder), ids)
                counts[0]++
                continue
            }
            status("checking \"${album.name}\"")
            val has = contentOf(album).mapTo(HashSet()) { it.id }
            val add = ids - has
            val remove = has - ids
            if (add.isNotEmpty()) api.addToAlbum(album.id, add)
            if (remove.isNotEmpty()) api.removeFromAlbum(album.id, remove)
            if (album.name != nameOf(folder)) api.renameAlbum(album.id, nameOf(folder), mark(folder))
            if (add.isNotEmpty() || remove.isNotEmpty() || album.name != nameOf(folder)) counts[2]++
        }
    }

    private const val MARK_START = "Kept in sync with the folder "
    private const val MARK_END = " by make memories"
    private val YEAR = Regex("(19|20)\\d\\d")

    // The folder in a year folder the file is in, by its path in Immich: "/photos/Family/2024/2024.05.01 Rome/day 2/a.jpg" is in
    // "/photos/Family/2024/2024.05.01 Rome". Null for a file right in a year folder, or not in one.
    fun folderOf(path: String): String? {
        val parts = path.split('/')
        // the file itself is last
        val year = (0 until parts.size - 2).firstOrNull { YEAR.matches(parts[it]) } ?: return null
        return parts.subList(0, year + 2).joinToString("/")
    }

    // what an album of the folder is called, and its description, which marks it
    fun nameOf(folder: String) = folder.substringAfterLast('/')
    fun mark(folder: String) = MARK_START + folder + MARK_END

    // the folder a marked album's description names, or null for an album this app doesn't keep
    fun folderIn(description: String) = description.lines().firstOrNull { it.startsWith(MARK_START) && it.endsWith(MARK_END) }
        ?.removePrefix(MARK_START)?.removeSuffix(MARK_END)
}
