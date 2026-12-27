package asia.iceleo.study.ui

import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.AttendanceProof
import asia.iceleo.study.data.AttendanceStatus
import asia.iceleo.study.data.AttendanceTarget
import asia.iceleo.study.data.CourseContent
import asia.iceleo.study.data.CourseEntry
import asia.iceleo.study.data.LearningAccount
import asia.iceleo.study.data.LearningPage
import asia.iceleo.study.data.LearningPlatform
import asia.iceleo.study.data.LearningQrStage
import asia.iceleo.study.data.OfflineCourseCache
import asia.iceleo.study.data.SignShareApi
import asia.iceleo.study.data.SignShareLink
import asia.iceleo.study.data.SignSharePhoto
import asia.iceleo.study.data.SignShareProgress
import asia.iceleo.study.data.StudyApi
import asia.iceleo.study.data.StudyApiException
import asia.iceleo.study.data.StudySession
import asia.iceleo.study.data.awaitLearningQrApproval
import java.time.Duration
import java.time.Instant
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class LearningStore(
    private val scope: CoroutineScope,
    private val api: StudyApi,
    private val session: StudySession,
    private val courseCache: OfflineCourseCache?,
    private val sessionPersistenceLock: Mutex,
    private val onSessionExpired: (StudySession) -> Unit,
    private val update: (LearningState) -> Unit,
) {
    private var state = LearningState()
    private var cancelled = false
    private val active get() = !cancelled && scope.isActive
    private val catalogRequests = mutableMapOf<LearningPlatform, Job>()
    private val accountRequests = mutableMapOf<LearningAccount, Job>()
    private val invalidatedCatalogCaches = mutableSetOf<LearningPlatform>()
    private var chaoxingAttendanceRequest: Job? = null
    private var chaoxingPendingRequest: Job? = null
    private var chaoxingChatRequest: Job? = null
    private var icveAttendanceRequest: Job? = null
    private var attendanceSubmissionRequest: Job? = null
    private var courseRequest: Job? = null
    private val platformLoginLock = Mutex()
    private var platformLoginRequest: Job? = null
    private var signShareApi: SignShareApi? = null
    private var signShareAccountsRequest: Job? = null
    private var signSharePhotoRequest: Job? = null
    private var signSharePhotoRead: Job? = null
    private var signShareCreateRequest: Job? = null
    private var signShareRevokeRequest: Job? = null
    private var signShareStatusRequest: Job? = null
    private var signSharePollRequest: Job? = null
    private var signShareExpiryRequest: Job? = null
    private var signShareHistoryRequest: Job? = null
    private var signShareRateLimitUntil: TimeMark? = null
    private var signShareForegroundHolders = 0

    fun cancel() {
        cancelled = true
        accountRequests.values.forEach { it.cancel() }
        accountRequests.clear()
        catalogRequests.values.forEach { it.cancel() }
        catalogRequests.clear()
        invalidatedCatalogCaches.clear()
        chaoxingAttendanceRequest?.cancel()
        chaoxingPendingRequest?.cancel()
        chaoxingChatRequest?.cancel()
        icveAttendanceRequest?.cancel()
        attendanceSubmissionRequest?.cancel()
        courseRequest?.cancel()
        platformLoginRequest?.cancel()
        signShareAccountsRequest?.cancel()
        signSharePhotoRequest?.cancel()
        signSharePhotoRead?.cancel()
        signShareCreateRequest?.cancel()
        signShareRevokeRequest?.cancel()
        signShareStatusRequest?.cancel()
        signSharePollRequest?.cancel()
        signShareExpiryRequest?.cancel()
        signShareHistoryRequest?.cancel()
        signShareForegroundHolders = 0
    }

    private fun publish(next: LearningState) {
        if (!active) return
        state = next
        update(next)
    }

    fun checkAccount(account: LearningAccount) {
        if (!active || accountRequests[account]?.isActive == true) return
        publish(state.copy(accountChecks = state.accountChecks + (account to LoadState.Loading)))
        accountRequests[account] = scope.launch {
            // A status probe must not evict offline courses or overwrite an attendance submission.
            loadAuthenticated({ api.checkLearningAccount(session.accessToken, account) }) { result ->
                state.copy(accountChecks = state.accountChecks + (account to result))
            }
        }
    }

    fun loadLearningPage(page: LearningPage, force: Boolean = false) {
        if (page == LearningPage.CHAOXING_ATTENDANCE) {
            loadChaoxingAttendance(force)
            loadChaoxingPendingAttendance(force)
        } else loadCourses(page.platform, force)
    }

    fun loadCourses(platform: LearningPlatform, force: Boolean = false) {
        if (!active || catalogRequests[platform]?.isActive == true ||
            (!force && state.catalog(platform) != LoadState.Idle)
        ) return

        // Keep an existing list on screen while a refresh runs; only the first load shows a spinner.
        if (state.catalog(platform) !is LoadState.Ready) publish(state.withCatalog(platform, LoadState.Loading))
        catalogRequests[platform] = scope.launch {
            var cachedAt: Long? = null
            loadAuthenticated({
                try {
                    val token = session.accessToken
                    if (platform != LearningPlatform.CHAOXING) api.verifyLearningSession(token, platform)
                    val entries = api.courses(token, platform)
                    sessionPersistenceLock.withLock {
                        ensureActive()
                        if (active && courseCache?.save(session, platform, entries) == true) {
                            ensureActive()
                            invalidatedCatalogCaches.remove(platform)
                        }
                    }
                    entries
                } catch (error: StudyApiException) {
                    if (error.problem != ApiProblem.OFFLINE && error.problem != ApiProblem.NETWORK) throw error
                    val cached = sessionPersistenceLock.withLock {
                        if (platform in invalidatedCatalogCaches || !active) throw error
                        courseCache?.load(session, platform) ?: throw error
                    }
                    cachedAt = cached.savedAtMillis
                    cached.entries
                }
            }, platform) { result ->
                state.withCatalog(platform, result, cachedAt)
            }
        }
    }

    private fun loadChaoxingAttendance(force: Boolean, signShareToken: String? = null) {
        if (!active || chaoxingAttendanceRequest?.isActive == true ||
            (!force && state.chaoxingAttendance != LoadState.Idle)
        ) return

        publish(state.copy(chaoxingAttendance = LoadState.Loading))
        chaoxingAttendanceRequest = scope.launch {
            try {
                loadAuthenticated({
                    val token = session.accessToken
                    api.verifyLearningSession(token, LearningPlatform.CHAOXING)
                    api.chaoxingAttendance(token)
                }, LearningPlatform.CHAOXING, attendance = true) { result ->
                    val signShare = state.signShare
                    val history = if (signShareToken != null && signShare.link?.token == signShareToken) {
                        when (result) {
                            is LoadState.Ready -> signShare.copy(historyRefresh = LoadState.Ready(Unit))
                            is LoadState.Failed -> signShare.copy(historyRefresh = result)
                            else -> signShare
                        }
                    } else signShare
                    state.copy(chaoxingAttendance = result, signShare = history)
                }
            } finally {
                val signShare = state.signShare
                if (signShareToken != null && signShare.link?.token == signShareToken &&
                    signShare.historyRefresh == LoadState.Loading
                ) {
                    publishSignShare(signShare.copy(historyRefresh = LoadState.Failed("签到记录暂未刷新")))
                }
            }
        }
    }

    fun loadChaoxingPendingAttendance(force: Boolean = false) {
        if (!active || chaoxingPendingRequest?.isActive == true ||
            (!force && state.chaoxingPendingAttendance != LoadState.Idle)
        ) return
        if (state.chaoxingPendingAttendance !is LoadState.Ready) {
            publish(state.copy(chaoxingPendingAttendance = LoadState.Loading))
        }
        chaoxingPendingRequest = scope.launch {
            loadAuthenticated(
                request = { api.chaoxingPendingAttendance(session.accessToken) },
                platform = LearningPlatform.CHAOXING,
                attendance = true,
            ) { result ->
                state.copy(chaoxingPendingAttendance = result)
                    .reconcileAttendance(
                        (result as? LoadState.Ready)?.value,
                        LearningPage.CHAOXING_ATTENDANCE,
                        null,
                        chat = false,
                    )
            }
        }
    }

    fun loadChaoxingChatAttendance() {
        if (!active || chaoxingChatRequest?.isActive == true) return
        if (state.chaoxingChatAttendance !is LoadState.Ready) {
            publish(state.copy(chaoxingChatAttendance = LoadState.Loading))
        }
        chaoxingChatRequest = scope.launch {
            loadAuthenticated(
                request = { api.chaoxingChatAttendance(session.accessToken) },
                platform = LearningPlatform.CHAOXING,
                attendance = true,
            ) { result ->
                state.copy(chaoxingChatAttendance = result)
                    .reconcileAttendance(
                        (result as? LoadState.Ready)?.value,
                        LearningPage.CHAOXING_ATTENDANCE,
                        null,
                        chat = true,
                    )
            }
        }
    }

    /** ICVE has no combined feed. Only query each class when the user asks for this sync. */
    fun loadIcveTodayAttendance() {
        if (!active || icveAttendanceRequest?.isActive == true) return
        val platform = LearningPlatform.ICVE
        publish(state.copy(icveAttendance = LoadState.Loading))
        icveAttendanceRequest = scope.launch {
            loadAuthenticated({
                val token = session.accessToken
                api.verifyLearningSession(token, platform)
                api.courses(token, platform).distinctBy { it.icveCourse }.filter { course ->
                    val id = course.icveCourse
                    id != null && id.courseInfoId.isNotBlank() && id.classId.isNotBlank()
                }.associateWith { course ->
                    ensureActive()
                    api.icveAttendance(token, requireNotNull(course.icveCourse))
                        .filter { it.status == AttendanceStatus.NOT_SIGNED && it.target != null }
                }
            }, platform) { result -> state.copy(icveAttendance = result) }
        }
    }

    fun submitAttendance(
        page: LearningPage,
        courseKey: String?,
        target: AttendanceTarget,
        username: String,
        password: String,
        proof: AttendanceProof = AttendanceProof.None,
    ): Boolean {
        if (!active || attendanceSubmissionRequest?.isActive == true || !page.attendance) return false
        val course = courseKey?.let { state.course(page.platform, it)?.icveCourse }
        val entries = if (page == LearningPage.CHAOXING_ATTENDANCE) {
            val activities = if ((target as? AttendanceTarget.Chaoxing)?.chat != null) {
                state.chaoxingChatAttendance
            } else state.chaoxingPendingAttendance
            (activities as? LoadState.Ready)?.value
        } else {
            val detail = state.detail?.takeIf { it.page == page && it.courseKey == courseKey }
            ((detail?.content as? LoadState.Ready)?.value as? CourseContent.Attendance)?.entries
        }
        val entry = entries?.firstOrNull { it.status == AttendanceStatus.NOT_SIGNED && it.target == target }
            ?: return false
        // Another attempt on the same activity, in flight or with an unknown outcome, must not be
        // repeated even when a different activity was submitted in between.
        val key = AttendanceKey(page, courseKey, target, entry.activityKey)
        if (state.pendingAttendance.containsKey(key) || state.blocksAttendance(target, entry.activityKey)) {
            return false
        }
        val submission = AttendanceSubmission(page, courseKey, target, LoadState.Loading, entry.activityKey)
        publish(
            state.copy(
                attendanceSubmission = submission,
                pendingAttendance = state.pendingAttendance + (key to submission),
            ),
        )
        attendanceSubmissionRequest = scope.launch {
            loadAuthenticated({
                val token = session.accessToken
                when (target) {
                    is AttendanceTarget.Chaoxing -> api.submitChaoxingAttendance(token, target, username, password, proof)
                    is AttendanceTarget.Icve -> api.submitIcveAttendance(
                        token, course ?: throw StudyApiException(ApiProblem.LEARNING_UNAVAILABLE), target,
                    )
                }
            }) { result ->
                if (state.pendingAttendance[key] !== submission) return@loadAuthenticated state
                val display = if (result is LoadState.Failed && submission.copy(result = result).blocks(target)) {
                    result.copy(message = "暂未确认签到结果，请先刷新待签到和签到记录。")
                } else result
                val settled = submission.copy(result = display)
                // Only an attempt with an unknown outcome keeps blocking. A confirmed result, whether
                // signed or rejected, releases the activity for a later, explicit retry.
                val unresolved = settled.result == LoadState.Loading || settled.unconfirmed
                state.copy(
                    attendanceSubmission = settled,
                    pendingAttendance = if (unresolved) {
                        state.pendingAttendance + (key to settled)
                    } else {
                        state.pendingAttendance - key
                    },
                )
            }
            if (!active) return@launch
            if (page == LearningPage.CHAOXING_ATTENDANCE) {
                loadChaoxingAttendance(force = true)
                // Refresh the matching activity list so the user can compare it with the records.
                // Reconcile only clears a submission once the platform reports it as signed.
                if ((target as? AttendanceTarget.Chaoxing)?.chat != null) loadChaoxingChatAttendance()
                else loadChaoxingPendingAttendance(force = true)
            }
            if (page == LearningPage.ICVE_ATTENDANCE && courseKey != null) {
                val detail = state.detail
                if (detail?.page == page && detail.courseKey == courseKey) loadCourseDetail(page, courseKey)
            }
        }
        return true
    }

    /**
     * Releases unconfirmed submissions once the user has checked the platform records. Passing the
     * activity keeps the decision local to that row; omitting it clears every unresolved activity.
     */
    fun dismissAttendanceSubmission(target: AttendanceTarget? = null) {
        if (!active || attendanceSubmissionRequest?.isActive == true) return
        val unresolved = state.pendingAttendance.filterValues {
            it.unconfirmed && (target == null || it.target == target)
        }
        if (unresolved.isEmpty()) return
        publish(
            state.copy(
                pendingAttendance = state.pendingAttendance - unresolved.keys,
                attendanceSubmission = state.attendanceSubmission?.takeIf { it.key !in unresolved },
            ),
        )
    }

    fun resetPlatformLogin() {
        platformLoginRequest?.cancel()
        publish(state.copy(login = null))
    }

    fun signInPlatform(platform: LearningPlatform, username: String, password: String, attendance: Boolean = false) {
        if (platformLoginRequest?.isActive == true || username.isBlank() || password.isEmpty()) return
        authorizePlatform(platform, attendance) { token ->
            api.signInPlatform(token, platform, username.trim(), password, attendance)
        }
    }

    fun startQrLogin(platform: LearningPlatform, attendance: Boolean = false) {
        authorizePlatform(platform, attendance) { token ->
            val authorized = withTimeoutOrNull(120_000) {
                val qr = api.startQrLogin(token, platform, attendance)
                var image = qr.image
                showQrCode(platform, image, scanned = false)

                awaitLearningQrApproval(
                    readStatus = { api.qrLoginStatus(token, platform, qr.id, attendance) },
                    onProgress = { update ->
                        image = update.image ?: image
                        showQrCode(platform, image, scanned = update.stage == LearningQrStage.SCANNED)
                    },
                )
            }
            if (authorized == null) throw StudyApiException(ApiProblem.QR_LOGIN_EXPIRED)
        }
    }

    private fun showQrCode(platform: LearningPlatform, image: ByteArray, scanned: Boolean) {
        val progress = LoadState.Ready(PlatformLoginResult.ScanCode(image, scanned))
        publish(state.copy(login = PlatformLogin(platform, progress)))
    }

    private fun authorizePlatform(platform: LearningPlatform, attendance: Boolean, authorize: suspend (String) -> Unit) {
        if (!active) return
        platformLoginRequest?.cancel()
        publish(state.copy(login = PlatformLogin(platform, LoadState.Loading)))
        platformLoginRequest = scope.launch {
            loadAuthenticated(
                request = {
                    platformLoginLock.withLock { authorize(session.accessToken) }
                    invalidatePlatform(platform, attendance = attendance)
                    PlatformLoginResult.Authorized
                },
            ) { result ->
                state.copy(login = PlatformLogin(platform, result))
            }
        }
    }

    fun loadCourseDetail(page: LearningPage, key: String) {
        if (!active) return
        val course = state.course(page.platform, key) ?: return
        val loading = CourseDetail(page, key, LoadState.Loading)
        if (courseRequest?.isActive == true && state.detail == loading) return
        courseRequest?.cancel()
        val visibleDetail = state.detail?.takeIf {
            page.attendance && it.page == page && it.courseKey == key && it.content is LoadState.Ready
        }
        if (visibleDetail == null) publish(state.copy(detail = loading))
        courseRequest = scope.launch {
            loadAuthenticated(
                request = {
                    val token = session.accessToken
                    if (page.attendance) {
                        val icve = course.icveCourse ?: throw StudyApiException(ApiProblem.LEARNING_UNAVAILABLE)
                        CourseContent.Attendance(api.icveAttendance(token, icve))
                    } else {
                        CourseContent.Lessons(api.lessons(token, page.platform, course))
                    }
                },
                platform = page.platform,
            ) { result ->
                val entries = ((result as? LoadState.Ready)?.value as? CourseContent.Attendance)?.entries
                val synced = (state.icveAttendance as? LoadState.Ready)?.value
                val updated = if (entries != null && synced != null) {
                    LoadState.Ready(synced.mapValues { (item, old) -> if (item.detailKey == key) entries else old })
                } else state.icveAttendance
                state.copy(detail = loading.copy(content = result), icveAttendance = updated)
                    .reconcileAttendance(entries, page, key)
            }
        }
    }

    suspend fun invalidatePlatform(
        platform: LearningPlatform, denied: LoadState.Failed? = null, attendance: Boolean = false,
    ) {
        if (!active) return
        val running = currentCoroutineContext()[Job]
        // A response from before reauthorization must never overwrite the fresh check.
        val account = LearningAccount.entries.first {
            it.platform == platform && it.attendance == (platform == LearningPlatform.CHAOXING && attendance)
        }
        accountRequests.remove(account)?.cancel()
        if (account in state.accountChecks) {
            publish(state.copy(accountChecks = state.accountChecks + (account to (denied ?: LoadState.Idle))))
        }
        // Keep the request reporting the denial alive while discarding older reads.
        if (platform == LearningPlatform.CHAOXING && attendance) {
            chaoxingAttendanceRequest?.takeUnless { it === running }?.cancel()
            chaoxingPendingRequest?.takeUnless { it === running }?.cancel()
            chaoxingChatRequest?.takeUnless { it === running }?.cancel()
            publish(state.copy(
                chaoxingAttendance = denied ?: LoadState.Idle,
                chaoxingPendingAttendance = denied ?: LoadState.Idle,
                chaoxingChatAttendance = denied ?: LoadState.Idle,
                attendanceSubmission = state.attendanceSubmission?.takeUnless { it.page.platform == platform },
                pendingAttendance = state.pendingAttendance.filterValues { it.page.platform != platform },
            ))
            return
        }
        catalogRequests[platform]?.takeUnless { it === running }?.cancel()
        if (platform == LearningPlatform.ICVE) {
            icveAttendanceRequest?.takeUnless { it === running }?.cancel()
        }
        val detail = state.detail
        if (detail?.page?.platform == platform) courseRequest?.takeUnless { it === running }?.cancel()
        invalidatedCatalogCaches.add(platform)
        val reset = state.copy(
            icveAttendance = if (platform == LearningPlatform.ICVE) denied ?: LoadState.Idle else state.icveAttendance,
            catalogs = if (denied == null) state.catalogs - platform else state.catalogs + (platform to denied),
            cachedCatalogs = state.cachedCatalogs - platform,
            attendanceSubmission = state.attendanceSubmission?.takeUnless {
                platform != LearningPlatform.CHAOXING && it.page.platform == platform
            },
            pendingAttendance = state.pendingAttendance.filterValues {
                platform == LearningPlatform.CHAOXING || it.page.platform != platform
            },
            detail = if (detail?.page?.platform == platform) denied?.let { detail.copy(content = it) } else detail,
        )
        publish(reset)
        withContext(NonCancellable) {
            sessionPersistenceLock.withLock { if (!cancelled) courseCache?.clear(platform) }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Single-account sign share. The server owns scanning, execution, billing and history; this
    // store only creates, inspects and revokes its own round for the current study session.
    // ---------------------------------------------------------------------------------------

    private fun shareApi(): SignShareApi =
        signShareApi ?: SignShareApi(api, session.accessToken).also { signShareApi = it }

    private fun publishSignShare(next: SignShareState) {
        if (!active) return
        publish(state.copy(signShare = next))
    }

    fun loadSignShareAccounts(force: Boolean = false) {
        if (!active || signShareAccountsRequest?.isActive == true) return
        val current = state.signShare
        if (!force && current.accounts != LoadState.Idle) return
        if (current.accounts !is LoadState.Ready) publishSignShare(current.copy(accounts = LoadState.Loading))
        signShareAccountsRequest = scope.launch {
            val result = try {
                LoadState.Ready(shareApi().accounts())
            } catch (error: StudyApiException) {
                currentCoroutineContext().ensureActive()
                if (!active) return@launch
                if (error.problem == ApiProblem.SESSION_EXPIRED) {
                    onSessionExpired(session)
                    return@launch
                }
                LoadState.Failed(error.message, error.problem)
            }
            currentCoroutineContext().ensureActive()
            if (!active) return@launch
            val accounts = (result as? LoadState.Ready)?.value.orEmpty()
            val latest = state.signShare
            publishSignShare(
                latest.copy(
                    accounts = result,
                    selectedUsername = if (latest.formEditable) {
                        latest.selectedUsername?.takeIf { name -> accounts.any { it.username == name && it.hasPassword } }
                    } else latest.selectedUsername,
                ),
            )
        }
    }

    fun loadSignSharePhotoInfo(force: Boolean = false) {
        if (!active || signSharePhotoRequest?.isActive == true) return
        val current = state.signShare
        if (!force && current.photoInfo != LoadState.Idle) return
        publishSignShare(current.copy(photoInfo = LoadState.Loading))
        signSharePhotoRequest = scope.launch {
            val result = try {
                LoadState.Ready(shareApi().facePhoto())
            } catch (error: StudyApiException) {
                currentCoroutineContext().ensureActive()
                if (!active) return@launch
                if (error.problem == ApiProblem.SESSION_EXPIRED) {
                    onSessionExpired(session)
                    return@launch
                }
                LoadState.Failed(error.message, error.problem)
            }
            currentCoroutineContext().ensureActive()
            if (!active) return@launch
            publishSignShare(state.signShare.copy(photoInfo = result))
        }
    }

    fun selectSignShareAccount(username: String) {
        if (!active) return
        val current = state.signShare
        if (!current.formEditable) return
        val account = (current.accounts as? LoadState.Ready)?.value?.firstOrNull { it.username == username } ?: return
        if (!account.hasPassword) return
        publishSignShare(current.copy(selectedUsername = username, message = null, messageIsError = false))
    }

    fun setSignShareTtl(text: String) {
        if (!active) return
        val current = state.signShare
        if (!current.formEditable) return
        publishSignShare(current.copy(ttlText = text.take(4), message = null, messageIsError = false))
    }

    fun setSignShareDynamicQr(enabled: Boolean) {
        if (!active) return
        val current = state.signShare
        if (!current.formEditable) return
        publishSignShare(current.copy(dynamicQr = enabled, message = null, messageIsError = false))
    }

    /** Keeps a picked photo in memory until the user explicitly starts a round. */
    fun setSignSharePhoto(photo: SignSharePhoto?) {
        if (!active) return
        val current = state.signShare
        if (!current.formEditable || current.readingPhoto) return
        publishSignShare(current.copy(photo = photo, photoError = null, message = null, messageIsError = false))
    }

    fun readSignSharePhoto(reader: suspend () -> SignSharePhoto) {
        if (!active) return
        val current = state.signShare
        if (!current.formEditable || current.readingPhoto) return
        publishSignShare(current.copy(photo = null, readingPhoto = true, photoError = null))
        signSharePhotoRead = scope.launch {
            val photo = try {
                reader()
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                val message = (error as? StudyApiException)?.message ?: "无法读取所选照片，请重新选择。"
                publishSignShare(state.signShare.copy(readingPhoto = false, photoError = message))
                return@launch
            }
            currentCoroutineContext().ensureActive()
            publishSignShare(state.signShare.copy(readingPhoto = false, photo = photo))
        }
    }

    /** Starts one round. Returns false when a duplicate or invalid attempt was refused. */
    fun createSignShareLink(): Boolean {
        if (!active || signShareCreateRequest?.isActive == true) return false
        val current = state.signShare
        val account = current.selectedAccount ?: return false
        if (!current.canCreate) return false
        val ttl = current.ttlMinutes ?: return false
        val dynamicQr = current.dynamicQr
        val photo = current.photo
        publishSignShare(current.copy(creating = true, message = null, messageIsError = false))
        signShareCreateRequest = scope.launch {
            var created: SignShareLink? = null
            var failure: StudyApiException? = null
            try {
                created = shareApi().create(account.username, ttl, dynamicQr, photo)
            } catch (error: StudyApiException) {
                currentCoroutineContext().ensureActive()
                if (!active) return@launch
                if (error.problem == ApiProblem.SESSION_EXPIRED) {
                    onSessionExpired(session)
                    return@launch
                }
                failure = error
            }
            currentCoroutineContext().ensureActive()
            if (!active) return@launch
            val latest = state.signShare
            // A reset or another round started meanwhile; this answer no longer belongs here.
            if (!latest.creating || latest.link != null) return@launch
            val link = created
            if (failure == null && link != null) {
                publishSignShare(
                    latest.copy(
                        creating = false,
                        link = link,
                        roundAccount = account,
                        progress = null,
                        photo = null,
                        message = "帮签链接已生成，请交给在场同学，用微信扫码完成签到。",
                        messageIsError = false,
                    ),
                )
                signShareRateLimitUntil = null
                scheduleSignShareExpiry(link)
                if (photo != null) {
                    signSharePhotoRequest?.cancel()
                    loadSignSharePhotoInfo(force = true)
                }
                return@launch
            }
            val problem = failure ?: StudyApiException(ApiProblem.INVALID_RESPONSE)
            val unconfirmed = problem.problem in setOf(
                ApiProblem.UNCONFIRMED_WRITE, ApiProblem.SERVER, ApiProblem.INVALID_RESPONSE,
            )
            val text = when {
                unconfirmed -> "创建请求可能已送达，结果尚未确认。请先核对，避免重复发起。"
                problem.problem == ApiProblem.REQUEST_TOO_LARGE -> "照片超过 5 MB，请更换或移除后重试。"
                problem.httpStatus == 403 -> "没有权限为该账号发起帮签。"
                problem.httpStatus == 400 || problem.httpStatus == 422 -> "请求未通过校验，请核对账号和有效期后重试。"
                problem.problem == ApiProblem.RATE_LIMITED -> "请求过于频繁，请稍后再试。"
                else -> problem.message
            }
            publishSignShare(
                latest.copy(creating = false, createUnconfirmed = unconfirmed, message = text, messageIsError = true),
            )
        }
        return true
    }

    /** Revokes the current round. Returns false when no revoke was started. */
    fun revokeSignShareLink(): Boolean {
        if (!active || signShareRevokeRequest?.isActive == true) return false
        val current = state.signShare
        val link = current.link ?: return false
        if (!current.canRevoke) return false
        publishSignShare(current.copy(revoking = true, message = null, messageIsError = false))
        signShareRevokeRequest = scope.launch {
            val token = link.token
            val failure: StudyApiException? = try {
                shareApi().revoke(token)
                null
            } catch (error: StudyApiException) {
                currentCoroutineContext().ensureActive()
                if (!active) return@launch
                if (error.problem == ApiProblem.SESSION_EXPIRED) {
                    onSessionExpired(session)
                    return@launch
                }
                error
            }
            currentCoroutineContext().ensureActive()
            if (!active) return@launch
            val latest = state.signShare
            if (latest.link?.token != token) return@launch
            when {
                failure == null -> publishSignShare(
                    latest.copy(revoking = false, revoked = true, message = "帮签链接已撤销。", messageIsError = false),
                )
                failure.httpStatus == 404 || failure.httpStatus == 410 -> publishSignShare(
                    latest.copy(
                        revoking = false,
                        expired = failure.httpStatus == 404 || latest.expired,
                        revoked = failure.httpStatus == 410,
                        message = "帮签链接已失效。",
                        messageIsError = false,
                    ),
                )
                failure.httpStatus == 403 -> publishSignShare(
                    latest.copy(revoking = false, message = "没有权限撤销这个帮签链接。", messageIsError = true),
                )
                else -> {
                    // The write may or may not have happened: ask the server what the round looks like.
                    publishSignShare(
                        latest.copy(revoking = false, message = "暂未确认撤销结果，正在核对帮签状态。", messageIsError = true),
                    )
                    refreshSignShareStatus()
                }
            }
        }
        return true
    }

    private fun scheduleSignShareExpiry(link: SignShareLink) {
        signShareExpiryRequest?.cancel()
        signShareExpiryRequest = scope.launch {
            while (active) {
                val current = state.signShare
                if (current.link?.token != link.token || current.expired || current.revoked || current.linkRejected) {
                    return@launch
                }
                val remaining = Duration.between(Instant.now(), link.expiresAt)
                if (remaining <= Duration.ZERO) {
                    publishSignShare(current.copy(expired = true))
                    return@launch
                }
                delay(minOf(remaining, Duration.ofMinutes(1)).toMillis().coerceAtLeast(1L))
            }
        }
    }

    fun refreshSignShareHistory() {
        if (!active) return
        val current = state.signShare
        val token = current.link?.token ?: return
        if (current.progress?.resultStatus != "success" || current.historyRefresh == LoadState.Loading ||
            current.historyRefresh is LoadState.Ready
        ) return
        publishSignShare(current.copy(historyRefresh = LoadState.Loading))
        signShareHistoryRequest = scope.launch {
            while (active) {
                val pending = chaoxingAttendanceRequest?.takeIf { it.isActive } ?: break
                pending.join()
            }
            if (active && state.signShare.link?.token == token) {
                loadChaoxingAttendance(force = true, signShareToken = token)
            }
        }
    }

    private fun signShareBackoffRemaining(): Long {
        val limit = signShareRateLimitUntil ?: return 0L
        if (limit.hasPassedNow()) return 0L
        return (-limit.elapsedNow()).inWholeMilliseconds.coerceAtLeast(1L)
    }

    /** Returns the in-flight read so the poller schedules its next read after this one finishes. */
    private fun refreshSignShareStatus(): Job? {
        if (!active) return null
        signShareStatusRequest?.takeIf { it.isActive }?.let { return it }
        val current = state.signShare
        val link = current.link ?: return null
        if (!current.pollable || current.revoking || signShareBackoffRemaining() > 0) return null
        return scope.launch {
            val token = link.token
            var progress: SignShareProgress? = null
            var failure: StudyApiException? = null
            try {
                progress = shareApi().status(token)
            } catch (error: StudyApiException) {
                currentCoroutineContext().ensureActive()
                if (!active) return@launch
                if (error.problem == ApiProblem.SESSION_EXPIRED) {
                    onSessionExpired(session)
                    return@launch
                }
                failure = error
            }
            currentCoroutineContext().ensureActive()
            if (!active) return@launch
            val latest = state.signShare
            // A late answer must not overwrite another round, a reset, or a revoke already confirmed.
            if (latest.link?.token != token || latest.revoking || latest.revoked || latest.linkRejected) return@launch
            val reported = progress
            if (failure == null && reported != null) {
                publishSignShare(
                    latest.copy(
                        progress = reported,
                        expired = latest.expired || reported.status == "expired",
                        revoked = reported.status == "revoked",
                        message = null,
                        messageIsError = false,
                    ),
                )
                if (reported.resultStatus == "success" && latest.historyRefresh == LoadState.Idle) {
                    refreshSignShareHistory()
                }
                return@launch
            }
            val problem = failure ?: StudyApiException(ApiProblem.INVALID_RESPONSE)
            if (latest.isExpired && problem.httpStatus != 410) return@launch
            when (problem.httpStatus) {
                404 -> publishSignShare(
                    latest.copy(expired = true, message = "帮签链接不存在或已过期，可新建帮签。", messageIsError = true),
                )
                410 -> publishSignShare(
                    latest.copy(revoked = true, message = "帮签链接已被撤销。", messageIsError = false),
                )
                403 -> publishSignShare(
                    latest.copy(
                        linkRejected = true,
                        message = "没有权限查看这个帮签链接。",
                        messageIsError = true,
                    ),
                )
                422 -> publishSignShare(
                    latest.copy(
                        linkRejected = true,
                        message = "帮签请求未通过校验，请新建帮签。",
                        messageIsError = true,
                    ),
                )
                else -> if (problem.problem == ApiProblem.RATE_LIMITED) {
                    signShareRateLimitUntil = TimeSource.Monotonic.markNow() + SIGN_SHARE_RATE_LIMITED_DELAY_MS.milliseconds
                    publishSignShare(
                        latest.copy(
                            message = "查询过于频繁，已延后重试。",
                            messageIsError = false,
                        ),
                    )
                } else {
                    // Transient failures keep the last progress and the still valid link.
                    publishSignShare(
                        latest.copy(message = "暂时无法查询帮签进度，稍后自动重试。", messageIsError = true),
                    )
                }
            }
        }.also { signShareStatusRequest = it }
    }

    /**
     * Owns the single polling loop. The panel only reports whether it is in the foreground, so a
     * recomposition, a rotation or a tab switch can never start a second poller, and a release from
     * an effect that was already replaced cannot stop the loop a newer effect just started.
     */
    fun setSignSharePolling(foreground: Boolean) {
        if (foreground) {
            signShareForegroundHolders++
        } else {
            signShareForegroundHolders = (signShareForegroundHolders - 1).coerceAtLeast(0)
        }
        if (signShareForegroundHolders == 0) {
            signSharePollRequest?.cancel()
            signSharePollRequest = null
            return
        }
        if (!active || signSharePollRequest?.isActive == true) return
        signSharePollRequest = scope.launch {
            while (isActive) {
                if (state.signShare.pollable) {
                    val backoff = signShareBackoffRemaining()
                    if (backoff > 0) {
                        delay(backoff)
                        continue
                    }
                    refreshSignShareStatus()?.join()
                    delay(maxOf(SIGN_SHARE_POLL_INTERVAL_MS, signShareBackoffRemaining()))
                } else {
                    // Nothing to read yet; keep the single loop alive for the next round.
                    delay(1_000)
                }
            }
        }
    }

    /** Clears the round so a new one can be created. Accounts and settings stay. */
    fun resetSignShare() {
        if (!active) return
        signShareCreateRequest?.cancel()
        signShareRevokeRequest?.cancel()
        signShareStatusRequest?.cancel()
        signSharePhotoRead?.cancel()
        signShareExpiryRequest?.cancel()
        signShareHistoryRequest?.cancel()
        signShareRateLimitUntil = null
        val current = state.signShare
        publishSignShare(
            SignShareState(
                accounts = current.accounts,
                selectedUsername = current.selectedAccount?.takeIf { it.hasPassword }?.username,
                ttlText = current.ttlText,
                dynamicQr = current.dynamicQr,
                photoInfo = current.photoInfo,
            ),
        )
    }

    private suspend fun <T> loadAuthenticated(
        request: suspend () -> T,
        platform: LearningPlatform? = null,
        attendance: Boolean = false,
        apply: (LoadState<T>) -> LearningState,
    ) {
        if (!active) return
        val result = try {
            LoadState.Ready(request())
        } catch (exception: StudyApiException) {
            currentCoroutineContext().ensureActive()
            if (!active) return
            if (exception.problem == ApiProblem.SESSION_EXPIRED) {
                onSessionExpired(session)
                return
            }
            val failed = LoadState.Failed(exception.message, exception.problem)
            if (platform != null && exception.problem == ApiProblem.PLATFORM_LOGIN_REQUIRED) {
                invalidatePlatform(platform, failed, attendance)
                return
            }
            failed
        }
        currentCoroutineContext().ensureActive()
        publish(apply(result))
    }
}

private fun LearningState.withCatalog(
    platform: LearningPlatform,
    result: LoadState<List<CourseEntry>>,
    cachedAt: Long? = null,
) = copy(
    catalogs = catalogs + (platform to result),
    cachedCatalogs = if (cachedAt == null) cachedCatalogs - platform else cachedCatalogs + (platform to cachedAt),
)
