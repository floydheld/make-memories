package io.github.floydheld.makememories

import android.content.Intent
import android.net.Uri
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

// The gallery's Immich buttons: the photo shown in Immich's timeline in the browser, or the photos similar to it (see open). notify shows a
// short message, as the gallery does.
class ImmichSearch(private val activity: AppCompatActivity, private val notify: (String) -> Unit) {
    private val prefs = Prefs(activity)

    // Immich in the browser: its timeline at the photo itself when Immich has it already, else at the one taken then or right after (else the
    // last one before), or the photos similar to it (similar; see similar). It is the Immich of the person
    // chosen the first time (or when a button is held): the API keys that may search the assets are checked (they also need to read whose
    // they are), and the people they belong to offered, as the one signed in to Immich in the browser should be the one searched for.
    fun open(m: Media, similar: Boolean, choose: Boolean = false) = activity.lifecycleScope.launch {
        val url = prefs.immichUrl?.takeIf { it.isNotBlank() } ?: return@launch notify("Set Immich's address in settings first")
        val keys = prefs.immichKeys
        if (keys.isEmpty()) return@launch notify("Add an Immich API key in settings first")
        val key = keys.firstOrNull { it.userId != null && it.userId == prefs.immichTimeline }.takeUnless { choose } ?: run {
            val found = busy(activity, "Checking the API keys…") { keys.distinctBy { it.userId ?: it.key }.map { k -> k to runCatching { Immich.from(prefs, k)?.reader() } } }
            // with the user it belongs to as Immich says now
            val readers = found.mapNotNull { (k, r) -> r.getOrNull()?.let { (name, user) -> k.copy(name = name, userId = user) to name } }.distinctBy { it.first.userId }
            if (readers.isEmpty()) {
                val failed = found.firstNotNullOfOrNull { it.second.exceptionOrNull() }
                return@launch if (failed != null) showError(activity, "Couldn't reach Immich", failed) else notify("No API key may read photos and its user (asset.read, user.read)")
            }
            val message = (if (readers.size == 1) "Found one API key that may read photos and its user (asset.read, user.read)." else "Found ${readers.size} API keys that may read photos and their user (asset.read, user.read).") +
                " Their photos are searched, for the browser signed in as them. Hold the button to choose again." +
                found.count { it.second.getOrNull() == null }.let { n -> if (n == 0) "" else " $n ${if (n == 1) "key" else "keys"} may not, or couldn't be checked." }
            val pick = chooseOne(activity, "Whose Immich?", readers.map { it.second }, message = message) ?: return@launch
            readers[pick].first.also { prefs.immichTimeline = it.userId }
        }
        val api = Immich.from(prefs, key) ?: return@launch notify("The API key for ${key.name} needs to be entered again in settings")
        val date = (m.meta ?: busy(activity, "Reading ${m.name}") { runCatching { Storage.readMeta(m) }.getOrNull() })?.date ?: return@launch notify("${m.name} has no date")
        val time = date.atZone(java.time.ZoneId.systemDefault()).toInstant()
        val found = busy(activity, "Looking in Immich…") { runCatching { api.find(m.name, time) to if (similar) null else api.nearest(time) } }
            .getOrElse { return@launch showError(activity, "Couldn't reach Immich", it) }
        val asset = if (similar) found.first?.first ?: similar(m, time, api, key) ?: return@launch
            else (found.first ?: found.second)?.first ?: return@launch notify("${key.name} has no photos in Immich")
        browse(if (similar) Immich.similarUrl(url, asset) else Immich.timelineUrl(url, asset))
    }

    private fun browse(url: String) = runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }.onFailure { notify("No browser to open Immich in") }.isSuccess

    // Immich only finds photos similar to one it has: one it hasn't is uploaded (archived, out of the timeline), and once its machine learning
    // has read it, it is the one searched with. The uploads stay in Immich's archive, and are listed in settings to delete them there (this
    // app may not). One uploaded before is searched with again, as Immich tells by its checksum, as is one of the person's own found that way.
    // Null when that didn't work, and why was shown.
    private suspend fun similar(m: Media, time: java.time.Instant, api: Immich, key: ImmichKey): String? {
        val user = key.userId ?: return null
        val permissions = busy(activity, "Looking in Immich…") { runCatching { api.permissions().second } }.getOrElse { showError(activity, "Couldn't reach Immich", it); return null }
        if (!api.may(permissions, "asset.upload")) {
            ask(activity, "${m.name} isn't in Immich", "To find photos similar to it, it is uploaded to Immich's archive for the search. The API key for ${key.name} may not do that: it needs asset.upload.", "OK")
            return null
        }
        val (id, there) = busy(activity, "Uploading ${m.name} to Immich") { runCatching { api.upload(m.name, Storage.size(m.path), Storage.open(m.path), time) } }.getOrElse { showError(activity, "Couldn't upload ${m.name}", it); return null }
        val uploads = prefs.immichUploads
        if (there && uploads.none { it.asset == id }) return id
        if (!there) prefs.immichUploads = uploads + ImmichUpload(user, id, m.name, System.currentTimeMillis())
        // as long as its queues take, up to two minutes
        val read = busy(activity, "Immich is reading ${m.name}…") {
            runCatching {
                val until = System.currentTimeMillis() + 120_000
                while (!api.hasEmbedding(id) && System.currentTimeMillis() < until) Thread.sleep(2000)
                api.hasEmbedding(id)
            }
        }
        if (read.getOrNull() != true) {
            read.exceptionOrNull()?.let { showError(activity, "Immich couldn't search with ${m.name}", it) }
                ?: ask(activity, "Immich hasn't read ${m.name} yet", "Its machine learning may be busy with other photos; try again later. The upload is in Immich's archive, listed in settings.", "OK")
            return null
        }
        return id
    }
}
