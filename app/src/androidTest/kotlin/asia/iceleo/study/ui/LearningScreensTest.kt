package asia.iceleo.study.ui

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import asia.iceleo.study.data.AttendanceEntry
import asia.iceleo.study.data.AttendanceStatus
import asia.iceleo.study.data.CourseContent
import asia.iceleo.study.data.CourseEntry
import asia.iceleo.study.data.LearningPage
import asia.iceleo.study.data.LearningPlatform
import asia.iceleo.study.data.LessonEntry
import asia.iceleo.study.data.StudySession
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
                SignedInApp(
                    state = state,
                    model = remember { StudyViewModel() },
                    snackbar = remember { SnackbarHostState() },
                    openExternal = { error("Learning services should open in the app") },
                    appearance = StudyAppearance.SYSTEM,
                    changeAppearance = {},
                )
            }
        }

        compose.onNodeWithText("学习服务").performClick()
        val courseTitles = listOf("学习通示例课程", "智慧树示例课程", icve.title)
        courseTitles.forEachIndexed { index, title ->
            compose.onAllNodesWithText("课程与章节")[index].performClick()
            compose.onNodeWithText(title).assertIsDisplayed()
            compose.onNodeWithContentDescription("返回").performClick()
        }

        compose.onAllNodesWithText("签到记录")[0].performClick()
        compose.onNodeWithText(chaoxingRecord.title).assertIsDisplayed()
        compose.onNodeWithText("签到失败").assertIsDisplayed()
        compose.onNodeWithContentDescription("返回").performClick()

        compose.onAllNodesWithText("签到记录")[1].performClick()
        compose.onNodeWithText("选择课程").assertIsDisplayed()
        compose.onNodeWithText(icve.title).performClick()
        compose.onNodeWithText(icveRecord.title).assertIsDisplayed()
        compose.onNodeWithText("已签到").assertIsDisplayed()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText("选择课程").assertIsDisplayed()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText("智慧树").assertIsDisplayed()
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
