package io.github.floydheld.makememories

import android.app.Activity
import android.content.Context
import android.content.res.Resources
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import androidx.core.graphics.Insets
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

// Every window of the app keeps the screen on and hides the status bar (also over the camera cutout; a swipe from the top shows it
// briefly). The navigation bar stays.
// The room to keep free at the edges: the system bars and the camera cutout, but at the top only the status bar (none while it is hidden) and
// 10 dp: the camera's hole takes only a little of that strip, so the screen uses most of it
fun WindowInsetsCompat.edges(): Insets = getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()).let { Insets.of(it.left, getInsets(WindowInsetsCompat.Type.systemBars()).top + (10 * Resources.getSystem().displayMetrics.density).toInt(), it.right, it.bottom) }

// The room kept free at the top of the gallery and its marks window for the tour's card while one of its chapters is tried out there (see
// MainActivity.showTryCard): what they show moves down below it, rather than under it. 0 otherwise.
object TryRoom {
    var top = 0
}

fun Window.hideStatusBarAndAwake() {
    addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    attributes = attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }
    WindowCompat.getInsetsController(this, decorView).apply {
        hide(WindowInsetsCompat.Type.statusBars())
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }
}

// Runs the block once just before the next frame is drawn, and lays that frame out again before drawing it: for changes that follow from a
// layout pass, which would only take effect in the one after, so they never show half done for a frame (no flicker)
fun View.beforeDraw(block: () -> Unit) {
    viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            viewTreeObserver.removeOnPreDrawListener(this)
            block()
            return false
        }
    })
}

// The app always stays in portrait. Screens turn their content 90° instead (see SidewaysFrame): clockwise (90) for the phone held with its
// left side down, counterclockwise (-90) for its right side down; and so do their dialogs and popups (see cardDialog). Only what needs the
// keyboard stays upright.
interface Turns {
    val turn: Int
}

val Activity.turn get() = (this as? Turns)?.turn ?: 0

// How the phone is held, as gravity tells, for when the screen turns with it (see Prefs.turnWith): 0 upright, 90 left side down, -90 right
// side down, already turned for lying on a cheek; null until known. It only changes when the phone is clearly held another way, within 30°
// of it; lying flat or upside down change nothing. The sensor runs only while someone listens.
object Tilt {
    var turn: Int? = null
        private set
    private val listeners = LinkedHashSet<(Int) -> Unit>()
    private var sensors: SensorManager? = null
    // the cheek lain on, if any, and the phone's angle as last read: 0 upright, 90 left side down, -90 right side down, 180 upside down
    private var with = "phone"
    private var angle: Double? = null

    // how the phone itself is held, whatever the cheek: 0 upright, 90 left side down, -90 right side down, 180 upside down; null until known
    val held: Int? get() = angle?.let { a -> listOf(0, 90, -90, 180).minBy { t -> Math.abs(((a - t) % 360 + 540) % 360 - 180) } }

    // hears the turn now (when known) and after each change
    fun listen(context: Context, l: (Int) -> Unit) {
        if (!listeners.add(l)) return
        turn?.let(l)
        if (listeners.size > 1) return
        with = Prefs(context).turnWith
        val sm = context.applicationContext.getSystemService(SensorManager::class.java)
        sensors = sm
        val s = sm.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        sm.registerListener(gravity, s, SensorManager.SENSOR_DELAY_UI)
    }

    fun stop(l: (Int) -> Unit) {
        if (!listeners.remove(l) || listeners.isNotEmpty()) return
        sensors?.unregisterListener(gravity)
        turn = null
        angle = null
    }

    // after another choice in the menu: lying on another cheek, the same angle means another turn
    fun changed(context: Context) {
        with = Prefs(context).turnWith
        update()
    }

    private val gravity = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val x = e.values[0]
            val y = e.values[1]
            // lying flat, or nearly: no telling how it is held
            if (Math.hypot(x.toDouble(), y.toDouble()) < 3) return
            angle = Math.toDegrees(Math.atan2(x.toDouble(), y.toDouble()))
            update()
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    private fun update() {
        // lying on a cheek, the head is turned too
        val a = (angle ?: return) + when (with) {
            "left" -> -90
            "right" -> 90
            else -> 0
        }
        val off = { t: Int -> Math.abs(((a - t) % 360 + 540) % 360 - 180) }
        val t = listOf(0, 90, -90, 180).minBy(off)
        if (t == 180 || off(t) > 30 || t == turn) return
        turn = t
        for (l in listeners.toList()) l(t)
    }
}
