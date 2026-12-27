package asia.iceleo.study.ui

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.DashboardTaskSource
import asia.iceleo.study.data.DashboardTaskStatus
import asia.iceleo.study.data.FeedbackRecord
import asia.iceleo.study.data.LearningPage
import asia.iceleo.study.data.LearningPlatform
import asia.iceleo.study.data.StudyNotification
import asia.iceleo.study.data.StudyPage
import asia.iceleo.study.data.serverInstant
import asia.iceleo.study.ui.update.UpdateReminder

internal enum class InboxCategory(val label: String) {
    ALL("全部"), UPDATE("版本更新"), DEADLINE("课程截止"), TASK("任务"), FEEDBACK("反馈"), ACCOUNT("账号与钱包"),
}

internal sealed class InboxTarget(val category: InboxCategory, val action: String) {
    data object Update : InboxTarget(InboxCategory.UPDATE, "检查更新")
    data class Deadline(val platform: LearningPlatform, val detail: String) :
        InboxTarget(InboxCategory.DEADLINE, "查看课程")
    data class Completed(val item: StudyNotification) : InboxTarget(InboxCategory.TASK, "查看任务")
    data class Task(val source: DashboardTaskSource, val id: String) : InboxTarget(InboxCategory.TASK, "查看任务")
    data class Login(val page: StudyPage) : InboxTarget(InboxCategory.ACCOUNT, "重新登录")
    data object Wallet : InboxTarget(InboxCategory.ACCOUNT, "查看钱包")
    data class Feedback(val id: String) : InboxTarget(InboxCategory.FEEDBACK, "查看回复")
}

internal data class InboxMessage(
    val key: String,
    val title: String,
    val body: String,
    val target: InboxTarget,
    val time: String? = null,
) {
    val timestamp = time?.let(::serverInstant)
}

// The replies and attachments themselves stay on the feedback page.
internal fun feedbackMessages(records: List<FeedbackRecord>): List<InboxMessage> = records.mapNotNull { record ->
    val count = maxOf(record.replyCount, record.replies.size, if (record.status == "replied") 1 else 0)
    if (count == 0 || record.id.isBlank()) return@mapNotNull null
    val subject = record.content.trim().take(64).ifBlank { "我的反馈" }
    InboxMessage("reply:${record.id}:$count", "反馈有回复", "$subject（$count 条回复）",
        InboxTarget.Feedback(record.id), record.replies.maxOfOrNull { it.createdAt })
}.distinctBy { it.target }

private fun LoadState<*>?.failedWith(problem: ApiProblem) = (this as? LoadState.Failed)?.problem == problem
private const val BALANCE_KEY = "wallet:insufficient"
private val LearningPage.loginKey get() = "login:$name"
private val SessionState.SignedIn.availableBalance get() = (balance as? LoadState.Ready)?.value?.toBigDecimalOrNull()
private val SessionState.SignedIn.insufficientPoints get() =
    courseTaskReceipts.values.any { it.failedWith(ApiProblem.INSUFFICIENT_POINTS) }

/** Local events are not course completions and must never be sent to the task notification API. */
internal fun SessionState.SignedIn.inboxMessages(
    update: UpdateReminder?,
    replies: List<InboxMessage>,
    completed: List<StudyNotification> = emptyList(),
): List<InboxMessage> = buildList {
    if (update != null) {
        val title = if (update.name.isBlank()) "上次暂缓的版本更新" else "知学 ${update.name} 可更新"
        add(InboxMessage("update:${update.code}", title,
            update.summary.ifBlank { "点击联网确认最新版本和更新说明。" }, InboxTarget.Update))
    }
    for (page in LearningPage.entries) {
        if (page == LearningPage.ICVE_ATTENDANCE) continue // Shares the course catalog.
        if (learning.service(page).failedWith(ApiProblem.PLATFORM_LOGIN_REQUIRED)) {
            val service = if (page.attendance) "学习通签到" else page.platform.label
            add(InboxMessage(page.loginKey, "$service 需要登录",
                "请重新授权后继续使用该服务。", InboxTarget.Login(page.page)))
        }
    }
    val emptyBalance = availableBalance?.signum()?.let { it <= 0 } == true
    if (emptyBalance || insufficientPoints) {
        add(InboxMessage(BALANCE_KEY, "R 点余额不足",
            if (emptyBalance) "当前没有可用 R 点。" else "上次创建任务时余额不足，请核对钱包余额。",
            InboxTarget.Wallet))
    }
    val history = replies.toMutableList()
    completed.mapTo(history) { item ->
        InboxMessage("course:${item.taskKey}", item.title, item.body, InboxTarget.Completed(item),
            item.completedAt.ifBlank { item.createdAt })
    }
    dashboardTasks.values.flatMap { (it as? LoadState.Ready)?.value.orEmpty() }
        .filter { it.status == DashboardTaskStatus.FAILED && !it.id.isNullOrBlank() }
        .distinctBy { it.source to it.id }
        .forEach { task ->
            val id = requireNotNull(task.id)
            history.add(InboxMessage("failed:${task.source.name}:$id", task.title,
                "${task.source.title}任务失败，请查看任务详情。", InboxTarget.Task(task.source, id), task.updatedAt))
        }
    addAll(history.sortedByDescending { it.timestamp })
}

/** Persist only identifiers, scoped to the same local session as the course inbox. */
internal class InboxReadState(private val prefs: SharedPreferences, private val owner: String) {
    private var keys by mutableStateOf(
        if (prefs.getString("owner", null) == owner) prefs.getStringSet("read", null).orEmpty() else emptySet(),
    )

    fun unread(message: InboxMessage) =
        (message.target as? InboxTarget.Completed)?.item?.unread ?:
            (!message.key.startsWith("schedule:") && message.key !in keys)

    fun markRead(messages: List<InboxMessage>) {
        val local = messages.filterNot { it.target is InboxTarget.Completed || it.key.startsWith("schedule:") }.map { it.key }
        save(keys.toList().takeLast(1000).toSet() + local)
    }

    // Only confirmed recovery resets the read marker. Loading or failing to refresh does not.
    fun clearResolved(state: SessionState.SignedIn) {
        if (keys.isEmpty()) return
        val resolved = buildSet {
            if (state.availableBalance?.signum() == 1 && !state.insufficientPoints) add(BALANCE_KEY)
            for (page in LearningPage.entries) {
                if (state.learning.service(page) is LoadState.Ready &&
                    page.platform !in state.learning.cachedCatalogs
                ) add(page.loginKey)
            }
        }
        save(keys - resolved)
    }

    private fun save(next: Set<String>) {
        if (keys == next) return
        keys = next
        prefs.edit { putString("owner", owner).putStringSet("read", next) }
    }
}
