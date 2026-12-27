package asia.iceleo.study

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import asia.iceleo.study.notify.NotificationTarget
import asia.iceleo.study.notify.DEADLINE_OWNER
import asia.iceleo.study.ui.AppearanceViewModel
import asia.iceleo.study.ui.LocalStudyDarkTheme
import asia.iceleo.study.ui.StudyApp
import asia.iceleo.study.ui.VaultPasswordClipboard
import asia.iceleo.study.ui.ZhixueTheme
import asia.iceleo.study.ui.update.AppUpdate
import asia.iceleo.study.ui.update.InstalledUpdateAnnouncement
import asia.iceleo.study.ui.update.UpdateViewModel
import asia.iceleo.study.widget.WidgetTarget
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    /** 点击系统通知后要跳转到的刷课任务。 */
    private val notificationTarget = mutableStateOf<NotificationTarget?>(null)
    private val deadlineOwner = mutableStateOf<String?>(null)
    private val widgetTarget = mutableStateOf<WidgetTarget?>(null)

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) VaultPasswordClipboard.clearExpired(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null || savedInstanceState.getBoolean(OPEN_NOTIFICATION)) {
            notificationTarget.value = NotificationTarget.from(intent)
            deadlineOwner.value = intent.getStringExtra(DEADLINE_OWNER)
            widgetTarget.value = WidgetTarget.from(intent)
        }
        enableEdgeToEdge()
        setContent {
            val settings: AppearanceViewModel = viewModel()
            val appearance by settings.appearance.collectAsStateWithLifecycle()
            ZhixueTheme(appearance) {
                val updates: UpdateViewModel = viewModel()
                val updateState by updates.state.collectAsStateWithLifecycle()
                val dark = LocalStudyDarkTheme.current
                SideEffect {
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = !dark
                        isAppearanceLightNavigationBars = !dark
                    }
                }
                AppUpdate(updateState, updates, this) {
                    StudyApp(
                        appearance = appearance,
                        changeAppearance = settings::select,
                        checkForUpdate = { updates.check(manual = true) },
                        updateReminder = updates.reminder.collectAsStateWithLifecycle().value,
                        onSignedIn = updates::onSignedIn,
                        dashboardOverlay = {
                            if (!updateState.hasDialog) InstalledUpdateAnnouncement()
                        },
                        notificationTarget = notificationTarget.value,
                        deadlineOwner = deadlineOwner.value,
                        widgetTarget = widgetTarget.value,
                        onWidgetHandled = { widgetTarget.value = null },
                        onNotificationHandled = {
                            notificationTarget.value = null
                            deadlineOwner.value = null
                        },
                    )
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(OPEN_NOTIFICATION,
            notificationTarget.value != null || deadlineOwner.value != null || widgetTarget.value != null)
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        notificationTarget.value = NotificationTarget.from(intent)
        deadlineOwner.value = intent.getStringExtra(DEADLINE_OWNER)
        widgetTarget.value = WidgetTarget.from(intent)
    }

    private companion object {
        const val OPEN_NOTIFICATION = "pending_notification"
    }
}
