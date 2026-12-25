package asia.iceleo.study.database

import android.database.sqlite.SQLiteException
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.CourseReceipt
import asia.iceleo.study.data.DashboardTaskSource
import asia.iceleo.study.data.LearningPage
import asia.iceleo.study.data.NotificationStore
import asia.iceleo.study.data.ReceiptStore
import asia.iceleo.study.data.StudyApiException
import asia.iceleo.study.data.StudyNotification

/**
 * One locally remembered course task.
 *
 * [taskId] is the last task the server confirmed. [pending] marks a creation attempt whose
 * outcome is still unknown and must be reviewed by the user. Both are stored independently so a
 * failed attempt never erases the previously confirmed task.
 */
@Entity(tableName = "course_receipts", primaryKeys = ["owner", "page", "course"])
data class ReceiptRow(
    val owner: String,
    val page: String,
    val course: String,
    val taskId: String? = null,
    @ColumnInfo(defaultValue = "0") val pending: Boolean = false,
)

@Dao
abstract class ReceiptDao {
    @Query("SELECT * FROM course_receipts WHERE owner = :owner")
    abstract suspend fun list(owner: String): List<ReceiptRow>

    @Query("SELECT pending FROM course_receipts WHERE owner = :owner AND page = :page AND course = :course")
    protected abstract suspend fun pending(owner: String, page: String, course: String): Boolean?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insert(row: ReceiptRow): Long

    @Query("UPDATE course_receipts SET pending = 1 WHERE owner = :owner AND page = :page AND course = :course")
    protected abstract suspend fun markPending(owner: String, page: String, course: String)

    @Transaction
    open suspend fun reserve(row: ReceiptRow): Boolean {
        if (pending(row.owner, row.page, row.course) == true) return false
        // The reservation itself is the pending marker; a row inserted without it would let the
        // next submission send a duplicate request and would hide the attempt after a restart.
        if (insert(row.copy(pending = true)) == -1L) markPending(row.owner, row.page, row.course)
        return true
    }

    @Query("UPDATE course_receipts SET taskId = :taskId, pending = 0 WHERE owner = :owner AND page = :page AND course = :course")
    abstract suspend fun confirm(owner: String, page: String, course: String, taskId: String)

    @Query("DELETE FROM course_receipts WHERE owner = :owner AND page = :page AND course = :course AND taskId IS NULL")
    protected abstract suspend fun removeWithoutTask(owner: String, page: String, course: String)

    @Query("UPDATE course_receipts SET pending = 0 WHERE owner = :owner AND page = :page AND course = :course")
    protected abstract suspend fun releasePending(owner: String, page: String, course: String)

    @Transaction
    open suspend fun dismiss(owner: String, page: String, course: String) {
        removeWithoutTask(owner, page, course)
        releasePending(owner, page, course)
    }

    @Query("DELETE FROM course_receipts WHERE owner = :owner")
    abstract suspend fun clear(owner: String)
}

/**
 * One locally cached course-completion notification.
 *
 * The primary key is the account plus the task identity, so the same task can only ever produce one
 * notification on this device. [shown] records that the user has already been reminded, which keeps
 * repeated polls from notifying again.
 */
@Entity(
    tableName = "notifications",
    primaryKeys = ["owner", "source", "taskId"],
    indices = [Index(value = ["owner", "createdAt"], name = "index_notifications_owner")],
)
data class NotificationRow(
    val owner: String,
    val source: String,
    val taskId: String,
    val id: Long,
    val courseId: String,
    val courseName: String,
    val title: String,
    val body: String,
    val completedAt: String,
    val readAt: String,
    val createdAt: String,
    @ColumnInfo(defaultValue = "0") val shown: Boolean = false,
)

@Dao
abstract class NotificationDao {
    @Query("SELECT * FROM notifications WHERE owner = :owner ORDER BY createdAt DESC, id DESC")
    abstract suspend fun list(owner: String): List<NotificationRow>

    @Query("SELECT COUNT(*) FROM notifications WHERE owner = :owner AND readAt = ''")
    abstract suspend fun unreadCount(owner: String): Int

    @Query("SELECT * FROM notifications WHERE owner = :owner AND shown = 0 ORDER BY createdAt DESC, id DESC")
    abstract suspend fun unshown(owner: String): List<NotificationRow>

    @Query("SELECT id FROM notifications WHERE shown = 1 AND id IN (:ids)")
    protected abstract suspend fun shownIds(ids: List<Long>): List<Long>

    @Query("DELETE FROM notifications WHERE owner <> :owner AND id IN (:ids)")
    protected abstract suspend fun removeOldCopies(owner: String, ids: List<Long>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun insert(rows: List<NotificationRow>)

    @Query("UPDATE notifications SET shown = 1 WHERE owner = :owner AND source = :source AND taskId = :taskId")
    abstract suspend fun markShown(owner: String, source: String, taskId: String)

    @Query("UPDATE notifications SET readAt = :readAt WHERE owner = :owner AND id = :id")
    abstract suspend fun markRead(owner: String, id: Long, readAt: String)

    @Query("UPDATE notifications SET readAt = :readAt WHERE owner = :owner AND readAt = ''")
    abstract suspend fun markAllRead(owner: String, readAt: String)

    @Query("DELETE FROM notifications WHERE owner = :owner")
    abstract suspend fun clear(owner: String)

    /**
     * Only an authenticated page can transfer the shown flag across sessions. The server id is
     * the global primary key. Never import content from an old login or use a mutable email as owner.
     */
    @Transaction
    open suspend fun merge(owner: String, rows: List<NotificationRow>) {
        rows.chunked(500).forEach { batch ->
            val ids = batch.map(NotificationRow::id)
            val shown = shownIds(ids).toSet()
            removeOldCopies(owner, ids)
            insert(batch.map { it.copy(owner = owner, shown = it.id in shown) })
        }
    }
}

@Database(entities = [ReceiptRow::class, NotificationRow::class], version = 3)
abstract class StudyDatabase : RoomDatabase() {
    abstract fun receipts(): ReceiptDao
    abstract fun notifications(): NotificationDao
}

/**
 * Adds the pending-attempt marker while keeping every previously confirmed task id.
 *
 * A version 1 row without a task id recorded an attempt whose outcome was never confirmed, so it is
 * backfilled as pending; leaving it at the default would let the same course be submitted again.
 */
val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE course_receipts ADD COLUMN pending INTEGER NOT NULL DEFAULT 0")
        db.execSQL("UPDATE course_receipts SET pending = 1 WHERE taskId IS NULL")
    }
}

/** Adds the local notification cache; existing receipts are untouched. */
val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS notifications (" +
                "owner TEXT NOT NULL, source TEXT NOT NULL, taskId TEXT NOT NULL, " +
                "id INTEGER NOT NULL, courseId TEXT NOT NULL, courseName TEXT NOT NULL, " +
                "title TEXT NOT NULL, body TEXT NOT NULL, completedAt TEXT NOT NULL, " +
                "readAt TEXT NOT NULL, createdAt TEXT NOT NULL, shown INTEGER NOT NULL DEFAULT 0, " +
                "PRIMARY KEY(owner, source, taskId))",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS index_notifications_owner ON notifications (owner, createdAt)",
        )
    }
}

val StudyDatabaseMigrations = arrayOf(MIGRATION_1_2, MIGRATION_2_3)

class RoomReceiptStore(private val dao: ReceiptDao) : ReceiptStore {
    override suspend fun list(owner: String): List<CourseReceipt> = access {
        dao.list(owner).mapNotNull { row ->
            val page = LearningPage.entries.firstOrNull { it.name == row.page && !it.attendance }
            page?.let { CourseReceipt(it, row.course, row.taskId, row.pending) }
        }
    }

    override suspend fun reserve(owner: String, page: LearningPage, course: String) = access {
        dao.reserve(ReceiptRow(owner, page.name, course, pending = true))
    }

    override suspend fun confirm(owner: String, page: LearningPage, course: String, taskId: String) = access {
        dao.confirm(owner, page.name, course, taskId)
    }

    override suspend fun dismiss(owner: String, page: LearningPage, course: String) = access {
        dao.dismiss(owner, page.name, course)
    }

    override suspend fun clear(owner: String) = access { dao.clear(owner) }

    private suspend fun <T> access(operation: suspend () -> T): T = try {
        operation()
    } catch (_: SQLiteException) {
        throw StudyApiException(ApiProblem.RECEIPT_STORAGE)
    }
}

/**
 * Room-backed notification cache.
 *
 * Rows are scoped by [owner] so two accounts on the same device never see each other's messages.
 * Storage failures are reported as [ApiProblem.RECEIPT_STORAGE] so the caller can keep showing the
 * server list instead of failing the whole refresh.
 */
class RoomNotificationStore(private val dao: NotificationDao) : NotificationStore {
    override suspend fun list(owner: String): List<StudyNotification> = access {
        dao.list(owner).map(NotificationRow::toNotification)
    }

    override suspend fun unreadCount(owner: String): Int = access { dao.unreadCount(owner) }

    override suspend fun merge(owner: String, items: List<StudyNotification>) = access {
        dao.merge(owner, items.map { it.toRow(owner) })
    }

    override suspend fun unshown(owner: String): List<StudyNotification> = access {
        dao.unshown(owner).map(NotificationRow::toNotification)
    }

    override suspend fun markShown(owner: String, source: String, taskId: String) = access {
        dao.markShown(owner, source, taskId)
    }

    override suspend fun markRead(owner: String, id: Long, readAt: String) = access {
        dao.markRead(owner, id, readAt)
    }

    override suspend fun markAllRead(owner: String, readAt: String) = access {
        dao.markAllRead(owner, readAt)
    }

    override suspend fun clear(owner: String) = access { dao.clear(owner) }

    private suspend fun <T> access(operation: suspend () -> T): T = try {
        operation()
    } catch (_: SQLiteException) {
        throw StudyApiException(ApiProblem.RECEIPT_STORAGE)
    }
}

private fun StudyNotification.toRow(owner: String) = NotificationRow(
    owner = owner,
    source = source?.name.orEmpty(),
    taskId = taskId,
    id = id,
    courseId = courseId,
    courseName = courseName,
    title = title,
    body = body,
    completedAt = completedAt,
    readAt = readAt,
    createdAt = createdAt,
)

private fun NotificationRow.toNotification() = StudyNotification(
    id = id,
    source = DashboardTaskSource.entries.firstOrNull { it.name == source },
    taskId = taskId,
    courseId = courseId,
    courseName = courseName,
    title = title,
    body = body,
    completedAt = completedAt,
    readAt = readAt,
    createdAt = createdAt,
)
