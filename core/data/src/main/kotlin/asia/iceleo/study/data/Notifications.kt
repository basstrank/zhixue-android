package asia.iceleo.study.data

import org.json.JSONObject

/**
 * 一条刷课完成通知。
 *
 * [source] 与 [taskId] 一起构成任务的唯一标识：同一任务只会有一条通知，
 * 客户端与主站都按这个键去重。
 */
data class StudyNotification(
    val id: Long,
    val source: DashboardTaskSource?,
    val taskId: String,
    val courseId: String,
    val courseName: String,
    val title: String,
    val body: String,
    val completedAt: String,
    val readAt: String,
    val createdAt: String,
) {
    val unread: Boolean get() = readAt.isBlank()

    /** 本地去重键：来源 + 任务 id。 */
    val taskKey: String get() = "${source?.name.orEmpty()}:$taskId"
}

data class NotificationPage(
    val items: List<StudyNotification>,
    val unreadCount: Int,
    /** 本次读取时主站新生成的通知条数。 */
    val created: Int,
    /** 按原始行数计算，跳过客户端暂不支持的消息也不会截断后面的页。 */
    val nextOffset: Int? = null,
)

/**
 * 通知的本地持久化。
 *
 * [owner] 是账号标识，不同账号的数据互不可见。所有实现都必须按 [owner] 隔离，
 * 并且保留已经展示过的标记，避免同一任务重复提醒。
 */
interface NotificationStore {
    suspend fun list(owner: String): List<StudyNotification>
    suspend fun unreadCount(owner: String): Int

    /** 合并主站返回的列表，保留本地“已展示”标记。 */
    suspend fun merge(owner: String, items: List<StudyNotification>)

    /** 尚未向用户展示过的通知。 */
    suspend fun unshown(owner: String): List<StudyNotification>
    suspend fun markShown(owner: String, source: String, taskId: String)
    suspend fun markRead(owner: String, id: Long, readAt: String)
    suspend fun markAllRead(owner: String, readAt: String)
    suspend fun clear(owner: String)
}

/**
 * 刷课完成通知接口。
 *
 * 主站以任务记录的实际状态为准：只有状态为已完成的任务才会生成通知，
 * 暂停、取消、失败、进行中的任务都不会产生通知，客户端上报也不会绕过这个判断。
 */
class NotificationsApi(private val api: StudyApi, private val token: String) {

    suspend fun list(limit: Int = DEFAULT_LIMIT, offset: Int = 0): NotificationPage {
        val data = request("/notifications?limit=$limit&offset=$offset").optJSONObject("data")
            ?: invalidNotificationResponse()
        val rows = data.optJSONArray("items") ?: invalidNotificationResponse()
        val items = List(rows.length()) { index ->
            val row = rows.optJSONObject(index) ?: invalidNotificationResponse()
            readNotification(row)
        }.filter { it.source != null && it.taskId.isNotBlank() }
        return NotificationPage(
            items = items,
            unreadCount = data.optInt("unread_count", items.count(StudyNotification::unread)),
            created = data.optInt("created", 0),
            nextOffset = if (rows.length() == limit && limit > 0) offset + limit else null,
        )
    }

    /**
     * 上报某个任务已完成，用于补全主站记录里缺失的课程名。
     *
     * 主站会再核对一次任务实际状态，未完成的任务不会生成通知。
     */
    suspend fun report(
        source: DashboardTaskSource,
        taskId: String,
        courseName: String,
        courseId: String = "",
    ): Boolean {
        if (taskId.isBlank() || courseName.isBlank()) return false
        val body = JSONObject()
            .put("source", source.name)
            .put("task_id", taskId)
            .put("course_name", courseName.take(MAX_NAME_LENGTH))
            .put("course_id", courseId.take(MAX_COURSE_ID_LENGTH))
        val data = request("/notifications/report", "POST", body).optJSONObject("data")
        return data?.optBoolean("accepted", false) == true
    }

    suspend fun markRead(id: Long): Boolean {
        if (id <= 0) return false
        val data = request("/notifications/$id/read", "POST").optJSONObject("data")
        return data?.optBoolean("updated", false) == true
    }

    suspend fun markAllRead(): Boolean {
        request("/notifications/read-all", "POST")
        return true
    }

    /** 预留：接入第三方推送后，客户端拿到推送 token 时调用。 */
    suspend fun registerPushToken(provider: String, pushToken: String, device: String): Boolean {
        if (provider.isBlank() || pushToken.isBlank()) return false
        val body = JSONObject()
            .put("provider", provider.take(MAX_PROVIDER_LENGTH))
            .put("token", pushToken.take(MAX_TOKEN_LENGTH))
            .put("device", device.take(MAX_DEVICE_LENGTH))
        request("/notifications/push-token", "POST", body)
        return true
    }

    /** 预留：退出登录或推送失效时注销 token。 */
    suspend fun deletePushToken(provider: String, pushToken: String): Boolean {
        if (provider.isBlank() || pushToken.isBlank()) return false
        val body = JSONObject()
            .put("provider", provider.take(MAX_PROVIDER_LENGTH))
            .put("token", pushToken.take(MAX_TOKEN_LENGTH))
        request("/notifications/push-token", "DELETE", body)
        return true
    }

    private suspend fun request(path: String, method: String = "GET", body: JSONObject? = null): JSONObject {
        val response = api.nativeRequest(path = path, method = method, token = token, body = body) as? JSONObject
            ?: invalidNotificationResponse()
        if (response.opt("status") == false || response.opt("success") == false) {
            throw StudyApiException(ApiProblem.REJECTED)
        }
        return response
    }

    private fun readNotification(row: JSONObject): StudyNotification = StudyNotification(
        id = when (val id = row.opt("id")) {
            is Number -> id.toLong()
            is String -> id.toLongOrNull() ?: invalidNotificationResponse()
            else -> invalidNotificationResponse()
        },
        source = DashboardTaskSource.entries.firstOrNull { it.name == row.notificationText("source") },
        taskId = row.notificationText("task_id"),
        courseId = row.notificationText("course_id"),
        courseName = row.notificationText("course_name"),
        title = row.notificationText("title").ifBlank { DEFAULT_TITLE },
        body = row.notificationText("body"),
        completedAt = row.notificationText("completed_at"),
        readAt = row.notificationText("read_at"),
        createdAt = row.notificationText("created_at"),
    )

    private companion object {
        const val DEFAULT_LIMIT = 50
        const val DEFAULT_TITLE = "刷课任务已完成"
        const val MAX_NAME_LENGTH = 200
        const val MAX_COURSE_ID_LENGTH = 128
        const val MAX_PROVIDER_LENGTH = 32
        const val MAX_TOKEN_LENGTH = 512
        const val MAX_DEVICE_LENGTH = 128
    }
}

private fun JSONObject.notificationText(field: String): String = (opt(field) as? String).orEmpty()

private fun invalidNotificationResponse(): Nothing = throw StudyApiException(ApiProblem.INVALID_RESPONSE)
