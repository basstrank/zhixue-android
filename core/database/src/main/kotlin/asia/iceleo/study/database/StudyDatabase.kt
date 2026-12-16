package asia.iceleo.study.database

import android.database.sqlite.SQLiteException
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.CourseReceipt
import asia.iceleo.study.data.LearningPage
import asia.iceleo.study.data.ReceiptStore
import asia.iceleo.study.data.StudyApiException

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

@Database(entities = [ReceiptRow::class], version = 2)
abstract class StudyDatabase : RoomDatabase() {
    abstract fun receipts(): ReceiptDao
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

val StudyDatabaseMigrations = arrayOf(MIGRATION_1_2)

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
