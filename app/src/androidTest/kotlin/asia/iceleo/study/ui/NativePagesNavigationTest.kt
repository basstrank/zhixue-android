package asia.iceleo.study.ui

import android.content.Context
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import asia.iceleo.study.BuildConfig
import asia.iceleo.study.R
import asia.iceleo.study.data.Announcement
import asia.iceleo.study.data.DashboardTask
import asia.iceleo.study.data.DashboardTaskLog
import asia.iceleo.study.data.DashboardTaskSource
import asia.iceleo.study.data.DashboardTaskStatus
import asia.iceleo.study.data.EncryptedStudySessionStore
import asia.iceleo.study.data.LearningPage
import asia.iceleo.study.data.StudyApi
import asia.iceleo.study.data.StudyPage
import asia.iceleo.study.data.StudySession
import asia.iceleo.study.ui.update.InstalledUpdateAnnouncement
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativePagesNavigationTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun updateAnnouncementWaitsForTheDashboardAndStaysDismissedOnReturn() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val version = context.resources.getInteger(R.integer.update_announcement_version)
        assumeTrue(version == BuildConfig.VERSION_CODE)
        val prefs = context.getSharedPreferences("update_announcements", Context.MODE_PRIVATE)
        val readKey = "read_$version"
        val wasRead = prefs.getBoolean(readKey, false).takeIf { prefs.contains(readKey) }
        prefs.edit().remove(readKey).commit()
        val canShow = mutableStateOf(false)
        val title = context.getString(R.string.update_announcement_title)
        try {
            compose.setContent {
                ZhixueTheme {
                    val model = remember {
                        StudyViewModel(
                            EncryptedStudySessionStore(context, "fixture-dashboard-announcement"), StudyApi(loopbackApi),
                        )
                    }
                    SignedInApp(
                        state = SessionState.SignedIn("fixture@example.com", StudySession("fixture-token", null)),
                        model = model,
                        snackbar = remember { SnackbarHostState() },
                        appearance = StudyAppearance.SYSTEM,
                        changeAppearance = {},
                        dashboardOverlay = { if (canShow.value) InstalledUpdateAnnouncement() },
                    )
                }
            }
            compose.onNodeWithText("学习服务").performClick()
            compose.runOnIdle { canShow.value = true }
            compose.onNodeWithText(title).assertDoesNotExist()

            compose.onNodeWithText("工作台").performClick()
            compose.onNodeWithText(title).assertIsDisplayed()
            compose.onNodeWithText("知学 ${BuildConfig.VERSION_NAME}").assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.update_announcement_confirm)).performClick()
            compose.onNodeWithText(title).assertDoesNotExist()
            compose.onNodeWithText("学习服务").performClick()
            compose.onNodeWithText("工作台").performClick()
            compose.onNodeWithText(title).assertDoesNotExist()
        } finally {
            val edit = prefs.edit()
            if (wasRead == null) edit.remove(readKey) else edit.putBoolean(readKey, wasRead)
            edit.commit()
        }
    }

    @Test
    fun registrationAndPasswordRecoveryOpenNativeFormsFromSignIn() {
        compose.setContent {
            ZhixueTheme {
                val context = LocalContext.current
                val model = remember {
                    StudyViewModel(EncryptedStudySessionStore(context, "fixture-native-access"), StudyApi(loopbackApi))
                }
                StudyApp(StudyAppearance.SYSTEM, {}, model)
            }
        }

        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText("登录知学")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("创建账号").performScrollTo().performClick()
        compose.onNodeWithText("用户名").assertIsDisplayed()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText("找回密码").performScrollTo().performClick()
        compose.onNodeWithText("注册邮箱").assertIsDisplayed()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText("隐私与权限").performScrollTo().performClick()
        compose.onNodeWithText("设备上的数据").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun accountServicesTutorialAndAnnouncementOpenNativeContent() {
        val announcement = Announcement("新版公告 / 第 1 期", "<p>这里是公告正文。</p>", "2026-12-10T12:00:00+08:00")
        compose.setContent {
            ZhixueTheme {
                val context = LocalContext.current
                val model = remember {
                    StudyViewModel(EncryptedStudySessionStore(context, "fixture-native-services"), StudyApi(loopbackApi))
                }
                SignedInApp(
                    state = SessionState.SignedIn(
                        "fixture@example.com", StudySession("fixture-token", null),
                        balance = LoadState.Ready("25"),
                        announcements = LoadState.Ready(listOf(announcement)),
                    ),
                    model = model,
                    snackbar = remember { SnackbarHostState() },
                    appearance = StudyAppearance.SYSTEM,
                    changeAppearance = {},
                )
            }
        }

        val shortcuts = LearningPage.entries.map { it.page.title } + listOf(
            "查看钱包", StudyPage.SHOP.title, StudyPage.VAULT.title, StudyPage.INVITE.title,
        )
        for (shortcut in shortcuts) {
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(shortcut))
            compose.onNodeWithText(shortcut).assertIsDisplayed()
        }
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("使用教程"))
        compose.onNodeWithText("使用教程").performClick()
        compose.onNodeWithText("打开账号设置").assertIsDisplayed()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("网站公告"))
        compose.onNodeWithText("网站公告").performClick()
        compose.onNodeWithText("查看公告原文").performClick()
        compose.onNodeWithText("这里是公告正文。").assertIsDisplayed()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithContentDescription("返回").performClick()

        compose.onNodeWithText("我的").performClick()
        val destinations = mapOf(
            StudyPage.SHOP to "我的订单",
            StudyPage.VAULT to "刷新密码夹",
            StudyPage.INVITE to "我的专属邀请链接",
            StudyPage.ACCOUNT to "知学账号",
            StudyPage.FEEDBACK to "问题描述（必填）",
            StudyPage.PRIVACY to "设备上的数据",
        )
        for ((page, expectedControl) in destinations) {
            compose.onNodeWithText(page.title).performScrollTo().performClick()
            if (page == StudyPage.PRIVACY) compose.onNodeWithText(expectedControl).performScrollTo()
            compose.onNodeWithText(expectedControl).assertIsDisplayed()
            compose.onNodeWithContentDescription("返回").performClick()
        }

        compose.onNodeWithText("网站公告").performScrollTo().performClick()
        compose.onNodeWithText(announcement.title).assertIsDisplayed()
        compose.onNodeWithContentDescription("返回").performClick()

        compose.onNodeWithText("我的商城订单").performScrollTo().performClick()
        compose.onNodeWithText("商城状态").assertDoesNotExist()
        compose.onNode(hasText("我的订单") and isSelected()).assertIsDisplayed()
    }

    @Test
    fun endingAChaoxingTaskRequiresConfirmation() {
        val source = DashboardTaskSource.CHAOXING
        val task = DashboardTask(source, "task-1", "学习通测试课程", DashboardTaskStatus.RUNNING, null, "2/4")
        var requests = 0
        compose.setContent {
            ZhixueTheme {
                DashboardTaskDetailScreen(
                    source, "task-1", LoadState.Ready(listOf(task)), null, {}, {},
                    stopTask = { requests++ },
                )
            }
        }

        compose.onNodeWithText("结束任务").performClick()
        compose.runOnIdle { org.junit.Assert.assertEquals(0, requests) }
        compose.onNodeWithText("暂不结束").performClick()
        compose.onNodeWithText("结束任务").performClick()
        compose.onNodeWithText("确认结束").performClick()
        compose.runOnIdle { org.junit.Assert.assertEquals(1, requests) }
    }

    @Test
    fun taskDetailLabelsUnconfirmedProgressAsLastRecorded() {
        val source = DashboardTaskSource.CHAOXING
        val task = DashboardTask(source, "task-1", "学习通测试课程", DashboardTaskStatus.AWAITING_CONFIRMATION, null, "10/129")
        compose.setContent {
            ZhixueTheme {
                DashboardTaskDetailScreen(source, "task-1", LoadState.Ready(listOf(task)), null, {}, {})
            }
        }

        compose.onNodeWithText("执行待核实").assertIsDisplayed()
        compose.onNodeWithText("最近记录的进度 10/129").assertIsDisplayed()
    }

    @Test
    fun dashboardFiltersTasksAndShowsTheirNativeDetailsAndLogs() {
        val source = DashboardTaskSource.CHAOXING
        val success = DashboardTask(source, "done-1", "已完成的课程", DashboardTaskStatus.COMPLETED, null, "4/4")
        val failure = DashboardTask(
            source, "failed-1", "待查看的课程", DashboardTaskStatus.FAILED, null, "2/4",
            statusMessage = "学习通平台会话已失效",
        )
        compose.setContent {
            ZhixueTheme {
                val context = LocalContext.current
                val model = remember {
                    StudyViewModel(EncryptedStudySessionStore(context, "fixture-task-details"), StudyApi(loopbackApi))
                }
                SignedInApp(
                    state = SessionState.SignedIn(
                        "fixture@example.com", StudySession("fixture-token", null),
                        balance = LoadState.Ready("25"),
                        dashboardTasks = mapOf(source to LoadState.Ready(listOf(success, failure))),
                        taskLogs = TaskLogs(source, "failed-1", listOf(DashboardTaskLog(null, "error", "服务端已记录失败"))),
                    ),
                    model = model,
                    snackbar = remember { SnackbarHostState() },
                    appearance = StudyAppearance.SYSTEM,
                    changeAppearance = {},
                )
            }
        }

        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("失败 1"))
        compose.onNodeWithText("失败 1").performClick()
        compose.onNodeWithText("已完成的课程").assertDoesNotExist()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("待查看的课程"))
        compose.onNodeWithText("待查看的课程").performClick()
        compose.onNodeWithText("任务详情").assertIsDisplayed()
        compose.onNodeWithText("进度 2/4").assertIsDisplayed()
        compose.onNodeWithText("学习通平台会话已失效").assertIsDisplayed()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("服务端已记录失败"))
        compose.onNodeWithText("服务端已记录失败").assertIsDisplayed()
    }

    private val loopbackApi = "https://127.0.0.1:1/api/v1"
}
