package asia.iceleo.study.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.LruCache
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import asia.iceleo.study.data.AccountServicesApi
import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.ContactItem
import asia.iceleo.study.data.FEEDBACK_MAX_IMAGES
import asia.iceleo.study.data.FEEDBACK_MAX_IMAGE_BYTES
import asia.iceleo.study.data.FEEDBACK_MAX_TEXT
import asia.iceleo.study.data.FeedbackDetails
import asia.iceleo.study.data.FeedbackImageException
import asia.iceleo.study.data.FeedbackRecord
import asia.iceleo.study.data.FeedbackRecords
import asia.iceleo.study.data.FeedbackReply
import asia.iceleo.study.data.STUDY_ORIGIN
import asia.iceleo.study.data.ShopField
import asia.iceleo.study.data.ShopOrder
import asia.iceleo.study.data.StudyApi
import asia.iceleo.study.data.StudyApiException
import asia.iceleo.study.data.StudyContact
import asia.iceleo.study.data.StudyPage
import asia.iceleo.study.data.StudySession
import asia.iceleo.study.data.StudyUpload
import asia.iceleo.study.data.feedbackImageTypes
import asia.iceleo.study.data.isStudyOrigin
import asia.iceleo.study.data.prepareFeedbackUpload
import asia.iceleo.study.data.secureWebUrl
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

@Composable
fun AccountServicesScreen(
    page: StudyPage,
    api: StudyApi,
    session: StudySession,
    onSessionExpired: () -> Unit,
    openWallet: () -> Unit,
) {
    val service = remember(api, session.accessToken) { AccountServicesApi(api, session.accessToken) }
    key(page, session.accessToken) {
        when (page) {
            StudyPage.SHOP, StudyPage.SHOP_ORDERS ->
                ShopScreen(service, onSessionExpired, openWallet, page == StudyPage.SHOP_ORDERS)
            StudyPage.INVITE -> InviteScreen(service, onSessionExpired)
            StudyPage.FEEDBACK -> {
                val owner = checkNotNull(LocalActivity.current as? ViewModelStoreOwner)
                val feedback: FeedbackViewModel = viewModel(viewModelStoreOwner = owner)
                val sessionKey = remember(session) { feedbackSessionKey(session.accessToken) }
                FeedbackScreen(service, feedback, sessionKey, onSessionExpired)
            }
            else -> error("Unsupported account service: $page")
        }
    }
}

@Composable
private fun ShopScreen(
    service: AccountServicesApi,
    onSessionExpired: () -> Unit,
    openWallet: () -> Unit,
    startOnOrders: Boolean,
) {
    var showOrders by rememberSaveable(startOnOrders) { mutableStateOf(startOnOrders) }
    var refreshShop by remember { mutableStateOf(0) }
    var refreshOrders by remember { mutableStateOf(0) }
    val config = serviceState(refreshShop, onSessionExpired, fetch = service::shopConfig)
    val balance = serviceState(refreshShop, onSessionExpired, fetch = service::shopBalance)

    ScrollPage {
        TabRow(selectedTabIndex = if (showOrders) 1 else 0) {
            Tab(selected = !showOrders, onClick = { showOrders = false }, text = { Text("商城") })
            Tab(selected = showOrders, onClick = { showOrders = true }, text = { Text("我的订单") })
        }
        if (showOrders) {
            val orders = serviceState(refreshOrders, onSessionExpired, 10_000L, service::shopOrders)
            ServiceHeading("我的订单") { refreshOrders++ }
            ServiceContent(orders, "正在读取订单", { refreshOrders++ }) { items ->
                if (items.isEmpty()) Text("还没有商城订单")
                val fields = (config as? LoadState.Ready)?.value?.fields.orEmpty()
                items.forEach { ShopOrderCard(it, fields) }
            }
        } else {
            ServiceHeading("商城状态") { refreshShop++ }
            ServiceContent(config, "正在读取商城配置", { refreshShop++ }) { current ->
                ServiceCard {
                    when {
                        !current.enabled -> Text("商城暂未开放", style = MaterialTheme.typography.titleMedium)
                        current.platforms.isEmpty() -> Text("暂无可用平台", style = MaterialTheme.typography.titleMedium)
                        else -> {
                            Text("商城已开放", style = MaterialTheme.typography.titleMedium)
                            Text(current.platforms.joinToString("、"))
                            Text("当前版本仅可查看订单记录和余额。")
                        }
                    }
                }
            }
        }
        ServiceCard {
            ServiceContent(balance, "正在读取商城可用余额", { refreshShop++ }) {
                Text("商城可用余额 ${it.stripTrailingZeros().toPlainString()} R 点")
            }
            OutlinedButton(onClick = openWallet) { Text("R 点钱包") }
        }
    }
}

@Composable
private fun ShopOrderCard(order: ShopOrder, fields: List<ShopField>) {
    ServiceCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(order.platform.ifBlank { "商城订单" }, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Text(order.status.ifBlank { "状态待更新" }, color = MaterialTheme.colorScheme.primary)
        }
        if (order.number.isNotBlank()) SelectionContainer { Text("订单号 ${order.number}") }
        val amount = "${order.amount.stripTrailingZeros().toPlainString()} R 点"
        Text(listOfNotNull(order.distance.takeIf(String::isNotBlank)?.let { "$it km" }, amount).joinToString(" · "))
        order.customValues.forEach { (name, values) ->
            val field = fields.firstOrNull { it.key == name }
            if (field != null) {
                val selections = values.joinToString("、") { field.options[it] ?: it }
                Text("${field.label} $selections", style = MaterialTheme.typography.bodySmall)
            }
        }
        RecordTime(order.createdAt)
        if (order.failure.isNotBlank()) Text(order.failure, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun InviteScreen(service: AccountServicesApi, onSessionExpired: () -> Unit) {
    val context = LocalContext.current
    var revision by remember { mutableStateOf(0) }
    var shareNotice by remember { mutableStateOf<String?>(null) }
    val linkState = serviceState(revision, onSessionExpired, fetch = service::inviteLink)
    val invitationState = serviceState(revision, onSessionExpired, 10_000L, service::inviteRecords)

    ScrollPage {
        ServiceCard {
            Text("我的专属邀请链接", style = MaterialTheme.typography.titleMedium)
            ServiceContent(linkState, "正在读取邀请链接", { revision++ }) { link ->
                if (link == null) {
                    Text("暂未获取到邀请链接")
                    OutlinedButton(onClick = { revision++ }) { Text("刷新") }
                } else {
                    SelectionContainer { Text(link) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            copyServiceText(context, "知学邀请链接", link)
                            shareNotice = "邀请链接已复制"
                        }) { Text("复制链接") }
                        Button(onClick = {
                            val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link)
                            if (!launchServiceIntent(context, Intent.createChooser(intent, "分享邀请链接"))) {
                                shareNotice = "无法打开分享菜单，可以复制链接后分享。"
                            }
                        }) { Text("分享链接") }
                    }
                }
            }
            shareNotice?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
            HorizontalDivider()
            Text("奖励规则", style = MaterialTheme.typography.titleSmall)
            Text("好友通过链接注册并首次发起任一平台任务后，奖励自动发放到 R 点钱包。每位好友只计一次。")
        }
        ServiceHeading("我邀请的人") { revision++ }
        ServiceContent(invitationState, "正在读取邀请记录", { revision++ }) { invitation ->
            Text("已邀请 ${invitation.invited} · 已完成 ${invitation.completed} · 已到账 ${invitation.rewarded}")
            if (invitation.people.isEmpty()) Text("还没有人通过你的链接注册")
            invitation.people.forEach { person ->
                ServiceCard {
                    Text(person.name.ifBlank { "未知用户" }, style = MaterialTheme.typography.titleSmall)
                    if (person.email.isNotBlank()) Text(person.email)
                    RecordTime(person.registeredAt)
                    Text(if (person.completed) "任务已完成" else "待完成")
                    if (person.rewarded) {
                        Text(person.rewardPoints.takeIf(String::isNotBlank)?.let { "奖励 $it R 点已到账" } ?: "奖励已到账")
                    } else if (person.completed) {
                        Text("奖励未发放")
                    }
                }
            }
            if (invitation.truncated) Text("仅显示最近 ${invitation.people.size} 条")
        }
    }
}

@Composable
private fun FeedbackScreen(
    service: AccountServicesApi,
    model: FeedbackViewModel,
    sessionKey: String,
    onSessionExpired: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var content by rememberSaveable { mutableStateOf("") }
    var suggestion by rememberSaveable { mutableStateOf("") }
    var attachments by remember { mutableStateOf(emptyList<StudyUpload>()) }
    var readingImages by remember { mutableStateOf(false) }
    var formError by remember { mutableStateOf<String?>(null) }
    val receipt by model.receipt.collectAsStateWithLifecycle()
    val submission = receipt?.takeIf { it.sessionKey == sessionKey }?.submission
    val submitting = submission == FeedbackSubmission.Sending || submission == FeedbackSubmission.AwaitingConfirmation
    val canEdit = submission != null && !submitting && submission != FeedbackSubmission.Unconfirmed
    val expireSession by rememberUpdatedState(onSessionExpired)
    var revision by remember { mutableStateOf(0) }
    var contactRevision by remember { mutableStateOf(0) }
    var selectedRecord by rememberSaveable { mutableStateOf<String?>(null) }
    var historyGeneration by remember { mutableIntStateOf(0) }
    val history = serviceState(revision, onSessionExpired) {
        val result = service.feedbackRecords()
        currentCoroutineContext().ensureActive()
        historyGeneration++
        result
    }
    val loadedHistory = (history as? LoadState.Ready)?.value
    var lastHistory by remember { mutableStateOf<FeedbackRecords?>(null) }
    LaunchedEffect(loadedHistory) { if (loadedHistory != null) lastHistory = loadedHistory }
    val visibleHistory = loadedHistory ?: lastHistory
    val detailsGeneration = historyGeneration.takeIf { history is LoadState.Ready }
    val detailRequests = remember(service) { Semaphore(permits = 2) }
    // Replies are small, while a detail can contain several megabytes of inline screenshots.
    val recentDetailImages = remember(service) { LruCache<FeedbackDetailKey, List<String>>(1) }
    val contacts = serviceState(contactRevision, onSessionExpired, fetch = service::contactInfo)
    val slots = FEEDBACK_MAX_IMAGES - attachments.size
    LaunchedEffect(sessionKey) { model.bind(sessionKey) }
    LaunchedEffect(submission) {
        when (submission) {
            FeedbackSubmission.Confirmed -> {
                content = ""
                suggestion = ""
                attachments = emptyList()
                revision++
            }
            FeedbackSubmission.Unconfirmed -> revision++
            is FeedbackSubmission.Rejected -> if (submission.problem == ApiProblem.SESSION_EXPIRED) expireSession()
            else -> Unit
        }
    }

    fun addPickedImages(uris: List<Uri>) {
        val remaining = FEEDBACK_MAX_IMAGES - attachments.size
        if (uris.isEmpty() || readingImages || !canEdit || remaining == 0) return
        formError = null
        model.dismiss(sessionKey)
        readingImages = true
        scope.launch {
            try {
                val results = withContext(Dispatchers.IO) {
                    uris.take(remaining).map {
                        ensureActive()
                        readFeedbackUpload(context, it)
                    }
                }
                attachments = attachments + results.mapNotNull { it.first }
                formError = results.mapNotNull { it.second }.firstOrNull()
                    ?: "最多选择 3 张截图".takeIf { uris.size > remaining }
            } finally {
                readingImages = false
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(FEEDBACK_MAX_IMAGES), ::addPickedImages)
    val singlePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) addPickedImages(listOf(uri))
    }

    ScrollPage(Modifier.imePadding()) {
        ServiceCard {
            OutlinedTextField(
                value = content,
                onValueChange = { content = it.take(FEEDBACK_MAX_TEXT); model.dismiss(sessionKey); formError = null },
                label = { Text("问题描述（必填）") },
                minLines = 4,
                maxLines = 8,
                enabled = canEdit,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = suggestion,
                onValueChange = { suggestion = it.take(FEEDBACK_MAX_TEXT); model.dismiss(sessionKey); formError = null },
                label = { Text("想法建议（选填）") },
                minLines = 2,
                maxLines = 6,
                enabled = canEdit,
                modifier = Modifier.fillMaxWidth(),
            )
            Text("截图（选填，最多 3 张，超过 2 MB 会自动压缩）", style = MaterialTheme.typography.bodySmall)
            attachments.forEachIndexed { index, image ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ServiceImage(image, "截图 ${index + 1}", Modifier.size(56.dp)) { decodeServiceImage(image.bytes) }
                    Text(image.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton(enabled = canEdit && !readingImages, onClick = {
                        attachments = attachments.filterIndexed { position, _ -> position != index }
                        formError = null
                    }) { Text("移除截图 ${index + 1}") }
                }
            }
            if (slots > 0) {
                OutlinedButton(enabled = canEdit && !readingImages, onClick = {
                    val imageRequest = PickVisualMediaRequest.Builder()
                        .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    if (slots == 1) singlePicker.launch(imageRequest.build())
                    else picker.launch(imageRequest.setMaxItems(slots).build())
                }) { Text(if (readingImages) "正在处理截图" else "添加截图") }
            }
            formError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            when (submission) {
                FeedbackSubmission.Confirmed -> Text("反馈已提交", color = MaterialTheme.colorScheme.primary)
                FeedbackSubmission.Unconfirmed -> {
                    Text("暂未确认反馈是否提交，请先核对我的反馈。", color = MaterialTheme.colorScheme.error)
                    TextButton(enabled = history is LoadState.Ready, onClick = { model.dismiss(sessionKey) }) {
                        Text("已核对，继续编辑")
                    }
                }
                is FeedbackSubmission.Rejected -> Text(submission.problem.message, color = MaterialTheme.colorScheme.error)
                else -> Unit
            }
            Button(
                enabled = canEdit && !readingImages &&
                    (submission == FeedbackSubmission.Idle || submission is FeedbackSubmission.Rejected),
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    if (content.isBlank()) {
                        formError = "请先填写问题描述"
                        return@Button
                    }
                    formError = null
                    model.submit(sessionKey, service, content, suggestion, attachments)
                },
            ) {
                val label = when (submission) {
                    FeedbackSubmission.Sending -> "正在发送反馈"
                    FeedbackSubmission.AwaitingConfirmation -> "正在等待服务端确认"
                    else -> "提交反馈"
                }
                Text(label, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
        val count = visibleHistory?.total?.let { "（$it）" }.orEmpty()
        ServiceHeading("我的反馈$count") { revision++ }
        if (history !is LoadState.Ready) ServiceContent(history, "正在读取反馈记录", { revision++ }) {}
        visibleHistory?.let { records ->
            if (records.items.isEmpty()) Text("还没有提交过反馈")
            if (records.items.isNotEmpty() && records.items.size < records.total) {
                Text("显示最近 ${records.items.size} 条", style = MaterialTheme.typography.bodySmall)
            }
            records.items.forEachIndexed { index, item ->
                val recordKey = item.id.ifBlank { "record-$index" }
                key(recordKey) {
                    val showDetails = selectedRecord == recordKey
                    FeedbackRecordCard(
                        record = item,
                        expanded = showDetails,
                        toggle = { selectedRecord = if (showDetails) null else recordKey },
                        detailsGeneration = detailsGeneration,
                        recentDetailImages = recentDetailImages,
                        onSessionExpired = onSessionExpired,
                        loadDetails = { id -> detailRequests.withPermit { service.feedbackDetails(id) } },
                    )
                }
            }
        }
        when (contacts) {
            is LoadState.Ready -> contacts.value?.let { ContactCard(it) }
            is LoadState.Failed -> TextButton(onClick = { contactRevision++ }) { Text("重试读取联系方式") }
            else -> Unit
        }
    }
}

/** Open the specific conversation without scrolling past the submission form. */
@Composable
fun FeedbackReplyScreen(api: StudyApi, session: StudySession, id: String, onSessionExpired: () -> Unit) {
    val service = remember(api, session) { AccountServicesApi(api, session.accessToken) }
    var revision by remember { mutableIntStateOf(0) }
    val history = serviceState(revision, onSessionExpired) { service.feedbackRecords().items.find { it.id == id } }
    val images = remember(service) { LruCache<FeedbackDetailKey, List<String>>(1) }
    ScrollPage {
        ServiceHeading("我的反馈") { revision++ }
        ServiceContent(history, "正在读取回复", { revision++ }) { record ->
            if (record == null) {
                Text("最近的反馈中找不到这条记录。")
            } else {
                var expanded by rememberSaveable(id) { mutableStateOf(false) }
                FeedbackRecordCard(record, expanded, { expanded = !expanded }, revision, images,
                    onSessionExpired, service::feedbackDetails)
            }
        }
    }
}

private data class FeedbackDetailKey(val id: Long, val generation: Int)

@Composable
private fun FeedbackRecordCard(
    record: FeedbackRecord,
    expanded: Boolean,
    toggle: () -> Unit,
    detailsGeneration: Int?,
    recentDetailImages: LruCache<FeedbackDetailKey, List<String>>,
    onSessionExpired: () -> Unit,
    loadDetails: suspend (Long) -> FeedbackDetails,
) {
    val status = when (record.status) {
        "pending" -> "待处理"
        "replied" -> "已回复"
        "rewarded" -> "已奖赏"
        else -> record.status.ifBlank { "状态待更新" }
    }
    val listedReplies = record.replies.filter { it.content.isNotBlank() }
    val expectedReplies = maxOf(record.replyCount, if (record.status == "replied") 1 else 0)
    val detailId = record.id.toLongOrNull()?.takeIf { it > 0 }
    val detailKey = if (detailId != null && detailsGeneration != null) {
        FeedbackDetailKey(detailId, detailsGeneration)
    } else null
    var isOnScreen by remember { mutableStateOf(false) }
    var visibleFor by remember { mutableStateOf<FeedbackDetailKey?>(null) }
    var fetchedReplies by remember { mutableStateOf(emptyList<FeedbackReply>()) }
    var replyAttempt by remember { mutableStateOf<FeedbackDetailKey?>(null) }
    var imageAttempt by remember { mutableStateOf<FeedbackDetailKey?>(null) }
    var openedImages by remember { mutableStateOf<Pair<FeedbackDetailKey, List<String>>?>(null) }
    val listedImagesIncomplete = record.images.size < record.imageCount
    val cachedImages = when {
        !expanded || !listedImagesIncomplete -> null
        detailKey == null -> openedImages?.second
        else -> openedImages?.takeIf { it.first == detailKey }?.second ?: recentDetailImages.get(detailKey)
    }
    val images = if (cachedImages != null && cachedImages.size >= record.images.size) cachedImages else record.images
    val needsReplies = detailKey != null && listedReplies.size < expectedReplies && replyAttempt != detailKey
    val needsImages =
        detailKey != null && expanded && listedImagesIncomplete && cachedImages == null && imageAttempt != detailKey
    val needsDetail = needsReplies || needsImages
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val expireSession by rememberUpdatedState(onSessionExpired)
    val fetch by rememberUpdatedState(loadDetails)
    val detailsExpanded by rememberUpdatedState(expanded)
    LaunchedEffect(detailKey, isOnScreen) {
        if (detailKey != null && isOnScreen) visibleFor = detailKey
    }
    LaunchedEffect(expanded, detailKey) {
        if (!expanded) {
            openedImages = null
            imageAttempt = null
        } else if (detailKey != null && openedImages?.first != detailKey) {
            openedImages = recentDetailImages.get(detailKey)?.let { detailKey to it }
        }
    }
    val wasVisible = detailKey != null && visibleFor == detailKey
    LaunchedEffect(detailKey, needsDetail, wasVisible, lifecycle) {
        // Moving through the viewport should not cancel and restart a detail already being read.
        if (detailKey == null || !needsDetail || !wasVisible) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (replyAttempt == detailKey && (!detailsExpanded || !listedImagesIncomplete ||
                    imageAttempt == detailKey || openedImages?.first == detailKey ||
                    recentDetailImages.get(detailKey) != null)
            ) return@repeatOnLifecycle
            try {
                val detail = fetch(detailKey.id)
                fetchedReplies = detail.replies.filter { it.content.isNotBlank() }
                if (listedImagesIncomplete) {
                    recentDetailImages.put(detailKey, detail.images)
                    if (detailsExpanded) openedImages = detailKey to detail.images
                }
            } catch (error: StudyApiException) {
                if (error.problem == ApiProblem.SESSION_EXPIRED) expireSession()
                if (detailsExpanded) imageAttempt = detailKey
            }
            replyAttempt = detailKey
        }
    }
    val readableReplies = if (listedReplies.size < expectedReplies && fetchedReplies.size >= listedReplies.size) {
        fetchedReplies
    } else listedReplies
    val shownReplyCount = maxOf(record.replyCount, readableReplies.size)
    ServiceCard(
        modifier = if (detailId != null && (listedReplies.size < expectedReplies || listedImagesIncomplete)) {
            Modifier.onGloballyPositioned {
                isOnScreen = !it.boundsInWindow().isEmpty
            }
        } else Modifier,
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(record.content, Modifier.weight(1f), maxLines = if (expanded) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            Text(status, color = MaterialTheme.colorScheme.primary)
        }
        RecordTime(record.createdAt)
        if (shownReplyCount > 0 || record.imageCount > 0) {
            Text(listOfNotNull(
                "${shownReplyCount} 条回复".takeIf { shownReplyCount > 0 },
                "${record.imageCount} 张截图".takeIf { record.imageCount > 0 },
            ).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
        }
        record.rewardPoints?.let { Text("已奖赏 ${it.stripTrailingZeros().toPlainString()} R 点") }
        if (expanded) {
            if (record.suggestion.isNotBlank()) {
                Text("想法建议", style = MaterialTheme.typography.titleSmall)
                Text(record.suggestion)
            }
            images.forEachIndexed { index, source ->
                key(source, index) {
                    ServiceImage(source, "反馈截图 ${index + 1}", Modifier.fillMaxWidth().heightIn(min = 96.dp, max = 270.dp)) {
                        loadServiceImage(source)
                    }
                }
            }
            if (images.size < record.imageCount) {
                Text(
                    if (needsImages) "正在读取截图…" else "截图暂不可用，可刷新反馈记录重试",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (readableReplies.isNotEmpty()) {
            HorizontalDivider()
            Text("管理员回复", style = MaterialTheme.typography.titleSmall)
            readableReplies.forEach {
                Text(it.author.ifBlank { "管理员" }, style = MaterialTheme.typography.bodySmall)
                RecordTime(it.createdAt)
                Text(it.content)
            }
        }
        if (readableReplies.size < expectedReplies) {
            Text(
                if (needsReplies) "正在读取回复…" else "回复正文暂不可用，可刷新反馈记录重试",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = toggle) { Text(if (expanded) "收起详情" else "查看详情") }
    }
}

@Composable
private fun ContactCard(contact: StudyContact) {
    val context = LocalContext.current
    var notice by remember { mutableStateOf<String?>(null) }
    ServiceCard {
        Text(contact.title, style = MaterialTheme.typography.titleMedium)
        if (contact.subtitle.isNotBlank()) Text(contact.subtitle)
        contact.items.forEach { item ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (item.label.isNotBlank()) Text(item.label, style = MaterialTheme.typography.titleSmall)
                SelectionContainer { Text(item.value) }
                val intent = contactIntent(item)
                if (item.type == "copy" || item.type == "link" || intent != null) {
                    TextButton(onClick = {
                        if (intent == null) {
                            copyServiceText(context, item.label, item.value)
                            notice = "已复制"
                        } else if (!launchServiceIntent(context, intent)) {
                            notice = "没有可处理此联系方式的应用。"
                        }
                    }) { Text(if (intent == null) "复制" else "打开") }
                }
            }
        }
        contact.image?.let { image ->
            ServiceImage(image.source, image.caption.ifBlank { "联系二维码" }, Modifier.size(192.dp)) {
                loadServiceImage(image.source)
            }
            if (image.caption.isNotBlank()) Text(image.caption)
        }
        notice?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
    }
}

@Composable
private fun ServiceHeading(title: String, refresh: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        TextButton(onClick = refresh) { Text("刷新") }
    }
}

@Composable
private fun ServiceCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    OutlinedCard(modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable
private fun <T> ServiceContent(state: LoadState<T>, loading: String, retry: () -> Unit, content: @Composable (T) -> Unit) {
    when (state) {
        LoadState.Idle, LoadState.Loading -> Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Text(loading)
        }
        is LoadState.Failed -> {
            Text(state.message, color = MaterialTheme.colorScheme.error)
            OutlinedButton(onClick = retry) { Text("重试") }
        }
        is LoadState.Ready -> content(state.value)
    }
}

@Composable
private fun <T> serviceState(
    refresh: Int,
    onSessionExpired: () -> Unit,
    pollMs: Long? = null,
    fetch: suspend () -> T,
): LoadState<T> {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val handleSessionExpired by rememberUpdatedState(onSessionExpired)
    var state by remember(refresh) { mutableStateOf<LoadState<T>>(LoadState.Loading) }
    LaunchedEffect(refresh, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            do {
                try {
                    state = LoadState.Ready(fetch())
                } catch (error: StudyApiException) {
                    if (error.problem == ApiProblem.SESSION_EXPIRED) {
                        handleSessionExpired()
                        break
                    }
                    if (state !is LoadState.Ready) {
                        state = LoadState.Failed(error.problem.message, error.problem)
                    }
                }
                if (pollMs != null) delay(pollMs)
            } while (pollMs != null)
        }
    }
    return state
}

@Composable
private fun ServiceImage(source: Any, description: String, modifier: Modifier, load: () -> ImageBitmap?) {
    var bitmap by remember(source) { mutableStateOf<ImageBitmap?>(null) }
    var loaded by remember(source) { mutableStateOf(false) }
    LaunchedEffect(source) {
        bitmap = withContext(Dispatchers.IO) { load() }
        loaded = true
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        val image = bitmap
        if (image != null) {
            Image(image, contentDescription = description, modifier = Modifier.matchParentSize(), contentScale = ContentScale.Fit)
        } else if (loaded) {
            Text("图片无法显示", style = MaterialTheme.typography.bodySmall)
        } else {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        }
    }
}

private fun readFeedbackUpload(context: Context, uri: Uri): Pair<StudyUpload?, String?> = try {
    val resolver = context.contentResolver
    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    }
    val input = resolver.openInputStream(uri) ?: throw IOException()
    input.use { prepareFeedbackUpload(it, context.cacheDir, name) } to null
} catch (error: FeedbackImageException) {
    null to error.message
} catch (_: IOException) {
    null to "无法读取截图"
} catch (_: SecurityException) {
    null to "无法读取截图"
} catch (_: IllegalArgumentException) {
    null to "无法读取截图"
}

private fun loadServiceImage(source: String): ImageBitmap? {
    val bytes = try {
        if (source.startsWith("data:")) {
            val header = source.substringBefore(',').removePrefix("data:")
            if (header.removeSuffix(";base64") !in feedbackImageTypes || !header.endsWith(";base64")) return null
            val encoded = source.substringAfter(',', "")
            if (encoded.length > ((FEEDBACK_MAX_IMAGE_BYTES + 2) / 3) * 4) return null
            Base64.getDecoder().decode(encoded).takeIf { it.size <= FEEDBACK_MAX_IMAGE_BYTES }
        } else {
            val target = secureWebUrl(URI.create(STUDY_ORIGIN).resolve(source).toString()) ?: return null
            if (!isStudyOrigin(target)) return null
            val connection = target.toURL().openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 10_000
                connection.readTimeout = 12_000
                if (connection.responseCode != 200 || connection.contentLength > FEEDBACK_MAX_IMAGE_BYTES) return null
                connection.inputStream.use { it.readImageBytes() }
            } finally {
                connection.disconnect()
            }
        }
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
    return bytes?.let(::decodeServiceImage)
}

private fun InputStream.readImageBytes(): ByteArray? {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    while (true) {
        val count = read(buffer)
        if (count < 0) return output.toByteArray()
        if (output.size() + count > FEEDBACK_MAX_IMAGE_BYTES) return null
        output.write(buffer, 0, count)
    }
}

private fun decodeServiceImage(bytes: ByteArray): ImageBitmap? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    if (options.outWidth <= 0 || options.outHeight <= 0) return null
    options.inJustDecodeBounds = false
    options.inSampleSize = 1
    while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 960) options.inSampleSize *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
}

private fun copyServiceText(context: Context, label: String, value: String) {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(label, value))
}

private fun contactIntent(item: ContactItem): Intent? = when (item.type) {
    "phone" -> item.value.filter { it in '0'..'9' || it == '+' }.takeIf(String::isNotBlank)
        ?.let { Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", it, null)) }
    "mail" -> Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", item.value, null))
    else -> null
}

private fun launchServiceIntent(context: Context, intent: Intent): Boolean = try {
    context.startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}
