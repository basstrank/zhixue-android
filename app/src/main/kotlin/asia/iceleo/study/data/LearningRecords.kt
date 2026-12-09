package asia.iceleo.study.data

import java.net.URLEncoder
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

internal enum class LearningPlatform(val label: String, val catalogPath: String) {
    CHAOXING("学习通", "/chaoxing/courses"),
    ZHIHUISHU("智慧树", "/course/zhihuishu/courses"),
    ICVE("智慧职教", "/icve/courses"),
}

internal enum class LearningPage(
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

        fun forUrl(url: String): LearningPage? {
            val uri = secureWebUrl(url)?.takeIf(::isStudyOrigin) ?: return null
            return entries.firstOrNull { it.page.path == uri.path.trimEnd('/') }
        }
    }
}

internal data class IcveCourse(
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

internal data class CourseEntry(
    val title: String,
    val detailKey: String?,
    val group: String? = null,
    val className: String? = null,
    val teacher: String? = null,
    val icveCourse: IcveCourse? = null,
)

internal data class LessonEntry(
    val title: String,
    val section: String? = null,
    val progress: Int? = null,
    val finished: Boolean? = null,
    val format: String? = null,
)

internal enum class AttendanceStatus(val label: String) {
    SIGNED("已签到"),
    NOT_SIGNED("未签到"),
    FAILED("签到失败"),
    UNKNOWN("状态未知"),
}

internal data class AttendanceEntry(
    val title: String,
    val time: String?,
    val status: AttendanceStatus,
    val type: String? = null,
)

internal sealed interface CourseContent {
    data class Lessons(val entries: List<LessonEntry>) : CourseContent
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
                    val videos = chapter.firstArray("videoLearningDtos", "videoDtos", "videos")
                    if (videos == null || videos.length() == 0) {
                        listOf(LessonEntry(title))
                    } else {
                        videos.objects().map { video ->
                            LessonEntry(video.text("videoName", "name", "title") ?: "未命名视频", title)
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
                        ?.takeIf { it in 0.0..100.0 }?.roundToInt(),
                    format = leaf.text("fileType"),
                )
            }
        }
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

internal fun readIcveAttendance(payload: Any): List<AttendanceEntry> =
    payload.learningArray("signs").objects().map { record ->
        val type = record.text("signType")
        AttendanceEntry(
            title = record.text("teachTitle") ?: type ?: "课堂签到",
            time = record.text("teachDate"),
            status = when (record.text("myStatus")) {
                "1" -> AttendanceStatus.SIGNED
                "0" -> AttendanceStatus.NOT_SIGNED
                else -> AttendanceStatus.UNKNOWN
            },
            type = type,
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

private fun JSONObject.text(vararg fields: String): String? = fields.firstNotNullOfOrNull { field ->
    when (val value = opt(field)) {
        is String, is Number, is Boolean -> value.toString().trim().takeIf(String::isNotEmpty)
        else -> null
    }
}

private fun invalidLearningResponse(): Nothing = throw StudyApiException(ApiProblem.INVALID_RESPONSE)
