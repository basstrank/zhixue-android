package asia.iceleo.study.notify

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import asia.iceleo.study.MainActivity
import asia.iceleo.study.R
import asia.iceleo.study.data.DashboardTaskSource
import asia.iceleo.study.data.StudyNotification

/** 通知点击后要跳转到的刷课任务。 */
data class NotificationTarget(
    val id: Long,
    val source: DashboardTaskSource,
    val taskId: String,
    val sessionId: String,
) {
    companion object {
        fun from(intent: Intent?): NotificationTarget? {
            val extras = intent?.extras ?: return null
            val taskId = extras.getString(EXTRA_TASK_ID)?.takeIf(String::isNotBlank) ?: return null
            val source = DashboardTaskSource.entries.firstOrNull {
                it.name == extras.getString(EXTRA_SOURCE)
            } ?: return null
            val sessionId = extras.getString(EXTRA_SESSION_ID)?.takeIf(String::isNotBlank) ?: return null
            val id = extras.getLong(EXTRA_NOTIFICATION_ID, 0L).takeIf { it > 0 } ?: return null
            return NotificationTarget(id, source, taskId, sessionId)
        }
    }
}

internal const val EXTRA_NOTIFICATION_ID = "notification_id"
internal const val EXTRA_SOURCE = "notification_source"
internal const val EXTRA_TASK_ID = "notification_task_id"
internal const val EXTRA_SESSION_ID = "notification_session_id"

/**
 * 系统通知的最小接口，便于在测试里替换。
 */
interface SystemNotificationSender {
    fun canPost(): Boolean
    fun needsPermissionRequest(): Boolean
    fun post(notification: StudyNotification, sessionId: String): Boolean
    fun clear()
}

/**
 * 系统通知。
 *
 * 前台提醒走应用内横幅，这里只负责 App 在后台或已关闭时的系统通知，
 * 以及通知权限的状态检测。
 */
class SystemNotifier(private val context: Context) : SystemNotificationSender {

    override fun canPost(): Boolean = canPostInternal()

    override fun needsPermissionRequest(): Boolean = needsPermissionInternal()

    fun ensureChannel() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "刷课完成提醒", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "刷课任务全部完成时提醒你查看学习详情。"
            },
        )
    }

    /** 系统通知是否可用：权限已授予且用户没有在系统设置里关闭通知。 */
    private fun canPostInternal(): Boolean {
        val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        return granted && NotificationManagerCompat.from(context).areNotificationsEnabled() &&
            manager.getNotificationChannel(CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    /** 用户是否还没给通知权限，用来决定要不要申请。 */
    private fun needsPermissionInternal(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED

    /**
     * 发送一条系统通知。
     *
     * 没有权限时直接返回，应用内消息中心仍然可以看到这条通知。
     */
    override fun post(notification: StudyNotification, sessionId: String): Boolean {
        val source = notification.source ?: return false
        if (!canPost()) return false
        ensureChannel()
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_NOTIFICATION_ID, notification.id)
            putExtra(EXTRA_SOURCE, source.name)
            putExtra(EXTRA_TASK_ID, notification.taskId)
            putExtra(EXTRA_SESSION_ID, sessionId)
        }
        val pending = PendingIntent.getActivity(
            context,
            notification.id.toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val built = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_course_notification)
            .setContentTitle(notification.title)
            .setContentText(notification.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(notification.body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pending)
            .build()
        return try {
            NotificationManagerCompat.from(context).notify(notification.id.toInt(), built)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    override fun clear() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.activeNotifications.filter { it.notification.channelId == CHANNEL_ID }.forEach {
            manager.cancel(it.tag, it.id)
        }
    }

    private companion object {
        const val CHANNEL_ID = "course_task_completed"
    }
}
