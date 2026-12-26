package asia.iceleo.study.ui.update

import android.content.ActivityNotFoundException
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import asia.iceleo.study.BuildConfig
import java.util.Locale
import kotlinx.coroutines.delay

@Composable
internal fun AppUpdate(
    state: UpdateUiState,
    model: UpdateViewModel,
    activity: ComponentActivity,
    content: @Composable () -> Unit,
) {
    LaunchedEffect(model) { model.check() }
    var canInstall by remember { mutableStateOf(activity.packageManager.canRequestPackageInstalls()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        canInstall = activity.packageManager.canRequestPackageInstalls()
        model.check()
    }
    // Re-evaluate even if the user leaves this screen open through the policy deadline.
    LaunchedEffect(state.requiredUntil, state.checking, state.phase) {
        val until = state.requiredUntil ?: return@LaunchedEffect
        if (!state.checking && state.phase != UpdatePhase.VERIFYING) {
            delay(model.timeUntilRefresh(until))
            model.check()
        }
    }
    if (state.blocksApp) {
        Surface(Modifier.fillMaxSize()) {}
    } else {
        content()
    }
    val offer = state.offer
    if (!state.visible || offer == null) {
        state.message?.let {
            AlertDialog(
                onDismissRequest = { model.clearMessage() },
                title = { Text("检查更新") },
                text = { Text(it) },
                confirmButton = { TextButton(onClick = { model.clearMessage() }) { Text("知道了") } },
            )
        }
        return
    }
    var launchFailure by remember(offer, canInstall) { mutableStateOf(false) }
    val progress = state.percent
    AlertDialog(
        onDismissRequest = { model.dismiss() },
        properties = DialogProperties(dismissOnBackPress = !offer.required, dismissOnClickOutside = !offer.required),
        title = { Text(if (offer.required) "需要更新知学" else "知学 ${offer.name}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (offer.required) {
                    Text(
                        "当前版本 ${BuildConfig.VERSION_NAME}  →  ${offer.name}",
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.titleSmall,
                    )
                }
                when (state.phase) {
                    UpdatePhase.AVAILABLE -> {
                        if (offer.required) Text("请更新到新版本后继续使用知学。")
                        offer.size?.let { Text("下载大小约 ${String.format(Locale.ROOT, "%.1f", it / 1048576.0)} MB") }
                        Text(offer.changelog.ifBlank { "本次更新包含若干优化。" })
                        if (!offer.required) {
                            Text("点「稍后」后，仍可在消息中心查看更新。", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    UpdatePhase.DOWNLOADING -> {
                        Text(if (progress == null) "正在下载更新…" else "正在下载更新 · $progress%")
                        if (progress == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                        else LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
                    }
                    UpdatePhase.VERIFYING -> {
                        Text("正在校验安装包…")
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    UpdatePhase.READY -> Text(
                        if (canInstall) "安装包已通过校验，可以安装更新。"
                        else "安装包已通过校验。请在系统设置中允许知学安装应用，返回后点「安装更新」。",
                    )
                    else -> Unit
                }
                state.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (launchFailure) Text("无法打开系统安装界面，请检查手机的安装设置。")
                if (offer.required && state.phase != UpdatePhase.VERIFYING) {
                    TextButton(enabled = !state.checking, onClick = { model.check(manual = true) }) {
                        Text(if (state.checking) "正在检查…" else "重新检查")
                    }
                }
            }
        },
        confirmButton = {
            when (state.phase) {
                UpdatePhase.AVAILABLE -> Button(enabled = !state.checking, onClick = model::startDownload) { Text("立即更新") }
                UpdatePhase.FAILED -> Button(enabled = !state.checking, onClick = {
                    if (offer.required) model.startDownload() else model.check(manual = true)
                }) { Text(if (offer.required) "重新下载" else "重试") }
                UpdatePhase.READY -> Button(enabled = !state.checking, onClick = {
                    launchFailure = try {
                        model.installIntent()?.let { activity.startActivity(it) }
                        false
                    } catch (_: ActivityNotFoundException) {
                        true
                    } catch (_: SecurityException) {
                        true
                    } catch (_: IllegalArgumentException) {
                        true
                    }
                }) { Text(if (canInstall) "安装更新" else "允许安装") }
                else -> Unit
            }
        },
        dismissButton = {
            if (offer.required) {
                TextButton(onClick = { activity.finishAndRemoveTask() }) { Text("退出应用") }
            } else {
                TextButton(onClick = model::dismiss) {
                    Text(
                        when (state.phase) {
                            UpdatePhase.DOWNLOADING -> "后台下载"
                            UpdatePhase.VERIFYING -> "后台校验"
                            else -> "稍后"
                        },
                    )
                }
            }
        },
    )
}
