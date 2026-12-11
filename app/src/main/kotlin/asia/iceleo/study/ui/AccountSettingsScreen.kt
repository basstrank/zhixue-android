package asia.iceleo.study.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import asia.iceleo.study.data.AccountProfile
import asia.iceleo.study.data.AccountSettingsApi
import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.LearningPlatform
import asia.iceleo.study.data.QqAccountBinding
import asia.iceleo.study.data.StudyApi
import asia.iceleo.study.data.StudyApiException
import asia.iceleo.study.data.StudyPage
import asia.iceleo.study.data.StudySession
import asia.iceleo.study.data.VaultItem
import asia.iceleo.study.data.WechatBinding
import asia.iceleo.study.data.WechatSettings
import asia.iceleo.study.data.accountEmailError
import java.io.IOException
import java.net.URI
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun AccountSettingsScreen(
    page: StudyPage,
    api: StudyApi,
    session: StudySession,
    email: String,
    onSessionExpired: () -> Unit,
    onSignOut: () -> Unit,
    changeEmail: suspend (String) -> String,
) {
    val settings = remember(api, session) { AccountSettingsApi(api, session.accessToken) }
    var reportedExpiry by remember(settings) { mutableStateOf(false) }
    val expire = {
        if (!reportedExpiry) {
            reportedExpiry = true
            onSessionExpired()
        }
    }
    key(settings, page) {
        when (page) {
            StudyPage.ACCOUNT -> AccountPage(settings, email, expire, onSignOut, changeEmail)
            StudyPage.VAULT -> VaultPage(settings, expire)
            else -> error("Unsupported account page")
        }
    }
}

@Composable
private fun AccountPage(
    api: AccountSettingsApi,
    email: String,
    onSessionExpired: () -> Unit,
    onSignOut: () -> Unit,
    changeEmail: suspend (String) -> String,
) {
    val emailAtOpen = remember { email }
    val profile = rememberAccountData(onSessionExpired, api::profile)
    val qq = rememberAccountData(onSessionExpired, api::qqBinding)
    val wechat = rememberAccountData(onSessionExpired, api::wechat)

    ScrollPage(Modifier.imePadding()) {
        SettingsCard("知学账号") {
            AccountDataContent(profile) { current ->
                val currentEmail = if (email != emailAtOpen) email else current.email.ifBlank { email }
                ProfileSettings(current, currentEmail, api, profile, onSessionExpired, changeEmail)
            }
        }
        SettingsCard("微信推送通知") {
            AccountDataContent(wechat) { current -> WechatNotifications(current, api, wechat, onSessionExpired) }
        }
        SettingsCard("QQ 登录绑定") {
            AccountDataContent(qq) { current -> QqBindingSettings(current, api, qq, onSessionExpired) }
        }
        OutlinedButton(onClick = onSignOut, modifier = Modifier.fillMaxWidth()) { Text("退出登录") }
    }
}

@Composable
private fun ProfileSettings(
    profile: AccountProfile,
    currentEmail: String,
    api: AccountSettingsApi,
    state: AccountData<AccountProfile>,
    onSessionExpired: () -> Unit,
    changeEmail: suspend (String) -> String,
) {
    var newEmail by remember { mutableStateOf("") }
    var showPasswordForm by remember { mutableStateOf(false) }
    val emailAction = rememberAccountAction(onSessionExpired)
    val passwordAction = rememberAccountAction(onSessionExpired)
    val proposedEmail = newEmail.trim()
    val canUpdateEmail = accountEmailError(proposedEmail) == null && proposedEmail != currentEmail

    Text("登录与通知邮箱", style = MaterialTheme.typography.titleSmall)
    Text(currentEmail.ifBlank { "尚未设置邮箱" })
    if (profile.username.isNotBlank()) Text("用户名 ${profile.username}")
    OutlinedTextField(
        value = newEmail,
        onValueChange = { newEmail = it },
        label = { Text("新邮箱") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
        singleLine = true,
        enabled = !emailAction.busy,
        modifier = Modifier.fillMaxWidth(),
    )
    Button(enabled = canUpdateEmail && !emailAction.busy, onClick = {
        emailAction.run("邮箱已更新，下次登录请使用新邮箱。") {
            val updated = changeEmail(proposedEmail)
            state.update { it.copy(email = updated) }
            newEmail = ""
        }
    }) { Text("保存邮箱") }
    AccountActionFeedback(emailAction)
    OutlinedButton(enabled = !passwordAction.busy, onClick = { showPasswordForm = true }) {
        Text(if (profile.hasPassword) "修改登录密码" else "设置登录密码")
    }
    if (!showPasswordForm) AccountActionFeedback(passwordAction)

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { showPasswordForm = false }
    if (showPasswordForm) {
        UpdatePasswordDialog(profile.hasPassword, passwordAction, close = { showPasswordForm = false }) { current, new ->
            passwordAction.run("密码已更新。") {
                api.updatePassword(current, new)
                state.update { it.copy(hasPassword = true) }
                showPasswordForm = false
            }
        }
    }
}

@Composable
private fun UpdatePasswordDialog(
    hasPassword: Boolean,
    action: AccountAction,
    close: () -> Unit,
    save: (String, String) -> Unit,
) {
    var current by remember { mutableStateOf("") }
    var new by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    val valid = (!hasPassword || current.isNotEmpty()) && accountPasswordPattern.matches(new) && new == confirmation && current != new

    AlertDialog(
        onDismissRequest = { if (!action.busy) close() },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(if (hasPassword) "修改登录密码" else "设置登录密码") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (hasPassword) PasswordSettingField(current, { current = it }, "当前密码", action.busy)
                PasswordSettingField(new, { new = it }, "新密码", action.busy)
                PasswordSettingField(confirmation, { confirmation = it }, "确认新密码", action.busy)
                Text("至少 8 个字符，包含大写字母、小写字母和数字。")
                if (confirmation.isNotEmpty() && new != confirmation) Text("两次输入的密码不同。")
                if (current.isNotEmpty() && current == new) Text("新密码需与当前密码不同。")
                AccountActionFeedback(action)
            }
        },
        confirmButton = { TextButton(enabled = valid && !action.busy, onClick = { save(current, new) }) { Text("保存密码") } },
        dismissButton = { TextButton(enabled = !action.busy, onClick = close) { Text("取消") } },
    )
}

@Composable
private fun PasswordSettingField(value: String, change: (String) -> Unit, label: String, busy: Boolean) {
    OutlinedTextField(
        value = value,
        onValueChange = change,
        label = { Text(label) },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        enabled = !busy,
    )
}

@Composable
private fun QqBindingSettings(
    current: QqAccountBinding,
    api: AccountSettingsApi,
    state: AccountData<QqAccountBinding>,
    onSessionExpired: () -> Unit,
) {
    val action = rememberAccountAction(onSessionExpired)
    var confirming by remember { mutableStateOf(false) }
    val binding = current.binding
    when {
        !current.enabled -> Text("知学服务当前未开启 QQ 登录。")
        binding == null -> Text("当前账号未绑定 QQ。知学服务暂未接入 App 内绑定。")
        else -> {
            Text(binding.nickname.ifBlank { "QQ 用户" })
            if (binding.maskedOpenId.isNotBlank()) Text("OpenID ${binding.maskedOpenId}")
            if (binding.createdAt.isNotBlank()) Text("绑定于 ${settingsTimestamp(binding.createdAt)}")
            OutlinedButton(onClick = { confirming = true }, enabled = !action.busy) { Text("解绑 QQ") }
        }
    }
    AccountActionFeedback(action)
    if (confirming) {
        SettingsConfirmation("解绑 QQ", "解绑后，该 QQ 将无法直接登录此知学账号。", { confirming = false }) {
            confirming = false
            action.run("已解绑 QQ。") {
                api.unbindQq()
                state.update { it.copy(binding = null) }
            }
        }
    }
}

@Composable
private fun WechatNotifications(
    current: WechatSettings,
    api: AccountSettingsApi,
    state: AccountData<WechatSettings>,
    onSessionExpired: () -> Unit,
) {
    val action = rememberAccountAction(onSessionExpired)
    var uid by remember { mutableStateOf("") }
    var showQr by remember { mutableStateOf(false) }
    var confirmUnbind by remember { mutableStateOf(false) }

    if (!current.configured) {
        Text("知学服务当前未开启微信推送。")
        return
    }

    val applyBinding: (WechatBinding) -> Unit = { binding ->
        state.update { it.copy(bound = true, maskedUid = binding.maskedUid, enabled = true) }
        uid = ""
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("接收推送通知", Modifier.weight(1f))
        Switch(
            checked = current.enabled,
            enabled = !action.busy,
            onCheckedChange = { enabled ->
                action.run {
                    val updated = api.enableWechat(enabled)
                    state.update { it.copy(enabled = updated.enabled) }
                    when {
                        !updated.confirmed -> SettingsNotice("知学未确认这次微信推送设置更改。", error = true)
                        updated.enabled -> SettingsNotice("已开启微信推送。")
                        else -> SettingsNotice("已关闭微信推送。")
                    }
                }
            },
            modifier = Modifier.semantics { contentDescription = "接收推送通知" },
        )
    }
    if (current.bound) {
        Text(current.maskedUid.takeIf(String::isNotBlank)?.let { "已绑定 UID $it" } ?: "已绑定微信")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = !action.busy, onClick = {
                action.run("测试推送已发送，请查看微信。") { api.sendWechatTest() }
            }) { Text("发送测试推送") }
            OutlinedButton(enabled = !action.busy, onClick = { confirmUnbind = true }) { Text("解绑微信") }
        }
    } else {
        OutlinedButton(enabled = !action.busy, onClick = { showQr = true }) { Text("扫码关注绑定") }
        OutlinedTextField(
            value = uid,
            onValueChange = { uid = it },
            label = { Text("WxPusher UID") },
            supportingText = { Text("可从 WxPusher 的「我的 UID」复制。") },
            modifier = Modifier.fillMaxWidth(),
            enabled = !action.busy,
            singleLine = true,
        )
        Button(enabled = uid.isNotBlank() && !action.busy, onClick = {
            val submittedUid = uid.trim()
            action.run("已绑定微信。") { applyBinding(api.bindWechatByUid(submittedUid)) }
        }) { Text("绑定 UID") }
    }
    AccountActionFeedback(action)
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { showQr = false }
    if (showQr) {
        WechatQrDialog(api, onSessionExpired, close = { showQr = false }) { binding ->
            applyBinding(binding)
            action.notice = SettingsNotice("已绑定微信。")
            showQr = false
        }
    }
    if (confirmUnbind) {
        SettingsConfirmation("解绑微信", "解绑后，此微信将停止接收知学推送。", { confirmUnbind = false }) {
            confirmUnbind = false
            action.run("已解绑微信。") {
                api.unbindWechat()
                state.update { it.copy(bound = false, maskedUid = "", enabled = false) }
            }
        }
    }
}

@Composable
private fun WechatQrDialog(
    api: AccountSettingsApi,
    onSessionExpired: () -> Unit,
    close: () -> Unit,
    onBound: (WechatBinding) -> Unit,
) {
    var image by remember { mutableStateOf<ImageBitmap?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    val latestBound by rememberUpdatedState(onBound)
    val expire by rememberUpdatedState(onSessionExpired)
    LaunchedEffect(api) {
        try {
            val qr = api.startWechatQr()
            image = readWechatQr(qr.imageUrl)
            repeat(30) {
                delay(10_000)
                val binding = try {
                    api.wechatScanStatus(qr.code)
                } catch (error: StudyApiException) {
                    when (error.problem) {
                        ApiProblem.OFFLINE, ApiProblem.NETWORK, ApiProblem.SERVER, ApiProblem.RATE_LIMITED -> null
                        else -> throw error
                    }
                }
                if (binding != null) {
                    latestBound(binding)
                    return@LaunchedEffect
                }
            }
            image = null
            failure = "未检测到扫码。请重新生成二维码，或输入 UID 绑定。"
        } catch (error: StudyApiException) {
            if (error.problem == ApiProblem.SESSION_EXPIRED) expire()
            image = null
            failure = error.problem.message
        } catch (_: IOException) {
            failure = "二维码暂时无法显示，请重试或输入 UID 绑定。"
        }
    }
    AlertDialog(
        onDismissRequest = close,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("微信扫码绑定") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val qr = image
                when {
                    failure != null -> Text(failure.orEmpty(), color = MaterialTheme.colorScheme.error)
                    qr != null -> {
                        Image(qr, contentDescription = "微信推送绑定二维码", modifier = Modifier.size(216.dp))
                        Text("请用另一台设备的微信扫描二维码。")
                    }
                    else -> CircularProgressIndicator(Modifier.size(28.dp))
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("关闭") } },
    )
}

@Composable
private fun VaultPage(api: AccountSettingsApi, onSessionExpired: () -> Unit) {
    val vault = rememberAccountData(onSessionExpired, api::vaultItems)
    val action = rememberAccountAction(onSessionExpired)
    var displayed by remember { mutableStateOf<VaultItem?>(null) }
    var deleting by remember { mutableStateOf<VaultItem?>(null) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { displayed = null }

    ScrollPage {
        Text("平台账号密码会在密码登录成功后自动保存。")
        OutlinedButton(enabled = !action.busy && vault.value != LoadState.Loading, onClick = {
            displayed = null
            vault.reload()
        }) { Text("刷新密码夹") }
        AccountActionFeedback(action)
        AccountDataContent(vault, showRetry = false) { entries ->
            if (entries.isEmpty()) Text("还没有密码记录")
            entries.forEach { entry ->
                key(entry.id) {
                    SettingsCard(platformName(entry.platform)) {
                        Text(entry.username)
                        Text("••••••••")
                        if (entry.updatedAt.isNotBlank()) Text("最近更新 ${settingsTimestamp(entry.updatedAt)}")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(enabled = !action.busy, onClick = { displayed = entry }) { Text("显示密码") }
                            TextButton(enabled = !action.busy, onClick = { deleting = entry }) { Text("删除") }
                        }
                    }
                }
            }
        }
    }
    displayed?.let { entry ->
        val context = LocalContext.current
        AlertDialog(
            onDismissRequest = { displayed = null },
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            title = { Text("${platformName(entry.platform)}密码") },
            text = { Text(entry.password, fontFamily = FontFamily.Monospace, modifier = Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { displayed = null }) { Text("关闭") } },
            dismissButton = {
                TextButton(onClick = {
                    val copied = VaultPasswordClipboard.copy(context, entry.password)
                    displayed = null
                    action.notice = if (copied) SettingsNotice("已复制密码。")
                        else SettingsNotice("设备暂时无法复制密码。", error = true)
                }) { Text("复制密码") }
            },
        )
    }
    deleting?.let { entry ->
        SettingsConfirmation("删除密码记录", "删除「${platformName(entry.platform)} · ${entry.username}」保存的密码？", { deleting = null }) {
            deleting = null
            action.run("已删除密码记录。") {
                try {
                    api.deleteVaultItem(entry.id)
                } catch (error: StudyApiException) {
                    if (error.httpStatus != 404) throw error
                }
                vault.update { entries -> entries.filterNot { it.id == entry.id } }
            }
        }
    }
}

internal class AccountData<T> {
    var version by mutableStateOf(0)
        private set
    var value by mutableStateOf<LoadState<T>>(LoadState.Loading)

    fun reload() {
        value = LoadState.Loading
        version++
    }

    fun update(change: (T) -> T) {
        val current = value as? LoadState.Ready ?: return
        value = LoadState.Ready(change(current.value))
    }
}

@Composable
internal fun <T> rememberAccountData(onSessionExpired: () -> Unit, load: suspend () -> T): AccountData<T> {
    val state = remember { AccountData<T>() }
    val expire by rememberUpdatedState(onSessionExpired)
    val request by rememberUpdatedState(load)
    LaunchedEffect(state.version) {
        state.value = try {
            LoadState.Ready(request())
        } catch (error: StudyApiException) {
            if (error.problem == ApiProblem.SESSION_EXPIRED) expire()
            LoadState.Failed(error.problem.message, error.problem)
        }
    }
    return state
}

@Composable
internal fun <T> AccountDataContent(state: AccountData<T>, showRetry: Boolean = true, content: @Composable (T) -> Unit) {
    when (val value = state.value) {
        LoadState.Idle, LoadState.Loading -> CircularProgressIndicator(Modifier.size(24.dp))
        is LoadState.Failed -> {
            Text(value.message, color = MaterialTheme.colorScheme.error)
            if (showRetry) TextButton(onClick = state::reload) { Text("重试") }
        }
        is LoadState.Ready -> content(value.value)
    }
}

private data class SettingsNotice(val text: String, val error: Boolean = false)

private class AccountAction(private val scope: CoroutineScope, private val expired: () -> Unit) {
    var busy by mutableStateOf(false)
        private set
    var notice by mutableStateOf<SettingsNotice?>(null)

    fun run(success: String, submit: suspend () -> Unit) = run {
        submit()
        SettingsNotice(success)
    }

    fun run(submit: suspend () -> SettingsNotice) {
        if (busy) return
        busy = true
        notice = null
        scope.launch {
            try {
                notice = submit()
            } catch (error: StudyApiException) {
                if (error.problem == ApiProblem.SESSION_EXPIRED) expired()
                val message = if (error.problem == ApiProblem.INVALID_CREDENTIALS) {
                    "知学未接受本次更改，请核对填写的信息。"
                } else {
                    error.problem.message
                }
                notice = SettingsNotice(message, error = true)
            } finally {
                busy = false
            }
        }
    }
}

@Composable
private fun rememberAccountAction(onSessionExpired: () -> Unit): AccountAction {
    val scope = rememberCoroutineScope()
    val expire by rememberUpdatedState(onSessionExpired)
    return remember(scope) { AccountAction(scope) { expire() } }
}

@Composable
private fun AccountActionFeedback(action: AccountAction) {
    if (action.busy) CircularProgressIndicator(Modifier.size(24.dp))
    action.notice?.let { Text(it.text, color = if (it.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary) }
}

@Composable
private fun SettingsCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun SettingsConfirmation(title: String, message: String, close: () -> Unit, confirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = { Text(message) },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
        confirmButton = { TextButton(onClick = confirm) { Text(title, color = MaterialTheme.colorScheme.error) } },
    )
}

private fun platformName(platform: String): String =
    LearningPlatform.entries.firstOrNull { it.name.equals(platform, ignoreCase = true) }?.label ?: platform

private fun settingsTimestamp(raw: String): String = raw.replace('T', ' ').take(16)

private val accountPasswordPattern = Regex("(?s)^(?=.*[A-Z])(?=.*[a-z])(?=.*[0-9]).{8,}$")

private const val maxQrBytes = 512 * 1024
private val wechatQrHosts = setOf("study.iceleo.asia", "wxpusher.zjiecode.com", "mp.weixin.qq.com", "open.weixin.qq.com")

private suspend fun readWechatQr(rawUrl: String): ImageBitmap = withContext(Dispatchers.IO) {
    val url = try {
        URI("https://study.iceleo.asia/").resolve(rawUrl)
    } catch (_: IllegalArgumentException) {
        throw IOException("Invalid QR image URL")
    }
    if (url.scheme != "https" || url.host !in wechatQrHosts || url.rawUserInfo != null || url.port !in setOf(-1, 443)) {
        throw IOException("Invalid QR image URL")
    }
    val connection = url.toURL().openConnection() as HttpsURLConnection
    try {
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.connectTimeout = 8_000
        connection.readTimeout = 10_000
        connection.setRequestProperty("Accept", "image/png, image/jpeg, image/webp")
        if (connection.responseCode != 200) throw IOException("QR image unavailable")
        val bytes = connection.inputStream.use { input ->
            val buffer = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            while (true) {
                val count = input.read(chunk)
                if (count < 0) break
                if (buffer.size() + count > maxQrBytes) throw IOException("QR image too large")
                buffer.write(chunk, 0, count)
            }
            buffer.toByteArray()
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth !in 1..1024 || bounds.outHeight !in 1..1024) throw IOException("Invalid QR image size")
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() ?: throw IOException("Invalid QR image")
    } finally {
        connection.disconnect()
    }
}
