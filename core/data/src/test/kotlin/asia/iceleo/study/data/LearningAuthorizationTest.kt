package asia.iceleo.study.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class LearningAuthorizationTest {
    @Test
    fun scannedQrSessionCanCompleteAfterTransientOfflineFailures() = runBlocking {
        var statusChecks = 0
        val pauses = mutableListOf<Long>()
        val progress = mutableListOf<LearningQrStage>()

        awaitLearningQrApproval(
            readStatus = {
                when (++statusChecks) {
                    1 -> LearningQrUpdate(LearningQrStage.SCANNED, null)
                    2, 3 -> throw StudyApiException(ApiProblem.OFFLINE)
                    else -> LearningQrUpdate(LearningQrStage.APPROVED, null)
                }
            },
            onProgress = { progress += it.stage },
            pause = { pauses += it },
        )

        assertEquals(listOf(LearningQrStage.SCANNED), progress)
        assertEquals(listOf(2_000L, 2_000L, 4_000L, 6_000L), pauses)
    }

    @Test
    fun repeatedOfflineFailuresStopAfterTwoRetries() {
        var statusChecks = 0
        val pauses = mutableListOf<Long>()

        val failure = assertThrows(StudyApiException::class.java) {
            runBlocking {
                awaitLearningQrApproval(
                    readStatus = {
                        check(++statusChecks <= 3)
                        throw StudyApiException(ApiProblem.OFFLINE)
                    },
                    onProgress = { error("An offline check cannot report QR progress") },
                    pause = { pauses += it },
                )
            }
        }

        assertEquals(ApiProblem.OFFLINE, failure.problem)
        assertEquals(listOf(2_000L, 4_000L, 6_000L), pauses)
    }
}
