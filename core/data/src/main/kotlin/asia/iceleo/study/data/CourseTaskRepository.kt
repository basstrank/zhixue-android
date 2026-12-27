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
    suspend fun restore(session: StudySession): List<CourseReceipt> {
        val owner = session.localId
        var rows = receipts?.list(owner).orEmpty()
        if (snapshot(owner).isNotEmpty()) {
            retryUnpersisted(owner, rows)
            rows = receipts?.list(owner).orEmpty()
        }
        val remembered = snapshot(owner)
        if (remembered.isEmpty()) return rows
        return rows.map { row ->
            val id = row.taskId ?: remembered[courseKey(row.page, row.course)] ?: return@map row
            // The server answered with this task, only the local write failed. The outcome is known,
            // so the attempt is not left pending; the next confirm retry makes it durable.
            row.copy(taskId = id, pending = false)
        }
    }

    suspend fun start(
        session: StudySession,
        page: LearningPage,
        courseKey: String,
        courseId: String,
        options: CourseTaskOptions,
    ): String {
        val owner = session.localId
        // A previous task whose local confirmation failed still holds the pending marker. Retry that
        // write first so the refusal below reports a storage problem instead of a misleading
        // "task may not have been created" for a task the server already returned.
        retryUnpersisted(owner, receipts?.list(owner).orEmpty())
        if (snapshot(owner).containsKey(courseKey(page, courseKey))) {
            throw StudyApiException(ApiProblem.RECEIPT_STORAGE)
        }
        if (receipts?.reserve(owner, page, courseKey) == false) {
            throw StudyApiException(ApiProblem.COURSE_TASK_UNCONFIRMED)
        }
        val token = session.accessToken
        val taskId = try {
            when (page.platform) {
                LearningPlatform.CHAOXING -> api.startChaoxingTask(token, courseId, options)
                LearningPlatform.ZHIHUISHU -> api.startZhihuishuTask(token, courseId, options)
                LearningPlatform.ICVE -> api.startIcveTask(token, courseId, options.emailNotify, options.range)
            }
        } catch (error: StudyApiException) {
            // Keep the pending marker only when the request may still have created a task. A clear
            // rejection releases the marker but must not remove the previously confirmed task.
            if (error.problem in unconfirmedStarts) throw StudyApiException(ApiProblem.COURSE_TASK_UNCONFIRMED)
            receipts?.dismiss(owner, page, courseKey)
            throw error
        }
        try {
            receipts?.confirm(owner, page, courseKey, taskId)
            forget(owner, page, courseKey)
        } catch (_: StudyApiException) {
            // The task exists on the server. Remember it so this process can still open it, and let
            // the next restore retry the durable write instead of asking the user to re-create it.
            remember(owner, page, courseKey, taskId)
        }
        return taskId
    }

    suspend fun confirmReviewed(session: StudySession, page: LearningPage, course: String, taskId: String) {
        receipts?.confirm(session.localId, page, course, taskId)
        forget(session.localId, page, course)
    }

    suspend fun dismiss(session: StudySession, page: LearningPage, course: String) {
        val owner = session.localId
        receipts?.dismiss(owner, page, course)
        forget(owner, page, course)
    }

    /** Retries a confirmation whose local write failed while the process is still alive. */
    suspend fun retryConfirmations(session: StudySession): Boolean {
        val owner = session.localId
        val remembered = snapshot(owner)
        if (remembered.isEmpty()) return true
        return retryUnpersisted(owner, receipts?.list(owner).orEmpty())
    }

    suspend fun clear(session: StudySession): Boolean = try {
        receipts?.clear(session.localId)
        forgetAll(session.localId)
        true
    } catch (_: StudyApiException) {
        false
    }

    private suspend fun retryUnpersisted(owner: String, rows: List<CourseReceipt>): Boolean {
        var complete = true
        snapshot(owner).forEach { (key, taskId) ->
            val parts = key.split('\u0000')
            val page = LearningPage.entries.firstOrNull { it.name == parts[0] } ?: return@forEach
            val course = parts[1]
            val row = rows.firstOrNull { it.page == page && it.course == course }
            if (row?.taskId == taskId && !row.pending) {
                forget(owner, page, course)
                return@forEach
            }
            try {
                receipts?.confirm(owner, page, course, taskId)
                forget(owner, page, course)
            } catch (_: StudyApiException) {
                complete = false
            }
        }
        return complete
    }

    private companion object {
        /** Server task ids whose local write failed, keyed by owner and course. */
        val unpersisted = mutableMapOf<String, String>()

        val unconfirmedStarts = setOf(
            ApiProblem.COURSE_TASK_UNCONFIRMED,
            ApiProblem.INVALID_RESPONSE,
            ApiProblem.UNCONFIRMED_WRITE,
        )

        fun combo(owner: String, page: LearningPage, course: String) = owner + '\u0000' + page.name + '\u0000' + course

        fun courseKey(page: LearningPage, course: String) = page.name + '\u0000' + course

        fun remember(owner: String, page: LearningPage, course: String, taskId: String) {
            synchronized(unpersisted) { unpersisted[combo(owner, page, course)] = taskId }
        }

        fun forget(owner: String, page: LearningPage, course: String) {
            synchronized(unpersisted) { unpersisted.remove(combo(owner, page, course)) }
        }

        fun forgetAll(owner: String) {
            synchronized(unpersisted) {
                unpersisted.keys.removeAll { it.startsWith(owner + '\u0000') }
            }
        }

        fun snapshot(owner: String): Map<String, String> = synchronized(unpersisted) {
            unpersisted
                .filterKeys { it.startsWith(owner + '\u0000') }
                .mapKeys { it.key.removePrefix(owner + '\u0000') }
        }
    }
}
