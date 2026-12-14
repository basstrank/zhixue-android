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
 * Upgrades a real version 1 receipt database the way 0.1.13 wrote it.
 *
 * The migration must add the pending-attempt marker without losing the task id confirmed by the
 * previous release, and the migrated table must keep accepting reservations afterwards.
 */
@RunWith(AndroidJUnit4::class)
class DatabaseMigrationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val databaseName = "migration-${UUID.randomUUID()}.db"
    private val owner = "device-upgrade"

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
                arrayOf(owner, LearningPage.CHAOXING_COURSES.name, "81_104_207", "task-old"),
            )
            database.version = 1
        }
    }

    private fun openMigrated(): StudyDatabase =
        Room.databaseBuilder(context, StudyDatabase::class.java, databaseName)
            .addMigrations(*StudyDatabaseMigrations)
            .build()

    @Test
    fun keepsTheConfirmedTaskAndReportsNoPendingAttempt() = runBlocking {
        val database = openMigrated()
        try {
            val rows = database.receipts().list(owner)
            assertEquals(1, rows.size)
            assertEquals("task-old", rows.single().taskId)
            assertFalse(rows.single().pending)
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
            val page = LearningPage.CHAOXING_COURSES
            val course = "81_104_207"

            assertTrue(store.reserve(owner, page, course))
            val reserved = store.list(owner).single()
            assertEquals("task-old", reserved.taskId)
            assertTrue(reserved.pending)
            assertFalse(store.reserve(owner, page, course))

            store.confirm(owner, page, course, "task-new")
            val confirmed = store.list(owner).single()
            assertEquals("task-new", confirmed.taskId)
            assertFalse(confirmed.pending)
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }
}
