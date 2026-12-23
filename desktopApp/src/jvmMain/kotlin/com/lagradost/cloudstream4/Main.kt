package com.lagradost.cloudstream4

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import com.lagradost.cloudstream4.compose.BlackButton
import com.lagradost.cloudstream4.compose.LocalFocusOutlineDefault
import com.lagradost.cloudstream4.compose.WhiteButton
import com.lagradost.cloudstream4.generated.resources.Res
import com.lagradost.cloudstream4.generated.resources.app_name
import com.lagradost.cloudstream4.generated.resources.default_icon
import com.lagradost.cloudstream4.generated.resources.preview
import com.lagradost.cloudstream4.theme.CloudStreamTheme
import com.lagradost.cloudstream4.theme.CloudStreamThemeMode
import com.lagradost.api.Log
import com.mihon.presentation.settings.widget.SwitchPreferenceWidget
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

fun main() {
    // 2b: pastikan folder prefs/cookie + logs terbentuk sejak start.
    AppPaths.roamingDir.mkdirs()
    AppPaths.logsDir.mkdirs()
    AppPaths.cacheDir.mkdirs()
    Log.i(
        "Desktop",
        "CloudStream desktop start version=1.0.3 dataDir=" + AppPaths.roamingDir.absolutePath +
            " logsDir=" + AppPaths.logsDir.absolutePath +
            " appdataEnv=" + (System.getenv("APPDATA") ?: "<null>") +
            " localAppdataEnv=" + (System.getenv("LOCALAPPDATA") ?: "<null>")
    )
    application {
    Window(
        onCloseRequest = {
            // Flush preference sebelum keluar: save ter-debounce 300ms,
            // tanpa ini toggle yang baru diubah bisa hilang saat ditutup.
            flushDesktopPreferences()
            exitApplication()
        },
        title = stringResource(Res.string.app_name),
        icon = painterResource(Res.drawable.default_icon)
    ) {
        CloudStreamTheme(mode = CloudStreamThemeMode.Dark) {
            CompositionLocalProvider(LocalFocusOutlineDefault provides false) {
                Scaffold(
                    containerColor = MaterialTheme.colorScheme.background,
                    contentColor = MaterialTheme.colorScheme.onBackground
                ) {
                    Column {
                        Text("Hello, World!")
                        Row {
                            WhiteButton("Hello in White") {
                            }
                            BlackButton("Hello in Black") {
                            }
                        }
                        // Toggle stub terhubung ke preference persisten asli
                        // (DesktopPreferenceStore JSON %APPDATA%), bukan
                        // remember lokal: nilai bertahan sesudah restart.
                        val settings = rememberAppSettings()
                        val togglePref = settings.ui.showClock
                        var checked by remember { mutableStateOf(togglePref.get()) }
                        // Diagnostik 2b: nilai terbaca pas startup (metadata saja).
                        remember { Log.i("Desktop", "toggle startup value=" + checked); true }
                        SwitchPreferenceWidget(
                            title = "hello", subtitle = "world", icon = painterResource(
                                Res.drawable.preview
                            ),
                            checked = checked,
                            onCheckedChanged = {
                                checked = it
                                togglePref.set(it)
                                // Tulis sinkron sekarang, jangan andalkan
                                // debounce/flush tutup: bukti di disk seketika.
                                flushDesktopPreferences()
                                Log.i("Desktop", "toggle written value=" + it)
                            }
                        )
                    }
                }
            }

        }
    }
}
}
