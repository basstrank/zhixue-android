package asia.iceleo.study.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.RechargeOrder
import asia.iceleo.study.data.StudyApiException
import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RechargeOrderDetailTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun pendingReceiptDisplaysServerStatusAndUpdatesItsHistoryRow() {
        val checks = mutableListOf<String>()
        var refreshes = 0
        showPendingOrder(refresh = { refreshes++ }) { number ->
            checks += number
            pendingOrder.copy(status = "paid", totalPoints = BigDecimal("50"))
        }

        openReceipt()
        compose.onNodeWithText("订单号 fixture-order").assertIsDisplayed()
        compose.onNodeWithText("金额 2.5 元").assertIsDisplayed()
        compose.onNodeWithText("创建时间", substring = true).assertIsDisplayed()
        waitFor("订单状态 已到账")
        compose.onNodeWithText("关闭").performClick()
        compose.onNodeWithText("已到账").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(listOf("fixture-order"), checks)
            assertEquals(1, refreshes)
        }
    }

    @Test
    fun failedLookupAndMissingReceiptKeepTheLastStatusAndAllowRetry() {
        var checks = 0
        showPendingOrder {
            when (++checks) {
                1 -> throw StudyApiException(ApiProblem.NETWORK)
                2 -> null
                else -> pendingOrder.copy(status = "expired")
            }
        }

        openReceipt()
        waitFor(ApiProblem.NETWORK.message)
        compose.onNodeWithText("上次状态 待支付").assertIsDisplayed()
        compose.onNodeWithText("重试").performClick()
        waitFor("最新充值记录中未找到此订单。")
        compose.onNodeWithText("上次状态 待支付").assertIsDisplayed()
        compose.onNodeWithText("重试").performClick()
        waitFor("订单状态 已过期")
        compose.runOnIdle { assertEquals(3, checks) }
    }

    private fun showPendingOrder(refresh: () -> Unit = {}, lookup: suspend (String) -> RechargeOrder?) {
        compose.setContent {
            ZhixueTheme {
                WalletScreen(
                    balance = LoadState.Ready("50"),
                    history = WalletHistory(orders = LoadState.Ready(listOf(pendingOrder))),
                    refresh = refresh,
                    openRecharge = {},
                    lookupOrder = lookup,
                )
            }
        }
    }

    private fun openReceipt() {
        compose.onNodeWithText("充值记录").performClick()
        compose.onNodeWithText("订单 fixture-order").performClick()
        compose.onNodeWithText("充值订单详情").assertIsDisplayed()
    }

    private fun waitFor(text: String) = compose.waitUntil(timeoutMillis = 8_000) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private val pendingOrder = RechargeOrder(
        number = "fixture-order",
        status = "pending",
        amountYuan = BigDecimal("2.5"),
        totalPoints = null,
        createdAt = "2026-12-01T04:00:00Z",
    )
}
