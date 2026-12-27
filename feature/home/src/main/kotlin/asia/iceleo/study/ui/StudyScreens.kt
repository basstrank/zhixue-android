package asia.iceleo.study.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.ShoppingCart
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import asia.iceleo.study.data.LearningPage
import asia.iceleo.study.data.StudyPage

private val learningServices = LearningPage.entries.groupBy { it.platform }
private val accountLinks = listOf(
    StudyPage.WALLET, StudyPage.SHOP, StudyPage.SHOP_ORDERS, StudyPage.VAULT, StudyPage.INVITE,
    StudyPage.ACCOUNT, StudyPage.FEEDBACK, StudyPage.PRIVACY,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccountStatusHeader(title: String, openPage: (StudyPage) -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Column(Modifier.align(Alignment.CenterVertically)) { PageTitle(title) }
        TextButton(onClick = { openPage(StudyPage.ACCOUNT_STATUS) }) {
            Icon(Icons.Outlined.AccountCircle, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(StudyPage.ACCOUNT_STATUS.title, Modifier.padding(start = 6.dp))
        }
    }
}

@Composable
fun ServicesScreen(openPage: (StudyPage) -> Unit) {
    ScrollPage {
        AccountStatusHeader("学习服务", openPage)
        learningServices.forEach { (platform, links) ->
            SectionTitle(platform.label)
            Surface(shape = MaterialTheme.shapes.medium) {
                Column {
                    links.forEachIndexed { index, link ->
                        if (index > 0) EntryDivider()
                        val title = if (link.attendance) "签到记录" else "课程与章节"
                        EntryRow(title, link.page.icon) { openPage(link.page) }
                        if (link.page == StudyPage.CHAOXING_ATTENDANCE) {
                            EntryDivider()
                            EntryRow("代签", link.page.icon) { openPage(StudyPage.CHAOXING_SIGN_SHARE) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AccountScreen(
    email: String,
    openPage: (StudyPage) -> Unit,
    signOut: () -> Unit,
    appearance: StudyAppearance,
    changeAppearance: (StudyAppearance) -> Unit,
    checkForUpdate: (() -> Unit)? = null,
    addWidget: (() -> Unit)? = null,
) {
    ScrollPage {
        AccountStatusHeader("我的", openPage)
        StudyHero {
            Row(
                modifier = Modifier.fillMaxWidth().padding(20.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.AccountCircle, contentDescription = null, modifier = Modifier.size(48.dp))
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("当前知学账号", style = MaterialTheme.typography.labelLarge)
                    Text(email, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
        SectionTitle("账户服务")
        ServiceLinks(accountLinks, openPage)
        SectionTitle("帮助")
        Surface(shape = MaterialTheme.shapes.medium) {
            Column {
                EntryRow("网站公告", Icons.Outlined.Notifications) { openPage(StudyPage.ANNOUNCEMENTS) }
                EntryDivider()
                EntryRow(StudyPage.TUTORIAL.title, Icons.Outlined.Info) { openPage(StudyPage.TUTORIAL) }
                checkForUpdate?.let {
                    EntryDivider()
                    EntryRow("检查更新", Icons.Outlined.Refresh, it)
                }
            }
        }
        SectionTitle("外观")
        addWidget?.let {
            Surface(shape = MaterialTheme.shapes.medium) {
                EntryRow("添加桌面小组件", Icons.Outlined.DateRange, it)
            }
        }
        AppearanceOptions(appearance, changeAppearance)
        OutlinedButton(onClick = signOut, modifier = Modifier.fillMaxWidth()) { Text("退出登录") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppearanceOptions(
    appearance: StudyAppearance,
    changeAppearance: (StudyAppearance) -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StudyAppearance.entries.forEach { option ->
            FilterChip(
                selected = option == appearance,
                onClick = { changeAppearance(option) },
                label = { Text(option.label) },
            )
        }
    }
}

@Composable
fun TutorialScreen(openPage: (StudyPage) -> Unit) {
    ScrollPage {
        SectionTitle("登录和账号")
        Text("使用知学邮箱和密码登录。可以在登录页创建账号或找回密码，在「我的」修改邮箱和密码。")
        OutlinedButton(onClick = { openPage(StudyPage.ACCOUNT) }) { Text("打开账号设置") }

        SectionTitle("学习服务")
        Text("在「学习服务」中选择平台，打开「课程与章节」。按提示登录平台后，选择课程并设置学习配置。打开「任务记录」可查看任务进度和执行日志。")
        Text("在学习通或智慧职教的「签到记录」中选择待签到活动，按提示提交，查看签到结果。")

        SectionTitle("R 点钱包")
        Text("钱包可查看余额、账变和充值记录。持有兑换码时，选择「充值与兑换」提交。")
        OutlinedButton(onClick = { openPage(StudyPage.WALLET) }) { Text("打开 R 点钱包") }

        SectionTitle("反馈")
        Text("遇到问题可在「反馈与建议」描述操作过程，附上截图，并在提交后查看记录。")
        OutlinedButton(onClick = { openPage(StudyPage.FEEDBACK) }) { Text("写反馈") }
    }
}

@Composable
internal fun ServiceLinks(pages: List<StudyPage>, openPage: (StudyPage) -> Unit) {
    Surface(shape = MaterialTheme.shapes.medium) {
        Column {
            pages.forEachIndexed { index, page ->
                if (index > 0) EntryDivider()
                val title = if (page == StudyPage.ANNOUNCEMENTS) "网站公告" else page.title
                EntryRow(title, page.icon) { openPage(page) }
            }
        }
    }
}

private val StudyPage.icon: ImageVector
    get() = when (this) {
        StudyPage.CHAOXING_COURSES, StudyPage.ZHIHUISHU_COURSES, StudyPage.ICVE_COURSES -> Icons.Outlined.PlayArrow
        StudyPage.CHAOXING_ATTENDANCE, StudyPage.ICVE_ATTENDANCE -> Icons.Outlined.DateRange
        StudyPage.SHOP -> Icons.Outlined.ShoppingCart
        StudyPage.WALLET -> Icons.Outlined.Star
        StudyPage.VAULT, StudyPage.PRIVACY -> Icons.Outlined.Lock
        StudyPage.SHOP_ORDERS -> Icons.AutoMirrored.Outlined.List
        StudyPage.INVITE -> Icons.Outlined.Share
        StudyPage.ACCOUNT -> Icons.Outlined.Settings
        StudyPage.FEEDBACK -> Icons.Outlined.Edit
        StudyPage.ANNOUNCEMENTS -> Icons.Outlined.Notifications
        else -> Icons.Outlined.Info
    }

@Composable
private fun EntryDivider() {
    HorizontalDivider(Modifier.padding(start = 62.dp, end = 16.dp), thickness = 0.5.dp)
}

@Composable
private fun EntryRow(title: String, icon: ImageVector, click: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = click)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            shape = MaterialTheme.shapes.small,
            color = colors.secondaryContainer,
            contentColor = colors.onSecondaryContainer,
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.padding(7.dp).size(20.dp))
        }
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Icon(
            Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = colors.outline,
            modifier = Modifier.size(20.dp),
        )
    }
}
