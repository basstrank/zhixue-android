package asia.iceleo.study.ui

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import asia.iceleo.study.data.EncryptedStudySessionStore
import asia.iceleo.study.data.PaymentMethod
import asia.iceleo.study.data.RechargeTier
import asia.iceleo.study.data.StudyApi
import asia.iceleo.study.data.StudySession
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.net.HttpURLConnection
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RechargeCheckoutTest {
    @get:Rule val compose = createComposeRule()
    private val submitted = CopyOnWriteArrayList<String>()
    private val paid = AtomicBoolean()
    private val launched = mutableListOf<String>()
    private val link = "https://mzf.net.cn/xpay/epay/submit.php?pid=1&type=wxpay&money=18.00&out_trade_no=TEST01&sign=fixture"
    private val receipt = """"order_no":"TEST01","amount_yuan":18,"total_points":"368""""
    private val api = StudyApi(openConnection = { url ->
        object : HttpURLConnection(url) {
            val body = ByteArrayOutputStream()
            override fun connect() = Unit
            override fun disconnect() = Unit
            override fun usingProxy() = false
            override fun getResponseCode() = 200
            override fun getOutputStream() = body
            override fun getInputStream() = when (url.path) {
                "/api/v1/points/config" -> """{"tiers":[
                    {"amount_yuan":10,"total_points":220,"bonus_points":20},
                    {"amount_yuan":18,"total_points":368,"bonus_points":48},
                    {"amount_yuan":38,"total_points":836,"bonus_points":148},
                    {"amount_yuan":58,"total_points":1247,"bonus_points":248}]}"""
                "/api/v1/pay/methods" -> """{"enabled":true,"alipay":true,"wxpay":true}"""
                "/api/v1/pay/create" -> {
                    submitted += body.toString("UTF-8")
                    """{$receipt,"status":"pending","pay_url":"$link"}"""
                }
                "/api/v1/points/orders" -> """{"items":[{$receipt,"status":"${if (paid.get()) "paid" else "pending"}"}]}"""
                "/api/v1/points/balance" -> """{"balance":${if (paid.get()) 380 else 12}}"""
                "/api/v1/points/ledger" -> """{"items":[]}"""
                else -> error("Unexpected request")
            }.byteInputStream()
        }
    })

    @Test
    fun rechargeOpensHistoryWithoutCreatingAnOrder() {
        val tiers = listOf(Triple(10, 220, 20), Triple(18, 368, 48), Triple(38, 836, 148), Triple(58, 1247, 248))
            .map { (amount, points, gift) -> RechargeTier(BigDecimal(amount), BigDecimal(points), BigDecimal(gift)) }
        val session = SessionState.SignedIn(
            "fixture@example.com", StudySession("fixture", null), balance = LoadState.Ready("120"),
            recharge = RechargeState(tiers = LoadState.Ready(tiers), methods = LoadState.Ready(PaymentMethod.entries)),
        )
        compose.setContent {
            val context = LocalContext.current
            ZhixueTheme {
                SignedInApp(
                    state = session,
                    model = remember { StudyViewModel(EncryptedStudySessionStore(context, "test-recharge-history"), api) },
                    snackbar = remember { SnackbarHostState() },
                    appearance = StudyAppearance.SYSTEM,
                    changeAppearance = {},
                )
            }
        }
        compose.onNodeWithText("查看钱包").performClick()
        compose.onNodeWithText("充值与兑换").performClick()
        compose.onNodeWithText("¥18").performClick().assertIsSelected()
        val instrument = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        if (androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("walletPreview") == "1") {
            compose.waitForIdle()
            val image = instrument.uiAutomation.takeScreenshot()
            java.io.File(instrument.targetContext.getExternalFilesDir(null), "recharge-preview.png").outputStream().use {
                image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
            image.recycle()
        }
        compose.onNodeWithText("充值记录").performClick()
        compose.onNodeWithText("充值记录").assertIsSelected()
        assertEquals(0, submitted.size)
    }

    @Test
    fun checkoutChecksTheOrderAndWaitsForServerCreditEvenAfterOpeningTheCashier() {
        compose.setContent {
            val scope = rememberCoroutineScope()
            var state by remember { mutableStateOf(WalletState()) }
            val wallet = remember {
                WalletStore(scope, api, StudySession("fixture", null), { error("unexpected expiry") }) { state = it }
            }
            LaunchedEffect(Unit) {
                wallet.refreshBalance()
                wallet.loadRechargeTiers()
            }
            ZhixueTheme {
                RechargeScreen(
                    state = state.recharge, balance = state.balance,
                    refreshTiers = wallet::loadRechargeTiers, clearRedemption = wallet::clearRedemptionResult,
                    redeem = wallet::redeemPoints,
                    startRecharge = { tier, method ->
                        wallet.startRecharge(tier, method)
                        wallet.startRecharge(tier, method)
                    },
                    closeCheckout = wallet::closeCheckout, lookupOrder = wallet::lookupOrder,
                    onPaid = { wallet.refreshBalance(force = true); wallet.refreshWallet() },
                    openCheckout = { launched += it; true },
                )
            }
        }
        waitFor("支付宝")
        compose.onNodeWithText("¥18").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithText("微信支付").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithText("确认下单  ¥18").performScrollTo().performClick()
        waitFor("订单号 TEST01")
        compose.onNodeWithText("订单状态 待支付").assertIsDisplayed()
        compose.onNodeWithText("金额不符时请勿付款", substring = true).assertExists()
        assertEquals(1, submitted.size)
        val request = JSONObject(submitted.single())
        assertEquals("wxpay", request.getString("pay_type"))
        assertEquals(18, request.getInt("amount_yuan"))
        compose.waitUntil(5_000) {
            runCatching { compose.onNodeWithText("前往支付 ¥18").assertIsEnabled() }.isSuccess
        }
        compose.onNodeWithText("前往支付 ¥18").performScrollTo().performClick()
        compose.onNodeWithText("订单状态 待支付").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf(link), launched) }
        paid.set(true)
        waitFor("订单状态 已到账")
        compose.onNodeWithText("关闭").performClick()
        waitFor("380")
        assertEquals(1, submitted.size)
    }

    private fun waitFor(text: String) = compose.waitUntil(8_000) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }
}
