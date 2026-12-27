package asia.iceleo.study.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.CourseContent
import asia.iceleo.study.data.DashboardTaskSource
import asia.iceleo.study.data.LearningAccount
import asia.iceleo.study.data.deadlineLabel
import asia.iceleo.study.data.courseZone
import asia.iceleo.study.notify.DeadlineBook
import asia.iceleo.study.data.LearningPage
import asia.iceleo.study.data.LearningPlatform
import asia.iceleo.study.data.StudyNotification
import asia.iceleo.study.data.StudyPage
import asia.iceleo.study.data.readerKey
import asia.iceleo.study.data.weeklyReport
import asia.iceleo.study.notify.NotificationTarget
import asia.iceleo.study.ui.update.UpdateReminder
import asia.iceleo.study.R
import asia.iceleo.study.widget.TodayWidget
import asia.iceleo.study.widget.WidgetTarget
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val ANNOUNCEMENTS = "announcements"
private const val ANNOUNCEMENT_DETAIL = "announcements/article?title={title}&publishedAt={publishedAt}"
private const val DASHBOARD_TASK_DETAIL = "dashboard/task?source={source}&id={id}"
private const val COURSE_TASK_HISTORY = "courses/task-history/{source}"
private const val MESSAGES = "messages"
private const val FEEDBACK_REPLY = "messages/feedback/{id}"
private const val WALLET = "wallet"
private const val WEEKLY_REPORT = "weekly-report"
private const val RECHARGE = "recharge"
private const val PLATFORM_LOGIN_ROUTE = "platform-login/{platform}"
private const val PLATFORM_LOGIN_SHOWN = "platform-login-shown"
private const val ACCOUNT_LOGIN_TARGET = "account-login-target"
private const val TASK_REAUTHORIZED = "task-reauthorized"
private const val PREVIOUS_CHAOXING_LOGIN = "chaoxing-login"
private const val STUDY_PAGE_ROUTE = "study-page/{page}"
private const val COURSE_DETAIL_ROUTE = "study-page/{page}/course/{course}"

private enum class MainTab(val route: String, val label: String, val icon: ImageVector) {
    DASHBOARD("dashboard", "工作台", Icons.Filled.Home),
    SERVICES("services", "学习服务", Icons.AutoMirrored.Filled.List),
    ACCOUNT("account", "我的", Icons.Filled.Person),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StudyApp(
    appearance: StudyAppearance,
    changeAppearance: (StudyAppearance) -> Unit,
    model: StudyViewModel = viewModel(),
    checkForUpdate: (() -> Unit)? = null,
    onSignedIn: (String) -> Unit = {},
    dashboardOverlay: @Composable () -> Unit = {},
    notificationTarget: NotificationTarget? = null,
    onNotificationHandled: () -> Unit = {},
    updateReminder: UpdateReminder? = null,
    deadlineOwner: String? = null,
    widgetTarget: WidgetTarget? = null,
    onWidgetHandled: () -> Unit = {},
) {
    val state by model.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }

    when (val current = state) {
        SessionState.Preparing -> Scaffold { padding ->
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }
        is SessionState.SignedOut -> {
            var publicPage by rememberSaveable { mutableStateOf<StudyPage?>(null) }
            LaunchedEffect(widgetTarget) {
                if (widgetTarget != null) {
                    publicPage = null
                    onWidgetHandled()
                }
            }
            val page = publicPage
            if (page == null) {
                Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
                    SignInScreen(
                        state = current,
                        signIn = model::signIn,
                        openPage = { publicPage = it },
                        modifier = Modifier.padding(padding),
                    )
                }
            } else {
                BackHandler { publicPage = null }
                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = { Text(page.title) },
                            navigationIcon = {
                                IconButton(onClick = { publicPage = null }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                                }
                            },
                        )
                    },
                ) { padding ->
                    Box(Modifier.padding(padding).fillMaxSize()) {
                        if (page == StudyPage.PRIVACY) {
                            PrivacyScreen()
                        } else {
                            AccountAccessScreen(
                                page = page,
                                api = model.api,
                                onRegistered = model::completeRegistration,
                                onPasswordReset = { email ->
                                    model.prepareSignIn(email)
                                    publicPage = null
                                },
                            )
                        }
                    }
                }
            }
        }
        is SessionState.SignedIn -> {
            LaunchedEffect(current.session.localId) { onSignedIn(current.session.localId) }
            LaunchedEffect(current.session, current.sessionSaved) {
                if (!current.sessionSaved) {
                    val result = snackbar.showSnackbar(
                        message = "无法保存登录，下次打开 App 需要重新登录。",
                        actionLabel = "重试",
                        withDismissAction = true,
                        duration = SnackbarDuration.Long,
                    )
                    if (result == SnackbarResult.ActionPerformed) model.retrySessionSave()
                }
            }
            LaunchedEffect(current.session, current.receiptsError) {
                val error = current.receiptsError ?: return@LaunchedEffect
                val result = snackbar.showSnackbar(
                    message = error,
                    actionLabel = "重试",
                    withDismissAction = true,
                    duration = SnackbarDuration.Long,
                )
                if (result == SnackbarResult.ActionPerformed) model.retryCourseTaskReceipts()
            }
            SignedInApp(
                current, model, snackbar, appearance, changeAppearance, checkForUpdate, dashboardOverlay,
                notificationTarget, onNotificationHandled, updateReminder, deadlineOwner, widgetTarget, onWidgetHandled,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SignedInApp(
    state: SessionState.SignedIn,
    model: StudyViewModel,
    snackbar: SnackbarHostState,
    appearance: StudyAppearance,
    changeAppearance: (StudyAppearance) -> Unit,
    checkForUpdate: (() -> Unit)? = null,
    dashboardOverlay: @Composable () -> Unit = {},
    notificationTarget: NotificationTarget? = null,
    onNotificationHandled: () -> Unit = {},
    updateReminder: UpdateReminder? = null,
    deadlineOwner: String? = null,
    widgetTarget: WidgetTarget? = null,
    onWidgetHandled: () -> Unit = {},
) {
    val nav = rememberNavController()
    var requestedMetric by rememberSaveable(state.session.localId) { mutableStateOf<TodayMetric?>(null) }
    val entry by nav.currentBackStackEntryAsState()
    LaunchedEffect(widgetTarget, state.session, entry != null) {
        val target = widgetTarget ?: return@LaunchedEffect
        if (entry == null) return@LaunchedEffect
        // Recreate the dashboard at the top even when the previous list was scrolled far down.
        nav.navigate(MainTab.DASHBOARD.route) {
            popUpTo(nav.graph.findStartDestination().id) { inclusive = true }
        }
        requestedMetric = target.metric
        onWidgetHandled()
    }
    val ordersTab = rememberSaveable(state.session.localId) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val notifications by model.notifications.collectAsStateWithLifecycle()
    val book by model.deadlineBook.collectAsStateWithLifecycle()
    val deadlines = book.takeIf { it.owner == state.session.localId } ?: DeadlineBook()
    val reads = remember(state.session.localId) {
        InboxReadState(context.getSharedPreferences("inbox_reads", Context.MODE_PRIVATE), state.session.localId)
    }
    val messages by rememberUpdatedState(
        remember(state.dashboardTasks, state.learning, state.balance, state.courseTaskReceipts,
            notifications.replies, notifications.items, updateReminder, deadlines) {
            deadlines.messages() + state.inboxMessages(updateReminder, notifications.replies, notifications.items)
        },
    )
    LaunchedEffect(reads, state.learning, state.balance, state.courseTaskReceipts) { reads.clearResolved(state) }
    val unreadCount = messages.count(reads::unread)
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, state.session) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            model.setNotificationsVisible(true)
            try {
                while (true) {
                    delay(60_000L)
                    model.refreshNotifications()
                }
            } finally {
                model.setNotificationsVisible(false)
            }
        }
    }
    val latestState by rememberUpdatedState(state)
    val latestAppearance by rememberUpdatedState(appearance)
    val latestAppearanceChange by rememberUpdatedState(changeAppearance)
    val activeEntry = entry
    val current = activeEntry?.destination?.route ?: MainTab.DASHBOARD.route
    LaunchedEffect(deadlineOwner, state.session) {
        if (deadlineOwner == null) return@LaunchedEffect
        if (deadlineOwner == state.session.localId) nav.navigate(MESSAGES) { launchSingleTop = true }
        onNotificationHandled()
    }
    LaunchedEffect(lifecycleOwner, deadlines.reminders, deadlines.unavailable, state.session) {
        val center = model.deadlines ?: return@LaunchedEffect
        if (deadlines.reminders.isEmpty()) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val fresh = center.deliver(state.session.localId, background = false) {
                lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            }
            if (fresh.isNotEmpty() && nav.currentDestination?.route != MESSAGES) {
                val text = if (fresh.size == 1) {
                    val row = fresh.first()
                    "《${row.course.title}》还有 ${row.days} 天截止"
                } else "${fresh.size} 门课程即将截止"
                if (snackbar.showSnackbar(text, actionLabel = "查看", duration = SnackbarDuration.Long) ==
                    SnackbarResult.ActionPerformed
                ) nav.navigate(MESSAGES) { launchSingleTop = true }
            }
        }
    }
    val currentPageName = activeEntry?.arguments?.getString("page")
    val currentStudyPage = StudyPage.entries.firstOrNull { it.name == currentPageName }
    val currentLearningPage = LearningPage.forName(currentPageName)
    val loginPlatformName = activeEntry?.arguments?.getString("platform")
    val loginPlatform = LearningPlatform.entries.firstOrNull { it.name == loginPlatformName }
    val detailTitle = when (current) {
        ANNOUNCEMENTS -> "网站公告"
        ANNOUNCEMENT_DETAIL -> "公告原文"
        DASHBOARD_TASK_DETAIL -> "任务详情"
        COURSE_TASK_HISTORY -> "任务记录"
        MESSAGES -> "消息中心"
        FEEDBACK_REPLY -> "反馈回复"
        WALLET -> "R 点钱包"
        WEEKLY_REPORT -> "学习周报"
        RECHARGE -> "充值与兑换"
        PLATFORM_LOGIN_ROUTE -> loginPlatform?.let { "${it.label}登录" } ?: "平台登录"
        PREVIOUS_CHAOXING_LOGIN -> "学习通登录"
        STUDY_PAGE_ROUTE -> currentStudyPage?.title
        COURSE_DETAIL_ROUTE -> if (currentLearningPage?.attendance == true) "课程签到记录" else "课程详情"
        else -> null
    }
    val openStudyPage: (StudyPage) -> Unit = remember(nav, model) {
        { page ->
            if (page == StudyPage.ACCOUNT_STATUS) model.checkAllLearningAccounts()
            LearningPage.forName(page.name)?.let { model.loadLearningPage(it, force = true) }
            nav.navigate("study-page/${page.name}") { launchSingleTop = true }
        }
    }
    val openTask: (DashboardTaskSource, String) -> Unit = { source, taskId ->
        nav.navigate("dashboard/task?source=${source.name}&id=${Uri.encode(taskId)}") { launchSingleTop = true }
    }
    val openTaskHistory: (DashboardTaskSource) -> Unit = { source ->
        nav.navigate("courses/task-history/${source.name}") { launchSingleTop = true }
    }
    val openNotificationSettings: () -> Unit = {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            scope.launch { snackbar.showSnackbar("此设备没有可用的通知设置页。") }
        }
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        model.refreshNotifications()
        if (!granted) {
            scope.launch {
                val result = snackbar.showSnackbar(
                    message = "未开启系统通知，应用内消息中心仍然可以查看通知。",
                    actionLabel = "设置",
                    withDismissAction = true,
                )
                if (result == SnackbarResult.ActionPerformed) openNotificationSettings()
            }
        }
    }
    val requestNotificationPermission: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && notifications.needsPermission) {
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            openNotificationSettings()
        }
    }
    val openNotification: (StudyNotification) -> Unit = { notification ->
        val source = notification.source
        if (source != null) {
            model.markNotificationRead(notification.id)
            openTask(source, notification.taskId)
        }
    }
    LaunchedEffect(notificationTarget, state.session) {
        val target = notificationTarget ?: return@LaunchedEffect
        if (target.sessionId == state.session.localId) {
            model.markNotificationRead(target.id)
            openTask(target.source, target.taskId)
        }
        onNotificationHandled()
    }
    val openPage: (StudyPage) -> Unit = remember(nav, openStudyPage, ordersTab) {
        { page ->
            when (page) {
                StudyPage.WALLET -> {
                    ordersTab.value = false
                    nav.navigate(WALLET) { launchSingleTop = true }
                }
                StudyPage.ANNOUNCEMENTS -> nav.navigate(ANNOUNCEMENTS) { launchSingleTop = true }
                StudyPage.DASHBOARD -> nav.navigate(MainTab.DASHBOARD.route) {
                    popUpTo(nav.graph.findStartDestination().id)
                    launchSingleTop = true
                }
                else -> openStudyPage(page)
            }
        }
    }
    val closePlatformLogin: () -> Unit = {
        model.resetPlatformLogin()
        nav.popBackStack()
    }
    val openPlatformLogin: (LearningPlatform) -> Unit = remember(nav, model) {
        { platform ->
            val source = nav.currentBackStackEntry
            if (source != null && source.destination.route in setOf(
                    STUDY_PAGE_ROUTE, COURSE_DETAIL_ROUTE, DASHBOARD_TASK_DETAIL, COURSE_TASK_HISTORY,
                )
            ) {
                source.savedStateHandle[PLATFORM_LOGIN_SHOWN] = true
                model.resetPlatformLogin()
                nav.navigate("platform-login/${platform.name}") { launchSingleTop = true }
            }
        }
    }
    val authorizeTask: (DashboardTaskSource) -> Unit = { taskSource ->
        val account = when (taskSource) {
            DashboardTaskSource.CHAOXING -> LearningAccount.CHAOXING_COURSES
            DashboardTaskSource.CHAOXING_ATTENDANCE -> LearningAccount.CHAOXING_ATTENDANCE
            DashboardTaskSource.ZHIHUISHU -> LearningAccount.ZHIHUISHU
            DashboardTaskSource.ICVE -> LearningAccount.ICVE
        }
        nav.currentBackStackEntry?.savedStateHandle?.set(ACCOUNT_LOGIN_TARGET, account.name)
        openPlatformLogin(account.platform)
    }
    val learningResult = currentLearningPage?.let { page ->
        val learning = state.learning
        if (current == COURSE_DETAIL_ROUTE) {
            val key = activeEntry?.arguments?.getString("course")
            learning.detail?.takeIf { it.page == page && it.courseKey == key }?.content
                ?: learning.catalog(page.platform)
        } else {
            learning.service(page)
        }
    }
    val requiresLogin = (learningResult as? LoadState.Failed)?.problem == ApiProblem.PLATFORM_LOGIN_REQUIRED
    LaunchedEffect(activeEntry, requiresLogin) {
        if (requiresLogin && activeEntry != null && nav.currentBackStackEntry == activeEntry &&
            activeEntry.savedStateHandle.get<Boolean>(PLATFORM_LOGIN_SHOWN) != true
        ) {
            currentLearningPage?.platform?.let(openPlatformLogin)
        }
    }

    val tabRoutes = remember { MainTab.entries.map { it.route }.toSet() }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(detailTitle ?: "知学") },
                navigationIcon = {
                    if (detailTitle != null) {
                        IconButton(onClick = {
                            if (current == PLATFORM_LOGIN_ROUTE) closePlatformLogin() else nav.popBackStack()
                        }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                        }
                    }
                },
                actions = {
                    if (current != MESSAGES) {
                        IconButton(onClick = { nav.navigate(MESSAGES) { launchSingleTop = true } }) {
                            BadgedBox(
                                badge = {
                                    if (unreadCount > 0) {
                                        Badge {
                                            Text(
                                                if (unreadCount > 99) "99+" else "$unreadCount",
                                            )
                                        }
                                    }
                                },
                            ) {
                                Icon(Icons.Outlined.Notifications, contentDescription = "消息中心")
                            }
                        }
                    }
                    if (currentLearningPage != null) {
                        val platform = currentLearningPage.platform
                        TextButton(onClick = { openPlatformLogin(platform) }) { Text("登录${platform.label}") }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
        bottomBar = {
            if (detailTitle == null) {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                    MainTab.entries.forEach { tab ->
                        NavigationBarItem(
                            selected = current == tab.route,
                            onClick = {
                                nav.navigate(tab.route) {
                                    popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Icon(tab.icon, contentDescription = null) },
                            label = { Text(tab.label) },
                        )
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.fillMaxSize()) {
        NavHost(
            navController = nav,
            startDestination = MainTab.DASHBOARD.route,
            modifier = Modifier.padding(padding),
            enterTransition = {
                if (targetState.destination.route in tabRoutes) {
                    fadeIn(tween(240))
                } else {
                    fadeIn(tween(240)) + slideInHorizontally(tween(280)) { it / 8 }
                }
            },
            exitTransition = {
                if (targetState.destination.route in tabRoutes) {
                    fadeOut(tween(160))
                } else {
                    fadeOut(tween(180)) + slideOutHorizontally(tween(280)) { -it / 16 }
                }
            },
            popEnterTransition = {
                fadeIn(tween(220)) + slideInHorizontally(tween(280)) { -it / 10 }
            },
            popExitTransition = {
                fadeOut(tween(180)) + slideOutHorizontally(tween(260)) { it / 8 }
            },
        ) {
            composable(MainTab.DASHBOARD.route) { destination ->
                LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { model.refreshToday() }
                val learning = latestState.learning
                DashboardScreen(
                    balance = latestState.balance,
                    taskStates = latestState.dashboardTasks,
                    attendance = TodayAttendance(
                        learning.chaoxingPendingAttendance,
                        learning.chaoxingChatAttendance,
                        learning.icveAttendance,
                    ),
                    syncIcve = model::syncIcveAttendance,
                    refreshing = latestState.dashboardRefreshing,
                    requestedMetric = requestedMetric.takeIf { nav.currentBackStackEntry == destination },
                    metricHandled = { requestedMetric = null },
                    refresh = { model.refreshBalance() },
                    refreshTasks = { model.refreshToday(force = true) },
                    openAnnouncements = { nav.navigate(ANNOUNCEMENTS) { launchSingleTop = true } },
                    openWeeklyReport = { nav.navigate(WEEKLY_REPORT) { launchSingleTop = true } },
                    openPage = openPage,
                    openTask = { task ->
                        task.id?.let { openTask(task.source, it) }
                    },
                )
                if (activeEntry?.destination?.route == MainTab.DASHBOARD.route) dashboardOverlay()
            }
            composable(COURSE_TASK_HISTORY) { destination ->
                val source = DashboardTaskSource.entries.firstOrNull {
                    it.name == destination.arguments?.getString("source") && it.statusPath != null
                } ?: return@composable
                val courseKey = remember(destination) {
                    val previous = nav.previousBackStackEntry
                    val page = LearningPage.forName(source.page.name)
                    val course = previous?.arguments?.getString("course")
                    if (page != null && course != null) CourseTaskKey(page, course) else null
                }
                val receipt = latestState.courseTaskReceipts[courseKey] as? LoadState.Failed
                val pending = courseKey?.takeIf { receipt?.problem == ApiProblem.COURSE_TASK_UNCONFIRMED }
                val review = latestState.taskReview?.takeIf { it.key == pending }
                val refresh = {
                    if (pending != null) model.reviewCourseTasks(pending) else model.loadDashboardTasks()
                }
                LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh() }
                LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { pending?.let(model::closeTaskReview) }
                val records = if (pending != null) review?.records ?: LoadState.Loading
                    else latestState.dashboardTasks[source] ?: LoadState.Idle
                fun finishReview(id: String?) {
                    if (pending == null) return
                    model.dismissCourseTaskFailure(pending, ApiProblem.COURSE_TASK_UNCONFIRMED, id) {
                        if (nav.currentBackStackEntry == destination) nav.popBackStack()
                    }
                }
                CourseTaskHistoryScreen(
                    title = "${source.title}任务",
                    tasks = records,
                    refresh = refresh,
                    open = { openTask(source, it) },
                    confirmMissing = if (review?.canDismiss == true) ({ finishReview(null) }) else null,
                    candidates = review?.candidates.orEmpty(),
                    confirmExisting = if (pending != null) ({ finishReview(it) }) else null,
                    authorize = if ((records as? LoadState.Failed)?.problem == ApiProblem.PLATFORM_LOGIN_REQUIRED)
                        ({ authorizeTask(source) }) else null,
                )
            }
            composable(DASHBOARD_TASK_DETAIL) { destination ->
                val source = DashboardTaskSource.entries.firstOrNull {
                    it.name == destination.arguments?.getString("source")
                } ?: return@composable
                val taskId = destination.arguments?.getString("id") ?: return@composable
                val authorized by destination.savedStateHandle.getStateFlow(TASK_REAUTHORIZED, false)
                    .collectAsStateWithLifecycle()
                DashboardTaskDetailRoute(
                    source = source,
                    taskId = taskId,
                    session = latestState.session,
                    api = model.api,
                    listedTasks = latestState.dashboardTasks[source],
                    logs = latestState.taskLogs,
                    stop = latestState.courseTaskStop,
                    refreshTasks = model::loadDashboardTasks,
                    loadLogs = { logSource, logTaskId, more, afterCurrent ->
                        model.loadTaskLogs(logSource, logTaskId, more = more, afterCurrent = afterCurrent)
                    },
                    stopTask = model::stopChaoxingTask,
                    onSessionExpired = model::expireSession,
                    authorize = { authorizeTask(source) },
                    reauthorized = authorized,
                    openWallet = { openPage(StudyPage.WALLET) },
                    openHistory = { openTaskHistory(source) },
                    openCourse = { id ->
                        val page = LearningPage.forName(source.page.name)
                        if (page != null && !page.attendance && nav.currentBackStackEntry == destination) {
                            val key = if (page.platform == LearningPlatform.ICVE) {
                                (latestState.learning.catalog(page.platform) as? LoadState.Ready)?.value
                                    ?.singleOrNull { it.icveCourse?.courseId == id }?.detailKey
                            } else id
                            if (key == null) openStudyPage(page.page) else {
                                model.loadCourses(page.platform, force = true)
                                nav.navigate("study-page/${page.page.name}/course/${Uri.encode(key)}") {
                                    launchSingleTop = true
                                }
                            }
                        }
                    },
                )
            }
            composable(MESSAGES) {
                LaunchedEffect(Unit) { model.refreshInbox() }
                LaunchedEffect(notifications.banner) {
                    if (notifications.banner != null) model.dismissNotificationBanner()
                }
                MessageCenterScreen(
                    state = notifications,
                    schedules = deadlines.messages(upcomingOnly = true),
                    deadlineWarning = deadlines.unavailable.takeIf { it.isNotEmpty() }?.let { platforms ->
                        platforms.joinToString("、") { it.label } + "的课程未能同步，请检查网络或平台授权。"
                    },
                    messages = messages,
                    reads = reads,
                    onMessage = { message ->
                        if (message.target !is InboxTarget.Completed) reads.markRead(listOf(message))
                        when (val target = message.target) {
                            is InboxTarget.Completed -> openNotification(target.item)
                            InboxTarget.Update -> checkForUpdate?.invoke()
                            InboxTarget.Wallet -> openPage(StudyPage.WALLET)
                            is InboxTarget.Deadline -> {
                                val page = LearningPage.entries.first { it.platform == target.platform && !it.attendance }
                                model.loadCourses(page.platform, force = true)
                                nav.navigate("study-page/${page.page.name}/course/${Uri.encode(target.detail)}") {
                                    launchSingleTop = true
                                }
                            }
                            is InboxTarget.Task -> openTask(target.source, target.id)
                            is InboxTarget.Login -> openPage(target.page)
                            is InboxTarget.Feedback -> nav.navigate("messages/feedback/${Uri.encode(target.id)}") {
                                launchSingleTop = true
                            }
                        }
                    },
                    checkForUpdate = checkForUpdate,
                    onMarkAllRead = {
                        reads.markRead(messages)
                        if (notifications.unreadCount > 0) model.markAllNotificationsRead()
                    },
                    onRefresh = { model.refreshInbox(force = true) },
                    onRequestPermission = requestNotificationPermission,
                )
            }
            composable(FEEDBACK_REPLY) { destination ->
                val session = latestState.session
                FeedbackReplyScreen(
                    api = model.api,
                    session = session,
                    id = destination.arguments?.getString("id") ?: return@composable,
                    onSessionExpired = { model.expireSession(session) },
                )
            }
            composable(MainTab.SERVICES.route) { ServicesScreen(openPage) }
            composable(MainTab.ACCOUNT.route) {
                AccountScreen(
                    email = latestState.email,
                    openPage = openPage,
                    signOut = { model.signOut() },
                    appearance = latestAppearance,
                    changeAppearance = { latestAppearanceChange(it) },
                    checkForUpdate = checkForUpdate,
                    addWidget = {
                        // Some launchers accept the request but silently discard it under OEM policy.
                        val requested = TodayWidget.pin(context)
                        scope.launch {
                            snackbar.currentSnackbarData?.dismiss()
                            snackbar.showSnackbar(
                                context.getString(if (requested) R.string.widget_pin_help else R.string.widget_add_help),
                                withDismissAction = true,
                                duration = SnackbarDuration.Long,
                            )
                        }
                    },
                )
            }
            composable(ANNOUNCEMENTS) {
                LaunchedEffect(Unit) { model.loadAnnouncements() }
                AnnouncementsScreen(
                    state = latestState.announcements,
                    retry = { model.loadAnnouncements(force = true) },
                    openOriginal = { announcement ->
                        val title = announcement.readerKey
                        val date = Uri.encode(announcement.publishedAt)
                        nav.navigate("announcements/article?title=$title&publishedAt=$date") { launchSingleTop = true }
                    },
                )
            }
            composable(ANNOUNCEMENT_DETAIL) { destination ->
                LaunchedEffect(Unit) { model.loadAnnouncements() }
                val title = destination.arguments?.getString("title")
                val date = destination.arguments?.getString("publishedAt").orEmpty()
                AnnouncementReader(latestState.announcements, title, date) { model.loadAnnouncements(force = true) }
            }
            composable(WEEKLY_REPORT) {
                val session = latestState.session
                WeeklyReportScreen(
                    sessionKey = session.localId,
                    load = { start -> model.api.weeklyReport(session.accessToken, start) },
                    onExpired = { model.expireSession(session) },
                    openWallet = { openPage(StudyPage.WALLET) },
                )
            }
            composable(WALLET) {
                val session = latestState.session
                val refresh = {
                    model.refreshBalance(force = true)
                    model.refreshWallet()
                }
                LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh() }
                WalletScreen(
                    ordersTab = ordersTab,
                    balance = latestState.balance,
                    history = latestState.wallet,
                    refresh = refresh,
                    openRecharge = {
                        model.clearRedemptionResult()
                        nav.navigate(RECHARGE) { launchSingleTop = true }
                    },
                    lookupOrder = { number -> model.lookupOrder(number) },
                    retryLedger = { model.refreshWalletLedger() },
                    retryOrders = { model.refreshWalletOrders() },
                    onSessionExpired = { model.expireSession(session) },
                )
            }
            composable(RECHARGE) {
                val session = latestState.session
                val refresh = {
                    model.refreshBalance(force = true)
                    model.refreshWallet()
                }
                LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
                    model.loadRechargeTiers()
                    model.refreshBalance(force = true)
                }
                RechargeScreen(
                    state = latestState.recharge,
                    balance = latestState.balance,
                    refreshTiers = model::loadRechargeTiers,
                    clearRedemption = model::clearRedemptionResult,
                    redeem = model::redeemPoints,
                    refreshBalance = { model.refreshBalance(force = true) },
                    openOrders = {
                        ordersTab.value = true
                        if (nav.previousBackStackEntry?.destination?.route == WALLET) nav.popBackStack()
                        else nav.navigate(WALLET) { popUpTo(RECHARGE) { inclusive = true } }
                    },
                    startRecharge = model::startRecharge,
                    closeCheckout = model::closeCheckout,
                    lookupOrder = model::lookupOrder,
                    onPaid = refresh,
                    onSessionExpired = { model.expireSession(session) },
                    openCheckout = { url -> context.openPaymentPage(url) },
                )
            }
            composable(PREVIOUS_CHAOXING_LOGIN) {
                LaunchedEffect(Unit) {
                    nav.navigate("platform-login/${LearningPlatform.CHAOXING.name}") {
                        popUpTo(PREVIOUS_CHAOXING_LOGIN) { inclusive = true }
                    }
                }
            }
            composable(PLATFORM_LOGIN_ROUTE) { destination ->
                val name = destination.arguments?.getString("platform")
                val platform = LearningPlatform.entries.firstOrNull { it.name == name }
                    ?: return@composable
                val source = remember(destination) { nav.previousBackStackEntry }
                val account = remember(destination) {
                    val target = source?.savedStateHandle?.get<String>(ACCOUNT_LOGIN_TARGET)
                    LearningAccount.entries.firstOrNull { it.name == target && it.platform == platform }
                }
                val attendance = remember(destination) {
                    account?.attendance ?: (LearningPage.forName(source?.arguments?.getString("page"))?.attendance == true)
                }
                val session = latestState.session
                val login = latestState.learning.loginFor(platform)
                BackHandler(onBack = closePlatformLogin)
                DisposableEffect(destination) {
                    onDispose {
                        if (nav.currentBackStackEntry?.destination?.route != PLATFORM_LOGIN_ROUTE) {
                            model.resetPlatformLogin()
                        }
                    }
                }
                LaunchedEffect(login) {
                    if ((login as? LoadState.Ready)?.value == PlatformLoginResult.Authorized &&
                        nav.currentBackStackEntry == destination
                    ) {
                        account?.let(model::checkLearningAccount)
                        if (source?.destination?.route == DASHBOARD_TASK_DETAIL) {
                            source.savedStateHandle[TASK_REAUTHORIZED] = true
                        }
                        closePlatformLogin()
                        scope.launch { snackbar.showSnackbar("${platform.label}登录成功") }
                    }
                }
                PlatformLoginScreen(
                    platform = platform,
                    state = login,
                    signIn = { username, password -> model.signInPlatform(platform, username, password, attendance) },
                    startQrLogin = { model.startQrLogin(platform, attendance) },
                    resetLogin = model::resetPlatformLogin,
                    loadVault = { model.vaultItems(session) },
                    onSessionExpired = { model.expireSession(session) },
                )
            }
            composable(COURSE_DETAIL_ROUTE) { destination ->
                val page = LearningPage.forName(destination.arguments?.getString("page"))
                    ?: return@composable
                val key = destination.arguments?.getString("course") ?: return@composable
                val learning = latestState.learning
                val course = learning.course(page.platform, key)
                if (course == null) {
                    LaunchedEffect(page) { model.loadCourses(page.platform) }
                    CourseLookupScreen(learning.catalog(page.platform)) {
                        model.loadCourses(page.platform, force = true)
                    }
                } else {
                    val refresh = {
                        model.loadCourseDetail(page, key)
                        if (!page.attendance) model.refreshCourseEstimate(page.platform)
                    }
                    LaunchedEffect(page, key) { refresh() }
                    val content = learning.detail
                        ?.takeIf { it.page == page && it.courseKey == key }?.content ?: LoadState.Idle
                    val source = page.courseTaskSource()
                    val taskControls: (@Composable () -> Unit)? = if (source != null) {
                        {
                            val courseId = if (page.platform == LearningPlatform.ICVE) course.icveCourse?.courseId else key
                            val taskKey = CourseTaskKey(page, key)
                            deadlines.courses[page.platform]?.get(key)?.let { row ->
                                CourseDeadlineEditor(row) { date, marked ->
                                    model.deadlines?.edit(state.session.localId, page.platform, key, date, marked)
                                }
                            }
                            CourseTaskControls(
                                platform = page.platform,
                                courseId = key,
                                lessons = (content as? LoadState.Ready)?.value as? CourseContent.Lessons,
                                balance = latestState.balance,
                                pricing = latestState.coursePricing,
                                icveType = course.icveCourse?.type,
                                refreshEstimate = { model.refreshCourseEstimate(page.platform) },
                                enabled = !courseId.isNullOrBlank() && content is LoadState.Ready &&
                                    learning.cachedCatalogs[page.platform] == null,
                                receipt = latestState.courseTaskReceipts[taskKey] ?: LoadState.Idle,
                                confirmedTaskId = latestState.confirmedTaskIds[taskKey],
                                active = latestState.hasActiveCourseTask(taskKey),
                                start = { model.startCourseTask(taskKey, it) },
                                openTask = { openTask(source, it) },
                                openTasks = { openTaskHistory(source) },
                                openWallet = {
                                    model.dismissCourseTaskFailure(taskKey, ApiProblem.INSUFFICIENT_POINTS)
                                    openPage(StudyPage.WALLET)
                                },
                            )
                        }
                    } else null
                    if (page == LearningPage.ICVE_ATTENDANCE) {
                        val submission = learning.attendanceSubmission?.takeIf { it.page == page && it.courseKey == key }
                        AttendancePrompt(submit = { target, username, password, proof ->
                            model.submitAttendance(page, key, target, username, password, proof)
                        }) { openAttendance ->
                            CourseDetailScreen(
                                course, content, attendance = true, refresh = refresh,
                                attendanceSubmission = submission, openAttendance = openAttendance,
                                blocked = model::blocksAttendance,
                                reconcile = { model.dismissAttendanceSubmission(it) },
                                pendingTargets = learning.unresolvedAttendanceTargets,
                            )
                        }
                    } else {
                        CourseDetailScreen(course, content, page.attendance, refresh, taskControls)
                    }
                }
            }
            composable(STUDY_PAGE_ROUTE) { destination ->
                val pageName = destination.arguments?.getString("page")
                val signShareOnly = pageName == StudyPage.CHAOXING_SIGN_SHARE.name
                val learning = if (signShareOnly) LearningPage.CHAOXING_ATTENDANCE else LearningPage.forName(pageName)
                if (learning != null) {
                    LearningDestination(
                        learning, latestState.learning, model, snackbar,
                        openCourse = { key ->
                            nav.navigate("study-page/${learning.page.name}/course/${Uri.encode(key)}") {
                                launchSingleTop = true
                            }
                        },
                        openTasks = learning.courseTaskSource()?.let { source -> { openTaskHistory(source) } },
                        openAccount = { openPlatformLogin(learning.platform) },
                        signShareOnly = signShareOnly,
                    )
                    return@composable
                }
                val page = StudyPage.entries.firstOrNull { it.name == pageName }
                    ?: return@composable
                val signedIn = latestState
                val sessionExpired = { model.expireSession(signedIn.session) }
                when (page) {
                    StudyPage.ACCOUNT_STATUS -> {
                        val checks = signedIn.learning.accountChecks
                        // A restored navigation stack has no in-memory results after process death.
                        LaunchedEffect(destination) {
                            if (checks.isEmpty()) model.checkAllLearningAccounts()
                        }
                        AccountStatusScreen(
                            checks = checks,
                            refreshAll = model::checkAllLearningAccounts,
                            refresh = model::checkLearningAccount,
                            login = { target ->
                                destination.savedStateHandle[ACCOUNT_LOGIN_TARGET] = target.name
                                openPlatformLogin(target.platform)
                            },
                        )
                    }
                    StudyPage.ACCOUNT, StudyPage.VAULT -> AccountSettingsScreen(
                        page = page,
                        api = model.api,
                        session = signedIn.session,
                        email = signedIn.email,
                        onSessionExpired = sessionExpired,
                        onSignOut = { model.signOut() },
                        changeEmail = { email -> model.changeAccountEmail(signedIn.session, email) },
                    )
                    StudyPage.SHOP, StudyPage.SHOP_ORDERS, StudyPage.INVITE, StudyPage.FEEDBACK -> AccountServicesScreen(
                        page = page,
                        api = model.api,
                        session = signedIn.session,
                        onSessionExpired = sessionExpired,
                        openWallet = { openPage(StudyPage.WALLET) },
                    )
                    StudyPage.TUTORIAL -> TutorialScreen(openPage)
                    StudyPage.PRIVACY -> PrivacyScreen()
                    StudyPage.WALLET, StudyPage.DASHBOARD, StudyPage.ANNOUNCEMENTS -> {
                        LaunchedEffect(page) {
                            nav.popBackStack()
                            if (page == StudyPage.WALLET) nav.navigate(RECHARGE) { launchSingleTop = true }
                            else openPage(page)
                        }
                    }
                    else -> Text("请从对应的服务入口打开此页面。", Modifier.padding(20.dp))
                }
            }
        }
            if (current != MESSAGES) notifications.banner?.let { banner ->
                NotificationBanner(
                    notification = banner,
                    onOpen = {
                        model.dismissNotificationBanner()
                        openNotification(banner)
                    },
                    onDismiss = model::dismissNotificationBanner,
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = padding.calculateTopPadding()),
                )
            }
        }
    }
}

/** Ask a supporting browser for a Custom Tab. Only the signed cashier URL leaves the app. */
private fun Context.openPaymentPage(url: String): Boolean = try {
    val intent = Intent(Intent.ACTION_VIEW, url.toUri())
        .addCategory(Intent.CATEGORY_BROWSABLE)
        .putExtras(Bundle().apply { putBinder("android.support.customtabs.extra.SESSION", null) })
    startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}

private fun LearningPage.courseTaskSource(): DashboardTaskSource? =
    DashboardTaskSource.entries.firstOrNull { it.page == page && it.statusPath != null }

@Composable
private fun LearningDestination(
    page: LearningPage,
    state: LearningState,
    model: StudyViewModel,
    snackbar: SnackbarHostState,
    openCourse: (String) -> Unit,
    openTasks: (() -> Unit)?,
    openAccount: () -> Unit,
    signShareOnly: Boolean = false,
) {
    val scope = rememberCoroutineScope()
    if (!signShareOnly && state.service(page) == LoadState.Idle) {
        LaunchedEffect(page) { model.loadLearningPage(page) }
    }
    val refresh = { model.loadLearningPage(page, force = true) }
    if (page == LearningPage.CHAOXING_ATTENDANCE) {
        val context = LocalContext.current
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val shareLink: (String) -> Unit = { url ->
            try {
                context.startActivity(Intent.createChooser(SignShareIntents.share(url), "分享帮签链接"))
            } catch (_: ActivityNotFoundException) {
                scope.launch { snackbar.showSnackbar("此设备没有可用的分享应用。") }
            }
        }
        val openLink: (String) -> Unit = { url ->
            try {
                context.startActivity(SignShareIntents.open(url))
            } catch (_: ActivityNotFoundException) {
                scope.launch { snackbar.showSnackbar("此设备没有可用的浏览器。") }
            }
        }
        ChaoxingAttendanceWorkspace(
            state = state,
            signShareOnly = signShareOnly,
            refresh = refresh,
            pendingRefresh = { model.loadChaoxingPendingAttendance(force = true) },
            loadChat = model::loadChaoxingChatAttendance,
            submit = { target, username, password, proof ->
                model.submitAttendance(
                    page = LearningPage.CHAOXING_ATTENDANCE,
                    courseKey = null,
                    target = target,
                    username = username,
                    password = password,
                    proof = proof,
                )
            },
            openTasks = openTasks ?: {},
            openAccount = openAccount,
            reconcileSubmission = { model.dismissAttendanceSubmission(it) },
            signShare = SignShareActions(
                // Opening the panel and its refresh button both re-read the server list, so an
                // account added through the platform login page shows up without leaving the tab.
                loadAccounts = { model.loadSignShareAccounts(force = true) },
                loadPhotoInfo = { model.loadSignSharePhotoInfo(force = true) },
                selectAccount = model::selectSignShareAccount,
                changeTtl = model::setSignShareTtl,
                changeDynamicQr = model::setSignShareDynamicQr,
                readPhoto = model::readSignSharePhoto,
                changePhoto = model::setSignSharePhoto,
                create = model::createSignShareLink,
                revoke = model::revokeSignShareLink,
                refreshHistory = model::refreshSignShareHistory,
                reset = model::resetSignShare,
                foreground = model::setSignSharePolling,
                copy = { url ->
                    clipboard.setPrimaryClip(ClipData.newPlainText("帮签链接", url))
                    scope.launch { snackbar.showSnackbar("帮签链接已复制。") }
                },
                share = shareLink,
                open = openLink,
            ),
        )
    } else {
        val book by model.deadlineBook.collectAsStateWithLifecycle()
        CoursesScreen(
            courses = state.catalog(page.platform),
            deadlineLabel = { course ->
                val row = book.courses[page.platform]?.get(course.detailKey)
                when {
                    page.attendance -> null
                    row != null -> row.label
                    else -> course.deadline?.deadlineLabel(java.time.LocalDate.now(courseZone), course.completed == true)
                }
            },
            chooseForAttendance = page.attendance,
            refresh = refresh,
            openCourse = openCourse,
            cachedAtMillis = state.cachedCatalogs[page.platform],
            openTasks = openTasks,
        )
    }
}
