package asia.iceleo.study.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.SIGN_SHARE_MAX_PHOTO_BYTES
import asia.iceleo.study.data.SIGN_SHARE_MAX_TTL_MINUTES
import asia.iceleo.study.data.SIGN_SHARE_MIN_TTL_MINUTES
import asia.iceleo.study.data.SignSharePhoto
import asia.iceleo.study.data.StudyApiException
import asia.iceleo.study.data.signSharePhotoTypes
import java.io.InputStream
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Intents used to hand the validated link to another app. Nothing is sent by this module. */
object SignShareIntents {
    fun share(url: String): Intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, url)
    }

    fun open(url: String): Intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
}

private val SignShareTimeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

/**
 * Initiator panel of the single-account sign share.
 *
 * Both entries use the same session state for the form and the current round.
 */
@Composable
fun SignSharePanel(
    state: SignShareState,
    loadAccounts: () -> Unit,
    loadPhotoInfo: () -> Unit,
    selectAccount: (String) -> Unit,
    changeTtl: (String) -> Unit,
    changeDynamicQr: (Boolean) -> Unit,
    readPhoto: (suspend () -> SignSharePhoto) -> Unit,
    changePhoto: (SignSharePhoto?) -> Unit,
    create: () -> Boolean,
    revoke: () -> Boolean,
    refreshHistory: () -> Unit,
    reset: () -> Unit,
    foreground: (Boolean) -> Unit,
    copy: (String) -> Unit,
    share: (String) -> Unit,
    open: (String) -> Unit,
    openAccount: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val ttlText = state.ttlText
    val ttlMinutes = state.ttlMinutes
    val ttlProblem = when {
        ttlText.isBlank() -> "请填写有效期（1–$SIGN_SHARE_MAX_TTL_MINUTES 分钟）。"
        ttlMinutes == null -> "有效期必须是整数分钟。"
        ttlMinutes < SIGN_SHARE_MIN_TTL_MINUTES || ttlMinutes > SIGN_SHARE_MAX_TTL_MINUTES ->
            "有效期需在 $SIGN_SHARE_MIN_TTL_MINUTES–$SIGN_SHARE_MAX_TTL_MINUTES 分钟之间。"
        else -> null
    }

    LaunchedEffect(Unit) {
        loadAccounts()
        loadPhotoInfo()
    }

    // Polling follows the panel's own foreground state, so leaving the tab or the app pauses it and
    // coming back re-checks immediately. The store keeps at most one poller alive.
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            foreground(true)
            try {
                kotlinx.coroutines.awaitCancellation()
            } finally {
                foreground(false)
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) readPhoto { readSignSharePhoto(context, uri) }
    }

    ScrollPage {
        SectionTitle("单账户代签")
        Text(
            "选择一个已用账号密码登录过的学习通账号，生成限时帮签链接交给在场同学，用微信扫码完成签到。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (state.link == null) {
            SignShareAccounts(state, loadAccounts, selectAccount, openAccount)
            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = ttlText,
                        onValueChange = changeTtl,
                        label = { Text("有效期（分钟）") },
                        singleLine = true,
                        isError = ttlProblem != null,
                        supportingText = { ttlProblem?.let { Text(it) } },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                        enabled = state.formEditable,
                    )
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("动态二维码", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "二维码过期后，好友可在同一链接重新扫描。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = state.dynamicQr,
                            onCheckedChange = changeDynamicQr,
                            enabled = state.formEditable,
                        )
                    }
                }
            }

            SignSharePhotoSection(state, onPick = {
                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }, onClear = { changePhoto(null) })

            Button(
                onClick = { create() },
                enabled = state.canCreate,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (state.creating) "正在生成帮签链接…" else "生成帮签链接")
            }
            if (state.createUnconfirmed) {
                Text(
                    "上一次创建结果未确认，为避免重复发起，请先核对后再重新发起。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                OutlinedButton(onClick = reset, modifier = Modifier.fillMaxWidth()) { Text("已核对，重新发起") }
            }
        } else {
            SignShareLinkCard(state, copy, share, open, revoke, refreshHistory, reset)
        }

        state.message?.let { message ->
            Text(
                message,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium,
                color = if (state.messageIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun SignShareAccounts(
    state: SignShareState,
    reload: () -> Unit,
    selectAccount: (String) -> Unit,
    openAccount: () -> Unit,
) {
    when (val accounts = state.accounts) {
        LoadState.Idle, LoadState.Loading -> SkeletonList(2)
        is LoadState.Failed -> Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(accounts.message, color = MaterialTheme.colorScheme.error)
                OutlinedButton(onClick = reload) { Text("重试") }
            }
        }
        is LoadState.Ready -> if (accounts.value.isEmpty()) {
            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("暂无可用的学习通账号", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "请先用账号密码登录学习通，返回本页后刷新。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = openAccount) { Text("打开学习通登录") }
                        OutlinedButton(onClick = reload) { Text("刷新") }
                    }
                }
            }
        } else {
            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("选择账号", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    TextButton(onClick = reload, enabled = state.formEditable) { Text("刷新") }
                    }
                    accounts.value.forEach { account ->
                        val selected = account.username == state.selectedUsername
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = selected,
                                    enabled = account.hasPassword && state.formEditable,
                                    onClick = { selectAccount(account.username) },
                                )
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = selected,
                                enabled = account.hasPassword && state.formEditable,
                                onClick = null,
                            )
                            Column(Modifier.weight(1f)) {
                                Text(account.label, style = MaterialTheme.typography.bodyLarge)
                                if (account.label != account.username) {
                                    Text(
                                        account.username,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (!account.hasPassword) {
                                    Text(
                                        "该账号没有保存密码，请先登录学习通。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SignSharePhotoSection(
    state: SignShareState,
    onPick: () -> Unit,
    onClear: () -> Unit,
) {
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("本人照片（可选）", style = MaterialTheme.typography.titleSmall)
            val serverPhoto = when (val info = state.photoInfo) {
                is LoadState.Ready -> if (info.value.hasPhoto) "服务端已保存照片，本次可不再选择。" else "服务端暂无照片。"
                is LoadState.Failed -> "照片状态未知，不影响创建帮签链接。"
                else -> "正在读取照片状态…"
            }
            Text(serverPhoto, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                "新选的照片会随本轮帮签请求提交。后续可复用的照片以服务端绑定状态为准。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val photo = state.photo
            if (photo != null) {
                Text(
                    "待提交：${photo.mimeType}，${photo.sizeBytes / 1024} KB",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onPick, enabled = state.formEditable && !state.readingPhoto) {
                    Text(if (state.readingPhoto) "正在读取照片…" else if (photo == null) "选择照片" else "更换照片")
                }
                if (photo != null || state.photoError != null) {
                    TextButton(onClick = onClear, enabled = state.formEditable && !state.readingPhoto) {
                        Text(if (state.photoError == null) "移除照片" else "不使用新照片")
                    }
                }
            }
            state.photoError?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun SignShareLinkCard(
    state: SignShareState,
    copy: (String) -> Unit,
    share: (String) -> Unit,
    open: (String) -> Unit,
    revoke: () -> Boolean,
    refreshHistory: () -> Unit,
    reset: () -> Unit,
) {
    val link = state.link ?: return
    val expiresAt = link.expiresAt.atZone(ZoneId.systemDefault()).format(SignShareTimeFormat)
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("帮签链接", style = MaterialTheme.typography.titleSmall)
            state.roundAccount?.let { Text("代签账号 ${it.label}", style = MaterialTheme.typography.bodySmall) }
            Text(link.url, style = MaterialTheme.typography.bodyMedium)
            Text(
                "有效期至 $expiresAt（本地时间）",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                signShareStatusText(state),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium,
                color = if (state.messageIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
            if (state.isExpired && state.progress?.resultStatus == "success" && !state.revoked) {
                Text("帮签链接已过期。", style = MaterialTheme.typography.bodySmall)
            }
            state.progress?.let { progress ->
                Text("进度 ${progress.cursor}/${progress.total}", style = MaterialTheme.typography.bodySmall)
                progress.resultMessage?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall)
                }
            }
            if (state.linkUsable) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled = !state.revoking, onClick = { if (state.linkUsable) copy(link.url) }) {
                        Text("复制链接")
                    }
                    OutlinedButton(enabled = !state.revoking, onClick = { if (state.linkUsable) share(link.url) }) {
                        Text("分享")
                    }
                    OutlinedButton(enabled = !state.revoking, onClick = { if (state.linkUsable) open(link.url) }) {
                        Text("打开")
                    }
                }
                OutlinedButton(
                    onClick = { revoke() },
                    enabled = state.canRevoke,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (state.revoking) "正在撤销…" else "撤销链接") }
            }
            if (state.historyRefresh is LoadState.Failed && state.progress?.resultStatus == "success") {
                OutlinedButton(onClick = refreshHistory) { Text("重试刷新签到记录") }
            }
            if (state.finished && !state.revoking) {
                Button(onClick = reset, modifier = Modifier.fillMaxWidth()) { Text("新建帮签") }
            }
        }
    }
}

private fun signShareStatusText(state: SignShareState): String = when {
    state.revoked -> "帮签链接已撤销，本轮结束。"
    state.isExpired && state.progress?.resultStatus != "success" -> "帮签链接已过期，本轮结束。"
    state.linkRejected -> "本轮帮签链接不可用。"
    else -> {
        val progress = state.progress
        when {
            progress == null -> "正在获取帮签状态…"
            progress.status == "waiting" -> "等待好友扫码。"
            progress.status == "ready" -> "已收到二维码，正在处理。"
            progress.status == "running" -> "正在处理签到。"
            progress.status == "awaiting_new_qr" || progress.canRetry ->
                progress.message.ifBlank { "二维码已过期，请让好友在当前链接重新扫码。" }
            progress.status == "done" -> when (progress.resultStatus) {
                "success" -> when (state.historyRefresh) {
                    is LoadState.Ready -> "签到成功，已刷新签到记录。"
                    is LoadState.Failed -> "签到成功，签到记录暂未刷新。"
                    else -> "签到成功，正在刷新签到记录…"
                }
                "skipped" -> "已跳过本次签到。"
                null -> "任务已结束，但未返回签到结果，请核对签到记录。"
                else -> progress.resultMessage ?: "签到未成功，请核对签到记录。"
            }
            progress.status == "expired" -> "帮签链接已过期，本轮结束。"
            progress.status == "revoked" -> "帮签链接已被撤销，本轮结束。"
            else -> progress.message.ifBlank { "正在处理。" }
        }
    }
}

/**
 * Reads a picked image with a bounded read. Only the allowed types and at most
 * [SIGN_SHARE_MAX_PHOTO_BYTES] bytes are accepted; nothing is written to disk.
 */
internal suspend fun readSignSharePhoto(context: Context, uri: Uri): SignSharePhoto =
    withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val mimeType = resolver.getType(uri)
            ?: throw StudyApiException(ApiProblem.REJECTED, null, "无法识别图片格式，请选择 JPEG、PNG 或 WebP 图片。")
        if (mimeType !in signSharePhotoTypes) {
            throw StudyApiException(ApiProblem.REJECTED, null, "仅支持 JPEG、PNG 或 WebP 图片。")
        }
        val bytes = resolver.openInputStream(uri)?.use { it.readBounded(SIGN_SHARE_MAX_PHOTO_BYTES + 1) }
            ?: throw StudyApiException(ApiProblem.REJECTED, null, "无法读取所选照片，请重新选择。")
        if (bytes.isEmpty()) throw StudyApiException(ApiProblem.REJECTED, null, "所选照片为空，请重新选择。")
        if (bytes.size > SIGN_SHARE_MAX_PHOTO_BYTES) {
            throw StudyApiException(ApiProblem.REQUEST_TOO_LARGE, null, "照片超过 5 MB，请更换或移除后重试。")
        }
        SignSharePhoto(mimeType, bytes)
    }

private fun InputStream.readBounded(limit: Int): ByteArray {
    val buffer = ByteArray(8 * 1024)
    val output = java.io.ByteArrayOutputStream()
    while (output.size() < limit) {
        val read = read(buffer, 0, minOf(buffer.size, limit - output.size()))
        if (read <= 0) break
        output.write(buffer, 0, read)
    }
    return output.toByteArray()
}
