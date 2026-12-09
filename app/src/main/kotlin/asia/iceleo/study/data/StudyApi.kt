package asia.iceleo.study.data

import java.io.IOException
import java.io.InputStream
import java.math.BigDecimal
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

internal data class PointsEntry(
    val kind: String,
    val change: BigDecimal,
    val balanceAfter: BigDecimal?,
    val createdAt: String,
)

internal data class RechargeOrder(
    val number: String,
    val status: String,
    val amountYuan: BigDecimal,
    val totalPoints: BigDecimal?,
    val createdAt: String,
)

internal enum class ApiProblem(val message: String) {
    INVALID_CREDENTIALS("无法登录。请核对邮箱和密码。"),
    SESSION_EXPIRED("登录已过期，请重新登录。"),
    RATE_LIMITED("请求过于频繁，请稍后再试。"),
    NETWORK("无法连接知学，请检查网络后重试。"),
    SERVER("知学服务暂时不可用，请稍后再试。"),
    REJECTED("请求未被接受，请稍后再试。"),
    INVALID_RESPONSE("知学返回了无法识别的数据，请稍后再试。"),
    LEARNING_ACCESS("平台授权不可用，请检查平台账号授权后重试。"),
    LEARNING_UNAVAILABLE("平台暂未提供这门课程的内容。"),
}

internal class StudyApiException(
    val problem: ApiProblem,
    val httpStatus: Int? = null,
) : Exception(problem.message)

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
        return readAmount(response.opt("balance")).toPlainString()
    }

    suspend fun pointsLedger(token: String): List<PointsEntry> {
        val response = request("/points/ledger?limit=50", token = token)
        return readRecordItems(response).map { entry ->
            PointsEntry(
                kind = (entry.opt("kind") as? String).orEmpty(),
                change = readAmount(entry.opt("amount")),
                balanceAfter = if (entry.isNull("balance_after")) null else readAmount(entry.opt("balance_after")),
                createdAt = (entry.opt("created_at") as? String).orEmpty(),
            )
        }
    }

    suspend fun rechargeOrders(token: String): List<RechargeOrder> {
        val response = request("/points/orders?limit=10", token = token)
        return readRecordItems(response).map { entry ->
            RechargeOrder(
                number = (entry.opt("order_no") as? String).orEmpty(),
                status = (entry.opt("status") as? String).orEmpty(),
                amountYuan = readAmount(entry.opt("amount_yuan")),
                totalPoints = if (entry.isNull("total_points")) null else readAmount(entry.opt("total_points")),
                createdAt = (entry.opt("created_at") as? String).orEmpty(),
            )
        }
    }

    suspend fun courses(token: String, platform: LearningPlatform): List<CourseEntry> {
        if (platform == LearningPlatform.ZHIHUISHU) {
            try {
                val groups = learningRequest("${platform.catalogPath}/grouped", token)
                return readCourses(groups, platform, grouped = true)
            } catch (exception: StudyApiException) {
                val groupedEndpointUnavailable = exception.problem == ApiProblem.REJECTED &&
                    (exception.httpStatus == 404 || exception.httpStatus == 405)
                if (!groupedEndpointUnavailable) throw exception
            }
        }
        return readCourses(learningRequest(platform.catalogPath, token), platform)
    }

    suspend fun lessons(token: String, platform: LearningPlatform, course: CourseEntry): List<LessonEntry> {
        val key = course.detailKey ?: throw StudyApiException(ApiProblem.LEARNING_UNAVAILABLE)
        val path = when (platform) {
            LearningPlatform.CHAOXING -> "/course/chapters/${encodeParameter(key)}"
            LearningPlatform.ZHIHUISHU -> "${platform.catalogPath}/${encodeParameter(key)}"
            LearningPlatform.ICVE -> {
                val icve = course.icveCourse ?: throw StudyApiException(ApiProblem.LEARNING_UNAVAILABLE)
                "/icve/chapters?${icve.query}&course_type=${encodeParameter(icve.type)}"
            }
        }
        return readLessons(learningRequest(path, token), platform)
    }

    suspend fun chaoxingAttendance(token: String): List<AttendanceEntry> =
        readChaoxingAttendance(learningRequest("/chaoxing/history", token))

    suspend fun icveAttendance(token: String, course: IcveCourse): List<AttendanceEntry> =
        readIcveAttendance(learningRequest("/icve/signs?${course.query}", token))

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

    private suspend fun learningRequest(path: String, token: String): Any {
        val response = request(path, token, learning = true)
        if (response is JSONObject) {
            if (response.expiredStudySession()) {
                throw StudyApiException(ApiProblem.SESSION_EXPIRED)
            }
            if (!response.optBoolean("logged_in", true)) {
                throw StudyApiException(ApiProblem.LEARNING_ACCESS)
            }
            if (!response.optBoolean("success", true)) {
                throw StudyApiException(ApiProblem.REJECTED)
            }
        }
        return response
    }

    private suspend fun request(
        path: String,
        token: String? = null,
        body: JSONObject? = null,
        learning: Boolean = false,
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
                        token != null && !learning && status == 401 -> ApiProblem.SESSION_EXPIRED
                        token != null && status in 400..499 &&
                            connection.errorStream?.readError()?.expiredStudySession(legacy401 = status == 401) == true ->
                            ApiProblem.SESSION_EXPIRED
                        learning && (status == 401 || status == 403) -> ApiProblem.LEARNING_ACCESS
                        body != null && status in listOf(400, 401, 422) ->
                            ApiProblem.INVALID_CREDENTIALS
                        else -> ApiProblem.REJECTED
                    }
                    throw StudyApiException(problem, httpStatus = status)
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

private fun readRecordItems(payload: Any): List<JSONObject> {
    val items = (payload as? JSONObject)?.optJSONArray("items")
        ?: throw StudyApiException(ApiProblem.INVALID_RESPONSE)
    return List(items.length()) { index ->
        items.optJSONObject(index) ?: throw StudyApiException(ApiProblem.INVALID_RESPONSE)
    }
}

private fun readAmount(raw: Any?): BigDecimal {
    val amount = when (raw) {
        is Number, is String -> raw.toString().toBigDecimalOrNull()
        else -> null
    } ?: throw StudyApiException(ApiProblem.INVALID_RESPONSE)
    val normalized = try {
        amount.stripTrailingZeros()
    } catch (_: ArithmeticException) {
        throw StudyApiException(ApiProblem.INVALID_RESPONSE)
    }
    if (normalized.scale() !in -50..50) throw StudyApiException(ApiProblem.INVALID_RESPONSE)
    return normalized
}

private fun readToken(response: JSONObject, field: String): String? =
    (response.opt(field) as? String)?.takeIf { it.isNotEmpty() && it.all { char -> char in '!'..'~' } }

private fun InputStream.readError(): JSONObject? = try {
    JSONTokener(readBoundedText(limit = 8192)).nextValue() as? JSONObject
} catch (_: JSONException) {
    null
} catch (_: StudyApiException) {
    null
} catch (_: IOException) {
    null
}

private fun JSONObject.expiredStudySession(legacy401: Boolean = false): Boolean {
    val detail = opt("detail")
    val detailObject = detail as? JSONObject
    val code = (opt("code") as? String)?.takeIf(String::isNotBlank)
        ?: (detailObject?.opt("code") as? String)?.takeIf(String::isNotBlank)
    if (code != null) return code == "AUTH_TOKEN_EXPIRED"
    if (!legacy401) return false

    val message = sequenceOf(
        opt("message"), detail, detailObject?.opt("message"), opt("error"), opt("msg"),
        optJSONObject("data")?.opt("message"),
    ).filterIsInstance<String>().firstOrNull(String::isNotBlank) ?: return false
    return message.trim().trimEnd('.', '!').lowercase() in legacyStudySessionErrors
}

private val legacyStudySessionErrors = setOf(
    "invalid token",
    "invalid authentication credentials",
    "missing bearer token",
    "missing token",
    "invalid authorization header",
    "invalid token payload",
    "token has expired",
    "token validation failed",
    "not authenticated",
)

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
