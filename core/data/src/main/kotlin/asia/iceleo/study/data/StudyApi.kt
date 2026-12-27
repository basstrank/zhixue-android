package asia.iceleo.study.data

import java.io.IOException
import java.io.InputStream
import java.math.BigDecimal
import java.net.HttpURLConnection
import java.net.URL
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

const val STUDY_ORIGIN = "https://study.iceleo.asia"
private const val DEFAULT_RESPONSE_CHAR_LIMIT = 2_000_000

data class Announcement(
    val title: String,
    val contentHtml: String,
    val publishedAt: String,
)

data class PointsEntry(
    val kind: String,
    val change: BigDecimal,
    val balanceAfter: BigDecimal?,
    val createdAt: String,
)

data class RechargeOrder(
    val number: String,
    val status: String,
    val amountYuan: BigDecimal,
    val totalPoints: BigDecimal?,
    val createdAt: String,
)

data class RechargeTier(
    val amountYuan: BigDecimal,
    val totalPoints: BigDecimal,
    val bonusPoints: BigDecimal?,
)

enum class ApiProblem(val message: String) {
    INVALID_CREDENTIALS("无法登录。请核对邮箱和密码。"),
    SESSION_EXPIRED("登录已过期，请重新登录。"),
    RATE_LIMITED("请求过于频繁，请稍后再试。"),
    OFFLINE("当前无网络，联网后可重试。"),
    NETWORK("无法连接知学，请检查网络后重试。"),
    SERVER("知学服务暂时不可用，请稍后再试。"),
    REJECTED("请求未被接受，请稍后再试。"),
    INVALID_RESPONSE("知学返回了无法识别的数据，请稍后再试。"),
    REQUEST_TOO_LARGE("提交内容过大，请减少附件或压缩图片后重试。"),
    RESPONSE_TOO_LARGE("知学返回的数据过多，请稍后重试。"),
    PLATFORM_LOGIN_REQUIRED("请先登录对应的学习平台账号。"),
    LEARNING_ACCESS("平台授权不可用，请检查平台账号授权后重试。"),
    LEARNING_UNAVAILABLE("平台暂未提供这门课程的内容。"),
    INSUFFICIENT_POINTS("R 点余额不足，请充值或兑换 R 点后再试。"),
    COURSE_TASK_INVALID("任务参数未通过校验，请核对课程和学习配置。"),
    COURSE_TASK_ACTIVE("已有任务在运行，请返回任务记录查看。"),
    COURSE_TASK_UNCONFIRMED("暂未确认任务是否创建，请先查看任务记录。"),
    RECEIPT_STORAGE("设备无法保存任务记录，请检查可用空间后重试。"),
    PLATFORM_LOGIN_FAILED("平台未接受登录，请核对账号和密码后重试。"),
    QR_LOGIN_EXPIRED("二维码已失效，请重新生成。"),
    QR_LOGIN_FAILED("扫码授权未完成，请重新生成二维码后重试。"),
    REDEMPTION_REJECTED("兑换未成功，请检查兑换码或查看钱包账变。"),
    REDEMPTION_UNCONFIRMED("暂未确认兑换结果，请先查看钱包账变。"),
    UNCONFIRMED_WRITE("请求可能已送达，结果尚未确认，请刷新后核对。"),
}

class StudyApiException(
    val problem: ApiProblem,
    val httpStatus: Int? = null,
    override val message: String = problem.message,
) : Exception(message)

class StudyApi(
    apiBase: String = "$STUDY_ORIGIN/api/v1",
    private val networkAvailable: (() -> Boolean)? = null,
    openConnection: ((URL) -> HttpURLConnection)? = null,
) {
    private val transport = StudyTransport(apiBase, openConnection)

    suspend fun signIn(email: String, password: String): StudySession {
        val credentials = JSONObject().put("email", email).put("password", password)
        return parseStudySession(request("/auth/login", body = credentials))
    }

    internal suspend fun nativeRequest(
        path: String,
        method: String = "GET",
        token: String? = null,
        body: JSONObject? = null,
        responseCharLimit: Int = DEFAULT_RESPONSE_CHAR_LIMIT,
        onRequestBodySent: (() -> Unit)? = null,
    ): Any {
        val target = try {
            URI(path)
        } catch (_: java.net.URISyntaxException) {
            throw StudyApiException(ApiProblem.REJECTED)
        }
        if (target.isAbsolute || target.rawAuthority != null || target.rawFragment != null ||
            target.path?.startsWith("/") != true || target.path.startsWith("//") ||
            target.path.split('/').any { it == "." || it == ".." } ||
            method !in setOf("GET", "POST", "PUT", "DELETE") ||
            (body != null && method == "GET")
        ) throw StudyApiException(ApiProblem.REJECTED)
        val response = request(
            path, token, body, method = method,
            kind = RequestKind.NATIVE, responseCharLimit = responseCharLimit,
            onRequestBodySent = onRequestBodySent,
        )
        if (response is JSONObject) {
            if (response.expiredStudySession() && token != null) throw StudyApiException(ApiProblem.SESSION_EXPIRED)
            if (!response.optBoolean("success", true) || !response.optBoolean("status", true)) {
                throw StudyApiException(ApiProblem.REJECTED)
            }
        }
        return response
    }

    suspend fun signInPlatform(
        token: String, platform: LearningPlatform, username: String, password: String, attendance: Boolean = false,
    ) {
        val courseLogin = platform == LearningPlatform.CHAOXING && !attendance
        val path = when (platform) {
            LearningPlatform.CHAOXING -> if (courseLogin) "/course/login" else "/chaoxing/login"
            LearningPlatform.ZHIHUISHU -> "/course/zhihuishu/password-login"
            LearningPlatform.ICVE -> throw StudyApiException(ApiProblem.LEARNING_UNAVAILABLE)
        }
        val credentials = JSONObject().put("username", username).put("password", password)
        if (courseLogin) credentials.put("platform", "chaoxing")
        val response = try {
            authorizationRequest(path, token, body = credentials)
        } catch (error: StudyApiException) {
            if (error.problem in platformLoginRejections) {
                throw StudyApiException(ApiProblem.PLATFORM_LOGIN_FAILED, error.httpStatus)
            }
            throw error
        }

        val results = listOfNotNull(response, response.optJSONObject("data"))
        if (results.any(JSONObject::rejectedPlatformLogin)) {
            throw StudyApiException(ApiProblem.PLATFORM_LOGIN_FAILED)
        }
        if (results.none(JSONObject::confirmedPlatformLogin) && !(courseLogin && response.opt("status") == "success")) {
            throw StudyApiException(ApiProblem.INVALID_RESPONSE)
        }
    }

    suspend fun startQrLogin(token: String, platform: LearningPlatform, attendance: Boolean = false): LearningQrSession =
        when (platform) {
            LearningPlatform.ZHIHUISHU -> authorizationRequest("/course/zhihuishu/qr-login", token, post = true)
                .readLearningQrSession("session_id")
            LearningPlatform.ICVE -> authorizationRequest("/icve/qrcode", token).readLearningQrSession("scene_id")
            LearningPlatform.CHAOXING -> authorizationRequest(
                if (attendance) "/chaoxing/qr-login" else "/course/qr-login", token, post = true,
            ).readLearningQrSession("session_id")
        }

    suspend fun qrLoginStatus(
        token: String, platform: LearningPlatform, sessionId: String, attendance: Boolean = false,
    ): LearningQrUpdate {
        val encoded = encodeParameter(sessionId)
        val path = when (platform) {
            LearningPlatform.ZHIHUISHU -> "/course/zhihuishu/login-status/$encoded"
            LearningPlatform.ICVE -> "/icve/qrcode/status/$encoded"
            LearningPlatform.CHAOXING -> if (attendance) "/chaoxing/login-status/$encoded" else "/course/login-status/$encoded"
        }
        return try {
            authorizationRequest(path, token).readLearningQrUpdate(platform)
        } catch (error: StudyApiException) {
            if (error.problem != ApiProblem.REJECTED || error.httpStatus !in setOf(404, 410)) throw error
            LearningQrUpdate(LearningQrStage.EXPIRED, null)
        }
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

    suspend fun rechargeOrders(token: String): List<RechargeOrder> = rechargeOrders(token, limit = 10)

    suspend fun rechargeOrder(token: String, number: String): RechargeOrder? =
        rechargeOrders(token, limit = 100).firstOrNull { it.number == number }

    private suspend fun rechargeOrders(token: String, limit: Int): List<RechargeOrder> {
        val response = request("/points/orders?limit=$limit", token = token)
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

    suspend fun rechargeTiers(token: String): List<RechargeTier> {
        val response = request("/points/config", token = token) as? JSONObject
            ?: throw StudyApiException(ApiProblem.INVALID_RESPONSE)
        if (response.expiredStudySession()) throw StudyApiException(ApiProblem.SESSION_EXPIRED)
        val tiers = response.optJSONArray("tiers") ?: throw StudyApiException(ApiProblem.INVALID_RESPONSE)
        return List(tiers.length()) { index ->
            val tier = tiers.optJSONObject(index) ?: throw StudyApiException(ApiProblem.INVALID_RESPONSE)
            val amount = readAmount(tier.opt("amount_yuan"))
            val points = readAmount(tier.opt("total_points"))
            val bonus = if (tier.isNull("bonus_points")) null else readAmount(tier.opt("bonus_points"))
            if (amount.signum() <= 0 || points.signum() <= 0 || (bonus != null && bonus !in BigDecimal.ZERO..points)) {
                throw StudyApiException(ApiProblem.INVALID_RESPONSE)
            }
            RechargeTier(amount, points, bonus)
        }.sortedBy(RechargeTier::amountYuan)
    }

    suspend fun redeemPoints(token: String, code: String): BigDecimal {
        if (code.isBlank()) throw StudyApiException(ApiProblem.REDEMPTION_REJECTED)
        return try {
            val response = request("/points/redeem", token, body = JSONObject().put("code", code))
                as? JSONObject ?: throw StudyApiException(ApiProblem.INVALID_RESPONSE)
            if (response.expiredStudySession()) throw StudyApiException(ApiProblem.SESSION_EXPIRED)
            if (!response.optBoolean("success", true) || response.opt("status") == false) {
                throw StudyApiException(ApiProblem.REDEMPTION_REJECTED)
            }
            val points = readAmount(response.opt("points"))
            if (points.signum() <= 0) throw StudyApiException(ApiProblem.INVALID_RESPONSE)
            points
        } catch (error: StudyApiException) {
            when (error.problem) {
                ApiProblem.REJECTED, ApiProblem.INVALID_CREDENTIALS ->
                    throw StudyApiException(ApiProblem.REDEMPTION_REJECTED, error.httpStatus)
                ApiProblem.OFFLINE, ApiProblem.NETWORK, ApiProblem.SERVER, ApiProblem.INVALID_RESPONSE,
                ApiProblem.UNCONFIRMED_WRITE,
                ->
                    throw StudyApiException(ApiProblem.REDEMPTION_UNCONFIRMED, error.httpStatus)
                else -> throw error
            }
        }
    }

    suspend fun dashboardTasks(token: String, source: DashboardTaskSource): List<DashboardTask> =
        readDashboardTasks(learningRequest(source.path, token), source)

    suspend fun chaoxingTaskStatus(token: String, id: String): DashboardTask =
        courseTaskStatus(token, DashboardTaskSource.CHAOXING, id)

    suspend fun courseTaskStatus(token: String, source: DashboardTaskSource, id: String): DashboardTask {
        val path = source.statusPath ?: throw StudyApiException(ApiProblem.LEARNING_UNAVAILABLE)
        val response = learningRequest("$path/${taskPathSegment(id)}", token) as? JSONObject
            ?: throw StudyApiException(ApiProblem.INVALID_RESPONSE)
        val task = response.optJSONObject("data") ?: response
        return readDashboardTasks(JSONArray().put(task.put("task_id", id)), source).single()
    }

    suspend fun stopChaoxingTask(token: String, id: String) {
        val response = request(
            "/course/task/${taskPathSegment(id)}/stop", token, kind = RequestKind.LEARNING,
            post = true, allowEmptyResponse = true,
        ) as? JSONObject ?: throw StudyApiException(ApiProblem.INVALID_RESPONSE)
        response.checkLearningSession()
        if (response.opt("status") == false || response.opt("success") == false) {
            throw StudyApiException(ApiProblem.REJECTED)
        }
    }

    suspend fun startChaoxingTask(token: String, courseId: String, options: CourseTaskOptions): String {
        if (courseId.isBlank() || options.speed !in 1.0..2.0) throw StudyApiException(ApiProblem.COURSE_TASK_INVALID)
        val range = options.range
        range.validateIds(LearningPlatform.CHAOXING)
        val useRangeEndpoint = range.startChapterId != null
        val limits = JSONObject()
        if (!useRangeEndpoint && range.endChapterId != null) limits.put(courseId, range.endChapterId)
        val body = JSONObject()
            .put("platform", "chaoxing")
            .put("username", "")
            .put("password", "")
            .put("course_ids", JSONArray().put(courseId))
            .put("chapter_limits", limits)
            .put("speed", options.speed)
            .put("concurrency", 1)
            .put("unopened_strategy", "retry")
            .put("answer_source", "none")
            .put("tiku_config", JSONObject().put("coverage_threshold", 0.9).put("submit_mode", "save"))
            .put("email_notify", options.emailNotify)
        return if (useRangeEndpoint) {
            startRangeTask("/course/range/start", token, body.putCourseTaskRange(range))
        } else {
            startCourseTask("/course/start", token, body)
        }
    }

    suspend fun startZhihuishuTask(token: String, courseId: String, options: CourseTaskOptions): String {
        if (courseId.isBlank() || options.speed !in 0.5..2.0) throw StudyApiException(ApiProblem.COURSE_TASK_INVALID)
        val range = options.range
        range.validateIds(LearningPlatform.ZHIHUISHU)
        val body = JSONObject().put("course_id", courseId)
            .put("speed", options.speed)
            .put("auto_answer", false)
            .put("email_notify", options.emailNotify)
            .putCourseTaskRange(range)
        if (range.startChapterId != null) {
            return startRangeTask("/course/zhihuishu/range/start", token, body)
        }
        return try {
            startCourseTask("/course/zhihuishu/tasks/course", token, body)
        } catch (error: StudyApiException) {
            if (error.problem != ApiProblem.REJECTED || error.httpStatus !in setOf(404, 405)) throw error
            startCourseTask("/course/zhihuishu/course/start", token, body)
        }
    }

    suspend fun startIcveTask(
        token: String,
        courseId: String,
        emailNotify: Boolean,
        range: CourseTaskRange = CourseTaskRange(),
    ): String {
        if (courseId.isBlank()) throw StudyApiException(ApiProblem.COURSE_TASK_INVALID)
        range.validateIds(LearningPlatform.ICVE)
        val body = JSONObject().put("course_ids", JSONArray().put(courseId))
            .put("speed_type", "progress")
            .put("answer_source", "none")
            .put("email_notify", emailNotify)
        return if (!range.isFullCourse) {
            startRangeTask("/icve/range/start", token, body.putCourseTaskRange(range))
        } else {
            startCourseTask("/icve/start", token, body)
        }
    }

    // Older servers silently ignore unknown JSON fields. Never retry a range as a full course.
    private suspend fun startRangeTask(path: String, token: String, body: JSONObject): String = try {
        startCourseTask(path, token, body)
    } catch (error: StudyApiException) {
        if (error.problem != ApiProblem.REJECTED || error.httpStatus !in setOf(404, 405)) throw error
        throw StudyApiException(
            ApiProblem.COURSE_TASK_INVALID, error.httpStatus,
            "当前服务暂不支持此学习范围，任务未创建。",
        )
    }

    private suspend fun startCourseTask(path: String, token: String, body: JSONObject): String {
        val response = request(path, token, body, kind = RequestKind.COURSE_START)
            as? JSONObject ?: throw StudyApiException(ApiProblem.INVALID_RESPONSE)
        val results = listOfNotNull(response, response.optJSONObject("data"))
        results.forEach { it.checkLearningSession() }
        val id = results.firstNotNullOfOrNull { result ->
            result.opt("task_id")?.takeIf { it is String || it is Number }?.toString()
        }
        val rejected = results.any {
            !it.optBoolean("success", true) || !it.optBoolean("status", true)
        }
        if (rejected || id == null) {
            val failure = results.firstOrNull { it.reportsInsufficientPoints() }
            if (failure != null) throw insufficientPoints(failure)
            if (rejected) throw StudyApiException(ApiProblem.REJECTED)
        }
        return id?.takeIf { it.isNotBlank() && it.length <= 160 && it != "." && it != ".." }
            ?: throw StudyApiException(ApiProblem.INVALID_RESPONSE)
    }

    suspend fun dashboardTaskLogs(
        token: String,
        source: DashboardTaskSource,
        taskId: String,
        cursor: Long,
    ): DashboardTaskLogPage {
        val path = source.logPath ?: throw StudyApiException(ApiProblem.LEARNING_UNAVAILABLE)
        if (cursor < 0) throw StudyApiException(ApiProblem.REJECTED)
        return readDashboardTaskLogs(learningRequest("$path/${taskPathSegment(taskId)}?cursor=$cursor", token), source, cursor)
    }

    /** Only a protected catalog or an explicit login flag confirms access. Never use offline data. */
    suspend fun checkLearningAccount(token: String, account: LearningAccount) {
        val response = try {
            learningRequest(account.path, token)
        } catch (error: StudyApiException) {
            if (account.platform == LearningPlatform.CHAOXING || error.problem != ApiProblem.REJECTED ||
                error.httpStatus !in setOf(404, 405)
            ) throw error
            // Older servers lack the status endpoint. Confirm with an authenticated GET.
            courses(token, account.platform)
            return
        }
        val json = response as? JSONObject
        if (json?.opt("status") == false || json?.text("status")?.lowercase() in setOf("error", "failed")) {
            throw StudyApiException(ApiProblem.REJECTED)
        }
        if (account.platform == LearningPlatform.CHAOXING) {
            readCourses(response, account.platform)
            return
        }
        val payload = json?.optJSONObject("data") ?: json
        // learningRequest already checks platform expiry and invalid Zhixue sessions separately.
        if (payload?.optBoolean("logged_in", false) != true) {
            throw StudyApiException(ApiProblem.INVALID_RESPONSE)
        }
    }

    suspend fun verifyLearningSession(token: String, platform: LearningPlatform) {
        val path = when (platform) {
            // Attendance checks run on the pinned sign-in node. Catalogs use the course node.
            LearningPlatform.CHAOXING -> LearningAccount.CHAOXING_ATTENDANCE.path
            LearningPlatform.ZHIHUISHU -> LearningAccount.ZHIHUISHU.path
            LearningPlatform.ICVE -> LearningAccount.ICVE.path
        }
        try {
            learningRequest(path, token)
        } catch (error: StudyApiException) {
            val statusUnavailable = platform != LearningPlatform.CHAOXING &&
                error.problem == ApiProblem.REJECTED && error.httpStatus in setOf(404, 405)
            if (!statusUnavailable) throw error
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
        val entries = readLessons(learningRequest(path, token), platform)
        if (platform != LearningPlatform.ZHIHUISHU || entries.any { it.section != null }) return entries
        // Some deployments return just the catalog record from /courses/{id}.
        return try {
            val videos = learningRequest("/course/zhihuishu/videos/${encodeParameter(key)}", token)
            readZhihuishuVideos(videos).ifEmpty { entries }
        } catch (error: StudyApiException) {
            if (error.problem != ApiProblem.REJECTED || error.httpStatus !in setOf(404, 405)) throw error
            entries
        }
    }

    suspend fun chaoxingAttendance(token: String): List<AttendanceEntry> =
        readChaoxingAttendance(learningRequest("/chaoxing/history", token))

    suspend fun chaoxingPendingAttendance(token: String): List<AttendanceEntry> =
        readChaoxingPendingAttendance(learningRequest("/chaoxing/tasks", token))

    suspend fun chaoxingChatAttendance(token: String): List<AttendanceEntry> =
        readChaoxingChatAttendance(learningRequest("/chaoxing/chat-activities", token))

    suspend fun submitChaoxingAttendance(
        token: String,
        target: AttendanceTarget.Chaoxing,
        username: String,
        password: String,
        proof: AttendanceProof = AttendanceProof.None,
    ): AttendanceResult {
        val chat = target.chat
        if (username.isBlank() || password.isEmpty() || !proof.isValidFor(target.type) ||
            (chat == null && target.courseId.isNullOrBlank() && target.classId.isNullOrBlank()) ||
            (chat != null && (!chat.chatId.isChaoxingActivityId() || !chat.activeId.isChaoxingActivityId() ||
                target.type !in setOf(ChaoxingSignType.NORMAL, ChaoxingSignType.LOCATION)))
        ) throw StudyApiException(ApiProblem.REJECTED)
        val body = JSONObject().put("username", username.trim()).put("password", password)
        val path = when {
            chat != null -> {
                body.put("chat_id", chat.chatId).put("active_id", chat.activeId)
                "/chaoxing/chat-sign"
            }
            else -> {
                body.put("sign_type", target.type.wire)
                if (target.classId == null) "/chaoxing/sign" else "/chaoxing/class-sign"
            }
        }
        target.courseId?.let { body.put("course_id", it) }
        target.classId?.let { body.put("class_id", it) }
        when (proof) {
            AttendanceProof.None -> Unit
            is AttendanceProof.Challenge -> body.put(checkNotNull(target.type.challengeField), proof.value.trim())
            is AttendanceProof.Photo -> body.put("photo_base64", proof.base64)
            is AttendanceProof.Position -> body.put("latitude", proof.latitude).put("longitude", proof.longitude)
        }
        val response = attendanceResponse(path, token, body)
        val message = response.text("message", "msg")
        val signed = when {
            response.opt("status") == false || response.opt("success") == false -> false
            response.opt("status") == true || response.opt("success") == true -> true
            message in setOf("success", "签到成功", "群聊签到成功") -> true
            else -> throw StudyApiException(ApiProblem.INVALID_RESPONSE)
        }
        return AttendanceResult(signed, attendanceMessage(message?.takeUnless { it == "success" }, signed))
    }

    suspend fun icveAttendance(token: String, course: IcveCourse): List<AttendanceEntry> =
        readIcveAttendance(learningRequest("/icve/signs?${course.query}", token))

    suspend fun submitIcveAttendance(token: String, course: IcveCourse, target: AttendanceTarget.Icve): AttendanceResult {
        if (target.signId.isBlank() || course.courseId.isBlank()) throw StudyApiException(ApiProblem.REJECTED)
        val body = JSONObject().put("course_id", course.courseId).put("course_info_id", course.courseInfoId)
            .put("class_id", course.classId).put("sign_id", target.signId)
        val response = attendanceResponse("/icve/sign", token, body)
        val result = response.optJSONObject("result") ?: throw StudyApiException(ApiProblem.INVALID_RESPONSE)
        val code = result.text("code")?.toIntOrNull() ?: throw StudyApiException(ApiProblem.INVALID_RESPONSE)
        val signed = code == 200
        val message = if (signed) result.text("charge_msg", "msg") else result.text("msg", "message")
        return AttendanceResult(signed, attendanceMessage(message, signed))
    }

    private suspend fun attendanceResponse(path: String, token: String, body: JSONObject): JSONObject {
        val response = request(path, token, body, kind = RequestKind.LEARNING) as? JSONObject
            ?: throw StudyApiException(ApiProblem.INVALID_RESPONSE)
        response.checkLearningSession()
        return response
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

    private suspend fun learningRequest(path: String, token: String): Any {
        val response = request(path, token, kind = RequestKind.LEARNING)
        if (response is JSONObject) {
            response.checkLearningSession()
            if (!response.optBoolean("success", true)) {
                throw StudyApiException(ApiProblem.REJECTED)
            }
        }
        return response
    }

    private suspend fun authorizationRequest(
        path: String,
        token: String,
        body: JSONObject? = null,
        post: Boolean = body != null,
    ): JSONObject {
        val result = request(path, token, body, kind = RequestKind.LEARNING, post = post) as? JSONObject
            ?: throw StudyApiException(ApiProblem.INVALID_RESPONSE)
        if (result.expiredStudySession()) throw StudyApiException(ApiProblem.SESSION_EXPIRED)
        return result
    }

    private enum class RequestKind { STANDARD, NATIVE, LEARNING, COURSE_START }

    private suspend fun request(
        path: String,
        token: String? = null,
        body: JSONObject? = null,
        kind: RequestKind = RequestKind.STANDARD,
        post: Boolean = body != null,
        method: String = if (post) "POST" else "GET",
        allowEmptyResponse: Boolean = kind == RequestKind.NATIVE,
        responseCharLimit: Int = DEFAULT_RESPONSE_CHAR_LIMIT,
        onRequestBodySent: (() -> Unit)? = null,
    ): Any = withContext(Dispatchers.IO) {
        val nativeOperation = kind == RequestKind.NATIVE
        val courseStart = kind == RequestKind.COURSE_START
        val learning = kind == RequestKind.LEARNING || courseStart
        var sentCourseStart = false
        var sentRequest = false
        try {
            val bytes = body?.toString()?.toByteArray(Charsets.UTF_8)
            if (nativeOperation && bytes != null && bytes.size > 9 * 1024 * 1024) {
                throw StudyApiException(ApiProblem.REQUEST_TOO_LARGE)
            }
            transport.execute(path, method, token, bytes, onSent = {
                sentCourseStart = courseStart
                sentRequest = true
                onRequestBodySent?.invoke()
            }) { status, stream ->
                if (status !in 200..299) {
                    val rejection = if (token != null && status in 400..499 && status != 429 &&
                        (learning || nativeOperation || status != 401)
                    ) stream?.readError() else null
                    val problem = when {
                        status == 429 -> ApiProblem.RATE_LIMITED
                        courseStart && (status == 408 || status >= 500) -> ApiProblem.COURSE_TASK_UNCONFIRMED
                        status >= 500 -> ApiProblem.SERVER
                        token != null && !learning && status == 401 && (!nativeOperation || body == null) ->
                            ApiProblem.SESSION_EXPIRED
                        rejection?.expiredStudySession(legacy401 = status == 401) == true ->
                            ApiProblem.SESSION_EXPIRED
                        learning && (status == 401 || rejection?.requiresPlatformLogin() == true) ->
                            ApiProblem.PLATFORM_LOGIN_REQUIRED
                        courseStart && (status == 402 || rejection?.reportsInsufficientPoints() == true) ->
                            throw insufficientPoints(rejection, status)
                        courseStart && status == 409 -> ApiProblem.COURSE_TASK_ACTIVE
                        courseStart && (status == 400 || status == 422) -> ApiProblem.COURSE_TASK_INVALID
                        learning && status == 403 -> ApiProblem.LEARNING_ACCESS
                        !nativeOperation && body != null && status in listOf(400, 401, 422) ->
                            ApiProblem.INVALID_CREDENTIALS
                        else -> ApiProblem.REJECTED
                    }
                    throw StudyApiException(problem, httpStatus = status)
                }
                val limitError = if (nativeOperation) ApiProblem.RESPONSE_TOO_LARGE else ApiProblem.INVALID_RESPONSE
                val text = stream?.readBoundedText(responseCharLimit, limitError).orEmpty()
                if (allowEmptyResponse && text.isBlank()) JSONObject() else JSONTokener(text).nextValue()
            }
        } catch (_: JSONException) {
            throw StudyApiException(ApiProblem.INVALID_RESPONSE)
        } catch (_: IOException) {
            // A failure after the body reached the server may still have been processed. It must not
            // be reported as a plain network error, otherwise the caller treats the attempt as never
            // sent and repeats a write that may already have happened.
            if (sentCourseStart) throw StudyApiException(ApiProblem.COURSE_TASK_UNCONFIRMED)
            if (sentRequest) throw StudyApiException(ApiProblem.UNCONFIRMED_WRITE)
            val available = try {
                networkAvailable?.invoke()
            } catch (_: SecurityException) {
                null
            }
            throw StudyApiException(if (available == false) ApiProblem.OFFLINE else ApiProblem.NETWORK)
        }
    }
}

private fun taskPathSegment(id: String): String {
    if (id.isBlank() || id.length > 160 || id == "." || id == "..") throw StudyApiException(ApiProblem.REJECTED)
    return encodeParameter(id)
}

private fun attendanceMessage(message: String?, signed: Boolean): String =
    message?.take(200) ?: if (signed) "签到成功" else "签到未成功，请核对活动状态。"

data class CourseTaskOptions(
    val speed: Double = 1.0,
    val emailNotify: Boolean = true,
    val range: CourseTaskRange = CourseTaskRange(),
)

data class CourseTaskRange(val startChapterId: String? = null, val endChapterId: String? = null) {
    val isFullCourse: Boolean get() = startChapterId == null && endChapterId == null

    internal fun validateIds(platform: LearningPlatform) {
        listOfNotNull(startChapterId, endChapterId).forEach { id ->
            if (id.isBlank() || id != id.trim() || id.length > platform.maxTaskChapterIdLength) {
                throw StudyApiException(ApiProblem.COURSE_TASK_INVALID)
            }
        }
    }
}

internal val LearningPlatform.maxTaskChapterIdLength: Int
    get() = if (this == LearningPlatform.CHAOXING) 64 else 128

private fun JSONObject.putCourseTaskRange(range: CourseTaskRange): JSONObject =
    put("start_chapter_id", range.startChapterId).put("end_chapter_id", range.endChapterId)

internal fun parseStudySession(payload: Any): StudySession {
    val response = payload as? JSONObject ?: throw StudyApiException(ApiProblem.INVALID_RESPONSE)
    val accessToken = readToken(response, "access_token") ?: readToken(response, "token")
        ?: throw StudyApiException(ApiProblem.INVALID_RESPONSE)
    return StudySession(accessToken, readToken(response, "shuake_token"))
}

private fun readRecordItems(payload: Any): List<JSONObject> {
    val items = (payload as? JSONObject)?.optJSONArray("items")
        ?: throw StudyApiException(ApiProblem.INVALID_RESPONSE)
    return List(items.length()) { index ->
        items.optJSONObject(index) ?: throw StudyApiException(ApiProblem.INVALID_RESPONSE)
    }
}

internal fun readAmount(raw: Any?): BigDecimal {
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

private fun JSONObject.rejectedPlatformLogin(): Boolean =
    !optBoolean("success", true) || !optBoolean("logged_in", true) || opt("status") == false

private fun JSONObject.confirmedPlatformLogin(): Boolean =
    optBoolean("success") || optBoolean("logged_in") || opt("status") == true

private fun JSONObject.checkLearningSession() {
    if (expiredStudySession()) throw StudyApiException(ApiProblem.SESSION_EXPIRED)
    if (requiresPlatformLogin()) throw StudyApiException(ApiProblem.PLATFORM_LOGIN_REQUIRED)
}

private fun JSONObject.reportsInsufficientPoints(): Boolean =
    errorCode() in setOf("INSUFFICIENT_POINTS", "INSUFFICIENT_BALANCE") ||
        errorMessage()?.let { insufficientBalance.containsMatchIn(it) } == true

private val insufficientBalance = Regex("""^(?:[Rr]\s*点\s*)?余额不足""")

// The task service embeds these amounts in detail. Only display validated numbers from it.
private val pointsAmounts = Regex(
    """当前(?:余额)?\s*(\d{1,12}(?:\.\d{1,6})?)\s*(?:[Rr]\s*点)?\s*[,，]\s*""" +
        """至少需要\s*(\d{1,12}(?:\.\d{1,6})?)\s*(?:[Rr]\s*点)?\s*(?=[）)。！!]|$)""",
)

private fun insufficientPoints(response: JSONObject?, status: Int? = null): StudyApiException {
    val problem = ApiProblem.INSUFFICIENT_POINTS
    val amounts = pointsAmounts.find(response?.errorMessage().orEmpty().take(256))
        ?: return StudyApiException(problem, status)
    val balance = amounts.groupValues[1].toBigDecimal()
    val minimum = amounts.groupValues[2].toBigDecimal()
    if (balance >= minimum) return StudyApiException(problem, status)
    val scale = maxOf(2, balance.scale(), minimum.scale())
    fun BigDecimal.points() = setScale(scale).toPlainString()
    val message = "R 点余额不足。当前 ${balance.points()} R 点，至少需要 ${minimum.points()} R 点，" +
        "还差 ${(minimum - balance).points()} R 点。"
    return StudyApiException(problem, status, message)
}

private fun JSONObject.requiresPlatformLogin(): Boolean =
    !optBoolean("logged_in", true) ||
        optJSONObject("data")?.optBoolean("logged_in", true) == false ||
        errorCode() == "PLATFORM_TOKEN_EXPIRED" ||
        errorMessage()?.let { platformLoginMessage.containsMatchIn(it) } == true

private fun JSONObject.expiredStudySession(legacy401: Boolean = false): Boolean {
    errorCode()?.let { return it == "AUTH_TOKEN_EXPIRED" || it == "AUTH_INVALID_TOKEN" }
    return legacy401 && errorMessage()?.trimEnd('.', '!')?.lowercase() in legacyStudySessionErrors
}

private fun JSONObject.errorCode(): String? = sequenceOf(this, optJSONObject("detail"))
    .filterNotNull().flatMap { sequenceOf(it.opt("code"), it.opt("error_code")) }
    .filterIsInstance<String>().firstOrNull(String::isNotBlank)

private fun JSONObject.errorMessage(): String? = sequenceOf(
    opt("message"), opt("detail"), optJSONObject("detail")?.opt("message"), opt("error"),
    opt("msg"), optJSONObject("data")?.opt("message"),
).filterIsInstance<String>().firstOrNull(String::isNotBlank)?.trim()

private val platformLoginMessage = Regex(
    "^(?:请(?:先|重新)?登录(?:学习通|智慧树|智慧职教)|(?:学习通|智慧树|智慧职教)(?:账号)?登录(?:已)?(?:过期|失效))",
)

private val platformLoginRejections = setOf(
    ApiProblem.INVALID_CREDENTIALS, ApiProblem.LEARNING_ACCESS, ApiProblem.PLATFORM_LOGIN_REQUIRED,
)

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

private fun InputStream.readBoundedText(
    limit: Int,
    limitError: ApiProblem = ApiProblem.INVALID_RESPONSE,
): String = bufferedReader(Charsets.UTF_8).use { reader ->
    val output = StringBuilder()
    val buffer = CharArray(8192)
    while (true) {
        val count = reader.read(buffer)
        if (count < 0) break
        if (output.length + count > limit) {
            throw StudyApiException(limitError)
        }
        output.append(buffer, 0, count)
    }
    output.toString()
}
