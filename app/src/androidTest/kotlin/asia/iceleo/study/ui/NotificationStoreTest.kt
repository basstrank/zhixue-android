package asia.iceleo.study.ui

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import asia.iceleo.study.data.DashboardTaskSource
import asia.iceleo.study.data.StudyNotification
import asia.iceleo.study.database.RoomNotificationStore
import asia.iceleo.study.database.StudyDatabase
import asia.iceleo.study.database.StudyDatabaseMigrations
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 本地通知存储：同一任务只保留一条、按账号隔离、已展示标记不会丢。 */
@RunWith(AndroidJUnit4::class)
class NotificationStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val databaseName = "notifications-${UUID.randomUUID()}.db"
    private val owner = "user@example.com"
    private val other = "other@example.com"

    private fun open(): StudyDatabase = Room.databaseBuilder(context, StudyDatabase::class.java, databaseName)
        .addMigrations(*StudyDatabaseMigrations)
        .build()

    @After
    fun cleanUp() {
        context.deleteDatabase(databaseName)
    }

    @Test
    fun keepsOneRowPerTaskAndNeverRemindsTwice() = runBlocking {
        val database = open()
        try {
            val store = RoomNotificationStore(database.notifications())
            store.merge(owner, listOf(notification(1, "task-1", "高等数学")))

            assertEquals(1, store.list(owner).size)
            assertEquals(listOf("task-1"), store.unshown(owner).map { it.taskId })

            store.markShown(owner, DashboardTaskSource.CHAOXING.name, "task-1")
            assertTrue(store.unshown(owner).isEmpty())

            // 主站再次返回同一任务时不会覆盖已展示标记，也不会产生第二条记录。
            store.merge(owner, listOf(notification(1, "task-1", "高等数学")))
            assertEquals(1, store.list(owner).size)
            assertTrue(store.unshown(owner).isEmpty())
        } finally {
            database.close()
        }
    }

    @Test
    fun newLoginOnlyInheritsShownFlagAfterServerConfirmsTheSameNotification() = runBlocking {
        val database = open()
        try {
            val store = RoomNotificationStore(database.notifications())
            val original = notification(1, "task", "我的课程")
            store.merge("old-session", listOf(original))
            store.markShown("old-session", DashboardTaskSource.CHAOXING.name, "task")
            assertTrue(store.list("new-session").isEmpty())
            val otherAccount = notification(2, "task", "别人的课程")
            store.merge("other-session", listOf(otherAccount))
            assertEquals(listOf(otherAccount), store.unshown("other-session"))
            store.merge("new-session", listOf(original))
            assertEquals(listOf(original), store.list("new-session"))
            assertTrue(store.unshown("new-session").isEmpty())
        } finally {
            database.close()
        }
    }

    @Test
    fun notificationsOfTwoAccountsNeverMix() = runBlocking {
        val database = open()
        try {
            val store = RoomNotificationStore(database.notifications())
            store.merge(owner, listOf(notification(1, "task-1", "我的课程")))
            store.merge(other, listOf(notification(2, "task-2", "别人的课程")))

            assertEquals(listOf("我的课程"), store.list(owner).map { it.courseName })
            assertEquals(listOf("别人的课程"), store.list(other).map { it.courseName })
            assertEquals(1, store.unreadCount(owner))
            assertEquals(1, store.unreadCount(other))
        } finally {
            database.close()
        }
    }

    @Test
    fun unreadReadAndReadAllStayInSync() = runBlocking {
        val database = open()
        try {
            val store = RoomNotificationStore(database.notifications())
            store.merge(
                owner,
                listOf(
                    notification(1, "task-1", "课程一"),
                    notification(2, "task-2", "课程二"),
                    notification(3, "task-3", "课程三"),
                ),
            )
            assertEquals(3, store.unreadCount(owner))

            store.markRead(owner, 1L, "2026-12-25T11:00:00+00:00")
            assertEquals(2, store.unreadCount(owner))
            assertFalse(store.list(owner).first { it.id == 1L }.unread)

            store.markAllRead(owner, "2026-12-25T12:00:00+00:00")
            assertEquals(0, store.unreadCount(owner))
        } finally {
            database.close()
        }
    }

    private fun notification(id: Long, taskId: String, courseName: String) = StudyNotification(
        id = id,
        source = DashboardTaskSource.CHAOXING,
        taskId = taskId,
        courseId = "81_104",
        courseName = courseName,
        title = "刷课任务已完成",
        body = "您的《$courseName》已全部学习完成，点击查看学习详情。",
        completedAt = "2026-12-25T10:00:00+00:00",
        readAt = "",
        createdAt = "2026-12-25T10:00:01+00:00",
    )
}
