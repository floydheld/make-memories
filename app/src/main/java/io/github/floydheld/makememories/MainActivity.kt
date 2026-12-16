package io.github.floydheld.makememories

import android.annotation.SuppressLint
import android.content.Context
import androidx.core.animation.doOnEnd
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.view.animation.LinearInterpolator
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.Interpolator
import android.animation.ValueAnimator
import com.google.android.material.checkbox.MaterialCheckBox
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.content.pm.PackageManager
import android.content.ComponentName
import androidx.core.content.FileProvider
import android.webkit.MimeTypeMap
import android.provider.MediaStore
import android.content.ContentUris
import android.media.MediaScannerConnection
import android.content.DialogInterface
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Picture
import android.graphics.PointF
import android.graphics.Color
import android.graphics.RectF
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ScrollView
import android.view.Gravity
import androidx.appcompat.app.AppCompatDialog
import androidx.appcompat.content.res.AppCompatResources
import android.widget.ImageView
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.text.color
import androidx.core.view.ViewCompat
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipDrawable
import com.google.android.material.chip.ChipGroup
import android.widget.HorizontalScrollView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.CircularProgressIndicator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import androidx.media3.common.MediaItem as PlayerItem

// The photo viewer: one photo or video at a time, in folder/name order. Its video player takes settings media3 may still change.
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class MainActivity : AppCompatActivity(), Turns {
    private lateinit var prefs: Prefs
    private lateinit var screen: View
    // the photo or video, and what lies over it (the previews, the texts and the swipe icon), which may be turned another way
    private lateinit var photoFrame: SidewaysFrame
    private lateinit var overlayFrame: SidewaysFrame
    private lateinit var touchFrame: SidewaysFrame
    private lateinit var infoArea: LinearLayout
    // the mark or the button for the folder used last (see placeMark), and the others pulled out of it (see FolderList)
    private lateinit var firstPill: FolderPill
    private lateinit var folders: FolderList
    // the folder the button marks the photo for, and where it is as seen (see placePeeks; null while it doesn't show as a button)
    private var pillFolder: String? = null
    private var pillAt: RectF? = null
    // the menu button's middle and the ring's radius, as seen (see placePeeks): the list of folders fades out behind it (see FolderList.shade)
    private var ringAt: PointF? = null
    private var ringR = 0f
    // where the folders pulled out of it go as seen: from below the info box down to the screen's bottom edge (above the video bar)
    private var foldersTop = 0f
    private var foldersBottom = 0f
    private lateinit var header: PhotoHeader
    private lateinit var popupFrame: SidewaysFrame
    private lateinit var image: ZoomImageView
    // the video's zoom, as the photo's in ZoomImageView
    private lateinit var videoZoom: ViewZoom
    private lateinit var video: PlayerView
    private lateinit var placeholder: TextView
    private lateinit var loading: CircularProgressIndicator
    // a second pair above the photo, in portrait when there is room there too
    private lateinit var touch: View
    private lateinit var videoBar: View
    private lateinit var playButton: ImageButton
    private lateinit var videoTime: InfoText
    private lateinit var videoSeek: SeekBar
    private lateinit var videoLength: InfoText
    private lateinit var message: TextView
    private lateinit var zoomReset: ImageButton
    private lateinit var fabs: View
    // the menu's buttons, above the button opening it (more)
    private lateinit var more: RingButton
    private lateinit var menu: View
    private lateinit var menuScrim: View
    private lateinit var bottomArea: LinearLayout
    private lateinit var swipeIcon: ImageView
    private lateinit var prevPeek: ImageView
    private lateinit var nextPeek: ImageView
    // the little arrows between them, pointing left to the previous one and right to the next one
    private lateinit var prevArrow: ImageView
    private lateinit var nextArrow: ImageView
    private lateinit var lip: View
    private lateinit var popup: View
    private lateinit var info: PhotoInfo

    private var root: String? = null
    private var items = mutableListOf<Media>()
    private var index = 0
    // the source is still being read: more photos may come at the end of the list
    private var scanning = false
    // the marked photos by path (see Prefs.marks), and those of the source shown that are hidden as their kind is (see visible)
    private var marks = LinkedHashMap<String, Mark>()
    private val hidden = mutableListOf<Media>()
    // decoded photos around the current one
    private val cache = HashMap<Media, Drawable>()
    // the pictures for the previews of the photos before and after, by path (see peekOf): the decoded photo, else the small one inside the file (a video's
    // frame, a photo's EXIF preview) until it is decoded; null where there is none. Those being read are in peeksReading.
    private class Peek(val picture: Drawable?, val full: Boolean)
    private val peeks = HashMap<String, Peek>()
    private val peeksReading = HashSet<String>()
    private val jobs = HashMap<Media, Job>()
    // place names by rounded coordinates; "" while the lookup runs or when nothing was found
    private val io = Dispatchers.IO.limitedParallelism(3)
    private val ui = Handler(Looper.getMainLooper())
    private var player: ExoPlayer? = null
    private val focus by lazy { VideoFocus(this) { player } }
    private var appliedTheme = ""
    private var themeAccent = 0
    // video progress; a second color in multi-color themes, else the accent
    private var themeHighlight = 0
    // -1 or 1 while the left or right side is held: fast browsing on photos, seeking on videos
    private var hold = 0
    private var holdOnVideo = false
    private var pinching = false
    // where the current touch started, and the distance of a swipe in progress up or down (null when the touch is no swipe)
    private var downX = 0f
    private var downY = 0f
    // the touch started on the photo: only then can it become a swipe, so pulling down the notifications doesn't mark a photo for deletion
    private var downOnPhoto = false
    private var swipeBy: Float? = null
    // direction of a quick flick along the swipe: -1 up, 1 down, 0 none
    private var flung = 0
    private var seeking = false
    private var wasPlaying = false
    private var accessDialogShown = false
    private var startScreen: AppCompatDialog? = null
    // A source being read, in name order: what was found so far, and who hears about each new batch. The start screen starts one for each
    // source to count it; the one opened goes on and fills the gallery as it reads, the others stop (see open). fresh: read in full again,
    // whatever was kept of it and however it is reached, as its refresh button asks for.
    private inner class Reading(val source: String, fresh: Boolean = false) {
        val found = ArrayList<Media>()
        // the years in the names of those found (see yearOf), 0 for none
        val years = HashSet<Int>()
        var onFound: ((List<Media>) -> Unit)? = null
        // set when it is no longer wanted; the scan stops at the next folder
        @Volatile var stopped = false
        // While the start screen shows, a share reached over a slow (metered) connection is only counted up to COUNT_LIMIT: then the scan waits
        // (the start screen shows the kept count or ">100") until it is opened (go) or no longer wanted. The phone and shares over Wi-Fi or a
        // cable are read in full, and their counts kept (see Prefs.counts). counted: how many were found so far; enough: done or waiting;
        // waiting: whether it waits right now.
        private val limited = !fresh && Storage.isSmb(source) && getSystemService(ConnectivityManager::class.java).let { it.getNetworkCapabilities(it.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) != true }
        @Volatile private var counted = 0
        @Volatile private var complete = true
        @Volatile var waiting = false
        private val go = java.util.concurrent.CountDownLatch(1)
        val enough = CompletableDeferred<Unit>()
        fun goOn() = go.countDown()
        val result: Deferred<Result<List<Media>>> = lifecycleScope.async(Dispatchers.IO) {
            // the folder being read and how many were found so far, under the spinner while the gallery waits for its first photo
            Progress.listen({ step -> placeholder.post { if (root == source && items.isEmpty()) placeholder.text = "Looking for photos…\n\n$step" } }) {
                runCatching {
                    val deliver = { batch: List<Media> ->
                        counted += batch.size
                        runOnUiThread {
                            found += batch
                            if (years.addAll(batch.map { yearOf(it.path) })) yearsFound?.invoke()
                            onFound?.invoke(batch)
                        }
                    }
                    // as last read in full (see Listings), unless its refresh button was pressed
                    val saved = if (fresh) null else Listings.get(source)
                    if (saved != null) {
                        val all = saved.map(::Media)
                        deliver(all)
                        Storage.keepCount(source, all)
                        return@runCatching all
                    }
                    val all = Storage.scan(source, found = deliver, keepGoing = {
                        if (limited && chosen == null && counted > COUNT_LIMIT && !stopped) {
                            waiting = true
                            enough.complete(Unit)
                            go.await()
                            waiting = false
                        }
                        (!stopped && chosen.let { it == null || it == source }).also { if (!it) complete = false }
                    })
                    if (complete) {
                        Storage.keepCount(source, all)
                        Listings.keep(source, all.map { it.path })
                    }
                    all
                }
            }.also {
                // The batches reach found through runOnUiThread, but coroutines resume on the main thread ahead of what it posted (their
                // messages are asynchronous, passing the layout's sync barriers): who hears the reading is done might miss the last batches,
                // all of a small source, and take it for empty. One more posted after them has run once they are all in.
                CompletableDeferred<Unit>().also { all -> runOnUiThread { all.complete(Unit) } }.await()
                enough.complete(Unit)
            }
        }
    }
    private val readings = java.util.concurrent.ConcurrentHashMap<String, Reading>()

    // stops and forgets the readings of the other sources (all, without keep)
    private fun stopReadings(keep: String? = null) {
        for ((source, reading) in readings) if (source != keep) {
            reading.stopped = true
            reading.goOn()
            readings.remove(source)
        }
    }
    // the source opened from the start screen; null while it shows
    @Volatile private var chosen: String? = null

    private val current get() = items.getOrNull(index)
    private val maxSide by lazy { resources.displayMetrics.let { max(it.widthPixels, it.heightPixels) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        AppTheme.applyTo(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = Prefs(this)
        appliedTheme = prefs.theme.orEmpty()
        marks = prefs.marks.associateByTo(LinkedHashMap()) { it.path }
        themeAccent = TypedValue().also { theme.resolveAttribute(androidx.appcompat.R.attr.colorPrimary, it, true) }.data
        themeHighlight = TypedValue().also { theme.resolveAttribute(R.attr.mmHighlight, it, true) }.data

        screen = findViewById(R.id.root)
        photoFrame = findViewById(R.id.photoFrame)
        overlayFrame = findViewById(R.id.overlayFrame)
        touchFrame = findViewById(R.id.touchFrame)
        infoArea = findViewById(R.id.infoArea)
        popupFrame = findViewById(R.id.popupFrame)
        header = PhotoHeader(findViewById(R.id.infoHeader), hang = true)
        image = findViewById(R.id.image)
        video = findViewById(R.id.video)
        videoZoom = ViewZoom(video)
        placeholder = findViewById(R.id.placeholder)
        loading = findViewById(R.id.loading)
        prevPeek = findViewById(R.id.prevPeek)
        nextPeek = findViewById(R.id.nextPeek)
        prevArrow = findViewById(R.id.prevArrow)
        nextArrow = findViewById(R.id.nextArrow)
        for (p in listOf(prevPeek, nextPeek)) p.clipToOutline = true
        lip = findViewById(R.id.lip)
        touch = findViewById(R.id.touch)
        photoFrame.onTurned = { keepPhotoFree() }
        overlayFrame.onTurned = ::onTurned
        videoBar = findViewById(R.id.videoBar)
        playButton = findViewById(R.id.playButton)
        playButton.setOnClickListener { togglePlay() }
        videoTime = findViewById(R.id.videoTime)
        videoSeek = findViewById(R.id.videoSeek)
        videoLength = findViewById(R.id.videoLength)
        message = findViewById(R.id.message)
        zoomReset = findViewById(R.id.zoomReset)
        fabs = findViewById(R.id.fabs)
        more = findViewById(R.id.moreFab)
        menu = findViewById(R.id.menu)
        menuScrim = findViewById(R.id.menuScrim)
        bottomArea = findViewById(R.id.bottomArea)
        swipeIcon = findViewById(R.id.swipeIcon)
        firstPill = FolderPill(findViewById(R.id.lastFolderTurn))
        folders = FolderList()
        // they sit snug to the photo by their size (see placePeeks): they follow when that changes (the menu opening, the pill showing
        // another folder). Not when only their place changes: placePeeks moves them itself, each frame while zooming.
        for (v in listOf(firstPill.turn, fabs)) v.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob -> if (r - l != or - ol || b - t != ob - ot) placePeeks() }
        // on a photo marked for moving the move window, to change where it goes (as swiping up does); on one marked for deletion nothing
        firstPill.view.setOnClickListener { current?.let { m -> val mark = marks[m.path]; if (mark == null) pillFolder?.let { move(m, it) } else if (mark.to != null) move(m) } }
        firstPill.view.setOnTouchListener(folders::onPillTouch)
        popup = findViewById(R.id.popup)
        info = PhotoInfo(popup)

        // the photo area itself stays clear of the camera cutout
        window.hideStatusBarAndAwake()
        ViewCompat.setOnApplyWindowInsetsListener(screen) { v, insets ->
            val c = insets.edges()
            edgeTop = c.top
            v.setPadding(c.left, c.top, c.right, c.bottom)
            // below the tour's card, while a chapter is tried out (see TryRoom)
            makeRoom()
            insets
        }

        // whenever the info box or the photo area changes size, keep the photo clear of the info box
        infoArea.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> keepPhotoFree() }
        bottomArea.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> keepPhotoFree() }
        (video.parent as View).addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> keepPhotoFree() }
        setupTouch()
        setupVideoBar()
        info.onClose { fadeOut(popup) }
        info.rename.setOnClickListener {
            val m = current ?: return@setOnClickListener
            // the popup stays, and shows the new name once the file is read again
            lifecycleScope.launch { renamePhoto(this@MainActivity, m.path)?.let(::applyRenames) }
        }
        info.date.setOnClickListener {
            val m = current ?: return@setOnClickListener
            lifecycleScope.launch { if (changeTaken(this@MainActivity, m.path, m.meta) != null) reloadMedia(m.path) }
        }
        zoomReset.setOnClickListener { if (current?.isVideo == true) videoZoom.animateReset() else image.animateReset() }
        for (z in listOf<(() -> Unit) -> Unit>({ image.onZoom = it }, { videoZoom.onZoom = it })) z {
            updateZoomButton()
            placePeeks(zooming = true)
        }
        setupMenu()
        onBackPressedDispatcher.addCallback(this) { onBack() }
        updateMenu()
        // made anew (another theme chosen in settings, or Android let go of it meanwhile): back at the source and photo shown before
        resumeSource = savedInstanceState?.getString(STATE_ROOT)
        resumeAt = savedInstanceState?.getString(STATE_AT)
        takeTry(intent)
        // the job carrying out the marks, followed while the app is in front: its progress in the shovel window, which opens when the app comes
        // back while it runs (not the start screen), its outcome once it is done
        androidx.work.WorkManager.getInstance(this).getWorkInfosForUniqueWorkLiveData(ApplyMarks.WORK_NAME).observe(this) { infos ->
            marksJob = infos.lastOrNull()
            if (ApplyMarks.running(marksJob) && shovel == null) openShovel()
            shovel?.showJob(marksJob)
            if (!ApplyMarks.running(marksJob)) applied()
        }
    }

    // the source and photo to go back to after being made anew (see onCreate), until it is open
    private var resumeSource: String? = null
    private var resumeAt: String? = null

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_ROOT, root)
        outState.putString(STATE_AT, current?.path)
    }

    // The menu opens and closes with its button; a tap anywhere else closes it too. Its buttons close it, but for showing or hiding the marked
    // photos, turning the photo and what the screen turns with, which may well be wanted more than once.
    private fun setupMenu() {
        // the button for the folder lies over the menu button and the menu: it hides while the menu is open (see placeMark); the list of
        // folders closes when it opens
        val close = { menu.isVisible = false; menuScrim.isVisible = false; placePeeks() }
        more.setOnClickListener {
            if (menu.isVisible) close()
            else {
                folders.close()
                updateMenu()
                fadeIn(menu)
                menuScrim.isVisible = true
                placePeeks()
            }
        }
        menuScrim.setOnClickListener { close() }
        findViewById<View>(R.id.settingsFab).setOnClickListener {
            close()
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<View>(R.id.shovelFab).setOnClickListener {
            close()
            if (marks.isEmpty()) notify("Nothing is marked") else openShovel()
        }
        findViewById<View>(R.id.infoFab).setOnClickListener {
            close()
            showPopup()
        }
        for ((id, similar) in listOf(R.id.immichFab to false, R.id.similarFab to true)) findViewById<View>(id).apply {
            setOnClickListener {
                close()
                current?.let { immich.open(it, similar) }
            }
            // whose Immich it opens, chosen again
            setOnLongClickListener {
                close()
                current?.let { immich.open(it, similar, choose = true) }
                true
            }
        }
        findViewById<View>(R.id.editFab).setOnClickListener {
            close()
            current?.let(::edit)
        }
        findViewById<View>(R.id.rotateRightFab).setOnClickListener { rotate(90) }
        findViewById<View>(R.id.rotateLeftFab).setOnClickListener { rotate(-90) }
        findViewById<View>(R.id.movedToggle).setOnClickListener {
            prefs.showMoved = !prefs.showMoved
            syncMarks()
        }
        for ((id, with) in listOf(R.id.turnPhone to { "phone" }, R.id.turnCheek to ::cheek)) findViewById<View>(id).setOnClickListener {
            prefs.turnWith = with()
            turnWith = with()
            Tilt.changed(this)
            updateMenu()
            applyTurn()
        }
        findViewById<View>(R.id.deletedToggle).setOnClickListener {
            prefs.showDeleted = !prefs.showDeleted
            syncMarks()
        }
    }

    // The menu as things are: how many are marked of each kind and whether they show, and what can be done with the photo shown
    private fun updateMenu() {
        for ((eye, show) in listOf(R.id.movedEye to prefs.showMoved, R.id.deletedEye to prefs.showDeleted)) findViewById<ImageView>(eye).setImageResource(if (show) R.drawable.ic_eye else R.drawable.ic_eye_off)
        showTallies(findViewById(R.id.shovelFab))
        // the choice of what the screen turns with stands out; lying on a cheek can only be chosen while the phone lies on one of its long
        // edges, which tells the cheek
        val sideways = Tilt.held.let { it == 90 || it == -90 }
        findViewById<View>(R.id.turnCheek).apply {
            isEnabled = sideways
            contentDescription = "Turn with the phone, lying on the ${cheek()} cheek"
        }
        for ((id, chosen) in listOf(R.id.turnPhone to (turnWith == "phone"), R.id.turnCheek to (turnWith != "phone"))) findViewById<ImageView>(id).apply {
            alpha = if (chosen) 1f else if (isEnabled) .45f else .2f
            imageTintList = if (chosen) ColorStateList.valueOf(themeAccent) else null
        }
        val m = current
        for ((id, on) in listOf(R.id.infoFab to (m != null), R.id.immichFab to (m != null), R.id.similarFab to (m != null), R.id.editFab to (m != null), R.id.rotateRightFab to (m != null && Storage.canRotate(m)), R.id.rotateLeftFab to (m != null && Storage.canRotate(m)))) findViewById<View>(id).apply {
            isEnabled = on
            alpha = if (on) 1f else .4f
        }
    }

    // on the marks button (see marks_pill) each count with its kind, only when there are any, the second one apart from the first
    private fun showTallies(pill: View) {
        val deleted = marks.values.count { it.to == null }
        for ((tally, count) in listOf(R.id.movedTally to marks.size - deleted, R.id.deletedTally to deleted)) pill.findViewById<View>(tally).isVisible = count > 0
        pill.findViewById<View>(R.id.deletedTally).updateLayoutParams<ViewGroup.MarginLayoutParams> { marginStart = if (deleted < marks.size) (12 * resources.displayMetrics.density).toInt() else 0 }
        pill.findViewById<TextView>(R.id.movedCount).text = (marks.size - deleted).toString()
        pill.findViewById<TextView>(R.id.deletedCount).text = deleted.toString()
        pill.findViewById<View>(R.id.marksDivider).isVisible = marks.isNotEmpty()
    }

    // whether the gallery shows the photo: always unless it is marked, then as its kind is set to (see Prefs.showDeleted), and when its
    // year is switched on (see hiddenYears)
    private fun visible(path: String) = markShown(path) && yearShown(path)
    private fun markShown(path: String) = marks[path].let { it == null || if (it.to == null) prefs.showDeleted else prefs.showMoved }
    private fun yearShown(path: String) = hiddenYears.isEmpty() || yearOf(path) !in hiddenYears

    // The years in the names of the sources' photos and videos (see yearOf): as last counted (see Prefs.counts), and as found by the
    // readings now
    private fun knownYears(): Set<Int> {
        val sources = prefs.sources
        return (prefs.counts.filterKeys { it in sources }.values.flatMap { it.keys } + readings.values.filter { it.source in sources }.flatMap { it.years }).toSet()
    }

    // The years left out (see Prefs.yearsOff), only when there is more than one (files without a year in their name count as year 0, "???").
    // Set on the start screen and when a source opens, not while browsing it.
    private var hiddenYears: Set<Int> = emptySet()
    private fun updateYears() {
        val known = knownYears()
        hiddenYears = if (known.size >= 2) prefs.yearsOff intersect known else emptySet()
    }
    // the start screen hears about years a reading found that weren't known before
    private var yearsFound: (() -> Unit)? = null

    // what the screen turns with (see Prefs.turnWith), and how the phone is held as gravity tells (0 upright, 90 left side down, -90 right side
    // down), already turned for lying on a cheek; the side a landscape photo was last turned to, so it reads upright
    private var turnWith = "phone"
    private var phoneTurn = 0
    private var lastSide = 90
    private val tilted = { t: Int ->
        phoneTurn = t
        applyTurn()
        // lying on a cheek can be chosen as the phone is held
        updateMenu()
    }

    // The cheek the phone is held for: lying on the left cheek it is held with its left side down, so it reads upright for the eyes; upright,
    // the cheek chosen
    private fun cheek() = when (Tilt.held) {
        90 -> "left"
        -90 -> "right"
        else -> turnWith.takeIf { it != "phone" } ?: "left"
    }

    override fun onStart() {
        super.onStart()
        turnWith = prefs.turnWith
        Tilt.listen(this, tilted)
        // fall back to another decoder when the first one fails (some hardware decoders reject certain files).
        // The emulator's goldfish decoders break during playback, so they are skipped; real phones don't have them.
        val renderers = DefaultRenderersFactory(this).setEnableDecoderFallback(true).setMediaCodecSelector { mime, secure, tunneling ->
            MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling).filterNot { "goldfish" in it.name }
        }
        player = ExoPlayer.Builder(this, renderers).build().also {
            it.repeatMode = Player.REPEAT_MODE_OFF
            // the audio focus is taken while a video plays, for a while only, so other apps' playback pauses and resumes after (see VideoFocus)
            it.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), false)
            it.addListener(object : Player.Listener {
                // the spinner shows while a video buffers, e.g. from a slow share
                override fun onIsPlayingChanged(isPlaying: Boolean) = updatePlayButton()

                override fun onEvents(p: Player, events: Player.Events) {
                    if (events.containsAny(Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED)) focus.update(p)
                }

                override fun onPlaybackStateChanged(state: Int) {
                    updatePlayButton()
                    if (current?.isVideo != true) return
                    if (state == Player.STATE_BUFFERING) loading.show() else if (state != Player.STATE_IDLE) loading.hide()
                }

                override fun onPlayerError(error: PlaybackException) {
                    loading.hide()
                    current?.let { m -> cantPlay(m, error.errorCodeName) }
                }

                // the picture's shape as the player shows it, which can differ from the file's details (pixels that aren't square)
                override fun onVideoSizeChanged(size: androidx.media3.common.VideoSize) {
                    val m = current?.takeIf { it.isVideo } ?: return
                    if (size.width <= 0 || size.height <= 0) return
                    val w = size.width * size.pixelWidthHeightRatio
                    shown = m to (if (size.unappliedRotationDegrees % 180 == 90) size.height / w else w / size.height)
                    keepPhotoFree()
                }
            })
            video.player = it
        }
        current?.takeIf { it.isVideo && hold == 0 }?.let { m ->
            playVideo(m)
            // back from the move window, settings or another app: on where it was, as it was
            paused?.takeIf { it.first == m.path }?.let { (_, at, playing) ->
                player?.seekTo(at)
                player?.playWhenReady = playing
            }
        }
        paused = null
    }

    // the video shown when the app went to the background, where it was in it and whether it played
    private var paused: Triple<String, Long, Boolean>? = null

    override fun onStop() {
        super.onStop()
        Tilt.stop(tilted)
        stopHold()
        ui.removeCallbacks(tick)
        paused = current?.takeIf { it.isVideo }?.let { m -> player?.let { Triple(m.path, it.currentPosition, it.playWhenReady && it.playbackState != Player.STATE_ENDED) } }
        video.player = null
        player?.release()
        player = null
        // kept while a video is edited in another app, so the music paused for it stays paused there
        focus.stop()
    }

    override fun onResume() {
        super.onResume()
        // portrait again after editing in another app (see edit)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        focus.unkeep()
        if (prefs.theme.orEmpty() != appliedTheme) return recreate()
        followRenames()
        syncMarks()
        forgetMissing()
        // the tour on the first start, before anything is asked (see TourActivity); not while one of its chapters is tried out here
        if (!prefs.tourSeen && trying == null) {
            if (!tourOpened) startActivity(Intent(this, TourActivity::class.java).putExtra(TourActivity.EXTRA_FIRST, true))
            tourOpened = true
            return
        }
        if (!Environment.isExternalStorageManager()) return askForFileAccess()
        if (!localNetworkAsked && !LocalNetwork.granted(this)) { localNetworkAsked = true; askLocalNetwork.launch(LocalNetwork.PERMISSION) }
        // trying out one of the tour's chapters: the first source open, for applying the marks window too, with what to try on top
        trying?.takeIf { !tryStarted }?.let { t ->
            tryStarted = true
            startScreen?.dismiss()
            if (root == null || root !in prefs.sources) prefs.sources.firstOrNull()?.let { open(it) } ?: chooseSource()
            if (t == "apply" && marks.isNotEmpty() && shovel == null) openShovel()
            showTryCard()
            return
        }
        val again = resumeSource?.takeIf { root == null && it in prefs.sources }
        resumeSource = null
        // the shovel window stays in front: the start screen shows once it is closed
        if (again != null) open(again, at = resumeAt) else if (shovel == null && (root == null || root !in prefs.sources)) chooseSource()
        editing?.let { e ->
            editing = null
            editDone(e)
        }
    }

    // the tour was opened by itself (see onResume), once
    private var tourOpened = false

    // The tour's chapter tried out here (see TourActivity.EXTRA_TRY): "sort" or "apply", null when none; whether that was started (see
    // onResume), whether the tour was the one of the first start, and the card on top telling what to try, with the way back to the tour
    private var trying: String? = null
    private var tryStarted = false
    private var tryFirst = false
    private var tryCard: View? = null
    // the room kept free at the top for the camera cutout (see edges), for the card to keep below it
    private var edgeTop = 0

    private fun takeTry(i: Intent?) {
        trying = i?.getStringExtra(TourActivity.EXTRA_TRY) ?: return
        tryStarted = false
        tryFirst = i.getBooleanExtra(TourActivity.EXTRA_FIRST, false)
    }

    // the tour asks to try out a chapter while the gallery is open already, below it
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        takeTry(intent)
    }

    // What to try, in the tour's language, with the way back to it: for applying it depends on whether anything is marked yet
    private fun tryView(t: String): View {
        val dp = resources.displayMetrics.density
        val color = { attr: Int -> TypedValue().also { theme.resolveAttribute(attr, it, true) }.data }
        val say = { key: String -> TourActivity.tryText(prefs.tourLanguage, key) }
        val (title, body) = when {
            t == "sort" -> say("sortTitle") to say("sortBody")
            marks.isEmpty() -> say("applyTitle") to say("applyNone")
            else -> say("applyTitle") to say("applyBody")
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * dp).toInt(), (12 * dp).toInt(), (16 * dp).toInt(), (8 * dp).toInt())
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 16 * dp
                setColor(color(R.attr.mmSurfaceRaised))
                setStroke((1.5f * dp).toInt(), themeAccent)
            }
            // taps on it don't reach the photo below
            isClickable = true
            addView(TextView(context).apply {
                text = title
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleMedium)
                setTextColor(themeAccent)
            })
            addView(TextView(context).apply {
                text = body
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
                setTextColor(color(com.google.android.material.R.attr.colorOnSurface))
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = (4 * dp).toInt() })
            addView(MaterialButton(context).apply {
                text = say("continue")
                setOnClickListener { continueTour() }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.END; topMargin = (4 * dp).toInt() })
        }
    }

    // The card at the top, below the camera cutout; the gallery and the marks window make room for it, below it (see TryRoom). Again whenever
    // what it says may change.
    private fun showTryCard() {
        tryCard?.let { (it.parent as? ViewGroup)?.removeView(it) }
        tryCard = null
        val dp = resources.displayMetrics.density
        val t = trying
        if (t == null) return makeRoom()
        tryCard = tryView(t).also { v ->
            findViewById<ViewGroup>(android.R.id.content).addView(v, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP).apply {
                setMargins((12 * dp).toInt(), edgeTop, (12 * dp).toInt(), 0)
            })
            v.translationZ = 40 * dp
            // once laid out, and whenever its height changes: the room it takes
            v.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom -> if (bottom - top != oldBottom - oldTop) v.post { makeRoom() } }
        }
    }

    // The gallery, and the marks window when open, moved down below the tour's card and shorter by that, as on a smaller screen: from the
    // screen's top edge, the room for the camera cutout, the card and a gap below it (see TryRoom); as ever without it. The card follows the
    // room for the cutout, which may come late.
    private fun makeRoom() {
        val card = tryCard?.takeIf { it.isAttachedToWindow && it.height > 0 }
        card?.let { c -> (c.layoutParams as ViewGroup.MarginLayoutParams).let { if (it.topMargin != edgeTop) c.layoutParams = it.apply { topMargin = edgeTop } } }
        TryRoom.top = card?.let { edgeTop + it.height + (8 * resources.displayMetrics.density).toInt() } ?: 0
        if (screen.paddingTop != (if (TryRoom.top > 0) 0 else edgeTop)) screen.updatePadding(top = if (TryRoom.top > 0) 0 else edgeTop)
        (screen.layoutParams as ViewGroup.MarginLayoutParams).let { if (it.topMargin != TryRoom.top) screen.layoutParams = it.apply { topMargin = TryRoom.top } }
        shovel?.makeRoom()
    }

    // On with the tour, at the chapter after the one tried out
    private fun continueTour() {
        val t = trying ?: return
        trying = null
        showTryCard()
        startScreen?.dismiss()
        startActivity(Intent(this, TourActivity::class.java).putExtra(TourActivity.EXTRA_AFTER, t).putExtra(TourActivity.EXTRA_FIRST, tryFirst))
    }

    // A file handed to another app for editing (see edit): its modified time and size then, the photos and videos in its folder then, for
    // a file on a share the copy the app got, and when it was handed over (in seconds, as the media store counts)
    private class Editing(val path: String, val modified: Long, val size: Long, val files: Set<String>, val copy: File?, val started: Long = System.currentTimeMillis() / 1000)
    private var editing: Editing? = null

    // Where a file on a share is copied to for editing (see edit): on the phone, where the media store sees it. The app's old place for
    // them, in its cache, goes.
    private fun editDir(make: Boolean = true) = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Make Memories editing").also {
        if (make) {
            cacheDir.resolve("edit").deleteRecursively()
            it.mkdirs()
        }
    }

    // Puts a file into the media store and waits until it is there (at most 10 s)
    private fun scanNow(path: String) {
        val done = java.util.concurrent.CountDownLatch(1)
        MediaScannerConnection.scanFile(this, arrayOf(path), null) { _, _ -> done.countDown() }
        done.await(10, java.util.concurrent.TimeUnit.SECONDS)
    }

    // the photo in Immich, in the browser
    private val immich by lazy { ImmichSearch(this, ::notify) }

    // Opens the file in an app for editing it: a photo or video on the phone as it is in the media store, so the app can save over
    // it; one on a share as a copy, written back when it changed. Coming back, its folder is read again (see editDone).
    private fun edit(m: Media) {
        // the music paused for the video stays paused while it is in the other app (given back in onResume, or when it doesn't open)
        focus.keep()
        stopVideo()
        val folder = m.path.substringBeforeLast('/')
        lifecycleScope.launch {
            val (e, uri) = busy(this@MainActivity, "Opening ${m.name}") {
                runCatching {
                    // else the app would get an empty file of that name
                    if (!Storage.exists(m.path)) error("${m.name} is no longer there")
                    val files = Storage.contents(folder).first.toSet()
                    // A file on a share is copied onto the phone, into a folder of its own that the media store knows: apps like Samsung's Gallery
                    // edit only what is in the media store, not a file handed over from the app's cache
                    val copy = if (Storage.isSmb(m.path)) File(editDir(), m.name).also { c ->
                        Progress.say("Copying ${m.name}")
                        Storage.open(m.path).use { i -> c.outputStream().use { i.copyTo(it) } }
                        Progress.say("Handing ${m.name} to the gallery")
                        scanNow(c.path)
                    } else null
                    val stored = contentResolver.query(MediaStore.Files.getContentUri("external"), arrayOf(MediaStore.Files.FileColumns._ID), "${MediaStore.Files.FileColumns.DATA}=?", arrayOf(copy?.path ?: m.path), null)?.use { c -> if (c.moveToFirst()) ContentUris.withAppendedId(if (m.isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c.getLong(0)) else null }
                    val uri = stored ?: FileProvider.getUriForFile(this@MainActivity, "$packageName.files", copy ?: File(m.path))
                    val e = if (copy != null) Editing(m.path, copy.lastModified(), copy.length(), files, copy) else Editing(m.path, Storage.times(m.path).modified, Storage.size(m.path), files, null)
                    e to uri
                }
            }.getOrElse {
                focus.unkeep()
                return@launch showError(this@MainActivity, "Couldn't open ${m.name}", it)
            }
            val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(m.ext) ?: if (m.isVideo) "video/*" else "image/*"
            // The apps offered: those taking edit requests, and those showing the file (like Samsung Gallery, the only way into Samsung's photo
            // editor, which takes no edit requests), each once, by edit request where it takes one. Once per app and name: an app can take edit
            // requests under another name than it shows files with, and then both are offered. Each is "action|package/activity|label".
            val found = listOf(Intent.ACTION_EDIT, Intent.ACTION_VIEW).flatMap { action -> packageManager.queryIntentActivities(Intent(action).setDataAndType(uri, type), PackageManager.MATCH_DEFAULT_ONLY).map { action to it } }.filter { it.second.activityInfo.packageName != packageName }
            // Samsung Gallery says it shows only photos (videos go to Samsung's video player, which can't edit), yet its viewer plays videos
            // and edits them too: for a video it is asked for by name, with the activity that shows photos. (Asked the way a camera asks it
            // to show what it just took, it opens its overview instead.)
            val samsung = if (!m.isVideo) emptyList() else
                packageManager.queryIntentActivities(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("content://media/external/images/media/1"), "image/jpeg").setPackage(SAMSUNG_GALLERY), PackageManager.MATCH_DEFAULT_ONLY).take(1).map { Intent.ACTION_VIEW to it }
            val label = { a: Pair<String, ResolveInfo> -> a.second.loadLabel(packageManager).toString() }
            val apps = (samsung + found).distinctBy { "${it.second.activityInfo.packageName}|${label(it)}" }
            if (apps.isEmpty()) {
                focus.unkeep()
                notify("No app on the phone opens ${m.name}")
                if (current == m) show()
                return@launch
            }
            val key = { a: Pair<String, ResolveInfo> -> "${a.first}|${a.second.activityInfo.packageName}/${a.second.activityInfo.name}|${label(a)}" }
            val open = { app: String ->
                val (action, component) = app.split('|')
                editing = e
                // The app opens in this one's task, and one that lets this one show through behind it (like Samsung Gallery) would take
                // its portrait: while it is open the screen turns as the phone's rotation setting says (back to portrait in onResume)
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_USER
                runCatching { startActivity(Intent(action).setDataAndType(uri, type).setComponent(ComponentName.unflattenFromString(component)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)) }.onFailure {
                    editing = null
                    requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    focus.unkeep()
                    notify("Couldn't open ${m.name} in ${app.substringAfterLast('|')}")
                    if (current == m) show()
                }
                Unit
            }
            // the one picked with "Always", while it is still there
            val always = (if (m.isVideo) prefs.videoEditor else prefs.photoEditor)?.takeIf { saved -> apps.any { key(it).substringBeforeLast('|') == saved.substringBeforeLast('|') } }
            if (always != null) {
                open(always)
                return@launch
            }
            val dp = resources.displayMetrics.density
            val remember = MaterialCheckBox(this@MainActivity).apply { text = "Always use this app for ${if (m.isVideo) "videos" else "photos"}" }
            var picked: String? = null
            val list = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
            val dialog = cardDialog(this@MainActivity, "Edit ${m.name} with", body = list, negative = "Cancel") {
                val app = picked
                if (app == null) {
                    focus.unkeep()
                    if (current == m) show()
                    return@cardDialog
                }
                if (remember.isChecked) if (m.isVideo) prefs.videoEditor = app else prefs.photoEditor = app
                open(app)
            }
            for (a in apps) list.addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (8 * dp).toInt(), 0, (8 * dp).toInt())
                background = AppCompatResources.getDrawable(this@MainActivity, TypedValue().also { theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }.resourceId)
                addView(ImageView(this@MainActivity).apply { setImageDrawable(a.second.loadIcon(packageManager)) }, LinearLayout.LayoutParams((40 * dp).toInt(), (40 * dp).toInt()))
                addView(TextView(this@MainActivity).apply {
                    text = label(a)
                    setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge)
                    setPadding((16 * dp).toInt(), 0, 0, 0)
                })
                setOnClickListener {
                    picked = key(a)
                    dialog.dismiss()
                }
            })
            list.addView(remember, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (8 * dp).toInt() })
        }
    }

    // Back from editing: a copy that changed goes back onto the share. The folder is read again: files the app added (like a copy it saved
    // next to the original) come into the list, files gone leave it, and the edited file shows again when it changed. A copy the app saved
    // somewhere else on the phone (apps do for files on a share, and some for any file) can be moved next to the original.
    private fun editDone(e: Editing) = lifecycleScope.launch {
        val src = root ?: return@launch
        val name = e.path.substringAfterLast('/')
        // the edited video, playing again since coming back, lets go of the file on the share before it is replaced
        if (e.copy != null && current?.path == e.path && current?.isVideo == true) stopVideo()
        val result = busy(this@MainActivity, null) {
            runCatching {
                val copy = e.copy
                val changed = if (copy != null) (copy.lastModified() != e.modified || copy.length() != e.size).also { if (it) {
                    Progress.say("Saving $name")
                    Storage.replaceContents(e.path, copy.length(), copy.inputStream())
                } } else Storage.exists(e.path) && (Storage.times(e.path).modified != e.modified || Storage.size(e.path) != e.size)
                if (copy != null) {
                    copy.delete()
                    Storage.tellMediaStore(this@MainActivity, listOf(copy.path))
                }
                // photos and videos that came into the media store since, elsewhere than in the folder
                val folder = e.path.substringBeforeLast('/')
                val saved = contentResolver.query(MediaStore.Files.getContentUri("external"), arrayOf(MediaStore.Files.FileColumns.DATA), "${MediaStore.Files.FileColumns.DATE_ADDED} >= ? AND ${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (${MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE}, ${MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO})", arrayOf("${e.started - 1}"), null)?.use { c -> buildList { while (c.moveToNext()) c.getString(0)?.let(::add) } }.orEmpty().filter { it.substringBeforeLast('/') != folder && it != copy?.path && !it.startsWith(cacheDir.path) && File(it).isFile }
                Triple(changed, Storage.contents(folder).first, saved)
            }
        }
        val (changed, found, saved) = result.getOrElse { return@launch showError(this@MainActivity, if (e.copy?.exists() == true) "Couldn't save $name. The edited copy stays in ${displayPath(e.copy.parent!!)}." else "Couldn't save $name", it) }
        val files = found.toMutableList()
        for (p in saved) {
            val n = p.substringAfterLast('/')
            if (ask(this@MainActivity, "Move the edited copy next to $name?", "$n was saved in ${displayPath(p.substringBeforeLast('/'))}.", "Move it", "Leave it") != DialogInterface.BUTTON_POSITIVE) continue
            val moved = busy(this@MainActivity, "Moving $n") {
                runCatching {
                    // a free name: "IMG_1.jpg", else "IMG_1 (2).jpg", …
                    val dir = e.path.substringBeforeLast('/')
                    val to = generateSequence(1) { it + 1 }.map { k -> "$dir/" + if (k == 1) n else "${n.substringBeforeLast('.')} ($k).${n.substringAfterLast('.')}" }.first { !Storage.exists(it) }
                    Storage.move(p, to, checked = true)
                    to
                }
            }.getOrElse {
                showError(this@MainActivity, "Couldn't move $n", it)
                continue
            }
            Storage.tellMediaStore(this@MainActivity, listOf(p, moved))
            files += moved
        }
        // the copies' folder goes once nothing is left in it (an edited copy left there stays, with it)
        if (e.copy != null) withContext(Dispatchers.IO) { editDir(make = false).takeIf { it.list().isNullOrEmpty() }?.delete() }
        // the source's list (see Listings) follows what the editing app saved or removed in the folder
        (e.files - files.toSet()).forEach { Listings.follow(it, -1) }
        (files - e.files.toSet()).forEach { Listings.follow(it, 1) }
        if (changed) ThumbStrip.forget(e.path)
        if (root != src) return@launch
        val before = current
        removeFromList(e.files - files.toSet())
        val added = (files - e.files).filter { it.startsWith("$src/") }
        putBack(added.map(::Media))
        // the edited file is read anew, picture and all: what was kept of it shows it as it was
        val edited = items.firstOrNull { it.path == e.path }?.takeIf { changed }
        edited?.let { m ->
            jobs.remove(m)?.cancel()
            cache.remove(m)
            peeks.remove(m.path)
            m.meta = null
        }
        // the app saved the edit as a new file next to it (or it was moved there): that one shows
        if (!changed && added.size == 1) items.indexOfFirst { it.path == added[0] }.takeIf { it >= 0 }?.let { index = it }
        if (current != before || current?.path == e.path) show() else edited?.let(::load)
    }

    override fun onDestroy() {
        super.onDestroy()
        TryRoom.top = 0
        ui.removeCallbacksAndMessages(null)
        focus.release()
    }

    // asked once per start; Immich and SMB folders need it, the photos on the phone don't
    private var localNetworkAsked = false
    private val askLocalNetwork = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    private fun askForFileAccess() {
        if (accessDialogShown) return
        accessDialogShown = true
        MaterialAlertDialogBuilder(this)
            .setTitle("Allow access to all files")
            .setMessage("Make Memories needs it to show, move and delete your photos and videos.")
            .setPositiveButton("Allow") { _, _ -> startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))) }
            .setNegativeButton("Close app") { _, _ -> finish() }
            .setOnDismissListener { accessDialogShown = false }
            .setCancelable(false)
            .show().window?.hideStatusBarAndAwake()
    }

    // The start screen, full screen with everything at the bottom where the thumb reaches: the source folders with how many photos and videos each holds (also those with none left to show, at 0; when that is all of them a thumbs up instead of the heading) and how many of them are marked,
    // the marks button when photos are marked, and the way to settings. Shown again fresh after coming back from settings.
    // keep: the source whose reading is up to date already, so it isn't read again (see onBack)
    private fun chooseSource(keep: String? = null) {
        startScreen?.dismiss()
        val sources = prefs.sources
        val dp = resources.displayMetrics.density
        val color = { attr: Int -> TypedValue().also { theme.resolveAttribute(attr, it, true) }.data }
        val pad = { v: Float -> (v * dp).toInt() }
        val dialog = AppCompatDialog(this)
        startScreen = dialog
        // every source is taken anew from its list (see Listings), or read when it has none (but keep): the start screen only
        // shows when the gallery's source is gone, was left with back, or there is none yet
        chosen = null
        stopReadings(keep)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM
            setPadding(pad(16f), pad(16f), pad(16f), pad(16f))
        }
        // trying out a chapter of the tour (see trying): what to try, and the way back to the tour, on top
        trying?.let { column.addView(tryView(it), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)) }
        // the room the list leaves, so all of it is at the bottom, where the thumb reaches
        val spacer = View(this)
        column.addView(spacer, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        // over it the logo, filling the width settings leave it beside it, at most 200dp, smaller (down to 72dp) where the screen would
        // scroll otherwise (see below); below it the marks button as in the menu, when photos are marked, level with settings
        val logo = ImageView(this).apply {
            setImageDrawable(appLogo(this@MainActivity))
            adjustViewBounds = true
            maxWidth = pad(200f)
            maxHeight = pad(200f)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        column.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.START
                addView(logo, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
                if (marks.isNotEmpty()) addView(layoutInflater.inflate(R.layout.marks_pill, this, false).apply {
                    showTallies(this)
                    setOnClickListener { openShovel() }
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = pad(12f) })
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = pad(16f) })
            addView(MaterialButton(context, null, com.google.android.material.R.attr.materialIconButtonOutlinedStyle).apply {
                setIconResource(R.drawable.ic_tune)
                contentDescription = "Settings"
                setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
            })
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = pad(16f) })
        val heading = TextView(this).apply {
            text = if (sources.isEmpty()) "No source folders yet" else "These can make memories"
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_HeadlineSmall)
            setPadding(pad(4f), 0, 0, pad(8f))
        }
        column.addView(heading)
        // The years in the photos' names, oldest first, then "???" for those without one, each switched on or off for the gallery (see
        // hiddenYears); only when there is more than one. A switch shows in the rows' counts and photos right away. In front of them "All",
        // on while they all are: it switches them all on, or, when they are, all off.
        val refreshRows = mutableListOf<() -> Unit>()
        val yearChips = ChipGroup(this).apply { isSingleLine = true }
        val yearRow = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(yearChips)
            visibility = View.GONE
        }
        column.addView(yearRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = pad(4f) })
        // the chips set to what is switched on, without their switching anything themselves
        var settingChips = false
        val markChips = {
            settingChips = true
            val off = prefs.yearsOff
            val known = knownYears()
            for (c in yearChips.children) (c as Chip).isChecked = (c.tag as Int).let { year -> if (year == ALL_YEARS) known.none { it in off } else year !in off }
            settingChips = false
        }
        val switchYears = { off: Set<Int> ->
            prefs.yearsOff = off
            updateYears()
            markChips()
            refreshRows.forEach { it() }
        }
        val showYears = {
            updateYears()
            val known = knownYears().sortedBy { if (it == 0) Int.MAX_VALUE else it }
            yearRow.isVisible = known.size >= 2
            if (listOf(ALL_YEARS) + known != yearChips.children.map { it.tag as Int }.toList()) {
                yearChips.removeAllViews()
                for (year in listOf(ALL_YEARS) + known) yearChips.addView(Chip(this, null, com.google.android.material.R.attr.chipStyle).apply {
                    setChipDrawable(ChipDrawable.createFromAttributes(context, null, 0, com.google.android.material.R.style.Widget_Material3_Chip_Filter))
                    text = when (year) {
                        ALL_YEARS -> "All"
                        0 -> "???"
                        else -> "$year"
                    }
                    tag = year
                    isCheckable = true
                    setOnCheckedChangeListener { _, on ->
                        if (settingChips) return@setOnCheckedChangeListener
                        switchYears(when {
                            year != ALL_YEARS -> if (on) prefs.yearsOff - year else prefs.yearsOff + year
                            on -> emptySet()
                            else -> knownYears()
                        })
                    }
                })
            }
            markChips()
        }
        showYears()
        // new years found while the sources are read come in, switched on (or off as they were before)
        yearsFound = {
            if (startScreen == dialog) {
                val before = hiddenYears
                showYears()
                if (hiddenYears != before) refreshRows.forEach { it() }
            }
        }
        // in place of the heading and the sources once none has anything left to show, as in the gallery
        val allDone = TextView(this).apply {
            text = "👍"
            textSize = 120f
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        column.addView(allDone, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        // the sources' rows, and those of them known to have nothing to show: the thumbs up shows when that is all of them
        val rows = mutableListOf<View>()
        val empty = mutableSetOf<View>()
        val updateDone = {
            // not when all years are switched off: nothing shows then because of that, and the years stay where they were, to switch on again
            val done = rows.isNotEmpty() && empty.containsAll(rows) && knownYears().any { it !in prefs.yearsOff }
            heading.isVisible = !done
            allDone.isVisible = done
        }
        val kept = prefs.counts
        if (sources.isEmpty()) column.addView(TextView(this).apply {
            text = "Add a folder with photos in settings."
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge)
            setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant))
            setPadding(pad(4f), 0, 0, pad(8f))
        })
        for (src in sources) {
            // spins while the folder is counted, which takes a while for big folders or on a share
            val counting = CircularProgressIndicator(this).apply {
                isIndeterminate = true
                indicatorSize = pad(24f)
                visibility = View.GONE
            }
            // photos and videos, each with its icon, and left of them how many are marked to move and to delete, as on the marks button; or why
            // the folder can't be read
            val count = Counts(this, color(com.google.android.material.R.attr.colorSecondary), listOf(R.drawable.ic_picture, R.drawable.ic_video),
                listOf(R.drawable.ic_thumb_up to getColor(R.color.moved), R.drawable.ic_trash to null)).apply { visibility = View.GONE }
            val failed = TextView(this).apply {
                text = "can't open"
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall)
                setTextColor(color(R.attr.mmTrash))
                visibility = View.GONE
            }
            val names = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(ScrollText(context, 16f, color(com.google.android.material.R.attr.colorOnSurface), 500).apply { text = src.substringAfterLast('/') })
                addView(ScrollText(context, 12f, color(com.google.android.material.R.attr.colorOnSurfaceVariant)).apply { text = displayPath(src) })
            }
            // the folder's photos drift by behind it, before its count, once they are found
            val strip = ThumbStrip(this)
            // a share is never read again by itself, a phone folder only when the start screen opens (see Listings): this reads it in full again, for what changed outside the app (see below)
            val again = MaterialButton(this, null, com.google.android.material.R.attr.materialIconButtonStyle).apply {
                setIconResource(R.drawable.ic_refresh)
                insetTop = 0
                insetBottom = 0
                minWidth = 0
                minHeight = 0
                setPadding(pad(8f), pad(8f), pad(8f), pad(8f))
                contentDescription = "Read ${src.substringAfterLast('/')} again"
            }
            val row = FolderRow(this).apply {
                background = AppCompatResources.getDrawable(context, R.drawable.field_bg)
                foreground = obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground)).run { getDrawable(0).also { recycle() } }
                clipToOutline = true
                setPadding(pad(16f), pad(14f), pad(16f), pad(14f))
                addView(strip)
                addView(names)
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(again, LinearLayout.LayoutParams(pad(40f), pad(40f)).apply { marginEnd = pad(4f) })
                    addView(counting)
                    addView(count)
                    addView(failed)
                })
                setOnClickListener {
                    dialog.dismiss()
                    open(src)
                }
            }
            rows += row
            column.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = pad(8f) })
            // a folder on the phone is read in full again each time the start screen opens, for what changed outside the app (see Listings),
            // also one left with back; a share only with its refresh button, as reading it takes long
            val phone = !Storage.isSmb(src)
            if (phone) readings.remove(src)?.let {
                it.stopped = true
                it.goOn()
            }
            var reading = readings[src] ?: Reading(src, fresh = phone).also { readings[src] = it }
            strip.marked = { marks[it] }
            // greyed out when it has nothing to show
            val shown = { has: Boolean ->
                row.isVisible = true
                row.alpha = if (has) 1f else 0.4f
                if (has) empty -= row else empty += row
                updateDone()
            }
            // The count kept from last time (see Prefs.counts), of the years switched on and as the gallery shows them: without the marked
            // ones hidden (see visible). Null when it wasn't counted before.
            val known = {
                val hiddenMarks = marks.keys.filter { it.startsWith("$src/") && yearShown(it) && !markShown(it) }
                kept[src]?.filterKeys { it !in hiddenYears }?.values?.fold(0 to 0) { t, c -> t.first + c.first to t.second + c.second }?.let { (photos, videos) ->
                    hiddenMarks.count { Media(it).isVideo }.let { v -> max(0, photos - (hiddenMarks.size - v)) to max(0, videos - v) }
                }
            }
            // What the row shows, as far as the reading got: the kept count, how many were found while it waits (see Reading.limited), or
            // what it found in full. Again when years are switched.
            var phase = "known"
            val refresh = {
                // all of the folder's marks in the years switched on, also those the gallery hides (see markShown)
                val marked = marks.values.filter { it.path.startsWith("$src/") && yearShown(it.path) }
                marked.count { it.to == null }.let { deleted -> count.setMarks(marked.size - deleted, deleted) }
                when (phase) {
                    "known" -> known()?.let { (photos, videos) ->
                        count.set(photos, videos, hideZero = photos + videos > 0)
                        count.visibility = View.VISIBLE
                        shown(photos + videos > 0)
                    }
                    "waiting" -> {
                        val found = reading.found.map { it.path }.filter(::visible)
                        val k = known()
                        if (k != null && k.first + k.second >= found.size) count.set(k.first, k.second, hideZero = k.first + k.second > 0) else count.setText(">$COUNT_LIMIT", null)
                        count.visibility = View.VISIBLE
                        strip.show(src, found, pad(72f))
                        shown(true)
                    }
                    "done" -> {
                        // found rather than the scan's list: for a source left with back, it is what the gallery had of it then
                        val found = reading.found.filter { visible(it.path) }
                        val videos = found.count { it.isVideo }
                        count.set(found.size - videos, videos, hideZero = found.isNotEmpty())
                        count.visibility = View.VISIBLE
                        strip.show(src, found.map { it.path }, pad(72f))
                        shown(found.isNotEmpty())
                    }
                }
                Unit
            }
            refreshRows += refresh
            // the kept count right away; one not counted before gets its spinner after a moment, so a quick count doesn't flash it
            if (known() != null) refresh()
            // Shows what the reading finds, as far as it gets, in place of the one followed before; done hears when it is through
            var following: Job? = null
            val follow = { r: Reading, done: () -> Unit ->
                following?.cancel()
                following = lifecycleScope.launch {
                    try {
                        val spin = launch {
                            delay(500)
                            if (known() != null) return@launch
                            counting.visibility = View.VISIBLE
                        }
                        r.enough.await()
                        spin.cancel()
                        counting.visibility = View.GONE
                        // another source was opened: this one stopped part way
                        if (chosen.let { it != null && it != src }) return@launch
                        // read only part way (see Reading.limited): the kept count, or that there are more than COUNT_LIMIT
                        if (r.waiting) {
                            phase = "waiting"
                            refresh()
                            return@launch
                        }
                        r.result.await().onSuccess {
                            phase = "done"
                            failed.visibility = View.GONE
                            refresh()
                        }.onFailure {
                            phase = "failed"
                            count.visibility = View.GONE
                            failed.visibility = View.VISIBLE
                            shown(true)
                        }
                    } finally {
                        done()
                    }
                }
            }
            // Its refresh button reads the source in full again, in place: the row keeps what it shows until that is done, and the button's
            // arrow turns meanwhile, at least once around, so also a quick reading shows; it ends a turn where it began
            var rereading = false
            val turning = ObjectAnimator.ofFloat(again, View.ROTATION, 0f, 360f).apply {
                duration = 800
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationRepeat(animation: Animator) {
                        if (rereading && again.isAttachedToWindow) return
                        // after this frame, which would still turn it a little on
                        again.post {
                            animation.cancel()
                            again.rotation = 0f
                        }
                    }
                })
            }
            again.setOnClickListener {
                if (turning.isStarted) return@setOnClickListener
                readings.remove(src)?.let {
                    it.stopped = true
                    it.goOn()
                }
                reading = Reading(src, fresh = true).also { readings[src] = it }
                phase = "known"
                rereading = true
                turning.start()
                follow(reading) { rereading = false }
            }
            // a phone folder's arrow turns from the start, while it is read again
            if (phone) {
                rereading = true
                turning.start()
            }
            follow(reading) { rereading = false }
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(color(com.google.android.material.R.attr.colorSurface))
            addView(column)
        }
        // the logo as large as the room the list leaves lets it, so the screen doesn't scroll unless it would at 72dp; again whenever the list
        // changes (folders read, the years' row filled)
        column.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val over = column.height - (scroll.height - scroll.paddingTop - scroll.paddingBottom)
            val size = (logo.height + spacer.height - max(over, 0)).coerceIn(pad(72f), pad(200f))
            if (size != logo.maxHeight) column.post {
                logo.maxWidth = size
                logo.maxHeight = size
                logo.requestLayout()
            }
        }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val b = insets.edges()
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }
        dialog.setContentView(scroll)
        // back leaves the app, asking first when photos are marked
        dialog.onBackPressedDispatcher.addCallback(dialog) { leave() }
        dialog.setOnDismissListener {
            if (startScreen == dialog) {
                startScreen = null
                yearsFound = null
            }
        }
        dialog.window?.apply {
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundDrawable(null)
        }
        dialog.show()
        dialog.window?.hideStatusBarAndAwake()
    }

    // at: the photo to show as soon as it is found, else the first one not marked yet; the first one until that is found, unless browsing on
    // from it meanwhile
    private fun open(source: String, at: String? = null) {
        endSlide(jump = false)
        root = source
        resumeAt = at
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        // the pictures stay: when it is the source left with back again, those still near the first photo needn't be read again (preload lets
        // go of the others)
        items.clear()
        index = 0
        stopVideo()
        image.show(null, false)
        infoArea.isVisible = false
        placeMark()
        setPlaceholder("Looking for photos…")
        loading.show()
        // the start screen's reading of it goes on, if there is one; the others stop. Photos come in as they are found, in name order: the
        // first one shows as soon as there is one, the rest are added behind it
        chosen = source
        val reading = readings[source] ?: Reading(source).also { readings[source] = it }
        stopReadings(keep = source)
        // the start screen only counted it so far
        reading.goOn()
        scanning = !reading.result.isCompleted
        // the years switched off on the start screen stay out while browsing (see hiddenYears)
        updateYears()
        // the marked ones hidden as their kind is set (see visible) wait aside, to come back in when shown again
        items = reading.found.filter { visible(it.path) }.toMutableList()
        hidden.clear()
        hidden += reading.found.filterNot { visible(it.path) }
        // the photo to show, once it is there
        var unmarked = at == null
        val goTo = {
            if (index != 0) unmarked = false
            val i = resumeAt?.let { p -> items.indexOfFirst { it.path == p } } ?: if (unmarked) items.indexOfFirst { it.path !in marks } else -1
            if (i >= 0) {
                resumeAt = null
                unmarked = false
                index = i
            }
            i >= 0
        }
        reading.onFound = { batch ->
            if (root == source) {
                val first = items.isEmpty()
                items.addAll(batch.filter { visible(it.path) })
                hidden += batch.filterNot { visible(it.path) }
                if (goTo() || first) show() else placePeeks()
            }
        }
        goTo()
        if (items.isNotEmpty()) show()
        lifecycleScope.launch {
            val found = reading.result.await()
            if (root != source) return@launch
            resumeAt = null
            scanning = false
            loading.hide()
            found.onFailure {
                if (items.isEmpty()) setPlaceholder("Can't open ${source.substringAfterLast('/')}")
                return@launch showError(this@MainActivity, "Can't open ${displayPath(source)}", it)
            }
            if (items.isEmpty()) show()
        }
    }

    // Switches to the current item. While a side is held, only shows what is already loaded and never plays videos.
    private fun show() {
        stopVideo()
        val m = current ?: return showDone()
        infoArea.isVisible = true
        // not while browsing fast: the spinner would only flicker
        if (hold == 0 && (m.isVideo || cache[m] == null)) loading.show() else loading.hide()
        if (m.isVideo) {
            image.isVisible = false
            video.isVisible = hold == 0
            if (hold == 0) {
                setPlaceholder(null)
                playVideo(m)
            } else setPlaceholder(m.name)
        } else {
            video.isVisible = false
            image.isVisible = true
            val d = cache[m]
            image.show(d, keepZoom = image.isZoomed)
            setPlaceholder(if (d == null) m.name else null)
            // not read yet: its small preview from the EXIF block right away (only the start of the file), until the whole photo is there
            if (d == null && hold == 0) lifecycleScope.launch {
                val preview = withContext(Dispatchers.IO) { Storage.preview(m.path) } ?: return@launch
                if (current != m || hold != 0 || cache.containsKey(m)) return@launch
                image.show(BitmapDrawable(resources, preview), keepZoom = false)
                setPlaceholder(null)
            }
        }
        render()
        if (hold == 0) preload()
    }

    // Updates everything that depends on the loaded metadata
    private fun render() {
        val m = current ?: return
        val meta = m.meta
        val accent = themeAccent
        applyTurn()
        // dots while the file is read or the place looked up (see placeLine); the warning for a photo without an EXIF taken date, which Immich can't date right
        header.show(m.path, meta?.date, meta?.dateSource, meta?.let { placeLine(it.lat, it.lon, place(it)) }, meta != null && !meta.hasTaken, accent)
        videoBar.isVisible = m.isVideo && hold == 0
        bottomArea.isVisible = videoBar.isVisible
        val highlight = themeHighlight
        videoSeek.progressTintList = ColorStateList.valueOf(highlight)
        videoSeek.thumbTintList = ColorStateList.valueOf(highlight)
        playButton.imageTintList = ColorStateList.valueOf(highlight)
        zoomReset.imageTintList = ColorStateList.valueOf(accent)
        more.imageTintList = ColorStateList.valueOf(accent)
        placeVideo()
        placePeeks()
        updateZoomButton()
        updateMenu()
        // the info popup follows: the file read again after a change made from it, the place name when it comes
        if (popup.isVisible) showPopup()
    }

    private fun showDone() {
        loading.hide()
        image.show(null, false)
        video.isVisible = false
        infoArea.isVisible = false
        bottomArea.isVisible = false
        updateZoomButton()
        setPlaceholder("👍", big = true)
        placePeeks()
        updateMenu()
    }

    private fun setPlaceholder(text: String?, big: Boolean = false) {
        placeholder.isVisible = text != null
        placeholder.text = text
        placeholder.textSize = if (big) 120f else 16f
    }

    // The 10 photos before and after the current one are kept ready, so browsing either way never waits; the nearest are read first, after the
    // current one (see load). Of those hidden (see visible) the 10 nearest on either side keep what was read of them too: a mark drops nothing,
    // so they are there at once when they show again.
    private fun preload() {
        val keep = (index - 10..index + 10).mapNotNull { items.getOrNull(it) }.toMutableSet()
        current?.let { c ->
            val byPath = Comparator<Media> { a, b -> comparePaths(a.path, b.path) }
            val (before, after) = hidden.partition { comparePaths(it.path, c.path) < 0 }
            keep += before.sortedWith(byPath).takeLast(10) + after.sortedWith(byPath).take(10)
        }
        cache.keys.retainAll(keep)
        keep.mapTo(HashSet()) { it.path }.let { p -> peeks.keys.retainAll(p) }
        jobs.entries.removeAll { (m, job) -> (m !in keep).also { if (it) job.cancel() } }
        for (d in (0..10).flatMap { listOf(it, -it) }.distinct()) items.getOrNull(index + d)?.let(::load)
    }

    private fun load(m: Media) {
        if (cache.containsKey(m) || (m.isVideo && m.meta != null) || jobs.containsKey(m)) return
        jobs[m] = lifecycleScope.launch {
            if (current != m) {
                Progress.waitForForeground()
                // the photo on screen first, alone: the others only start once it is read (or another one is on screen)
                while (current.let { it != null && it != m && jobs.containsKey(it) }) delay(50)
                // a video playing from a share gets the connection first, until it has some time buffered
                while (current?.let { it.isVideo && Storage.isSmb(it.path) } == true && player?.let { it.playbackState != Player.STATE_ENDED && it.playbackState != Player.STATE_IDLE && it.totalBufferedDuration < 20_000 && it.bufferedPosition < it.duration } == true) delay(500)
            }
            val result = withContext(io) { runCatching { Storage.load(m, maxSide) } }
            if (!isActive) return@launch
            // gone since its source was read: no error, it just leaves the list (see dropGone)
            if (result.isFailure && isGone(m)) {
                jobs.remove(m)
                return@launch dropGone(m)
            }
            jobs.remove(m)
            result.onSuccess {
                m.meta = it.meta
                it.drawable?.let { d -> cache[m] = d }
            }
            // the preview, from the photo now decoded
            if (current != m && result.getOrNull()?.drawable != null && (items.getOrNull(index - 1) == m || items.getOrNull(index + 1) == m)) placePeeks()
            if (current != m || hold != 0) return@launch
            if (!m.isVideo || result.isFailure) loading.hide()
            result.onSuccess {
                if (!m.isVideo) {
                    image.show(it.drawable, keepZoom = image.isZoomed)
                    setPlaceholder(null)
                }
                render()
            }.onFailure { if (m.isVideo) cantPlay(m, it.message) else setPlaceholder("Can't open ${m.name}\n${it.message ?: ""}") }
        }
    }

    private fun step(d: Int): Boolean {
        val n = index + d
        if (n !in items.indices) {
            notify(if (d < 0) "This is the first one" else if (scanning) "Still looking for more photos…" else "That was the last one")
            return false
        }
        index = n
        show()
        return true
    }

    // ticks while winding a video, for the previews' beat
    private var windTicks = 0

    private val holdTick = object : Runnable {
        override fun run() {
            if (hold == 0) return
            // videos wind and photos go by at the speeds set in settings; the previews beat along: once for each photo, once for every 5 seconds
            // of video wound
            if (holdOnVideo) {
                player?.let { it.seekTo((it.currentPosition + hold * 100L * prefs.videoSpeed).coerceIn(0, max(it.duration, 0))) }
                val every = (50 / prefs.videoSpeed.coerceAtLeast(1)).coerceAtLeast(2)
                if (windTicks++ % every == 0) pulse(hold, every * 100L)
                ui.postDelayed(this, 100)
            } else if (step(hold)) {
                val every = 1000L / prefs.browseSpeed.coerceAtLeast(1)
                pulse(hold, every)
                ui.postDelayed(this, every)
            }
        }
    }

    private fun startHold(dir: Int) {
        windTicks = 0
        hold = dir
        holdOnVideo = current?.isVideo == true
        ui.post(holdTick)
    }

    private fun stopHold() {
        if (hold == 0) return
        hold = 0
        beat?.cancel()
        ui.removeCallbacks(holdTick)
        // load and play the photo or video we stopped at
        if (!holdOnVideo) show()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTouch() {
        val density = resources.displayMetrics.density
        // the touches come turned with the phone, the photo may be turned another way (see applyTurn): where they are on the photo
        val onPhoto = { x: Float, y: Float -> photoFrame.pointFrom(touchFrame, x, y) }
        val scale = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            // where the fingers' middle was, so moving both fingers moves the photo along
            var lastX = 0f
            var lastY = 0f

            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                pinching = true
                lastX = detector.focusX
                lastY = detector.focusY
                return current.let { it != null && (!it.isVideo || video.isVisible) }
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val focus = onPhoto(detector.focusX, detector.focusY)
                val last = onPhoto(lastX, lastY)
                if (current?.isVideo == true) {
                    videoZoom.zoomBy(detector.scaleFactor, focus.x, focus.y)
                    videoZoom.panBy(last.x - focus.x, last.y - focus.y)
                } else {
                    image.zoomBy(detector.scaleFactor, focus.x, focus.y)
                    image.panBy(last.x - focus.x, last.y - focus.y)
                }
                lastX = detector.focusX
                lastY = detector.focusY
                return true
            }
        })
        val gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (!pinching) tap(e)
                return true
            }

            // fast taps on the sides arrive as double taps; they still mean "next" or "previous"
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (!pinching) tap(e)
                return true
            }

            // on the sides fast browsing
            override fun onLongPress(e: MotionEvent) {
                val z = zone(e.x, e.y)
                if (!pinching && z != null && current != null) startHold(z)
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
                if (!pinching && zoomed) {
                    val from = onPhoto(0f, 0f)
                    val to = onPhoto(distanceX, distanceY)
                    if (current?.isVideo == true) videoZoom.panBy(to.x - from.x, to.y - from.y) else image.panBy(to.x - from.x, to.y - from.y)
                }
                return true
            }

            // a quick flick finishes a swipe even when it is short
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                if (swipeBy != null && abs(velocityY) > 1500 * density / 2.6f) flung = if (velocityY < 0) -1 else 1
                return true
            }
        })
        touch.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pinching = false
                    downX = ev.x
                    downY = ev.y
                    downOnPhoto = onShown(ev.x, ev.y)
                    swipeBy = null
                    flung = 0
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.x - downX
                    val dy = ev.y - downY
                    // clearly up or down
                    if (swipeBy == null && downOnPhoto && !pinching && !zoomed && hold == 0 && current != null && abs(dy) > 24 * density && abs(dy) > 2 * abs(dx)) swipeBy = 0f
                    if (swipeBy != null) {
                        swipeBy = dy
                        dragSwipe(dy)
                    }
                }
                // a second finger means pinching, not swiping
                MotionEvent.ACTION_POINTER_DOWN -> {
                    swipeBy?.let { finishSwipe(it, cancel = true) }
                }
            }
            scale.onTouchEvent(ev)
            gestures.onTouchEvent(ev)
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                stopHold()
                swipeBy?.let { finishSwipe(it, cancel = ev.actionMasked == MotionEvent.ACTION_CANCEL) }
            }
            true
        }
    }

    // the marks on the previews (see placePeeks): the thumbs up green, the trash rose, each on a dark dot, a little in from the corner
    private fun badge(icon: Int, tint: Int?): Drawable {
        val dp = resources.displayMetrics.density
        val dot = android.graphics.drawable.ShapeDrawable(android.graphics.drawable.shapes.OvalShape()).apply { paint.color = 0x99000000.toInt() }
        val sign = AppCompatResources.getDrawable(this, icon)!!.mutate().apply { tint?.let { setTint(it) } }
        val layers = android.graphics.drawable.LayerDrawable(arrayOf(dot, sign)).apply {
            val size = (22 * dp).roundToInt()
            setLayerSize(0, size, size)
            setLayerSize(1, size - (8 * dp).roundToInt(), size - (8 * dp).roundToInt())
            setLayerGravity(1, Gravity.CENTER)
        }
        return android.graphics.drawable.InsetDrawable(layers, (4 * dp).roundToInt())
    }
    private val thumbBadge by lazy { badge(R.drawable.ic_thumb_up, getColor(R.color.moved)) }
    private val binBadge by lazy { badge(R.drawable.ic_trash, null) }

    // the previews' pulse going on (see pulse)
    private var beat: ValueAnimator? = null

    // The preview for a direction swells once: for a tap, and while held for each photo gone by or stretch of video wound (see holdTick),
    // within the time until the next one
    private fun pulse(dir: Int, period: Long) {
        val peek = if (dir < 0) prevPeek else nextPeek
        beat?.cancel()
        beat = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = (period * 2 / 5).coerceAtMost(150)
            repeatMode = ValueAnimator.REVERSE
            repeatCount = 1
            addUpdateListener { a ->
                val v = 1 + .08f * (a.animatedValue as Float)
                peek.scaleX = v
                peek.scaleY = v
            }
            doOnEnd {
                peek.scaleX = 1f
                peek.scaleY = 1f
            }
            start()
        }
    }

    // While swiping the icon follows the finger from the middle of the photo: an arrow for moving (up, as seen on the screen), the trash for
    // deleting (down)
    private fun dragSwipe(d: Float) {
        val moves = d < 0
        val m = current ?: return
        swipeIcon.setImageResource(if (moves) R.drawable.ic_arrow_forward else R.drawable.ic_trash)
        swipeIcon.imageTintList = if (moves) ColorStateList.valueOf(themeAccent) else null
        swipeIcon.isVisible = true
        swipeIcon.animate().cancel()
        swipeIcon.translationY = d
        swipeIcon.alpha = (abs(d) / swipeThreshold()).coerceAtMost(1f)
    }

    // Far enough or flicked: the icon shoots off the screen, then the move window opens or the photo is marked for deletion. Otherwise it slides back.
    private fun finishSwipe(d: Float, cancel: Boolean) {
        swipeBy = null
        val moves = d < 0
        val edge = if (d < 0) -swipeEdge() else swipeEdge()
        // a flick counts only in the direction of the swipe; the photo is the one swiped, even if the view moved on meanwhile
        val m = current
        val flick = flung == (if (d < 0) -1 else 1) && abs(d) > 24 * resources.displayMetrics.density
        if (!cancel && m != null && (flick || abs(d) > swipeThreshold())) {
            swipeIcon.animate().translationY(edge).alpha(1f).setDuration(200).withEndAction {
                swipeIcon.isVisible = false
                if (moves) move(m) else markForDeletion(m)
            }.start()
        } else swipeIcon.animate().translationX(0f).translationY(0f).alpha(0f).setDuration(150).withEndAction { swipeIcon.isVisible = false }.start()
    }

    // from the center to just outside the photo area
    private fun swipeEdge() = (swipeIcon.parent as View).height / 2f + 112 * resources.displayMetrics.density

    private fun swipeThreshold() = touch.height * .2f
    // -1/1 for the left and right half of the shown photo or video, the previews and the browsing room around it (see below); null elsewhere, where taps do nothing
    private fun zone(x: Float, y: Float): Int? {
        val r = shownRect()
        for ((peek, z) in listOf(prevPeek to -1, nextPeek to 1)) if (peek.isVisible && x >= peek.left && x <= peek.right && y >= peek.top && y <= peek.bottom) return z
        for ((arrow, z) in listOf(prevArrow to -1, nextArrow to 1)) if (arrow.isVisible && RectF(arrow.left.toFloat(), arrow.top.toFloat(), arrow.right.toFloat(), arrow.bottom.toFloat()).apply { inset(-8 * resources.displayMetrics.density, -8 * resources.displayMetrics.density) }.contains(x, y)) return z
        // outside the photo: sideways all of it browses, on the side of the previews (the phone's bottom edge) split at the screen's middle,
        // the previous one's half where it is, else at the photo's middle; in portrait the room below and above it, split at the screen's middle
        val free = freeStrips()
        if (!r.contains(x, y)) return when {
            // not on the info box or the video bar
            x < free.left || y < free.top || x > touch.width - free.right || y > touch.height - free.bottom -> null
            overlayFrame.turned == 90 && x > r.right -> if (y < touch.height / 2f) 1 else -1
            overlayFrame.turned == -90 && x < r.left -> if (y < touch.height / 2f) -1 else 1
            overlayFrame.turned != 0 -> if (x < r.centerX()) -1 else 1
            y > r.bottom -> if (x < touch.width / 2f) -1 else 1
            y < r.top -> if (x < touch.width / 2f) -1 else 1
            else -> null
        }
        return if (x < r.centerX()) -1 else 1
    }

    // on the photo or video shown, clear of the info box and the video bar (also while nothing is shown yet, see shownRect)
    private fun onShown(x: Float, y: Float): Boolean {
        val free = freeStrips()
        return current != null && shownRect().contains(x, y) && x >= free.left && y >= free.top && x <= touch.width - free.right && y <= touch.height - free.bottom
    }

    // in the coordinates of the touch layer and what lies over the photo, which may be turned another way than the photo; while nothing is
    // shown yet the whole screen counts
    private fun shownRect(): RectF {
        val m = current ?: return RectF()
        val r = if (m.isVideo && video.isVisible) videoZoom.shownRect() else image.shownRect() ?: return RectF(0f, 0f, touch.width.toFloat(), touch.height.toFloat())
        return overlayFrame.rectFrom(photoFrame, r)
    }

    private fun tap(e: MotionEvent) {
        val m = current ?: return
        // the info box lets touches through; a tap anywhere on it opens the details
        // the "no date set" warning goes straight to setting the date
        if (header.noDate.isShown && Storage.canAddTaken(m.path) && Rect().also { header.noDate.getGlobalVisibleRect(it) }.contains(e.rawX.toInt(), e.rawY.toInt())) return info.date.performClick().let {}
        if (infoArea.isVisible && Rect().also { infoArea.getGlobalVisibleRect(it) }.contains(e.rawX.toInt(), e.rawY.toInt())) return showPopup()
        // on the message of a video Android can't play: VLC plays it (see playInVlc)
        if (m.isVideo && unplayable == m.path && placeholder.isVisible && Rect().also { placeholder.getGlobalVisibleRect(it) }.contains(e.rawX.toInt(), e.rawY.toInt())) return playInVlc(m)
        val z = zone(e.x, e.y) ?: return
        pulse(z, 300)
        step(z)
    }

    // The photo stays clear of the info box at the top of the phone and of the video bar, which is on the right as seen (see placeCorners): at
    // the phone's bottom, or below the info box while what lies over the photo is turned by -90. In a frame turned by 90 the phone's top is its
    // left and its bottom its right, turned by -90 the other way round.
    private fun freeStrips(turned: Int = overlayFrame.turned): RectF {
        val info = if (infoArea.isVisible) infoArea.height.toFloat() else 0f
        val bar = if (bottomArea.isVisible) bottomArea.height.toFloat() else 0f
        val barOnTop = overlayFrame.turned == -90
        val top = info + if (barOnTop) bar else 0f
        val bottom = if (barOnTop) 0f else bar
        return when (turned) {
            90 -> RectF(top, 0f, bottom, 0f)
            -90 -> RectF(bottom, 0f, top, 0f)
            else -> RectF(0f, top, 0f, bottom)
        }
    }

    private var freePending = false
    private fun keepPhotoFree() {
        // called from layout callbacks too: right before drawing instead, so nothing shows in its old place for a frame (see beforeDraw)
        if (screen.isInLayout) {
            if (!freePending) screen.beforeDraw {
                freePending = false
                keepPhotoFree()
            }
            freePending = true
            return
        }
        image.keepFree(freeStrips(photoFrame.turned), true)
        placeVideo()
        placeCorners()
        placePeeks()
    }

    // The previews of the photo before and after (see peekOf) for browsing, the pill (see placeMark) and the menu button, as seen, 8 dp from
    // the screen's edges (and the video bar). They lie along the phone's bottom edge whichever way it is held, so they stay in the same place
    // on the phone: upright at the bottom, by 90 on the right and by -90 on the left as seen. The previews at the ends of that edge, the
    // previous one at the phone's left end and the next one at its right end (sideways by 90 the previous one at the bottom, by -90 at the
    // top), the menu button in the middle between them, level with them. The button for the folder upright right over the menu button,
    // centered on it, which shows faintly through it (see blurRing; swiping the button away, the menu button is there to tap); sideways
    // above it as seen, from the edge on like the previews, the preview on that side leaving room for it. That button is no wider than the
    // room right of the menu button upright (its folder shortened to fit), nor than the room between the previews. The previews as thick as
    // the room between the edge and the photo, from 56 dp up to 112 dp; where it is less they lie partly over the photo, as the folder's
    // button may; square, their pictures cut to that (see the previews' centerCrop), each at most as long as half of what the menu button
    // leaves of the edge, sideways less the folder's button on its side. Inside each as seen, halfway up, a little arrow, pointing left for
    // the previous one and right for the next one, its point touching the preview's edge on that side. Not while zoomed in, before the first or after the last one, nor before anything is shown; while
    // browsing fast past photos not loaded yet they stay as they are. Tapping or holding them or their arrows browses like the photo's sides
    // (see zone). The menu button stays put while zoomed in; the folder's button hides then. On a marked photo the pill lies over the photo
    // instead, in its top right corner, clear of the menu button and the previews. zooming: only the photo's place changed, not what the
    // pills show (unless they are to hide now), so that is left as it is: this runs on every step of a pinch.
    private var peeksPending = false
    // how thick the previews were last, away from the phone's bottom edge (see placePeeks)
    private var rowDepth = 0f
    private fun placePeeks(zooming: Boolean = false) {
        val m = current
        val area = prevPeek.parent as View
        // called from layout callbacks too, where new sizes wouldn't take effect until the next layout: place them right before drawing instead
        if (area.isInLayout) {
            if (!peeksPending) area.beforeDraw {
                peeksPending = false
                placePeeks()
            }
            peeksPending = true
            return
        }
        // where the photo is, in its own frame and as seen in the frame over it
        val photoArea = image.parent as View
        val inPhoto = when {
            m == null || area.width == 0 -> null
            m.isVideo -> if (videoZoom.isZoomed) videoZoom.shownRect() else m.meta?.let { videoRect(photoArea, it) }
            else -> image.shownRect()
        }
        placeLip(inPhoto?.takeIf { !zoomed })
        val r = inPhoto?.let { overlayFrame.rectFrom(photoFrame, it) }
        // what the pills show first, then where
        if (!zooming || firstPill.size == null || pillsZoomed != zoomed) placeMark()
        if (area.width == 0 || (r == null && hold != 0)) return
        val free = freeStrips()
        val dp = resources.displayMetrics.density
        val edge = 8 * dp
        val gap = 4 * dp
        val rim = RingButton.RIM * dp
        val w = area.width.toFloat()
        val h = area.height.toFloat()
        // with nothing shown yet, the buttons go to the edges of the room
        val photo = r ?: RectF(free.left, free.top, w - free.right, h - free.bottom)
        val warning = warningRect()
        val spots = HashMap<Int, RectF>()
        val arrows = HashMap<Int, RectF>()
        val button = more.layoutParams.width.toFloat()
        // Laid out along the phone's bottom edge, whichever way it is turned: a place along it, from its left end on the phone, and away from
        // it, from 8 dp off the screen's edge or the video bar; as seen that edge is the bottom upright, by 90 the right and by -90 the left
        val turned = overlayFrame.turned
        val length = if (turned == 0) w else h
        val base = when (turned) {
            90 -> w - free.right - edge
            -90 -> free.left + edge
            else -> h - free.bottom - edge
        }
        fun seen(a0: Float, a1: Float, d0: Float, d1: Float) = when (turned) {
            90 -> RectF(base - d1, h - a1, base - d0, h - a0)
            -90 -> RectF(base + d0, a0, base + d1, a1)
            else -> RectF(a0, base - d1, a1, base - d0)
        }
        // the room between that edge and the photo
        val room = when (turned) {
            90 -> base - photo.right
            -90 -> photo.left - base
            else -> base - photo.bottom
        } - gap
        val thin = 56 * dp
        val arrowWide = prevArrow.layoutParams.width.toFloat()
        val arrowTall = prevArrow.layoutParams.height.toFloat()
        // the previews as thick as the room lets them; kept while zoomed in, so the menu button stays where it is
        if (!zoomed || rowDepth == 0f) rowDepth = room.coerceIn(thin, 2 * thin)
        val t = rowDepth
        // sideways the folder's button goes next to the menu button as seen, both between the previews: after it along the edge by 90, before
        // it by -90. The previews leave room for both, whether the folder's button shows or not, so they don't change size from photo to photo
        val pillSide = when (turned) {
            90 -> 1
            -90 -> -1
            else -> 0
        }
        val pillTall = max(thin, firstPill.size?.y ?: thin)
        // the menu button as seen, without its rim
        val ring = button - 2 * rim
        // each preview at most as long as half of what the menu button leaves of the edge; sideways what it and the folder's button leave,
        // with a gap around each
        val most = if (pillSide == 0) (length - 2 * edge - button - 2 * gap) / 2 else (length - 2 * edge - ring - pillTall - 5 * gap) / 2
        if (r != null && !zoomed) {
            // square, the picture cut to that (see the previews' centerCrop)
            val aspect = { dir: Int -> items.getOrNull(index + dir)?.let(::peekOf)?.let { 1f } }
            for (dir in listOf(-1, 1)) aspect(dir)?.let { a ->
                // as seen the thickness is its height upright and its width sideways
                val along = if (turned == 0) min(t * a, most) else min(t / a, most)
                val depth = if (turned == 0) along / a else along * a
                val a0 = if (dir < 0) edge else length - edge - along
                spots[dir] = seen(a0, a0 + along, 0f, depth)
                // its arrow inside it as seen, halfway up, its point touching the preview's left edge (the previous one) or right edge
                val sp = spots.getValue(dir)
                val ax = if (dir < 0) sp.left else sp.right - arrowWide
                arrows[dir] = RectF(ax, sp.centerY() - arrowTall / 2, ax + arrowWide, sp.centerY() + arrowTall / 2)
            }
        }
        // Upright the menu button in the middle of the edge. Sideways it and the folder's button share the room between the previews (as long
        // as they are when there are any), the same space before, between and after them: along the edge, where each starts. Away from the
        // edge the menu button reaches as far as the previews do (mid: its middle), upright the folder's button over it too.
        val mid = max(t, ring) - ring / 2
        val shared = length - 2 * edge - 2 * min(t, most) - 2 * gap
        val space = (shared - ring - pillTall) / 3
        val first = length / 2 - shared / 2 + space
        val ringStart = if (pillSide < 0) first + pillTall + space else first
        val pillStart = if (pillSide < 0) first else first + ring + space
        val buttonAt = (if (pillSide == 0) length / 2 else ringStart + ring / 2).let { c -> seen(c, c, mid, mid).let { PointF(it.left, it.top) } }
        // the button for the folder: upright right over the menu button, centered on it, which shows faintly through it (see blurRing), no
        // wider than the room between the previews, and as wide as the room right of the menu button at most; sideways next to it as seen (see
        // space), from the edge on, as wide as the previews are at most thick, also when they are thinner (its folder shortened to fit).
        val pills = listOf(firstPill).filter { it.turn.isVisible }
        val marked = m?.let { marks[it.path] } != null
        val places = ArrayList<Pair<FolderPill, RectF>>()
        val narrow = length / 2 - button / 2 + rim - 2 * edge
        val between = if (turned == 0) length - 2 * edge - 2 * t - 2 * gap else narrow
        val wide = 2 * thin
        val fitted = (if (marked) emptyList() else pills).map { it to it.fit(if (pillSide == 0) min(narrow, between) else wide) }
        val sized = if (pillSide == 0) sameWidth(fitted) else fitted.map { (p, s) ->
            if (p.view.minimumWidth != wide.roundToInt()) p.view.minimumWidth = wide.roundToInt()
            p to PointF(max(s.x, wide), s.y)
        }
        for ((p, s) in sized) {
            places += p to when {
                pillSide != 0 -> (pillStart + (pillTall - s.y) / 2).let { a0 -> seen(a0, a0 + s.y, 0f, s.x) }
                else -> (max(t, s.y)).let { d -> seen(length / 2 - s.x / 2, length / 2 + s.x / 2, d - s.y, d) }
            }
        }
        // the "no date set" warning may hang out of the info box over the photo (see Overhang): the buttons keep above it
        warning?.let { o -> places.filter { RectF.intersects(it.second, o) }.maxOfOrNull { it.second.bottom - o.top + gap }?.let { up -> for ((_, at) in places) at.offset(0f, -up) } }
        pillAt = places.firstOrNull()?.second
        ringAt = buttonAt
        ringR = button / 2 - rim
        foldersTop = free.top
        foldersBottom = h - free.bottom
        // the mark over the photo's top right corner, 8 dp in, as far as the info box, the screen's edge, the menu button and the warning let it
        if (marked && firstPill.turn.isVisible) {
            val s = firstPill.fit(null)
            val right = min(photo.right, w - free.right) - edge
            var top = max(photo.top, free.top) + edge
            val ring = RectF(buttonAt.x - button / 2 + rim, buttonAt.y - button / 2 + rim, buttonAt.x + button / 2 - rim, buttonAt.y + button / 2 - rim)
            for (o in listOfNotNull(ring, warning) + spots.values + arrows.values) if (RectF.intersects(o, RectF(right - s.x, top, right, top + s.y))) top = max(top, o.bottom + gap)
            places += firstPill to RectF(right - s.x, top, right, top + s.y)
        }
        for ((v, dir) in listOf(prevArrow to -1, nextArrow to 1)) {
            val at = arrows[dir]?.takeIf { spots[dir] != null && items.getOrNull(index + dir)?.let(::peekOf) != null }
            v.isVisible = at != null
            if (at == null) continue
            val lp = v.layoutParams as FrameLayout.LayoutParams
            if (lp.leftMargin != at.left.roundToInt() || lp.topMargin != at.top.roundToInt()) v.layoutParams = lp.apply {
                leftMargin = at.left.roundToInt()
                topMargin = at.top.roundToInt()
            }
        }
        for ((peek, dir) in listOf(prevPeek to -1, nextPeek to 1)) {
            val spot = spots[dir]
            val picture = spot?.let { items.getOrNull(index + dir)?.let(::peekOf) }
            peek.isVisible = picture != null
            if (picture == null || spot == null) continue
            if (peek.tag !== picture) {
                peek.setImageDrawable(picture)
                peek.tag = picture
            }
            // a marked one shows its mark small in its top right corner
            val badge = items.getOrNull(index + dir)?.let { marks[it.path] }?.let { if (it.to == null) binBadge else thumbBadge }
            if (peek.foreground !== badge) peek.foreground = badge
            val lp = FrameLayout.LayoutParams(spot.width().roundToInt(), spot.height().roundToInt()).apply {
                leftMargin = spot.left.roundToInt()
                topMargin = spot.top.roundToInt()
            }
            val old = peek.layoutParams as FrameLayout.LayoutParams
            if (old.width != lp.width || old.height != lp.height || old.leftMargin != lp.leftMargin || old.topMargin != lp.topMargin) peek.layoutParams = lp
        }
        placeButtons(places, buttonAt, button)
    }

    // where the "no date set" warning is as seen in the frame over the photo; null when it doesn't show
    private fun warningRect(): RectF? {
        val v = header.noDate.takeIf { it.isShown && it.width > 0 } ?: return null
        val at = IntArray(2).also { v.getLocationInWindow(it) }
        val frame = IntArray(2).also { overlayFrame.getLocationInWindow(it) }
        val x = (at[0] - frame[0]).toFloat()
        val y = (at[1] - frame[1]).toFloat()
        return overlayFrame.rectFromFrame(RectF(x, y, x + v.width, y + v.height))
    }

    // The pills and the menu button where placePeeks wants them as seen, on the phone: the pills by their corner; the menu button so the menu
    // opens from it the way it does (see placeCorners): above it on the phone, its rows' first buttons in line with it
    private fun placeButtons(pills: List<Pair<FolderPill, RectF>>, buttonAt: PointF, button: Float) {
        val w = overlayFrame.width
        val h = overlayFrame.height
        fun place(v: View, gravity: Int, l: Int, t: Int, r: Int, b: Int) {
            val lp = v.layoutParams as FrameLayout.LayoutParams
            if (lp.gravity != gravity || lp.marginStart != l || lp.topMargin != t || lp.marginEnd != r || lp.bottomMargin != b) v.layoutParams = lp.apply {
                this.gravity = gravity
                marginStart = l
                topMargin = t
                marginEnd = r
                bottomMargin = b
            }
        }
        for ((pill, at) in pills) overlayFrame.rectToFrame(at).let { p -> place(pill.turn, Gravity.TOP or Gravity.START, p.left.roundToInt(), p.top.roundToInt(), 0, 0) }
        val b = overlayFrame.rectToFrame(RectF(buttonAt.x - button / 2, buttonAt.y - button / 2, buttonAt.x + button / 2, buttonAt.y + button / 2))
        // the menu's rows lined up on the side that is the left upright and the top sideways (see placeCorners), their first buttons centered
        // on the menu button: the menu button on that side of them, and they by that side where it is
        val side = (menu as LinearLayout).gravity and Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK
        val column = more.parent as LinearLayout
        if (column.gravity and Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK != side) column.gravity = side
        val inset = ((button - 48 * resources.displayMetrics.density) / 2).roundToInt()
        val mlp = menu.layoutParams as LinearLayout.LayoutParams
        val (ms, me) = if (side == Gravity.END) 0 to inset else inset to 0
        if (mlp.marginStart != ms || mlp.marginEnd != me) menu.layoutParams = mlp.apply {
            marginStart = ms
            marginEnd = me
        }
        if (side == Gravity.END) place(fabs, Gravity.BOTTOM or Gravity.END, 0, 0, (w - b.right).roundToInt(), (h - b.bottom).roundToInt())
        else place(fabs, Gravity.BOTTOM or Gravity.START, b.left.roundToInt(), 0, 0, (h - b.bottom).roundToInt())
    }

    // the buttons for the folders as wide as the wider one of them (a single one as wide as it is), and their sizes so
    private fun sameWidth(sizes: List<Pair<FolderPill, PointF>>): List<Pair<FolderPill, PointF>> {
        val widest = if (sizes.size > 1) sizes.maxOf { it.second.x } else 0f
        for ((p, _) in sizes) if (p.view.minimumWidth != widest.roundToInt()) p.view.minimumWidth = widest.roundToInt()
        return sizes.map { (p, s) -> p to PointF(max(s.x, widest), s.y) }
    }

    // A pill (folder_pill.xml): what it shows (see placeMark) and its size as seen, measured once for what it shows and the room, so zooming
    // needn't measure its texts again on every step. room: the most it may be wide (its folder is shortened to fit), null for as wide as its
    // texts are allowed (150 dp). The rings of the menu button and the button back to the whole photo are as tall as it: 56 dp, more when large
    // text makes the pill taller.
    private inner class FolderPill(val turn: TurnFrame) {
        val view: View = turn.findViewById(R.id.pill)
        private val icon = view.findViewById<ImageView>(R.id.pillIcon)
        private val text = view.findViewById<View>(R.id.pillText)
        private val root = view.findViewById<TextView>(R.id.pillRoot)
        private val name = view.findViewById<TextView>(R.id.pillName)
        private var shown: Pill? = null
        var size: PointF? = null
            private set
        private var room: Float? = null

        init {
            // see-through, so it hides little of the photo
            view.background = view.background.mutate().apply { alpha = 128 }
            // pressed, it lights up in its own shape
            view.clipToOutline = true
        }

        fun show(pill: Pill) {
            // as it is: setting it again would lay the screen out anew
            if (pill == shown) return
            shown = pill
            size = null
            icon.setImageResource(pill.icon)
            icon.imageTintList = pill.color?.let { ColorStateList.valueOf(it) }
            text.isVisible = pill.name != null
            root.text = pill.root
            root.isVisible = pill.root != null
            name.text = pill.name
            pill.color?.let {
                root.setTextColor(it)
                name.setTextColor(it)
            }
            view.contentDescription = pill.description
        }

        fun fit(room: Float?): PointF = size?.takeIf { room == this.room } ?: run {
            val dp = resources.displayMetrics.density
            // what the pill takes besides its texts: its padding, the icon and the gap after it
            val beside = view.paddingStart + view.paddingEnd + (text.layoutParams as ViewGroup.MarginLayoutParams).marginStart + icon.layoutParams.width
            val most = room?.let { (it - beside).roundToInt().coerceIn((24 * dp).roundToInt(), (150 * dp).roundToInt()) } ?: (150 * dp).roundToInt()
            for (t in listOf(root, name)) t.maxWidth = most
            // as wide as it is itself (see sameWidth)
            if (view.minimumWidth != 0) view.minimumWidth = 0
            val unspecified = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            view.measure(unspecified, unspecified)
            val tall = maxOf(view.measuredHeight, (56 * dp).roundToInt())
            val ring = (tall + 2 * RingButton.RIM * dp).roundToInt()
            for (b in listOf(more, zoomReset)) if (b.layoutParams.height != ring) b.layoutParams = b.layoutParams.apply {
                width = ring
                height = ring
            }
            this.room = room
            PointF(view.measuredWidth.toFloat(), tall.toFloat()).also { size = it }
        }
    }

    // The video bar at the bottom upright and on the right sideways. The layout stays upright on the phone, so where that is on the phone
    // follows how what lies over the photo is turned (see SidewaysFrame): by 90 the phone's right edge is the top as seen and its bottom edge
    // the right, by -90 its left edge the top and its top edge the right. The menu button is always at the phone's bottom edge, the menu
    // opening above it on the phone, toward the photo; its rows lined up on the side that is the left upright and the top sideways, their
    // first buttons in line with the menu button (see placeButtons). Where the pills and the menu button go, see placePeeks.
    private fun placeCorners() {
        val info = if (infoArea.isVisible) infoArea.height else 0
        val turned = overlayFrame.turned
        // as start and end margins: set in the layout, they would win over left and right ones
        fun place(v: View, gravity: Int, l: Int, t: Int, r: Int, b: Int) {
            val lp = v.layoutParams as FrameLayout.LayoutParams
            if (lp.gravity != gravity || lp.marginStart != l || lp.topMargin != t || lp.marginEnd != r || lp.bottomMargin != b) v.layoutParams = lp.apply {
                this.gravity = gravity
                marginStart = l
                topMargin = t
                marginEnd = r
                bottomMargin = b
            }
        }
        // the video bar right below the info box by -90, both on the right as seen
        if (turned == -90) place(bottomArea, Gravity.TOP, 0, info, 0, 0) else place(bottomArea, Gravity.BOTTOM, 0, 0, 0, 0)
        // sideways it runs from top to bottom as seen: by 90 the phone's right end is the top, so it is laid out from there
        val dir = if (turned == 90) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        if (videoBar.layoutDirection != dir) videoBar.layoutDirection = dir
        val rows = if (turned == 90) Gravity.END else Gravity.START
        // its button lined up with them (see placeButtons)
        val list = menu as LinearLayout
        if (list.gravity != rows) {
            list.gravity = rows
            placePeeks()
        }
    }

    // The picture of a photo or video for its preview (see peeks): the decoded photo as soon as there is one, as a drawable of its own that
    // shares its picture, drawn by the preview as the photo is by its own view; else the small one inside its file, read once in the
    // background (not while browsing fast; the previews follow when it comes). Null until then.
    private fun peekOf(m: Media): Drawable? {
        val have = peeks[m.path]
        if (have?.full == true) return have.picture
        cache[m]?.let { d ->
            // an animated one has none to share: drawn small once, by the graphics chip, where decoded photos live
            val own = d.constantState?.newDrawable(resources)?.mutate() ?: run {
                val side = 240f / max(d.intrinsicWidth, d.intrinsicHeight).coerceAtLeast(1)
                val w = (d.intrinsicWidth * side).roundToInt().coerceAtLeast(1)
                val h = (d.intrinsicHeight * side).roundToInt().coerceAtLeast(1)
                val bounds = d.copyBounds()
                val drawn = Picture()
                d.setBounds(0, 0, w, h)
                d.draw(drawn.beginRecording(w, h))
                drawn.endRecording()
                d.bounds = bounds
                BitmapDrawable(resources, Bitmap.createBitmap(drawn, w, h, Bitmap.Config.HARDWARE))
            }
            peeks[m.path] = Peek(own, true)
            return own
        }
        if (have == null && hold == 0 && peeksReading.add(m.path)) lifecycleScope.launch {
            val picture = withContext(io) { if (m.isVideo) Storage.thumbnail(m.path, 240) else Storage.preview(m.path) }
            peeksReading.remove(m.path)
            if (peeks[m.path]?.full != true) peeks[m.path] = Peek(picture?.let { BitmapDrawable(resources, it) }, false)
            if (picture != null && (items.getOrNull(index - 1) == m || items.getOrNull(index + 1) == m)) placePeeks()
        }
        return have?.picture
    }

    // The lip: a short line in the accent color along the middle of the photo's top edge, so which side is up shows whichever way it is turned;
    // it can be switched off in settings (see Prefs.showLip). r: where the photo is in its frame; null hides it (also zoomed in)
    private fun placeLip(r: RectF?) {
        lip.isVisible = r != null && prefs.showLip
        if (r == null || !lip.isVisible) return
        val accent = themeAccent
        if (lip.backgroundTintList?.defaultColor != accent) lip.backgroundTintList = ColorStateList.valueOf(accent)
        val lp = lip.layoutParams as FrameLayout.LayoutParams
        val x = (r.centerX() - lp.width / 2f).roundToInt()
        val y = r.top.roundToInt()
        if (lp.leftMargin != x || lp.topMargin != y) lip.layoutParams = lp.apply {
            leftMargin = x
            topMargin = y
        }
    }

    // What the pill shows (where, see placePeeks): on a marked photo its mark, the thumbs up and the folder it goes to (a tap opens the move
    // window to change it) or the trash, also while zoomed in. Else the button for the folder used last that the photo may belong in by its
    // date (see fitting), an arrow and that folder, not while zoomed in; until the photo's date is read it stays as it was, so it doesn't
    // blink while browsing. Swiping up on it pulls out the others (see FolderList).
    private fun placeMark() {
        val m = current
        val mark = m?.let { marks[it.path] }
        val zoomed = zoomed
        pillsZoomed = zoomed
        val p = firstPill
        val f = when {
            mark != null -> mark.to
            m?.meta == null -> pillFolder
            else -> fitting(m).firstOrNull()
        }
        val shows = when {
            m == null || !infoArea.isVisible -> false
            mark != null -> true
            f == null || zoomed -> false
            m.meta == null -> pillShows
            else -> true
        }
        if (mark == null) pillFolder = f
        pillShows = shows
        // it lies over the menu button (upright) and its menu: not while that is open
        p.turn.isVisible = shows && !menu.isVisible
        blurRing()
        folders.closeIfStale()
        if (!shows) return
        // the trash alone
        if (mark != null && mark.to == null) p.show(Pill(R.drawable.ic_trash, null, null, null, "Marked for deletion"))
        else if (f != null) p.show(folderPill(f, mark != null))
    }

    // A pill for a folder: marked for it, the thumbs up in green, else an arrow in white. The folder as in the move window: the destination's
    // name (as in settings) and below it what is below the year folder (or below the destination when it isn't in one).
    private fun folderPill(f: String, marked: Boolean): Pill {
        val r = prefs.destinations.filter { f.startsWith(it.second + "/") }.maxByOrNull { it.second.length }
        val below = if (r == null) displayPath(f) else f.removePrefix(r.second + "/").let { if (it.substringBefore('/').matches(Regex("""(19|20)\d\d""")) && '/' in it) it.substringAfter('/') else it }
        val color = if (marked) getColor(R.color.moved) else Color.WHITE
        return Pill(if (marked) R.drawable.ic_thumb_up else R.drawable.ic_arrow_forward, color, r?.first, below,
            if (marked) "Marked for moving to ${prefs.destinationLabel(f)}" else "Move to ${prefs.destinationLabel(f)}")
    }

    // whether the pill is to show (see placeMark), also while the open menu hides it
    private var pillShows = false

    // Upright the button for the folder lies right over the menu button (see placePeeks), which shows through it faintly, so the folder
    // stays readable: while that button shows there, it fades to that and back. shown: whether it does, if not as it is now.
    private fun blurRing(shown: Boolean = firstPill.turn.isVisible && firstPill.turn.alpha > 0f) {
        val covered = shown && overlayFrame.turned == 0 && current?.let { marks[it.path] } == null
        if (covered == ringBlurred) return
        ringBlurred = covered
        more.animate().alpha(if (covered) .35f else 1f).setDuration(200)
    }
    private var ringBlurred = false

    // what a pill shows (see placeMark): its icon tinted with color (null: in its own colors), the destination's name and the folder below it
    private data class Pill(val icon: Int, val color: Int?, val root: String?, val name: String?, val description: String)
    // zoomed in when placeMark ran last: the buttons are to hide or show again when that changed
    private var pillsZoomed = false

    // the folders photos were marked for moving to, in one of the destinations, the last one first, each once
    private fun usedFolders() = prefs.destinations.let { d -> prefs.history.asSequence().map { it.first }.filter { f -> d.any { f.startsWith(it.second + "/") } }.distinct() }

    // of those the ones the photo may belong in by its date (see mayBelong), and those whose own name has no date or year (see namesDate),
    // whatever year folder they are in; all while it has none
    private fun fitting(m: Media): Sequence<String> {
        val day = m.meta?.date?.toLocalDate() ?: return usedFolders()
        val d = prefs.destinations
        return usedFolders().filter { mayBelong(it, day, d) || !namesDate(it) }
    }

    // The folders the photo may belong in (see fitting) as a list to scroll, pulled out of the button for the last one by swiping up on it,
    // sideways also down: the button moves with the finger, the folders used before it following onto the screen below it, the most recent
    // first. The
    // list spans the screen from the info box down, as wide as the widest of them, lined up with the button as seen: upright centered on it,
    // sideways on the side of the phone's bottom edge (by 90 the right edges, by -90 the left edges). It scrolls from where the button was
    // (upright from right above the menu button: pulled out less than that, it goes there when let go) until the oldest is there, and
    // stretches past its ends like any list, springing back; flicked hard at its end, up at the end and down at the start, it flies off the
    // screen and is gone (see FolderScroll.onHardFling). Let go, it goes on as flung and stays, to scroll and tap a folder; left alone for
    // 3 s it fades out, the button fading in where it was, after half a second when at its start (see idle). Upright the
    // folders but the first show only above the menu button, fading in line by line as they come out from behind it (see shade). A tap
    // anywhere else closes it at once, as do going back, turning, another photo and zooming in. Opening, the button's folder grows from
    // the see-through button to an opaque one as wide as the others (see grow); sideways the others slide in from the bottom as seen, and
    // the menu button hides while it is open, as it would lie over it. As seen, like the pill: its touches come turned with it, and while
    // pulling they move the list (see handOn).
    private inner class FolderList {
        private val turn: TurnFrame = findViewById(R.id.folderList)
        private val scroll: FolderScroll = findViewById(R.id.folderScroll)
        private val rows: FolderRows = findViewById(R.id.folderRows)
        private val scrim: View = findViewById(R.id.folderScrim)
        private val slop = ViewConfiguration.get(this@MainActivity).scaledTouchSlop
        // the photo it is for
        private var path: String? = null
        private var downX = 0f
        private var downY = 0f
        private var pulling = false
        // swiped down upright: that doesn't open it, and the button isn't tapped either
        private var ignoring = false
        // a finger on the list itself
        private var touching = false
        // upright, how far the list's start lies above the button, clear of the menu button below it: it opens scrolled that much below
        // its start (see FolderScroll.floor), and once pulled there it doesn't go back
        private var lift = 0
        // where it is scrolled to at its start
        private var start = 0
        // being filled and laid out (see open)
        private var opening = false
        // fading out, to close it (see idle): as one picture, the button fading in meanwhile
        private var fading = false
        private val fade = Runnable {
            fading = true
            turn.animate().alpha(0f).setDuration(900).withLayer().withEndAction { if (fading) close() }
            firstPill.turn.animate().alpha(1f).setDuration(900)
            ringFor(false, 900)
            blurRing(true)
        }
        val isOpen get() = turn.isVisible

        init {
            scrim.setOnClickListener { close() }
            scroll.setOnScrollChangeListener { _, _, y, _, _ ->
                // once at its start, it doesn't go back below it
                if (y >= start) scroll.floor = start
                shade()
                idle()
            }
            scroll.onTouching = { touching = it; idle() }
            scroll.onHardFling = { v -> if (pulling || !isOpen) false else { flyOff(v); true } }
            // a tap above or below the folders (not between them)
            rows.setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_DOWN) rowsTapY = e.y; false }
            rows.setOnClickListener { if (rowsTapY < rows.paddingTop || rowsTapY > rows.height - rows.paddingBottom) close() }
        }
        private var rowsTapY = 0f

        @SuppressLint("ClickableViewAccessibility")
        fun onPillTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.x
                    downY = e.y
                    pulling = false
                    ignoring = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (ignoring) return true
                    val along = abs(downY - e.y)
                    if (!pulling && along > slop && along > abs(e.x - downX)) {
                        val down = e.y > downY
                        if (down && overlayFrame.turned == 0 || !open()) {
                            if (down && overlayFrame.turned == 0) {
                                ignoring = true
                                MotionEvent.obtain(e).also { it.action = MotionEvent.ACTION_CANCEL; v.onTouchEvent(it) }.recycle()
                                return true
                            }
                        } else {
                            pulling = true
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                            // no tap any more: the button's own press ends
                            MotionEvent.obtain(e).also { it.action = MotionEvent.ACTION_CANCEL; v.onTouchEvent(it) }.recycle()
                            // The list takes over, as far as the finger went already, and is dragged from here on like any list, so it stretches
                            // past its end: it starts dragging only once a finger went a little way, so it is told the finger went down that
                            // much (and a pixel) further back, and is scrolled back by that pixel
                            val up = downY - e.y
                            scroll.scrollTo(0, (start - lift + up.roundToInt() - 1).coerceAtLeast(0))
                            val back = e.y + slop + 1
                            MotionEvent.obtain(e.downTime, e.eventTime, MotionEvent.ACTION_DOWN, e.x, back, 0).also { scroll.onTouchEvent(it) }.recycle()
                            handOn(e)
                            return true
                        }
                    }
                    if (pulling) handOn(e)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (ignoring) {
                        ignoring = false
                        return true
                    }
                    if (pulling) {
                        pulling = false
                        // not pulled out as far as its start, it goes there; else on as flung, as far as it goes (not off the screen however
                        // hard, see onHardFling)
                        if (scroll.scrollY < start) {
                            MotionEvent.obtain(e).also { it.action = MotionEvent.ACTION_CANCEL; handOn(it) }.recycle()
                            scroll.smoothScrollTo(0, start)
                        } else handOn(e)
                        idle()
                        return true
                    }
                }
            }
            return pulling
        }

        // Something happened to it: while a finger is on it, it stays as it is; let go, it fades out after 3 s unless something happens to it
        // again, after half a second when at its start (also right after opening, when let go there)
        private fun idle() {
            if (!isOpen || opening) return
            scroll.removeCallbacks(fade)
            if (fading) {
                fading = false
                turn.animate().cancel()
                turn.alpha = 1f
                firstPill.turn.animate().cancel()
                firstPill.turn.alpha = 0f
                ringFor(true, 0)
                blurRing()
            }
            if (pulling || touching || flying) return
            scroll.postDelayed(fade, if (atStart()) 500 else 3000)
        }

        // back at its start, or as good as: less than half a folder from it (a fling may stop short of it)
        private fun atStart() = scroll.scrollY <= start + max(slop, (rows.getChildAt(0)?.height ?: 0) / 2)

        // Sideways the menu button lies over the list: it fades out while the list is open (open: it is), and can't be tapped then
        private fun ringFor(open: Boolean, ms: Long) {
            if (overlayFrame.turned == 0 || !more.isVisible && !open) return
            more.animate().cancel()
            more.isClickable = !open
            if (ms == 0L) more.alpha = if (open) 0f else 1f
            else more.animate().alpha(if (open) 0f else 1f).setDuration(ms)
        }

        // Opening: the button's folder grows from the see-through button (as wide as it, narrow) to an opaque one as wide as the others;
        // sideways the others slide in from the bottom as seen meanwhile
        private var growing: ValueAnimator? = null
        private fun grow(narrow: Int, wide: Int) {
            growing?.cancel()
            val first = rows.getChildAt(0) ?: return
            val pill = first.findViewById<View>(R.id.pill)
            val others = (1 until rows.childCount).map { rows.getChildAt(it) }
            val below = if (overlayFrame.turned != 0) scroll.height.toFloat() else 0f
            for (v in others) v.translationY = below
            fun at(f: Float) {
                pill.layoutParams = pill.layoutParams.apply { width = (narrow + (wide - narrow) * f).roundToInt() }
                pill.background.alpha = (128 + 127 * f).roundToInt()
                for (v in others) v.translationY = below * (1 - f)
            }
            at(0f)
            growing = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 250
                interpolator = DecelerateInterpolator()
                addUpdateListener { at(it.animatedValue as Float) }
                doOnEnd { if (growing === this) growing = null }
                start()
            }
        }

        // Flicked hard: it flies off the screen the way it was flicked, fading, and closes. velocity: as ScrollView.fling has it, more than 0
        // flicked up
        private var flying = false
        private fun flyOff(velocity: Int) {
            flying = true
            scroll.removeCallbacks(fade)
            val way = if (velocity > 0) -scroll.height else scroll.height
            val ms = (1000L * scroll.height / abs(velocity)).coerceIn(120, 300)
            rows.animate().translationY(way.toFloat()).alpha(0f).setDuration(ms).setInterpolator(LinearInterpolator()).withEndAction { if (flying) close() }
        }

        // Upright the folders but the first show only above the menu button: whole above it, not at all below its middle, fading in line by
        // line between (see FolderRows.fade)
        private fun shade() {
            val ring = ringAt?.takeIf { more.isVisible && overlayFrame.turned == 0 }
            // from as seen to the folders' own coordinates
            val by = scroll.scrollY - foldersTop - rows.translationY
            rows.fade = ring?.let { (it.y - ringR + by) to (it.y + by) }
        }

        // The finger pulling: handed on to the list
        private fun handOn(e: MotionEvent) {
            scroll.onTouchEvent(e)
        }

        // Fills it for the photo shown, the button's folder first right where the button is, and lays it out at once, so it scrolls from the
        // first move on; the button itself is hidden meanwhile. False when there is nothing more to pull out.
        private fun open(): Boolean {
            val m = current ?: return false
            val at = pillAt ?: return false
            val first = pillFolder ?: return false
            if (marks[m.path] != null || !firstPill.turn.isVisible) return false
            val list = listOf(first) + fitting(m).filter { it != first }
            if (list.size < 2) return false
            path = m.path
            opening = true
            rows.removeAllViews()
            val dp = resources.displayMetrics.density
            val gap = (4 * dp).roundToInt()
            val turned = overlayFrame.turned
            // as seen, like the button's place (see placePeeks)
            val across = (prevPeek.parent as View).width.toFloat()
            val align = when (turned) {
                90 -> Gravity.END
                -90 -> Gravity.START
                else -> Gravity.CENTER_HORIZONTAL
            }
            // no wider than the room the screen leaves them, lined up so
            val room = when (align) {
                Gravity.END -> at.right - 8 * dp
                Gravity.START -> across - at.left - 8 * dp
                else -> 2 * min(at.centerX(), across - at.centerX()) - 16 * dp
            }
            val made = list.map { f ->
                val p = FolderPill(layoutInflater.inflate(R.layout.folder_pill, rows, false) as TurnFrame)
                p.turn.isVisible = true
                // not see-through, as there are many over the photo and its previews
                p.view.background.alpha = 255
                p.show(folderPill(f, false))
                p.view.setOnClickListener {
                    close()
                    current?.takeIf { it.path == m.path && it in items }?.let { move(it, f) }
                }
                rows.addView(p.turn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    gravity = align
                    if (rows.childCount > 0) topMargin = gap
                })
                p to p.fit(room)
            }
            val wide = max(made.maxOf { it.second.x }, at.width()).roundToInt()
            for ((p, _) in made) p.view.minimumWidth = wide
            // room above the first so it starts where the button is, and below the last so it can get there too, and on clear of the menu
            // button where that lies there (see shade)
            val top = foldersTop
            val bottom = max(foldersBottom, at.bottom)
            val clear = ringAt?.takeIf { more.isVisible && turned == 0 }?.let { max(0f, ringR + made.last().second.y / 2 + gap - abs(it.y - at.centerY())) } ?: 0f
            // upright its start is above the menu button as well: it opens scrolled below that, with the first at the button, and room
            // further below, so pulling down there doesn't stretch it
            lift = if (turned == 0) clear.roundToInt() else 0
            start = if (turned == 0) lift + (at.height() * 2).roundToInt() else 0
            rows.setPadding(0, (at.top - top - lift).roundToInt().coerceAtLeast(0) + start, 0, (bottom - at.bottom + clear).roundToInt())
            val left = when (align) {
                Gravity.END -> at.right - wide
                Gravity.START -> at.left
                else -> at.centerX() - wide / 2f
            }
            scroll.layoutParams = scroll.layoutParams.apply {
                width = wide
                height = (bottom - top).roundToInt()
            }
            turn.turn = turned
            val r = overlayFrame.rectToFrame(RectF(left, top, left + wide, bottom))
            val lp = (turn.layoutParams as FrameLayout.LayoutParams).apply {
                gravity = Gravity.TOP or Gravity.START
                marginStart = r.left.roundToInt()
                topMargin = r.top.roundToInt()
            }
            turn.layoutParams = lp
            turn.isVisible = true
            scrim.isVisible = true
            val parent = turn.parent as View
            turn.measure(0, 0)
            turn.layout(parent.paddingLeft + lp.marginStart, parent.paddingTop + lp.topMargin, parent.paddingLeft + lp.marginStart + turn.measuredWidth, parent.paddingTop + lp.topMargin + turn.measuredHeight)
            fading = false
            touching = false
            flying = false
            turn.animate().cancel()
            turn.alpha = 1f
            rows.animate().cancel()
            rows.translationY = 0f
            rows.alpha = 1f
            firstPill.turn.animate().cancel()
            stopFling()
            scroll.floor = start - lift
            scroll.scrollTo(0, start - lift)
            shade()
            firstPill.turn.alpha = 0f
            // hidden, it lets taps through to the menu button below it (see setupMenu); its press ends first, as a button that can't be
            // tapped wouldn't end it any more
            firstPill.view.isPressed = false
            firstPill.view.cancelLongPress()
            firstPill.view.jumpDrawablesToCurrentState()
            firstPill.view.isClickable = false
            blurRing()
            ringFor(true, 150)
            grow(at.width().roundToInt(), wide)
            opening = false
            return true
        }

        // a fling going on ends where it is (it would go on after closing, and move it when opened again)
        private fun stopFling() = scroll.smoothScrollBy(0, 0)

        fun close() {
            growing?.cancel()
            growing = null
            if (isOpen && !fading) ringFor(false, 150)
            stopFling()
            scroll.removeCallbacks(fade)
            fading = false
            flying = false
            rows.animate().cancel()
            rows.translationY = 0f
            rows.alpha = 1f
            pulling = false
            path = null
            turn.animate().cancel()
            turn.isVisible = false
            turn.alpha = 1f
            scrim.isVisible = false
            rows.removeAllViews()
            firstPill.turn.animate().cancel()
            firstPill.turn.alpha = 1f
            firstPill.view.isClickable = true
            blurRing()
        }

        // when it is no longer for what shows: another photo, the button gone (zoomed in, marked, the info box hidden)
        fun closeIfStale() {
            if (isOpen && (current?.path != path || !firstPill.turn.isVisible || current?.let { marks[it.path] } != null)) close()
        }
    }

    // Where a video goes in its frame: as large as it fits clear of the info box, the previews' strip and the video bar, in the middle of the
    // rest, like a photo (see fitRect); in the shape the player shows it in, once it does
    private fun videoRect(area: View, meta: Meta): RectF? {
        if (area.width == 0 || meta.width == 0 || meta.height == 0) return null
        val aspect = shown?.takeIf { it.first == current }?.second ?: (meta.width.toFloat() / meta.height)
        return fitRect(area.width.toFloat(), area.height.toFloat(), freeStrips(photoFrame.turned), aspect, 1f, true)
    }

    // the video playing and its width by its height as the player shows it (see onVideoSizeChanged)
    private var shown: Pair<Media, Float>? = null

    private fun placeVideo() {
        val meta = current?.takeIf { it.isVideo }?.meta ?: return
        val area = video.parent as View
        val r = videoRect(area, meta) ?: return
        val free = freeStrips(photoFrame.turned)
        // zoomed in as it was, on its new place
        videoZoom.place(RectF(r.left.roundToInt().toFloat(), r.top.roundToInt().toFloat(), (r.left.roundToInt() + r.width().roundToInt()).toFloat(), (r.top.roundToInt() + r.height().roundToInt()).toFloat()), RectF(free.left, free.top, area.width - free.right, area.height - free.bottom))
        val lp = video.layoutParams as FrameLayout.LayoutParams
        if (lp.width == r.width().roundToInt() && lp.height == r.height().roundToInt() && lp.leftMargin == r.left.roundToInt() && lp.topMargin == r.top.roundToInt()) return
        video.layoutParams = FrameLayout.LayoutParams(r.width().roundToInt(), r.height().roundToInt()).apply {
            leftMargin = r.left.roundToInt()
            topMargin = r.top.roundToInt()
        }
    }

    // A landscape photo is shown sideways, so it fills the screen lengthwise: turned the way the screen is, or the way it was last when the screen
    // is upright (left side down at first). A portrait photo stays upright, a square one or one not read yet keeps how it is. What lies over it,
    // the touch directions and the popup turn with the phone (see Prefs.turnWith). Every element stays where it is.
    private fun applyTurn() {
        val meta = current?.meta
        if (phoneTurn != 0) lastSide = phoneTurn
        val photo = when {
            meta == null || meta.width == meta.height -> if (photoFrame.turn != 0) lastSide else 0
            meta.width > meta.height -> lastSide
            else -> 0
        }
        if (photoFrame.turn == photo && overlayFrame.turn == phoneTurn) return
        photoFrame.turn = photo
        for (f in listOf(overlayFrame, touchFrame, popupFrame)) f.turn = phoneTurn
        // the strips kept free for the info box and the video bar lie along other edges now
        keepPhotoFree()
    }

    // What lies over the photo is turned or not (see SidewaysFrame.turned); the app itself stays in portrait (see Turns). The info text and
    // the video bar stay as in portrait; only the video times, the "no date set" warning and the buttons turn with it.
    private fun onTurned(turned: Int) {
        videoTime.turn = turned
        videoLength.turn = turned
        playButton.rotation = turned.toFloat()
        header.noDate.findViewById<View>(R.id.noDateIcon).rotation = turned.toFloat()
        header.noDate.findViewById<TurnFrame>(R.id.noDateText).turn = turned
        firstPill.turn.turn = turned
        folders.close()
        blurRing()
        // the menu's buttons each on their own; in its rows (the marks button, turning and editing, what the screen turns with) each icon and
        // count, which then read from top to bottom; the divider stays as it is
        val turnable = (menu as ViewGroup).children.flatMap { if (it is LinearLayout) it.children.filter { v -> v.id != R.id.marksDivider } else sequenceOf(it) }
        for (v in listOf(zoomReset, more) + turnable) v.rotation = turned.toFloat()
        keepPhotoFree()
    }
    // while zoomed in, the button back to the whole photo takes the menu button's place
    private fun updateZoomButton() {
        val zoomed = zoomed
        zoomReset.isVisible = zoomed
        more.isVisible = !zoomed
        if (zoomed && menu.isVisible) menuScrim.performClick()
    }

    // the photo or the video shown is zoomed in
    private val zoomed get() = if (current?.isVideo == true) videoZoom.isZoomed else image.isZoomed

    // Marks the file for deletion without touching it (see Mark)
    private fun markForDeletion(m: Media) {
        if (m !in items) return
        prefs.updateMarks { all -> all.filter { it.path != m.path } + Mark(m.path, null) }
        marked(m)
    }

    // After the photo was marked it is sorted, and the gallery goes on to one that isn't. The marked one stays in the list with its mark on it,
    // or leaves it when its kind is hidden. While none of the marked ones show, the one after it takes its place. While some do, it slides
    // through to the nearest photo not marked, by its place in the list, the one after it when two are as near (see slideThrough); with none
    // left it stays.
    private fun marked(m: Media) {
        val p = items.indexOf(m)
        if (current != m || p < 0 || (!prefs.showMoved && !prefs.showDeleted)) return syncMarks()
        val sorted = prefs.marks.mapTo(HashSet()) { it.path }
        val target = (1 until items.size).asSequence().flatMap { d -> sequenceOf(p + d, p - d) }.firstOrNull { it in items.indices && items[it].path !in sorted }
        if (target == null) return syncMarks()
        val dir = if (target < p) -1 else 1
        val way = (if (dir > 0) p + 1..target else p - 1 downTo target).map { items[it] }
        // the marked one stays on screen until it slides away, also when it leaves the list
        syncMarks(showNow = false)
        slideThrough(way, dir)
    }

    // The slide going on (see slideThrough): the photos it goes through, the last one where it ends, how far it is, and its animation
    private class Slide(val way: List<Media>, val dir: Int) {
        var at = 0
        var anim: ValueAnimator? = null
    }
    private var slide: Slide? = null

    // Swiftly through the photos on the way, one after another, so it is clear where the gallery went: each slides out to the side it is left
    // to, fading, and the next one in from the other, as the touch directions go (next from the right as seen on the screen). The more photos,
    // the faster each. Those on the way show only as far as they are loaded, as while holding a side; a touch ends it at once at the last one.
    private fun slideThrough(way: List<Media>, dir: Int) {
        endSlide(jump = false)
        val s = Slide(way, dir)
        slide = s
        val per = (1200L / way.size).coerceIn(80, 480)
        val reach = (if (overlayFrame.turned == 0) screen.width else screen.height) * .3f
        fun move(from: Float, to: Float, fade: Boolean, ms: Long, ease: Interpolator, then: () -> Unit) {
            s.anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = ms
                interpolator = ease
                addUpdateListener {
                    val f = it.animatedValue as Float
                    slideBy(from + (to - from) * f)
                    photoFrame.alpha = if (fade) 1 - f else f
                }
                doOnEnd { if (slide === s) then() }
                start()
            }
        }
        fun next() {
            move(0f, -dir * reach, true, per / 2, AccelerateInterpolator()) {
                val last = s.at == way.size - 1
                val i = items.indexOf(way[s.at++])
                // still in the list (it may have changed meanwhile)
                if (i >= 0) {
                    hold = if (last) 0 else dir
                    index = i
                    show()
                }
                move(dir * reach, 0f, false, per / 2, DecelerateInterpolator()) { if (last) endSlide(jump = false) else next() }
            }
        }
        next()
    }

    // the photo moved along the touch directions' horizontal, as seen on the screen (see SidewaysFrame: what lies over the photo is turned by
    // overlayFrame.turned, clockwise)
    private fun slideBy(v: Float) {
        val t = Math.toRadians(overlayFrame.turned.toDouble())
        photoFrame.translationX = (v * kotlin.math.cos(t)).toFloat()
        photoFrame.translationY = (v * kotlin.math.sin(t)).toFloat()
    }

    // Ends a slide going on: at once at the photo it goes to (jump; on a touch), or where it is (another source opens)
    private fun endSlide(jump: Boolean) {
        val s = slide ?: return
        slide = null
        s.anim?.cancel()
        slideBy(0f)
        photoFrame.alpha = 1f
        hold = 0
        val i = items.indexOf(s.way.last())
        if (jump && i >= 0) index = i
        if (jump) show()
    }

    // any touch ends a slide first, so it acts on the photo the slide goes to
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) endSlide(jump = true)
        return super.dispatchTouchEvent(ev)
    }

    private val moveLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val data = r.data ?: return@registerForActivityResult
        // the photo may have been renamed, given another date or turned there, from its info popup
        data.getStringArrayExtra(MoveActivity.EXTRA_RENAMED)?.toList()?.chunked(2)?.map { it[0] to it[1] }?.takeIf { it.isNotEmpty() }?.let(::applyRenames)
        data.getStringExtra(MoveActivity.EXTRA_CHANGED)?.let(::reloadMedia)
        // marked for moving (also when it had been marked before)
        if (data.getBooleanExtra(MoveActivity.EXTRA_MARKED, false)) moving?.let { path -> items.firstOrNull { it.path == path } }?.let(::marked) ?: syncMarks()
    }

    // the photo the move window is open for, by its path (see applyRenames)
    private var moving: String? = null

    // Files renamed from the info popup: they stay in place in the list under their new name, and keep their mark
    private fun applyRenames(pairs: List<Pair<String, String>>) {
        for ((from, to) in pairs) {
            val i = items.indexOfFirst { it.path == from }
            // the picture is the same: it is kept, the details are read again for the new name (its date may come from it)
            if (i >= 0) {
                val old = items[i]
                val new = Media(to).also { it.meta = old.meta }
                cache.remove(old)?.let { cache[new] = it }
                peeks.remove(old.path)?.let { peeks[new.path] = it }
                jobs.remove(old)?.cancel()
                items[i] = new
            }
            if (moving == from) moving = to
        }
        prefs.updateMarks { all -> all.map { m -> pairs.firstOrNull { it.first == m.path }?.let { m.copy(path = it.second) } ?: m } }
        marks = prefs.marks.associateByTo(LinkedHashMap()) { it.path }
        for ((_, to) in pairs) reloadMedia(to)
        // a video shown goes on under its new name where it was, as it was
        val video = current?.takeIf { m -> m.isVideo && pairs.any { it.second == m.path } }?.let { player?.run { currentPosition to (playWhenReady && playbackState != Player.STATE_ENDED) } }
        show()
        video?.let { (at, playing) ->
            player?.seekTo(at)
            player?.playWhenReady = playing
        }
    }

    // After the file got another taken date or name: its details are read again (see Storage.readMeta), the picture stays as it is. One still
    // being read is read anew, as that may have started before the change.
    private fun reloadMedia(path: String) {
        val m = items.firstOrNull { it.path == path } ?: return
        if (jobs.containsKey(m) || (!m.isVideo && cache[m] == null)) {
            cache.remove(m)
            jobs.remove(m)?.cancel()
            m.meta = null
            return if (m == current) show() else load(m)
        }
        lifecycleScope.launch {
            m.meta = withContext(io) { runCatching { Storage.readMeta(m) }.getOrNull() } ?: return@launch
            if (m == current) render()
        }
    }

    // Puts photos back into the list where they belong in folder/name order, keeping the current one (or the first one, when there was none);
    // the caller shows it when that changed
    private fun putBack(media: List<Media>) {
        val wasEmpty = items.isEmpty()
        for (m in media) {
            if (items.any { it.path == m.path }) continue
            var pos = items.binarySearch { comparePaths(it.path, m.path) }
            if (pos < 0) pos = -pos - 1
            items.add(pos, m)
            if (!wasEmpty && pos <= index) index++
        }
        if (wasEmpty && items.isNotEmpty()) index = 0
        if (media.isEmpty()) return
        // those now next to the current one are read, for their previews: one without a small preview in its file (see peekOf) has none
        // until then
        if (hold == 0) preload()
        placePeeks()
    }

    // A photo without a taken date gets one first: Immich dates it by that, and the move window takes the year from it. Cancelling that
    // leaves the photo where it is.
    // to: the folder used last (see placeMark). The photo is marked for it right away when its date fits it (or the folder's name has no date
    // or year, see fitting); else the move window opens, asking at once about the event folder's date when the photo is from up to a week
    // before it (see MoveActivity.checkDates), or for another folder when it doesn't belong there (see mayBelong; the date may have changed
    // since the button showed).
    private fun move(m: Media, to: String? = null) = lifecycleScope.launch {
        if (m !in items) return@launch
        // still being read for the gallery: that is waited for, rather than reading the file a second time
        jobs[m]?.join()
        val meta = m.meta ?: if (to != null || Storage.canAddTaken(m.path)) busy(this@MainActivity, "Reading ${m.name}") { runCatching { Storage.readMeta(m) }.getOrNull() } else null
        var date = meta?.date
        val setNow = meta != null && !meta.hasTaken && Storage.canAddTaken(m.path)
        if (setNow) {
            date = changeTaken(this@MainActivity, m.path, meta) ?: return@launch
            reloadMedia(m.path)
        }
        if (m !in items) return@launch
        val day = date?.toLocalDate()
        val ask = when {
            to == null || day == null || !mayBelong(to, day, prefs.destinations) && namesDate(to) -> null
            eventFits(to, day) -> {
                markMove(prefs, m.path, to)
                return@launch marked(m)
            }
            else -> to
        }
        moving = m.path
        Handed.path = m.path
        // after setting the date the move window's info popup reads the file anew
        Handed.meta = meta?.takeIf { !setNow }
        Handed.picture = cache[m]
        moveLauncher.launch(Intent(this@MainActivity, MoveActivity::class.java)
            .putExtra(MoveActivity.EXTRA_PATH, m.path)
            .putExtra(MoveActivity.EXTRA_DATE, date?.toString())
            .putExtra(MoveActivity.EXTRA_DATE_SOURCE, if (setNow) (if (m.isVideo) "Recorded (video)" else "Taken (EXIF)") else meta?.dateSource)
            // the place line, for a new folder's name
            .putExtra(MoveActivity.EXTRA_PLACE, meta?.lat?.let { lat -> meta.lon?.let { lon -> Places.cachedDetail(lat, lon) } }.orEmpty())
            .putExtra(MoveActivity.EXTRA_LAT, meta?.lat ?: Double.NaN)
            .putExtra(MoveActivity.EXTRA_LON, meta?.lon ?: Double.NaN)
            .putExtra(MoveActivity.EXTRA_TURN, overlayFrame.turned)
            // only when the file was read; else the move window reads it
            .apply { meta?.let { putExtra(MoveActivity.EXTRA_HAS_TAKEN, it.hasTaken || setNow) } }
            .apply { ask?.let { putExtra(MoveActivity.EXTRA_TO, it) } })
    }

    // Takes files out of the list (and out of the hidden ones) and forgets what was read of them; the current position moves on to the next
    // remaining one (or the previous one at the end)
    private fun removeFromList(paths: Set<String>) {
        takeOut(paths)
        hidden.removeAll { it.path in paths }
        cache.keys.removeAll { it.path in paths }
    }

    // Takes files out of the list only, keeping what was read of them (see preload): for those hidden, which may show again
    private fun takeOut(paths: Set<String>) {
        val before = items.take(index).count { it.path in paths }
        items.removeAll { it.path in paths }
        index = (index - before).coerceAtMost(items.size - 1).coerceAtLeast(0)
    }

    // dialogs and popups turn with a photo shown sideways (see Turns)
    override val turn get() = overlayFrame.turned

    // The marks as they are now, as they change in the move window and the shovel window too: photos of the source shown whose kind is hidden
    // leave the list, those shown again (or no longer marked) come back. The photo shown shows again when it is another one now than before.
    // showNow: show the photo that is current now when it changed (else the caller does, see marked)
    private fun syncMarks(before: Media? = current, showNow: Boolean = true) {
        marks = prefs.marks.associateByTo(LinkedHashMap()) { it.path }
        val hide = items.filterNot { visible(it.path) }
        takeOut(hide.map { it.path }.toSet())
        hidden += hide
        val back = hidden.filter { visible(it.path) }
        hidden -= back.toSet()
        putBack(back)
        // else the previews follow, as there may be none before or after it now, and its mark
        if (current != before && showNow) show() else {
            updateMenu()
            placePeeks()
        }
    }

    // how many of the folders renamed in the app (see Storage.renamed) the gallery followed already
    private var renamesSeen = Storage.renamed.size

    // Folders renamed elsewhere in the app, like in a folder browser: the gallery's files go by their new paths. The source shown renamed
    // itself is opened anew from the start screen.
    private fun followRenames() {
        val renames = Storage.renamed.toList().drop(renamesSeen)
        renamesSeen += renames.size
        if (renames.isEmpty()) return
        val move = { p: String -> renames.fold(p) { q, (from, to) -> if (q == from || q.startsWith("$from/")) to + q.removePrefix(from) else q } }
        // the same file may be in several of these lists: each moves once
        val all = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Media, Boolean>()).apply { addAll(items + hidden + readings.values.flatMap { it.found }) }
        for (m in all) m.path = move(m.path)
        moving = moving?.let(move)
        if (root != null && move(root!!) != root) {
            stopReadings()
            root = null
        }
    }

    // Marks of files that are gone, moved or deleted outside the app, are forgotten. Those on the phone are looked for each time the app comes
    // back, those on shares (a trip to the server each) once after it started (see sharesChecked); applying the marks finds any gone since.
    // Not while the marks are being applied: the files the job moves would look gone. Those it moved during the check aren't marked any more
    // after it.
    private fun forgetMissing() = lifecycleScope.launch {
        if (ApplyMarks.running(marksJob)) return@launch
        val shares = !sharesChecked
        val paths = marks.keys.filter { shares || !Storage.isSmb(it) }
        val missing = withContext(Dispatchers.IO) { paths.filterNot { runCatching { Storage.exists(it) }.getOrDefault(true) } }.toSet()
            .let { gone -> prefs.marks.mapNotNullTo(HashSet()) { it.path.takeIf { p -> p in gone } } }
        if (shares) sharesChecked = true
        if (missing.isEmpty()) return@launch
        val before = current
        prefs.updateMarks { all -> all.filter { it.path !in missing } }
        removeFromList(missing)
        syncMarks(before)
        notify("${missing.size} marked ${if (missing.size == 1) "file was" else "files were"} moved or deleted outside the app")
    }

    // the shovel window while it is open
    private var shovel: Shovel? = null

    // The marked photos, to apply or undo (see Shovel). Files that left the source shown leave the list; moved ones that went somewhere in it
    // come in there. Once it closes, a source that was deleted as it was left empty is picked anew, as is one when it was opened from the start
    // screen.
    private fun openShovel() {
        startScreen?.dismiss()
        shovel = Shovel(this, changed = ::followMoves, closed = {
            shovel = null
            if (root == null || root !in prefs.sources) chooseSource()
            if (trying != null) showTryCard()
        }).apply { showJob(marksJob) }
        // trying out applying: what to do in there
        if (trying != null) showTryCard()
    }

    // Files moved or deleted (where each went, null when deleted): those that left the source shown leave the gallery, those that came into it
    // come in, and the marks are taken anew
    private fun followMoves(moved: List<Pair<String, String?>>) {
        val before = current
        removeFromList(moved.map { it.first }.toSet())
        root?.let { src -> putBack(moved.mapNotNull { it.second }.filter { it.startsWith("$src/") && Media(it).ext.let { e -> e in PHOTO_EXT || e in VIDEO_EXT } }.map(::Media)) }
        syncMarks(before)
    }

    // the job carrying out the marks (see ApplyMarks), as last heard
    private var marksJob: androidx.work.WorkInfo? = null

    // Once the job carrying out the marks is done, when the app is in front (then, or the next time): the gallery and the shovel window follow
    // what it moved, what it couldn't do is shown, and the folders it left empty are offered for deleting
    private fun applied() = lifecycleScope.launch {
        val outcome = ApplyMarks.takeOutcome(this@MainActivity) ?: return@launch
        followMoves(outcome.moved)
        shovel?.afterJob()
        val applied = "${outcome.done} ${if (outcome.done == 1) "mark" else "marks"} applied"
        if (outcome.stopped) notify("Stopped: $applied, ${prefs.marks.size} still marked") else if (outcome.done > 0) notify(applied)
        if (outcome.problems.isNotEmpty()) ask(this@MainActivity, "Couldn't apply ${if (outcome.problems.size == 1) "a mark" else "${outcome.problems.size} marks"}", outcome.problems.joinToString("\n"), "OK")
        // folders left without anything of use in them can go (see Storage.hasFiles); one with other files in it stays
        offerEmptyFolders(this@MainActivity, outcome.moved.map { it.first.substringBeforeLast('/') }.distinct(), prefs.sources)
        if (outcome.moved.isNotEmpty()) offerSync()
    }

    // After files were moved or deleted: Immich syncing with them, as switched on in its settings (see ImmichSync), unless it is already
    private suspend fun offerSync() {
        val steps = ImmichSync.steps(prefs)
        if (steps.isEmpty()) return
        val syncing = withContext(Dispatchers.IO) { runCatching { androidx.work.WorkManager.getInstance(this@MainActivity).getWorkInfosForUniqueWork(ImmichSync.WORK_NAME).get() }.getOrNull() }
            ?.lastOrNull()?.state.let { it == androidx.work.WorkInfo.State.RUNNING || it == androidx.work.WorkInfo.State.ENQUEUED }
        if (syncing) return
        if (ask(this, "Sync with Immich?", "So Immich has the photos where they are now. It does: " + ImmichSync.summary(prefs) + ". It goes on when you leave the app.", "Sync", "Not now") == DialogInterface.BUTTON_POSITIVE)
            askNotificationsForSync.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    // the notification shows how far the sync got; it runs without too
    private val askNotificationsForSync = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ImmichSync.start(this) }

    // Leaving the app: when photos are marked, first the choice of applying them (in the shovel window), leaving them for later, or staying
    private fun leave() {
        // being applied: that goes on without the app
        if (marks.isEmpty() || ApplyMarks.running(marksJob)) return finish()
        lifecycleScope.launch {
            val n = marks.size
            when (ask(this@MainActivity, "$n ${if (n == 1) "photo is" else "photos are"} marked", "Nothing happened to them yet.", "Apply…", "Don't apply yet", "Cancel")) {
                DialogInterface.BUTTON_POSITIVE -> openShovel()
                DialogInterface.BUTTON_NEGATIVE -> finish()
            }
        }
    }

    private fun onBack() {
        if (popup.isVisible) return fadeOut(popup)
        if (menu.isVisible) return menuScrim.performClick().let {}
        if (folders.isOpen) return folders.close()
        // the shovel window stays while the marks are being applied: back leaves the app then, which goes on with them
        shovel?.let { return if (it.applying) moveTaskToBack(true).let {} else it.close() }
        // back to the start screen, where back leaves the app; upright, or as the phone is held when the screen turns with it, so the shovel
        // window opened from there is too
        stopVideo()
        photoFrame.turn = 0
        for (f in listOf(overlayFrame, touchFrame, popupFrame)) f.turn = phoneTurn
        // a source read to the end isn't read again: what the gallery has of it is up to date, with the photos moved and deleted since
        val src = root
        val reading = src?.let { readings[it] }?.takeIf { it.result.isCompleted && !scanning && (items.isNotEmpty() || hidden.isNotEmpty()) }
        reading?.found?.apply {
            clear()
            addAll((items + hidden).sortedWith { a, b -> comparePaths(a.path, b.path) })
        }
        root = null
        chooseSource(keep = src.takeIf { reading != null })
    }

    private fun showPopup() {
        val m = current ?: return
        val meta = m.meta
        val accent = themeAccent
        info.show(m.path, meta?.let { placeLine(it.lat, it.lon, place(it)) }, meta, reading = meta == null, accent)
        info.thumb(m.path, cache[m], again = meta == null)
        fadeIn(popup)
    }

    private fun rotate(degrees: Int) {
        val m = current ?: return
        fadeOut(popup)
        lifecycleScope.launch {
            val result = busy(this@MainActivity, "Rotating…") { runCatching { Storage.rotate(this@MainActivity, m, degrees) } }
            result.onFailure { return@launch notify("Couldn't rotate ${m.name}: ${it.message}") }
            // one still being read would bring back the picture from before
            jobs.remove(m)?.cancel()
            cache.remove(m)
            peeks.remove(m.path)
            m.meta = null
            // shown again from the file, a video also restarts so it plays turned
            if (current == m) show() else load(m)
        }
    }

    private fun notify(text: String) {
        message.text = text
        fadeIn(message)
        ui.removeCallbacks(hideMessage)
        ui.postDelayed(hideMessage, 2000)
    }

    private val hideMessage = Runnable { fadeOut(message) }

    // overlays fade in and out like everywhere else; only going from photo to photo is instant
    private fun fadeIn(v: View) {
        v.animate().cancel()
        if (!v.isVisible) v.alpha = 0f
        v.isVisible = true
        v.animate().alpha(1f).setDuration(150).start()
    }

    private fun fadeOut(v: View) = v.animate().alpha(0f).setDuration(150).withEndAction { v.isVisible = false }.start()

    // Where the photo was taken, as shown (see Places.lookUp): from the cache, or null while it is looked up (shown again when it comes)
    private fun place(meta: Meta?): String? {
        val lat = meta?.lat ?: return null
        val lon = meta.lon ?: return null
        Places.cachedDetail(lat, lon)?.let { return it }
        lifecycleScope.launch {
            Places.lookUp(this@MainActivity, lat, lon)
            if (current?.meta == meta) render()
        }
        return null
    }

    // ---- video ----

    private fun playVideo(m: Media) {
        val p = player ?: return
        // each video starts whole
        videoZoom.reset()
        // from a share the player streams through SmbDataSource, reading only what it needs
        if (Storage.isSmb(m.path)) p.setMediaSource(ProgressiveMediaSource.Factory { SmbDataSource() }.createMediaSource(PlayerItem.fromUri(m.path)))
        else p.setMediaItem(PlayerItem.fromUri(Uri.fromFile(File(m.path))))
        p.prepare()
        p.play()
        ui.removeCallbacks(tick)
        ui.post(tick)
    }

    private fun stopVideo() {
        player?.run {
            stop()
            clearMediaItems()
        }
        ui.removeCallbacks(tick)
    }

    // play while paused, pause while playing, play again from the start at the end
    private fun updatePlayButton() {
        val p = player
        playButton.setImageResource(when {
            p?.playbackState == Player.STATE_ENDED -> R.drawable.ic_replay
            p?.isPlaying == true -> R.drawable.ic_pause
            else -> R.drawable.ic_play
        })
    }

    // the video Android couldn't play or read (see onPlayerError and load), for VLC to play it instead
    private var unplayable: String? = null

    // Either may come first, the player or reading the video's details: both say the same, with the way to VLC. A video gone since its source
    // was read just leaves the list instead (see dropGone).
    private fun cantPlay(m: Media, why: String?) = lifecycleScope.launch {
        if (isGone(m)) return@launch dropGone(m)
        if (current != m) return@launch
        unplayable = m.path
        setPlaceholder("Can't play ${m.name}" + (why?.takeIf { it.isNotBlank() }?.let { "\n$it" } ?: "") + "\n\nTap here to play it in VLC")
    }

    // the file is no longer there; false too when that can't be told (a share out of reach), so the error shows
    private suspend fun isGone(m: Media) = withContext(io) { runCatching { !Storage.exists(m.path) }.getOrDefault(false) }

    // A photo or video moved or deleted outside the app after its source was read leaves the list without a word, and its source's kept list
    // and counts, as reading the source again with its refresh button would take it out (see Storage.recount). When it is the one shown, the
    // next one shows in its place.
    private fun dropGone(m: Media) {
        if (m !in items) return
        lifecycleScope.launch(io) { Storage.recount(m.path, -1) }
        peeks.remove(m.path)
        val before = current
        removeFromList(setOf(m.path))
        if (current != before) show() else {
            updateMenu()
            placePeeks()
        }
    }

    // Old camera videos (Motion JPEG, ADPCM sound and the like) that Android can't play go to VLC, which brings its own decoders: a phone file
    // as a content link, one on a share as an smb:// link with its login, so VLC streams it from there. Without VLC, its Play Store page.
    private fun playInVlc(m: Media) {
        val uri = if (Storage.isSmb(m.path)) {
            val rest = m.path.removePrefix("smb://")
            val host = rest.substringBefore('/')
            val share = rest.substringAfter('/').substringBefore('/')
            val enc = { v: String -> Uri.encode(v) }
            val login = prefs.servers.firstOrNull { it.host.equals(host, true) && it.share.equals(share, true) }
                ?.let { s -> Secret.decrypt(s.password)?.let { pw -> "${enc(s.user)}:${enc(pw)}@" } }.orEmpty()
            Uri.parse("smb://$login$host/" + rest.substringAfter('/').split('/').joinToString("/") { enc(it) })
        } else FileProvider.getUriForFile(this, "$packageName.files", File(m.path))
        val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(m.ext) ?: "video/*"
        val vlc = Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).setPackage(VLC).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { startActivity(vlc) }.onFailure {
            notify("VLC isn't on the phone yet")
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$VLC"))) }
        }
    }

    private fun togglePlay() {
        val p = player ?: return
        when {
            p.playbackState == Player.STATE_ENDED -> {
                p.seekTo(0)
                p.play()
            }
            p.isPlaying -> p.pause()
            else -> p.play()
        }
    }

    // keeps the time and progress bar current
    private val tick = object : Runnable {
        override fun run() {
            val p = player ?: return
            if (!seeking) {
                val duration = p.duration.takeIf { it > 0 } ?: current?.meta?.durationMs ?: 0
                videoSeek.max = duration.toInt()
                videoSeek.progress = p.currentPosition.toInt()
                videoTime.text = formatTime(p.currentPosition)
                videoLength.text = formatTime(duration)
            }
            ui.postDelayed(this, 200)
        }
    }

    private fun setupVideoBar() {
        videoSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            // while dragging, jump to nearby key frames so the video itself shows preview frames quickly
            override fun onStartTrackingTouch(s: SeekBar) {
                seeking = true
                wasPlaying = player?.isPlaying == true
                player?.pause()
                player?.setSeekParameters(SeekParameters.CLOSEST_SYNC)
            }

            override fun onProgressChanged(s: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                player?.seekTo(progress.toLong())
                videoTime.text = formatTime(progress.toLong())
            }

            override fun onStopTrackingTouch(s: SeekBar) {
                player?.setSeekParameters(SeekParameters.EXACT)
                player?.seekTo(s.progress.toLong())
                if (wasPlaying) player?.play()
                seeking = false
            }
        })
    }

    companion object {
        // the marks on shares were looked for since the app started (see forgetMissing)
        private var sharesChecked = false
        // the start screen counts a source's photos and videos up to this many
        const val COUNT_LIMIT = 100
        // the chip in front of the years on the start screen that switches them all on or off
        private const val ALL_YEARS = -1
        private const val STATE_ROOT = "root"
        private const val STATE_AT = "at"
        private const val SAMSUNG_GALLERY = "com.sec.android.gallery3d"
        private const val VLC = "org.videolan.vlc"
    }
}
