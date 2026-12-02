package io.github.floydheld.makememories

import android.app.Activity
import androidx.annotation.StyleRes

// Color themes the user can pick in settings. The choice is stored by enum name.
enum class AppTheme(val label: String, @param:StyleRes val style: Int) {
    Moss("Moss", R.style.Theme_MakeMemories_Moss),
    ForgetMeNot("Forget-me-not", R.style.Theme_MakeMemories_ForgetMeNot),
    Daisy("Daisy", R.style.Theme_MakeMemories_Daisy),
    Lavender("Lavender", R.style.Theme_MakeMemories_Lavender),
    Poppy("Poppy", R.style.Theme_MakeMemories_Poppy),
    Eucalyptus("Eucalyptus", R.style.Theme_MakeMemories_Eucalyptus),
    Ink("Ink", R.style.Theme_MakeMemories_Ink),
    // multi-color: a second color for titles and counts, a third for video
    Bouquet("Bouquet", R.style.Theme_MakeMemories_Bouquet),
    Wildflower("Wildflower", R.style.Theme_MakeMemories_Wildflower),
    Sunset("Sunset", R.style.Theme_MakeMemories_Sunset),
    Tide("Tide", R.style.Theme_MakeMemories_Tide),
    Aurora("Aurora", R.style.Theme_MakeMemories_Aurora),
    Autumn("Autumn", R.style.Theme_MakeMemories_Autumn);

    companion object {
        const val PREFS = "settings"
        const val KEY = "theme"

        // Call in every activity's onCreate before super.onCreate(). After the user picks a new theme, save it under KEY and call activity.recreate().
        fun applyTo(activity: Activity) {
            val name = activity.getSharedPreferences(PREFS, Activity.MODE_PRIVATE).getString(KEY, null)
            activity.setTheme(entries.firstOrNull { it.name == name }?.style ?: Moss.style)
        }
    }
}
