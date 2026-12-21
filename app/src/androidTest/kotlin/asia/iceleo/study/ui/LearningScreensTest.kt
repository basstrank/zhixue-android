package asia.iceleo.study.ui

import android.graphics.Bitmap
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.AttendanceEntry
import asia.iceleo.study.data.AttendanceStatus
import asia.iceleo.study.data.AttendanceTarget
import asia.iceleo.study.data.CourseContent
import asia.iceleo.study.data.CourseEntry
import asia.iceleo.study.data.CourseTaskOptions
import asia.iceleo.study.data.CourseTaskRange
import asia.iceleo.study.data.EncryptedStudySessionStore
import asia.iceleo.study.data.LearningPage
import asia.iceleo.study.data.LearningPlatform
import asia.iceleo.study.data.LessonEntry
import asia.iceleo.study.data.StudySession
import asia.iceleo.study.data.VaultItem
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LearningScreensTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun allLearningServiceEntriesOpenNativePagesAndReturnToServices() {
        val icve = CourseEntry("智慧职教示例课程", "course_id=2&class_id=a%2Bb")
        val chaoxingRecord = AttendanceEntry("学习通示例签到", null, AttendanceStatus.FAILED)
        val icveRecord = AttendanceEntry("教室签到活动", null, AttendanceStatus.SIGNED)
        val state = SessionState.SignedIn(
            email = "fixture@example.com",
            session = StudySession("fixture-token", null),
            balance = LoadState.Ready("0"),
            learning = LearningState(
                catalogs = mapOf(
                    LearningPlatform.CHAOXING to LoadState.Ready(listOf(CourseEntry("学习通示例课程", "1"))),
                    LearningPlatform.ZHIHUISHU to LoadState.Ready(
                        listOf(CourseEntry("智慧树示例课程", "2", group = "秋季学期")),
                    ),
                    LearningPlatform.ICVE to LoadState.Ready(listOf(icve)),
                ),
                chaoxingAttendance = LoadState.Ready(listOf(chaoxingRecord)),
                detail = CourseDetail(
                    LearningPage.ICVE_ATTENDANCE,
                    checkNotNull(icve.detailKey),
                    LoadState.Ready(CourseContent.Attendance(listOf(icveRecord))),
                ),
            ),
        )
        compose.setContent {
            ZhixueTheme {
                val context = LocalContext.current
                SignedInApp(
                    state = state,
                    model = remember { StudyViewModel(EncryptedStudySessionStore(context, "fixture-learning")) },
                    snackbar = remember { SnackbarHostState() },
                    appearance = StudyAppearance.SYSTEM,
                    changeAppearance = {},
                )
            }
        }

        compose.onNodeWithText("学习服务").performClick()
        val courseTitles = listOf("学习通示例课程", "智慧树示例课程", icve.title)
        val platforms = listOf("学习通", "智慧树", "智慧职教")
        courseTitles.forEachIndexed { index, title ->
            compose.onAllNodesWithText("课程与章节")[index].performClick()
            compose.onNodeWithText(title).assertIsDisplayed()
            val platform = platforms[index]
            compose.onNodeWithText("登录$platform").performClick()
            compose.onNodeWithText("${platform}登录").assertIsDisplayed()
            if (platform == "智慧职教") {
                compose.onNodeWithText("生成二维码").assertIsDisplayed()
            } else {
                compose.onNodeWithText("${platform}账号").assertIsDisplayed()
                compose.onNodeWithText("登录$platform").assertIsNotEnabled()
            }
            compose.onNodeWithContentDescription("返回").performClick()
            compose.onNodeWithText(title).assertIsDisplayed()
            compose.onNodeWithContentDescription("返回").performClick()
        }

        compose.onAllNodesWithText("签到记录")[0].performClick()
        compose.onNodeWithText(chaoxingRecord.title).assertIsDisplayed()
        compose.onNodeWithText("签到失败").assertIsDisplayed()
        compose.onNodeWithContentDescription("返回").performClick()

        compose.onAllNodesWithText("签到记录")[1].performClick()
        compose.onNodeWithText("选择课程").assertIsDisplayed()
        compose.onNodeWithText("登录智慧职教").assertIsDisplayed()
        compose.onNodeWithText(icve.title).performClick()
        compose.onNodeWithText(icveRecord.title).assertIsDisplayed()
        compose.onNodeWithText("已签到").assertIsDisplayed()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText("选择课程").assertIsDisplayed()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText("智慧树").assertIsDisplayed()
    }

    @Test
    fun eachUnauthorizedServiceOpensItsOwnLoginOncePerVisit() {
        val required = LoadState.Failed(ApiProblem.PLATFORM_LOGIN_REQUIRED.message, ApiProblem.PLATFORM_LOGIN_REQUIRED)
        setLearningState(mutableStateOf(LearningState(
            catalogs = LearningPlatform.entries.associateWith { required },
            chaoxingAttendance = required,
        )))
        compose.onNodeWithText("学习服务").performClick()

        fun checkVisit(label: String, index: Int, platform: LearningPlatform, title: String) {
            compose.onAllNodesWithText(label)[index].performClick()
            compose.onNodeWithText("${platform.label}登录").assertIsDisplayed()
            compose.onNodeWithContentDescription("返回").performClick()
            compose.onNodeWithText(title).assertIsDisplayed()
            compose.onNodeWithText("${platform.label}登录").assertDoesNotExist()
            compose.onNodeWithContentDescription("返回").performClick()
        }

        checkVisit("课程与章节", 0, LearningPlatform.CHAOXING, "学习通课程")
        checkVisit("课程与章节", 1, LearningPlatform.ZHIHUISHU, "智慧树课程")
        checkVisit("课程与章节", 2, LearningPlatform.ICVE, "智慧职教课程")
        checkVisit("签到记录", 0, LearningPlatform.CHAOXING, "学习通签到记录")
        checkVisit("签到记录", 1, LearningPlatform.ICVE, "智慧职教签到记录")
        checkVisit("课程与章节", 0, LearningPlatform.CHAOXING, "学习通课程")
    }

    @Test
    fun loginOpensOnlyAfterMissingAuthorizationAndReturnsToTheRequestedService() {
        val platform = LearningPlatform.ZHIHUISHU
        val learning = mutableStateOf(LearningState(
            catalogs = mapOf(platform to LoadState.Failed(ApiProblem.NETWORK.message, ApiProblem.NETWORK)),
        ))
        setLearningState(learning)
        compose.onNodeWithText("学习服务").performClick()
        compose.onAllNodesWithText("课程与章节")[1].performClick()
        compose.onNodeWithText(ApiProblem.NETWORK.message).assertIsDisplayed()
        compose.onNodeWithText("智慧树登录").assertDoesNotExist()

        compose.runOnIdle {
            val failure = LoadState.Failed(ApiProblem.PLATFORM_LOGIN_REQUIRED.message, ApiProblem.PLATFORM_LOGIN_REQUIRED)
            learning.value = LearningState(catalogs = mapOf(platform to failure))
        }
        compose.onNodeWithText("智慧树登录").assertIsDisplayed()

        compose.runOnIdle {
            learning.value = LearningState(
                catalogs = mapOf(platform to LoadState.Ready(listOf(CourseEntry("登录后的智慧树课程", "2")))),
                login = PlatformLogin(platform, LoadState.Ready(PlatformLoginResult.Authorized)),
            )
        }
        compose.onNodeWithText("登录后的智慧树课程").assertIsDisplayed()
        compose.onNodeWithText("智慧树登录").assertDoesNotExist()
    }

    private fun setLearningState(learning: androidx.compose.runtime.State<LearningState>) {
        val session = StudySession("fixture-token", null)
        compose.setContent {
            ZhixueTheme {
                val context = LocalContext.current
                SignedInApp(
                    state = SessionState.SignedIn("fixture@example.com", session, learning = learning.value),
                    model = remember { StudyViewModel(EncryptedStudySessionStore(context, "fixture-auto-login")) },
                    snackbar = remember { SnackbarHostState() },
                    appearance = StudyAppearance.SYSTEM,
                    changeAppearance = {},
                )
            }
        }
    }

    @Test
    fun chaoxingLoginSubmitsEnteredCredentials() {
        var result: Pair<String, String>? = null
        compose.setContent {
            ZhixueTheme {
                PlatformLoginScreen(
                    platform = LearningPlatform.CHAOXING,
                    state = LoadState.Idle,
                    signIn = { username, password -> result = username to password },
                    startQrLogin = {},
                    resetLogin = {},
                )
            }
        }
        compose.onNodeWithText("登录学习通").assertIsNotEnabled()
        compose.onNodeWithText("学习通账号").performTextInput("fixture-user")
        compose.onNodeWithText("学习通密码").performTextInput("fixture-password")
        compose.onNodeWithText("登录学习通").performClick()
        compose.runOnIdle { assertEquals("fixture-user" to "fixture-password", result) }
    }

    @Test
    fun platformLoginFillsOnlyTheSelectedMatchingVaultAccountAndWaitsForSubmit() {
        var result: Pair<String, String>? = null
        compose.setContent {
            ZhixueTheme {
                PlatformLoginScreen(
                    platform = LearningPlatform.CHAOXING,
                    state = LoadState.Idle,
                    signIn = { username, password -> result = username to password },
                    startQrLogin = {},
                    resetLogin = {},
                    loadVault = {
                        listOf(
                            VaultItem("1", "chaoxing", "saved-user", "saved-password", ""),
                            VaultItem("2", "zhihuishu", "other-platform", "other-password", ""),
                        )
                    },
                )
            }
        }

        compose.onNodeWithText("从密码夹填充").performScrollTo().performClick()
        compose.onNodeWithText("other-platform").assertDoesNotExist()
        compose.onNodeWithText("saved-user").performClick()
        compose.runOnIdle { assertEquals(null, result) }
        compose.onNodeWithText("登录学习通").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("saved-user" to "saved-password", result) }
    }

    @Test
    fun wisdomTreeOffersPasswordAndDisplaysQrAuthorizationProgress() {
        val state = mutableStateOf<LoadState<PlatformLoginResult>>(LoadState.Idle)
        val image = ByteArrayOutputStream().use { buffer ->
            Bitmap.createBitmap(12, 12, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, buffer)
            buffer.toByteArray()
        }
        compose.setContent {
            ZhixueTheme {
                PlatformLoginScreen(
                    platform = LearningPlatform.ZHIHUISHU,
                    state = state.value,
                    signIn = { _, _ -> },
                    startQrLogin = { state.value = LoadState.Ready(PlatformLoginResult.ScanCode(image, scanned = true)) },
                    resetLogin = { state.value = LoadState.Idle },
                )
            }
        }

        compose.onNodeWithText("智慧树账号").assertIsDisplayed()
        compose.onNodeWithText("扫码登录").performClick()
        compose.onNodeWithText("生成二维码").performClick()
        compose.onNodeWithContentDescription("智慧树登录二维码").assertIsDisplayed()
        compose.onNodeWithText("已扫码，请在 智慧树 App 确认。").assertIsDisplayed()
        compose.onNodeWithText("账号密码").performClick()
        compose.onNodeWithText("智慧树账号").assertIsDisplayed()
    }

    @Test
    fun courseRangeSearchUsesOriginalIdsAndAnExpiredSelectionBlocksStarting() {
        val entries = (1..8).map { LessonEntry("课件$it", taskChapterId = "id-$it") }
        val lessons = mutableStateOf(CourseContent.Lessons(entries))
        var submitted: CourseTaskRange? = null
        compose.setContent {
            ZhixueTheme {
                CourseDetailScreen(
                    course = CourseEntry("实验课", "key"),
                    content = LoadState.Ready(lessons.value),
                    attendance = false,
                    refresh = {},
                    taskControls = {
                        CourseTaskControls(
                            platform = LearningPlatform.ICVE,
                            courseId = "key",
                            lessons = lessons.value,
                            enabled = true,
                            receipt = LoadState.Idle,
                            start = { submitted = it.range },
                            openTask = {}, openTasks = {}, openWallet = {},
                        )
                    },
                )
            }
        }

        fun choose(label: String, number: Int) {
            compose.onNodeWithText(label).performScrollTo().performClick()
            compose.onNodeWithText("搜索名称或序号").performTextInput(number.toString())
            compose.onNodeWithText("$number · 课件$number").performClick()
        }
        choose("从哪里开始", 7)
        choose("到哪里结束", 3)
        val start = compose.onNodeWithText("开始学习任务")
        start.assertIsNotEnabled()
        choose("到哪里结束", 8)
        start.performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(CourseTaskRange("id-7", "id-8"), submitted)
            lessons.value = CourseContent.Lessons(entries.dropLast(1))
        }
        start.assertIsNotEnabled()
        compose.onNodeWithText("重置").performScrollTo().performClick()
        start.performScrollTo().performClick()
        compose.runOnIdle { assertEquals(CourseTaskRange(), submitted) }
    }

    @Test
    fun icveCompletionEmailSettingIsForwardedWhenStartingTheSelectedCourse() {
        var submitted: CourseTaskOptions? = null
        var opened: String? = null
        val receipt = androidx.compose.runtime.mutableStateOf<LoadState<String>>(LoadState.Idle)
        compose.setContent {
            ZhixueTheme {
                CourseTaskControls(
                    platform = LearningPlatform.ICVE,
                    courseId = "icve-fixture-course",
                    enabled = true,
                    receipt = receipt.value,
                    start = { options ->
                        submitted = options
                        receipt.value = LoadState.Ready("fixture-task")
                    },
                    openTask = { opened = it },
                    openTasks = {},
                    openWallet = {},
                )
            }
        }

        val emailSwitch = compose.onNode(isToggleable())
        if (emailSwitch.fetchSemanticsNode().config[SemanticsProperties.ToggleableState] == ToggleableState.On) {
            emailSwitch.performClick()
        }
        emailSwitch.assertIsOff()
        compose.runOnIdle { assertEquals(null, submitted) }
        compose.onNodeWithText("开始学习任务").performClick()
        compose.runOnIdle {
            assertEquals(false, submitted?.emailNotify)
            assertEquals("fixture-task", opened)
        }
    }

    @Test
    fun attendanceRequiresExplicitConfirmationBeforeSubmittingTheSelectedActivity() {
        val target = AttendanceTarget.Icve("fixture-sign")
        var submitted: AttendanceTarget? = null
        compose.setContent {
            ZhixueTheme {
                AttendancePrompt(submit = { selected, _, _, _ -> submitted = selected; true }) { open ->
                    CourseDetailScreen(
                        course = CourseEntry("实验课", "course-key"),
                        content = LoadState.Ready(CourseContent.Attendance(listOf(
                            AttendanceEntry("课堂签到活动", null, AttendanceStatus.NOT_SIGNED, target = target),
                            AttendanceEntry("已经签过", null, AttendanceStatus.SIGNED),
                        ))),
                        attendance = true,
                        refresh = {},
                        openAttendance = open,
                    )
                }
            }
        }

        compose.onNodeWithText("提交签到").performClick()
        compose.onNodeWithText("提交本人签到").assertIsDisplayed()
        compose.runOnIdle { assertEquals(null, submitted) }
        compose.onNodeWithText("确认签到").performClick()
        compose.runOnIdle { assertEquals(target, submitted) }
    }

    @Test
    fun courseDetailDisplaysReportedProgressAndProvidesARefresh() {
        var refreshes = 0
        val content = CourseContent.Lessons(
            listOf(LessonEntry("实验须知", "第一章", progress = 64, format = "PDF")),
        )
        compose.setContent {
            ZhixueTheme {
                CourseDetailScreen(
                    course = CourseEntry("电工基础", "123"),
                    content = LoadState.Ready(content),
                    attendance = false,
                    refresh = { refreshes++ },
                )
            }
        }

        compose.onNodeWithText("第一章").assertIsDisplayed()
        compose.onNodeWithText("实验须知").assertIsDisplayed()
        compose.onNodeWithText("学习进度 64%", substring = true).assertIsDisplayed()
        compose.onNodeWithText("刷新").performClick()
        compose.runOnIdle { assertEquals(1, refreshes) }
    }
}
