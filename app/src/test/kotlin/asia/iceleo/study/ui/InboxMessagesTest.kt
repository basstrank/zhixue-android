package asia.iceleo.study.ui

import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.DashboardTask
import asia.iceleo.study.data.DashboardTaskSource
import asia.iceleo.study.data.DashboardTaskStatus
import asia.iceleo.study.data.FeedbackRecord
import asia.iceleo.study.data.FeedbackReply
import asia.iceleo.study.data.LearningPage
import asia.iceleo.study.data.LearningPlatform
import asia.iceleo.study.data.StudyPage
import asia.iceleo.study.data.StudySession
import asia.iceleo.study.ui.update.UpdateReminder
import org.junit.Assert.*
import org.junit.Test

class InboxMessagesTest {
    private val state = SessionState.SignedIn("fixture@example.com", StudySession("fixture", null))
    private val denied = LoadState.Failed("", ApiProblem.PLATFORM_LOGIN_REQUIRED)

    @Test fun failedTasksAreDeduplicatedByPlatformAndIdAndRoutedToTheRightTask() {
        val first = DashboardTask(DashboardTaskSource.CHAOXING, "21", "写作", DashboardTaskStatus.FAILED, null, null)
        val other = first.copy(source = DashboardTaskSource.ICVE)
        val messages = state.copy(dashboardTasks = mapOf(
            first.source to LoadState.Ready(listOf(first, first, first.copy(id = null),
                first.copy(id = "22", status = DashboardTaskStatus.COMPLETED))),
            other.source to LoadState.Ready(listOf(other)),
        )).inboxMessages(UpdateReminder(24, "test", ""), emptyList())
        assertEquals(InboxTarget.Update, messages.first().target)
        assertEquals(listOf(InboxTarget.Task(first.source, "21"), InboxTarget.Task(other.source, "21")),
            messages.drop(1).map { it.target })
        assertEquals(3, messages.distinctBy { it.key }.size)
    }

    @Test fun loginMessagesRespectSeparateAttendanceAuthorizationAndSharedIcveCatalog() {
        val learning = LearningState(catalogs = mapOf(
            LearningPlatform.ICVE to denied, LearningPlatform.ZHIHUISHU to LoadState.Failed("", ApiProblem.NETWORK),
        ), chaoxingPendingAttendance = denied)
        val messages = state.copy(learning = learning).inboxMessages(null, emptyList())
        assertEquals(listOf(InboxTarget.Login(StudyPage.CHAOXING_ATTENDANCE),
            InboxTarget.Login(StudyPage.ICVE_COURSES)), messages.map { it.target })
        assertTrue(state.inboxMessages(null, emptyList()).isEmpty())
    }

    @Test fun onlyEmptyBalanceOrActualInsufficientPointsProduceOneWalletMessage() {
        val zero = state.copy(balance = LoadState.Ready("0.00"))
        val positive = state.copy(balance = LoadState.Ready("0.01"))
        val rejection = mapOf(CourseTaskKey(LearningPage.CHAOXING_COURSES, "c") to
            LoadState.Failed("", ApiProblem.INSUFFICIENT_POINTS))
        for (case in listOf(zero, zero.copy(courseTaskReceipts = rejection), positive.copy(courseTaskReceipts = rejection))) {
            assertEquals(InboxTarget.Wallet, case.inboxMessages(null, emptyList()).single().target)
        }
        assertTrue(positive.inboxMessages(null, emptyList()).isEmpty())
    }

    @Test fun summaryOnlyReplyIsRecognizedAndNextReplyBecomesANewEvent() {
        val record = FeedbackRecord("8", "疑问", "", "pending", "", null, emptyList(), 0, emptyList(), 0, false)
        assertTrue(feedbackMessages(listOf(record)).isEmpty())
        val summary = record.copy(status = "replied")
        val first = feedbackMessages(listOf(summary, summary)).single()
        val detail = summary.copy(replies = listOf(FeedbackReply("客服", "已改", "")), repliesReturned = true)
        assertEquals(first.key, feedbackMessages(listOf(detail)).single().key)
        val next = feedbackMessages(listOf(detail.copy(replyCount = 2))).single()
        assertEquals(InboxTarget.Feedback("8"), next.target)
        assertNotEquals(first.key, next.key)
    }
}
