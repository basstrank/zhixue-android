package asia.iceleo.study

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import asia.iceleo.study.ui.LocalStudyDarkTheme
import asia.iceleo.study.ui.StudyApp
import asia.iceleo.study.ui.StudyAppearance
import asia.iceleo.study.ui.VaultPasswordClipboard
import asia.iceleo.study.ui.ZhixueTheme

class MainActivity : ComponentActivity() {
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) VaultPasswordClipboard.clearExpired(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val preferences = getSharedPreferences("settings", MODE_PRIVATE)
        var appearance by mutableStateOf(StudyAppearance.fromPreference(preferences.getString("appearance", null)))
        setContent {
            ZhixueTheme(appearance) {
                val dark = LocalStudyDarkTheme.current
                SideEffect {
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = !dark
                        isAppearanceLightNavigationBars = !dark
                    }
                }
                StudyApp(
                    appearance = appearance,
                    changeAppearance = { choice ->
                        appearance = choice
                        preferences.edit().putString("appearance", choice.name).apply()
                    },
                )
            }
        }
    }
}
