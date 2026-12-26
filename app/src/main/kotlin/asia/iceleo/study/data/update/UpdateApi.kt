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
    // Keep the threshold when 'required' was derived from the installed version.
    val minimumCode: Long = 0L,
)

internal data class UpdateResponse(val offer: UpdateOffer?, val intervalHours: Int)

private fun Any?.integerValue(): Long? = when (this) {
    is Int -> toLong()
    is Long -> this
    else -> null
}

internal fun parseUpdateResponse(json: JSONObject, installedCode: Long): UpdateResponse {
    val interval = json.optJSONObject("policy")?.optInt("checkIntervalHours", 24)
        ?.coerceIn(1, 168) ?: 24
    val available = json.opt("update_available")
    if (available !is Boolean) throw IOException("Invalid update response")
    if (!available) return UpdateResponse(null, interval)
    val latest = json.optJSONObject("latest") ?: throw IOException("Missing update metadata")
    val code = latest.opt("versionCode").integerValue()
        ?.takeIf { it in 1..Int.MAX_VALUE.toLong() } ?: throw IOException("Invalid update version")
    if (code <= installedCode) return UpdateResponse(null, interval)
    val sha256 = latest.optString("sha256")
    val url = latest.optString("downloadUrl")
    val uri = runCatching { URI(url) }.getOrNull()
    if (!sha256Pattern.matches(sha256) || uri == null || uri.scheme != "https" ||
        !UPDATE_HOST.equals(uri.host, ignoreCase = true) || uri.port !in setOf(-1, 443) ||
        uri.rawUserInfo != null || uri.rawFragment != null || uri.rawQuery != null ||
        !apkPath.matches(uri.rawPath.orEmpty())
    ) throw IOException("Invalid update metadata")
    val size = when (val raw = latest.opt("sizeBytes")) {
        null, JSONObject.NULL -> 0L
        is Number -> raw.toLong()
        else -> throw IOException("Invalid update size")
    }
    if (size < 0 || size > MAX_APK_BYTES) throw IOException("Invalid update size")
    val minSupported = when (val raw = latest.opt("minSupportedVersionCode")) {
        null, JSONObject.NULL -> 0L
        else -> raw.integerValue()?.takeIf { it in 0..code } ?: throw IOException("Invalid update minimum")
    }
    val force = when (val raw = json.opt("force")) {
        null, JSONObject.NULL -> false
        is Boolean -> raw
        else -> throw IOException("Invalid update policy")
    }
    return UpdateResponse(
        UpdateOffer(
            code, latest.optString("versionName").trim().take(80).ifBlank { code.toString() },
            size.takeIf { it > 0 }, sha256.lowercase(), url,
            latest.optString("changelog").take(12_000),
            force || installedCode < minSupported,
            if (force) 0L else minSupported,
        ),
        interval,
    )
}

internal fun UpdateOffer.toSavedJson(): JSONObject = JSONObject()
    .put("update_available", true)
    .put("force", required && minimumCode == 0L)
    .put("latest", JSONObject()
        .put("versionCode", code)
        .put("minSupportedVersionCode", minimumCode)
        .put("versionName", name)
        .put("sizeBytes", size)
        .put("sha256", sha256)
        .put("downloadUrl", url)
        .put("changelog", changelog))

/**
 * Serializes a required offer together with the validity window its policy allows.
 *
 * Optional offers are not remembered: only a required update must keep blocking after a restart,
 * and only for as long as the server's check interval says it is still current.
 */
internal fun storedRequiredPolicy(offer: UpdateOffer, intervalHours: Int, now: Long): String? =
    if (!offer.required) {
        null
    } else {
        JSONObject()
            .put("offer", offer.toSavedJson())
            .put("checkedAt", now)
            .put("validUntil", now + intervalHours.coerceIn(1, 168) * 3_600_000L)
            .toString()
    }

/**
 * Reads a remembered forced-update policy.
 *
 * Returns null when it is missing, malformed, optional, already installed, or past its validity
 * window. Callers drop the stored value in those cases so a withdrawn, superseded or expired policy
 * can never keep blocking the app.
 */
internal fun readRequiredPolicy(raw: String?, installedCode: Long, now: Long): UpdateOffer? =
    readRequiredWindow(raw, installedCode, now)?.offer

internal data class RequiredWindow(val offer: UpdateOffer, val validUntil: Long)

internal fun readRequiredWindow(raw: String?, installedCode: Long, now: Long): RequiredWindow? {
    if (raw.isNullOrBlank()) return null
    val record = runCatching { JSONObject(raw) }.getOrNull() ?: return null
    val until = record.opt("validUntil").integerValue() ?: return null
    // Older records only have validUntil. Even those must fit the maximum seven-day window.
    val start = if (record.has("checkedAt")) record.opt("checkedAt").integerValue() ?: return null else now
    if (start > now || until <= now || until - start !in 1..168 * 3_600_000L) return null
    val savedOffer = record.optJSONObject("offer") ?: return null
    val offer = runCatching { parseUpdateResponse(savedOffer, installedCode).offer }.getOrNull() ?: return null
    return if (offer.required) RequiredWindow(offer, until) else null
}

internal fun checkForUpdate(installedCode: Long, installId: String): UpdateResponse {
    val url = URL("https://$UPDATE_HOST/api/v1/app/update?platform=android&channel=self&versionCode=$installedCode&installId=$installId")
    val connection = url.openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 8_000
        connection.readTimeout = 8_000
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        return when (connection.responseCode) {
            // We never send a conditional request. Only an explicit response can withdraw a policy.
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
