package asia.iceleo.study.data

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

class StudyApiTest {
    private lateinit var server: MockWebServer
    private lateinit var api: StudyApi

    @Test
    fun courseEstimateReadsPricesOnlyAndRejectsExpiredOrIncompleteRules() = runBlocking {
        respond(200, """{"tiers":[{"price":"99"}],"chapter_prices":[
            {"min_jobs":1,"max_jobs":5,"price":"2"},{"min_jobs":6,"max_jobs":null,"price":"3"}
        ]}""")
        val prices = api.coursePricing("test-session", LearningPlatform.CHAOXING)
        assertLearningGet("/api/v1/points/config")
        val chapters = CourseContent.Lessons(listOf(LessonEntry("一", jobCount = 6)))
        assertEquals("3", prices.estimate(chapters, CourseTaskRange())?.cost?.toPlainString())
        respond(200, """{"tiers":[{"price":"99"}]}""")
        assertProblem(ApiProblem.INVALID_RESPONSE) { api.coursePricing("test-session", LearningPlatform.ICVE) }
        respond(401, "{}")
        assertProblem(ApiProblem.SESSION_EXPIRED) { api.coursePricing("test-session", LearningPlatform.ZHIHUISHU) }
    }

    @Test
    fun chaoxingStartExplainsTheActualPointsShortfallWithoutEchoingTheResponse() {
        respond(402, """{"detail":"r点余额不足（当前 1.60，至少需要 2）。请先充值后再开始刷课。"}""")
        val error = assertThrows(StudyApiException::class.java) {
            runBlocking { api.startChaoxingTask("session", "12_34", CourseTaskOptions(2.0)) }
        }
        assertEquals(402, error.httpStatus)
        assertEquals(ApiProblem.INSUFFICIENT_POINTS, error.problem)
        assertEquals("R 点余额不足。当前 1.60 R 点，至少需要 2.00 R 点，还差 0.40 R 点。", error.message)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun pointsErrorsUseTheReturnedAmountsOrASafeFallbackAcrossPlatforms() {
        respond(402, """{"detail":{"message":"R 点余额不足（当前 3.25，至少需要 5.50） token=private"}}""")
        val error = assertThrows(StudyApiException::class.java) {
            runBlocking { api.startZhihuishuTask("session", "course", CourseTaskOptions()) }
        }
        assertEquals("R 点余额不足。当前 3.25 R 点，至少需要 5.50 R 点，还差 2.25 R 点。", error.message)
        val invalidDetails = listOf(
            "not json",
            """{"detail":"未知错误 token=private"}""",
            """{"detail":"r点余额不足（当前 12，至少需要 2）"}""",
        )
        for (body in invalidDetails) {
            respond(402, body)
            val failure = assertThrows(StudyApiException::class.java) {
                runBlocking { api.startIcveTask("session", "course", false) }
            }
            assertEquals(ApiProblem.INSUFFICIENT_POINTS, failure.problem)
            assertEquals(ApiProblem.INSUFFICIENT_POINTS.message, failure.message)
        }
        assertEquals(4, server.requestCount)
    }

    @Test
    fun rejectedStartsNeverAcceptAStaleTaskIdOrPromptForAnEmailPassword() {
        respond(200, """{"success":false,"message":"r点余额不足","task_id":"old"}""")
        respond(200, """{"data":{"status":false,"message":"R 点余额不足","task_id":"old"}}""")
        respond(400, """{"detail":"r点余额不足"}""")
        repeat(3) {
            assertProblem(ApiProblem.INSUFFICIENT_POINTS) {
                api.startChaoxingTask("session", "12_34", CourseTaskOptions())
            }
        }
        respond(200, """{"status":false,"task_id":"old"}""")
        assertProblem(ApiProblem.REJECTED) { api.startIcveTask("session", "course", true) }
        for (status in listOf(400, 422)) {
            respond(status, """{"detail":"invalid speed"}""")
            assertProblem(ApiProblem.COURSE_TASK_INVALID) {
                api.startChaoxingTask("session", "12_34", CourseTaskOptions())
            }
        }
        assertEquals(6, server.requestCount)
    }

    @Test
    fun taskStartKeepsExplicitLoginErrorsAheadOfHttpFallbacks() {
        respond(404, """{"code":"AUTH_TOKEN_EXPIRED"}""")
        respond(405, """{"detail":{"code":"PLATFORM_TOKEN_EXPIRED"}}""")
        respond(409, """{"code":"AUTH_INVALID_TOKEN"}""")
        respond(402, """{"detail":"请先登录学习通"}""")
        assertProblem(ApiProblem.SESSION_EXPIRED) {
            api.startZhihuishuTask("session", "course", CourseTaskOptions())
        }
        assertProblem(ApiProblem.PLATFORM_LOGIN_REQUIRED) {
            api.startZhihuishuTask("session", "course", CourseTaskOptions())
        }
        assertProblem(ApiProblem.SESSION_EXPIRED) {
            api.startIcveTask("session", "course", true)
        }
        assertProblem(ApiProblem.PLATFORM_LOGIN_REQUIRED) {
            api.startChaoxingTask("session", "12_34", CourseTaskOptions())
        }
        assertEquals(4, server.requestCount)
    }

    @Test
    fun zhihuishuStillFallsBackWhenOnlyTheNewRouteIsMissing() = runBlocking {
        respond(404, """{"detail":"Not Found"}""")
        respond(200, """{"task_id":"legacy-task"}""")
        assertEquals("legacy-task", api.startZhihuishuTask("session", "course", CourseTaskOptions()))
        assertEquals("/api/v1/course/zhihuishu/tasks/course", recordedRequest().path)
        assertEquals("/api/v1/course/zhihuishu/course/start", recordedRequest().path)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun aTimeoutReplyCannotBeTreatedAsAClearRejectionOfTaskCreation() {
        respond(408, "{}")
        assertProblem(ApiProblem.COURSE_TASK_UNCONFIRMED) {
            api.startChaoxingTask("session", "12_34", CourseTaskOptions())
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun aConnectionLostAfterSendingTheTaskIsNotSafeToRepeatEvenWhenOffline() {
        val offline = StudyApi(server.url("/api/v1").toString(), networkAvailable = { false })
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        assertProblem(ApiProblem.COURSE_TASK_UNCONFIRMED) {
            offline.startChaoxingTask("session", "12_34", CourseTaskOptions())
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun offlineBeforeOpeningTheConnectionDoesNotLeaveAnUnconfirmedTask() {
        val offline = StudyApi(networkAvailable = { false }, openConnection = { throw java.io.IOException() })
        assertProblem(ApiProblem.OFFLINE) {
            offline.startChaoxingTask("session", "12_34", CourseTaskOptions())
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun pointsAndParameterMessagesAreScopedToTaskCreation() {
        respond(402, """{"detail":"r点余额不足"}""")
        assertProblem(ApiProblem.REJECTED) { api.stopChaoxingTask("session", "task-42") }
        respond(422, """{"detail":"invalid login"}""")
        assertProblem(ApiProblem.PLATFORM_LOGIN_FAILED) {
            api.signInPlatform("session", LearningPlatform.CHAOXING, "user", "pass")
        }
    }

    @Test
    fun conflictingCourseStartStillPointsToTheExistingTask() {
        respond(409, """{"detail":"active task already exists"}""")
        assertProblem(ApiProblem.COURSE_TASK_ACTIVE) {
            api.startChaoxingTask("test-session", "12_34", CourseTaskOptions())
        }
    }

    @Test
    fun sendsOneStopRequestForTheSelectedChaoxingTask() = runBlocking {
        respond(204, "")
        api.stopChaoxingTask("test-session", "task 42")
        val request = recordedRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/course/task/task%2042/stop", request.path)
        assertEquals("Bearer test-session", request.getHeader("Authorization"))
        assertEquals(0L, request.bodySize)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun doesNotAcceptARejectedStopRequestAsSuccessful() {
        respond(200, """{"status":false,"message":"任务仍在运行"}""")
        assertProblem(ApiProblem.REJECTED) { api.stopChaoxingTask("test-session", "task-42") }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun chaoxingSubmitsOnlyTheProofRequiredByTheDetectedSignType() = runBlocking {
        respond(200, """{"status":true}""")
        api.submitChaoxingAttendance(
            "test-session", AttendanceTarget.Chaoxing("class-course", null, ChaoxingSignType.CODE),
            "student", "fixture-password", AttendanceProof.Challenge("0038"),
        )
        val body = JSONObject(recordedRequest().body.readUtf8())
        assertEquals("code", body.getString("sign_type"))
        assertEquals("0038", body.getString("sign_code"))
        assertEquals(false, body.has("latitude"))
    }

    @Test
    fun chaoxingLocationCannotSubmitWithoutLocationEvidence() {
        assertProblem(ApiProblem.REJECTED) {
            api.submitChaoxingAttendance(
                "test-session", AttendanceTarget.Chaoxing("class-course", null, ChaoxingSignType.LOCATION),
                "student", "fixture-password",
            )
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun chaoxingGroupSignUsesOnlyTheDetectedChatAndActivity() = runBlocking {
        respond(200, """{"data":{"tasks":[{"chatId":"25","activeId":"89","type":"normal"}]}}""")
        val activity = api.chaoxingChatAttendance("test-session").single()
        assertLearningGet("/api/v1/chaoxing/chat-activities")
        respond(200, """{"status":true,"message":"签到成功"}""")
        val result = api.submitChaoxingAttendance("test-session", activity.target as AttendanceTarget.Chaoxing, "student", "fixture-password")
        val request = recordedRequest()
        val body = JSONObject(request.body.readUtf8())
        assertEquals(true, result.signed)
        assertEquals("/api/v1/chaoxing/chat-sign", request.path)
        assertEquals("25", body.getString("chat_id"))
        assertEquals("89", body.getString("active_id"))
        assertEquals(false, body.has("course_id"))
    }

    @Test
    fun chaoxingListsPendingActivitiesAndSubmitsOnlyTheSelectedOrdinaryClass() = runBlocking {
        respond(200, """{"data":[{"courseName":"高等数学","subjectType":"class","classId":"18","courseSelector":"12_18","type":"normal","status":"active"},{"courseName":"实验课","courseId":"29","type":"location","status":"active"},{"source":"background","courseId":"33","type":"normal"}]}""")
        val activities = api.chaoxingPendingAttendance("test-session")
        assertEquals(2, activities.size)
        assertEquals(ChaoxingSignType.LOCATION, (activities[1].target as AttendanceTarget.Chaoxing).type)
        assertLearningGet("/api/v1/chaoxing/tasks")

        respond(200, """{"status":true,"message":"签到成功"}""")
        val result = api.submitChaoxingAttendance("session", activities[0].target as AttendanceTarget.Chaoxing, "student", "fixture-password")
        val request = recordedRequest()
        val body = JSONObject(request.body.readUtf8())
        assertEquals(true, result.signed)
        assertEquals("POST", request.method)
        assertEquals("/api/v1/chaoxing/class-sign", request.path)
        assertEquals("18", body.getString("class_id"))
        assertEquals("12_18", body.getString("course_id"))
        assertEquals("normal", body.getString("sign_type"))
    }

    @Test
    fun icveSubmitsCourseAndSignIdsAndDisplayServerRejection() = runBlocking {
        val course = IcveCourse("12", "info-42", "class-14", "SPOC")
        respond(200, """{"result":{"code":403,"msg":"活动已结束"}}""")
        val result = api.submitIcveAttendance("session", course, AttendanceTarget.Icve("sign-11"))
        val request = recordedRequest()
        val body = JSONObject(request.body.readUtf8())
        assertEquals(false, result.signed)
        assertEquals("活动已结束", result.message)
        assertEquals("/api/v1/icve/sign", request.path)
        assertEquals("12", body.getString("course_id"))
        assertEquals("info-42", body.getString("course_info_id"))
        assertEquals("class-14", body.getString("class_id"))
        assertEquals("sign-11", body.getString("sign_id"))
    }

    @Test
    fun zhihuishuTaskUsesCourseEndpointAndReadsWrappedExecutionDetails() = runBlocking {
        respond(200, """{"data":{"task_id":"tree-task"}}""")
        assertEquals("tree-task", api.startZhihuishuTask("session", "tree-course", CourseTaskOptions(1.5, false)))
        val start = recordedRequest()
        val body = JSONObject(start.body.readUtf8())
        assertEquals("/api/v1/course/zhihuishu/tasks/course", start.path)
        assertEquals("tree-course", body.getString("course_id"))
        assertEquals(1.5, body.getDouble("speed"), 0.0)
        assertEquals(false, body.getBoolean("auto_answer"))

        respond(200, """{"data":{"status":"running","progress":{"percentage":25,"message":"正在处理视频","current_video":"第一节"}}}""")
        val task = api.courseTaskStatus("session", DashboardTaskSource.ZHIHUISHU, "tree-task")
        assertEquals("25%", task.progress)
        assertEquals("正在处理视频", task.statusMessage)
        assertEquals("第一节", task.currentItem)
        assertEquals("/api/v1/course/zhihuishu/tasks/tree-task", recordedRequest().path)
    }

    @Test
    fun icveTaskUsesRawCourseIdAndForwardsCompletionEmailChoice() = runBlocking {
        respond(200, """{"task_id":"icve-task"}""")
        assertEquals("icve-task", api.startIcveTask("session", "course-2", emailNotify = false))
        val start = recordedRequest()
        val body = JSONObject(start.body.readUtf8())
        assertEquals("/api/v1/icve/start", start.path)
        assertEquals("course-2", body.getJSONArray("course_ids").getString(0))
        assertEquals("progress", body.getString("speed_type"))
        assertEquals(false, body.getBoolean("email_notify"))

        respond(200, """{"status":"running","progress":{"completed_cells":3}}""")
        val task = api.courseTaskStatus("session", DashboardTaskSource.ICVE, "icve-task")
        assertEquals("已完成课件 3", task.progress)
        assertEquals("/api/v1/icve/status/icve-task", recordedRequest().path)
    }

    @Test
    fun startsTheSelectedChaoxingCourseUsingTheExistingPlatformSession() = runBlocking {
        respond(200, """{"task_id":"task-42","status":"pending"}""")

        assertEquals("task-42", api.startChaoxingTask("test-session", "12_34_56", CourseTaskOptions(1.5, true)))
        val request = recordedRequest()
        val body = JSONObject(request.body.readUtf8())
        assertEquals("/api/v1/course/start", request.path)
        assertEquals("POST", request.method)
        assertEquals("Bearer test-session", request.getHeader("Authorization"))
        assertEquals("12_34_56", body.getJSONArray("course_ids").getString(0))
        assertEquals(0, body.getJSONObject("chapter_limits").length())
        assertEquals(1.5, body.getDouble("speed"), 0.0)
        assertEquals(true, body.getBoolean("email_notify"))
        assertEquals("", body.getString("password"))
    }

    @Test
    fun selectedRangeUsesStableIdsAndNeverDowngradesToTheFullCourse() = runBlocking {
        val options = CourseTaskOptions(1.5, false, CourseTaskRange("first", "last"))
        respond(200, """{"task_id":"cx"}""")
        respond(200, """{"task_id":"zhs"}""")
        respond(200, """{"task_id":"icve"}""")
        api.startChaoxingTask("session", "12_34_56", options)
        api.startZhihuishuTask("session", "tree", options)
        api.startIcveTask("session", "icve", options.emailNotify, options.range)
        for (path in listOf("/course/range/start", "/course/zhihuishu/range/start", "/icve/range/start")) {
            val request = recordedRequest()
            assertEquals("/api/v1$path", request.path)
            val body = JSONObject(request.body.readUtf8())
            assertEquals("first", body.getString("start_chapter_id"))
            assertEquals("last", body.getString("end_chapter_id"))
            assertEquals(false, body.getBoolean("email_notify"))
        }
        respond(404, "{}")
        assertProblem(ApiProblem.COURSE_TASK_INVALID) {
            api.startZhihuishuTask("session", "tree", options.copy(range = CourseTaskRange("first")))
        }
        assertEquals(4, server.requestCount)
        assertEquals(false, JSONObject(recordedRequest().body.readUtf8()).has("end_chapter_id"))
    }

    @Test
    fun unsupportedRangeOnOlderNodesNeverRetriesAsAnEntireCourse() = runBlocking {
        val options = CourseTaskOptions(range = CourseTaskRange("p2", "p3"))
        val attempts = listOf<Pair<String, suspend () -> String>>(
            "/course/range/start" to suspend { api.startChaoxingTask("session", "100_200_300", options) },
            "/course/zhihuishu/range/start" to suspend { api.startZhihuishuTask("session", "tree", options) },
            "/icve/range/start" to suspend { api.startIcveTask("session", "cells", false, options.range) },
        )
        for (status in listOf(404, 405)) {
            for ((path, start) in attempts) {
                respond(status, """{"detail":"Not Found"}""")
                val error = runCatching { start() }.exceptionOrNull() as StudyApiException
                assertEquals(ApiProblem.COURSE_TASK_INVALID, error.problem)
                assertEquals("当前服务暂不支持此学习范围，任务未创建。", error.message)
                assertEquals("/api/v1$path", recordedRequest().path)
            }
        }
        assertEquals(6, server.requestCount)
    }

    @Test
    fun endOnlyUsesExistingLimitsOnBothZhihuishuRoutesAndChaoxing() = runBlocking {
        val options = CourseTaskOptions(range = CourseTaskRange(endChapterId = "42"))
        respond(200, """{"task_id":"cx"}""")
        api.startChaoxingTask("session", "12_34_56", options)
        val request = recordedRequest()
        assertEquals("/api/v1/course/start", request.path)
        assertEquals("42", JSONObject(request.body.readUtf8()).getJSONObject("chapter_limits").getString("12_34_56"))
        respond(405, "{}")
        respond(200, """{"task_id":"zhs"}""")
        api.startZhihuishuTask("session", "tree", options)
        repeat(2) {
            assertEquals("42", JSONObject(recordedRequest().body.readUtf8()).getString("end_chapter_id"))
        }
    }

    @Test
    fun zhihuishuGroupsVideosByChapterIdAndRejectsMissingOrReversedBounds() = runBlocking {
        respond(200, """{"data":{"courseId":"x"}}""")
        respond(200, """{"videos":[
            {"chapter_id":10,"chapter_title":"导论","title":"甲"},
            {"chapter_id":10,"chapter_title":"导论","title":"乙"},
            {"chapter_id":2,"chapter_title":"导论","title":"丙"}
        ]}""")
        val lessons = CourseContent.Lessons(api.lessons("test-session", LearningPlatform.ZHIHUISHU, CourseEntry("课", "x")))
        assertLearningGet("/api/v1/course/zhihuishu/courses/x")
        assertLearningGet("/api/v1/course/zhihuishu/videos/x")
        assertEquals(listOf("10", "2"), lessons.taskChapters.map { it.id })
        assertEquals(true, lessons.allowsRange(CourseTaskRange("10", "2")))
        assertEquals(true, lessons.allowsRange(CourseTaskRange("2", "2")))
        assertEquals(false, lessons.allowsRange(CourseTaskRange("2", "10")))
        assertEquals(false, lessons.allowsRange(CourseTaskRange("gone", "2")))
        assertEquals(false, lessons.allowsRange(CourseTaskRange(endChapterId = "gone")))
    }

    @Test
    fun requiresATaskIdAndDoesNotRetryAnUnconfirmedCreation() {
        respond(200, """{"status":"pending"}""")
        assertProblem(ApiProblem.INVALID_RESPONSE) {
            api.startChaoxingTask("test-session", "12_34", CourseTaskOptions())
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun readsSpecificChaoxingTaskStatusAndProgress() = runBlocking {
        respond(200, """{"status":"running","progress":{"completed_chapters":2,"total_chapters":5}}""")
        val task = api.chaoxingTaskStatus("test-session", "task-42")
        assertEquals("task-42", task.id)
        assertEquals(DashboardTaskStatus.RUNNING, task.status)
        assertEquals("2/5", task.progress)
        assertEquals("/api/v1/course/status/task-42", recordedRequest().path)
    }

    @Test
    fun nativeAccountMutationPreservesMethodAndAcceptsAnEmptySuccess() = runBlocking {
        respond(204, "")
        val payload = api.nativeRequest(
            "/account/settings",
            method = "PUT",
            token = "test-session",
            body = JSONObject().put("enabled", true),
        ) as JSONObject

        assertEquals(0, payload.length())
        val request = recordedRequest()
        assertEquals("PUT", request.method)
        assertEquals("/api/v1/account/settings", request.path)
        assertEquals("Bearer test-session", request.getHeader("Authorization"))
        assertEquals(true, JSONObject(request.body.readUtf8()).getBoolean("enabled"))
    }

    @Test
    fun nativeFormRejectionIsSeparateFromPasswordSignIn() {
        respond(422, """{"detail":"invalid form"}""")
        assertProblem(ApiProblem.REJECTED) {
            api.nativeRequest("/auth/register", method = "POST", body = JSONObject().put("email", "fixture"))
        }
    }

    @Test
    fun nativeFormsDoNotFollowRedirectsOrAcceptExplicitFailureAsSuccess() {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/redirected"))
        respond(200, """{"status":false}""")
        repeat(2) {
            assertProblem(ApiProblem.REJECTED) {
                api.nativeRequest("/auth/register", method = "POST", body = JSONObject())
            }
        }
        assertEquals(2, server.requestCount)
    }

    @Before
    fun startServer() {
        server = MockWebServer()
        server.start()
        api = StudyApi(server.url("/api/v1").toString())
    }

    @After
    fun stopServer() {
        server.shutdown()
    }

    @Test
    fun sendsEmailAndPasswordAsJsonAndReadsAccessToken() = runBlocking {
        respond(200, """{"access_token":"test-session","shuake_token":"platform-only"}""")

        val session = api.signIn("dev@example.com", "dummy-password")
        assertEquals("test-session", session.accessToken)
        assertEquals("platform-only", session.platformToken)
        val request = recordedRequest()
        val body = JSONObject(request.body.readUtf8())
        assertEquals("/api/v1/auth/login", request.path)
        assertEquals("POST", request.method)
        assertEquals("application/json; charset=utf-8", request.getHeader("Content-Type"))
        assertNull(request.getHeader("Authorization"))
        assertEquals("dev@example.com", body.getString("email"))
        assertEquals("dummy-password", body.getString("password"))
    }

    @Test
    fun acceptsOlderTokenField() = runBlocking {
        respond(200, """{"token":"older-token"}""")
        val session = api.signIn("dev@example.com", "dummy-password")
        assertEquals("older-token", session.accessToken)
        assertNull(session.platformToken)
    }

    @Test
    fun rejectsPlatformOnlyToken() {
        respond(200, """{"shuake_token":"platform-only"}""")
        assertProblem(ApiProblem.INVALID_RESPONSE) {
            api.signIn("dev@example.com", "dummy-password")
        }
    }

    @Test
    fun signsIntoChaoxingCoursesThroughTheCourseNode() = runBlocking {
        respond(200, """{"status":"success","courses":[]}""")

        api.signInPlatform("test-session", LearningPlatform.CHAOXING, "13800000000", "fixture-password")

        val request = recordedRequest()
        val body = JSONObject(request.body.readUtf8())
        assertEquals("/api/v1/course/login", request.path)
        assertEquals("chaoxing", body.getString("platform"))
        assertEquals("POST", request.method)
        assertEquals("Bearer test-session", request.getHeader("Authorization"))
        assertEquals("13800000000", body.getString("username"))
        assertEquals("fixture-password", body.getString("password"))
    }

    @Test
    fun chaoxingAttendanceKeepsItsOwnLoginEndpoint() = runBlocking {
        respond(200, """{"status":true}""")
        api.signInPlatform("test-session", LearningPlatform.CHAOXING, "user", "pass", attendance = true)
        val request = recordedRequest()
        assertEquals("/api/v1/chaoxing/login", request.path)
        assertFalse(JSONObject(request.body.readUtf8()).has("platform"))
    }

    @Test
    fun chaoxingQrLoginAndPollStayInTheirOriginalService() = runBlocking {
        for ((attendance, prefix) in listOf(false to "course", true to "chaoxing")) {
            respond(200, """{"session_id":"qr 1","qr_code":"$fixturePng"}""")
            respond(200, """{"status":"success"}""")
            val qr = api.startQrLogin("test-session", LearningPlatform.CHAOXING, attendance)
            assertEquals("/api/v1/$prefix/qr-login", recordedRequest().path)
            val status = api.qrLoginStatus("test-session", LearningPlatform.CHAOXING, qr.id, attendance)
            assertEquals(LearningQrStage.APPROVED, status.stage)
            assertLearningGet("/api/v1/$prefix/login-status/qr%201")
        }
    }

    @Test
    fun distinguishesAFailedChaoxingLoginFromAnExpiredStudySession() {
        respond(401, """{"detail":"学习通账号或密码错误"}""")
        respond(200, """{"logged_in":false}""")
        respond(401, """{"code":"AUTH_TOKEN_EXPIRED"}""")

        repeat(2) {
            assertProblem(ApiProblem.PLATFORM_LOGIN_FAILED) {
                api.signInPlatform("test-session", LearningPlatform.CHAOXING, "fixture", "wrong-password")
            }
        }
        assertProblem(ApiProblem.SESSION_EXPIRED) {
            api.signInPlatform("expired-session", LearningPlatform.CHAOXING, "fixture", "fixture-password")
        }
    }

    @Test
    fun sendsWisdomTreeCredentialsThroughItsExistingLoginEndpoint() = runBlocking {
        respond(200, """{"data":{"logged_in":true}}""")

        api.signInPlatform("test-session", LearningPlatform.ZHIHUISHU, "fixture", "fixture-password")
        val request = recordedRequest()
        val body = JSONObject(request.body.readUtf8())
        assertEquals("/api/v1/course/zhihuishu/password-login", request.path)
        assertEquals("POST", request.method)
        assertEquals("Bearer test-session", request.getHeader("Authorization"))
        assertEquals("fixture", body.getString("username"))
        assertEquals("fixture-password", body.getString("password"))
    }

    @Test
    fun rejectsWisdomTreePasswordLoginWhenTheResponseDataReportsFailure() {
        respond(200, """{"data":{"success":false}}""")

        assertProblem(ApiProblem.PLATFORM_LOGIN_FAILED) {
            api.signInPlatform("test-session", LearningPlatform.ZHIHUISHU, "fixture", "fixture-password")
        }
    }

    @Test
    fun platformPasswordLoginRequiresAnAffirmativeResult() {
        respond(200, "{}")
        respond(200, """{"data":{"message":"Login status unknown"}}""")

        repeat(2) {
            assertProblem(ApiProblem.INVALID_RESPONSE) {
                api.signInPlatform("test-session", LearningPlatform.CHAOXING, "fixture", "fixture-password")
            }
        }
    }

    @Test
    fun createsWisdomTreeQrSessionAndChecksItsOwnApprovalStatus() = runBlocking {
        respond(200, """{"session_id":"fixture 1","qr_code":"$fixturePng"}""")
        respond(200, """{"status":"scanned","qr_code":"$fixturePng"}""")
        respond(200, """{"status":"success"}""")

        val qr = api.startQrLogin("test-session", LearningPlatform.ZHIHUISHU)
        assertEquals("fixture 1", qr.id)
        val start = recordedRequest()
        assertEquals("POST", start.method)
        assertEquals("/api/v1/course/zhihuishu/qr-login", start.path)
        assertEquals("Bearer test-session", start.getHeader("Authorization"))
        assertEquals(0L, start.bodySize)

        val scanned = api.qrLoginStatus("test-session", LearningPlatform.ZHIHUISHU, qr.id)
        assertEquals(LearningQrStage.SCANNED, scanned.stage)
        assertEquals(qr.image.toList(), scanned.image?.toList())
        val approved = api.qrLoginStatus("test-session", LearningPlatform.ZHIHUISHU, qr.id)
        assertEquals(LearningQrStage.APPROVED, approved.stage)
        assertLearningGet("/api/v1/course/zhihuishu/login-status/fixture%201")
        assertLearningGet("/api/v1/course/zhihuishu/login-status/fixture%201")
    }

    @Test
    fun readsIcveScanConfirmationAndExpiryFromTheQrSession() = runBlocking {
        respond(200, """{"scene_id":2814,"qr_code":"$fixturePng"}""")
        respond(200, """{"logged_in":false,"scene_status":1}""")
        respond(200, """{"logged_in":true,"scene_status":1}""")
        respond(200, """{"logged_in":false,"status":"expired"}""")

        val qr = api.startQrLogin("test-session", LearningPlatform.ICVE)
        assertEquals("2814", qr.id)
        assertLearningGet("/api/v1/icve/qrcode")
        val stages = List(3) { api.qrLoginStatus("test-session", LearningPlatform.ICVE, qr.id).stage }
        assertEquals(listOf(LearningQrStage.SCANNED, LearningQrStage.APPROVED, LearningQrStage.EXPIRED), stages)
        repeat(3) { assertLearningGet("/api/v1/icve/qrcode/status/2814") }
    }

    @Test
    fun reportsAnExpiredQrSessionWhenTheStatusEndpointNoLongerHasIt() = runBlocking {
        respond(404, """{"detail":"登录二维码已失效"}""")
        respond(410, "{}")

        val stages = listOf(
            api.qrLoginStatus("test-session", LearningPlatform.ICVE, "fixture").stage,
            api.qrLoginStatus("test-session", LearningPlatform.ZHIHUISHU, "fixture").stage,
        )
        assertEquals(listOf(LearningQrStage.EXPIRED, LearningQrStage.EXPIRED), stages)
    }

    @Test
    fun rejectsAnUnrecognizedQrStatusInsteadOfDisplayingWaiting() {
        respond(200, "{}")

        assertProblem(ApiProblem.INVALID_RESPONSE) {
            api.qrLoginStatus("test-session", LearningPlatform.ICVE, "fixture")
        }
    }

    @Test
    fun aRejectedQrUpdateCannotApproveLoginEvenWithAnExistingPlatformSession() = runBlocking {
        respond(200, """{"logged_in":true,"status":"expired"}""")
        respond(200, """{"success":false,"status":"success"}""")

        assertEquals(
            LearningQrStage.EXPIRED,
            api.qrLoginStatus("test-session", LearningPlatform.ICVE, "fixture").stage,
        )
        assertEquals(
            LearningQrStage.FAILED,
            api.qrLoginStatus("test-session", LearningPlatform.ZHIHUISHU, "fixture").stage,
        )
    }

    @Test
    fun retriesTemporaryQrStatusFailuresWithoutStartingAnotherQrSession() = runBlocking {
        respond(200, """{"scene_id":"fixture","qr_code":"$fixturePng"}""")
        respond(200, """{"logged_in":false}""")
        respond(503, "{}")
        respond(503, "{}")
        respond(200, """{"logged_in":false,"scene_status":1}""")
        respond(200, """{"logged_in":true}""")
        val session = api.startQrLogin("test-session", LearningPlatform.ICVE)
        val stages = mutableListOf<LearningQrStage>()
        val pauses = mutableListOf<Long>()

        awaitLearningQrApproval(
            readStatus = { api.qrLoginStatus("test-session", LearningPlatform.ICVE, session.id) },
            onProgress = { stages += it.stage },
            pause = { pauses += it },
        )

        assertEquals(listOf(LearningQrStage.WAITING, LearningQrStage.SCANNED), stages)
        assertEquals(listOf(2_000L, 2_000L, 4_000L, 6_000L, 2_000L), pauses)
        assertLearningGet("/api/v1/icve/qrcode")
        repeat(5) { assertLearningGet("/api/v1/icve/qrcode/status/fixture") }
        assertEquals(6, server.requestCount)
    }

    @Test
    fun stopsQrPollingWhenTheServerRateLimitsIt() {
        respond(429, "{}")

        assertProblem(ApiProblem.RATE_LIMITED) {
            awaitLearningQrApproval(
                readStatus = { api.qrLoginStatus("test-session", LearningPlatform.ICVE, "fixture") },
                onProgress = { error("A rate limit must stop QR polling") },
                pause = {},
            )
        }

        assertEquals(1, server.requestCount)
    }

    @Test
    fun clearingAnExpiredQrDoesNotHideTheStudySessionExpiry() {
        respond(404, """{"code":"AUTH_TOKEN_EXPIRED"}""")

        assertProblem(ApiProblem.SESSION_EXPIRED) {
            api.qrLoginStatus("test-session", LearningPlatform.ICVE, "fixture")
        }
    }

    @Test
    fun rejectsQrImagesThatAreLinksRatherThanPngData() {
        respond(200, """{"scene_id":"fixture","qr_code":"https://example.com/qr.png"}""")
        assertProblem(ApiProblem.INVALID_RESPONSE) { api.startQrLogin("test-session", LearningPlatform.ICVE) }
        assertLearningGet("/api/v1/icve/qrcode")
    }

    @Test
    fun loadsActualBalanceWithBearerHeaderAndFormatsPlainDecimal() = runBlocking {
        respond(200, """{"balance":"120.00"}""")

        assertEquals("120", api.balance("test-session"))
        val request = recordedRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/points/balance", request.path)
        assertEquals("Bearer test-session", request.getHeader("Authorization"))
    }

    @Test
    fun differentiatesExpiredSessionAndInvalidCredentials() {
        respond(401, """{"code":"AUTH_TOKEN_EXPIRED"}""")
        respond(401, """{"detail":"invalid"}""")

        assertProblem(ApiProblem.SESSION_EXPIRED) { api.balance("old-session") }
        assertProblem(ApiProblem.INVALID_CREDENTIALS) {
            api.signIn("dev@example.com", "bad-password")
        }
    }

    @Test
    fun malformedExtremeBalanceReturnsAnApiError() {
        respond(200, """{"balance":"100e2147483647"}""")
        assertProblem(ApiProblem.INVALID_RESPONSE) { api.balance("test-session") }
    }

    @Test
    fun recognizesAnExpiredSessionEvenWithAnOversizedErrorBody() {
        respond(401, "x".repeat(2_100_000))
        assertProblem(ApiProblem.SESSION_EXPIRED) { api.balance("old-session") }
    }

    @Test
    fun recognizesTheServerExpiryCodeOnAForbiddenResponse() {
        respond(403, """{"code":"AUTH_TOKEN_EXPIRED"}""")
        assertProblem(ApiProblem.SESSION_EXPIRED) { api.balance("old-session") }
    }

    @Test
    fun readsLedgerAmountsAndUsesTheExistingSession() = runBlocking {
        respond(200, """{"items":[{"kind":"consume_point","amount":"-1.25","balance_after":18.75,"created_at":"2026-01-02T12:00:00+08:00"}]}""")
        val ledger = api.pointsLedger("test-session").single()
        assertEquals("consume_point", ledger.kind)
        assertEquals("-1.25", ledger.change.toPlainString())
        assertEquals("18.75", ledger.balanceAfter?.toPlainString())
        assertEquals("2026-01-02T12:00:00+08:00", ledger.createdAt)
        val request = recordedRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/points/ledger?limit=50", request.path)
        assertEquals("Bearer test-session", request.getHeader("Authorization"))
    }

    @Test
    fun loadsExistingDashboardTasksWithTheirReportedStatusAndProgress() = runBlocking {
        respond(
            200,
            """{"data":{"tasks":[
                {"task_id":"same","course_name":"数据结构","status":"running","updated_at":"2026-12-10T10:00:00+08:00","progress":{"completed_chapters":2,"total_chapters":5}},
                {"task_id":"same","course_name":"数据结构","status":"queued","updated_at":"2026-12-10T09:30:00+08:00"}
            ]}}""",
        )
        val task = api.dashboardTasks("test-session", DashboardTaskSource.CHAOXING).single()
        assertEquals("数据结构", task.title)
        assertEquals(DashboardTaskStatus.RUNNING, task.status)
        assertEquals("2/5", task.progress)
        assertLearningGet("/api/v1/course/tasks")
    }

    @Test
    fun dashboardUsesTheKnownReadOnlyRoutesForEachSource() = runBlocking {
        respond(200, """{"tasks":[]}""")
        respond(200, """{"data":[]}""")
        respond(200, """{"result":[]}""")
        assertEquals(emptyList<DashboardTask>(), api.dashboardTasks("test-session", DashboardTaskSource.CHAOXING_ATTENDANCE))
        assertEquals(emptyList<DashboardTask>(), api.dashboardTasks("test-session", DashboardTaskSource.ZHIHUISHU))
        assertEquals(emptyList<DashboardTask>(), api.dashboardTasks("test-session", DashboardTaskSource.ICVE))
        assertLearningGet("/api/v1/chaoxing/task-list")
        assertLearningGet("/api/v1/course/zhihuishu/tasks")
        assertLearningGet("/api/v1/icve/tasks")
    }

    @Test
    fun loadsRechargeAmountsAndPointsFromServerConfig() = runBlocking {
        respond(200, """{"tiers":[{"amount_yuan":"10.00","base_points":"200","bonus_points":"40","total_points":"240"}]}""")

        val tier = api.rechargeTiers("test-session").single()
        assertEquals("10", tier.amountYuan.toPlainString())
        assertEquals("40", tier.bonusPoints?.toPlainString())
        assertEquals("240", tier.totalPoints.toPlainString())
        assertLearningGet("/api/v1/points/config")
    }

    @Test
    fun exchangesRedeemCodeOnlyThroughTheAuthenticatedStudyServer() = runBlocking {
        respond(200, """{"points":"45.50"}""")

        assertEquals("45.5", api.redeemPoints("test-session", "fixture-code").toPlainString())
        val request = recordedRequest()
        assertEquals("/api/v1/points/redeem", request.path)
        assertEquals("POST", request.method)
        assertEquals("Bearer test-session", request.getHeader("Authorization"))
        assertEquals("fixture-code", JSONObject(request.body.readUtf8()).getString("code"))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun redeemRejectionDoesNotReportBadLoginOrCreditPoints() {
        respond(400, """{"detail":"兑换码无效"}""")
        respond(200, """{"success":false,"points":200}""")
        respond(401, """{"code":"AUTH_TOKEN_EXPIRED"}""")

        assertProblem(ApiProblem.REDEMPTION_REJECTED) { api.redeemPoints("test-session", "invalid-code") }
        assertProblem(ApiProblem.REDEMPTION_REJECTED) { api.redeemPoints("test-session", "invalid-code") }
        assertProblem(ApiProblem.SESSION_EXPIRED) { api.redeemPoints("test-session", "invalid-code") }
        assertEquals(3, server.requestCount)
    }

    @Test
    fun rejectsRedemptionWithFalseStatusEvenWhenPointsArePresent() {
        respond(200, """{"status":false,"points":200}""")

        assertProblem(ApiProblem.REDEMPTION_REJECTED) { api.redeemPoints("test-session", "invalid-code") }
    }

    @Test
    fun ambiguousRedemptionResponseTellsTheUserToCheckTheWallet() {
        respond(503, """{"detail":"Service unavailable"}""")
        respond(200, """{"success":true}""")

        repeat(2) {
            assertProblem(ApiProblem.REDEMPTION_UNCONFIRMED) { api.redeemPoints("test-session", "fixture-code") }
        }
        assertEquals(2, server.requestCount)
    }

    @Test
    fun rechargeRecordsRespectServerStatusAndAllowUnknownCreditedAmount() = runBlocking {
        respond(200, """{"items":[{"order_no":"demo-order","amount_yuan":2.5,"status":"pending","total_points":null}]}""")
        val order = api.rechargeOrders("test-session").single()
        assertEquals("demo-order", order.number)
        assertEquals("pending", order.status)
        assertEquals("2.5", order.amountYuan.toPlainString())
        assertNull(order.totalPoints)
        val request = recordedRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/points/orders?limit=10", request.path)
        assertEquals("Bearer test-session", request.getHeader("Authorization"))
    }

    @Test
    fun bothWalletHistoriesDistinguishEmptyResultsFromMalformedResponses() = runBlocking {
        respond(200, """{"items":[]}""")
        assertEquals(emptyList<PointsEntry>(), api.pointsLedger("test-session"))
        respond(200, """{"items":[]}""")
        assertEquals(emptyList<RechargeOrder>(), api.rechargeOrders("test-session"))
        respond(200, """{"items":{}}""")
        assertProblem(ApiProblem.INVALID_RESPONSE) { api.rechargeOrders("test-session") }
    }

    @Test
    fun loadsChaoxingCourseChaptersUsingTheCatalogIdentifiers() = runBlocking {
        respond(200, """{"data":[{"courseId":81,"clazzId":"104","cpi":"207","name":"大学英语"}]}""")
        respond(200, """{"chapters":[{"title":"第一章","has_finished":true},{"name":"第二章"}]}""")

        val course = api.courses("test-session", LearningPlatform.CHAOXING).single()
        assertEquals("大学英语", course.title)
        val lessons = api.lessons("test-session", LearningPlatform.CHAOXING, course)
        assertEquals(listOf("第一章", "第二章"), lessons.map(LessonEntry::title))
        assertEquals(true, lessons.first().finished)
        assertNull(lessons.last().finished)
        assertLearningGet("/api/v1/course/courses")
        assertLearningGet("/api/v1/course/chapters/81_104_207")
    }

    @Test
    fun loadsZhihuishuTermsAndCourseContentWithAnEncodedId() = runBlocking {
        respond(
            200,
            """{"data":[{"group":"秋季学期","courses":[{"courseId":"plan/2 A","courseName":"大学物理"}]}]}""",
        )
        respond(
            200,
            """{"data":{"chapterDtos":[{"chapterName":"运动","videoDtos":[{"videoName":"速度"}]}]}}""",
        )

        val course = api.courses("test-session", LearningPlatform.ZHIHUISHU).single()
        assertEquals("秋季学期", course.group)
        assertEquals("大学物理", course.title)
        val lesson = api.lessons("test-session", LearningPlatform.ZHIHUISHU, course).single()
        assertEquals("运动", lesson.section)
        assertEquals("速度", lesson.title)
        assertLearningGet("/api/v1/course/zhihuishu/courses/grouped")
        assertLearningGet("/api/v1/course/zhihuishu/courses/plan%2F2%20A")
    }

    @Test
    fun zhihuishuSupportsAFlatCatalogFromEitherEndpoint() = runBlocking {
        val catalog = """{"courses":[{"id":1,"name":"美术鉴赏","semesterName":"春季学期"}]}"""
        respond(200, catalog)
        respond(404, "{}")
        respond(200, catalog)

        repeat(2) {
            val course = api.courses("test-session", LearningPlatform.ZHIHUISHU).single()
            assertEquals("春季学期", course.group)
        }
        assertLearningGet("/api/v1/course/zhihuishu/courses/grouped")
        assertLearningGet("/api/v1/course/zhihuishu/courses/grouped")
        assertLearningGet("/api/v1/course/zhihuishu/courses")
    }

    @Test
    fun zhihuishuReadsFlatCoursesWhenTheGroupedResponseContainsNoGroups() = runBlocking {
        respond(200, """{"groups":[],"courses":[{"id":1,"name":"美术鉴赏","semesterName":"春季学期"}]}""")
        respond(200, """{"data":{"groups":[],"courses":[{"id":2,"name":"大学物理"}]}}""")
        respond(200, """{"groups":[]}""")

        assertEquals("美术鉴赏", api.courses("test-session", LearningPlatform.ZHIHUISHU).single().title)
        assertEquals("大学物理", api.courses("test-session", LearningPlatform.ZHIHUISHU).single().title)
        assertEquals(emptyList<CourseEntry>(), api.courses("test-session", LearningPlatform.ZHIHUISHU))
        assertEquals(3, server.requestCount)
    }

    @Test
    fun zhihuishuDoesNotFallBackWhenAGroupedResponseExplicitlyExpiresTheSession() {
        respond(404, """{"code":"AUTH_TOKEN_EXPIRED"}""")
        respond(200, """{"courses":[]}""")

        assertProblem(ApiProblem.SESSION_EXPIRED) { api.courses("test-session", LearningPlatform.ZHIHUISHU) }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun retrievesIcveLessonProgressAndAttendanceWithoutSendingAnyUpdates() = runBlocking {
        respond(
            200,
            """{"courses":[{"courseId":"212+A","courseInfoId":"1&2","classId":"3 4","courseName":"电工基础","_courseType":"MOOC"}]}""",
        )
        respond(200, """{"leaves":[{"name":"实验须知","_speed":"63.5","fileType":"PDF"}]}""")
        respond(
            200,
            """{"signs":[{"teachTitle":"周一课程","myStatus":"1"},{"teachTitle":"周三课程","myStatus":0},{"teachTitle":"周五课程"}]}""",
        )

        val course = api.courses("test-session", LearningPlatform.ICVE).single()
        assertEquals("电工基础", course.title)
        val lesson = api.lessons("test-session", LearningPlatform.ICVE, course).single()
        assertEquals(64, lesson.progress)
        assertEquals("PDF", lesson.format)
        val records = api.icveAttendance("test-session", checkNotNull(course.icveCourse))
        assertEquals(
            listOf(AttendanceStatus.SIGNED, AttendanceStatus.NOT_SIGNED, AttendanceStatus.UNKNOWN),
            records.map(AttendanceEntry::status),
        )
        val query = "course_id=212%2BA&course_info_id=1%262&class_id=3%204"
        assertLearningGet("/api/v1/icve/courses")
        assertLearningGet("/api/v1/icve/chapters?$query&course_type=MOOC")
        assertLearningGet("/api/v1/icve/signs?$query")
    }

    @Test
    fun readsChaoxingAttendanceHistoryAndKeepsUnrecognizedStatusesUnknown() = runBlocking {
        respond(
            200,
            """{"data":[{"courseName":"工程制图","timestamp":"2026-01-02T12:00:00+08:00","status":"failed"},{"status":"pending"}]}""",
        )

        val records = api.chaoxingAttendance("test-session")
        assertEquals("工程制图", records.first().title)
        assertEquals("2026-01-02T12:00:00+08:00", records.first().time)
        assertEquals(listOf(AttendanceStatus.FAILED, AttendanceStatus.UNKNOWN), records.map(AttendanceEntry::status))
        assertLearningGet("/api/v1/chaoxing/history")
    }

    @Test
    fun platformAuthorizationFailureKeepsTheStudySessionAndDoesNotTryAnotherEndpoint() {
        respond(401, """{"detail":"platform authorization required"}""")
        assertProblem(ApiProblem.PLATFORM_LOGIN_REQUIRED) { api.courses("test-session", LearningPlatform.ZHIHUISHU) }
        assertEquals(1, server.requestCount)

        respond(200, """{"logged_in":false,"courses":[]}""")
        assertProblem(ApiProblem.PLATFORM_LOGIN_REQUIRED) { api.courses("test-session", LearningPlatform.ICVE) }

        respond(401, """{"detail":{"code":"AUTH_TOKEN_EXPIRED"}}""")
        assertProblem(ApiProblem.SESSION_EXPIRED) { api.chaoxingAttendance("test-session") }
    }

    @Test
    fun invalidStudyTokenExpiresTheStudySessionOnLearningRequests() {
        respond(401, """{"detail":{"code":"AUTH_INVALID_TOKEN"}}""")
        respond(200, """{"error_code":"AUTH_INVALID_TOKEN","logged_in":false}""")

        repeat(2) {
            assertProblem(ApiProblem.SESSION_EXPIRED) { api.chaoxingAttendance("test-session") }
        }
    }

    @Test
    fun recognizesLegacyStudySessionErrorsOnLearningRequests() {
        respond(401, """{"detail":"Token has expired"}""")
        respond(401, """{"data":{"message":"Invalid authentication credentials."}}""")

        assertProblem(ApiProblem.SESSION_EXPIRED) { api.courses("test-session", LearningPlatform.CHAOXING) }
        assertProblem(ApiProblem.SESSION_EXPIRED) { api.chaoxingAttendance("test-session") }
    }

    @Test
    fun explicitPlatformErrorsAreKeptSeparateFromStudySessionErrors() {
        respond(401, """{"code":"PLATFORM_TOKEN_EXPIRED","detail":"Token has expired"}""")
        respond(401, """{"detail":"Platform token has expired"}""")

        assertProblem(ApiProblem.PLATFORM_LOGIN_REQUIRED) { api.courses("test-session", LearningPlatform.ICVE) }
        assertProblem(ApiProblem.PLATFORM_LOGIN_REQUIRED) { api.chaoxingAttendance("test-session") }
    }

    @Test fun accountCenterChecksTheFourIndependentServicesWithReadOnlyRequests() = runBlocking {
        respond(200, """{"status":"success","courses":[]}""")
        respond(200, """{"status":true,"data":[{"courseName":"课"}]}""")
        respond(200, """{"status":"success","data":{"logged_in":true}}""")
        respond(200, """{"logged_in":true}""")
        LearningAccount.entries.forEach { api.checkLearningAccount("test-session", it) }
        listOf("/course/courses", "/chaoxing/courses", "/course/zhihuishu/status", "/icve/status")
            .forEach { assertLearningGet("/api/v1$it") }
        assertEquals(4, server.requestCount)
    }

    @Test fun accountCenterRequiresEvidenceAndDistinguishesExpiredSessionFromPlatformLogin() {
        respond(200, """{"data":{"logged_in":false}}""")
        respond(401, """{"detail":"学习通登录已失效"}""")
        respond(401, """{"detail":{"code":"AUTH_TOKEN_EXPIRED"}}""")
        respond(503, "{}")
        respond(403, """{"detail":"接口当前不可访问"}""")
        respond(200, """{"status":"success"}""")
        respond(200, """{"status":false,"courses":[]}""")
        respond(200, """{"logged_in":false}""")
        fun check(problem: ApiProblem, account: LearningAccount) = assertProblem(problem) {
            api.checkLearningAccount("test-session", account)
        }
        check(ApiProblem.PLATFORM_LOGIN_REQUIRED, LearningAccount.ZHIHUISHU)
        check(ApiProblem.PLATFORM_LOGIN_REQUIRED, LearningAccount.CHAOXING_ATTENDANCE)
        check(ApiProblem.SESSION_EXPIRED, LearningAccount.CHAOXING_COURSES)
        check(ApiProblem.SERVER, LearningAccount.ICVE)
        check(ApiProblem.LEARNING_ACCESS, LearningAccount.ICVE)
        check(ApiProblem.INVALID_RESPONSE, LearningAccount.ZHIHUISHU)
        check(ApiProblem.REJECTED, LearningAccount.CHAOXING_ATTENDANCE)
        check(ApiProblem.PLATFORM_LOGIN_REQUIRED, LearningAccount.ICVE)
    }

    @Test fun accountCenterValidatesLegacyServerCatalogBeforeShowingAuthorized() = runBlocking {
        respond(404, "{}")
        respond(200, """{"courses":[]}""")
        api.checkLearningAccount("test-session", LearningAccount.ICVE)
        assertLearningGet("/api/v1/icve/status")
        assertLearningGet("/api/v1/icve/courses")
        respond(405, "{}")
        respond(401, """{"code":"PLATFORM_TOKEN_EXPIRED"}""")
        assertProblem(ApiProblem.PLATFORM_LOGIN_REQUIRED) {
            api.checkLearningAccount("test-session", LearningAccount.ZHIHUISHU)
        }
        assertLearningGet("/api/v1/course/zhihuishu/status")
        assertLearningGet("/api/v1/course/zhihuishu/courses/grouped")
    }

    @Test
    fun checksWisdomTreeAndIcveLoginBeforeLoadingProtectedContent() {
        respond(200, """{"data":{"logged_in":false}}""")
        respond(200, """{"logged_in":false}""")

        assertProblem(ApiProblem.PLATFORM_LOGIN_REQUIRED) {
            api.verifyLearningSession("test-session", LearningPlatform.ZHIHUISHU)
        }
        assertProblem(ApiProblem.PLATFORM_LOGIN_REQUIRED) {
            api.verifyLearningSession("test-session", LearningPlatform.ICVE)
        }
        assertLearningGet("/api/v1/course/zhihuishu/status")
        assertLearningGet("/api/v1/icve/status")
    }

    @Test
    fun checksChaoxingCoursesBeforeDisplayingAttendanceThatCouldBeEmptyWithoutLogin() {
        respond(400, """{"detail":"请先登录学习通"}""")

        assertProblem(ApiProblem.PLATFORM_LOGIN_REQUIRED) {
            api.verifyLearningSession("test-session", LearningPlatform.CHAOXING)
        }
        assertLearningGet("/api/v1/chaoxing/courses")
    }

    @Test
    fun doesNotTreatPermissionDenialOrServerFailureAsMissingPlatformLogin() {
        respond(403, """{"detail":"当前课程不可访问"}""")
        respond(503, "{}")

        assertProblem(ApiProblem.LEARNING_ACCESS) {
            api.verifyLearningSession("test-session", LearningPlatform.ICVE)
        }
        assertProblem(ApiProblem.SERVER) {
            api.verifyLearningSession("test-session", LearningPlatform.ZHIHUISHU)
        }
    }

    @Test
    fun allowsAnAuthorizedEmptyCatalogAndAnOlderServerWithoutTheStatusRoute() = runBlocking {
        respond(200, """{"courses":[]}""")
        respond(404, """{"detail":"Not Found"}""")
        respond(200, """{"courses":[]}""")

        api.verifyLearningSession("test-session", LearningPlatform.CHAOXING)
        api.verifyLearningSession("test-session", LearningPlatform.ICVE)
        assertEquals(emptyList<CourseEntry>(), api.courses("test-session", LearningPlatform.ICVE))
        assertLearningGet("/api/v1/chaoxing/courses")
        assertLearningGet("/api/v1/icve/status")
        assertLearningGet("/api/v1/icve/courses")
    }

    @Test
    fun readsPublicAnnouncementsWithoutAnAccountToken() = runBlocking {
        respond(
            200,
            """[{"title":"测试公告","content":"<p>公告正文</p>","published_at":null,"created_at":"2026-01-01"}]""",
        )

        val notice = api.announcements().single()
        assertEquals("测试公告", notice.title)
        assertEquals("<p>公告正文</p>", notice.contentHtml)
        assertEquals("2026-01-01", notice.publishedAt)
        val request = recordedRequest()
        assertEquals("/api/v1/site/announcements", request.path)
        assertNull(request.getHeader("Authorization"))
    }

    @Test
    fun rejectsUnexpectedRedirectWithoutForwardingBearerHeader() {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/redirected"))
        respond(200, """{"balance":0}""")

        assertProblem(ApiProblem.REJECTED) { api.balance("test-session") }
        assertEquals(1, server.requestCount)
    }

    private fun recordedRequest(): RecordedRequest =
        server.takeRequest(1, TimeUnit.SECONDS) ?: error("Expected API request")

    private fun assertLearningGet(path: String) {
        val request = recordedRequest()
        assertEquals("GET", request.method)
        assertEquals(path, request.path)
        assertEquals("Bearer test-session", request.getHeader("Authorization"))
        assertEquals(0L, request.bodySize)
    }

    private fun assertProblem(expected: ApiProblem, call: suspend () -> Any) {
        val error = assertThrows(StudyApiException::class.java) {
            runBlocking { call() }
        }
        assertEquals(expected, error.problem)
    }

    private fun respond(status: Int, body: String) {
        server.enqueue(MockResponse().setResponseCode(status).setBody(body))
    }

    private companion object {
        const val fixturePng =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jPHEAAAAASUVORK5CYII="
    }
}
