package asia.iceleo.study.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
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
import asia.iceleo.study.data.AccountSettingsApi
import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.DashboardTask
import asia.iceleo.study.data.DashboardTaskLog
import asia.iceleo.study.data.DashboardTaskSource
import asia.iceleo.study.data.LearningPage
import asia.iceleo.study.data.LearningPlatform
import asia.iceleo.study.data.StudyPage
import asia.iceleo.study.data.StudyApiException
import asia.iceleo.study.data.readerKey
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val ANNOUNCEMENTS = "announcements"
private const val ANNOUNCEMENT_DETAIL = "announcements/article?title={title}&publishedAt={publishedAt}"
private const val DASHBOARD_TASK_DETAIL = "dashboard/task?source={source}&id={id}"
private const val COURSE_TASK_HISTORY = "courses/task-history/{source}"
private const val WALLET = "wallet"
private const val RECHARGE = "recharge"
private const val PLATFORM_LOGIN_ROUTE = "platform-login/{platform}"
private const val PLATFORM_LOGIN_SHOWN = "platform-login-shown"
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
    model: StudyViewModel = viewModel(factory = StudyViewModel.Factory),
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
            LaunchedEffect(current.session, current.sessionSaved) {
                if (!current.sessionSaved) snackbar.showSnackbar("无法保存登录，下次打开 App 需要重新登录。")
            }
            SignedInApp(current, model, snackbar, appearance, changeAppearance)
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
) {
    val nav = rememberNavController()
    val scope = rememberCoroutineScope()
    val latestState by rememberUpdatedState(state)
    val latestAppearance by rememberUpdatedState(appearance)
    val latestAppearanceChange by rememberUpdatedState(changeAppearance)
    val entry by nav.currentBackStackEntryAsState()
    val activeEntry = entry
    val current = activeEntry?.destination?.route ?: MainTab.DASHBOARD.route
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
        WALLET -> "R 点钱包"
        RECHARGE -> "充值与兑换"
        PLATFORM_LOGIN_ROUTE -> loginPlatform?.let { "${it.label}登录" } ?: "平台登录"
        PREVIOUS_CHAOXING_LOGIN -> "学习通登录"
        STUDY_PAGE_ROUTE -> currentStudyPage?.title
        COURSE_DETAIL_ROUTE -> if (currentLearningPage?.attendance == true) "课程签到记录" else "课程详情"
        else -> null
    }
    val openStudyPage: (StudyPage) -> Unit = remember(nav, model) {
        { page ->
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
    val openPage: (StudyPage) -> Unit = remember(nav, openStudyPage) {
        { page ->
            when (page) {
                StudyPage.WALLET -> nav.navigate(WALLET) { launchSingleTop = true }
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
            if (source != null && source.destination.route in setOf(STUDY_PAGE_ROUTE, COURSE_DETAIL_ROUTE)) {
                source.savedStateHandle[PLATFORM_LOGIN_SHOWN] = true
                model.resetPlatformLogin()
                nav.navigate("platform-login/${platform.name}") { launchSingleTop = true }
            }
        }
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
        NavHost(
            navController = nav,
            startDestination = MainTab.DASHBOARD.route,
            modifier = Modifier.padding(padding),
        ) {
            composable(MainTab.DASHBOARD.route) {
                LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { model.loadDashboardTasks() }
                DashboardScreen(
                    balance = latestState.balance,
                    taskStates = latestState.dashboardTasks,
                    refresh = { model.refreshBalance() },
                    refreshTasks = model::loadDashboardTasks,
                    openAnnouncements = { nav.navigate(ANNOUNCEMENTS) { launchSingleTop = true } },
                    openPage = openPage,
                    openTask = { task ->
                        task.id?.let { openTask(task.source, it) }
                    },
                )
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
                LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { model.loadDashboardTasks() }
                CourseTaskHistoryScreen(
                    title = "${source.title}任务",
                    tasks = latestState.dashboardTasks[source] ?: LoadState.Idle,
                    refresh = model::loadDashboardTasks,
                    open = { openTask(source, it) },
                    confirmMissing = if (courseKey != null && receipt?.problem == ApiProblem.COURSE_TASK_UNCONFIRMED) {
                        {
                            model.dismissCourseTaskFailure(courseKey, ApiProblem.COURSE_TASK_UNCONFIRMED)
                            nav.popBackStack()
                        }
                    } else null,
                )
            }
            composable(DASHBOARD_TASK_DETAIL) { destination ->
                val source = DashboardTaskSource.entries.firstOrNull {
                    it.name == destination.arguments?.getString("source")
                } ?: return@composable
                val taskId = destination.arguments?.getString("id") ?: return@composable
                val lifecycle = LocalLifecycleOwner.current.lifecycle
                var liveStatus by remember(source, taskId) { mutableStateOf<DashboardTask?>(null) }
                var statusMessages by remember(source, taskId) { mutableStateOf(emptyList<DashboardTaskLog>()) }
                var statusError by remember(source, taskId) { mutableStateOf<LoadState.Failed?>(null) }
                var refreshVersion by remember(source, taskId) { mutableIntStateOf(0) }
                val stop = latestState.courseTaskStop?.takeIf {
                    source == DashboardTaskSource.CHAOXING && it.taskId == taskId
                }?.result ?: LoadState.Idle
                LaunchedEffect(stop) {
                    if (stop is LoadState.Ready || stop is LoadState.Failed) refreshVersion++
                }
                LaunchedEffect(source, taskId) {
                    if (latestState.dashboardTasks[source] == null) model.loadDashboardTasks()
                    model.loadTaskLogs(source, taskId)
                }
                if (source.statusPath != null) {
                    LaunchedEffect(lifecycle, source, taskId, latestState.session, refreshVersion) {
                        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                            var missingStatusCount = 0
                            while (true) {
                                try {
                                    val status = model.api.courseTaskStatus(latestState.session.accessToken, source, taskId)
                                    liveStatus = status
                                    missingStatusCount = 0
                                    if (source == DashboardTaskSource.ZHIHUISHU) {
                                        val message = status.statusMessage
                                        if (message != null && message != statusMessages.lastOrNull()?.message) {
                                            val entry = DashboardTaskLog(status.updatedAt, null, message)
                                            statusMessages = (statusMessages + entry).takeLast(50)
                                        }
                                    }
                                    statusError = null
                                } catch (error: StudyApiException) {
                                    if (error.problem == ApiProblem.SESSION_EXPIRED) {
                                        model.signOut(error.problem.message)
                                        break
                                    }
                                    if (error.problem == ApiProblem.REJECTED && error.httpStatus == 404) {
                                        missingStatusCount++
                                        val canRetry = source == DashboardTaskSource.CHAOXING && missingStatusCount < 3
                                        statusError = LoadState.Failed(
                                            if (canRetry) "任务状态暂未同步，正在重试。" else "服务器暂未找到此任务的状态，可手动刷新。",
                                            error.problem,
                                        )
                                        if (!canRetry) break
                                    } else {
                                        missingStatusCount = 0
                                        statusError = LoadState.Failed(error.problem.message, error.problem)
                                        if (error.problem in setOf(ApiProblem.RATE_LIMITED, ApiProblem.PLATFORM_LOGIN_REQUIRED)) break
                                    }
                                }
                                val terminal = liveStatus?.status?.terminal == true
                                model.loadTaskLogs(source, taskId, more = true, afterCurrent = terminal)
                                if (terminal) break
                                delay(5_000)
                            }
                        }
                    }
                }
                val listedTasks = latestState.dashboardTasks[source]
                val listedTask = (listedTasks as? LoadState.Ready)?.value?.firstOrNull { it.id == taskId }
                val tasks = liveStatus?.let { current ->
                    val title = if (current.title == source.title) listedTask?.title ?: current.title else current.title
                    LoadState.Ready(listOf(current.copy(title = title)))
                } ?: listedTasks?.takeUnless { it == LoadState.Idle }
                    ?: statusError ?: LoadState.Idle
                DashboardTaskDetailScreen(
                    source = source,
                    taskId = taskId,
                    tasks = tasks,
                    logs = latestState.taskLogs?.takeIf { it.matches(source, taskId) },
                    refreshTask = {
                        if (source.statusPath != null) refreshVersion++ else model.loadDashboardTasks()
                    },
                    refreshLogs = { model.loadTaskLogs(source, taskId, more = true) },
                    statusMessages = statusMessages,
                    statusWarning = statusError?.message,
                    stopTask = if (source == DashboardTaskSource.CHAOXING) {
                        { model.stopChaoxingTask(taskId) }
                    } else null,
                    stopState = stop,
                    anotherStopInProgress = latestState.courseTaskStop?.let {
                        it.taskId != taskId && it.result == LoadState.Loading
                    } == true,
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
            composable(WALLET) {
                val refresh = {
                    model.refreshBalance(force = true)
                    model.refreshWallet()
                }
                LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh() }
                WalletScreen(
                    balance = latestState.balance,
                    history = latestState.wallet,
                    refresh = refresh,
                    openRecharge = {
                        model.clearRedemptionResult()
                        nav.navigate(RECHARGE) { launchSingleTop = true }
                    },
                    lookupOrder = { number ->
                        model.api.rechargeOrders(latestState.session.accessToken).firstOrNull { it.number == number }
                    },
                    retryLedger = { model.refreshWalletLedger() },
                    retryOrders = { model.refreshWalletOrders() },
                    onSessionExpired = { model.signOut("登录已过期，请重新登录。") },
                )
            }
            composable(RECHARGE) {
                LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { model.loadRechargeTiers() }
                RechargeScreen(
                    state = latestState.recharge,
                    refreshTiers = model::loadRechargeTiers,
                    clearRedemption = model::clearRedemptionResult,
                    redeem = model::redeemPoints,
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
                        closePlatformLogin()
                        scope.launch { snackbar.showSnackbar("${platform.label}登录成功") }
                    }
                }
                PlatformLoginScreen(
                    platform = platform,
                    state = login,
                    signIn = { username, password -> model.signInPlatform(platform, username, password) },
                    startQrLogin = { model.startQrLogin(platform) },
                    resetLogin = model::resetPlatformLogin,
                    loadVault = AccountSettingsApi(model.api, latestState.session.accessToken)::vaultItems,
                    onSessionExpired = { model.signOut(ApiProblem.SESSION_EXPIRED.message) },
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
                    LaunchedEffect(page, key) { model.loadCourseDetail(page, key) }
                    val content = learning.detail
                        ?.takeIf { it.page == page && it.courseKey == key }?.content ?: LoadState.Idle
                    val source = page.courseTaskSource()
                    val taskControls: (@Composable () -> Unit)? = if (source != null) {
                        {
                            val courseId = if (page.platform == LearningPlatform.ICVE) course.icveCourse?.courseId else key
                            val taskKey = CourseTaskKey(page, key)
                            CourseTaskControls(
                                platform = page.platform,
                                courseId = key,
                                enabled = !courseId.isNullOrBlank() && content is LoadState.Ready &&
                                    learning.cachedCatalogs[page.platform] == null,
                                receipt = latestState.courseTaskReceipts[taskKey] ?: LoadState.Idle,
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
                    val refresh = { model.loadCourseDetail(page, key) }
                    if (page == LearningPage.ICVE_ATTENDANCE) {
                        val submission = learning.attendanceSubmission?.takeIf { it.page == page && it.courseKey == key }
                        AttendancePrompt(submit = { target, username, password, proof ->
                            model.submitAttendance(page, key, target, username, password, proof)
                        }) { openAttendance ->
                            CourseDetailScreen(
                                course, content, attendance = true, refresh = refresh,
                                attendanceSubmission = submission, openAttendance = openAttendance,
                            )
                        }
                    } else {
                        CourseDetailScreen(course, content, page.attendance, refresh, taskControls)
                    }
                }
            }
            composable(STUDY_PAGE_ROUTE) { destination ->
                val pageName = destination.arguments?.getString("page")
                val learning = LearningPage.forName(pageName)
                if (learning != null) {
                    LearningDestination(
                        learning, latestState.learning, model,
                        openCourse = { key ->
                            nav.navigate("study-page/${learning.page.name}/course/${Uri.encode(key)}") {
                                launchSingleTop = true
                            }
                        },
                        openTasks = learning.courseTaskSource()?.let { source -> { openTaskHistory(source) } },
                        openAccount = { openPlatformLogin(learning.platform) },
                    )
                    return@composable
                }
                val page = StudyPage.entries.firstOrNull { it.name == pageName }
                    ?: return@composable
                val signedIn = latestState
                val sessionExpired = { model.signOut("登录已过期，请重新登录。") }
                when (page) {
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
    }
}

private fun LearningPage.courseTaskSource(): DashboardTaskSource? =
    DashboardTaskSource.entries.firstOrNull { it.page == page && it.statusPath != null }

@Composable
private fun LearningDestination(
    page: LearningPage,
    state: LearningState,
    model: StudyViewModel,
    openCourse: (String) -> Unit,
    openTasks: (() -> Unit)?,
    openAccount: () -> Unit,
) {
    if (state.service(page) == LoadState.Idle) {
        LaunchedEffect(page) { model.loadLearningPage(page) }
    }
    val refresh = { model.loadLearningPage(page, force = true) }
    if (page == LearningPage.CHAOXING_ATTENDANCE) {
        ChaoxingAttendanceWorkspace(state, model, openTasks ?: {}, openAccount)
    } else {
        CoursesScreen(
            courses = state.catalog(page.platform),
            chooseForAttendance = page.attendance,
            refresh = refresh,
            openCourse = openCourse,
            cachedAtMillis = state.cachedCatalogs[page.platform],
            openTasks = openTasks,
        )
    }
}
