package asia.iceleo.study.data

import java.math.BigDecimal
import java.net.URLDecoder
import org.json.JSONObject

private val accountEmailPattern = Regex("""[^\s@]+@[^\s@]+\.[^\s@]+""")
private val accountUsernamePattern = Regex("[a-z0-9]+")

internal fun accountEmailError(rawEmail: String): String? {
    val email = rawEmail.trim()
    return when {
        email.isEmpty() -> "请输入邮箱。"
        email.any(Char::isWhitespace) || !accountEmailPattern.matches(email) -> "请输入有效的邮箱地址。"
        else -> null
    }
}

internal fun accountUsernameError(rawUsername: String): String? {
    val username = rawUsername.trim()
    return when {
        username.length !in 3..30 -> "用户名需为 3–30 个字符。"
        !accountUsernamePattern.matches(username) -> "用户名只能包含小写字母和数字。"
        else -> null
    }
}

internal fun accountPasswordError(password: String): String? = when {
    password.length < 8 -> "密码至少需要 8 个字符。"
    password.none { it in 'A'..'Z' } || password.none { it in 'a'..'z' } || password.none { it in '0'..'9' } ->
        "密码需同时包含大写字母、小写字母和数字。"
    else -> null
}

internal fun registrationInvitation(rawInvitation: String): String? {
    val invitation = rawInvitation.trim()
    if (invitation.isEmpty()) return null
    if ("://" !in invitation) return invitation
    val link = secureWebUrl(invitation)?.takeIf(::isStudyOrigin) ?: return null
    if (link.path.trimEnd('/') != STUDY_REGISTER_PATH) return null
    val encodedCode = link.rawQuery.orEmpty().split('&')
        .firstOrNull { it.startsWith("invite=") }
        ?.substringAfter('=')
        ?: return null
    return URLDecoder.decode(encodedCode, Charsets.UTF_8.name()).trim().takeIf(String::isNotEmpty)
}

internal suspend fun StudyApi.registerAccount(
    username: String,
    email: String,
    password: String,
    inviteCode: String?,
): StudySession {
    val body = JSONObject()
        .put("username", username.trim())
        .put("email", email.trim())
        .put("password", password)
        .put("invite_code", inviteCode?.trim()?.takeIf(String::isNotEmpty) ?: JSONObject.NULL)
    val response = nativeRequest(path = "/auth/register", method = "POST", body = body)
    return parseStudySession(requireAccountAccessSuccess(response))
}

internal suspend fun StudyApi.sendPasswordResetCode(email: String) {
    requireAccountAccessSuccess(
        nativeRequest(
            path = "/auth/password/forgot/send-code",
            method = "POST",
            body = JSONObject().put("email", email.trim()),
        ),
    )
}

internal suspend fun StudyApi.resetAccountPassword(email: String, code: String, password: String) {
    requireAccountAccessSuccess(
        nativeRequest(
            path = "/auth/password/forgot/verify",
            method = "POST",
            body = JSONObject()
                .put("email", email.trim())
                .put("code", code.trim())
                .put("new_password", password),
        ),
    )
}

internal suspend fun StudyApi.registrationBonus(): BigDecimal? =
    (nativeRequest(path = "/points/config") as? JSONObject)
        ?.optString("register_bonus")
        ?.toBigDecimalOrNull()
        ?.takeIf { it.signum() > 0 && it.scale() in -50..50 }

private fun requireAccountAccessSuccess(payload: Any): JSONObject {
    val response = payload as? JSONObject ?: throw StudyApiException(ApiProblem.INVALID_RESPONSE)
    if (!response.optBoolean("status", true) || !response.optBoolean("success", true)) {
        throw StudyApiException(ApiProblem.REJECTED)
    }
    return response
}
