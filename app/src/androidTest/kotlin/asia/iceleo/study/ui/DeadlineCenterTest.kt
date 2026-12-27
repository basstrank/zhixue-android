package asia.iceleo.study.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import asia.iceleo.study.data.CourseEntry
import asia.iceleo.study.data.LearningPlatform
import asia.iceleo.study.data.StudyApi
import asia.iceleo.study.data.courseZone
import asia.iceleo.study.notify.CourseSchedule
import asia.iceleo.study.notify.DeadlineCenter
import asia.iceleo.study.notify.DeadlineSender
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeadlineCenterTest {
    private val prefs = InstrumentationRegistry.getInstrumentation().targetContext
        .getSharedPreferences("deadline-test-fixture", 0).also { it.edit().clear().commit() }
    private val end = LocalDate.of(2028, 3, 1)
    private var day = end.minusDays(7)
    private val clock = object : Clock() {
        override fun instant() = day.atStartOfDay(courseZone).toInstant()
        override fun getZone() = courseZone
        override fun withZone(zone: ZoneId) = Clock.fixed(instant(), zone)
    }
    private val platform = LearningPlatform.CHAOXING
    private val course = CourseEntry("同名课程", "k", deadline = end)
    private val posts = mutableListOf<String>()
    private val cancelled = mutableListOf<String>()
    private var permitted = true
    private val sender = object : DeadlineSender {
        override fun post(owner: String, schedule: CourseSchedule): Boolean {
            if (!permitted) return false
            posts += requireNotNull(schedule.event)
            return true
        }
        override fun cancel(id: String) { cancelled += id }
        override fun clear() = Unit
    }
    private fun center() = DeadlineCenter(prefs, StudyApi(), sender, clock).also { it.activate("fixture") }
    private val subject = center()

    @After fun clean() { prefs.edit().clear().commit() }

    @Test fun milestonesOnlyOnceAcrossRestartsAndConcurrentChecks() = runBlocking {
        for (days in 8 downTo -1) {
            day = end.minusDays(days.toLong())
            subject.rollover("fixture")
            subject.catalog("fixture", platform, listOf(course, course))
            val due = days in listOf(7, 3, 1)
            val deliveries = List(6) { async { subject.deliver("fixture", true) { true } } }.awaitAll().flatten()
            assertEquals(if (due) 1 else 0, deliveries.size)
            assertTrue(subject.deliver("fixture", false) { true }.isEmpty())
            val restarted = center()
            restarted.catalog("fixture", platform, listOf(course))
            assertTrue(restarted.deliver("fixture", true) { true }.isEmpty())
        }
        assertEquals(3, posts.size)
        assertEquals(3, posts.distinct().size)
    }

    @Test fun restartWithdrawsObsoleteNotificationsAndRejectsStaleWorkers() = runBlocking {
        subject.catalog("fixture", platform, listOf(course, course.copy(detailKey = "another")))
        val posted = subject.deliver("fixture", true) { true }
        assertEquals(2, posted.size)
        val restarted = DeadlineCenter(prefs, StudyApi(), sender, clock)
        assertFalse(restarted.resumeBackground("old"))
        assertTrue(restarted.resumeBackground("fixture"))
        restarted.catalog("fixture", platform, listOf(course.copy(completed = true)))
        assertEquals(posted.map { it.id }.toSet(), cancelled.toSet())
        assertTrue(restarted.book.value.reminders.isEmpty())
        restarted.clear("fixture")
        assertFalse(restarted.resumeBackground("fixture"))
    }

    @Test fun revisedDatesRetireOldRemindersAndCompletionStopsDelivery() = runBlocking {
        subject.catalog("fixture", platform, listOf(course))
        val first = subject.deliver("fixture", true) { true }.single()
        val changed = course.copy(deadline = day.plusDays(3))
        subject.catalog("fixture", platform, listOf(changed))
        assertTrue(first.id in cancelled)
        val second = subject.deliver("fixture", true) { true }.single()
        assertNotEquals(first.event, second.event)
        assertEquals(3L, second.days)
        day = end.minusDays(3)
        subject.rollover("fixture")
        assertTrue(subject.deliver("fixture", true) { true }.isEmpty())
        subject.catalog("fixture", platform, listOf(course.copy(completed = true)))
        assertTrue(subject.book.value.upcoming.isEmpty())
        assertTrue(subject.deliver("fixture", true) { true }.isEmpty())
        assertEquals(2, posts.size)
    }

    @Test fun manualEditsPersistAndPlatformDateReplacesFallback() = runBlocking {
        val undated = course.copy(deadline = null)
        subject.catalog("fixture", platform, listOf(undated))
        assertTrue(subject.book.value.upcoming.isEmpty())
        subject.edit("fixture", platform, "k", end, false)
        val restored = center()
        restored.catalog("fixture", platform, listOf(undated))
        assertEquals(end, restored.book.value.reminders.single().date)
        restored.edit("fixture", platform, "k", end, true)
        assertTrue(restored.deliver("fixture", true) { true }.isEmpty())
        restored.edit("fixture", platform, "k", day.plusDays(1), false)
        assertEquals(1L, restored.deliver("fixture", true) { true }.single().days)
        restored.catalog("fixture", platform, listOf(course))
        assertEquals(end, restored.book.value.upcoming.single().date)
        restored.catalog("fixture", platform, listOf(undated))
        assertTrue(restored.book.value.upcoming.isEmpty())
        restored.edit("fixture", platform, "k", end, false)
        restored.edit("fixture", platform, "k", null, false)
        assertTrue(restored.book.value.upcoming.isEmpty())
    }

    @Test fun permissionsPlatformIdentitySessionAndLessonCompletion() = runBlocking {
        subject.catalog("fixture", platform, listOf(course, course.copy(detailKey = "another")))
        subject.catalog("fixture", LearningPlatform.ICVE, listOf(course))
        assertEquals(3, subject.book.value.messages().map { it.key }.distinct().size)
        subject.lessons("fixture", platform, "k", true)
        assertEquals(2, subject.book.value.reminders.size)
        permitted = false
        assertTrue(subject.deliver("fixture", true) { true }.isEmpty())
        assertTrue(subject.deliver("fixture", false) { false }.isEmpty())
        assertEquals(2, subject.deliver("fixture", false) { true }.size)
        permitted = true
        assertTrue(subject.deliver("fixture", true) { true }.isEmpty())
        subject.clear("fixture")
        subject.activate("other")
        subject.catalog("fixture", platform, listOf(course))
        assertTrue(subject.book.value.upcoming.isEmpty())
        subject.catalog("other", platform, listOf(course))
        assertEquals(1, subject.deliver("other", true) { true }.size)
        assertTrue(prefs.all.keys.none { "同名课程" in it })
    }
}
