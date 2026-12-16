package asia.iceleo.study.ui

import asia.iceleo.study.data.DashboardTaskLog
import org.junit.Assert.assertEquals
import org.junit.Test

class TaskLogMergeTest {
    private fun log(message: String, time: String = "2026-12-14T10:00:00Z") = DashboardTaskLog(time, null, message)

    @Test
    fun overlappingPageDropsOnlyTheRepeatedPrefix() {
        val existing = listOf(log("开始"), log("2/129"))
        val incoming = listOf(log("2/129"), log("2/129 卡住"), log("3/129"))

        assertEquals(
            listOf("开始", "2/129", "2/129 卡住", "3/129"),
            mergeTaskLogs(existing, incoming).map { it.message },
        )
    }

    @Test
    fun repeatedTextWithoutOverlapStaysAsSeparateEvents() {
        val existing = listOf(log("执行中"), log("执行中", "2026-12-14T10:00:05Z"))
        val incoming = listOf(log("执行中", "2026-12-14T10:00:10Z"))

        val merged = mergeTaskLogs(existing, incoming)

        assertEquals(3, merged.size)
        assertEquals("2026-12-14T10:00:10Z", merged.last().timestamp)
    }

    @Test
    fun repeatedButIdenticalTailIsKeptWhenTheCursorMovedPastIt() {
        val existing = listOf(log("A"), log("B"))
        val incoming = listOf(log("C"), log("D"))

        assertEquals(listOf("A", "B", "C", "D"), mergeTaskLogs(existing, incoming).map { it.message })
    }

    @Test
    fun aFullyContainedPageAddsNothing() {
        val existing = listOf(log("A"), log("B"), log("C"))

        assertEquals(existing, mergeTaskLogs(existing, listOf(log("B"), log("C"))))
        assertEquals(existing, mergeTaskLogs(existing, emptyList()))
        assertEquals(existing, mergeTaskLogs(existing, existing))
    }

    @Test
    fun anEmptyHistoryAcceptsTheFirstPageUnchanged() {
        val page = listOf(log("A"), log("B"))

        assertEquals(page, mergeTaskLogs(emptyList(), page))
    }
}
