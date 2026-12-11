package asia.iceleo.study.ui

import android.content.ContextWrapper
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import asia.iceleo.study.data.CourseEntry
import asia.iceleo.study.data.EncryptedOfflineCourseCache
import asia.iceleo.study.data.EncryptedStudySessionStore
import asia.iceleo.study.data.LearningPlatform
import asia.iceleo.study.data.SavedStudySession
import asia.iceleo.study.data.StudyApi
import asia.iceleo.study.data.StudySession
import java.io.File
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SessionPersistenceTest {
    @Test
    fun aStaleSessionFileCannotRestoreTheAccountAfterSignOut() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "fixture-invalidated-session"
        val store = EncryptedStudySessionStore(context, name)
        val path = File(context.noBackupFilesDir, name)
        try {
            assertTrue(store.save(SavedStudySession("fixture@example.com", StudySession("old-token", null))))
            val stale = path.readBytes()
            assertTrue(store.clear())
            path.writeBytes(stale)

            val reopened = EncryptedStudySessionStore(context, name)
            assertNull(reopened.load())
            assertTrue(reopened.save(SavedStudySession("fixture@example.com", StudySession("new-token", null))))
            assertEquals("new-token", reopened.load()?.session?.accessToken)
        } finally {
            store.clear()
        }
        Unit
    }

    @Test
    fun restoresEncryptedSessionAndOfflineCoursesAndClearsBothOnSignOut() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val name = "fixture-study-session"
        val store = EncryptedStudySessionStore(context, name)
        val owner = object : ViewModelStoreOwner {
            override val viewModelStore = ViewModelStore()
        }
        val session = StudySession("fixture-access-token", "fixture-platform-token")
        val email = "fixture@example.com"
        val cacheDirectory = File(context.noBackupFilesDir, "fixture-offline-courses").apply { mkdirs() }
        val cacheContext = object : ContextWrapper(context) {
            override fun getNoBackupFilesDir(): File = cacheDirectory
            override fun getPackageName(): String = context.packageName + ".fixture_courses"
        }
        val cache = EncryptedOfflineCourseCache(cacheContext)
        val platform = LearningPlatform.CHAOXING
        val savedCourses = listOf(CourseEntry("离线缓存测试课", "fixture-course"))
        try {
            assertTrue(store.save(SavedStudySession(email, session)))
            assertTrue(cache.save(session, platform, savedCourses))
            assertNull(cache.load(StudySession("other-fixture-session", null), platform))
            val encrypted = File(context.noBackupFilesDir, name).readText()
            assertFalse(encrypted.contains(email))
            assertFalse(encrypted.contains(session.accessToken))
            assertFalse(encrypted.contains(checkNotNull(session.platformToken)))

            lateinit var model: StudyViewModel
            instrumentation.runOnMainSync {
                val factory = viewModelFactory {
                    initializer {
                        StudyViewModel(
                            EncryptedStudySessionStore(context, name),
                            StudyApi("https://127.0.0.1:1/api/v1", networkAvailable = { false }),
                            EncryptedOfflineCourseCache(cacheContext),
                        )
                    }
                }
                model = ViewModelProvider(owner, factory)[StudyViewModel::class.java]
            }
            val restored = withTimeout(5_000) { model.state.filterIsInstance<SessionState.SignedIn>().first() }
            assertEquals(email, restored.email)
            assertEquals(session.accessToken, restored.session.accessToken)
            assertEquals(session.platformToken, restored.session.platformToken)

            instrumentation.runOnMainSync { model.loadCourses(platform) }
            val offline = withTimeout(5_000) {
                model.state.filterIsInstance<SessionState.SignedIn>().first {
                    it.learning.catalog(platform) is LoadState.Ready
                }
            }
            assertEquals(LoadState.Ready(savedCourses), offline.learning.catalog(platform))
            assertTrue(platform in offline.learning.cachedCatalogs)

            instrumentation.runOnMainSync { model.signOut() }
            withTimeout(5_000) { model.state.filterIsInstance<SessionState.SignedOut>().first() }
            assertNull(EncryptedStudySessionStore(context, name).load())
            assertNull(EncryptedOfflineCourseCache(cacheContext).load(session, platform))
        } finally {
            instrumentation.runOnMainSync { owner.viewModelStore.clear() }
            cache.clear()
            cacheDirectory.delete()
            store.clear()
        }
        Unit
    }
}
