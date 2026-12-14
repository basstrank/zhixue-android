package asia.iceleo.study.data

/**
 * A locally remembered course task for one device session.
 *
 * [taskId] is the last task the server confirmed for this course. It is kept even when a later
 * creation attempt fails, so the previous task stays reachable.
 *
 * [pending] marks a creation attempt whose outcome is still unknown. A pending marker blocks new
 * submissions until the user has reviewed the platform task list and dismisses it.
 */
data class CourseReceipt(
    val page: LearningPage,
    val course: String,
    val taskId: String?,
    val pending: Boolean = false,
)

/**
 * Durable storage for course task receipts.
 *
 * Implementations must keep the last confirmed [CourseReceipt.taskId] when
 * [reserve] or [dismiss] is called, and must report the pending marker separately.
 */
interface ReceiptStore {
    suspend fun list(owner: String): List<CourseReceipt>

    /** Marks an attempt as pending. Returns false when a pending attempt already exists. */
    suspend fun reserve(owner: String, page: LearningPage, course: String): Boolean
    suspend fun confirm(owner: String, page: LearningPage, course: String, taskId: String)
    suspend fun dismiss(owner: String, page: LearningPage, course: String)
    suspend fun clear(owner: String)
}

class CourseTaskRepository(private val api: StudyApi, private val receipts: ReceiptStore?) {
    suspend fun restore(session: StudySession) = receipts?.list(session.localId).orEmpty()

    suspend fun start(
        session: StudySession,
        page: LearningPage,
        courseKey: String,
        courseId: String,
        options: CourseTaskOptions,
    ): String {
        val owner = session.localId
        if (receipts?.reserve(owner, page, courseKey) == false) {
            throw StudyApiException(ApiProblem.COURSE_TASK_UNCONFIRMED)
        }
        val token = session.accessToken
        val taskId = try {
            when (page.platform) {
                LearningPlatform.CHAOXING -> api.startChaoxingTask(token, courseId, options)
                LearningPlatform.ZHIHUISHU -> api.startZhihuishuTask(token, courseId, options)
                LearningPlatform.ICVE -> api.startIcveTask(token, courseId, options.emailNotify)
            }
        } catch (error: StudyApiException) {
            // Keep the pending marker only when the request may still have created a task. A clear
            // rejection releases the marker but must not remove the previously confirmed task.
            if (error.problem == ApiProblem.COURSE_TASK_UNCONFIRMED || error.problem == ApiProblem.INVALID_RESPONSE) {
                throw StudyApiException(ApiProblem.COURSE_TASK_UNCONFIRMED)
            }
            receipts?.dismiss(owner, page, courseKey)
            throw error
        }
        try {
            receipts?.confirm(owner, page, courseKey, taskId)
        } catch (_: StudyApiException) {
            // The pending marker still identifies an attempt the user can review after a restart.
        }
        return taskId
    }

    suspend fun dismiss(session: StudySession, page: LearningPage, course: String) {
        receipts?.dismiss(session.localId, page, course)
    }

    suspend fun clear(session: StudySession): Boolean = try {
        receipts?.clear(session.localId)
        true
    } catch (_: StudyApiException) {
        false
    }
}
