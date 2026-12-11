package asia.iceleo.study.ui

import android.content.ClipboardManager
import android.os.Build
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performFirstLinkClick
import androidx.compose.ui.text.font.FontWeight
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AnnouncementContentTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun darkAnnouncementRetainsFormattingWhenAnImageIsUnavailable() {
        compose.setContent {
            ZhixueTheme(StudyAppearance.DARK) {
                AnnouncementContent(
                    """
                    <p><strong>版本更新</strong></p><p><span style="color:#000000">打开公告正文。</span></p>
                    <ol><li>安装<ul><li>安装提示</li></ul></li><li>阅读</li></ol><ul><li>应用内查看</li></ul>
                    <img src="https://example.org/announcement.png"><p>图片后的正文。</p>
                    """.trimIndent(),
                )
            }
        }

        val formattedText = compose.onNodeWithText("版本更新", substring = true).assertIsDisplayed()
            .fetchSemanticsNode().config[SemanticsProperties.Text].single()
        assertTrue(formattedText.text.contains("版本更新\n\n打开公告正文。"))
        assertTrue(formattedText.text.contains("1.\u00a0安装"))
        assertTrue(formattedText.text.contains("•\u00a0安装提示"))
        assertTrue(formattedText.text.contains("2.\u00a0阅读"))
        assertTrue(formattedText.text.contains("•\u00a0应用内查看"))
        assertTrue(formattedText.spanStyles.any { it.item.fontWeight == FontWeight.Bold && it.start == 0 && it.end == 4 })
        assertTrue(formattedText.spanStyles.none { it.item.color == Color.Black })
        compose.onNodeWithText("公告图片暂不可用").assertIsDisplayed()
        compose.onNodeWithText("图片后的正文。").assertIsDisplayed()
    }

    @Test
    fun externalLinkShowsItsAddressBeforeCopying() {
        val address = "https://example.org/guide"
        val clipboard = requireNotNull(
            InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(ClipboardManager::class.java),
        )
        val uriHandler = object : UriHandler {
            override fun openUri(uri: String) = error("公告链接离开了应用：$uri")
        }
        compose.setContent {
            CompositionLocalProvider(LocalUriHandler provides uriHandler) {
                ZhixueTheme {
                    AnnouncementContent("<p><a href='$address'>相关说明</a></p>")
                }
            }
        }

        val previousClip = compose.runOnIdle { clipboard.primaryClip }
        try {
            compose.onNodeWithText(address).assertDoesNotExist()
            compose.onNodeWithText("相关说明").performFirstLinkClick()
            compose.onNodeWithText(address).assertIsDisplayed()
            compose.runOnIdle {
                assertEquals(previousClip?.getItemAt(0)?.text, clipboard.primaryClip?.getItemAt(0)?.text)
            }
            compose.onNodeWithText("复制链接").performClick()
            compose.runOnIdle { assertEquals(address, clipboard.primaryClip?.getItemAt(0)?.text?.toString()) }
        } finally {
            compose.runOnIdle {
                if (previousClip != null) clipboard.setPrimaryClip(previousClip)
                else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) clipboard.clearPrimaryClip()
            }
        }
    }
}
