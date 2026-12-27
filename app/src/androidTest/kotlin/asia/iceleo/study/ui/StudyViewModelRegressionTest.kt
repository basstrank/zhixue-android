package asia.iceleo.study.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import asia.iceleo.study.data.*
import asia.iceleo.study.notify.CourseSchedule
import asia.iceleo.study.notify.DeadlineCenter
import asia.iceleo.study.notify.DeadlineSender
import asia.iceleo.study.data.update.UpdateOffer
import asia.iceleo.study.data.update.UpdateResponse
import asia.iceleo.study.ui.update.AppUpdate
import asia.iceleo.study.ui.update.UpdateViewModel
import asia.iceleo.study.ui.update.restoreUpdatePrefs
import asia.iceleo.study.widget.WidgetTarget
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StudyViewModelRegressionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val owner = object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }
    private val platform = LearningPlatform.CHAOXING
    private val course = CourseEntry("旧课程", "81_104_207")
    private val session = StudySession("fixture-session", null)
    private val cache = object : OfflineCourseCache {
        var cached: CachedCourseList? = CachedCourseList(listOf(course), 1)
        val clearStarted = CompletableDeferred<Unit>()
        var allowClear: CompletableDeferred<Unit>? = null
        override suspend fun load(session: StudySession, platform: LearningPlatform) = cached
        override suspend fun save(session: StudySession, platform: LearningPlatform, entries: List<CourseEntry>): Boolean {
            cached = CachedCourseList(entries, 2)
            return true
        }
        override suspend fun clear(platform: LearningPlatform?): Boolean {
            clearStarted.complete(Unit)
            allowClear?.await()
            cached = null
            return true
        }
    }
    private lateinit var model: StudyViewModel

    private fun start(
        withDeadlines: Boolean = false,
        balance: () -> String = { "70" },
        respond: (String) -> Pair<Int, String>,
    ) {
        val store = object : StudySessionStore {
            override suspend fun load() = SavedStudySession("fixture@example.com", session)
            override suspend fun save(value: SavedStudySession) = true
            override suspend fun clear() = true
        }
        val api = StudyApi(networkAvailable = { false }, openConnection = { url ->
            val (status, body) = if (url.path.endsWith("/points/balance")) 200 to """{"balance":"${balance()}"}"""
                else respond(url.path.removePrefix("/api/v1"))
            object : HttpURLConnection(url) {
                override fun getResponseCode() = status
                override fun getInputStream() = body.byteInputStream()
                override fun getErrorStream() = body.byteInputStream()
                override fun getOutputStream() = ByteArrayOutputStream()
                override fun connect() = Unit
                override fun disconnect() = Unit
                override fun usingProxy() = false
            }
        })
        main {
            val deadlineCenter = if (withDeadlines) {
                val prefs = compose.activity.getSharedPreferences("deadline-ui-fixture", 0)
                DeadlineCenter(prefs, api, object : DeadlineSender {
                    override fun post(owner: String, schedule: CourseSchedule) = false
                    override fun cancel(id: String) = Unit
                    override fun clear() = Unit
                })
            } else null
            val factory = viewModelFactory { initializer { StudyViewModel(store, api, cache, deadlines = deadlineCenter) } }
            model = ViewModelProvider(owner, factory)[StudyViewModel::class.java]
        }
    }

    private fun main(action: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(action)

    private suspend fun awaitState(predicate: (SessionState.SignedIn) -> Boolean) =
        withTimeout(5_000) { model.state.filterIsInstance<SessionState.SignedIn>().first(predicate) }

    @After fun finish() {
        cache.allowClear?.complete(Unit)
        main { owner.viewModelStore.clear() }
    }

    @Test fun deadlineInInboxOpensTheMatchingCourseAndStopsWhenCompleted() {
        val day = LocalDate.now(courseZone).plusDays(3)
        start(withDeadlines = true) { path ->
            when (path) {
                "/course/courses" -> 200 to """{"courses":[{"id":"42","name":"工程制图","deadline":"$day"}]}"""
                "/course/chapters/42" -> 200 to """{"chapters":[{"title":"投影","has_finished":false}]}"""
                "/course/zhihuishu/courses/grouped", "/icve/courses" -> 200 to """{"courses":[]}"""
                else -> 200 to "[]"
            }
        }
        compose.setContent { ZhixueTheme { StudyApp(StudyAppearance.SYSTEM, {}, model) } }
        waitForAccountText("学习服务")
        compose.onNodeWithContentDescription("消息中心").performClick()
        compose.onNodeWithText("课程截止").performScrollTo().performClick()
        waitForAccountText("学习通 · 工程制图")
        compose.onNodeWithText("截止日期 $day · 剩余 3 天").assertIsDisplayed()
        compose.onNodeWithText("查看课程").performClick()
        waitForAccountText("工程制图")
        compose.onNodeWithText("截止日期 $day · 剩余 3 天").assertIsDisplayed()
        compose.onNodeWithText("本机标为已完成").performClick()
        compose.onNodeWithText("截止日期 $day · 已完成").assertIsDisplayed()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText("学习通 · 工程制图").assertDoesNotExist()
        assertTrue(model.deadlineBook.value.reminders.isEmpty())
    }

    @Test fun deadlineListRefreshUsesNewDateAndFinishedLessonsStopReminders() {
        val first = LocalDate.now(courseZone).plusDays(7)
        val revised = first.minusDays(6)
        var date = first
        start(withDeadlines = true) { path ->
            when (path) {
                "/course/courses" -> 200 to """{"courses":[{"id":"42","name":"制图基础","end_date":"$date"}]}"""
                "/course/chapters/42" -> 200 to """{"chapters":[{"title":"投影","has_finished":true}]}"""
                "/course/zhihuishu/courses/grouped", "/icve/courses" -> 200 to """{"courses":[]}"""
                else -> 200 to "[]"
            }
        }
        compose.setContent { ZhixueTheme { StudyApp(StudyAppearance.SYSTEM, {}, model) } }
        waitForAccountText("学习服务")
        compose.onNodeWithText("学习服务").performClick()
        compose.onAllNodesWithText("课程与章节")[0].performClick()
        waitForAccountText("截止日期 $first · 剩余 7 天")
        date = revised
        main { model.loadCourses(platform, force = true) }
        waitForAccountText("截止日期 $revised · 剩余 1 天")
        assertEquals(revised, model.deadlineBook.value.reminders.single().date)
        compose.onNodeWithText("制图基础").performClick()
        waitForAccountText("截止日期 $revised · 已完成")
        assertTrue(model.deadlineBook.value.reminders.isEmpty())
        main { model.signOut() }
        waitForAccountText("登录知学")
        assertTrue(model.deadlineBook.value.courses.isEmpty())
    }

    private fun openAccountCenter(tab: String = "我的") {
        compose.setContent { ZhixueTheme { StudyApp(StudyAppearance.SYSTEM, {}, model) } }
        waitForAccountText("学习服务")
        compose.onNodeWithText(tab).performClick()
        compose.onNodeWithText("账号状态中心").performScrollTo().performClick()
    }

    private fun waitForAccountText(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun accountCenterRefreshesOnlyTheReauthorizedService() {
        val reads = LearningAccount.entries.associateWith { AtomicInteger() }
        val accepted = java.util.concurrent.ConcurrentHashMap.newKeySet<LearningAccount>()
        val endpoints = mapOf(
            "/course/login" to LearningAccount.CHAOXING_COURSES,
            "/chaoxing/login" to LearningAccount.CHAOXING_ATTENDANCE,
            "/course/zhihuishu/password-login" to LearningAccount.ZHIHUISHU,
        )
        start { path ->
            val target = LearningAccount.entries.firstOrNull { it.path == path }
            val login = endpoints[path]
            when {
                target != null -> {
                    reads.getValue(target).incrementAndGet()
                    when {
                        target == LearningAccount.ICVE -> 200 to """{"logged_in":true}"""
                        target !in accepted -> 401 to """{"code":"PLATFORM_TOKEN_EXPIRED"}"""
                        target == LearningAccount.ZHIHUISHU -> 200 to """{"data":{"logged_in":true}}"""
                        else -> 200 to """{"courses":[]}"""
                    }
                }
                login != null -> {
                    accepted.add(login)
                    200 to """{"logged_in":true}"""
                }
                else -> 200 to "[]"
            }
        }
        openAccountCenter()
        waitForAccountText("已授权 1 / 4 项服务")
        listOf(
            "学习通签到" to LearningAccount.CHAOXING_ATTENDANCE,
            "学习通课程" to LearningAccount.CHAOXING_COURSES,
            "智慧树课程" to LearningAccount.ZHIHUISHU,
        ).forEachIndexed { index, (name, account) ->
            val label = account.platform.label
            compose.onNodeWithContentDescription("重新登录$name").performScrollTo().performClick()
            waitForAccountText("${label}登录")
            compose.onNodeWithText("${label}账号").performTextInput("fixture")
            compose.onNodeWithText("${label}密码").performTextInput("test-only")
            compose.onNodeWithText("登录$label").performScrollTo().performClick()
            waitForAccountText("已授权 ${index + 2} / 4 项服务")
            compose.onNodeWithContentDescription("重新登录$name").assertDoesNotExist()
            assertTrue(accepted.contains(account))
            reads.forEach { (key, counter) -> assertEquals(if (key in accepted) 2 else 1, counter.get()) }
        }
    }

    @Test fun accountCenterSupportsQrLoginRetryAndCancellation() {
        val checks = LearningAccount.entries.associateWith { AtomicInteger() }
        val qr = AtomicInteger()
        val image = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jPHEAAAAASUVORK5CYII="
        start { path ->
            val account = LearningAccount.entries.firstOrNull { it.path == path }
            val read = account?.let { checks.getValue(it).incrementAndGet() }
            when (path) {
                "/course/courses", "/chaoxing/courses" -> 200 to """{"courses":[]}"""
                "/course/zhihuishu/status" -> if (read == 1) 503 to "{}" else 200 to """{"data":{"logged_in":true}}"""
                "/icve/status" -> 200 to """{"logged_in":${qr.get() > 0}}"""
                "/icve/qrcode" -> 200 to """{"scene_id":22,"qr_code":"$image"}"""
                "/icve/qrcode/status/22" -> {
                    qr.incrementAndGet()
                    200 to """{"logged_in":true,"scene_status":1}"""
                }
                else -> 200 to "[]"
            }
        }
        openAccountCenter("学习服务")
        waitForAccountText("暂无法确认")
        compose.onNodeWithContentDescription("重新登录智慧树课程").assertDoesNotExist()
        compose.onNodeWithContentDescription("刷新智慧树课程").performScrollTo().performClick()
        waitForAccountText("已授权 3 / 4 项服务")
        val signIn = "重新登录智慧职教课程与签到"
        compose.onNodeWithContentDescription(signIn).performScrollTo().performClick()
        waitForAccountText("智慧职教登录")
        compose.onNodeWithContentDescription("返回").performClick()
        waitForAccountText("已授权 3 / 4 项服务")
        assertEquals(1, checks.getValue(LearningAccount.ICVE).get())
        compose.onNodeWithContentDescription(signIn).performScrollTo().performClick()
        compose.onNodeWithText("生成二维码").performScrollTo().performClick()
        waitForAccountText("已授权 4 / 4 项服务")
        assertEquals(1, qr.get())
        assertEquals(listOf(1, 1, 2, 2), checks.values.map { it.get() })
        compose.onNodeWithText("全部刷新").performScrollTo().performClick()
        compose.waitUntil(5_000) { checks.values.map { it.get() } == listOf(2, 2, 3, 3) }
        waitForAccountText("已授权 4 / 4 项服务")
    }

    @Test fun accountCenterDiscardsStaleRepliesAndClearsOnSignOut() = runBlocking {
        val blocked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val reads = AtomicInteger()
        val target = LearningAccount.CHAOXING_COURSES
        start { path ->
            when (path) {
                target.path -> if (reads.incrementAndGet() == 1) {
                    blocked.countDown()
                    release.await(8, TimeUnit.SECONDS)
                    401 to """{"code":"PLATFORM_TOKEN_EXPIRED"}"""
                } else 200 to """{"courses":[]}"""
                "/course/login" -> 200 to """{"logged_in":true}"""
                "/auth/login" -> 200 to """{"access_token":"new-fixture-session"}"""
                else -> 200 to "[]"
            }
        }
        try {
            awaitState { true }
            main { repeat(2) { model.checkLearningAccount(target) } }
            assertTrue(blocked.await(5, TimeUnit.SECONDS))
            main { model.signInPlatform(platform, "fixture", "test-only") }
            awaitState { it.learning.loginFor(platform) == LoadState.Ready(PlatformLoginResult.Authorized) }
            main { model.checkLearningAccount(target) }
            awaitState { it.learning.accountChecks[target] is LoadState.Ready }
            release.countDown()
            main { model.signOut() }
            withTimeout(5_000) { model.state.filterIsInstance<SessionState.SignedOut>().first() }
            main { model.signIn("other@example.com", "test-only") }
            assertTrue(awaitState { true }.learning.accountChecks.isEmpty())
            assertEquals(2, reads.get())
        } finally {
            release.countDown()
        }
    }

    private fun weekFixture(start: LocalDate, active: Boolean): String {
        val days = (0L..6L).joinToString(",") { offset ->
            val debit = active && offset == 0L
            """{"date":"${start.plusDays(offset)}","amount":"${if (debit) "70.21" else "0"}","count":${if (debit) 501 else 0}}"""
        }
        val courses = if (active) """[{"platform":"CHAOXING","date":"$start","name":"概率论","completed":true,"progress":"已完成"},
            {"platform":"ICVE","date":"$start","name":"电路分析","completed":false,"progress":"课件 1/4"}]""" else "[]"
        return """{"start":"$start","end":"${start.plusDays(6)}","days":[$days],"courses":$courses,"unidentified":0}"""
    }

    @Test fun weeklyEntryRetriesAndReturnsFromWallet() {
        val reads = AtomicInteger()
        start { path ->
            when (path) {
                "/points/weekly" -> if (reads.incrementAndGet() == 1) 503 to "{}"
                    else 200 to weekFixture(LocalDate.now(courseZone).weekStart(), true)
                "/points/ledger", "/points/orders" -> 200 to """{"items":[]}"""
                else -> 200 to "[]"
            }
        }
        compose.setContent { ZhixueTheme { StudyApp(StudyAppearance.SYSTEM, {}, model) } }
        waitForAccountText("学习周报")
        compose.onNodeWithText("学习周报").performClick()
        waitForAccountText(ApiProblem.SERVER.message)
        compose.onNodeWithText("重试").performClick()
        waitForAccountText("钱包扣款 · 501 笔")
        compose.onNodeWithText("70.21").assertIsDisplayed()
        compose.onNodeWithText("2 门").assertIsDisplayed()
        compose.onNodeWithText("1 门").assertIsDisplayed()
        compose.onNodeWithText("查看钱包").performClick()
        waitForAccountText("R 点钱包")
        compose.onNodeWithContentDescription("返回").performClick()
        waitForAccountText("钱包扣款 · 501 笔")
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("电路分析"))
        compose.onNodeWithText("电路分析").assertIsDisplayed()
        compose.onNodeWithText("概率论").assertIsDisplayed()
    }

    @Test fun weeklyHistorySelectsCorrectDatesAndClearsPriorRows() {
        val current = LocalDate.now(courseZone).weekStart()
        compose.setContent {
            ZhixueTheme {
                WeeklyReportScreen("sample", { day ->
                    readWeekFixture(day, day == current)
                }, { error("unexpected expiry") }, {})
            }
        }
        waitForAccountText("钱包扣款 · 501 笔")
        compose.onNodeWithText("下一周").assertIsNotEnabled()
        compose.onNodeWithText("上一周").performClick()
        waitForAccountText("本周暂无扣款")
        compose.onNodeWithText("70.21").assertDoesNotExist()
        compose.onNodeWithText("下一周").assertIsEnabled()
        compose.onNodeWithText("回到本周").performClick()
        waitForAccountText("钱包扣款 · 501 笔")
        compose.onNodeWithText("下一周").assertIsNotEnabled()
    }

    private fun readWeekFixture(day: LocalDate, active: Boolean) = WeeklyReport(
        emptyList(), (0L..6L).map {
            val paid = active && it == 0L
            DailyDebits(day.plusDays(it), if (paid) 501 else 0, (if (paid) "70.21" else "0").toBigDecimal())
        }, 0,
    )

    @Test fun weeklySlowReplyCannotReplaceTheNewWeek() {
        val current = LocalDate.now(courseZone).weekStart()
        val waiting = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        compose.setContent {
            ZhixueTheme {
                WeeklyReportScreen("sample", { day ->
                    if (day == current) { started.complete(Unit); waiting.await() }
                    readWeekFixture(day, day == current)
                }, { error("unexpected expiry") }, {})
            }
        }
        compose.waitUntil(5_000) { started.isCompleted }
        compose.onNodeWithText("上一周").performClick()
        waitForAccountText("本周暂无扣款")
        waiting.complete(Unit)
        compose.waitForIdle()
        compose.onNodeWithText("本周暂无扣款").assertIsDisplayed()
        compose.onNodeWithText("70.21").assertDoesNotExist()
    }

    @Test fun weeklyExpiredSessionClosesReport() {
        start { path -> if (path == "/points/weekly") 401 to "{}" else 200 to "[]" }
        compose.setContent { ZhixueTheme { StudyApp(StudyAppearance.SYSTEM, {}, model) } }
        waitForAccountText("学习周报")
        compose.onNodeWithText("学习周报").performClick()
        compose.waitUntil(10_000) { model.state.value is SessionState.SignedOut }
        compose.onNodeWithText("学习周报").assertDoesNotExist()
    }

    @Test fun widgetOpensEachMetricOnceFromDashboardAndOtherTabs() {
        start { 200 to "[]" }
        val target = mutableStateOf<WidgetTarget?>(WidgetTarget.DONE)
        compose.setContent {
            ZhixueTheme {
                StudyApp(StudyAppearance.SYSTEM, {}, model,
                    widgetTarget = target.value, onWidgetHandled = { target.value = null })
            }
        }
        val targets = listOf(WidgetTarget.DONE, WidgetTarget.COURSES, WidgetTarget.SIGNS, WidgetTarget.DONE)
        for ((index, item) in targets.withIndex()) {
            if (index > 0) compose.runOnIdle { target.value = item }
            val title = requireNotNull(item.metric).title
            waitForAccountText(title)
            compose.onNodeWithText(title).assertIsDisplayed()
            assertNull(target.value)
            compose.onNodeWithText("关闭").performClick()
            compose.onNodeWithText(title).assertDoesNotExist()
            if (item == WidgetTarget.COURSES) compose.onNodeWithText("学习服务").performClick()
        }
    }

    @Test fun widgetEntryIsAvailableInAccountAppearance() {
        start { 200 to "[]" }
        compose.setContent { ZhixueTheme { StudyApp(StudyAppearance.SYSTEM, {}, model) } }
        waitForAccountText("学习服务")
        compose.onNodeWithText("我的").performClick()
        compose.onNodeWithText("添加桌面小组件").performScrollTo().assertIsDisplayed()
    }

    @Test fun todayBoardOpensThreeFilteredListsAndSyncsIcveOnDemand() {
        val today = LocalDate.now()
        val midnight = today.atStartOfDay(ZoneId.systemDefault()).toInstant()
        val icveReads = AtomicInteger()
        start { path ->
            when (path) {
                "/course/tasks" -> 200 to """[
                    {"id":"1","course_name":"线性代数","status":"completed","updated_at":"$midnight"},
                    {"id":"2","course_name":"昨天的任务","status":"completed","updated_at":"${midnight.minusSeconds(1)}"},
                    {"id":"3","course_name":"英语听力","status":"running","course_id":"en"},
                    {"id":"4","course_name":"英语听力","status":"running","course_id":"en"}]"""
                "/chaoxing/task-list", "/course/zhihuishu/tasks", "/icve/tasks" -> 200 to "[]"
                "/chaoxing/tasks" -> 200 to """{"data":[{"courseName":"课堂点名","activeId":"1","type":"normal","courseId":"a"}]}"""
                "/chaoxing/chat-activities" -> 200 to """{"data":[{"activeId":"2","name":"实验班点名","chatId":"5","type":"normal"}]}"""
                "/icve/status" -> 200 to """{"logged_in":true}"""
                "/icve/courses" -> 200 to """{"courses":[{"courseName":"高等数学","courseId":"7","courseInfoId":"8","classId":"9"}]}"""
                "/icve/signs" -> {
                    icveReads.incrementAndGet()
                    200 to """{"signs":[{"signId":"42","myStatus":0,"teachTitle":"早课","teachDate":"$today"}]}"""
                }
                else -> 404 to "{}"
            }
        }
        compose.setContent { ZhixueTheme { StudyApp(StudyAppearance.SYSTEM, {}, model) } }
        fun metric(label: String, value: String) = hasText(label) and hasText(value)
        fun detail(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(isDialog()))
        compose.waitUntil(10_000) {
            compose.onAllNodes(metric("待签到", "2")).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodes(metric("今日完成", "1")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("今日学习看板").assertIsDisplayed()
        compose.onNodeWithText("暂无法估算").assertIsDisplayed()
        compose.onNode(metric("今日完成", "1")).performClick()
        compose.onNodeWithText("今日完成的任务").assertIsDisplayed()
        detail("线性代数").assertIsDisplayed()
        detail("昨天的任务").assertDoesNotExist()
        compose.onNodeWithText("关闭").performClick()
        compose.onNode(metric("剩余课程", "1")).performClick()
        compose.onNodeWithText("剩余课程明细").assertIsDisplayed()
        detail("英语听力").assertIsDisplayed()
        compose.onNodeWithText("关闭").performClick()
        compose.onNode(metric("待签到", "2")).performClick()
        compose.onNodeWithText("课堂点名").assertIsDisplayed()
        compose.onNodeWithText("实验班点名").assertIsDisplayed()
        assertEquals(0, icveReads.get())
        compose.onNodeWithText("同步智慧职教今日签到").performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("早课").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("早课").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("关闭").performClick()
        compose.onNode(metric("待签到", "3")).assertIsDisplayed()
        assertEquals(1, icveReads.get())
    }

    @Test fun todayBoardShowsUnavailableInsteadOfZeroAndRecoversOnRefresh() {
        val offline = java.util.concurrent.atomic.AtomicBoolean(true)
        start { path ->
            when (path) {
                "/course/tasks", "/chaoxing/tasks" -> if (offline.get()) 503 to "{}" else 200 to "[]"
                else -> 200 to "[]"
            }
        }
        compose.setContent { ZhixueTheme { StudyApp(StudyAppearance.SYSTEM, {}, model) } }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("今日学习看板").fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("剩余课程") and hasText("—")).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("尚未获取学习通课程的数据。").fetchSemanticsNodes().isNotEmpty()
        }
        offline.set(false)
        compose.onNodeWithText("刷新看板").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("暂无剩余课程").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("关闭").performClick()
        compose.onNode(hasText("剩余课程") and hasText("0")).assertIsDisplayed()
    }

    @Test fun postponedVersionRemainsInMessagesAfterMarkAllAndRechecksWhenOpened() {
        start { path ->
            when (path) {
                "/course/tasks", "/chaoxing/task-list", "/course/zhihuishu/tasks", "/icve/tasks" -> 200 to "[]"
                "/feedback" -> 200 to """{"items":[]}"""
                "/chaoxing/tasks", "/chaoxing/chat-activities" -> 200 to """{"data":[]}"""
                else -> error(path)
            }
        }
        val activity = compose.activity
        val app = activity.application
        val prefs = app.getSharedPreferences("app_update", 0)
        val before = prefs.all.toMap()
        val requests = AtomicInteger()
        try {
            prefs.edit().clear().commit()
            val updates = UpdateViewModel(app, { code, _ ->
                val offer = UpdateOffer(code + 1, "9.8.7", 1, "ab".repeat(32),
                    "https://study.iceleo.asia/download/android/test.apk", "优化学习体验", false)
                UpdateResponse(offer.takeIf { requests.incrementAndGet() <= 2 }, 24)
            })
            compose.setContent {
                ZhixueTheme {
                    AppUpdate(updates.state.collectAsState().value, updates, activity) {
                        StudyApp(StudyAppearance.SYSTEM, {}, model, checkForUpdate = { updates.check(true) },
                            updateReminder = updates.reminder.collectAsState().value,
                            onSignedIn = updates::onSignedIn)
                    }
                }
            }
            fun awaitText(text: String) = compose.waitUntil(5_000) {
                compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
            }
            awaitText("稍后")
            compose.onNodeWithText("稍后").performClick()
            compose.onNodeWithContentDescription("消息中心").performClick()
            compose.onNodeWithText("知学 9.8.7 可更新").assertIsDisplayed()
            compose.onNodeWithText("未读 1 条").assertIsDisplayed()
            compose.onNodeWithText("全部已读").performClick()
            compose.onNodeWithText("未读 1 条").assertDoesNotExist()
            assertEquals(1, requests.get())
            compose.onNodeWithText("知学 9.8.7 可更新").performClick()
            awaitText("立即更新")
            compose.onNodeWithText("稍后").performClick()
            compose.onNodeWithText("知学 9.8.7 可更新").performClick()
            awaitText("当前已是最新版本。")
            compose.onNodeWithText("知道了").performClick()
            compose.onNodeWithText("知学 9.8.7 可更新").assertDoesNotExist()
            assertEquals(3, requests.get())
        } finally {
            restoreUpdatePrefs(prefs, before)
        }
    }

    @Test fun inboxCombinesFailureAndFeedbackAndOpensTheMatchingReply() {
        start { path ->
            when (path) {
                "/course/tasks" -> 200 to """[{"id":"45","course_name":"测试课程","status":"failed"}]"""
                "/chaoxing/task-list", "/course/zhihuishu/tasks", "/icve/tasks" -> 200 to "[]"
                "/feedback" -> 200 to """{"items":[{"id":8,"content":"查进度","status":"replied",
                    "reply_count":1,"replies":[{"content":"已恢复显示","admin":"客服"}]}]}"""
                else -> 404 to "{}"
            }
        }
        compose.setContent { ZhixueTheme { StudyApp(StudyAppearance.SYSTEM, {}, model) } }
        fun awaitText(text: String) = compose.waitUntil(5_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        awaitText("学习服务")
        compose.onNodeWithContentDescription("消息中心").performClick()
        awaitText("未读 2 条")
        compose.onNodeWithText("任务").performClick()
        compose.onNodeWithText("测试课程").assertIsDisplayed()
        compose.onNodeWithText("反馈有回复").assertDoesNotExist()
        compose.onNodeWithText("反馈").performClick()
        compose.onNodeWithText("反馈有回复").performClick()
        awaitText("已恢复显示")
        compose.onNodeWithText("已恢复显示").assertIsDisplayed()
        compose.onNodeWithContentDescription("返回").performClick()
        awaitText("未读 1 条")
    }

    @Test fun accountAndBalanceAlertsBecomeUnreadAgainAfterRecovery() {
        start { 200 to "[]" }
        val prefs = compose.activity.getSharedPreferences("inbox_reads", 0)
        val before = prefs.all.toMap()
        val owner = session.localId
        val signedIn = SessionState.SignedIn("fixture@example.com", session)
        val affected = signedIn.copy(
            learning = LearningState(catalogs = mapOf(platform to
                LoadState.Failed("", ApiProblem.PLATFORM_LOGIN_REQUIRED))),
            balance = LoadState.Ready("0"),
        )
        val warnings = affected.inboxMessages(null, emptyList())
        val state = mutableStateOf(affected)
        try {
            InboxReadState(prefs, owner).markRead(warnings)
            compose.setContent {
                ZhixueTheme {
                    SignedInApp(state.value, model, remember { SnackbarHostState() }, StudyAppearance.SYSTEM, {})
                }
            }
            compose.runOnIdle {
                assertTrue(warnings.none(InboxReadState(prefs, owner)::unread))
                state.value = signedIn.copy(
                    learning = LearningState(catalogs = mapOf(platform to LoadState.Ready(emptyList()))),
                    balance = LoadState.Ready("40"),
                )
            }
            compose.runOnIdle { state.value = affected }
            compose.onNodeWithText("2").assertIsDisplayed()
        } finally {
            restoreUpdatePrefs(prefs, before)
        }
    }

    @Test fun localReadsSurviveProcessRecreationAndNeverCrossOwnersOrVersions() {
        val prefs = compose.activity.getSharedPreferences("fixture_inbox_reads", 0)
        val first = InboxMessage("update:23", "test", "", InboxTarget.Update)
        val next = first.copy(key = "update:24")
        try {
            InboxReadState(prefs, "first").markRead(listOf(first))
            assertFalse(InboxReadState(prefs, "first").unread(first))
            assertTrue(InboxReadState(prefs, "second").unread(first))
            assertTrue(InboxReadState(prefs, "first").unread(next))
        } finally {
            prefs.edit().clear().commit()
        }
    }

    @Test fun laterPromptsAgainWhenTheSameAccountSignsBackIn() {
        start { path ->
            when (path) {
                "/auth/login" -> 200 to """{"access_token":"next-session"}"""
                "/chaoxing/tasks", "/chaoxing/chat-activities" -> 200 to """{"data":[]}"""
                "/points/ledger", "/points/orders" -> 200 to """{"items":[]}"""
                "/course/tasks", "/chaoxing/task-list", "/course/zhihuishu/tasks", "/icve/tasks" -> 200 to "[]"
                else -> error(path)
            }
        }
        val activity = compose.activity
        val app = activity.applicationContext as Application
        val prefs = app.getSharedPreferences("app_update", 0)
        val before = prefs.all.toMap()
        val requests = AtomicInteger()
        try {
            prefs.edit().clear().commit()
            val updates = UpdateViewModel(app, { code, _ ->
                requests.incrementAndGet()
                UpdateResponse(UpdateOffer(code + 1, "fixture", 1, "ab".repeat(32),
                    "https://study.iceleo.asia/download/android/test.apk", "修复登录提醒", false), 24)
            })
            compose.setContent {
                ZhixueTheme {
                    AppUpdate(updates.state.collectAsState().value, updates, activity) {
                        StudyApp(StudyAppearance.SYSTEM, {}, model, onSignedIn = updates::onSignedIn)
                    }
                }
            }
            fun awaitText(text: String) = compose.waitUntil(5_000) {
                compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
            }
            awaitText("稍后")
            compose.onNodeWithText("稍后").performClick()
            compose.onNodeWithText("立即更新").assertDoesNotExist()
            main { model.signOut() }
            awaitText("登录知学")
            compose.onNodeWithText("立即更新").assertDoesNotExist()
            main { model.signIn("fixture@example.com", "fixture-password") }
            awaitText("立即更新")
            compose.onNodeWithText("知学 fixture").assertIsDisplayed()
            compose.onNodeWithText("稍后").assertIsDisplayed()
            assertEquals(2, requests.get())
        } finally {
            restoreUpdatePrefs(prefs, before)
        }
    }

    private fun openChaoxingCourse(
        records: () -> Pair<Int, String> = { 200 to "[]" },
        balance: () -> String = { "70" },
        chapters: String = "[]",
        pricing: () -> Pair<Int, String> = { 200 to """{"price_tiers":[{"max_jobs":null,"price":"2"}]}""" },
        createTask: () -> Pair<Int, String>,
    ) {
        start(balance = balance) { path ->
            when (path) {
                "/course/courses" -> 200 to """{"courses":[{"id":"81_104_207","name":"测试课程"}]}"""
                "/course/chapters/81_104_207" -> 200 to """{"chapters":$chapters}"""
                "/points/config" -> pricing()
                "/course/login" -> 200 to """{"logged_in":true}"""
                "/course/start" -> createTask()
                "/course/tasks" -> records()
                "/chaoxing/tasks", "/chaoxing/chat-activities" -> 200 to """{"data":[]}"""
                "/points/ledger", "/points/orders" -> 200 to """{"items":[]}"""
                "/chaoxing/task-list", "/course/zhihuishu/tasks", "/icve/tasks" -> 200 to "[]"
                else -> error(path)
            }
        }
        compose.setContent { ZhixueTheme { StudyApp(StudyAppearance.SYSTEM, {}, model) } }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("学习服务").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("学习服务").performClick()
        compose.onAllNodesWithText("课程与章节")[0].performClick()
        compose.onNodeWithText("测试课程").performClick()
    }

    @Test fun estimateRecalculatesRangeAndShortfallWithoutSubmitting() {
        val starts = AtomicInteger()
        val reads = AtomicInteger()
        openChaoxingCourse(
            balance = { "10.00" },
            chapters = (1..4).joinToString(",", "[", "]") {
                """{"title":"第${it}节","id":"c$it","jobCount":"6","has_finished":false}"""
            },
            pricing = {
                reads.incrementAndGet()
                200 to """{"price_tiers":[{"max_jobs":5,"price":"2"},{"max_jobs":null,"price":"3"}]}"""
            },
        ) { starts.incrementAndGet(); 500 to "{}" }
        waitForAccountText("预计消耗 12 R 点")
        compose.onNodeWithText("当前余额 10 R 点").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("还差 2 R 点").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("打开 R 点钱包").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("到哪里结束").performScrollTo().performClick()
        compose.onNodeWithText("2 · 第2节").performClick()
        compose.onNodeWithText("预计消耗 6 R 点").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("预计剩余 4 R 点").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("还差 2 R 点").assertDoesNotExist()
        compose.onNodeWithText("重置").performScrollTo().performClick()
        compose.onNodeWithText("还差 2 R 点").performScrollTo().assertIsDisplayed()
        assertEquals(1, reads.get())
        compose.onNodeWithText("打开 R 点钱包").performScrollTo().performClick()
        waitForAccountText("充值与兑换")
        assertEquals(0, starts.get())
    }

    @Test fun estimateRecoversFromUnavailablePricingAndRefreshesBalance() {
        val attempts = AtomicInteger()
        val funds = AtomicInteger(10)
        openChaoxingCourse(
            balance = { funds.get().toString() },
            chapters = """[{"title":"绪论","id":"c1","jobCount":1,"has_finished":false}]""",
            pricing = {
                if (attempts.incrementAndGet() == 1) 503 to "{}"
                else 200 to """{"price_tiers":[{"max_jobs":null,"price":"2.25"}]}"""
            },
        ) { error("Unexpected course creation") }
        waitForAccountText("暂无法获取计费规则")
        compose.onNodeWithText("当前余额 10 R 点").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("开始学习任务").performScrollTo().assertIsEnabled()
        funds.set(20)
        compose.onNodeWithText("刷新预估").performScrollTo().performClick()
        waitForAccountText("预计剩余 17.75 R 点")
        compose.onNodeWithText("当前余额 20 R 点").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("预计消耗 2.25 R 点").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("暂无法获取计费规则").assertDoesNotExist()
    }

    @Test fun estimatesSwitchFromZhihuishuVideosToIcveCellsWithoutReusingPrices() {
        start(balance = { "4" }) { path ->
            when (path) {
                "/points/config" -> 200 to """{"price_tiers":[{"max_jobs":null,"price":"2"}],"icve_chapter_price":"1.25"}"""
                "/course/zhihuishu/courses/grouped" -> 200 to """{"courses":[{"id":"z","name":"基础力学"}]}"""
                "/course/zhihuishu/courses/z" -> 200 to """{"data":{}}"""
                "/course/zhihuishu/videos/z" -> 200 to """{"videos":[
                    {"chapter_id":"a","id":"1","status":"completed"},
                    {"chapter_id":"a","id":"2","status":"pending"},
                    {"chapter_id":"a","id":"3","status":"pending"}
                ]}"""
                "/icve/courses" -> 200 to """{"courses":[{"courseId":"i","courseInfoId":"b","classId":"c","name":"电路实验"}]}"""
                "/icve/chapters" -> 200 to """{"leaves":[
                    {"id":"1","_speed":100,"fileType":"PDF"},
                    {"id":"2","_speed":25,"fileType":"img"},
                    {"id":"3","_speed":0,"fileType":"考试"}
                ]}"""
                else -> 200 to "[]"
            }
        }
        compose.setContent { ZhixueTheme { StudyApp(StudyAppearance.SYSTEM, {}, model) } }
        waitForAccountText("学习服务")
        compose.onNodeWithText("学习服务").performClick()
        compose.onAllNodesWithText("课程与章节")[1].performScrollTo().performClick()
        waitForAccountText("基础力学")
        compose.onNodeWithText("基础力学").performClick()
        waitForAccountText("预计消耗 4 R 点")
        compose.onNodeWithText("预计剩余 0 R 点").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("打开 R 点钱包").assertDoesNotExist()
        repeat(2) { compose.onNodeWithContentDescription("返回").performClick() }
        compose.onAllNodesWithText("课程与章节")[2].performScrollTo().performClick()
        waitForAccountText("电路实验")
        compose.onNodeWithText("电路实验").performClick()
        waitForAccountText("预计消耗 1.25 R 点")
        compose.onNodeWithText("预计剩余 2.75 R 点").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("预计消耗 4 R 点").assertDoesNotExist()
    }

    @Test fun reviewBlocksCachedDismissalAndCanRecoverAnExistingTask() {
        val starts = AtomicInteger()
        val release = CountDownLatch(1)
        openChaoxingCourse(records = {
            if (starts.get() == 0) 200 to "[]" else {
                check(release.await(8, TimeUnit.SECONDS))
                200 to """[{"id":"real","course_ids":["81_104_207"],"status":"running","course_name":"同一课程"}]"""
            }
        }) { starts.incrementAndGet(); 503 to "{}" }
        compose.onNodeWithText("开始学习任务").performScrollTo().performClick()
        compose.onNodeWithText("查看任务记录").performScrollTo().performClick()
        try {
            compose.onNodeWithText("已核对，本次任务未创建，返回课程").assertDoesNotExist()
        } finally {
            release.countDown()
        }
        waitForAccountText("同一课程")
        compose.onNodeWithText("已核对，本次任务未创建，返回课程").assertDoesNotExist()
        compose.onNodeWithText("确认是本次任务，返回课程").performScrollTo().performClick()
        waitForAccountText("查看已创建的任务")
        assertEquals("real", (model.state.value as SessionState.SignedIn).confirmedTaskIds.values.single())
        compose.onNodeWithText("开始学习任务").performScrollTo().assertIsNotEnabled()
        main { model.startCourseTask(CourseTaskKey(LearningPage.CHAOXING_COURSES, "81_104_207"), CourseTaskOptions()) }
        compose.waitForIdle()
        assertEquals(1, starts.get())
    }

    private fun openFailure(reason: String, starts: AtomicInteger, extra: String = "") {
        val record = """{"id":"45","course_id":"81_104_207","course_name":"异常示例","status":"failed"}"""
        start { path ->
            when (path) {
                "/course/tasks" -> 200 to "[$record$extra]"
                "/course/status/45" -> 200 to """{"status":"failed","error_message":"$reason"}"""
                "/course/status/new" -> 200 to """{"status":"queued"}"""
                "/course/logs/new" -> 200 to """{"data":[]}"""
                "/course/logs/45" -> 200 to """{"data":[{"level":"info","message":"测试日志"}],"cursor":1}"""
                "/course/courses" -> 200 to """{"courses":[{"id":"81_104_207","name":"测试课程"}]}"""
                "/course/chapters/81_104_207" -> 200 to """{"chapters":[]}"""
                "/course/login" -> 200 to """{"logged_in":true}"""
                "/course/start" -> { starts.incrementAndGet(); 200 to """{"task_id":"new"}""" }
                "/chaoxing/task-list", "/course/zhihuishu/tasks", "/icve/tasks" -> 200 to "[]"
                else -> 404 to "{}"
            }
        }
        compose.setContent { ZhixueTheme { StudyApp(StudyAppearance.SYSTEM, {}, model) } }
        waitForAccountText("学习服务")
        compose.onNodeWithContentDescription("消息中心").performClick()
        waitForAccountText("异常示例")
        compose.onNodeWithText("任务").performClick()
        compose.onNodeWithText("异常示例").performClick()
    }

    @Test fun failureOpensCorrectAuthorizationAndNeverRestartsTheTask() {
        val starts = AtomicInteger()
        openFailure("学习通登录已过期", starts)
        waitForAccountText("重新授权")
        compose.onNodeWithText("重新授权").performScrollTo().performClick()
        waitForAccountText("学习通登录")
        main { model.signInPlatform(platform, "fixture", "fixture") }
        waitForAccountText("刷新任务状态")
        assertEquals(0, starts.get())
    }

    @Test fun networkFailureOpensLogsAndChecksRecordsBeforeManualRetry() {
        val starts = AtomicInteger()
        openFailure("请求超时", starts)
        waitForAccountText("网络连接异常")
        compose.onNodeWithText("查看日志").performScrollTo().performClick()
        compose.onNodeWithText("测试日志").assertIsDisplayed()
        compose.onNodeWithText("返回课程重试").performScrollTo().performClick()
        waitForAccountText("开始学习任务")
        assertEquals(0, starts.get())
        compose.onNodeWithText("开始学习任务").performScrollTo().performClick()
        waitForAccountText("任务编号 new")
        assertEquals(1, starts.get())
    }

    @Test fun retryCannotCreateAnotherTaskWhileSameCourseIsRunning() {
        val starts = AtomicInteger()
        openFailure("请求超时", starts, """,{"id":"46","course_id":"81_104_207","status":"running"}""")
        waitForAccountText("网络连接异常")
        compose.onNodeWithText("返回课程重试").performScrollTo().performClick()
        waitForAccountText("同一课程已有任务，请先核对任务记录。")
        compose.onNodeWithText("开始学习任务").assertDoesNotExist()
        assertEquals(0, starts.get())
    }

    @Test fun courseStartShowsTheShortfallAndRequiresReviewAfterALostReceipt() {
        val starts = AtomicInteger()
        openChaoxingCourse {
            if (starts.incrementAndGet() == 1) {
                402 to """{"detail":"r点余额不足（当前 1.60，至少需要 2）。"}"""
            } else 503 to "{}"
        }
        val startButton = compose.onNodeWithText("开始学习任务")
        startButton.performScrollTo().performClick()
        compose.onNodeWithText("还差 0.40 R 点", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("打开 R 点钱包").performScrollTo().performClick()
        compose.onNodeWithText("充值与兑换").assertIsDisplayed()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText("还差 0.40 R 点", substring = true).assertDoesNotExist()
        assertEquals(1, starts.get())

        startButton.performScrollTo().performClick()
        startButton.assertIsNotEnabled()
        main { model.startCourseTask(CourseTaskKey(LearningPage.CHAOXING_COURSES, "81_104_207"), CourseTaskOptions()) }
        compose.onNodeWithText("查看任务记录").performScrollTo().performClick()
        compose.onNodeWithText("暂无任务记录").assertIsDisplayed()
        compose.onNodeWithText("已核对，本次任务未创建，返回课程").performClick()
        startButton.performScrollTo().assertIsEnabled()
        assertEquals(2, starts.get())
    }

    @Test fun expiredCourseStartClearsTheCatalogAndReturnsAfterLoginWithoutResubmitting() {
        val starts = AtomicInteger()
        openChaoxingCourse {
            starts.incrementAndGet()
            401 to """{"detail":"请先登录学习通"}"""
        }
        compose.onNodeWithText("开始学习任务").performScrollTo().performClick()
        compose.onNodeWithText("学习通登录").assertIsDisplayed()
        compose.runOnIdle {
            assertNull(cache.cached)
            model.signInPlatform(platform, "fixture", "fixture")
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("开始学习任务").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("开始学习任务").performScrollTo().assertIsEnabled()
        compose.onNodeWithText(ApiProblem.PLATFORM_LOGIN_REQUIRED.message).assertDoesNotExist()
        assertEquals(1, starts.get())
    }

    @Test fun attendanceConfirmationSurvivesAnInFlightRefresh() = runBlocking {
        val refreshing = CountDownLatch(1)
        val releaseRefresh = CountDownLatch(1)
        val reads = AtomicInteger()
        val writes = AtomicInteger()
        val activity = """{"data":[{"courseId":"course-1","type":"normal","status":"active"}]}"""
        val refreshed = """{"data":[{"courseId":"course-1","type":"normal","status":"active"},""" +
            """{"courseId":"course-2","type":"normal","status":"active"}]}"""
        start { path ->
            when (path) {
                "/chaoxing/tasks" -> {
                    val read = reads.incrementAndGet()
                    if (read == 2) {
                        refreshing.countDown()
                        check(releaseRefresh.await(5, TimeUnit.SECONDS))
                    }
                    200 to if (read == 2) refreshed else activity
                }
                "/chaoxing/sign" -> {
                    writes.incrementAndGet()
                    200 to """{"success":true}"""
                }
                "/chaoxing/courses" -> 200 to """{"courses":[]}"""
                "/chaoxing/history" -> 200 to """{"data":[]}"""
                else -> error(path)
            }
        }
        try {
            main { model.loadChaoxingPendingAttendance() }
            val initial = awaitState { it.learning.chaoxingPendingAttendance is LoadState.Ready }
            val target = (initial.learning.chaoxingPendingAttendance as LoadState.Ready).value.single().target!!
            main { model.loadChaoxingPendingAttendance(force = true) }
            assertTrue(refreshing.await(5, TimeUnit.SECONDS))
            main { model.submitAttendance(LearningPage.CHAOXING_ATTENDANCE, null, target, "test", "fixture") }
            awaitState { it.learning.attendanceSubmission?.result is LoadState.Ready }
            assertEquals(1, writes.get())
        } finally {
            releaseRefresh.countDown()
        }
        // Release the overlapping read, wait until its newer list is applied, then check that it did
        // not erase the confirmed submission or allow a second write.
        awaitState { (it.learning.chaoxingPendingAttendance as? LoadState.Ready)?.value?.size == 2 }
        val settled = model.state.value as SessionState.SignedIn
        assertTrue(
            "A confirmed submission must survive an overlapping refresh",
            settled.learning.attendanceSubmission?.result is LoadState.Ready,
        )
        assertEquals(1, writes.get())
    }

    @Test fun startingACourseRetainsTheReceiptWhenAnotherCourseIsOpened() = runBlocking {
        val submitted = CountDownLatch(1)
        val releaseReceipt = CountDownLatch(1)
        val writes = AtomicInteger()
        val page = LearningPage.CHAOXING_COURSES
        val key = CourseTaskKey(page, "81_104_207")
        start { path ->
            when (path) {
                "/course/courses" -> 200 to """{"courses":[{"id":"81_104_207","name":"课程一"},{"id":"84_105_222","name":"课程二"}]}"""
                "/course/chapters/81_104_207", "/course/chapters/84_105_222" -> 200 to """{"chapters":[]}"""
                "/course/start" -> {
                    writes.incrementAndGet()
                    submitted.countDown()
                    check(releaseReceipt.await(5, TimeUnit.SECONDS))
                    200 to """{"task_id":"fixture-task"}"""
                }
                else -> error(path)
            }
        }
        try {
            main { model.loadCourses(platform) }
            awaitState { it.learning.catalog(platform) is LoadState.Ready }
            main { model.loadCourseDetail(page, key.courseKey) }
            awaitState { it.learning.detail?.content is LoadState.Ready }
            main { model.startCourseTask(key, CourseTaskOptions()) }
            assertTrue(submitted.await(5, TimeUnit.SECONDS))
            main {
                model.startCourseTask(key, CourseTaskOptions())
                model.loadCourseDetail(page, "84_105_222")
            }
            awaitState {
                val detail = it.learning.detail
                detail?.courseKey == "84_105_222" && detail.content is LoadState.Ready
            }
            releaseReceipt.countDown()
            awaitState { it.courseTaskReceipts[key] == LoadState.Ready("fixture-task") }
            assertEquals(1, writes.get())
        } finally {
            releaseReceipt.countDown()
        }
    }

    @Test fun finalLogRefreshWaitsForTheOutstandingPage() = runBlocking {
        val firstRead = CountDownLatch(1)
        val releaseRead = CountDownLatch(1)
        val reads = AtomicInteger()
        val source = DashboardTaskSource.CHAOXING
        start { path ->
            check(path == "/course/logs/task-1")
            if (reads.incrementAndGet() == 1) {
                firstRead.countDown()
                check(releaseRead.await(5, TimeUnit.SECONDS))
                200 to """{"data":["正在运行"],"cursor":1}"""
            } else 200 to """{"data":["执行结束"],"cursor":2}"""
        }
        try {
            main { model.loadTaskLogs(source, "task-1") }
            assertTrue(firstRead.await(5, TimeUnit.SECONDS))
            main { model.loadTaskLogs(source, "task-1", more = true, afterCurrent = true) }
            releaseRead.countDown()
            val state = awaitState { it.taskLogs?.cursor == 2L }
            assertEquals(listOf("正在运行", "执行结束"), state.taskLogs?.entries?.map { it.message })
            assertEquals(2, reads.get())
        } finally {
            releaseRead.countDown()
        }
    }

    @Test fun detailDenialInvalidatesTheOfflineCatalog() = runBlocking {
        start { path ->
            when (path) {
                "/course/courses" -> throw IOException("offline")
                "/course/chapters/81_104_207" -> 401 to """{"detail":"请先登录学习通"}"""
                else -> error(path)
            }
        }
        main { model.loadCourses(platform) }
        awaitState { it.learning.catalog(platform) is LoadState.Ready }
        main { model.loadCourseDetail(LearningPage.CHAOXING_COURSES, requireNotNull(course.detailKey)) }
        awaitState { (it.learning.catalog(platform) as? LoadState.Failed)?.problem == ApiProblem.PLATFORM_LOGIN_REQUIRED }
        main { model.loadCourses(platform, force = true) }
        val offline = awaitState { (it.learning.catalog(platform) as? LoadState.Failed)?.problem == ApiProblem.OFFLINE }
        assertFalse(platform in offline.learning.cachedCatalogs)
        assertNull(cache.cached)
    }

    @Test fun leavingAnAcceptedLoginCannotRestoreThePreviousPlatformCatalog() = runBlocking {
        val allowClear = CompletableDeferred<Unit>()
        cache.allowClear = allowClear
        start { path ->
            when (path) {
                "/course/courses" -> throw IOException("offline")
                "/course/login" -> 200 to """{"success":true,"logged_in":true}"""
                else -> error(path)
            }
        }
        main { model.loadCourses(platform) }
        awaitState { it.learning.catalog(platform) is LoadState.Ready }
        main { model.signInPlatform(platform, "fixture", "fixture") }
        withTimeout(5_000) { cache.clearStarted.await() }
        main { model.resetPlatformLogin() }
        val reset = awaitState { it.learning.login == null }
        assertEquals(LoadState.Idle, reset.learning.catalog(platform))
        allowClear.complete(Unit)
        main { model.loadCourses(platform) }
        awaitState { (it.learning.catalog(platform) as? LoadState.Failed)?.problem == ApiProblem.OFFLINE }
        assertNull(cache.cached)
    }

    @Test fun redemptionReconcilesLedgerWithoutRepeatingTheWriteOrReloadingOrders() = runBlocking {
        val writes = AtomicInteger()
        val orderReads = AtomicInteger()
        start { path ->
            when (path) {
                "/points/ledger" -> 200 to if (writes.get() == 0) """{"items":[]}""" else
                    """{"items":[{"kind":"recharge","amount":"45.5"}]}"""
                "/points/orders" -> {
                    orderReads.incrementAndGet()
                    200 to """{"items":[]}"""
                }
                "/points/redeem" -> {
                    writes.incrementAndGet()
                    503 to "{}"
                }
                else -> error(path)
            }
        }
        main { model.refreshWallet() }
        awaitState { it.wallet.ledger is LoadState.Ready && it.wallet.orders is LoadState.Ready }
        main { model.redeemPoints("fixture") }
        val reconciled = awaitState { (it.wallet.ledger as? LoadState.Ready)?.value?.isNotEmpty() == true }
        assertEquals(ApiProblem.REDEMPTION_UNCONFIRMED, (reconciled.recharge.redemption as LoadState.Failed).problem)
        assertEquals(1, writes.get())
        assertEquals(1, orderReads.get())
    }
}
