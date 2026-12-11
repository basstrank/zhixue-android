package asia.iceleo.study.data

import java.security.MessageDigest
import java.util.Base64

internal val Announcement.readerKey: String
    get() {
        val digest = MessageDigest.getInstance("SHA-256")
        for (field in listOf(title, publishedAt, contentHtml)) {
            digest.update(field.length.toString().encodeToByteArray())
            digest.update(':'.code.toByte())
            digest.update(field.encodeToByteArray())
        }
        return "sha256-" + Base64.getUrlEncoder().withoutPadding().encodeToString(digest.digest())
    }
