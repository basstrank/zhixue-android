package asia.iceleo.study.ui.update

import asia.iceleo.study.data.update.UpdateDownload
import asia.iceleo.study.data.update.UpdateOffer
import asia.iceleo.study.data.update.UpdateResponse
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateRetryTest {
    @Test
    fun aFailedCheckStartsTheShortBackoffWithoutLookingLikeSuccess() = runTest {
        var now = 10_000_000L
        var fetches = 0
        val store = FakeScheduleStore(UpdateScheduleState(installId = "install"))
        val scheduler = UpdateCheckScheduler(
            store = store,
            clock = { now },
            fetch = { _, _ ->
                fetches++
                throw IOException("offline")
            },
        )

        assertEquals(UpdateCheckResult.Failed, scheduler.check(manual = false, installedCode = 15))

        assertNull(store.state.lastSuccessAt)
        assertEquals(1, store.state.failureCount)
        assertEquals(now, store.state.lastFailureAt)
        assertEquals("install", store.state.installId)
        assertTrue(store.savedInstallIds.isEmpty())

        now += UPDATE_FIRST_RETRY_DELAY_MS - 1
        assertFalse(isAutomaticCheckDue(store.state, now))
        assertEquals(UpdateCheckResult.Skipped, scheduler.check(manual = false, installedCode = 15))
        assertEquals(1, fetches)
    }

    @Test
    fun theInstallIdIsSavedBeforeTheRequestAndDoesNotImplySuccess() = runTest {
        val store = FakeScheduleStore()
        val scheduler = UpdateCheckScheduler(
            store = store,
            clock = { 10_000_000L },
            fetch = { _, _ -> throw IOException("offline") },
            newInstallId = { "stable-install-id" },
        )

        assertEquals(UpdateCheckResult.Failed, scheduler.check(manual = false, installedCode = 15))

        assertEquals(listOf("stable-install-id"), store.savedInstallIds)
        assertEquals("stable-install-id", store.state.installId)
        assertNull(store.state.lastSuccessAt)
        assertEquals(1, store.state.failureCount)
    }

    @Test
    fun aManualFailureAfterARecentSuccessUsesTheFailureBackoffImmediately() = runTest {
        var now = 10_000_000L
        var fetches = 0
        val store = FakeScheduleStore(
            UpdateScheduleState(
                installId = "install",
                lastSuccessAt = now - 60 * 60_000L,
                intervalHours = 24,
            ),
        )
        val scheduler = UpdateCheckScheduler(
            store = store,
            clock = { now },
            fetch = { _, _ ->
                fetches++
                throw IOException("offline")
            },
        )

        assertEquals(UpdateCheckResult.Failed, scheduler.check(manual = true, installedCode = 15))
        assertEquals(1, fetches)
        assertEquals(1, store.state.failureCount)
        assertFalse(isAutomaticCheckDue(store.state, now + UPDATE_FIRST_RETRY_DELAY_MS - 1))
        assertTrue(isAutomaticCheckDue(store.state, now + UPDATE_FIRST_RETRY_DELAY_MS))
    }

    @Test
    fun failuresBackOffExponentiallyWithABoundedDelay() {
        assertEquals(UPDATE_FIRST_RETRY_DELAY_MS, retryDelayMillis(1))
        assertEquals(10 * 60_000L, retryDelayMillis(2))
        assertEquals(20 * 60_000L, retryDelayMillis(3))
        assertEquals(UPDATE_MAX_RETRY_DELAY_MS, retryDelayMillis(4))
        assertEquals(UPDATE_MAX_RETRY_DELAY_MS, retryDelayMillis(100))
    }

    @Test
    fun aSuccessfulRetryResetsBackoffAndAdoptsTheServerInterval() = runTest {
        var now = 10_000_000L
        var fail = true
        var fetches = 0
        val store = FakeScheduleStore(UpdateScheduleState(installId = "install"))
        val scheduler = UpdateCheckScheduler(
            store = store,
            clock = { now },
            fetch = { _, _ ->
                fetches++
                if (fail) throw IOException("offline")
                UpdateResponse(null, 6)
            },
        )

        assertEquals(UpdateCheckResult.Failed, scheduler.check(manual = false, installedCode = 15))
        now += UPDATE_FIRST_RETRY_DELAY_MS
        fail = false

        assertTrue(scheduler.check(manual = false, installedCode = 15) is UpdateCheckResult.Success)
        assertEquals(2, fetches)
        assertEquals(0, store.state.failureCount)
        assertNull(store.state.lastFailureAt)
        assertEquals(now, store.state.lastSuccessAt)
        assertEquals(6, store.state.intervalHours)
        assertFalse(isAutomaticCheckDue(store.state, now + 6 * 3_600_000L - 1))
        assertTrue(isAutomaticCheckDue(store.state, now + 6 * 3_600_000L))
    }

    @Test
    fun aNoUpdateResponseStillCountsAsASuccessfulCheck() = runTest {
        val now = 10_000_000L
        val store = FakeScheduleStore(UpdateScheduleState(installId = "install"))
        val scheduler = UpdateCheckScheduler(
            store = store,
            clock = { now },
            fetch = { _, _ -> UpdateResponse(null, 24) },
        )

        val result = scheduler.check(manual = false, installedCode = 15)

        assertTrue(result is UpdateCheckResult.Success)
        assertNull((result as UpdateCheckResult.Success).response.offer)
        assertEquals(now, store.state.lastSuccessAt)
    }

    @Test
    fun aSuccessfulOfferAndItsRequiredFlagAreReturned() = runTest {
        val now = 10_000_000L
        val offer = UpdateOffer(
            code = 16,
            name = "0.2.1",
            size = 12_000,
            sha256 = "cd".repeat(32),
            url = "https://study.iceleo.asia/download/android/zhixue-0.2.1-16.apk",
            changelog = "修复",
            required = true,
        )
        val store = FakeScheduleStore(UpdateScheduleState(installId = "install"))
        val scheduler = UpdateCheckScheduler(
            store = store,
            clock = { now },
            fetch = { _, _ -> UpdateResponse(offer, 12) },
        )

        val result = scheduler.check(manual = true, installedCode = 15)

        assertTrue(result is UpdateCheckResult.Success)
        val response = (result as UpdateCheckResult.Success).response
        assertEquals(offer, response.offer)
        assertTrue(response.offer?.required == true)
        assertEquals(12, store.state.intervalHours)
    }

    @Test
    fun aProcessRestartKeepsThePersistedBackoff() = runTest {
        var now = 10_000_000L
        val store = FakeScheduleStore(UpdateScheduleState(installId = "install"))
        val firstProcess = UpdateCheckScheduler(
            store = store,
            clock = { now },
            fetch = { _, _ -> throw IOException("offline") },
        )
        assertEquals(UpdateCheckResult.Failed, firstProcess.check(manual = false, installedCode = 15))

        now += 60_000
        var secondProcessFetches = 0
        val restartedProcess = UpdateCheckScheduler(
            store = store,
            clock = { now },
            fetch = { _, _ ->
                secondProcessFetches++
                UpdateResponse(null, 24)
            },
        )

        assertEquals(UpdateCheckResult.Skipped, restartedProcess.check(manual = false, installedCode = 15))
        assertEquals(0, secondProcessFetches)
        now += UPDATE_FIRST_RETRY_DELAY_MS - 60_000
        assertTrue(restartedProcess.check(manual = false, installedCode = 15) is UpdateCheckResult.Success)
        assertEquals(1, secondProcessFetches)
    }

    @Test
    fun aLegacyLastCheckLeftByAFailedRequestDoesNotBlockRetry() = runTest {
        var now = 10_000_000L
        val store = FakeScheduleStore(
            UpdateScheduleState(installId = "install", legacyLastCheck = now - 60_000),
        )
        var fetches = 0
        val scheduler = UpdateCheckScheduler(
            store = store,
            clock = { now },
            fetch = { _, _ ->
                fetches++
                UpdateResponse(null, 24)
            },
        )

        assertTrue(scheduler.check(manual = false, installedCode = 15) is UpdateCheckResult.Success)
        assertEquals(1, fetches)
        assertTrue(store.legacyCleared)
        assertEquals(now, store.state.lastSuccessAt)
    }

    @Test
    fun aVersionUpgradeClearsTheOldScheduleButKeepsTheInstallId() {
        var now = 10_000_000L
        val store = FakeScheduleStore(
            UpdateScheduleState(
                installId = "keep-me",
                lastSuccessAt = now,
                intervalHours = 12,
                failureCount = 2,
                lastFailureAt = now,
                snoozeUntil = now + 24 * 3_600_000L,
                legacyLastCheck = now,
            ),
        )
        val scheduler = UpdateCheckScheduler(
            store = store,
            clock = { now },
            fetch = { _, _ -> UpdateResponse(null, 24) },
        )

        scheduler.resetForVersionChange()

        assertEquals("keep-me", store.state.installId)
        assertNull(store.state.lastSuccessAt)
        assertNull(store.state.lastFailureAt)
        assertEquals(0, store.state.failureCount)
        assertEquals(0L, store.state.snoozeUntil)
        assertEquals(UPDATE_DEFAULT_INTERVAL_HOURS, store.state.intervalHours)
        assertTrue(store.legacyCleared)
        assertTrue(store.snoozeCleared)
        assertTrue(isAutomaticCheckDue(store.state, now))
    }

    @Test
    fun snoozeDefersAutomaticChecksButAManualCheckBypassesIt() = runTest {
        val now = 10_000_000L
        val store = FakeScheduleStore(
            UpdateScheduleState(installId = "install", snoozeUntil = now + 60 * 60_000L),
        )
        var fetches = 0
        val scheduler = UpdateCheckScheduler(
            store = store,
            clock = { now },
            fetch = { _, _ ->
                fetches++
                UpdateResponse(null, 24)
            },
        )

        assertEquals(UpdateCheckResult.Skipped, scheduler.check(manual = false, installedCode = 15))
        assertEquals(0, fetches)
        assertTrue(scheduler.check(manual = true, installedCode = 15) is UpdateCheckResult.Success)
        assertEquals(1, fetches)
    }

    @Test
    fun postponingAnOfferDoesNotExtendAShorterServerCheckInterval() {
        val state = UpdateScheduleState(
            lastSuccessAt = 1000, intervalHours = 1, snoozeUntil = 1000 + 86_400_000L,
        )
        assertFalse(isAutomaticCheckDue(state, 3_600_999))
        assertTrue(isAutomaticCheckDue(state, 3_601_000))
    }

    @Test
    fun clockRollbackMakesStaleTimestampsRetryInsteadOfBlocking() {
        val failure = UpdateScheduleState(
            installId = "install",
            failureCount = 1,
            lastFailureAt = 10_000_000,
        )
        val success = UpdateScheduleState(
            installId = "install",
            lastSuccessAt = 10_000_000,
            intervalHours = 24,
        )

        assertTrue(isAutomaticCheckDue(failure, 1_000))
        assertTrue(isAutomaticCheckDue(success, 1_000))
    }

    @Test
    fun overlappingChecksShareOneRequest() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<UpdateResponse>()
        val store = FakeScheduleStore(UpdateScheduleState(installId = "install"))
        var fetches = 0
        val scheduler = UpdateCheckScheduler(
            store = store,
            clock = { 10_000_000L },
            fetch = { _, _ ->
                fetches++
                started.complete(Unit)
                release.await()
            },
        )

        val first = launch { scheduler.check(manual = false, installedCode = 15) }
        started.await()
        assertEquals(UpdateCheckResult.InFlight, scheduler.check(manual = false, installedCode = 15))
        assertEquals(1, fetches)

        release.complete(UpdateResponse(null, 24))
        first.join()
        assertEquals(1, fetches)
        assertEquals(10_000_000L, store.state.lastSuccessAt)
    }

    @Test
    fun cancellingAnInFlightCheckDoesNotRecordAFailure() = runTest {
        val started = CompletableDeferred<Unit>()
        val store = FakeScheduleStore(UpdateScheduleState(installId = "install"))
        var fetches = 0
        val scheduler = UpdateCheckScheduler(
            store = store,
            clock = { 10_000_000L },
            fetch = { _, _ ->
                fetches++
                started.complete(Unit)
                awaitCancellation()
            },
        )

        val job = launch { scheduler.check(manual = false, installedCode = 15) }
        started.await()
        job.cancelAndJoin()

        assertEquals(1, fetches)
        assertNull(store.state.lastSuccessAt)
        assertNull(store.state.lastFailureAt)
        assertEquals(0, store.state.failureCount)
    }

    @Test
    fun aStaleSnoozeDoesNotHideAnInProgressDownloadButStillDefersReadyUnlessManual() {
        val now = 10_000_000L
        val snoozeUntil = now + 60 * 60_000L

        assertTrue(
            shouldShowRestoredDownload(
                manual = false,
                status = UpdateDownload.Progress(percent = 50, paused = false),
                snoozeUntil = snoozeUntil,
                now = now,
            ),
        )
        assertFalse(
            shouldShowRestoredDownload(
                manual = false,
                status = UpdateDownload.Complete,
                snoozeUntil = snoozeUntil,
                now = now,
            ),
        )
        assertTrue(
            shouldShowRestoredDownload(
                manual = true,
                status = UpdateDownload.Complete,
                snoozeUntil = snoozeUntil,
                now = now,
            ),
        )
        assertTrue(
            shouldShowRestoredDownload(
                manual = false,
                status = UpdateDownload.Complete,
                snoozeUntil = now - 1,
                now = now,
            ),
        )
    }
}

private class FakeScheduleStore(initial: UpdateScheduleState = UpdateScheduleState()) : UpdateScheduleStore {
    var state: UpdateScheduleState = initial
    var legacyCleared = false
    var snoozeCleared = false
    val savedInstallIds = mutableListOf<String>()

    override fun load(): UpdateScheduleState = state

    override fun saveInstallId(installId: String) {
        savedInstallIds += installId
        state = state.copy(installId = installId)
    }

    override fun saveSchedule(state: UpdateScheduleState) {
        this.state = this.state.copy(
            lastSuccessAt = state.lastSuccessAt,
            intervalHours = state.intervalHours,
            failureCount = state.failureCount,
            lastFailureAt = state.lastFailureAt,
        )
    }

    override fun clearLegacyLastCheck() {
        legacyCleared = true
        state = state.copy(legacyLastCheck = null)
    }

    override fun clearSnooze() {
        snoozeCleared = true
        state = state.copy(snoozeUntil = 0L)
    }
}
