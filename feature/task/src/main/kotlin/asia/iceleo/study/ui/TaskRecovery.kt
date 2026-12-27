package asia.iceleo.study.ui

import asia.iceleo.study.data.DashboardTask
import asia.iceleo.study.data.DashboardTaskLog
import asia.iceleo.study.data.DashboardTaskSource
import asia.iceleo.study.data.DashboardTaskStatus

internal enum class TaskIssue(val title: String, val hint: String) {
    LOGIN("平台授权失效", "请重新登录对应平台。授权成功后不会自动提交任务。"),
    FUNDS("R 点余额不足", "请先到钱包核对余额和消费记录。"),
    NETWORK("网络连接异常", "请检查网络，稍后核对任务记录再重试。"),
    COURSE("课程或章节不可用", "请核对课程是否已结束，以及所选章节是否仍可学习。"),
    ACTIVE("已有任务在执行", "请先核对任务记录，避免重复创建。"),
    UNCERTAIN("执行结果待核实", "暂时无法确认任务状态，请刷新状态或核对记录，先不要重复提交。"),
    OTHER("任务执行失败", "请查看下方执行信息，核对失败原因后再操作。"),
}

private val authFailure = Regex(
    "(?:登录(?:状态|信息|凭证|态)?|授权|cookie|token|会话|凭证).{0,6}(?:失效|过期|无效|expired)|" +
        "未登录|请(?:先|重新)登录|需要重新登录|登录失败|not logged in|unauthorized",
    RegexOption.IGNORE_CASE,
)
private val networkFailure = Regex("超时|网络异常|网络错误|连接失败|连接中断|无法连接|timeout|timed out|connection (?:reset|refused)", RegexOption.IGNORE_CASE)

private fun classify(message: String): TaskIssue? = when {
    authFailure.containsMatchIn(message) -> TaskIssue.LOGIN
    listOf("余额不足", "积分不足", "点数不足", "R点不足", "R 点不足").any(message::contains) -> TaskIssue.FUNDS
    listOf("已有任务", "正在执行该课程", "重复提交").any(message::contains) -> TaskIssue.ACTIVE
    networkFailure.containsMatchIn(message) -> TaskIssue.NETWORK
    listOf("课程已结束", "课程不存在", "章节不存在", "课程已过期", "无权访问课程").any(message::contains) -> TaskIssue.COURSE
    else -> null
}

internal fun taskIssue(task: DashboardTask?, logs: List<DashboardTaskLog>, loginRequired: Boolean): TaskIssue? {
    if (loginRequired) return TaskIssue.LOGIN
    if (task == null) return null
    return when (task.status) {
        DashboardTaskStatus.AWAITING_CONFIRMATION, DashboardTaskStatus.UNKNOWN -> TaskIssue.UNCERTAIN
        DashboardTaskStatus.FAILED -> when (task.failureCode?.uppercase()) {
            "PLATFORM_TOKEN_EXPIRED", "LOGIN_REQUIRED", "NOT_LOGGED_IN", "AUTH_EXPIRED" -> TaskIssue.LOGIN
            "INSUFFICIENT_POINTS", "INSUFFICIENT_BALANCE" -> TaskIssue.FUNDS
            "TIMEOUT", "NETWORK_ERROR" -> TaskIssue.NETWORK
            "TASK_ALREADY_RUNNING", "TASK_ACTIVE" -> TaskIssue.ACTIVE
            else -> task.statusMessage?.let(::classify) ?: logs.lastOrNull {
                it.level?.lowercase() in listOf(null, "error", "critical", "fatal", "warn", "warning")
            }?.message?.let(::classify) ?: TaskIssue.OTHER
        }
        else -> null
    }
}

internal fun DashboardTask.retryCourseId(): String? =
    courseId?.takeIf {
        it.isNotBlank() && it != "." && it != ".." && courseIds.size <= 1 &&
            (courseIds.isEmpty() || it in courseIds) && source != DashboardTaskSource.CHAOXING_ATTENDANCE
    }

/** Checking history is strictly read-only. Only the course form can create a new task. */
internal fun retryBlock(task: DashboardTask, records: List<DashboardTask>): String? {
    val course = task.retryCourseId()
    val samePlatform = records.filter { it.source == task.source }
    val latest = samePlatform.firstOrNull { it.id == task.id }
    if (course == null || task.status != DashboardTaskStatus.FAILED ||
        latest?.status != DashboardTaskStatus.FAILED || latest.retryCourseId() != course
    ) return "任务记录已变化，请先核对任务记录。"
    if (samePlatform.any { it.id != task.id && it.coversCourse(course) && !it.status.terminal }) {
        return "同一课程已有任务，请先核对任务记录。"
    }
    return null
}
