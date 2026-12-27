package asia.iceleo.study.data

import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OfflineCourseCacheTest {
    @get:Rule val folder = TemporaryFolder()

    private val keys = LocalKeys()
    private val session = StudySession("fixture-study-token", "fixture-platform-token")
    private var now = 1_786_000_000_000L

    @Test
    fun reloadsEachPlatformWithItsCourseMetadataAndOrdering() = runBlocking {
        val catalogs = mapOf(
            LearningPlatform.CHAOXING to listOf(
                CourseEntry("计算机基础", "12_34_5", "本学期", "一班", "陈老师",
                    deadline = java.time.LocalDate.of(2028, 3, 1), completed = false),
                CourseEntry("课程简介", null),
            ),
            LearningPlatform.ZHIHUISHU to listOf(CourseEntry("大学英语", "course-id", "春季学期")),
            LearningPlatform.ICVE to listOf(
                CourseEntry(
                    "电工基础",
                    "course_id=2&course_info_id=3&class_id=a%2Bb&course_type=SPOC",
                    icveCourse = IcveCourse("2", "3", "a+b", "SPOC"),
                ),
            ),
        )
        val cache = openCache()
        catalogs.forEach { (platform, entries) -> assertTrue(cache.save(session, platform, entries)) }

        val restarted = openCache()
        val restoredSession = StudySession(session.accessToken, session.platformToken)
        catalogs.forEach { (platform, entries) ->
            assertEquals(CachedCourseList(entries, now), restarted.load(restoredSession, platform))
        }
    }

    @Test
    fun rejectsOtherSessionsWithoutRemovingTheOwnerSnapshot() = runBlocking {
        val platform = LearningPlatform.CHAOXING
        val courses = listOf(CourseEntry("计算机基础", "12_34_5"))
        assertTrue(openCache().save(session, platform, courses))

        val different = StudySession("different-study-token", session.platformToken)
        assertNull(openCache().load(different, platform))
        assertEquals(courses, openCache().load(session, platform)?.entries)
    }

    @Test
    fun anEmptySuccessfulResponseReplacesTheOldSnapshot() = runBlocking {
        val platform = LearningPlatform.ICVE
        assertTrue(openCache().save(session, platform, listOf(CourseEntry("电工基础", null))))
        now += 1_000
        assertTrue(openCache().save(session, platform, emptyList()))

        assertEquals(CachedCourseList(emptyList(), now), openCache().load(session, platform))
    }

    @Test
    fun servesARecentSnapshotAndExpiresItAtSevenDays() = runBlocking {
        val platform = LearningPlatform.ZHIHUISHU
        val courses = listOf(CourseEntry("大学英语", "course-id"))
        assertTrue(openCache().save(session, platform, courses))

        now += 7 * 24 * 60 * 60 * 1000L - 1
        assertEquals(courses, openCache().load(session, platform)?.entries)
        now += 1
        assertNull(openCache().load(session, platform))
    }

    @Test
    fun clockRollbackMakesAFutureSnapshotIneligible() = runBlocking {
        val platform = LearningPlatform.ZHIHUISHU
        assertTrue(openCache().save(session, platform, emptyList()))

        now -= 1_000
        assertNull(openCache().load(session, platform))
    }

    @Test
    fun aDamagedSnapshotIsACacheMiss() = runBlocking {
        val platform = LearningPlatform.CHAOXING
        val courses = listOf(CourseEntry("计算机基础", "12_34_5"))
        assertTrue(openCache().save(session, platform, courses))
        val file = checkNotNull(folder.root.listFiles()).single()
        val damaged = file.readBytes()
        damaged[damaged.lastIndex] = (damaged.last().toInt() xor 1).toByte()
        file.writeBytes(damaged)

        assertNull(openCache().load(session, platform))
    }

    @Test
    fun anOversizedSavePreservesThePreviousSnapshot() = runBlocking {
        val platform = LearningPlatform.CHAOXING
        val courses = listOf(CourseEntry("计算机基础", "12_34_5"))
        assertTrue(openCache().save(session, platform, courses))

        assertFalse(openCache().save(session, platform, listOf(CourseEntry("x".repeat(600_000), null))))
        assertEquals(courses, openCache().load(session, platform)?.entries)
    }

    @Test
    fun clearRemovesSnapshotsAndRevokesTheirEncryptionKeys() = runBlocking {
        val cache = openCache()
        val other = LearningPlatform.ZHIHUISHU
        val platform = LearningPlatform.ICVE
        val courses = listOf(CourseEntry("示例课程", null))
        assertTrue(cache.save(session, platform, courses))
        val removed = checkNotNull(folder.root.listFiles()).single()
        val savedCiphertext = removed.readBytes()
        assertTrue(cache.save(session, other, courses))

        assertTrue(cache.clear(platform))
        assertFalse(removed.exists())
        assertEquals(courses, openCache().load(session, other)?.entries)
        removed.writeBytes(savedCiphertext)
        assertNull(openCache().load(session, platform))

        assertTrue(cache.clear())
        assertEquals(emptyList<File>(), checkNotNull(folder.root.listFiles()).toList())
        assertNull(openCache().load(session, other))
    }

    private fun openCache() = EncryptedOfflineCourseCache(folder.root, keys) { now }

    private class LocalKeys : EncryptedOfflineCourseCache.Keys {
        private val keys = mutableMapOf<LearningPlatform, SecretKey>()

        override fun find(platform: LearningPlatform): SecretKey? = keys[platform]

        override fun create(platform: LearningPlatform): SecretKey =
            KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also { keys[platform] = it }

        override fun delete(platform: LearningPlatform) {
            keys.remove(platform)
        }
    }
}
