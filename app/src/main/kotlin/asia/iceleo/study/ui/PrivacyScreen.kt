package asia.iceleo.study.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import asia.iceleo.study.BuildConfig

@Composable
internal fun PrivacyScreen() {
    ScrollPage {
        PrivacySection("应用信息") {
            Text("知学 ${BuildConfig.VERSION_NAME}（版本代码 ${BuildConfig.VERSION_CODE}）")
            Text("应用包名 ${BuildConfig.APPLICATION_ID}")
        }
        PrivacySection("账号与学习数据") {
            Text("应用通过 HTTPS 连接知学服务。登录、账号设置和反馈会发送您提交的信息。学习服务和 R 点钱包会读取与账号关联的课程、签到、任务和交易记录。")
            Text("连接学习通、智慧树或智慧职教时，应用通过知学服务提交您填写的授权信息，或显示供相应平台扫描的授权二维码。")
        }
        PrivacySection("设备上的数据") {
            Text("登录邮箱和会话凭据使用 Android Keystore 加密，保存在应用的非备份目录。退出登录或确认会话失效时会清除登录缓存。外观设置保存在此设备。")
            Text("学习通、智慧树和智慧职教最近一次成功加载的课程列表加密保存在此设备。网络错误或连接超时时，同一登录会话可查看 7 天内的缓存。退出登录会清除课程缓存，重新连接平台账号时会清除该平台的缓存。")
            Text("设备数据库按登录会话保存课程标识和最近的任务编号，供重启后查看。创建结果待核实时需先查看任务记录。退出登录会清除当前会话的任务回执。")
            Text("消息中心按登录会话记录已读状态。版本更新提醒保存在本机，检查更新时会向知学核实最新版本。")
            Text("课程截止提醒定期读取课程列表。本机补充的日期、完成标记和提醒记录仅保存在此设备，退出登录时清除。")
            Text("添加桌面小组件后，系统会定期刷新任务和待签到数量。桌面只显示汇总、预计完成时间和刷新状态，退出登录会清空。")
            Text("从密码夹复制的密码会被标记为敏感。30 秒到期后，知学会在系统允许访问剪贴板时清理这条内容。")
        }
        PrivacySection("应用权限") {
            Text("访问网络（INTERNET）用于连接知学服务。查看网络状态（ACCESS_NETWORK_STATE）用于提示离线状态和支持重试。")
            Text("位置签到会在您点选获取当前位置后请求位置权限。设备位置随您确认的签到一起提交。拍照签到使用系统相机，拍摄结果随签到提交。")
            Text("添加反馈截图时，系统照片选择器只向应用提供您选中的图片。图片随反馈一起提交。")
            Text("通知权限用于在后台提醒课程完成和即将截止。关闭权限后，仍可在应用内查看消息。")
            Text("AndroidX 声明一项应用内部的签名级权限，用于限制动态广播接收器的访问。")
        }
        PrivacySection("SDK 与组件") {
            Text("Jetpack Compose 和 Material 3 用于界面显示。AndroidX Activity、Lifecycle 和 Navigation 用于照片选择、页面状态及导航。")
            Text("当前版本未集成广告、行为分析或第三方崩溃上报 SDK。")
        }
    }
}

@Composable
private fun PrivacySection(title: String, content: @Composable ColumnScope.() -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, modifier = Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}
