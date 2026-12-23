package com.lagradost.cloudstream4

import androidx.compose.runtime.Composable

/** Desktop: preference persisten JSON di %APPDATA%\\CloudStreamDesktop (2b). */
private val desktopPreferenceStore = DesktopPreferenceStore(AppPaths.preferencesFile)
internal val settings = AppSettings(preferences = desktopPreferenceStore)

@Composable
actual fun rememberAppSettings(): AppSettings {
    return settings
}

/** Flush preference ter-debounce sebelum aplikasi ditutup. */
fun flushDesktopPreferences() {
    desktopPreferenceStore.flush()
}

/** Dipanggil eksplisit dari main() supaya store pasti ter-instantiate
 *  dan preferences.json terbentuk sejak start, bukan nunggu toggle. */
fun initDesktopPreferences() {
    desktopPreferenceStore.ensureFileAndLogStartup(settings.ui.showClock.key())
}
