package asia.iceleo.study.data

import java.net.URLEncoder
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

enum class LearningPlatform(val label: String, val catalogPath: String) {
    CHAOXING("学习通", "/course/courses"),
    ZHIHUISHU("智慧树", "/course/zhihuishu/courses"),
    ICVE("智慧职教", "/icve/courses"),
}

enum class LearningPage(
    val page: StudyPage,
    val platform: LearningPlatform,
    val attendance: Boolean = false,
) {
    CHAOXING_COURSES(StudyPage.CHAOXING_COURSES, LearningPlatform.CHAOXING),
    CHAOXING_ATTENDANCE(StudyPage.CHAOXING_ATTENDANCE, LearningPlatform.CHAOXING, attendance = true),
    ZHIHUISHU_COURSES(StudyPage.ZHIHUISHU_COURSES, LearningPlatform.ZHIHUISHU),
    ICVE_COURSES(StudyPage.ICVE_COURSES, LearningPlatform.ICVE),
    ICVE_ATTENDANCE(StudyPage.ICVE_ATTENDANCE, LearningPlatform.ICVE, attendance = true),
    ;

    companion object {
        fun forName(name: String?): LearningPage? = entries.firstOrNull { it.page.name == name }
    }
}

data class IcveCourse(
    val courseId: String,
    val courseInfoId: String,
    val classId: String,
    val type: String,
) {
    val query: String
        get() = "course_id=${encodeParameter(courseId)}" +
            "&course_info_id=${encodeParameter(courseInfoId)}" +
            "&class_id=${encodeParameter(classId)}"
}

data class CourseEntry(
    val title: String,
    val detailKey: String?,
    val group: String? = null,
    val className: String? = null,
    val teacher: String? = null,
    val icveCourse: IcveCourse? = null,
    val deadline: LocalDate? = null,
    val completed: Boolean? = null,
)

data class LessonEntry(
    val title: String,
    val section: String? = null,
    val progress: Int? = null,
    val finished: Boolean? = null,
    val format: String? = null,
    val taskChapterId: String? = null,
    val jobCount: Int? = null,
    val videoId: String? = null,
)

data class CourseTaskChapter(val id: String, val title: String)

enum class AttendanceStatus(val label: String) {
    SIGNED("已签到"),
    NOT_SIGNED("未签到"),
    FAILED("签到失败"),
    UNKNOWN("状态未知"),
}

data class AttendanceEntry(
    val title: String,
    val time: String?,
    val status: AttendanceStatus,
    val type: String? = null,
    val target: AttendanceTarget? = null,
    /**
     * Platform identifier of the activity, kept even after it was signed. Signed entries expose no
     * [target] because there is nothing left to submit, so this key is what lets a refresh prove
     * that a previously unconfirmed submission actually succeeded.
     */
    val activityKey: String? = null,
)

sealed interface AttendanceTarget {
    data class Chaoxing(
        val courseId: String?,
        val classId: String?,
        val type: ChaoxingSignType = ChaoxingSignType.NORMAL,
        val chat: ChaoxingChatActivity? = null,
        val activityKey: String? = null,
    ) : AttendanceTarget
    data class Icve(val signId: String) : AttendanceTarget
}

data class ChaoxingChatActivity(val chatId: String, val activeId: String)

enum class ChaoxingSignType(val wire: String, val label: String, val challengeField: String? = null) {
    NORMAL("normal", "普通签到"),
    PHOTO("photo", "拍照签到"),
    LOCATION("location", "位置签到"),
    QR_CODE("qrcode", "二维码签到", "qr_code"),
    GESTURE("gesture", "手势签到", "gesture"),
    CODE("code", "签到码签到", "sign_code"),
}

sealed interface AttendanceProof {
    data object None : AttendanceProof
    class Challenge(val value: String) : AttendanceProof
    class Photo(val base64: String) : AttendanceProof
    class Position(val latitude: Double, val longitude: Double) : AttendanceProof
}

fun AttendanceProof.isValidFor(type: ChaoxingSignType): Boolean = when (type) {
    ChaoxingSignType.NORMAL -> this == AttendanceProof.None
    ChaoxingSignType.PHOTO -> this is AttendanceProof.Photo && base64.isNotBlank() && base64.length <= 1_400_000
    ChaoxingSignType.LOCATION -> this is AttendanceProof.Position && latitude in -90.0..90.0 && longitude in -180.0..180.0
    ChaoxingSignType.QR_CODE, ChaoxingSignType.GESTURE, ChaoxingSignType.CODE ->
        this is AttendanceProof.Challenge && value.isNotBlank() && value.length <= 4096
}

data class AttendanceResult(val signed: Boolean, val message: String)

sealed interface CourseContent {
    data class Lessons(val entries: List<LessonEntry>) : CourseContent {
        val taskChapters: List<CourseTaskChapter> = entries.mapNotNull { entry ->
            entry.taskChapterId?.let { CourseTaskChapter(it, entry.section ?: entry.title) }
        }.distinctBy(CourseTaskChapter::id)

        fun allowsRange(range: CourseTaskRange): Boolean {
            if (range.isFullCourse) return true
            val start = range.startChapterId?.let { id -> taskChapters.indexOfFirst { it.id == id } } ?: 0
            val end = range.endChapterId?.let { id -> taskChapters.indexOfFirst { it.id == id } } ?: taskChapters.lastIndex
            return start >= 0 && start <= end
        }
    }
    data class Attendance(val entries: List<AttendanceEntry>) : CourseContent
}

internal fun readCourses(
    payload: Any,
    platform: LearningPlatform,
    grouped: Boolean = false,
): List<CourseEntry> {
    val courses = payload.learningArrayOrNull("courses")
    if (grouped) {
        val groups = payload.learningArrayOrNull("groups")?.objects()
        if (!groups.isNullOrEmpty() && groups.all { it.optJSONArray("courses") != null }) {
            return groups.flatMap { group ->
                val label = group.text("group", "name")
                group.learningArray("courses").objects().map { it.toCourse(platform, label) }
            }
        }
        if (courses == null && groups?.isEmpty() == true) return emptyList()
    }
    return (courses ?: invalidLearningResponse()).objects().map { it.toCourse(platform) }
}

internal fun readLessons(payload: Any, platform: LearningPlatform): List<LessonEntry> =
    when (platform) {
        LearningPlatform.CHAOXING -> payload.learningArray("chapters").objects().map { chapter ->
            LessonEntry(
                title = chapter.text("title", "name") ?: "未命名章节",
                finished = when (chapter.text("has_finished")) {
                    "true", "1" -> true
                    "false", "0" -> false
                    else -> null
                },
                taskChapterId = chapter.chapterId(platform, "id"),
                jobCount = chapter.text("jobCount", "job_count")?.toIntOrNull()?.takeIf { it >= 0 },
            )
        }
        LearningPlatform.ZHIHUISHU -> {
            val course = payload as? JSONObject ?: invalidLearningResponse()
            val details = course.optJSONObject("data") ?: course
            val chapters = details.firstArray("chapters", "chapterDtos", "chapterList")
            val sections = details.firstArray("sections", "units")
            (chapters?.takeIf { it.length() > 0 } ?: sections ?: chapters)
                ?.objects().orEmpty().flatMap { chapter ->
                    val title = chapter.text("chapterName", "name", "title") ?: "未命名章节"
                    val chapterId = chapter.chapterId(platform, "id", "chapterId")
                    val videos = chapter.firstArray("videoLearningDtos", "videoDtos", "videos")
                    if (videos == null || videos.length() == 0) {
                        listOf(LessonEntry(title))
                    } else {
                        videos.objects().map { video ->
                            LessonEntry(
                                video.text("videoName", "name", "title") ?: "未命名视频",
                                section = title,
                                taskChapterId = chapterId,
                                finished = video.videoFinished(),
                                videoId = video.text("id", "video_id", "videoId"),
                            )
                        }
                    }
                }
        }
        LearningPlatform.ICVE -> {
            if ((payload as? JSONObject)?.optBoolean("blocked") == true) {
                throw StudyApiException(ApiProblem.LEARNING_UNAVAILABLE)
            }
            payload.learningArray("leaves").objects().map { leaf ->
                LessonEntry(
                    title = leaf.text("name", "title") ?: "未命名课件",
                    progress = leaf.text("_speed")?.toDoubleOrNull()
                        ?.takeIf { it in 0.0..100.0 }?.let { if (it < 100) it.roundToInt().coerceAtMost(99) else 100 },
                    format = leaf.text("fileType"),
                    taskChapterId = leaf.chapterId(platform, "id"),
                )
            }
        }
    }

private fun JSONObject.chapterId(platform: LearningPlatform, vararg fields: String): String? =
    fields.firstNotNullOfOrNull { field ->
        val raw = opt(field)
        if (raw is Number || raw is String) {
            raw.toString().trim().takeIf { it.length in 1..platform.maxTaskChapterIdLength }
        } else null
    }

private fun JSONObject.videoFinished(): Boolean? = when {
    text("status") == "completed" || text("watch_state", "watchState") == "1" -> true
    text("watch_state", "watchState") == "0" || text("status") in setOf("pending", "playing", "failed") -> false
    else -> null
}

internal fun readZhihuishuVideos(payload: Any): List<LessonEntry> =
    payload.learningArray("videos").objects().map { video ->
        LessonEntry(
            title = video.text("title", "videoName", "name") ?: "未命名视频",
            section = video.text("chapter_title", "chapterName") ?: "未命名章节",
            finished = video.videoFinished(),
            videoId = video.text("id", "video_id", "videoId"),
            taskChapterId = video.chapterId(LearningPlatform.ZHIHUISHU, "chapter_id", "chapterId"),
        )
    }

internal fun readChaoxingAttendance(payload: Any): List<AttendanceEntry> =
    payload.learningArray("data").objects().map { record ->
        AttendanceEntry(
            title = record.text("courseName", "course_name", "title") ?: "课堂签到",
            time = record.text("timestamp"),
            status = when (record.text("status")) {
                "success" -> AttendanceStatus.SIGNED
                "failed" -> AttendanceStatus.FAILED
                else -> AttendanceStatus.UNKNOWN
            },
        )
    }

internal fun readChaoxingPendingAttendance(payload: Any): List<AttendanceEntry> =
    payload.learningArray("data").objects().mapNotNull { activity ->
        val status = activity.text("status")?.lowercase()
        if (activity.text("source") == "background" || status !in setOf(null, "active", "pending", "unknown")) {
            return@mapNotNull null
        }
        val type = ChaoxingSignType.entries.firstOrNull { it.wire == activity.text("type")?.lowercase() }
        val isClass = activity.text("subjectType")?.equals("class", ignoreCase = true) == true
        val classId = if (isClass) activity.text("classId", "classSubjectId") else null
        val courseId = if (classId != null) activity.text("courseSelector", "courseId", "rawCourseId")
            else activity.text("courseId")
        val target = if (type != null && activity.opt("actionable") != false && (courseId != null || classId != null)) {
            AttendanceTarget.Chaoxing(courseId, classId, type, activityKey = activity.text("activeId", "activityId", "deadline"))
        } else null
        AttendanceEntry(
            title = activity.text("className", "courseName", "title") ?: "课堂签到",
            time = activity.text("deadline"),
            status = AttendanceStatus.NOT_SIGNED,
            type = activity.text("typeLabel") ?: type?.label ?: "签到类型待确认",
            target = target,
            activityKey = activity.text("activeId", "activityId", "deadline"),
        )
    }

internal fun readChaoxingChatAttendance(payload: Any): List<AttendanceEntry> =
    payload.learningArray("tasks").objects().mapNotNull { activity ->
        if (activity.text("status")?.lowercase() in setOf("signed", "completed", "closed", "expired", "ended")) {
            return@mapNotNull null
        }
        val chatId = activity.text("chatId", "chat_id")
        val activeId = activity.text("activeId", "active_id", "aid")
        val type = ChaoxingSignType.entries.firstOrNull { it.wire == activity.text("type")?.lowercase() }
        val target = if (chatId != null && activeId != null && chatId.isChaoxingActivityId() && activeId.isChaoxingActivityId() &&
            (type == ChaoxingSignType.NORMAL || type == ChaoxingSignType.LOCATION)
        ) AttendanceTarget.Chaoxing(null, null, type, ChaoxingChatActivity(chatId, activeId)) else null
        AttendanceEntry(
            activity.text("name", "title") ?: "群聊签到", activity.text("deadline"),
            AttendanceStatus.NOT_SIGNED, type?.label, target,
            activityKey = activeId,
        )
    }

internal fun String.isChaoxingActivityId(): Boolean = length in 1..32 && first() in '1'..'9' && all { it in '0'..'9' }

internal fun readIcveAttendance(payload: Any): List<AttendanceEntry> =
    payload.learningArray("signs").objects().map { record ->
        val type = record.text("signType")
        val status = when (record.text("myStatus")) {
            "1" -> AttendanceStatus.SIGNED
            "0" -> AttendanceStatus.NOT_SIGNED
            else -> AttendanceStatus.UNKNOWN
        }
        AttendanceEntry(
            title = record.text("teachTitle") ?: type ?: "课堂签到",
            time = record.text("teachDate"),
            status = status,
            type = type,
            target = record.text("signId")?.takeIf {
                status == AttendanceStatus.NOT_SIGNED && record.opt("actionable") != false
            }?.let { AttendanceTarget.Icve(it) },
            activityKey = record.text("signId"),
        )
    }

internal fun encodeParameter(value: String): String =
    URLEncoder.encode(value, "UTF-8").replace("+", "%20")

private fun JSONObject.toCourse(platform: LearningPlatform, group: String? = null): CourseEntry {
    val courseId = text("courseId", "course_id")
    val classId = text("classId", "clazzId", "class_id", "clazz_id")
    val icve = if (platform == LearningPlatform.ICVE && courseId != null) {
        IcveCourse(
            courseId, text("courseInfoId").orEmpty(), classId.orEmpty(),
            text("_courseType") ?: "SPOC",
        )
    } else {
        null
    }
    val key = when (platform) {
        LearningPlatform.CHAOXING -> if (courseId != null && classId != null) {
            listOfNotNull(courseId, classId, text("cpi")).joinToString("_")
        } else {
            text("id") ?: courseId ?: classId
        }
        LearningPlatform.ZHIHUISHU -> courseId ?: text("id")
        LearningPlatform.ICVE -> icve?.let { "${it.query}&course_type=${encodeParameter(it.type)}" }
    }
    return CourseEntry(
        title = text(
            "courseName", "name", "title", "course_name", "courseTitle", "course_title",
            "className", "clazzName", "label",
        ) ?: "未命名课程",
        detailKey = key?.takeUnless { it == "." || it == ".." },
        group = group ?: text("semesterName", "termName", "courseTypeName"),
        className = text("className", "clazzName"),
        teacher = text("presidingTeacher", "teacherName"),
        icveCourse = icve,
        deadline = courseDeadline(),
        completed = courseCompleted(),
    )
}

private fun Any.learningArray(key: String): JSONArray =
    learningArrayOrNull(key) ?: invalidLearningResponse()

private fun Any.learningArrayOrNull(key: String): JSONArray? = when (this) {
    is JSONArray -> this
    is JSONObject -> optJSONArray(key) ?: optJSONArray("data") ?: optJSONObject("data")?.optJSONArray(key)
    else -> null
}

private fun JSONArray.objects(): List<JSONObject> =
    List(length()) { optJSONObject(it) ?: invalidLearningResponse() }

private fun JSONObject.firstArray(vararg names: String): JSONArray? =
    names.firstNotNullOfOrNull { optJSONArray(it) }

internal fun JSONObject.text(vararg fields: String): String? = fields.firstNotNullOfOrNull { field ->
    when (val value = opt(field)) {
        is String, is Number, is Boolean -> value.toString().trim().takeIf(String::isNotEmpty)
        else -> null
    }
}

private fun invalidLearningResponse(): Nothing = throw StudyApiException(ApiProblem.INVALID_RESPONSE)
