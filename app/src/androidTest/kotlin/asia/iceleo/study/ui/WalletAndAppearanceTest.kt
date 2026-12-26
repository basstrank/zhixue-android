package asia.iceleo.study.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import asia.iceleo.study.data.DashboardTask
import asia.iceleo.study.data.DashboardTaskSource
import asia.iceleo.study.data.DashboardTaskStatus
import asia.iceleo.study.data.EncryptedStudySessionStore
import asia.iceleo.study.data.PointsEntry
import asia.iceleo.study.data.RechargeOrder
import asia.iceleo.study.data.RechargeTier
import asia.iceleo.study.data.StudySession
import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WalletAndAppearanceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun dashboardKeepsAvailableTasksAndOpensTheNativeRechargePageFromWallet() {
        val task = DashboardTask(
            DashboardTaskSource.CHAOXING, "fixture-task", "数据结构",
            DashboardTaskStatus.RUNNING, null, "2/5",
        )
        compose.setContent {
            ZhixueTheme {
                val context = LocalContext.current
                SignedInApp(
                    state = SessionState.SignedIn(
                        "fixture@example.com", StudySession("fixture-token", null),
                        balance = LoadState.Ready("70"),
                        dashboardTasks = mapOf(
                            DashboardTaskSource.CHAOXING to LoadState.Ready(listOf(task)),
                            DashboardTaskSource.ICVE to LoadState.Failed("接口不可用"),
                        ),
                    ),
                    model = remember { StudyViewModel(EncryptedStudySessionStore(context, "fixture-native-wallet")) },
                    snackbar = remember { SnackbarHostState() },
                    appearance = StudyAppearance.SYSTEM,
                    changeAppearance = {},
                )
            }
        }

        compose.onNodeWithText("数据结构").assertIsDisplayed()
        compose.onNodeWithText("智慧职教课程的任务暂时无法读取。").assertIsDisplayed()
        compose.onNodeWithText("查看钱包").performClick()
        compose.onNodeWithText("充值与兑换").performClick()
        compose.onNodeWithText("兑换码").assertIsDisplayed()
        compose.onNodeWithText("确认兑换").assertIsNotEnabled()
    }

    @Test
    fun nativeRechargeShowsServerPricingAndSubmitsOneTrimmedCode() {
        val tier = RechargeTier(BigDecimal("10"), BigDecimal("240"), BigDecimal("40"))
        val redemption = mutableStateOf<LoadState<BigDecimal>>(LoadState.Idle)
        var submittedCode: String? = null
        compose.setContent {
            ZhixueTheme {
                RechargeScreen(
                    RechargeState(tiers = LoadState.Ready(listOf(tier)), redemption = redemption.value),
                    refreshTiers = {},
                    clearRedemption = {},
                    redeem = { code ->
                        submittedCode = code
                        redemption.value = LoadState.Ready(BigDecimal("40"))
                    },
                )
            }
        }

        compose.onNodeWithText("240 R 点").assertIsDisplayed()
        compose.onNodeWithText("兑换码").performTextInput("  fixture-code  ")
        compose.onNodeWithText("确认兑换").assertIsDisplayed()
        compose.onNodeWithText("确认兑换").performClick()
        compose.runOnIdle { assertEquals("fixture-code", submittedCode) }
        compose.onNodeWithText("兑换成功，40 R 点已到账。").assertIsDisplayed()
        compose.onNodeWithText("确认兑换").assertIsNotEnabled()
    }

    @Test
    fun shortWalletRevealsTheFullSuccessMessageAfterSubmission() {
        checkShortWalletResult(LoadState.Ready(BigDecimal("40")), "兑换成功，40 R 点已到账。")
    }

    @Test
    fun shortWalletRevealsTheFullErrorAfterSubmission() {
        val message = "兑换码已失效，请核对兑换码后重新输入。如果仍然无法兑换，请联系管理员。"
        checkShortWalletResult(LoadState.Failed(message), message)
    }

    private fun checkShortWalletResult(result: LoadState<BigDecimal>, message: String) {
        val redemption = mutableStateOf<LoadState<BigDecimal>>(LoadState.Idle)
        val tier = RechargeTier(BigDecimal("10"), BigDecimal("240"), BigDecimal("40"))
        compose.setContent {
            ZhixueTheme {
                Box(Modifier.height(360.dp).testTag("shortWallet")) {
                    RechargeScreen(
                        RechargeState(tiers = LoadState.Ready(listOf(tier)), redemption = redemption.value),
                        refreshTiers = {},
                        clearRedemption = {},
                        redeem = { redemption.value = LoadState.Loading },
                        balance = LoadState.Ready("70"),
                    )
                }
            }
        }
        compose.onNodeWithText("兑换码").performScrollTo().performTextInput("fixture-code")
        compose.onNodeWithText("确认兑换").performScrollTo().performClick()
        compose.onNodeWithText("正在兑换…").assertExists()
        compose.runOnIdle { redemption.value = result }
        // No test scroll after submitting. The screen must reveal the whole receipt itself.
        val viewport = compose.onNodeWithTag("shortWallet").getUnclippedBoundsInRoot()
        val receipt = compose.onNodeWithText(message).assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("Receipt $receipt outside $viewport",
            receipt.top >= viewport.top && receipt.bottom <= viewport.bottom + 1.dp)
    }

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
    fun walletRetriesOnlyTheFailedHistoryAndKeepsOtherRecordsVisible() {
        val ledger = PointsEntry("recharge", BigDecimal("50"), BigDecimal("70"), "")
        val order = RechargeOrder("fixture-order", "paid", BigDecimal("2.5"), BigDecimal("50"), "")
        val history = mutableStateOf(WalletHistory(LoadState.Ready(listOf(ledger)), LoadState.Failed("读取订单失败")))
        val retriedSections = mutableListOf<String>()
        var fullRefreshes = 0
        compose.setContent {
            ZhixueTheme {
                WalletScreen(
                    balance = LoadState.Ready("70"),
                    history = history.value,
                    refresh = { fullRefreshes++ },
                    openRecharge = {},
                    retryLedger = {
                        retriedSections += "ledger"
                        history.value = history.value.copy(ledger = LoadState.Loading)
                    },
                    retryOrders = {
                        retriedSections += "orders"
                        history.value = history.value.copy(orders = LoadState.Loading)
                    },
                )
            }
        }

        compose.onNodeWithText("+50 R 点").assertIsDisplayed()
        compose.onNodeWithText("充值记录").performClick()
        compose.onNodeWithText("读取订单失败").assertIsDisplayed()
        compose.onNodeWithText("重试").performClick()
        compose.onNodeWithText("正在读取记录").assertIsDisplayed()
        compose.onNodeWithText("账变明细").performClick()
        compose.onNodeWithText("+50 R 点").assertIsDisplayed()

        compose.runOnIdle {
            history.value = WalletHistory(LoadState.Failed("读取账变失败"), LoadState.Ready(listOf(order)))
        }
        compose.onNodeWithText("读取账变失败").assertIsDisplayed()
        compose.onNodeWithText("重试").performClick()
        compose.onNodeWithText("正在读取记录").assertIsDisplayed()
        compose.onNodeWithText("充值记录").performClick()
        compose.onNodeWithText("2.5 元").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(listOf("orders", "ledger"), retriedSections)
            assertEquals(0, fullRefreshes)
        }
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
