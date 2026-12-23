package com.lagradost.cloudstream4

import androidx.compose.runtime.Composable

/** Desktop: preference persisten JSON di %APPDATA%\CloudStreamDesktop (2b). */
internal val settings = AppSettings()

@Composable
actual fun rememberAppSettings(): AppSettings {
    return settings
}

fun AppSettings() : AppSettings {
    return AppSettings(preferences = DesktopPreferenceStore(AppPaths.preferencesFile))
}
