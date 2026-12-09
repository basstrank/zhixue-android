package asia.iceleo.study.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import asia.iceleo.study.data.LearningPage
import asia.iceleo.study.data.STUDY_ORIGIN
import asia.iceleo.study.data.StudyPage
import kotlinx.coroutines.launch

private const val ANNOUNCEMENTS = "announcements"
private const val WALLET = "wallet"
private const val STUDY_PAGE_ROUTE = "study-page/{page}"
private const val COURSE_DETAIL_ROUTE = "study-page/{page}/course/{course}"

private enum class MainTab(val route: String, val label: String, val icon: ImageVector) {
    DASHBOARD("dashboard", "工作台", Icons.Filled.Home),
    SERVICES("services", "学习服务", Icons.AutoMirrored.Filled.List),
    ACCOUNT("account", "我的", Icons.Filled.Person),
}

@Composable
internal fun StudyApp(
    appearance: StudyAppearance,
    changeAppearance: (StudyAppearance) -> Unit,
    model: StudyViewModel = viewModel(),
) {
    val state by model.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val openExternal: (Uri) -> Unit = remember(context, snackbar, scope) {
        { uri ->
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, uri))
            } catch (_: ActivityNotFoundException) {
                scope.launch { snackbar.showSnackbar("这台设备没有可打开网页的浏览器。") }
            }
        }
    }

    when (val current = state) {
        is SessionState.SignedOut -> {
            var publicPage by rememberSaveable { mutableStateOf<StudyPage?>(null) }
            val page = publicPage
            if (page == null) {
                Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
                    SignInScreen(
                        state = current,
                        signIn = model::signIn,
                        openPage = { publicPage = it },
                        openQqLogin = { openExternal(Uri.parse("$STUDY_ORIGIN/login")) },
                        modifier = Modifier.padding(padding),
                    )
                }
            } else {
                StudyWebPage(page, session = null, close = { publicPage = null }, openExternal, snackbar)
            }
        }
        is SessionState.SignedIn -> SignedInApp(
            current, model, snackbar, openExternal, appearance, changeAppearance,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SignedInApp(
    state: SessionState.SignedIn,
    model: StudyViewModel,
    snackbar: SnackbarHostState,
    openExternal: (Uri) -> Unit,
    appearance: StudyAppearance,
    changeAppearance: (StudyAppearance) -> Unit,
) {
    val nav = rememberNavController()
    val latestState by rememberUpdatedState(state)
    val latestAppearance by rememberUpdatedState(appearance)
    val latestAppearanceChange by rememberUpdatedState(changeAppearance)
    val entry by nav.currentBackStackEntryAsState()
    val current = entry?.destination?.route ?: MainTab.DASHBOARD.route
    val currentLearningPage = LearningPage.forName(entry?.arguments?.getString("page"))
    val showingWebPage = current == STUDY_PAGE_ROUTE && currentLearningPage == null
    val detailTitle = when (current) {
        ANNOUNCEMENTS -> "网站公告"
        WALLET -> "R 点钱包"
        STUDY_PAGE_ROUTE -> currentLearningPage?.page?.title
        COURSE_DETAIL_ROUTE -> if (currentLearningPage?.attendance == true) "课程签到记录" else "课程详情"
        else -> null
    }
    val openStudyPage: (StudyPage) -> Unit = remember(nav) {
        { page -> nav.navigate("study-page/${page.name}") { launchSingleTop = true } }
    }
    val openPage: (StudyPage) -> Unit = remember(nav, openStudyPage) {
        { page ->
            if (page == StudyPage.WALLET) nav.navigate(WALLET) { launchSingleTop = true }
            else openStudyPage(page)
        }
    }

    Scaffold(
        contentWindowInsets = if (showingWebPage) WindowInsets(0, 0, 0, 0)
            else ScaffoldDefaults.contentWindowInsets,
        topBar = {
            if (!showingWebPage) TopAppBar(
                title = { Text(detailTitle ?: "知学") },
                navigationIcon = {
                    if (detailTitle != null) {
                        IconButton(onClick = { nav.popBackStack() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
        bottomBar = {
            if (detailTitle == null && !showingWebPage) {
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
        snackbarHost = { if (!showingWebPage) SnackbarHost(snackbar) },
    ) { padding ->
        NavHost(
            navController = nav,
            startDestination = MainTab.DASHBOARD.route,
            modifier = Modifier.padding(padding),
        ) {
            composable(MainTab.DASHBOARD.route) {
                DashboardScreen(
                    balance = latestState.balance,
                    refresh = { model.refreshBalance() },
                    openAnnouncements = { nav.navigate(ANNOUNCEMENTS) { launchSingleTop = true } },
                    openPage = openPage,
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
                    openOriginal = { openPage(StudyPage.ANNOUNCEMENTS) },
                )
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
                    openRecharge = { openStudyPage(StudyPage.WALLET) },
                )
            }
            composable(COURSE_DETAIL_ROUTE) { destination ->
                val page = LearningPage.forName(destination.arguments?.getString("page"))
                    ?: return@composable
                val key = destination.arguments?.getString("course") ?: return@composable
                val learning = latestState.learning
                val course = learning.course(page.platform, key)
                if (course == null) {
                    Text("课程列表已更新，请返回后重新选择。", Modifier.padding(20.dp))
                } else {
                    LaunchedEffect(page, key) { model.loadCourseDetail(page, key) }
                    val content = learning.detail
                        ?.takeIf { it.page == page && it.courseKey == key }?.content ?: LoadState.Idle
                    CourseDetailScreen(course, content, page.attendance) { model.loadCourseDetail(page, key) }
                }
            }
            composable(STUDY_PAGE_ROUTE) { destination ->
                val pageName = destination.arguments?.getString("page")
                val learning = LearningPage.forName(pageName)
                if (learning != null) {
                    LearningDestination(learning, latestState.learning, model) { key ->
                        nav.navigate("study-page/${learning.page.name}/course/${Uri.encode(key)}") {
                            launchSingleTop = true
                        }
                    }
                    return@composable
                }
                val page = StudyPage.entries.firstOrNull { it.name == pageName }
                    ?: return@composable
                StudyWebPage(
                    page = page,
                    session = if (page == StudyPage.TUTORIAL) null else latestState.session,
                    close = {
                        nav.popBackStack()
                        if (page != StudyPage.TUTORIAL && page != StudyPage.ANNOUNCEMENTS &&
                            page != StudyPage.WALLET
                        ) {
                            model.refreshBalance()
                        }
                    },
                    openExternal = openExternal,
                    snackbar = snackbar,
                    onSessionEnded = { model.signOut("请重新登录知学。") },
                    onLearningPage = { target ->
                        if (nav.currentBackStackEntry == destination) {
                            nav.navigate("study-page/${target.page.name}") {
                                popUpTo(destination.destination.id) { inclusive = true }
                                launchSingleTop = true
                            }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun LearningDestination(
    page: LearningPage,
    state: LearningState,
    model: StudyViewModel,
    openCourse: (String) -> Unit,
) {
    if (page == LearningPage.CHAOXING_ATTENDANCE) {
        LaunchedEffect(page) { model.loadChaoxingAttendance() }
        ChaoxingAttendanceScreen(state.chaoxingAttendance) { model.loadChaoxingAttendance(force = true) }
    } else {
        LaunchedEffect(page) { model.loadCourses(page.platform) }
        CoursesScreen(
            courses = state.catalog(page.platform),
            chooseForAttendance = page.attendance,
            refresh = { model.loadCourses(page.platform, force = true) },
            openCourse = openCourse,
        )
    }
}
