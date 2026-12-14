package asia.iceleo.study.ui.update

import android.content.ActivityNotFoundException
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale

@Composable
internal fun AppUpdate(model: UpdateViewModel, activity: ComponentActivity) {
    val state by model.state.collectAsStateWithLifecycle()
    LaunchedEffect(model) { model.check() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { model.check() }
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
    var launchFailure by remember(offer) { mutableStateOf(false) }
    val progress = state.percent
    AlertDialog(
        onDismissRequest = { model.dismiss() },
        properties = DialogProperties(dismissOnBackPress = !offer.required, dismissOnClickOutside = !offer.required),
        title = { Text(if (offer.required) "需要更新知学" else "知学 ${offer.name}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when (state.phase) {
                    UpdatePhase.AVAILABLE -> {
                        if (offer.required) Text("当前版本已停止支持，请更新至 ${offer.name} 后继续使用。")
                        offer.size?.let { Text("下载大小约 ${String.format(Locale.ROOT, "%.1f", it / 1048576.0)} MB") }
                        Text(
                            offer.changelog.ifBlank { "本次更新包含若干优化。" },
                            Modifier.heightIn(max = 144.dp).verticalScroll(rememberScrollState()),
                        )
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
                        "安装包已校验。若系统要求授权，请在设置中允许知学安装应用，返回后再次点「安装更新」。",
                    )
                    else -> Unit
                }
                state.message?.let { Text(it) }
                if (launchFailure) Text("无法打开系统安装界面，请检查手机的安装设置。")
            }
        },
        confirmButton = {
            when (state.phase) {
                UpdatePhase.AVAILABLE -> TextButton(onClick = model::startDownload) { Text("立即更新") }
                UpdatePhase.FAILED -> TextButton(onClick = { model.check(manual = true) }) { Text("重试") }
                UpdatePhase.READY -> TextButton(onClick = {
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
                }) { Text("安装更新") }
                else -> Unit
            }
        },
        dismissButton = {
            if (offer.required) {
                TextButton(onClick = { activity.finishAndRemoveTask() }) { Text("退出应用") }
            } else {
                TextButton(onClick = model::dismiss) {
                    Text(if (state.phase == UpdatePhase.DOWNLOADING) "后台下载" else "稍后")
                }
            }
        },
    )
}
