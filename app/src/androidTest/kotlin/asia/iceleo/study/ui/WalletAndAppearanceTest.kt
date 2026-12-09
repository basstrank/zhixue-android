package asia.iceleo.study.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import asia.iceleo.study.data.PointsEntry
import asia.iceleo.study.data.RechargeOrder
import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WalletAndAppearanceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun walletSwitchesFromLedgerToRechargeOrders() {
        val ledger = PointsEntry("recharge", BigDecimal("50"), BigDecimal("70"), "")
        val order = RechargeOrder("fixture-order", "paid", BigDecimal("2.5"), BigDecimal("50"), "")
        var didOpenRecharge = false
        compose.setContent {
            ZhixueTheme {
                WalletScreen(
                    balance = LoadState.Ready("70"),
                    history = WalletHistory(LoadState.Ready(listOf(ledger)), LoadState.Ready(listOf(order))),
                    refresh = {},
                    openRecharge = { didOpenRecharge = true },
                )
            }
        }

        compose.onNodeWithText("+50 R 点").assertIsDisplayed()
        compose.onNodeWithText("余额 70").assertIsDisplayed()
        compose.onNodeWithText("充值记录").performClick()
        compose.onNodeWithText("已到账").assertIsDisplayed()
        compose.onNodeWithText("2.5 元").assertIsDisplayed()
        compose.onNodeWithText("充值与兑换").performClick()
        compose.runOnIdle { assertEquals(true, didOpenRecharge) }
    }

    @Test
    fun walletShowsAnIndependentRetryForFailedOrders() {
        var retries = 0
        compose.setContent {
            ZhixueTheme {
                WalletScreen(
                    balance = LoadState.Ready("70"),
                    history = WalletHistory(LoadState.Ready(emptyList()), LoadState.Failed("读取订单失败")),
                    refresh = { retries++ },
                    openRecharge = {},
                )
            }
        }

        compose.onNodeWithText("还没有账变记录").assertIsDisplayed()
        compose.onNodeWithText("充值记录").performClick()
        compose.onNodeWithText("读取订单失败").assertIsDisplayed()
        compose.onNodeWithText("重试").performClick()
        compose.runOnIdle { assertEquals(1, retries) }
    }

    @Test
    fun selectingAppearanceUpdatesTheThemeAndSelectedOption() {
        val appearance = mutableStateOf(StudyAppearance.SYSTEM)
        compose.setContent {
            ZhixueTheme(appearance.value) {
                Column {
                    AppearanceOptions(appearance.value) { appearance.value = it }
                    Text(if (LocalStudyDarkTheme.current) "深色主题测试" else "浅色主题测试")
                }
            }
        }

        compose.onNodeWithText("跟随系统").assertIsSelected()
        compose.onNodeWithText("深色").performClick().assertIsSelected()
        compose.onNodeWithText("深色主题测试").assertIsDisplayed()
        compose.onNodeWithText("浅色").performClick().assertIsSelected()
        compose.onNodeWithText("浅色主题测试").assertIsDisplayed()
    }
}
