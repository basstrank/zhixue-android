package asia.iceleo.study.data

import java.math.BigDecimal
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

const val FEEDBACK_MAX_IMAGES = 3
const val FEEDBACK_MAX_IMAGE_BYTES = 2 * 1024 * 1024
const val FEEDBACK_MAX_TEXT = 2_000
val feedbackImageTypes = setOf("image/jpeg", "image/png", "image/webp")
private const val FEEDBACK_HISTORY_CHAR_LIMIT = 9 * 1024 * 1024

data class StudyUpload(val name: String, val mimeType: String, val bytes: ByteArray) {
    fun base64(): String = Base64.getEncoder().encodeToString(bytes)
}

class AccountServicesApi(private val api: StudyApi, private val token: String) {
    suspend fun shopConfig(): ShopConfig = readShopConfig(get("/shop/config"))

    suspend fun shopBalance(): BigDecimal = get("/shop/balance").decimal("available")
        ?: invalidServiceResponse()

    suspend fun shopOrders(): List<ShopOrder> = get("/shop/orders/mine?limit=50").items("items").map { item ->
        ShopOrder(
            number = item.text("order_no"),
            platform = item.text("platform_name"),
            distance = item.text("km"),
            amount = item.decimal("amount") ?: invalidServiceResponse(),
            status = item.text("status"),
            failure = item.text("fail_reason"),
            createdAt = item.text("created_at"),
            customValues = buildMap {
                val values = item.optJSONObject("custom_values") ?: return@buildMap
                for (name in values.keys()) {
                    val selections = values.optJSONArray(name)?.textItems()
                        ?: listOfNotNull(values.text(name).takeIf(String::isNotBlank))
                    if (selections.isNotEmpty()) put(name, selections)
                }
            },
        )
    }

    suspend fun inviteLink(): String? = get("/invite/info").text("invite_code").takeIf(String::isNotBlank)
        ?.let { "$STUDY_ORIGIN$STUDY_REGISTER_PATH?invite=${encodeParameter(it)}" }

    suspend fun inviteRecords(): InviteRecords {
        val payload = get("/invite/invitees")
        val overview = payload.optJSONObject("overview") ?: JSONObject()
        return InviteRecords(
            invited = overview.optInt("invited"),
            completed = overview.optInt("taskDone"),
            rewarded = overview.optInt("rewarded"),
            truncated = payload.optBoolean("truncated"),
            people = payload.items("list").map {
                InvitePerson(
                    name = it.text("username"),
                    email = it.text("email"),
                    registeredAt = it.text("createdAt"),
                    completed = it.optBoolean("taskDone"),
                    rewarded = it.optBoolean("rewarded"),
                    rewardPoints = it.text("rewardPoints"),
                )
            },
        )
    }

    suspend fun feedbackRecords(): FeedbackRecords {
        val payload = readFeedbackHistory()
        val records = payload.items("items").map { item ->
            val images = item.optJSONArray("images")?.textItems().orEmpty()
            val replies = item.items("replies", required = false).map {
                FeedbackReply(it.text("admin"), it.text("content"), it.text("created_at"))
            }
            FeedbackRecord(
                id = item.text("id"),
                content = item.text("content"),
                suggestion = item.text("suggestion"),
                status = item.text("status"),
                createdAt = item.text("created_at"),
                rewardPoints = item.decimal("reward_points")?.takeIf { it.signum() > 0 },
                images = images,
                imageCount = item.optInt("image_count", images.size),
                replies = replies,
                replyCount = item.optInt("reply_count", replies.size),
            )
        }
        return FeedbackRecords(payload.optInt("total", records.size), records)
    }

    private suspend fun readFeedbackHistory(): JSONObject {
        var recordLimit = 50
        while (true) {
            try {
                return api.nativeRequest(
                    "/feedback?limit=$recordLimit", token = token, responseCharLimit = FEEDBACK_HISTORY_CHAR_LIMIT,
                ) as? JSONObject ?: invalidServiceResponse()
            } catch (error: StudyApiException) {
                if (error.problem != ApiProblem.RESPONSE_TOO_LARGE || recordLimit == 1) throw error
                recordLimit = if (recordLimit == 50) 10 else 1
            }
        }
    }

    suspend fun submitFeedback(
        content: String,
        suggestion: String,
        images: List<StudyUpload>,
        onRequestBodySent: (() -> Unit)? = null,
    ) {
        val trimmedContent = content.trim()
        val trimmedSuggestion = suggestion.trim()
        // Validation failures are reported as API problems, not thrown as IllegalArgumentExceptions:
        // the caller runs in a view-model coroutine where only StudyApiException is handled.
        if (trimmedContent.isEmpty() || trimmedContent.length > FEEDBACK_MAX_TEXT ||
            trimmedSuggestion.length > FEEDBACK_MAX_TEXT || images.any { it.mimeType !in feedbackImageTypes }
        ) throw StudyApiException(ApiProblem.REJECTED)
        if (images.size > FEEDBACK_MAX_IMAGES || images.any { it.bytes.size !in 1..FEEDBACK_MAX_IMAGE_BYTES }) {
            throw StudyApiException(ApiProblem.REQUEST_TOO_LARGE)
        }
        val body = withContext(Dispatchers.Default) {
            JSONObject().put("content", trimmedContent)
                .put("suggestion", trimmedSuggestion.takeIf(String::isNotEmpty) ?: JSONObject.NULL)
                .put("images", JSONArray(images.map { "data:${it.mimeType};base64,${it.base64()}" }))
        }
        val result = api.nativeRequest(
            "/feedback", method = "POST", token = token, body = body, onRequestBodySent = onRequestBodySent,
        ) as? JSONObject ?: invalidServiceResponse()
        val confirmed = result.opt("status") == true || result.opt("success") == true || result.text("id").isNotBlank()
        if (!confirmed) invalidServiceResponse()
    }

    suspend fun contactInfo(): StudyContact? {
        val payload = get("/site/contact")
        if (!payload.optBoolean("enabled")) return null
        val items = payload.items("items", required = false).map {
            ContactItem(it.text("label"), it.text("value"), it.text("type").ifBlank { "copy" })
        }.filter { it.value.isNotBlank() }
        val image = payload.optJSONObject("image")?.let {
            val mime = it.text("mime").ifBlank { "image/png" }
            val data = it.text("data")
            if (data.isBlank()) null else ContactImage("data:$mime;base64,$data", it.text("caption"))
        }
        if (items.isEmpty() && image == null) return null
        return StudyContact(payload.text("page_title").ifBlank { "联系我们" }, payload.text("subtitle"), items, image)
    }

    private suspend fun get(path: String): JSONObject = api.nativeRequest(path, token = token) as? JSONObject
        ?: invalidServiceResponse()
}

data class ShopConfig(
    val enabled: Boolean,
    val platforms: List<String>,
    val fields: List<ShopField>,
)

data class ShopField(
    val key: String,
    val label: String,
    val options: Map<String, String>,
)

data class ShopOrder(
    val number: String,
    val platform: String,
    val distance: String,
    val amount: BigDecimal,
    val status: String,
    val failure: String,
    val createdAt: String,
    val customValues: Map<String, List<String>>,
)

internal fun readShopConfig(payload: JSONObject): ShopConfig {
    val enabled = payload.opt("enabled") as? Boolean ?: invalidServiceResponse()
    return ShopConfig(
        enabled = enabled,
        platforms = payload.items("platforms", required = false)
            .filter { it.optBoolean("enabled") }
            .map { it.text("name") }.filter(String::isNotBlank),
        fields = payload.items("select_fields", required = false).map {
            val options = it.items("options", required = false).associate { option ->
                option.text("value") to option.text("label")
            }.filter { (value, label) -> value.isNotBlank() && label.isNotBlank() }
            ShopField(it.text("key"), it.text("label"), options)
        }.filter { it.key.isNotBlank() && it.label.isNotBlank() },
    )
}

data class InviteRecords(
    val invited: Int,
    val completed: Int,
    val rewarded: Int,
    val truncated: Boolean,
    val people: List<InvitePerson>,
)

data class InvitePerson(
    val name: String,
    val email: String,
    val registeredAt: String,
    val completed: Boolean,
    val rewarded: Boolean,
    val rewardPoints: String,
)

data class FeedbackRecords(val total: Int, val items: List<FeedbackRecord>)

data class FeedbackRecord(
    val id: String,
    val content: String,
    val suggestion: String,
    val status: String,
    val createdAt: String,
    val rewardPoints: BigDecimal?,
    val images: List<String>,
    val imageCount: Int,
    val replies: List<FeedbackReply>,
    val replyCount: Int,
)

data class FeedbackReply(val author: String, val content: String, val createdAt: String)
data class StudyContact(val title: String, val subtitle: String, val items: List<ContactItem>, val image: ContactImage?)
data class ContactItem(val label: String, val value: String, val type: String)
data class ContactImage(val source: String, val caption: String)

private fun JSONObject.items(key: String, required: Boolean = true): List<JSONObject> {
    val array = optJSONArray(key) ?: if (required) invalidServiceResponse() else return emptyList()
    return List(array.length()) { index -> array.optJSONObject(index) ?: invalidServiceResponse() }
}

private fun JSONArray.textItems(): List<String> = List(length()) { index -> opt(index).asText() }
private fun JSONObject.text(key: String): String = opt(key).asText()
private fun Any?.asText(): String = if (this is String || this is Number) toString() else ""

private fun JSONObject.decimal(key: String): BigDecimal? = text(key).safeDecimal()
private fun String.safeDecimal(): BigDecimal? = takeIf { length <= 80 }?.toBigDecimalOrNull()
    ?.takeIf { it.scale() in -50..50 }

private fun invalidServiceResponse(): Nothing = throw StudyApiException(ApiProblem.INVALID_RESPONSE)
