package io.github.floydheld.makememories

import android.app.Activity
import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.os.Bundle
import android.os.SystemClock

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Smb.context = this
        Places.levels = Prefs(this).placeLevels
        Prefs(this).dropAppIcon()
        retireHomeShortcut(this)
        // Kept SMB connections can be dead without knowing it after the network changed or the phone slept: start fresh then,
        // instead of waiting for a timeout on first use
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = Smb.reset()
            override fun onLost(network: Network) = Smb.reset()
        })
        ImmichSync.forgetOldJobs(this)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            var started = 0
            var away = 0L
            override fun onActivityStarted(activity: Activity) {
                // the memories widget's service, in case it was stopped: only the app's screens may start it again (see MemoryWidgetService)
                if (started == 0) MemoryWidgetService.start(activity)
                if (started++ == 0 && away > 0 && SystemClock.elapsedRealtime() - away > 30_000) Thread { Smb.reset() }.start()
            }
            override fun onActivityStopped(activity: Activity) {
                if (--started == 0) away = SystemClock.elapsedRealtime()
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }
}
