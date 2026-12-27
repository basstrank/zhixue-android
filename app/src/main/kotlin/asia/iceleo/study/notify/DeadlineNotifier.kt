package asia.iceleo.study.notify

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import asia.iceleo.study.MainActivity
import asia.iceleo.study.R

internal const val DEADLINE_OWNER = "deadline_owner"

internal class DeadlineNotifier(private val context: Context) : DeadlineSender {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val channel = "course_deadlines"

    override fun post(owner: String, schedule: CourseSchedule): Boolean {
        val service = manager ?: return false
        if (!service.areNotificationsEnabled()) return false
        service.createNotificationChannel(
            NotificationChannel(channel, "课程截止提醒", NotificationManager.IMPORTANCE_DEFAULT),
        )
        if (service.getNotificationChannel(channel)?.importance == NotificationManager.IMPORTANCE_NONE) return false
        val intent = Intent(context, MainActivity::class.java)
            .setAction(DEADLINE_OWNER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(DEADLINE_OWNER, owner)
        val open = PendingIntent.getActivity(context, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val body = "${schedule.platform.label} · ${schedule.course.title} · ${schedule.date} 截止"
        val notification = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_course_notification)
            .setContentTitle("课程还有 ${schedule.days} 天截止")
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        return try {
            service.notify(schedule.id, 0, notification)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    override fun cancel(id: String) {
        manager?.cancel(id, 0)
    }

    override fun clear() {
        manager?.activeNotifications?.filter { it.notification.channelId == channel }?.forEach {
            manager.cancel(it.tag, it.id)
        }
    }
}
