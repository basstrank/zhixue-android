package asia.iceleo.study.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.AttendanceEntry
import asia.iceleo.study.data.AttendanceProof
import asia.iceleo.study.data.AttendanceTarget
import asia.iceleo.study.data.LearningPage
import kotlinx.coroutines.delay

private enum class AttendanceTab(val label: String) {
    MANUAL("手动签到"), SIGN_SHARE("单账户代签"), PENDING("待处理"), CHAT("群聊签到"), MONITOR("活动监控"),
    HISTORY("签到记录"), ACCOUNT("账号"),
}

/** Callbacks the app wires to the single-account sign share panel. */
data class SignShareActions(
    val loadAccounts: () -> Unit = {},
    val loadPhotoInfo: () -> Unit = {},
    val selectAccount: (String) -> Unit = {},
    val changeTtl: (String) -> Unit = {},
    val changeDynamicQr: (Boolean) -> Unit = {},
    val readPhoto: (suspend () -> asia.iceleo.study.data.SignSharePhoto) -> Unit = {},
    val changePhoto: (asia.iceleo.study.data.SignSharePhoto?) -> Unit = {},
    val create: () -> Boolean = { false },
    val revoke: () -> Boolean = { false },
    val refreshHistory: () -> Unit = {},
    val reset: () -> Unit = {},
    val foreground: (Boolean) -> Unit = {},
    val copy: (String) -> Unit = {},
    val share: (String) -> Unit = {},
    val open: (String) -> Unit = {},
)

@Composable
fun ChaoxingAttendanceWorkspace(
    state: LearningState,
    refresh: () -> Unit,
    pendingRefresh: () -> Unit,
    loadChat: () -> Unit,
    submit: (AttendanceTarget, String, String, AttendanceProof) -> Boolean,
    openTasks: () -> Unit,
    openAccount: () -> Unit,
    reconcileSubmission: (AttendanceTarget) -> Unit = {},
    signShare: SignShareActions = SignShareActions(),
    signShareOnly: Boolean = false,
) {
    if (signShareOnly) {
        SignSharePanel(
            state = state.signShare,
            loadAccounts = signShare.loadAccounts,
            loadPhotoInfo = signShare.loadPhotoInfo,
            selectAccount = signShare.selectAccount,
            changeTtl = signShare.changeTtl,
            changeDynamicQr = signShare.changeDynamicQr,
            readPhoto = signShare.readPhoto,
            changePhoto = signShare.changePhoto,
            create = signShare.create,
            revoke = signShare.revoke,
            refreshHistory = signShare.refreshHistory,
            reset = signShare.reset,
            foreground = signShare.foreground,
            copy = signShare.copy,
            share = signShare.share,
            open = signShare.open,
            openAccount = openAccount,
        )
        return
    }
    val page = LearningPage.CHAOXING_ATTENDANCE
    val submission = state.attendanceSubmission?.takeIf { it.page == page }
    val blocked: (AttendanceTarget) -> Boolean = { target -> state.blocksAttendance(target) }
    val pendingTargets = state.unresolvedAttendanceTargets
    val reconcile: (AttendanceTarget) -> Unit = { target -> reconcileSubmission(target) }
    var tab by rememberSaveable { mutableStateOf(AttendanceTab.MANUAL) }

    AttendancePrompt(submit = submit) { openAttendance ->
        Column(Modifier.fillMaxSize()) {
            ScrollableTabRow(selectedTabIndex = tab.ordinal, edgePadding = 12.dp) {
                AttendanceTab.entries.forEach { entry ->
                    Tab(selected = tab == entry, onClick = { tab = entry }, text = { Text(entry.label) })
                }
            }
            when (tab) {
                AttendanceTab.MANUAL -> ChaoxingAttendanceScreen(
                    state.chaoxingAttendance, refresh, state.chaoxingPendingAttendance, submission, openAttendance,
                    blocked, reconcile, pendingTargets,
                )
                AttendanceTab.SIGN_SHARE -> SignSharePanel(
                    state = state.signShare,
                    loadAccounts = signShare.loadAccounts,
                    loadPhotoInfo = signShare.loadPhotoInfo,
                    selectAccount = signShare.selectAccount,
                    changeTtl = signShare.changeTtl,
                    changeDynamicQr = signShare.changeDynamicQr,
                    readPhoto = signShare.readPhoto,
                    changePhoto = signShare.changePhoto,
                    create = signShare.create,
                    revoke = signShare.revoke,
                    refreshHistory = signShare.refreshHistory,
                    reset = signShare.reset,
                    foreground = signShare.foreground,
                    copy = signShare.copy,
                    share = signShare.share,
                    open = signShare.open,
                    openAccount = openAccount,
                )
                AttendanceTab.PENDING -> AttendanceActivityScreen(
                    "课程与班级待签到", state.chaoxingPendingAttendance, pendingRefresh, submission, openAttendance,
                    blocked = blocked, reconcile = reconcile, pendingTargets = pendingTargets,
                )
                AttendanceTab.CHAT -> {
                    if (state.chaoxingChatAttendance == LoadState.Idle) {
                        LaunchedEffect(Unit) { loadChat() }
                    }
                    AttendanceActivityScreen(
                        "账号可见的群聊活动", state.chaoxingChatAttendance, loadChat,
                        submission?.takeIf { (it.target as? AttendanceTarget.Chaoxing)?.chat != null }, openAttendance,
                        blocked = blocked, reconcile = reconcile, pendingTargets = pendingTargets,
                    )
                }
                AttendanceTab.MONITOR -> AttendanceActivityMonitor(
                    state, pendingRefresh, submission, openAttendance, reconcile, blocked, pendingTargets,
                )
                AttendanceTab.HISTORY -> ChaoxingAttendanceHistoryScreen(state.chaoxingAttendance, refresh, openTasks)
                AttendanceTab.ACCOUNT -> ScrollPage {
                    Text("学习通账号")
                    Text(when (val status = state.service(page)) {
                        is LoadState.Ready<*> -> "学习通会话可用。"
                        is LoadState.Failed -> status.message
                        else -> "打开平台登录页验证或切换账号。"
                    })
                    OutlinedButton(onClick = openAccount) { Text("打开学习通登录") }
                }
            }
        }
    }
}

@Composable
private fun AttendanceActivityMonitor(
    state: LearningState,
    refresh: () -> Unit,
    submission: AttendanceSubmission?,
    openAttendance: (AttendanceEntry) -> Unit,
    reconcile: (AttendanceTarget) -> Unit,
    blocked: (AttendanceTarget) -> Boolean,
    pendingTargets: Set<AttendanceTarget>,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var monitoring by rememberSaveable { mutableStateOf(false) }
    val problem = (state.chaoxingPendingAttendance as? LoadState.Failed)?.problem
    val canMonitor = problem !in setOf(ApiProblem.PLATFORM_LOGIN_REQUIRED, ApiProblem.RATE_LIMITED)
    if (monitoring && canMonitor) {
        LaunchedEffect(lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    refresh()
                    delay(30_000)
                }
            }
        }
    }
    AttendanceActivityScreen(
        "监控到的活动", state.chaoxingPendingAttendance, refresh, submission, openAttendance,
        header = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("前台自动刷新")
                Switch(checked = monitoring && canMonitor, enabled = canMonitor, onCheckedChange = { monitoring = it })
                Text("停留在此页时每 30 秒检查一次。发现的活动可由本人打开并确认签到。")
            }
        },
        reconcile = reconcile,
        blocked = blocked,
        pendingTargets = pendingTargets,
    )
}
