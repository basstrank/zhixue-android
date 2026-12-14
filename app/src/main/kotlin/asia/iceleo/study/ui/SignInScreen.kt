package asia.iceleo.study.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import asia.iceleo.study.R
import asia.iceleo.study.data.StudyPage
import asia.iceleo.study.data.accountEmailError

@Composable
internal fun SignInScreen(
    state: SessionState.SignedOut,
    signIn: (String, String) -> Unit,
    openPage: (StudyPage) -> Unit,
    modifier: Modifier = Modifier,
) {
    var email by rememberSaveable { mutableStateOf(state.email) }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var submitted by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val emailError = if (submitted) accountEmailError(email) else null
    val passwordError = submitted && password.isEmpty()
    val submit: () -> Unit = {
        submitted = true
        if (!state.busy && accountEmailError(email) == null && password.isNotEmpty()) {
            focus.clearFocus()
            signIn(email.trim(), password)
        }
    }

    ScrollPage(modifier.imePadding()) {
        StudyHero {
            Column(
                Modifier.fillMaxWidth().padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_study),
                    contentDescription = null,
                    modifier = Modifier.size(48.dp),
                )
                PageTitle("登录知学")
            }
        }
        Column(
            Modifier.fillMaxWidth().padding(top = 6.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            OutlinedTextField(
                modifier = Modifier.fillMaxWidth(),
                value = email,
                onValueChange = { email = it },
                label = { Text("邮箱") },
                leadingIcon = { Icon(Icons.Outlined.MailOutline, contentDescription = null) },
                shape = MaterialTheme.shapes.small,
                singleLine = true,
                enabled = !state.busy,
                isError = emailError != null,
                supportingText = if (emailError != null) ({ Text(emailError) }) else null,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Email,
                    imeAction = ImeAction.Next,
                ),
            )
            OutlinedTextField(
                modifier = Modifier.fillMaxWidth(),
                value = password,
                onValueChange = { password = it },
                label = { Text("密码") },
                leadingIcon = { Icon(Icons.Outlined.Lock, contentDescription = null) },
                shape = MaterialTheme.shapes.small,
                singleLine = true,
                enabled = !state.busy,
                isError = passwordError,
                supportingText = if (passwordError) ({ Text("请输入密码。") }) else null,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                visualTransformation = if (showPassword) VisualTransformation.None
                    else PasswordVisualTransformation(),
                trailingIcon = {
                    TextButton(onClick = { showPassword = !showPassword }) {
                        Text(if (showPassword) "隐藏" else "显示")
                    }
                },
            )
            state.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(
                onClick = submit,
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                shape = MaterialTheme.shapes.medium,
            ) {
                if (state.busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text("登录中", Modifier.padding(start = 8.dp))
                } else {
                    Text("登录")
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { openPage(StudyPage.REGISTER) }, enabled = !state.busy) { Text("创建账号") }
                TextButton(onClick = { openPage(StudyPage.RECOVER_PASSWORD) }, enabled = !state.busy) { Text("找回密码") }
            }
            TextButton(
                onClick = { openPage(StudyPage.PRIVACY) },
                enabled = !state.busy,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            ) {
                Text("隐私与权限", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
