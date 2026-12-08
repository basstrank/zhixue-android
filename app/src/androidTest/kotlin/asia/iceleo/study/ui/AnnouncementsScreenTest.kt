package asia.iceleo.study.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import asia.iceleo.study.data.Announcement
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AnnouncementsScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun longAnnouncementCanBeCollapsedWithoutScrollingToItsEnd() {
        val content = (1..80).joinToString("") { "<p>公告内容第 $it 段。</p>" }
        compose.setContent {
            ZhixueTheme {
                AnnouncementsScreen(
                    state = LoadState.Ready(listOf(Announcement("测试公告", content, "2026-01-01"))),
                    retry = {},
                    openOriginal = {},
                )
            }
        }

        compose.onNodeWithText("阅读全文").performClick()
        compose.onNodeWithText("收起").assertIsDisplayed().performClick()
        compose.onNodeWithText("阅读全文").assertIsDisplayed()
    }
}
