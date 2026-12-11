package asia.iceleo.study.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import asia.iceleo.study.data.StudyPage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SignInScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun registrationAndRecoveryCanOpenWithoutEnteringAnEmailOrPassword() {
        val destinations = mutableListOf<StudyPage>()
        compose.setContent {
            ZhixueTheme {
                SignInScreen(
                    state = SessionState.SignedOut(),
                    signIn = { _, _ -> error("Opening another screen should not submit the password form") },
                    openPage = { destinations.add(it) },
                )
            }
        }

        compose.onNodeWithText("创建账号").assertIsDisplayed().performClick()
        compose.onNodeWithText("找回密码").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf(StudyPage.REGISTER, StudyPage.RECOVER_PASSWORD), destinations) }
    }

    @Test
    fun registrationAndRecoveryAreDisabledWhilePasswordSignInIsRunning() {
        compose.setContent {
            ZhixueTheme {
                SignInScreen(
                    state = SessionState.SignedOut(busy = true),
                    signIn = { _, _ -> },
                    openPage = { error("Another sign-in is already running") },
                )
            }
        }

        compose.onNodeWithText("创建账号").assertIsNotEnabled()
        compose.onNodeWithText("找回密码").assertIsNotEnabled()
    }

    @Test
    fun signInShowsEmailFeedbackAndAcceptsAnAddressWithAnApostrophe() {
        val submissions = mutableListOf<Pair<String, String>>()
        val email = "o'neill@example.com"
        val password = "fixture-password"
        compose.setContent {
            ZhixueTheme {
                SignInScreen(
                    state = SessionState.SignedOut(),
                    signIn = { address, enteredPassword -> submissions.add(address to enteredPassword) },
                    openPage = {},
                )
            }
        }

        compose.onNodeWithText("邮箱").performTextInput("invalid-address")
        compose.onNodeWithText("密码").performTextInput(password)
        compose.onNodeWithText("登录").performScrollTo().performClick()
        compose.onNodeWithText("请输入有效的邮箱地址。").assertExists()
        compose.runOnIdle { assertEquals(emptyList<Pair<String, String>>(), submissions) }

        compose.onNodeWithText("邮箱").performScrollTo().performTextReplacement(email)
        compose.onNodeWithText("登录").performScrollTo().performClick()
        compose.onNodeWithText("请输入有效的邮箱地址。").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(email to password), submissions) }
    }
}
