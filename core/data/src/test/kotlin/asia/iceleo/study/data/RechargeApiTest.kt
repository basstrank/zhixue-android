package asia.iceleo.study.data

import java.math.BigDecimal
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

class RechargeApiTest {
    private val server = MockWebServer()
    private lateinit var api: StudyApi
    private val tier = RechargeTier(BigDecimal.TEN, BigDecimal("220"), BigDecimal("20"))
    private val url = "https://mzf.net.cn/xpay/epay/submit.php?pid=1&type=wxpay&money=10.00" +
        "&out_trade_no=R123&name=%E7%9F%A5%E5%AD%A6+R&sign=fixture"

    @Before
    fun start() {
        server.start()
        api = StudyApi(server.url("/api/v1").toString())
    }

    @After
    fun stop() = server.shutdown()

    private fun respond(json: String, status: Int = 200) {
        server.enqueue(MockResponse().setBody(json).setResponseCode(status))
    }

    private fun pending(link: String = url) = JSONObject()
        .put("status", "pending").put("order_no", "R123")
        .put("amount_yuan", 10).put("total_points", "220.00")
        .put("pay_url", link).put("reused", true)

    private fun failed() = assertThrows(StudyApiException::class.java) {
        runBlocking { api.createRecharge("session", tier, PaymentMethod.WECHAT) }
    }

    @Test
    fun followsServerSwitchesAndNeverDefaultsToDisabledChannels() = runBlocking {
        respond("""{"enabled":true,"alipay":false,"wxpay":true}""")
        respond("""{"enabled":false,"alipay":true,"wxpay":true}""")
        assertEquals(listOf(PaymentMethod.WECHAT), api.paymentMethods("session"))
        assertEquals("/api/v1/pay/methods", server.takeRequest().path)
        assertEquals(emptyList<PaymentMethod>(), api.paymentMethods("session"))
    }

    @Test
    fun sendsOnlyTheSelectedAmountAndChannelAndPreservesTheOriginalLink() = runBlocking {
        respond(pending().toString())
        val result = api.createRecharge("session", tier, PaymentMethod.WECHAT)
        assertEquals("R123", result.order.number)
        assertEquals("pending", result.order.status)
        assertEquals(url, result.paymentUrl)
        assertFalse(result.toString().contains("sign="))
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/pay/create", request.path)
        assertEquals("Bearer session", request.getHeader("Authorization"))
        val fields = JSONObject(request.body.readUtf8())
        assertEquals(2, fields.length())
        assertEquals(10, fields.getInt("amount_yuan"))
        assertEquals("wxpay", fields.getString("pay_type"))
    }

    @Test
    fun neverOpensManualOrdersOrTreatsThemAsPaid() = runBlocking {
        respond(pending().put("status", "manual").toString())
        val result = api.createRecharge("session", tier, PaymentMethod.ALIPAY)
        assertNull(result.paymentUrl)
        assertEquals("pending", result.order.status)
    }

    @Test
    fun refusesUntrustedOrMismatchedCheckoutUrls() {
        listOf(
            url.replace("https:", "http:"), url.replace(".cn/", ".cn.example.org/"),
            url.replace(".cn/", ".cn:8443/"), url.replace("mzf", "name@mzf"),
            url.replace("submit.php", "other.php"), url + "#test", url + "&type=wxpay",
            url.replace("10.00", "11.00"), url.replace("wxpay", "alipay"),
            url.replace("R123", "R456"), url.substringBefore("&sign="),
        ).forEach { link ->
            respond(pending(link).toString())
            assertEquals(ApiProblem.UNCONFIRMED_WRITE, failed().problem)
        }
    }

    @Test
    fun refusesChangedPricingAndDoesNotRetryUncertainOrders() {
        respond(pending().put("total_points", 100).toString())
        respond(pending().put("amount_yuan", 18).toString())
        respond("{}", 503)
        respond("{}", 422)
        respond("{}", 401)
        repeat(3) { assertEquals(ApiProblem.UNCONFIRMED_WRITE, failed().problem) }
        assertEquals(ApiProblem.REJECTED, failed().problem)
        assertEquals(ApiProblem.SESSION_EXPIRED, failed().problem)
        assertEquals(5, server.requestCount)
    }

    @Test
    fun rejectsInvalidAmountsBeforeContactingTheServer() {
        listOf("0", "-1", "10.01", "10001").forEach { amount ->
            val invalid = tier.copy(amountYuan = BigDecimal(amount))
            assertThrows(StudyApiException::class.java) {
                runBlocking { api.createRecharge("session", invalid, PaymentMethod.ALIPAY) }
            }
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun looksUpAnExactReceiptBeyondTheTenShownInHistory() = runBlocking {
        val rows = (1..14).joinToString(",") { """{"order_no":"R$it","status":"paid","amount_yuan":10}""" }
        respond("""{"items":[$rows]}""")
        assertEquals("R13", api.rechargeOrder("session", "R13")?.number)
        val request = server.takeRequest()
        assertEquals("/api/v1/points/orders?limit=100", request.path)
        assertEquals("Bearer session", request.getHeader("Authorization"))
    }
}
