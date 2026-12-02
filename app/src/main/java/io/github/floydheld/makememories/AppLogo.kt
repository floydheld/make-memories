package io.github.floydheld.makememories

import android.content.Context
import android.content.pm.ShortcutManager
import android.graphics.BitmapFactory
import android.graphics.drawable.Drawable
import androidx.core.graphics.drawable.RoundedBitmapDrawableFactory

// The app icon's picture (a big m in a garden of flowers) as the start screen's logo, with an icon's rounded corners
fun appLogo(context: Context): Drawable {
    val bitmap = BitmapFactory.decodeResource(context.resources, R.drawable.logo_m)
    return RoundedBitmapDrawableFactory.create(context.resources, bitmap).apply { cornerRadius = bitmap.width * 28f / 200 }
}

// An earlier version put an icon of the app's own (a pinned shortcut) on the home screen as well; it only made a second icon there, so it is
// greyed out, to be removed (shortcuts can be, unlike app icons on a home screen without app list)
fun retireHomeShortcut(context: Context) {
    val sm = context.getSystemService(ShortcutManager::class.java)
    if (sm.pinnedShortcuts.any { it.id == "home" }) sm.disableShortcuts(listOf("home"), "Not needed any more: remove it")
}
