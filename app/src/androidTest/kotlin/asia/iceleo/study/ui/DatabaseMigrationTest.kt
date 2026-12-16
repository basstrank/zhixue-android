package asia.iceleo.study.ui

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import asia.iceleo.study.data.LearningPage
import asia.iceleo.study.database.RoomReceiptStore
import asia.iceleo.study.database.StudyDatabase
import asia.iceleo.study.database.StudyDatabaseMigrations
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Upgrades a real version 1 receipt database the way 0.1.13 and the v1 development builds wrote it.
 *
 * Version 1 stored no pending marker, so a row without a task id recorded an attempt whose outcome
 * was never confirmed; the migration must mark it pending instead of leaving it open for a new
 * submission. Rows with a task id stay confirmed and openable.
 */
@RunWith(AndroidJUnit4::class)
class DatabaseMigrationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val databaseName = "migration-${UUID.randomUUID()}.db"
    private val owner = "device-upgrade"
    private val page = LearningPage.CHAOXING_COURSES
    private val confirmedCourse = "81_104_207"
    private val pendingCourse = "84_105_222"

    @Before
    fun writeVersionOneDatabase() {
        val file = context.getDatabasePath(databaseName)
        file.parentFile?.mkdirs()
        check(!file.exists() || file.delete())
        SQLiteDatabase.openOrCreateDatabase(file, null).use { database ->
            database.execSQL(
                "CREATE TABLE IF NOT EXISTS course_receipts (" +
                    "owner TEXT NOT NULL, page TEXT NOT NULL, course TEXT NOT NULL, " +
                    "taskId TEXT, PRIMARY KEY(owner, page, course))",
            )
            database.execSQL("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
            database.execSQL(
                "INSERT OR REPLACE INTO room_master_table (id, identity_hash) VALUES(42, ?)",
                arrayOf("885f9ea50cf73846624f56ba5da004d6"),
            )
            database.execSQL(
                "INSERT INTO course_receipts (owner, page, course, taskId) VALUES(?, ?, ?, ?)",
                arrayOf(owner, page.name, confirmedCourse, "task-old"),
            )
            database.execSQL(
                "INSERT INTO course_receipts (owner, page, course, taskId) VALUES(?, ?, ?, NULL)",
                arrayOf(owner, page.name, pendingCourse),
            )
            database.version = 1
        }
    }

    private fun openMigrated(): StudyDatabase =
        Room.databaseBuilder(context, StudyDatabase::class.java, databaseName)
            .addMigrations(*StudyDatabaseMigrations)
            .build()

    @Test
    fun keepsTheConfirmedTaskAndBackfillsTheNullAttemptAsPending() = runBlocking {
        val database = openMigrated()
        try {
            val rows = database.receipts().list(owner).associateBy { it.course }
            assertEquals(2, rows.size)
            val confirmed = rows.getValue(confirmedCourse)
            assertEquals("task-old", confirmed.taskId)
            assertFalse("A v1 row with a task id must stay confirmed", confirmed.pending)

            val unconfirmed = rows.getValue(pendingCourse)
            assertEquals(null, unconfirmed.taskId)
            assertTrue("A v1 row without a task id must be marked pending", unconfirmed.pending)
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun theMigratedNullAttemptCannotBeReservedAgain() = runBlocking {
        val database = openMigrated()
        try {
            val store = RoomReceiptStore(database.receipts())
            assertFalse(
                "A pending v1 attempt must block another submission",
                store.reserve(owner, page, pendingCourse),
            )
            assertTrue(store.reserve(owner, page, confirmedCourse))
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun migratedTableKeepsAcceptingReservationsAndConfirmations() = runBlocking {
        val database = openMigrated()
        try {
            val store = RoomReceiptStore(database.receipts())

            assertTrue(store.reserve(owner, page, confirmedCourse))
            val reserved = store.list(owner).single { it.course == confirmedCourse }
            assertEquals("task-old", reserved.taskId)
            assertTrue(reserved.pending)
            assertFalse(store.reserve(owner, page, confirmedCourse))

            store.confirm(owner, page, confirmedCourse, "task-new")
            val confirmed = store.list(owner).single { it.course == confirmedCourse }
            assertEquals("task-new", confirmed.taskId)
            assertFalse(confirmed.pending)
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }
}
