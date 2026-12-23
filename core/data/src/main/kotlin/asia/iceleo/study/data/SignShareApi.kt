package asia.iceleo.study.data

import java.net.URI
import java.net.URISyntaxException
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * The friend page is served from a fixed HTTPS origin that is not the study API host. The share
 * link is built from that origin plus the path the server returned, never from a server supplied
 * absolute URL.
 */
const val SIGN_SHARE_ORIGIN = "https://sign.vbetue.cn"

private const val SIGN_SHARE_PAGE_PATH = "/api/v1/signshare/page"
const val SIGN_SHARE_MIN_TTL_MINUTES = 1
const val SIGN_SHARE_MAX_TTL_MINUTES = 40
const val SIGN_SHARE_DEFAULT_TTL_MINUTES = 20
const val SIGN_SHARE_MAX_PHOTO_BYTES = 5 * 1024 * 1024
val signSharePhotoTypes = setOf("image/jpeg", "image/png", "image/webp")

private val shareTokenPattern = Regex("[A-Za-z0-9_-]{1,128}")

/** One Chaoxing account the server offers for a single-account share round. */
data class SignShareAccount(val username: String, val label: String, val hasPassword: Boolean = true)

/**
 * A live share round. Both [token] and [url] grant access to the friend page, so they are kept out
 * of generated descriptions: logs, crash reports and state dumps must not carry them.
 */
class SignShareLink(val token: String, val url: String, val expiresAt: Instant) {
    override fun toString(): String = "SignShareLink(expiresAt=$expiresAt)"

    override fun equals(other: Any?): Boolean =
        this === other || (other is SignShareLink && token == other.token && url == other.url && expiresAt == other.expiresAt)

    override fun hashCode(): Int = (token.hashCode() * 31 + url.hashCode()) * 31 + expiresAt.hashCode()
}

/** Progress of one share round as reported by the server. [resultStatus] may be null. */
data class SignShareProgress(
    val status: String,
    val message: String,
    val cursor: Int,
    val total: Int,
    val dynamicQr: Boolean,
    val canRetry: Boolean,
    val allDone: Boolean,
    val resultStatus: String?,
    val resultMessage: String?,
)

/** Metadata of the face photo already bound to the current study account. */
data class SignSharePhotoInfo(val hasPhoto: Boolean)

/** A photo the user picked for this round. It stays in memory until the explicit create call. */
class SignSharePhoto(val mimeType: String, val bytes: ByteArray) {
    val sizeBytes: Int get() = bytes.size

    internal fun dataUri(): String = "data:$mimeType;base64,${Base64.getEncoder().encodeToString(bytes)}"

    override fun toString(): String = "SignSharePhoto($mimeType, ${bytes.size} bytes)"
}

/**
 * Initiator side of the single-account sign share. The server owns scanning, execution, billing and
 * history; this client only creates, inspects and revokes its own round.
 */
class SignShareApi(private val api: StudyApi, private val token: String) {

    suspend fun accounts(): List<SignShareAccount> {
        val accounts = request("/signshare/accounts").optJSONArray("accounts") ?: invalidShareResponse()
        return List(accounts.length()) { index ->
            val account = accounts.optJSONObject(index) ?: invalidShareResponse()
            val username = account.requiredString("username")
            SignShareAccount(
                username = username,
                label = account.optionalText("label") ?: username,
                // The server already filters the password vault. A missing flag therefore means the
                // account is usable; only an explicit false marks an account without a password.
                hasPassword = account.opt("has_password") as? Boolean ?: true,
            )
        }.distinctBy(SignShareAccount::username)
    }

    suspend fun facePhoto(): SignSharePhotoInfo =
        SignSharePhotoInfo(request("/face-photo").requiredBoolean("has_photo"))

    /**
     * Creates one round for a single account. The photo is only sent when the user explicitly
     * started this call with one; omitting it lets the server reuse the stored photo.
     */
    suspend fun create(
        username: String,
        ttlMinutes: Int,
        dynamicQr: Boolean,
        photo: SignSharePhoto? = null,
        onRequestBodySent: (() -> Unit)? = null,
    ): SignShareLink {
        if (username.isBlank() || username != username.trim() || username.length > 128 ||
            ttlMinutes !in SIGN_SHARE_MIN_TTL_MINUTES..SIGN_SHARE_MAX_TTL_MINUTES
        ) throw StudyApiException(ApiProblem.REJECTED)
        if (photo != null) {
            if (photo.mimeType !in signSharePhotoTypes) throw StudyApiException(ApiProblem.REJECTED)
            if (photo.bytes.isEmpty() || photo.bytes.size > SIGN_SHARE_MAX_PHOTO_BYTES) {
                throw StudyApiException(ApiProblem.REQUEST_TOO_LARGE)
            }
        }
        // Encoding a photo and building the body must not run on the caller (main) dispatcher.
        val body = withContext(Dispatchers.Default) {
            JSONObject()
                .put("task", JSONObject())
                .put("accounts", JSONArray().put(username))
                .put("ttl_minutes", ttlMinutes)
                .put("dynamic_qr", dynamicQr)
                .apply { if (photo != null) put("face_photo", photo.dataUri()) }
        }
        val response = request("/signshare/create", "POST", body, onRequestBodySent)
        val shareToken = response.requiredString("token")
        if (!shareTokenPattern.matches(shareToken)) invalidShareResponse()
        if (response.requiredInt("total") != 1) invalidShareResponse()
        val url = response.opt("url") as? String ?: invalidShareResponse()
        val expiresAt = parseShareExpiry(response.requiredString("expires_at"))
        return SignShareLink(shareToken, validatedShareUrl(url, shareToken), expiresAt)
    }

    suspend fun status(shareToken: String): SignShareProgress {
        requireShareToken(shareToken)
        val response = request("/signshare/status?token=${encodeParameter(shareToken)}")
        val cursor = response.requiredInt("cursor")
        if (response.requiredInt("total") != 1 || cursor !in 0..1) invalidShareResponse()
        val items = response.optJSONArray("items")
        // A round covers exactly one account, so a reported list must hold exactly one entry.
        if (items != null && items.length() != 1) invalidShareResponse()
        val item = items?.optJSONObject(0)
        val result = when {
            item == null || item.isNull("result") -> null
            else -> item.optJSONObject("result") ?: invalidShareResponse()
        }
        return SignShareProgress(
            status = response.requiredString("status"),
            message = response.optionalText("message").orEmpty(),
            cursor = cursor,
            total = 1,
            // Display only: an older node may omit it without changing the round's meaning.
            dynamicQr = response.opt("dynamic_qr") as? Boolean ?: false,
            canRetry = response.requiredBoolean("can_retry"),
            allDone = response.requiredBoolean("all_done"),
            resultStatus = result?.requiredString("status"),
            resultMessage = result?.optionalText("message"),
        )
    }

    suspend fun revoke(shareToken: String) {
        requireShareToken(shareToken)
        val response = request("/signshare/revoke?token=${encodeParameter(shareToken)}", "POST")
        if (response.opt("ok") != true) invalidShareResponse()
    }

    private suspend fun request(
        path: String,
        method: String = "GET",
        body: JSONObject? = null,
        onRequestBodySent: (() -> Unit)? = null,
    ): JSONObject {
        try {
            return api.nativeRequest(path, method, token, body, onRequestBodySent = onRequestBodySent) as? JSONObject
                ?: invalidShareResponse()
        } catch (error: StudyApiException) {
            // Creation, status and revoke all use the signed-in study session. The transport only
            // reports a 401 as a session failure for requests without a body, so normalise it here.
            if (error.httpStatus == 401) throw StudyApiException(ApiProblem.SESSION_EXPIRED, 401)
            throw error
        }
    }
}

/**
 * Rebuilds the share address from the fixed origin and refuses anything the server sent that is not
 * exactly this round's friend page: another host, an absolute URL, a fragment, a different path,
 * extra query parameters or a token that does not match the one returned for this round.
 */
internal fun validatedShareUrl(raw: String, shareToken: String): String {
    val parsed = try {
        URI(raw)
    } catch (_: URISyntaxException) {
        invalidShareResponse()
    }
    if (parsed.isAbsolute || parsed.rawAuthority != null || parsed.rawFragment != null ||
        parsed.rawPath != SIGN_SHARE_PAGE_PATH || parsed.rawQuery != "token=$shareToken"
    ) invalidShareResponse()
    return "$SIGN_SHARE_ORIGIN$SIGN_SHARE_PAGE_PATH?token=$shareToken"
}

private fun parseShareExpiry(raw: String): Instant = try {
    OffsetDateTime.parse(raw).toInstant()
} catch (_: DateTimeParseException) {
    try {
        Instant.parse(raw)
    } catch (_: DateTimeParseException) {
        invalidShareResponse()
    }
}

private fun requireShareToken(shareToken: String) {
    if (!shareTokenPattern.matches(shareToken)) throw StudyApiException(ApiProblem.REJECTED)
}

private fun JSONObject.requiredString(field: String): String =
    (opt(field) as? String)?.takeIf(String::isNotBlank) ?: invalidShareResponse()

private fun JSONObject.optionalText(field: String): String? =
    (opt(field) as? String)?.trim()?.takeIf(String::isNotEmpty)

/** Reads a JSON number without accepting strings, fractions or values outside [Int]. */
private fun JSONObject.requiredInt(field: String): Int = when (val raw = opt(field)) {
    is Int -> raw
    is Long -> raw.toInt().takeIf { it.toLong() == raw } ?: invalidShareResponse()
    is Number -> raw.toDouble().takeIf { it == it.toInt().toDouble() }?.toInt() ?: invalidShareResponse()
    else -> invalidShareResponse()
}

private fun JSONObject.requiredBoolean(field: String): Boolean =
    opt(field) as? Boolean ?: invalidShareResponse()

private fun invalidShareResponse(): Nothing = throw StudyApiException(ApiProblem.INVALID_RESPONSE)
