package asia.iceleo.study.data

import java.net.URI
import java.net.URISyntaxException
import org.json.JSONObject

internal enum class StudyPage(val path: String, val title: String) {
    CHAOXING_COURSES("/chaoxing-fanya", "学习通课程学习"),
    CHAOXING_ATTENDANCE("/chaoxing-signin", "学习通课堂签到"),
    ZHIHUISHU_COURSES("/zhihuishu-panel", "智慧树课程学习"),
    ICVE_COURSES("/icve-fanya", "智慧职教课程学习"),
    ICVE_ATTENDANCE("/icve-signin", "智慧职教课堂签到"),
    WALLET("/wallet", "R 点钱包"),
    SHOP("/shop", "商城与订单"),
    VAULT("/vault", "密码夹"),
    INVITE("/invite", "邀请得 R 点"),
    ACCOUNT("/account", "账号设置"),
    FEEDBACK("/feedback", "反馈与建议"),
    ANNOUNCEMENTS("/announcements", "公告原文"),
    TUTORIAL("/tutorial.html", "使用教程"),
    REGISTER("/register", "创建账号"),
    RECOVER_PASSWORD("/forgot-password", "找回密码"),
    ;

    val url: String get() = STUDY_ORIGIN + path
}

internal fun secureWebUrl(rawUrl: String): URI? {
    val uri = try {
        URI(rawUrl)
    } catch (_: URISyntaxException) {
        return null
    }
    return uri.takeIf {
        it.scheme.equals("https", ignoreCase = true) && it.host != null && it.userInfo == null
    }
}

internal fun isStudyOrigin(uri: URI): Boolean =
    uri.scheme.equals("https", ignoreCase = true) &&
        uri.host.equals("study.iceleo.asia", ignoreCase = true) &&
        uri.userInfo == null && (uri.port == -1 || uri.port == 443)

internal class StudySession(val accessToken: String, val platformToken: String?) {
    fun webSessionScript(): String {
        val origin = JSONObject.quote(STUDY_ORIGIN)
        val access = JSONObject.quote(accessToken)
        val platform = platformToken?.let(JSONObject::quote) ?: "null"
        return """
            (() => {
                if (window.top !== window || window.location.origin !== $origin) return;
                const storage = window.sessionStorage;
                if (storage.getItem("zhixue_android_session_initialized")) return;
                storage.setItem("zhixue_android_session_initialized", "1");
                storage.setItem("auth_token", $access);
                const platformToken = $platform;
                if (platformToken === null) {
                    storage.removeItem("shuake_token");
                } else {
                    storage.setItem("shuake_token", platformToken);
                }
            })();
        """.trimIndent()
    }
}
