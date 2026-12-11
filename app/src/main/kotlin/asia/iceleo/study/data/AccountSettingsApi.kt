package asia.iceleo.study.data

import org.json.JSONObject

internal data class AccountProfile(val email: String, val username: String, val hasPassword: Boolean)

internal data class QqAccountBinding(val enabled: Boolean, val binding: QqIdentity?)

internal data class QqIdentity(val nickname: String, val maskedOpenId: String, val createdAt: String)

internal data class WechatSettings(
    val configured: Boolean,
    val bound: Boolean,
    val maskedUid: String,
    val enabled: Boolean,
)

internal data class WechatPushUpdate(val enabled: Boolean, val confirmed: Boolean)

internal class WechatBindingQr(val code: String, val imageUrl: String)

internal data class WechatBinding(val maskedUid: String)

internal class VaultItem(
    val id: String,
    val platform: String,
    val username: String,
    val password: String,
    val updatedAt: String,
)

internal class AccountSettingsApi(private val api: StudyApi, private val token: String) {
    suspend fun profile(): AccountProfile = request("/auth/account").let {
        AccountProfile(it.text("email"), it.text("username"), it.requiredBoolean("has_password"))
    }

    suspend fun updateEmail(email: String): String {
        val requestedEmail = email.trim()
        if (accountEmailError(requestedEmail) != null) throw StudyApiException(ApiProblem.REJECTED)

        val response = request("/auth/account/email", "POST", JSONObject().put("email", requestedEmail))
        val responseEmail = if (response.isNull("email")) null else {
            response.opt("email") as? String ?: invalidAccountResponse()
        }
        val confirmedEmail = (responseEmail?.takeUnless(String::isBlank) ?: profile().email).trim()
        if (accountEmailError(confirmedEmail) != null) invalidAccountResponse()
        if (!confirmedEmail.equals(requestedEmail, ignoreCase = true)) throw StudyApiException(ApiProblem.REJECTED)
        return confirmedEmail
    }

    suspend fun updatePassword(currentPassword: String, newPassword: String) {
        request(
            "/auth/account/password", "POST",
            JSONObject().put("old_password", currentPassword).put("new_password", newPassword),
        )
    }

    suspend fun qqBinding(): QqAccountBinding = request("/auth/qq/binding").let { result ->
        val binding = result.optJSONObject("binding")?.let {
            QqIdentity(it.text("nickname"), it.text("openid").maskOpenId(), it.text("created_at"))
        }
        QqAccountBinding(result.requiredBoolean("enabled"), binding)
    }

    suspend fun unbindQq() {
        request("/auth/qq/bind", "DELETE")
    }

    suspend fun wechat(): WechatSettings = request("/wxpusher/config").let {
        WechatSettings(it.requiredBoolean("configured"), it.optBoolean("bound"), it.text("uid_masked"), it.optBoolean("receive_enabled"))
    }

    suspend fun enableWechat(enabled: Boolean): WechatPushUpdate {
        val response = request("/wxpusher/enable", "POST", JSONObject().put("enabled", enabled))
        val current = response.requiredBoolean("receive_enabled")
        return WechatPushUpdate(enabled = current, confirmed = current == enabled)
    }

    suspend fun bindWechatByUid(uid: String): WechatBinding =
        request("/wxpusher/bind-manual", "POST", JSONObject().put("uid", uid)).let {
            WechatBinding(it.text("uid_masked"))
        }

    suspend fun startWechatQr(): WechatBindingQr = request("/wxpusher/bind-qrcode", "POST").let {
        WechatBindingQr(it.requiredText("code"), it.requiredText("qrcode_url"))
    }

    suspend fun wechatScanStatus(code: String): WechatBinding? =
        request("/wxpusher/scan-status?code=${encodeParameter(code)}").let {
            if (it.requiredBoolean("bound")) WechatBinding(it.text("uid_masked")) else null
        }

    suspend fun unbindWechat() {
        request("/wxpusher/unbind", "POST")
    }

    suspend fun sendWechatTest() {
        request("/wxpusher/test", "POST")
    }

    suspend fun vaultItems(): List<VaultItem> = request("/vault").objects("items").map {
        VaultItem(
            id = it.recordId(),
            platform = it.requiredText("platform"),
            username = it.requiredText("username"),
            password = it.opt("password") as? String ?: invalidAccountResponse(),
            updatedAt = it.text("updated_at"),
        )
    }.distinctBy(VaultItem::id)

    suspend fun deleteVaultItem(id: String) {
        if (!id.isRecordId()) throw StudyApiException(ApiProblem.REJECTED)
        request("/vault/${encodeParameter(id)}", "DELETE")
    }

    private suspend fun request(path: String, method: String = "GET", body: JSONObject? = null): JSONObject {
        val response = api.nativeRequest(path = path, method = method, token = token, body = body) as? JSONObject
            ?: invalidAccountResponse()
        if (response.opt("status") == false || response.opt("success") == false) {
            throw StudyApiException(ApiProblem.REJECTED)
        }
        return response
    }
}

private fun JSONObject.text(field: String): String = (opt(field) as? String).orEmpty()

private fun JSONObject.requiredText(field: String): String = text(field).takeIf(String::isNotBlank) ?: invalidAccountResponse()

private fun JSONObject.requiredBoolean(field: String): Boolean = opt(field) as? Boolean ?: invalidAccountResponse()

private fun JSONObject.objects(field: String): List<JSONObject> {
    val array = optJSONArray(field) ?: invalidAccountResponse()
    return List(array.length()) { index -> array.optJSONObject(index) ?: invalidAccountResponse() }
}

private fun JSONObject.recordId(): String = when (val id = opt("id")) {
    is String, is Number -> id.toString().takeIf(String::isRecordId) ?: invalidAccountResponse()
    else -> invalidAccountResponse()
}

private fun String.isRecordId(): Boolean = isNotBlank() && this != "." && this != ".."

private fun String.maskOpenId(): String = when {
    isBlank() -> ""
    length <= 10 -> "…"
    else -> "${take(6)}…${takeLast(4)}"
}

private fun invalidAccountResponse(): Nothing = throw StudyApiException(ApiProblem.INVALID_RESPONSE)
