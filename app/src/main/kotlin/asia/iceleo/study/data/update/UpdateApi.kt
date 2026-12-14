package asia.iceleo.study.data.update

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import org.json.JSONObject

private const val UPDATE_HOST = "study.iceleo.asia"
private const val MAX_RESPONSE_BYTES = 64 * 1024
private val sha256Pattern = Regex("[a-fA-F0-9]{64}")
private val apkPath = Regex("/download/android/[a-zA-Z0-9][a-zA-Z0-9._-]*\\.apk")

internal data class UpdateOffer(
    val code: Long,
    val name: String,
    val size: Long?,
    val sha256: String,
    val url: String,
    val changelog: String,
    val required: Boolean,
)

internal data class UpdateResponse(val offer: UpdateOffer?, val intervalHours: Int)

internal fun parseUpdateResponse(json: JSONObject, installedCode: Long): UpdateResponse {
    val interval = json.optJSONObject("policy")?.optInt("checkIntervalHours", 24)
        ?.coerceIn(1, 168) ?: 24
    val latest = json.optJSONObject("latest")
    if (!json.optBoolean("update_available") || latest == null) return UpdateResponse(null, interval)
    val code = latest.optLong("versionCode", 0)
    if (code <= installedCode) return UpdateResponse(null, interval)
    val sha256 = latest.optString("sha256")
    val url = latest.optString("downloadUrl")
    val uri = runCatching { URI(url) }.getOrNull()
    if (!sha256Pattern.matches(sha256) || uri == null || uri.scheme != "https" ||
        !UPDATE_HOST.equals(uri.host, ignoreCase = true) || uri.port !in setOf(-1, 443) ||
        uri.rawUserInfo != null || uri.rawFragment != null || uri.rawQuery != null ||
        !apkPath.matches(uri.rawPath.orEmpty())
    ) throw IOException("Invalid update metadata")
    val size = latest.optLong("sizeBytes", 0)
    if (size > MAX_APK_BYTES) throw IOException("Update package exceeds the size limit")
    return UpdateResponse(
        UpdateOffer(
            code, latest.optString("versionName").trim().take(80).ifBlank { code.toString() },
            size.takeIf { it > 0 }, sha256.lowercase(), url,
            latest.optString("changelog").take(12_000),
            json.optBoolean("force") || installedCode < latest.optLong("minSupportedVersionCode", 0),
        ),
        interval,
    )
}

internal fun UpdateOffer.toSavedJson(): JSONObject = JSONObject()
    .put("update_available", true)
    .put("force", required)
    .put("latest", JSONObject()
        .put("versionCode", code).put("versionName", name).put("sizeBytes", size)
        .put("sha256", sha256).put("downloadUrl", url).put("changelog", changelog))

internal fun checkForUpdate(installedCode: Long, installId: String): UpdateResponse {
    val url = URL("https://$UPDATE_HOST/api/v1/app/update?platform=android&channel=self&versionCode=$installedCode&installId=$installId")
    val connection = url.openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 8_000
        connection.readTimeout = 8_000
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        return when (connection.responseCode) {
            304 -> UpdateResponse(null, 24)
            200 -> connection.inputStream.buffered().use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (true) {
                    val count = input.read(buffer)
                    if (count == -1) break
                    if (output.size() + count > MAX_RESPONSE_BYTES) throw IOException("Update response too large")
                    output.write(buffer, 0, count)
                }
                parseUpdateResponse(JSONObject(output.toString(Charsets.UTF_8.name())), installedCode)
            }
            else -> throw IOException("Update check returned HTTP ${connection.responseCode}")
        }
    } finally {
        connection.disconnect()
    }
}
