package asia.iceleo.study.ui.update

import android.app.Application
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.content.pm.PackageInfoCompat
import androidx.test.platform.app.InstrumentationRegistry
import asia.iceleo.study.data.update.UpdateOffer
import asia.iceleo.study.data.update.UpdateResponse
import asia.iceleo.study.ui.ZhixueTheme
import org.junit.Rule
import org.junit.Test

class RequiredUpdateDialogTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    @Suppress("DEPRECATION")
    fun backCannotDismissButAConfirmedWithdrawalCanReleaseTheDialog() {
        val app = compose.activity.applicationContext as Application
        val prefs = app.getSharedPreferences("app_update", 0)
        val installed = PackageInfoCompat.getLongVersionCode(app.packageManager.getPackageInfo(app.packageName, 0))
        val offer = UpdateOffer(installed + 1, "fixture", 1, "ab".repeat(32),
            "https://study.iceleo.asia/download/android/test.apk", "修复登录问题", true)
        val before = prefs.all.toMap()
        try {
            prefs.edit().clear().commit()
            var active = true
            val model = UpdateViewModel(app, { _, _ -> UpdateResponse(if (active) offer else null, 24) })
            val activity = compose.activity
            compose.setContent {
                ZhixueTheme {
                    AppUpdate(model.state.collectAsState().value, model, activity) {
                        androidx.compose.material3.Text("工作台内容")
                    }
                }
            }
            compose.waitUntil(5_000) { compose.onAllNodesWithText("立即更新").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("稍后").assertDoesNotExist()
            compose.onNodeWithText("工作台内容").assertDoesNotExist()
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.onNodeWithText("退出应用").assertIsDisplayed()
            compose.runOnIdle { active = false }
            compose.onNodeWithText("重新检查").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithText("退出应用").fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithText("立即更新").assertDoesNotExist()
            compose.onNodeWithText("工作台内容").assertExists()
        } finally {
            restoreUpdatePrefs(prefs, before)
        }
    }
}
