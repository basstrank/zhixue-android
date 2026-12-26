package asia.iceleo.study.ui

import asia.iceleo.study.data.StudyNotification

/** 消息中心与未读角标使用的状态。 */
internal data class NotificationState(
    val items: List<StudyNotification> = emptyList(),
    val replies: List<InboxMessage> = emptyList(),
    val repliesLoading: Boolean = false,
    val repliesError: String? = null,
    val unreadCount: Int = 0,
    /** 需要立刻在应用内提醒的一条通知。 */
    val banner: StudyNotification? = null,
    val loading: Boolean = false,
    val error: String? = null,
    /** 系统通知是否可用；不可用时仍然可以在应用内查看消息。 */
    val systemNotificationsEnabled: Boolean = true,
    /** 是否还需要向用户申请通知权限。 */
    val needsPermission: Boolean = false,
)
