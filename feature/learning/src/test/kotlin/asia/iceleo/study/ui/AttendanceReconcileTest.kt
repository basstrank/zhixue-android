package asia.iceleo.study.ui

import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.AttendanceEntry
import asia.iceleo.study.data.AttendanceStatus
import asia.iceleo.study.data.AttendanceTarget
import asia.iceleo.study.data.ChaoxingChatActivity
import asia.iceleo.study.data.LearningPage
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AttendanceReconcileTest {
    private val page = LearningPage.CHAOXING_ATTENDANCE
    private val courseTarget = AttendanceTarget.Chaoxing("course-1", null)
    private val chatTarget = AttendanceTarget.Chaoxing(null, null, chat = ChaoxingChatActivity("11", "22"))
    private val unconfirmed = LoadState.Failed(
        ApiProblem.UNCONFIRMED_WRITE.message,
        ApiProblem.UNCONFIRMED_WRITE,
    )

    private fun state(target: AttendanceTarget, activityKey: String?) = LearningState(
        attendanceSubmission = AttendanceSubmission(page, null, target, unconfirmed, activityKey),
        pendingAttendance = mapOf(
            AttendanceKey(page, null, target, activityKey) to
                AttendanceSubmission(page, null, target, unconfirmed, activityKey),
        ),
    )

    private fun signed(activityKey: String) =
        AttendanceEntry("活动", null, AttendanceStatus.SIGNED, null, null, activityKey)

    @Test
    fun aSignedChatEntryCannotResolveACourseSubmission() {
        val before = state(courseTarget, activityKey = "6")

        // The chat list reports the same activity key as signed. It is a different activity, so the
        // course submission must stay pending.
        val afterChat = before.reconcileAttendance(listOf(signed("6")), page, null, chat = true)
        assertSame(before, afterChat)

        val afterCourse = before.reconcileAttendance(listOf(signed("6")), page, null, chat = false)
        assertNull("A signed course entry should resolve the course submission", afterCourse.attendanceSubmission)
    }

    @Test
    fun aSignedChatEntryResolvesTheChatSubmission() {
        val before = state(chatTarget, activityKey = "22")

        val after = before.reconcileAttendance(listOf(signed("22")), page, null, chat = true)

        assertNull(after.attendanceSubmission)
        assertTrue(after.pendingAttendance.isEmpty())
    }

    @Test
    fun theSameActivityKeyFromAnotherListLeavesTheSubmissionPending() {
        val before = state(chatTarget, activityKey = "22")

        val after = before.reconcileAttendance(listOf(signed("22")), page, null, chat = false)

        assertSame(before, after)
    }

    @Test
    fun anUnrelatedSignedEntryDoesNotResolveTheSubmission() {
        val before = state(courseTarget, activityKey = "6")

        val after = before.reconcileAttendance(listOf(signed("7")), page, null, chat = false)

        assertSame(before, after)
    }

    @Test
    fun anIcveSignedEntryResolvesBySignIdEvenWithoutATarget() {
        val detail = LearningPage.ICVE_ATTENDANCE
        val target = AttendanceTarget.Icve("6")
        val before = LearningState(
            attendanceSubmission = AttendanceSubmission(detail, "course", target, unconfirmed, "6"),
            pendingAttendance = mapOf(
                AttendanceKey(detail, "course", target, "6") to
                    AttendanceSubmission(detail, "course", target, unconfirmed, "6"),
            ),
        )

        val after = before.reconcileAttendance(
            listOf(AttendanceEntry("签到", null, AttendanceStatus.SIGNED, null, null, "6")),
            detail,
            "course",
        )

        assertNull(after.attendanceSubmission)
    }

    @Test
    fun anOpenEntryNeverResolvesAnything() {
        val before = state(courseTarget, activityKey = "6")

        val after = before.reconcileAttendance(
            listOf(AttendanceEntry("活动", null, AttendanceStatus.NOT_SIGNED, null, courseTarget, "6")),
            page,
            null,
            chat = false,
        )

        assertSame(before, after)
    }
}
