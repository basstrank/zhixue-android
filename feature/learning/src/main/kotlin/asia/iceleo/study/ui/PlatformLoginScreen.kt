package asia.iceleo.study.ui

import android.graphics.BitmapFactory
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import asia.iceleo.study.data.LearningPlatform
import asia.iceleo.study.data.VaultItem

@Composable
fun PlatformLoginScreen(
    platform: LearningPlatform,
    state: LoadState<PlatformLoginResult>,
    signIn: (String, String) -> Unit,
    startQrLogin: () -> Unit,
    resetLogin: () -> Unit,
    loadVault: (suspend () -> List<VaultItem>)? = null,
    onSessionExpired: () -> Unit = {},
) {
    var passwordMode by rememberSaveable(platform) { mutableStateOf(platform != LearningPlatform.ICVE) }
    ScrollPage(Modifier.imePadding()) {
        if (platform != LearningPlatform.ICVE) {
            Surface(shape = MaterialTheme.shapes.medium) {
                TabRow(selectedTabIndex = if (passwordMode) 0 else 1, divider = {}) {
                    listOf("账号密码", "扫码登录").forEachIndexed { index, label ->
                        val passwordTab = index == 0
                        Tab(
                            selected = passwordMode == passwordTab,
                            enabled = state != LoadState.Loading,
                            onClick = {
                                if (passwordMode != passwordTab) {
                                    resetLogin()
                                    passwordMode = passwordTab
                                }
                            },
                            text = { Text(label) },
                        )
                    }
                }
            }
        }
        Surface(modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large) {
            Column(
                modifier = Modifier.animateContentSize().padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (passwordMode) PlatformPasswordForm(platform, state, signIn, loadVault, onSessionExpired)
                else QrLoginContent(platform.label, state, startQrLogin)
            }
        }
    }
}

@Composable
private fun PlatformPasswordForm(
    platform: LearningPlatform,
    state: LoadState<PlatformLoginResult>,
    signIn: (String, String) -> Unit,
    loadVault: (suspend () -> List<VaultItem>)?,
    onSessionExpired: () -> Unit,
) {
    val platformLabel = platform.label
    var username by remember(platform) { mutableStateOf("") }
    var password by remember(platform) { mutableStateOf("") }
    var showVault by remember(platform) { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val loading = state == LoadState.Loading
    val canSubmit = !loading && username.isNotBlank() && password.isNotEmpty()
    val submit = {
        if (canSubmit) {
            focus.clearFocus()
            signIn(username.trim(), password)
        }
    }

    OutlinedTextField(
        value = username,
        onValueChange = { username = it },
        label = { Text("${platformLabel}账号") },
        leadingIcon = { Icon(Icons.Outlined.AccountCircle, contentDescription = null) },
        shape = MaterialTheme.shapes.small,
        singleLine = true,
        enabled = !loading,
        modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next, autoCorrectEnabled = false),
    )
    OutlinedTextField(
        value = password,
        onValueChange = { password = it },
        label = { Text("${platformLabel}密码") },
        leadingIcon = { Icon(Icons.Outlined.Lock, contentDescription = null) },
        shape = MaterialTheme.shapes.small,
        singleLine = true,
        enabled = !loading,
        modifier = Modifier.fillMaxWidth(),
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { submit() }),
    )
    if (state is LoadState.Failed) {
        Text(state.message, color = MaterialTheme.colorScheme.error)
    }
    Button(onClick = submit, enabled = canSubmit, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(if (loading) "正在登录…" else "登录$platformLabel")
    }
    if (loadVault != null) {
        OutlinedButton(
            onClick = {
                focus.clearFocus()
                showVault = true
            },
            enabled = !loading,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) { Text("从密码夹填充") }
        if (showVault) {
            val saved = rememberAccountData(onSessionExpired) {
                loadVault().filter { it.platform.equals(platform.name, ignoreCase = true) && it.password.isNotEmpty() }
            }
            AlertDialog(
                onDismissRequest = { showVault = false },
                title = { Text("选择${platformLabel}账号") },
                text = {
                    Column {
                        AccountDataContent(saved) { entries ->
                            if (entries.isEmpty()) {
                                Text("密码夹里还没有可填充的${platformLabel}账号。")
                            } else {
                                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 240.dp)) {
                                    items(entries, key = VaultItem::id) { item ->
                                        TextButton(onClick = {
                                            username = item.username
                                            password = item.password
                                            showVault = false
                                        }) { Text(item.username) }
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { showVault = false }) { Text("取消") } },
            )
        }
    }
}

@Composable
private fun ColumnScope.QrLoginContent(
    platformLabel: String,
    state: LoadState<PlatformLoginResult>,
    startQrLogin: () -> Unit,
) {
    val code = (state as? LoadState.Ready)?.value as? PlatformLoginResult.ScanCode
    val image = remember(code?.image) { code?.image?.toQrBitmap() }
    if (code?.scanned == true) {
        Text(
            "已扫码，请在 $platformLabel App 确认。",
            modifier = Modifier.align(Alignment.CenterHorizontally),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.tertiary,
        )
    } else {
        Text(
            "请用 $platformLabel App 扫码授权。",
            modifier = Modifier.align(Alignment.CenterHorizontally),
            style = MaterialTheme.typography.titleSmall,
        )
    }
    if (image != null) {
        Image(
            bitmap = image,
            contentDescription = "${platformLabel}登录二维码",
            modifier = Modifier.align(Alignment.CenterHorizontally).background(Color.White).padding(10.dp).size(240.dp),
        )
    } else if (code != null) {
        Text("无法读取二维码图片，请重新生成。", color = MaterialTheme.colorScheme.error)
    }
    if (state is LoadState.Failed) {
        Text(state.message, color = MaterialTheme.colorScheme.error)
    }
    Button(
        onClick = startQrLogin,
        enabled = state != LoadState.Loading,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) {
        Text(when (state) {
            LoadState.Idle -> "生成二维码"
            LoadState.Loading -> "正在生成二维码…"
            else -> "重新生成二维码"
        })
    }
}

private fun ByteArray.toQrBitmap(): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(this, 0, size, bounds)
    if (bounds.outWidth !in 1..1024 || bounds.outHeight !in 1..1024 || bounds.outMimeType != "image/png") {
        return null
    }
    return BitmapFactory.decodeByteArray(this, 0, size)?.asImageBitmap()
}
