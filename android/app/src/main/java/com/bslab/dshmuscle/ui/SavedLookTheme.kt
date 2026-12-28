package com.bslab.dshmuscle.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.bslab.dshmuscle.PocketRepository
import com.bslab.dshmuscle.data.CustomThemePack
import com.bslab.dshmuscle.data.ThemePackStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private class SavedLook(val mode: String?, val preset: String?, val fontScale: String?, val customThemeId: String?)

/** Read straight from the preferences: a panel over another app must not open the whole repository first. */
private fun readSavedLook(context: Context): SavedLook {
    val prefs = context.applicationContext.getSharedPreferences("pocket", Context.MODE_PRIVATE)
    val preset = prefs.getString(PocketRepository.KEY_THEME_PRESET, null)
    val followsNewDefault = preset == "mist" && !prefs.getBoolean(PocketRepository.KEY_SEA_DEFAULT_APPLIED, false)
    return SavedLook(
        mode = prefs.getString(PocketRepository.KEY_THEME, null),
        preset = if (followsNewDefault) null else preset,
        fontScale = prefs.getString(PocketRepository.KEY_FONT_SCALE, null),
        customThemeId = prefs.getString(PocketRepository.KEY_CUSTOM_THEME, null),
    )
}

/** The look chosen in settings for a window that opens over other apps: colours and text size, no wallpaper. */
@Composable
fun SavedLookTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val look = remember { readSavedLook(context) }
    val pack by produceState<CustomThemePack?>(null, look) {
        val id = look.customThemeId ?: return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching { ThemePackStore(context.applicationContext).list().firstOrNull { it.id == id } }.getOrNull()
        }?.copy(backdropLight = null, backdropDark = null, isGlass = false)
    }
    PocketTheme(
        mode = ThemeMode.fromKey(look.mode),
        preset = ThemePreset.fromKey(look.preset),
        customPack = pack,
        fontScale = FontScale.fromKey(look.fontScale),
        touchRippleEnabled = false,
    ) {
        ProvideWindowLayout { content() }
    }
}
