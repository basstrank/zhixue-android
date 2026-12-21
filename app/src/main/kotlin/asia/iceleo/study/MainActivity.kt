package asia.iceleo.study

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import asia.iceleo.study.ui.AppearanceViewModel
import asia.iceleo.study.ui.LocalStudyDarkTheme
import asia.iceleo.study.ui.StudyApp
import asia.iceleo.study.ui.VaultPasswordClipboard
import asia.iceleo.study.ui.ZhixueTheme
import asia.iceleo.study.ui.update.AppUpdate
import asia.iceleo.study.ui.update.InstalledUpdateAnnouncement
import asia.iceleo.study.ui.update.UpdateViewModel
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) VaultPasswordClipboard.clearExpired(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val settings: AppearanceViewModel = viewModel()
            val appearance by settings.appearance.collectAsStateWithLifecycle()
            ZhixueTheme(appearance) {
                val updates: UpdateViewModel = viewModel()
                val updateState by updates.state.collectAsStateWithLifecycle()
                // Cold start, returning to the foreground and signing in all funnel through check();
                // the stored interval and snooze window decide whether a request is actually made.
                LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { updates.check() }
                val dark = LocalStudyDarkTheme.current
                SideEffect {
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = !dark
                        isAppearanceLightNavigationBars = !dark
                    }
                }
                StudyApp(
                    appearance = appearance,
                    changeAppearance = settings::select,
                    checkForUpdate = { updates.check(manual = true) },
                    onSignedIn = { updates.check() },
                    dashboardOverlay = {
                        if (!updateState.hasDialog) InstalledUpdateAnnouncement()
                    },
                )
                AppUpdate(updateState, updates, this)
            }
        }
    }
}
