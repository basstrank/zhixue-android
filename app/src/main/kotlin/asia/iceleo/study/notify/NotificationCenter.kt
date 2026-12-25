package asia.iceleo.study.notify

import asia.iceleo.study.data.DashboardTaskSource
import asia.iceleo.study.data.NotificationStore
import asia.iceleo.study.data.NotificationsApi
import asia.iceleo.study.data.StudyApi
import asia.iceleo.study.data.StudyApiException
import asia.iceleo.study.data.StudyNotification
import asia.iceleo.study.data.StudySession
import java.time.Instant
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 客户端发现的一个已完成刷课任务，用于补全主站记录里缺失的课程名。 */
data class TaskCompletion(
    val source: DashboardTaskSource,
    val taskId: String,
    val courseName: String,
    val courseId: String = "",
) {
    val taskKey: String get() = "${source.name}:$taskId"
}

/**
 * 刷课完成通知的协调者。
 *
 * 通知是否生成始终以主站任务记录的实际状态为准：主站只会为已完成的任务生成通知，
 * 客户端上报也由主站再核对一次。这里的职责是同步、持久化、去重和分发提醒。
 */
class NotificationCenter(
    private val api: StudyApi,
    private val store: NotificationStore,
    private val notifier: SystemNotificationSender,
) {
    private val syncLock = Mutex()

    /**
     * 与主站同步，返回尚未向用户展示过的通知。
     *
     * 同一任务只会产生一条通知：主站按任务去重，本地按 (账号, 来源, 任务) 去重，
     * 展示过的通知会被标记，不会再次提醒。
     */
    suspend fun sync(
        session: StudySession,
        owner: String,
        completions: List<TaskCompletion> = emptyList(),
    ): List<StudyNotification> = syncLock.withLock {
        val client = NotificationsApi(api, session.accessToken)
        val known = store.list(owner).filter { it.courseName.isNotBlank() }.mapTo(mutableSetOf()) { it.taskKey }
        for (completion in completions
            .filter { it.taskKey !in known && it.courseName.isNotBlank() && it.taskId.isNotBlank() }
            .distinctBy { it.taskKey }) {
            try {
                client.report(completion.source, completion.taskId, completion.courseName, completion.courseId)
            } catch (error: StudyApiException) {
                // 补全名称是可选操作，单个任务失效不应阻止列表同步。
                if (error.httpStatus in setOf(401, 403)) throw error
                if (error.httpStatus !in setOf(400, 404, 409, 422)) break
            }
        }
        refreshInbox(client, owner)
        store.unshown(owner).filter(StudyNotification::unread)
    }

    private suspend fun refreshInbox(client: NotificationsApi, owner: String) {
        var offset = 0
        while (true) {
            val page = client.list(offset = offset)
            store.merge(owner, page.items)
            offset = page.nextOffset ?: break
        }
    }

    suspend fun list(owner: String): List<StudyNotification> = store.list(owner)

    suspend fun unreadCount(owner: String): Int = store.unreadCount(owner)

    /** 标记已读并与主站同步已读状态。 */
    suspend fun markRead(session: StudySession, owner: String, id: Long): Boolean = syncLock.withLock {
        val client = NotificationsApi(api, session.accessToken)
        if (client.markRead(id)) store.markRead(owner, id, now())
        refreshInbox(client, owner)
        true
    }

    /** 一键全部已读并与主站同步。 */
    suspend fun markAllRead(session: StudySession, owner: String): Boolean = syncLock.withLock {
        val client = NotificationsApi(api, session.accessToken)
        client.markAllRead()
        store.markAllRead(owner, now())
        refreshInbox(client, owner)
        true
    }

    /** 记录这条通知已经提醒过用户，避免同一任务重复提醒。 */
    suspend fun markShown(owner: String, notification: StudyNotification) {
        val source = notification.source ?: return
        store.markShown(owner, source.name, notification.taskId)
    }

    /** 与后台共用同一把锁，切回前台时再次核对待提醒消息。 */
    suspend fun nextBanner(owner: String, visible: () -> Boolean): StudyNotification? = syncLock.withLock {
        val next = store.unshown(owner).firstOrNull(StudyNotification::unread) ?: return@withLock null
        if (!visible()) return@withLock null
        markShown(owner, next)
        next
    }

    /** 后台或 App 关闭时用系统通知提醒；没有权限时仍然保留在消息中心里。 */
    suspend fun notifyInBackground(
        owner: String,
        items: List<StudyNotification>,
        sessionId: String,
        canDeliver: suspend () -> Boolean = { true },
    ) = syncLock.withLock {
        if (items.isEmpty() || !notifier.canPost()) return@withLock
        val pending = items.mapTo(mutableSetOf()) { it.taskKey }
        for (notification in store.unshown(owner)) {
            if (!notification.unread || notification.taskKey !in pending) continue
            if (!canDeliver()) break
            if (notifier.post(notification, sessionId)) markShown(owner, notification)
        }
    }

    fun clearSystemNotifications() = notifier.clear()

    /** 预留：接入第三方推送后，把推送 token 注册到主站。 */
    suspend fun registerPushToken(session: StudySession, provider: String, token: String, device: String): Boolean =
        NotificationsApi(api, session.accessToken).registerPushToken(provider, token, device)

    /** 预留：推送失效或退出登录时注销 token。 */
    suspend fun deletePushToken(session: StudySession, provider: String, token: String): Boolean =
        NotificationsApi(api, session.accessToken).deletePushToken(provider, token)

    fun systemNotificationsEnabled(): Boolean = notifier.canPost()

    fun needsPermissionRequest(): Boolean = notifier.needsPermissionRequest()

    companion object {
        /** 本地记录已读时间时使用的时间格式。 */
        fun now(): String = Instant.now().toString()
    }
}
