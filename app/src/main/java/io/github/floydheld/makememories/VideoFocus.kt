package io.github.floydheld.makememories

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.media3.common.Player

// The audio focus while a video plays: taken for a while (transient), so other apps' playback (music, podcasts) pauses, and resumes once
// it is given back, a second after the video stopped (so going from one video to the next doesn't let the music in between). A call or
// another app taking the focus for a while pauses the video, and it plays on after; one taking it for good pauses it.
// While a video is handed to another app (see keep), the focus stays, so the music stays paused there too.
class VideoFocus(context: Context, private val player: () -> Player?) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val ui = Handler(Looper.getMainLooper())
    private var held = false
    // paused because another app has the focus for a while, to play on when it gives it back
    private var interrupted = false
    // kept while the video is in another app (see keep)
    private var kept = false
    private val giveBack = Runnable { release() }

    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
        .setOnAudioFocusChangeListener({ change ->
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS -> {
                    held = false
                    interrupted = false
                    player()?.pause()
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> player()?.takeIf { it.playWhenReady }?.let {
                    interrupted = true
                    it.pause()
                }
                AudioManager.AUDIOFOCUS_GAIN -> if (interrupted) {
                    interrupted = false
                    player()?.play()
                }
            }
        }, ui)
        .build()

    // after the player's state changed: whether it plays (or is about to)
    fun update(p: Player) {
        val playing = p.playWhenReady && (p.playbackState == Player.STATE_BUFFERING || p.playbackState == Player.STATE_READY)
        ui.removeCallbacks(giveBack)
        if (playing) {
            interrupted = false
            if (!held) held = audio.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            // not now, as during a call
            if (!held) p.pause()
        } else if (held && !interrupted && !kept) ui.postDelayed(giveBack, 1000)
    }

    // The video goes to another app (to edit it): the focus held now stays until back (see unkeep), so the other apps' playback, paused for
    // the video, doesn't resume in between
    fun keep() {
        ui.removeCallbacks(giveBack)
        kept = true
    }

    // back from the other app, or it didn't open: given back a second after, unless a video plays here again
    fun unkeep() {
        if (!kept) return
        kept = false
        val p = player()
        if (held && !interrupted && (p == null || !p.playWhenReady || p.playbackState == Player.STATE_IDLE || p.playbackState == Player.STATE_ENDED)) ui.postDelayed(giveBack, 1000)
    }

    // the app goes to the background: the focus is given back, unless the video went to another app
    fun stop() {
        if (!kept) release()
    }

    // gives the focus back now, so the other app's playback resumes
    fun release() {
        ui.removeCallbacks(giveBack)
        interrupted = false
        kept = false
        if (held) audio.abandonAudioFocusRequest(request)
        held = false
    }
}
