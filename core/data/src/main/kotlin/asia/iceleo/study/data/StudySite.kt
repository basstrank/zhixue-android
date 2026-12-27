package asia.iceleo.study.data

import java.net.URI
import java.net.URISyntaxException
import java.util.UUID

internal const val STUDY_REGISTER_PATH = "/register"

enum class StudyPage(val title: String) {
    DASHBOARD("工作台"),
    CHAOXING_COURSES("学习通课程"),
    CHAOXING_ATTENDANCE("学习通签到记录"),
    CHAOXING_SIGN_SHARE("代签"),
    ZHIHUISHU_COURSES("智慧树课程"),
    ICVE_COURSES("智慧职教课程"),
    ICVE_ATTENDANCE("智慧职教签到记录"),
    WALLET("R 点钱包"),
    SHOP("商城与订单"),
    SHOP_ORDERS("我的商城订单"),
    VAULT("密码夹"),
    INVITE("邀请得 R 点"),
    ACCOUNT("账号设置"),
    ACCOUNT_STATUS("账号状态中心"),
    FEEDBACK("反馈与建议"),
    ANNOUNCEMENTS("公告原文"),
    TUTORIAL("使用教程"),
    PRIVACY("隐私与权限"),
    REGISTER("创建账号"),
    RECOVER_PASSWORD("找回密码"),
}

fun secureWebUrl(rawUrl: String): URI? {
    val uri = try {
        URI(rawUrl)
    } catch (_: URISyntaxException) {
        return null
    }
    return uri.takeIf {
        it.scheme.equals("https", ignoreCase = true) && it.host != null && it.userInfo == null
    }
}

fun isStudyOrigin(uri: URI): Boolean =
    uri.scheme.equals("https", ignoreCase = true) &&
        uri.host.equals("study.iceleo.asia", ignoreCase = true) &&
        uri.userInfo == null && (uri.port == -1 || uri.port == 443)

class StudySession(
    val accessToken: String,
    val platformToken: String?,
    val localId: String = UUID.randomUUID().toString(),
)
