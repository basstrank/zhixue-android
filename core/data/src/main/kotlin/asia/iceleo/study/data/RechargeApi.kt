package asia.iceleo.study.data

import java.math.BigDecimal
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

enum class PaymentMethod(val code: String, val label: String) {
    ALIPAY("alipay", "支付宝"),
    WECHAT("wxpay", "微信支付"),
}

/** Keep the signed URL out of logs, saved UI state and order history. */
class RechargeCheckout internal constructor(
    val order: RechargeOrder,
    val method: PaymentMethod,
    val paymentUrl: String?,
)

val RechargeTier.canPayOnline: Boolean
    get() = amountYuan in BigDecimal.ONE..BigDecimal(10_000) && amountYuan.stripTrailingZeros().scale() <= 0 &&
        totalPoints.signum() > 0

suspend fun StudyApi.paymentMethods(token: String): List<PaymentMethod> {
    val response = nativeRequest("/pay/methods", token = token) as? JSONObject ?: invalidPayment()
    return when (response.opt("enabled")) {
        false -> emptyList()
        true -> PaymentMethod.entries.filter { response.opt(it.code) == true }
        else -> invalidPayment()
    }
}

suspend fun StudyApi.createRecharge(
    token: String,
    tier: RechargeTier,
    method: PaymentMethod,
): RechargeCheckout {
    if (!tier.canPayOnline) throw StudyApiException(ApiProblem.REJECTED, message = "该套餐暂不支持在线充值。")
    val amount = tier.amountYuan.intValueExact()
    val body = JSONObject().put("amount_yuan", amount).put("pay_type", method.code)
    try {
        val reply = nativeRequest("/pay/create", "POST", token, body) as? JSONObject ?: invalidPayment()
        val number = reply.opt("order_no") as? String ?: invalidPayment()
        val points = readAmount(reply.opt("total_points"))
        if (!number.matches(Regex("[A-Za-z0-9_-]{1,64}")) ||
            readAmount(reply.opt("amount_yuan")).compareTo(tier.amountYuan) != 0 ||
            points.compareTo(tier.totalPoints) != 0
        ) invalidPayment()
        val url = when (reply.opt("status")) {
            "manual" -> null
            "pending" -> validatedPaymentUrl(reply.opt("pay_url") as? String ?: invalidPayment(), number, amount, method)
            else -> invalidPayment()
        }
        val order = RechargeOrder(number, "pending", tier.amountYuan, points, reply.optString("created_at"))
        return RechargeCheckout(order, method, url)
    } catch (error: StudyApiException) {
        when {
            error.httpStatus == 401 -> throw StudyApiException(ApiProblem.SESSION_EXPIRED, 401)
            error.httpStatus == 422 -> throw StudyApiException(
                ApiProblem.REJECTED, 422, "套餐或支付方式已变更，请刷新后重新选择。",
            )
            error.problem in setOf(ApiProblem.SESSION_EXPIRED, ApiProblem.RATE_LIMITED, ApiProblem.OFFLINE) -> throw error
            else -> throw StudyApiException(
                ApiProblem.UNCONFIRMED_WRITE, error.httpStatus,
                "无法确认充值订单，请先查看充值记录，避免重复付款。",
            )
        }
    }
}

/** Validate the gateway and order binding without changing any signed query bytes. */
private fun validatedPaymentUrl(raw: String, number: String, amount: Int, method: PaymentMethod): String {
    if (raw.length > 8192) invalidPayment()
    val uri = secureWebUrl(raw) ?: invalidPayment()
    if (!uri.rawAuthority.equals("mzf.net.cn", ignoreCase = true) ||
        uri.rawPath != "/xpay/epay/submit.php" || uri.rawFragment != null
    ) invalidPayment()
    val url = raw.toHttpUrlOrNull() ?: invalidPayment()
    fun field(name: String) = url.queryParameterValues(name).singleOrNull()?.takeIf { it.isNotBlank() }
        ?: invalidPayment()
    if (field("out_trade_no") != number || field("type") != method.code || field("money") != "$amount.00") {
        invalidPayment()
    }
    field("sign")
    field("pid")
    return raw
}

private fun invalidPayment(): Nothing = throw StudyApiException(ApiProblem.INVALID_RESPONSE)
