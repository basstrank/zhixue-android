package asia.iceleo.study.data

import java.util.Base64
import kotlinx.coroutines.delay
import org.json.JSONObject

/** The two Chaoxing services can be signed in on different nodes. ICVE shares one login. */
enum class LearningAccount(val platform: LearningPlatform, val path: String, val attendance: Boolean = false) {
    CHAOXING_COURSES(LearningPlatform.CHAOXING, "/course/courses"),
    CHAOXING_ATTENDANCE(LearningPlatform.CHAOXING, "/chaoxing/courses", attendance = true),
    ZHIHUISHU(LearningPlatform.ZHIHUISHU, "/course/zhihuishu/status"),
    ICVE(LearningPlatform.ICVE, "/icve/status"),
}

data class LearningQrSession(val id: String, val image: ByteArray)

enum class LearningQrStage { WAITING, SCANNED, APPROVED, EXPIRED, FAILED }

data class LearningQrUpdate(val stage: LearningQrStage, val image: ByteArray?)

internal fun JSONObject.readLearningQrSession(idField: String): LearningQrSession {
    if (!optBoolean("success", true)) throw StudyApiException(ApiProblem.QR_LOGIN_FAILED)
    val id = when (val value = opt(idField)) {
        is String, is Number -> value.toString().trim()
        else -> ""
    }
    if (id.isEmpty() || id.length > 256 || id == "." || id == "..") invalidQrResponse()
    return LearningQrSession(id, readQrImage() ?: invalidQrResponse())
}

internal fun JSONObject.readLearningQrUpdate(platform: LearningPlatform): LearningQrUpdate {
    val status = (opt("status") as? String)?.trim()?.lowercase()?.takeIf(String::isNotEmpty)
    val loggedIn = when (val value = opt("logged_in")) {
        is Boolean -> value
        is String -> value.lowercase().toBooleanStrictOrNull()
        else -> null
    }
    val sceneStatus = optInt("scene_status", -1)
    val stage = when {
        status in setOf("expired", "timeout") -> LearningQrStage.EXPIRED
        !optBoolean("success", true) || status in setOf("failed", "cancelled", "canceled") -> LearningQrStage.FAILED
        platform == LearningPlatform.ICVE && loggedIn == true -> LearningQrStage.APPROVED
        platform != LearningPlatform.ICVE && status == "success" -> LearningQrStage.APPROVED
        platform == LearningPlatform.ICVE && sceneStatus == 1 -> LearningQrStage.SCANNED
        status == "scanned" -> LearningQrStage.SCANNED
        else -> LearningQrStage.WAITING
    }
    val image = when (stage) {
        LearningQrStage.WAITING, LearningQrStage.SCANNED -> readQrImage()
        else -> null
    }
    val hasIcveStatus = platform == LearningPlatform.ICVE && (loggedIn != null || sceneStatus >= 0)
    if (stage == LearningQrStage.WAITING && status == null && !hasIcveStatus && image == null) {
        invalidQrResponse()
    }
    return LearningQrUpdate(stage, image)
}

suspend fun awaitLearningQrApproval(
    readStatus: suspend () -> LearningQrUpdate,
    onProgress: (LearningQrUpdate) -> Unit,
    pause: suspend (Long) -> Unit = { delay(it) },
) {
    var consecutiveFailures = 0
    while (true) {
        pause(2_000L * (consecutiveFailures + 1))
        val update = try {
            readStatus()
        } catch (error: StudyApiException) {
            val temporary = error.problem == ApiProblem.OFFLINE ||
                error.problem == ApiProblem.NETWORK || error.problem == ApiProblem.SERVER
            if (!temporary || consecutiveFailures == 2) throw error
            consecutiveFailures++
            continue
        }
        consecutiveFailures = 0
        when (update.stage) {
            LearningQrStage.WAITING, LearningQrStage.SCANNED -> onProgress(update)
            LearningQrStage.APPROVED -> return
            LearningQrStage.EXPIRED -> throw StudyApiException(ApiProblem.QR_LOGIN_EXPIRED)
            LearningQrStage.FAILED -> throw StudyApiException(ApiProblem.QR_LOGIN_FAILED)
        }
    }
}

private val PngSignature = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)

private fun JSONObject.readQrImage(): ByteArray? {
    val encoded = (opt("qr_code") as? String)?.trim()?.removePrefix("data:image/png;base64,")
        ?.takeIf(String::isNotEmpty) ?: return null
    if (encoded.length > 512 * 1024) invalidQrResponse()
    val image = try {
        Base64.getDecoder().decode(encoded)
    } catch (_: IllegalArgumentException) {
        invalidQrResponse()
    }
    if (image.size < PngSignature.size || !PngSignature.indices.all { image[it] == PngSignature[it] }) {
        invalidQrResponse()
    }
    return image
}

private fun invalidQrResponse(): Nothing = throw StudyApiException(ApiProblem.INVALID_RESPONSE)
