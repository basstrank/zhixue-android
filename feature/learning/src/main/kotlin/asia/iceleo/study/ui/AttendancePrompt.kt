package asia.iceleo.study.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import asia.iceleo.study.data.AttendanceEntry
import asia.iceleo.study.data.AttendanceProof
import asia.iceleo.study.data.AttendanceTarget
import asia.iceleo.study.data.ChaoxingSignType
import asia.iceleo.study.data.isValidFor
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.launch

@Composable
fun AttendancePrompt(
    submit: (AttendanceTarget, String, String, AttendanceProof) -> Boolean,
    content: @Composable ((AttendanceEntry) -> Unit) -> Unit,
) {
    var selected by remember { mutableStateOf<AttendanceEntry?>(null) }
    content { entry -> selected = entry }

    val entry = selected ?: return
    val target = entry.target ?: return
    var username by remember(target) { mutableStateOf("") }
    var password by remember(target) { mutableStateOf("") }
    val requiresCredentials = target is AttendanceTarget.Chaoxing
    val type = (target as? AttendanceTarget.Chaoxing)?.type ?: ChaoxingSignType.NORMAL
    var evidence by remember(target) { mutableStateOf<AttendanceProof>(AttendanceProof.None) }
    var evidenceNotice by remember(target) { mutableStateOf<String?>(null) }
    var readingLocation by remember(target) { mutableStateOf(false) }
    var locationReadAt by remember(target) { mutableStateOf(0L) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val readLocation: () -> Unit = {
        if (!readingLocation) {
            readingLocation = true
            evidence = AttendanceProof.None
            evidenceNotice = null
            scope.launch {
                val position = currentAttendanceLocation(context)
                if (position != null) {
                    evidence = position
                    locationReadAt = SystemClock.elapsedRealtime()
                } else {
                    evidenceNotice = "未获取到可用的当前位置，请确认已开启定位后重试。"
                }
                readingLocation = false
            }
        }
    }
    val locationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (context.hasPreciseAttendanceLocation()) readLocation()
        else evidenceNotice = "请授权精确位置后再获取签到位置。"
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap ->
        if (bitmap != null) {
            val photo = ByteArrayOutputStream().use { buffer ->
                if (bitmap.compress(Bitmap.CompressFormat.JPEG, 85, buffer)) {
                    AttendanceProof.Photo(Base64.encodeToString(buffer.toByteArray(), Base64.NO_WRAP))
                } else AttendanceProof.None
            }
            evidence = photo
            evidenceNotice = if (photo.isValidFor(type)) null else "照片不可用，请重新拍摄。"
        }
    }
    AlertDialog(
        onDismissRequest = { selected = null },
        title = { Text("提交本人签到") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(entry.title)
                if (requiresCredentials) {
                    Text("请使用当前学习通平台账号，按课堂要求完成${type.label}。")
                    OutlinedTextField(username, { username = it }, label = { Text("学习通账号") }, singleLine = true)
                    OutlinedTextField(
                        password, { password = it }, label = { Text("学习通密码") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                    )
                    when (type) {
                        ChaoxingSignType.NORMAL -> Unit
                        ChaoxingSignType.LOCATION -> {
                            TextButton(enabled = !readingLocation, onClick = {
                                if (context.hasPreciseAttendanceLocation()) readLocation()
                                else locationPermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                            }) {
                                Text(when {
                                    readingLocation -> "正在获取当前位置…"
                                    evidence is AttendanceProof.Position -> "已获取当前位置，重新定位"
                                    else -> "获取当前位置"
                                })
                            }
                        }
                        ChaoxingSignType.PHOTO -> TextButton(onClick = {
                            try {
                                camera.launch(null)
                            } catch (_: ActivityNotFoundException) {
                                evidenceNotice = "此设备无法打开相机。"
                            }
                        }) { Text(if (evidence is AttendanceProof.Photo) "已拍摄，重新拍照" else "拍摄签到照片") }
                        ChaoxingSignType.QR_CODE, ChaoxingSignType.GESTURE, ChaoxingSignType.CODE -> {
                            val label = when (type) {
                                ChaoxingSignType.GESTURE -> "老师公布的手势编码"
                                ChaoxingSignType.CODE -> "老师公布的签到码"
                                else -> "现场二维码内容"
                            }
                            OutlinedTextField(
                                (evidence as? AttendanceProof.Challenge)?.value.orEmpty(),
                                { evidence = AttendanceProof.Challenge(it.take(4096)) },
                                label = { Text(label) }, singleLine = true,
                            )
                        }
                    }
                    evidenceNotice?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                } else {
                    Text("将为当前智慧职教账号提交这项签到，结果以平台返回为准。")
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !requiresCredentials || (username.isNotBlank() && password.isNotEmpty() && evidence.isValidFor(type)),
                onClick = {
                    if (evidence is AttendanceProof.Position && SystemClock.elapsedRealtime() - locationReadAt > 30_000) {
                        evidence = AttendanceProof.None
                        evidenceNotice = "位置已过期，请重新定位。"
                    } else {
                        if (submit(target, username, password, evidence)) selected = null
                        else evidenceNotice = "活动状态已变化，或已有签到正在提交。请核对活动后再试。"
                    }
                },
            ) { Text("确认签到") }
        },
        dismissButton = { TextButton(onClick = { selected = null }) { Text("取消") } },
    )
}

@Composable
fun AttendanceFeedback(submission: AttendanceSubmission, onReconcile: (() -> Unit)? = null) {
    val (message, error) = when (val result = submission.result) {
        LoadState.Loading -> "正在提交签到…" to false
        is LoadState.Ready -> result.value.message to !result.value.signed
        is LoadState.Failed -> result.message to true
        LoadState.Idle -> return
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            message,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
        )
        if (onReconcile != null && submission.unconfirmed) {
            TextButton(onClick = onReconcile) { Text("已核对记录，本次未签到，允许重新提交") }
        }
    }
}
