package asia.iceleo.study.notify

import android.content.SharedPreferences
import androidx.core.content.edit
import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.CourseEntry
import asia.iceleo.study.data.LearningPlatform
import asia.iceleo.study.data.StudyApi
import asia.iceleo.study.data.StudyApiException
import asia.iceleo.study.data.StudySession
import asia.iceleo.study.data.courseZone
import asia.iceleo.study.data.deadlineLabel
import java.security.MessageDigest
import java.time.Clock
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class CourseSchedule(
    val platform: LearningPlatform,
    val course: CourseEntry,
    val id: String,
    val date: LocalDate?,
    val today: LocalDate,
    val marked: Boolean,
    val finished: Boolean,
) {
    val completed get() = finished || marked
    val label get() = date?.deadlineLabel(today, completed)
    val days = date?.let { ChronoUnit.DAYS.between(today, it) }
    val event: String? = if (!completed && (days == 7L || days == 3L || days == 1L)) {
        "deadline:$id:$date:$days"
    } else null
}

internal data class DeadlineBook(
    val owner: String = "",
    val courses: Map<LearningPlatform, Map<String, CourseSchedule>> = emptyMap(),
    val unavailable: Set<LearningPlatform> = emptySet(),
) {
    val upcoming = courses.values.flatMap { it.values }
        .filter { !it.completed && (it.days ?: -1L) >= 0 }
        .sortedBy { it.date }
    val reminders = upcoming.filter { it.event != null }
}

internal interface DeadlineSender {
    fun post(owner: String, schedule: CourseSchedule): Boolean
    fun cancel(id: String)
    fun clear()
}

/** One coordinator for the foreground inbox, manual edits and WorkManager. No course names in preferences. */
internal class DeadlineCenter(
    private val prefs: SharedPreferences,
    private val api: StudyApi,
    private val sender: DeadlineSender,
    private val clock: Clock = Clock.system(courseZone),
) {
    private val mutable = MutableStateFlow(DeadlineBook())
    val book = mutable.asStateFlow()
    private val versions = mutableMapOf<LearningPlatform, Long>()
    private val checking = mutableSetOf<LearningPlatform>()
    private var revision = 0L
    private var day = LocalDate.now(clock)

    @Synchronized
    fun resumeBackground(owner: String): Boolean {
        if (mutable.value.owner.isNotEmpty() && mutable.value.owner != owner) return false
        if (prefs.getString("owner", null) != owner) return false
        activate(owner)
        return true
    }

    @Synchronized
    fun activate(owner: String) {
        if (mutable.value.owner == owner) return
        if (prefs.getString("owner", null) != owner) {
            sender.clear()
            prefs.edit {
                clear()
                putString("owner", owner)
            }
        }
        checking.clear()
        versions.clear()
        day = LocalDate.now(clock)
        mutable.value = DeadlineBook(owner)
    }

    @Synchronized
    fun clear(owner: String) {
        if (mutable.value.owner != owner) return
        mutable.value = DeadlineBook()
        checking.clear()
        versions.clear()
        prefs.edit { clear() }
        sender.clear()
    }

    private fun key(platform: LearningPlatform, detail: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest("${platform.name}:$detail".toByteArray())
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun schedule(platform: LearningPlatform, course: CourseEntry, id: String): CourseSchedule {
        val local = prefs.getLong("date:$id", Long.MIN_VALUE).takeUnless { it == Long.MIN_VALUE }
        return CourseSchedule(
            platform, course, id, course.deadline ?: local?.let(LocalDate::ofEpochDay), day,
            prefs.getBoolean("marked:$id", false),
            course.completed == true || prefs.getBoolean("lessons:$id", false),
        )
    }

    private fun replace(platform: LearningPlatform, rows: Map<String, CourseSchedule>) {
        val old = mutable.value
        // Android keeps posted notifications after process death. Reconcile them even on a cold start.
        val posted = prefs.getStringSet("posted:$platform", null).orEmpty()
        if (posted.isNotEmpty()) {
            val retained = posted.intersect(rows.values.mapNotNull { it.event }.toSet())
            (posted - retained).forEach { sender.cancel(it.substringAfter(':').substringBefore(':')) }
            if (posted != retained) prefs.edit { putStringSet("posted:$platform", retained) }
        }
        mutable.value = old.copy(courses = old.courses + (platform to rows), unavailable = old.unavailable - platform)
    }

    @Synchronized
    fun catalog(owner: String, platform: LearningPlatform, entries: List<CourseEntry>, cached: Boolean = false) {
        if (mutable.value.owner != owner) return
        if (cached && platform in mutable.value.courses) return
        versions[platform] = ++revision
        val rows = linkedMapOf<String, CourseSchedule>()
        entries.forEach { course ->
            val detail = course.detailKey ?: return@forEach
            val id = key(platform, detail)
            if (!cached && course.deadline != null && prefs.contains("date:$id")) {
                prefs.edit { remove("date:$id") }
            }
            val row = schedule(platform, course, id)
            if (detail !in rows || row.completed) rows[detail] = row
        }
        if (!cached) prefs.edit { putLong("sync:$platform", clock.millis()) }
        replace(platform, rows)
    }

    @Synchronized
    fun invalidate(owner: String, platform: LearningPlatform) {
        if (mutable.value.owner != owner) return
        versions[platform] = ++revision
        replace(platform, emptyMap())
        prefs.edit { remove("sync:$platform") }
    }

    @Synchronized
    fun edit(owner: String, platform: LearningPlatform, detail: String, date: LocalDate?, marked: Boolean) {
        if (mutable.value.owner != owner) return
        val row = mutable.value.courses[platform]?.get(detail) ?: return
        prefs.edit {
            if (date == null || row.course.deadline != null) remove("date:${row.id}")
            else putLong("date:${row.id}", date.toEpochDay())
            putBoolean("marked:${row.id}", marked)
        }
        updateRow(row)
    }

    @Synchronized
    fun lessons(owner: String, platform: LearningPlatform, detail: String, finished: Boolean) {
        if (mutable.value.owner != owner) return
        val id = key(platform, detail)
        prefs.edit { putBoolean("lessons:$id", finished) }
        mutable.value.courses[platform]?.get(detail)?.let(::updateRow)
    }

    private fun updateRow(row: CourseSchedule) {
        val rows = mutable.value.courses.getValue(row.platform)
        replace(row.platform, rows + (requireNotNull(row.course.detailKey) to schedule(row.platform, row.course, row.id)))
    }

    private fun begin(owner: String, platform: LearningPlatform, force: Boolean, background: Boolean): Long? =
        synchronized(this) {
            if (mutable.value.owner != owner || platform in checking) return null
            val now = clock.millis()
            val last = prefs.getLong("sync:$platform", 0)
            val today = LocalDate.now(clock)
            val fresh = now - last in 0 until 6 * 60 * 60 * 1000L &&
                java.time.Instant.ofEpochMilli(last).atZone(clock.zone).toLocalDate() == today
            if (!force && fresh && platform !in mutable.value.unavailable &&
                (background || platform in mutable.value.courses)
            ) return null
            val retryDelay = prefs.getLong("retry:$platform", 15 * 60 * 1000L)
            if (!force && now - prefs.getLong("attempt:$platform", 0) in 0 until retryDelay &&
                platform in mutable.value.unavailable && day == today) return null
            checking.add(platform)
            versions.getOrPut(platform) { ++revision }
        }

    suspend fun sync(session: StudySession, force: Boolean = false, background: Boolean = false) = coroutineScope {
        val owner = session.localId
        LearningPlatform.entries.forEach { platform ->
            val version = begin(owner, platform, force, background) ?: return@forEach
            launch(Dispatchers.IO) {
                try {
                    val courses = api.courses(session.accessToken, platform)
                    synchronized(this@DeadlineCenter) {
                        if (versions[platform] == version) catalog(owner, platform, courses)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: StudyApiException) {
                    synchronized(this@DeadlineCenter) {
                        if (versions[platform] == version && mutable.value.owner == owner) {
                            val denied = e.problem == ApiProblem.PLATFORM_LOGIN_REQUIRED ||
                                e.problem == ApiProblem.SESSION_EXPIRED || e.httpStatus == 401
                            if (denied) {
                                invalidate(owner, platform)
                                prefs.edit { putLong("sync:$platform", clock.millis()) }
                            }
                            prefs.edit {
                                putLong("attempt:$platform", clock.millis())
                                putLong("retry:$platform", if (denied) 6 * 60 * 60 * 1000L else 15 * 60 * 1000L)
                            }
                            mutable.value = mutable.value.copy(unavailable = mutable.value.unavailable + platform)
                        }
                    }
                } finally {
                    synchronized(this@DeadlineCenter) {
                        if (mutable.value.owner == owner) checking.remove(platform)
                    }
                }
            }
        }
    }

    @Synchronized
    fun rollover(owner: String) {
        val today = LocalDate.now(clock)
        if (mutable.value.owner != owner || day == today) return
        day = today
        val old = mutable.value
        old.courses.forEach { (platform, rows) ->
            replace(platform, rows.mapValues { it.value.copy(today = day) })
        }
        mutable.value = mutable.value.copy(unavailable = old.unavailable)
    }

    // Both paths check current state and persist the same event key before another caller can deliver.
    suspend fun deliver(owner: String, background: Boolean, active: () -> Boolean): List<CourseSchedule> =
        withContext(Dispatchers.IO) {
            synchronized(this@DeadlineCenter) {
                val snapshot = mutable.value
                if (snapshot.owner != owner || day != LocalDate.now(clock) || !active()) return@synchronized emptyList()
                val delivered = mutableListOf<CourseSchedule>()
                for (row in snapshot.reminders) {
                    val event = row.event ?: continue
                    if (row.platform in snapshot.unavailable || prefs.contains(event) || !active()) continue
                    if (background && !sender.post(owner, row)) continue
                    delivered += row
                }
                // Finish the disk write on Dispatchers.IO before WorkManager can end the process.
                if (delivered.isNotEmpty()) prefs.edit(commit = true) {
                    delivered.forEach { putLong(requireNotNull(it.event), requireNotNull(it.date).toEpochDay()) }
                    if (background) {
                        delivered.groupBy { it.platform }.forEach { (platform, items) ->
                            val key = "posted:$platform"
                            putStringSet(key, prefs.getStringSet(key, null).orEmpty() + items.mapNotNull { it.event })
                        }
                    }
                    val cutoff = day.minusDays(30).toEpochDay()
                    prefs.all.forEach { (key, value) ->
                        if (key.startsWith("deadline:") && value is Long && value < cutoff) remove(key)
                    }
                }
                delivered
            }
        }
}
