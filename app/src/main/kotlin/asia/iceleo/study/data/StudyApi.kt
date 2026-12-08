package asia.iceleo.study.data

import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

internal const val STUDY_ORIGIN = "https://study.iceleo.asia"

internal data class Announcement(
    val title: String,
    val contentHtml: String,
    val publishedAt: String,
)

internal enum class ApiProblem(val message: String) {
    INVALID_CREDENTIALS("无法登录。请核对邮箱和密码。"),
    SESSION_EXPIRED("登录已过期，请重新登录。"),
    RATE_LIMITED("请求过于频繁，请稍后再试。"),
    NETWORK("无法连接知学，请检查网络后重试。"),
    SERVER("知学服务暂时不可用，请稍后再试。"),
    REJECTED("请求未被接受，请稍后再试。"),
    INVALID_RESPONSE("知学返回了无法识别的数据，请稍后再试。"),
}

internal class StudyApiException(val problem: ApiProblem) : Exception(problem.message)

internal class StudyApi(private val apiBase: String = "$STUDY_ORIGIN/api/v1") {
    suspend fun signIn(email: String, password: String): StudySession {
        val credentials = JSONObject().put("email", email).put("password", password)
        val response = request("/auth/login", body = credentials) as? JSONObject
            ?: throw StudyApiException(ApiProblem.INVALID_RESPONSE)

        val accessToken = readToken(response, "access_token") ?: readToken(response, "token")
            ?: throw StudyApiException(ApiProblem.INVALID_RESPONSE)
        return StudySession(accessToken, readToken(response, "shuake_token"))
    }

    suspend fun balance(token: String): String {
        val response = request("/points/balance", token = token) as? JSONObject
            ?: throw StudyApiException(ApiProblem.INVALID_RESPONSE)
        val amount = when (val raw = response.opt("balance")) {
            is Number, is String -> raw.toString().toBigDecimalOrNull()
            else -> null
        } ?: throw StudyApiException(ApiProblem.INVALID_RESPONSE)
        val normalized = try {
            amount.stripTrailingZeros()
        } catch (_: ArithmeticException) {
            throw StudyApiException(ApiProblem.INVALID_RESPONSE)
        }
        if (normalized.scale() !in -50..50) throw StudyApiException(ApiProblem.INVALID_RESPONSE)
        return normalized.toPlainString()
    }

    suspend fun announcements(): List<Announcement> {
        val response = request("/site/announcements") as? JSONArray
            ?: throw StudyApiException(ApiProblem.INVALID_RESPONSE)

        return List(response.length()) { index ->
            val entry = response.optJSONObject(index)
                ?: throw StudyApiException(ApiProblem.INVALID_RESPONSE)
            val title = (entry.opt("title") as? String)?.trim()?.takeIf(String::isNotEmpty)
                ?: throw StudyApiException(ApiProblem.INVALID_RESPONSE)
            Announcement(
                title = title,
                contentHtml = entry.opt("content") as? String ?: "",
                publishedAt = (entry.opt("published_at") as? String)?.takeIf(String::isNotBlank)
                    ?: (entry.opt("created_at") as? String).orEmpty(),
            )
        }
    }

    private suspend fun request(
        path: String,
        token: String? = null,
        body: JSONObject? = null,
    ): Any = withContext(Dispatchers.IO) {
        try {
            val connection = URI.create(apiBase + path).toURL().openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 12_000
                connection.readTimeout = 16_000
                connection.setRequestProperty("Accept", "application/json")

                token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
                if (body != null) {
                    val bytes = body.toString().toByteArray(Charsets.UTF_8)
                    connection.requestMethod = "POST"
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    connection.setFixedLengthStreamingMode(bytes.size)
                    connection.outputStream.use { it.write(bytes) }
                }

                val status = connection.responseCode
                if (status !in 200..299) {
                    val problem = when {
                        status == 429 -> ApiProblem.RATE_LIMITED
                        status >= 500 -> ApiProblem.SERVER
                        token != null && status == 401 -> ApiProblem.SESSION_EXPIRED
                        token != null && status in 400..499 &&
                            connection.errorStream?.readErrorCode() == "AUTH_TOKEN_EXPIRED" ->
                            ApiProblem.SESSION_EXPIRED
                        body != null && status in listOf(400, 401, 422) ->
                            ApiProblem.INVALID_CREDENTIALS
                        else -> ApiProblem.REJECTED
                    }
                    throw StudyApiException(problem)
                }
                connection.inputStream.use { JSONTokener(it.readBoundedText()).nextValue() }
            } finally {
                connection.disconnect()
            }
        } catch (_: JSONException) {
            throw StudyApiException(ApiProblem.INVALID_RESPONSE)
        } catch (_: IOException) {
            throw StudyApiException(ApiProblem.NETWORK)
        }
    }
}

private fun readToken(response: JSONObject, field: String): String? =
    (response.opt(field) as? String)?.takeIf { it.isNotEmpty() && it.all { char -> char in '!'..'~' } }

private fun InputStream.readErrorCode(): String? = try {
    (JSONTokener(readBoundedText(limit = 8192)).nextValue() as? JSONObject)?.optString("code")
} catch (_: JSONException) {
    null
} catch (_: StudyApiException) {
    null
} catch (_: IOException) {
    null
}

private fun InputStream.readBoundedText(limit: Int = 2_000_000): String = bufferedReader(Charsets.UTF_8).use { reader ->
    val output = StringBuilder()
    val buffer = CharArray(8192)
    while (true) {
        val count = reader.read(buffer)
        if (count < 0) break
        if (output.length + count > limit) {
            throw StudyApiException(ApiProblem.INVALID_RESPONSE)
        }
        output.append(buffer, 0, count)
    }
    output.toString()
}
