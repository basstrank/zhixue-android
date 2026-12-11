package asia.iceleo.study.ui

import android.os.SystemClock
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import asia.iceleo.study.data.ApiProblem
import asia.iceleo.study.data.StudyApi
import asia.iceleo.study.data.StudyApiException
import asia.iceleo.study.data.StudyPage
import asia.iceleo.study.data.StudySession
import asia.iceleo.study.data.accountEmailError
import asia.iceleo.study.data.accountPasswordError
import asia.iceleo.study.data.accountUsernameError
import asia.iceleo.study.data.registerAccount
import asia.iceleo.study.data.registrationBonus
import asia.iceleo.study.data.registrationInvitation
import asia.iceleo.study.data.resetAccountPassword
import asia.iceleo.study.data.sendPasswordResetCode
import java.math.BigDecimal
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val RESET_CODE_COOLDOWN_MILLIS = 60_000L
private const val PASSWORD_REQUIREMENTS = "至少 8 个字符，包含大写字母、小写字母和数字。"

@Composable
internal fun AccountAccessScreen(
    page: StudyPage,
    api: StudyApi,
    onRegistered: (String, StudySession) -> Unit,
    onPasswordReset: (String) -> Unit,
) {
    ScrollPage(Modifier.imePadding()) {
        when (page) {
            StudyPage.REGISTER -> RegistrationForm(api, onRegistered)
            StudyPage.RECOVER_PASSWORD -> PasswordRecoveryForm(api, onPasswordReset)
            else -> error("Unexpected account access page: ${page.name}")
        }
    }
}

@Composable
private fun RegistrationForm(api: StudyApi, onRegistered: (String, StudySession) -> Unit) {
    var username by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var invitation by rememberSaveable { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var submitted by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var bonus by remember { mutableStateOf<BigDecimal?>(null) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current

    LaunchedEffect(api) {
        bonus = try {
            api.registrationBonus()
        } catch (_: StudyApiException) {
            null
        }
    }

    val submit: () -> Unit = submit@{
        if (busy) return@submit
        submitted = true
        error = null
        val inviteCode = registrationInvitation(invitation)
        if (accountUsernameError(username) != null || accountEmailError(email) != null ||
            accountPasswordError(password) != null || (invitation.isNotBlank() && inviteCode == null)
        ) return@submit
        val registrationEmail = email.trim()
        busy = true
        focus.clearFocus()
        scope.launch {
            try {
                val session = api.registerAccount(username, registrationEmail, password, inviteCode)
                password = ""
                onRegistered(registrationEmail, session)
            } catch (exception: StudyApiException) {
                error = exception.accessMessage("注册失败，请核对邮箱、用户名和邀请码后重试。")
            } finally {
                busy = false
            }
        }
    }

    bonus?.let {
        Text(
            "注册赠送 ${it.stripTrailingZeros().toPlainString()} R 点，有效期 30 天。",
            color = MaterialTheme.colorScheme.primary,
        )
    }
    AccessField(
        label = "用户名",
        value = username,
        onChange = { username = it },
        enabled = !busy,
        error = if (submitted) accountUsernameError(username) else null,
        hint = "3–30 位小写字母或数字。",
    )
    AccessField(
        label = "邮箱",
        value = email,
        onChange = { email = it },
        enabled = !busy,
        error = if (submitted) accountEmailError(email) else null,
        keyboardType = KeyboardType.Email,
    )
    AccessField(
        label = "密码",
        value = password,
        onChange = { password = it },
        enabled = !busy,
        error = if (submitted) accountPasswordError(password) else null,
        hint = PASSWORD_REQUIREMENTS,
        keyboardType = KeyboardType.Password,
        mask = !showPassword,
        trailing = { PasswordVisibilityButton(showPassword, !busy) { showPassword = !showPassword } },
    )
    AccessField(
        label = "邀请码（选填）",
        value = invitation,
        onChange = { invitation = it },
        enabled = !busy,
        error = if (submitted && invitation.isNotBlank() && registrationInvitation(invitation) == null) {
            "请输入邀请码或有效的知学邀请链接。"
        } else null,
        hint = "也可粘贴知学邀请链接。",
        onDone = submit,
    )
    error?.let { AccessError(it) }
    Button(onClick = submit, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
        Text(if (busy) "正在创建…" else "创建知学账号")
    }
}

private enum class PasswordRecoveryOperation { SENDING, RESETTING }

@Composable
private fun PasswordRecoveryForm(api: StudyApi, onPasswordReset: (String) -> Unit) {
    var email by rememberSaveable { mutableStateOf("") }
    var codeSent by rememberSaveable { mutableStateOf(false) }
    var completed by rememberSaveable { mutableStateOf(false) }
    var cooldownUntil by rememberSaveable { mutableLongStateOf(0L) }
    var code by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var sendAttempted by remember { mutableStateOf(false) }
    var resetAttempted by remember { mutableStateOf(false) }
    var operation by remember { mutableStateOf<PasswordRecoveryOperation?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current

    var secondsLeft by remember(cooldownUntil) { mutableIntStateOf(cooldownSeconds(cooldownUntil)) }
    LaunchedEffect(cooldownUntil) {
        while (secondsLeft > 0) {
            delay(1_000L)
            secondsLeft = cooldownSeconds(cooldownUntil)
        }
    }

    val send: () -> Unit = send@{
        if (operation != null || cooldownSeconds(cooldownUntil) > 0) return@send
        sendAttempted = true
        error = null
        if (accountEmailError(email) != null) return@send
        operation = PasswordRecoveryOperation.SENDING
        focus.clearFocus()
        scope.launch {
            try {
                api.sendPasswordResetCode(email)
                cooldownUntil = SystemClock.elapsedRealtime() + RESET_CODE_COOLDOWN_MILLIS
                codeSent = true
                code = ""
                resetAttempted = false
            } catch (exception: StudyApiException) {
                if (exception.problem == ApiProblem.RATE_LIMITED) {
                    cooldownUntil = SystemClock.elapsedRealtime() + RESET_CODE_COOLDOWN_MILLIS
                }
                error = exception.accessMessage("验证码发送失败，请核对注册邮箱后重试。")
            } finally {
                operation = null
            }
        }
    }
    val reset: () -> Unit = reset@{
        if (operation != null || !codeSent || completed) return@reset
        resetAttempted = true
        error = null
        if (code.isBlank() || accountPasswordError(password) != null || password != confirmation) return@reset
        operation = PasswordRecoveryOperation.RESETTING
        focus.clearFocus()
        scope.launch {
            try {
                api.resetAccountPassword(email, code, password)
                completed = true
                code = ""
                password = ""
                confirmation = ""
            } catch (exception: StudyApiException) {
                error = exception.accessMessage("重置失败，请核对验证码。验证码过期时可重新发送。")
            } finally {
                operation = null
            }
        }
    }

    if (completed) {
        Text("密码重置成功", style = MaterialTheme.typography.titleLarge)
        Text("请使用新密码登录知学。")
        Button(onClick = { onPasswordReset(email.trim()) }, modifier = Modifier.fillMaxWidth()) {
            Text("去登录")
        }
        return
    }

    Text(
        if (codeSent) "验证码已发送，请查收邮箱，也可查看垃圾邮件。"
        else "输入注册邮箱以接收验证码。",
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
    AccessField(
        label = "注册邮箱",
        value = email,
        onChange = { email = it },
        enabled = operation == null && !codeSent,
        error = if (sendAttempted) accountEmailError(email) else null,
        keyboardType = KeyboardType.Email,
        onDone = if (codeSent) null else send,
    )
    if (codeSent) {
        AccessField(
            label = "邮箱验证码",
            value = code,
            onChange = { code = it },
            enabled = operation == null,
            error = "请输入验证码。".takeIf { resetAttempted && code.isBlank() },
            keyboardType = KeyboardType.Number,
        )
        AccessField(
            label = "新密码",
            value = password,
            onChange = { password = it },
            enabled = operation == null,
            error = if (resetAttempted) accountPasswordError(password) else null,
            hint = PASSWORD_REQUIREMENTS,
            keyboardType = KeyboardType.Password,
            mask = !showPassword,
            trailing = {
                PasswordVisibilityButton(showPassword, operation == null) { showPassword = !showPassword }
            },
        )
        AccessField(
            label = "确认新密码",
            value = confirmation,
            onChange = { confirmation = it },
            enabled = operation == null,
            error = "两次输入的密码不一致。".takeIf { resetAttempted && password != confirmation },
            keyboardType = KeyboardType.Password,
            mask = !showPassword,
            onDone = reset,
        )
    }
    error?.let { AccessError(it) }
    val sendLabel = when {
        operation == PasswordRecoveryOperation.SENDING -> "正在发送…"
        secondsLeft > 0 -> "重新发送（${secondsLeft} 秒）"
        codeSent -> "重新发送验证码"
        else -> "发送验证码"
    }
    val canSend = operation == null && secondsLeft == 0
    if (codeSent) {
        Button(onClick = reset, enabled = operation == null, modifier = Modifier.fillMaxWidth()) {
            Text(if (operation == PasswordRecoveryOperation.RESETTING) "正在重置…" else "重置密码")
        }
        TextButton(onClick = send, enabled = canSend, modifier = Modifier.fillMaxWidth()) {
            Text(sendLabel)
        }
    } else {
        Button(onClick = send, enabled = canSend, modifier = Modifier.fillMaxWidth()) {
            Text(sendLabel)
        }
    }
}

private fun cooldownSeconds(until: Long): Int =
    ((until - SystemClock.elapsedRealtime()).coerceAtLeast(0L) + 999L).div(1_000L).toInt()

@Composable
private fun AccessField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    enabled: Boolean,
    error: String? = null,
    hint: String? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    mask: Boolean = false,
    onDone: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val supportingText = error ?: hint
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        modifier = Modifier.fillMaxWidth(),
        enabled = enabled,
        singleLine = true,
        isError = error != null,
        supportingText = if (supportingText != null) ({ Text(supportingText) }) else null,
        keyboardOptions = KeyboardOptions(
            keyboardType = keyboardType,
            imeAction = if (onDone == null) ImeAction.Next else ImeAction.Done,
            autoCorrectEnabled = false,
        ),
        keyboardActions = if (onDone == null) KeyboardActions.Default else KeyboardActions(onDone = { onDone() }),
        visualTransformation = if (mask) PasswordVisualTransformation() else VisualTransformation.None,
        trailingIcon = trailing,
    )
}

@Composable
private fun PasswordVisibilityButton(shown: Boolean, enabled: Boolean, toggle: () -> Unit) {
    TextButton(onClick = toggle, enabled = enabled) { Text(if (shown) "隐藏密码" else "显示密码") }
}

@Composable
private fun AccessError(message: String) {
    Text(
        message,
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.error,
    )
}

private fun StudyApiException.accessMessage(rejected: String): String = when (problem) {
    ApiProblem.INVALID_CREDENTIALS, ApiProblem.REJECTED -> rejected
    else -> problem.message
}
