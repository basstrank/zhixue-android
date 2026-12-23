package asia.iceleo.study.ui

import asia.iceleo.study.data.LearningPage
import asia.iceleo.study.data.SignSharePhoto
import asia.iceleo.study.data.SignSharePhotoInfo
import asia.iceleo.study.data.StudyApi
import asia.iceleo.study.data.StudySession
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignShareStoreRegressionTest {
    @Test
    fun creatingKeepsTheAccountAndValidityThatWereSubmitted() = runBlocking {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        withFixture(respond = { path ->
            if (path == "/signshare/create") {
                started.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                creation()
            } else null
        }) {
            try {
                prepareForm()
                store.setSignShareTtl("1")
                assertTrue(store.createSignShareLink())
                assertTrue(withContext(Dispatchers.IO) { started.await(5, TimeUnit.SECONDS) })
                store.selectSignShareAccount("account-b")
                store.setSignShareTtl("40")
                assertEquals("account-a", state.value.signShare.selectedUsername)
                assertEquals("1", state.value.signShare.ttlText)
                release.countDown()
                val round = awaitRound { it.link != null }
                assertEquals("account-a", round.roundAccount?.username)
                assertEquals("account-a", creates.single().getJSONArray("accounts").getString(0))
                assertEquals(1, creates.single().getInt("ttl_minutes"))
            } finally {
                release.countDown()
            }
        }
    }

    @Test
    fun creatingWaitsForTheReplacementPhotoAndChecksSavedPhotoMetadata() = runBlocking {
        withFixture {
            prepareForm()
            store.setSignSharePhoto(SignSharePhoto("image/png", byteArrayOf(9)))
            val replacement = CompletableDeferred<SignSharePhoto>()
            store.readSignSharePhoto { replacement.await() }
            assertTrue(state.value.signShare.readingPhoto)
            assertNull(state.value.signShare.photo)
            assertFalse(store.createSignShareLink())
            assertTrue(creates.isEmpty())

            val chosenPhoto = SignSharePhoto("image/png", byteArrayOf(1, 2, 3, 4))
            replacement.complete(chosenPhoto)
            awaitRound { !it.readingPhoto && it.photo == chosenPhoto }
            assertTrue(store.createSignShareLink())
            val round = awaitRound { it.link != null && it.photoInfo is LoadState.Ready<*> }
            assertEquals("data:image/png;base64,AQIDBA==", creates.single().getString("face_photo"))
            assertEquals(LoadState.Ready(SignSharePhotoInfo(false)), round.photoInfo)
        }
    }

    @Test
    fun aFailedReplacementRequiresAnExplicitChoiceBeforeCreating() = runBlocking {
        withFixture {
            prepareForm()
            store.setSignSharePhoto(SignSharePhoto("image/png", byteArrayOf(9)))
            store.readSignSharePhoto { throw java.io.IOException("Mock picker failure") }
            awaitRound { it.photoError != null }
            assertFalse(store.createSignShareLink())
            assertNull(state.value.signShare.photo)
            store.setSignSharePhoto(null)
            assertTrue(store.createSignShareLink())
            awaitRound { it.link != null }
            assertFalse(creates.single().has("face_photo"))
        }
    }

    @Test
    fun aFinishedRoundExpiresEvenAfterStatusPollingStops() = runBlocking {
        val statusReads = AtomicInteger()
        withFixture(respond = { path ->
            when (path) {
                "/signshare/create" -> creation(Instant.now().plusSeconds(3))
                "/signshare/status" -> {
                    statusReads.incrementAndGet()
                    done("skipped")
                }
                else -> null
            }
        }) {
            prepareForm()
            assertTrue(store.createSignShareLink())
            awaitRound { it.link != null }
            store.setSignSharePolling(true)
            assertTrue(awaitRound { it.finished }.linkUsable)
            val expired = awaitRound { it.expired }
            assertFalse(expired.linkUsable)
            assertEquals(1, statusReads.get())
        }
    }

    @Test
    fun aSuccessfulStatusInFlightAtExpiryStillRefreshesHistory() = runBlocking {
        val statusStarted = CountDownLatch(1)
        val releaseStatus = CountDownLatch(1)
        withFixture(respond = { path ->
            when (path) {
                "/signshare/create" -> creation(Instant.now().plusSeconds(3))
                "/signshare/status" -> {
                    statusStarted.countDown()
                    check(releaseStatus.await(5, TimeUnit.SECONDS))
                    done("success")
                }
                "/chaoxing/history" -> 200 to """{"data":[]}"""
                else -> null
            }
        }) {
            try {
                prepareForm()
                assertTrue(store.createSignShareLink())
                awaitRound { it.link != null }
                store.setSignSharePolling(true)
                assertTrue(withContext(Dispatchers.IO) { statusStarted.await(5, TimeUnit.SECONDS) })
                assertFalse(awaitRound { it.expired }.linkUsable)
                releaseStatus.countDown()
                val refreshed = awaitRound { it.historyRefresh is LoadState.Ready<*> }
                assertEquals("success", refreshed.progress?.resultStatus)
                assertFalse(refreshed.linkUsable)
            } finally {
                releaseStatus.countDown()
            }
        }
    }

    @Test
    fun pollBackoffSurvivesLeavingAndReturningToThePage() = runBlocking {
        val reads = AtomicInteger()
        val first = CompletableDeferred<Long>()
        val second = CompletableDeferred<Long>()
        withFixture(respond = { path ->
            if (path != "/signshare/status") null
            else when (reads.incrementAndGet()) {
                1 -> {
                    first.complete(System.nanoTime())
                    429 to "{}"
                }
                else -> {
                    second.complete(System.nanoTime())
                    200 to """{"status":"waiting","cursor":0,"total":1,"can_retry":false,"all_done":false}"""
                }
            }
        }) {
            prepareForm()
            assertTrue(store.createSignShareLink())
            awaitRound { it.link != null }
            store.setSignSharePolling(true)
            awaitRound { it.message?.contains("查询过于频繁") == true }
            store.setSignSharePolling(false)
            store.setSignSharePolling(true)
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(withTimeout(13_000) { second.await() } - first.await())
            assertTrue("The next status request ran after ${elapsedMs} ms", elapsedMs >= 9_500)
        }
    }

    @Test
    fun successfulRoundQueuesHistoryRefreshAndReportsTheActualResult() = runBlocking {
        val historyReads = AtomicInteger()
        val firstHistoryStarted = CountDownLatch(1)
        val releaseHistory = CountDownLatch(1)
        withFixture(respond = { path ->
            when (path) {
                "/signshare/status" -> done("success")
                "/chaoxing/history" -> when (historyReads.incrementAndGet()) {
                    1 -> {
                        firstHistoryStarted.countDown()
                        check(releaseHistory.await(5, TimeUnit.SECONDS))
                        200 to """{"data":[]}"""
                    }
                    2 -> 500 to "{}"
                    else -> 200 to """{"data":[]}"""
                }
                else -> null
            }
        }) {
            try {
                store.loadLearningPage(LearningPage.CHAOXING_ATTENDANCE)
                assertTrue(withContext(Dispatchers.IO) { firstHistoryStarted.await(5, TimeUnit.SECONDS) })
                prepareForm()
                assertTrue(store.createSignShareLink())
                awaitRound { it.link != null }
                store.setSignSharePolling(true)
                awaitRound { it.progress?.resultStatus == "success" && it.historyRefresh == LoadState.Loading }
                assertEquals(1, historyReads.get())
                releaseHistory.countDown()
                awaitRound { it.historyRefresh is LoadState.Failed }
                assertEquals(2, historyReads.get())
                store.refreshSignShareHistory()
                awaitRound { it.historyRefresh is LoadState.Ready<*> }
                assertEquals(3, historyReads.get())
            } finally {
                releaseHistory.countDown()
            }
        }
    }

    private suspend fun withFixture(
        respond: (String) -> Pair<Int, String>? = { null },
        test: suspend Fixture.() -> Unit,
    ) {
        val scope = CoroutineScope(currentCoroutineContext() + SupervisorJob())
        val fixture = Fixture(scope, respond)
        try {
            fixture.test()
        } finally {
            fixture.store.cancel()
            scope.cancel()
        }
    }

    private class Fixture(scope: CoroutineScope, private val respond: (String) -> Pair<Int, String>?) {
        val creates = CopyOnWriteArrayList<JSONObject>()
        val state = MutableStateFlow(LearningState())
        val store = LearningStore(
            scope, StudyApi(apiBase = "https://example.invalid/api/v1", openConnection = { url ->
                object : HttpURLConnection(url) {
                    private val body = ByteArrayOutputStream()
                    private lateinit var response: Pair<Int, String>
                    override fun getOutputStream() = body
                    override fun getResponseCode(): Int {
                        val path = url.path.removePrefix("/api/v1")
                        if (path == "/signshare/create") creates += JSONObject(body.toString(Charsets.UTF_8.name()))
                        response = respond(path) ?: defaultResponse(path)
                        return response.first
                    }
                    override fun getInputStream() = response.second.byteInputStream()
                    override fun getErrorStream() = inputStream
                    override fun connect() = Unit
                    override fun disconnect() = Unit
                    override fun usingProxy() = false
                }
            }), StudySession("test-session", null), null, Mutex(), { error("Unexpected session expiry") },
            { state.value = it },
        )

        suspend fun prepareForm() {
            store.loadSignShareAccounts()
            awaitRound { it.accounts is LoadState.Ready<*> }
            store.selectSignShareAccount("account-a")
        }

        suspend fun awaitRound(predicate: (SignShareState) -> Boolean): SignShareState =
            withTimeout(5_000) { state.first { predicate(it.signShare) }.signShare }

        private fun defaultResponse(path: String): Pair<Int, String> = when (path) {
            "/signshare/accounts" ->
                200 to """{"accounts":[{"username":"account-a","label":"甲"},{"username":"account-b","label":"乙"}]}"""
            "/signshare/create" -> creation()
            "/face-photo" -> 200 to """{"has_photo":false}"""
            "/chaoxing/courses" -> 200 to """{"courses":[]}"""
            "/chaoxing/tasks" -> 200 to """{"data":[]}"""
            else -> error("Unexpected mock path: $path")
        }
    }

    private companion object {
        fun creation(expiresAt: Instant = Instant.now().plusSeconds(120)): Pair<Int, String> =
            200 to """{"token":"fake_round","url":"/api/v1/signshare/page?token=fake_round","expires_at":"$expiresAt","total":1}"""

        fun done(result: String): Pair<Int, String> =
            200 to """{"status":"done","cursor":1,"total":1,"can_retry":false,"all_done":true,
                   "items":[{"result":{"status":"$result"}}]}"""
    }
}
