package io.github.floydheld.makememories

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager

// Android 17 blocks connections to the home network (Immich, SMB) unless "Nearby devices" is allowed; blocked TCP connects just time out
object LocalNetwork {
    const val PERMISSION = Manifest.permission.ACCESS_LOCAL_NETWORK
    const val HINT = "Make Memories may not use the home network. Allow it in Android's settings: Apps › Make Memories › Permissions › Nearby devices."

    fun granted(context: Context) = context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED
}
