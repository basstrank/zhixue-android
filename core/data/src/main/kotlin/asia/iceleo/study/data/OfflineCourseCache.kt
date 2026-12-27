package asia.iceleo.study.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

data class CachedCourseList(val entries: List<CourseEntry>, val savedAtMillis: Long)

interface OfflineCourseCache {
    suspend fun load(session: StudySession, platform: LearningPlatform): CachedCourseList?
    suspend fun save(session: StudySession, platform: LearningPlatform, entries: List<CourseEntry>): Boolean
    suspend fun clear(platform: LearningPlatform? = null): Boolean
}

class EncryptedOfflineCourseCache internal constructor(
    private val directory: File,
    private val keys: Keys,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) : OfflineCourseCache {
    constructor(context: Context) : this(context.noBackupFilesDir, AndroidKeys(context.packageName))

    override suspend fun load(session: StudySession, platform: LearningPlatform): CachedCourseList? =
        accessStorage(null) {
            if (session.accessToken.isBlank()) return@accessStorage null
            val encoded = cacheFile(platform).readSnapshot() ?: return@accessStorage null
            if (encoded[0] != FORMAT_VERSION) return@accessStorage null
            val key = keys.find(platform) ?: return@accessStorage null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, encoded, 1, IV_BYTES))
            cipher.bindTo(session, platform)
            val plaintext = cipher.doFinal(encoded, HEADER_BYTES, encoded.size - HEADER_BYTES)
            val payload = JSONObject(plaintext.toString(Charsets.UTF_8))
            val savedAt = payload.getLong("savedAtMillis")
            val now = nowMillis()
            if (savedAt <= 0 || savedAt > now || now - savedAt >= MAX_AGE_MILLIS) return@accessStorage null
            val courses = payload.getJSONArray("courses")
            if (courses.length() > MAX_COURSES) return@accessStorage null
            CachedCourseList(List(courses.length()) { courses.getJSONObject(it).readCourse() }, savedAt)
        }

    override suspend fun save(session: StudySession, platform: LearningPlatform, entries: List<CourseEntry>): Boolean =
        accessStorage(false) {
            val now = nowMillis()
            if (session.accessToken.isBlank() || entries.size > MAX_COURSES || now <= 0) return@accessStorage false
            val courses = JSONArray().apply { entries.forEach { put(it.toJson()) } }
            val plaintext = JSONObject().put("savedAtMillis", now).put("courses", courses)
                .toString().toByteArray(Charsets.UTF_8)
            if (plaintext.size > MAX_FILE_BYTES - HEADER_BYTES - TAG_BYTES) return@accessStorage false

            val key = keys.find(platform) ?: keys.create(platform)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.bindTo(session, platform)
            val iv = cipher.iv
            if (iv.size != IV_BYTES) return@accessStorage false
            val encoded = byteArrayOf(FORMAT_VERSION) + iv + cipher.doFinal(plaintext)
            cacheFile(platform).replaceSnapshot(encoded)
            true
        }

    override suspend fun clear(platform: LearningPlatform?): Boolean = accessStorage(false) {
        val platforms = if (platform == null) LearningPlatform.entries else listOf(platform)
        val cleared = platforms.map { target ->
            val keyRemoved = storageResult(false) {
                keys.delete(target)
                true
            }
            val file = cacheFile(target)
            val snapshotRemoved = file.removeSnapshot()
            val pendingRemoved = file.pendingSnapshot().removeSnapshot()
            keyRemoved && snapshotRemoved && pendingRemoved
        }
        cleared.all { it }
    }

    private fun cacheFile(platform: LearningPlatform): File = File(directory, "offline-courses-${platform.name}")

    private suspend fun <T> accessStorage(fallback: T, action: () -> T): T = withContext(Dispatchers.IO) {
        storageLock.withLock { storageResult(fallback, action) }
    }

    internal interface Keys {
        fun find(platform: LearningPlatform): SecretKey?
        fun create(platform: LearningPlatform): SecretKey
        fun delete(platform: LearningPlatform)
    }

    private class AndroidKeys(private val packageName: String) : Keys {
        override fun find(platform: LearningPlatform): SecretKey? =
            keyStore().getKey(alias(platform), null) as? SecretKey

        override fun create(platform: LearningPlatform): SecretKey =
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).apply {
                init(
                    KeyGenParameterSpec.Builder(
                        alias(platform), KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                    )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build(),
                )
            }.generateKey()

        override fun delete(platform: LearningPlatform) {
            keyStore().deleteEntry(alias(platform))
        }

        private fun alias(platform: LearningPlatform) = "$packageName.offline-courses.${platform.name}"

        private fun keyStore() = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    }
}

private const val ANDROID_KEYSTORE = "AndroidKeyStore"
private const val TRANSFORMATION = "AES/GCM/NoPadding"
private const val FORMAT_VERSION: Byte = 1
private const val IV_BYTES = 12
private const val TAG_BITS = 128
private const val TAG_BYTES = TAG_BITS / 8
private const val HEADER_BYTES = 1 + IV_BYTES
private const val MAX_FILE_BYTES = 512 * 1024
private const val MAX_COURSES = 1_000
private const val MAX_AGE_MILLIS = 7 * 24 * 60 * 60 * 1000L
private val storageLock = Mutex()

private fun Cipher.bindTo(session: StudySession, platform: LearningPlatform) {
    updateAAD("offline-courses/${platform.name}/$FORMAT_VERSION".toByteArray(Charsets.UTF_8))
    // The saved session identifies the owner in memory. Neither its token nor its digest is persisted.
    updateAAD(MessageDigest.getInstance("SHA-256").digest(session.accessToken.toByteArray(Charsets.UTF_8)))
}

private fun File.readSnapshot(): ByteArray? = inputStream().use { input ->
    val size = input.channel.size()
    if (size !in (HEADER_BYTES + TAG_BYTES).toLong()..MAX_FILE_BYTES.toLong()) return@use null
    val encoded = ByteArray(size.toInt())
    DataInputStream(input).readFully(encoded)
    encoded.takeIf { input.read() == -1 }
}

private fun File.replaceSnapshot(encoded: ByteArray) {
    val pending = pendingSnapshot()
    try {
        pending.outputStream().use { output ->
            output.write(encoded)
            output.fd.sync()
        }
        Files.move(pending.toPath(), toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    } finally {
        Files.deleteIfExists(pending.toPath())
    }
}

private fun File.pendingSnapshot(): File = File(parentFile, "$name.new")

private fun File.removeSnapshot(): Boolean = storageResult(false) {
    Files.deleteIfExists(toPath())
    true
}

private fun <T> storageResult(fallback: T, action: () -> T): T = try {
    action()
} catch (error: Exception) {
    when (error) {
        is IOException, is GeneralSecurityException, is ProviderException, is SecurityException,
        is JSONException, is IllegalArgumentException -> fallback
        else -> throw error
    }
}

private fun CourseEntry.toJson(): JSONObject = JSONObject()
    .put("title", title)
    .put("detailKey", detailKey)
    .put("group", group)
    .put("className", className)
    .put("teacher", teacher)
    .put("deadline", deadline?.toString())
    .put("completed", completed)
    .put("icveCourse", icveCourse?.let { course ->
        JSONObject()
            .put("courseId", course.courseId)
            .put("courseInfoId", course.courseInfoId)
            .put("classId", course.classId)
            .put("type", course.type)
    })

private fun JSONObject.readCourse(): CourseEntry = CourseEntry(
    title = getString("title"),
    detailKey = opt("detailKey") as? String,
    group = opt("group") as? String,
    className = opt("className") as? String,
    teacher = opt("teacher") as? String,
    deadline = courseDeadline(),
    completed = opt("completed") as? Boolean,
    icveCourse = optJSONObject("icveCourse")?.let { course ->
        IcveCourse(
            course.getString("courseId"), course.getString("courseInfoId"),
            course.getString("classId"), course.getString("type"),
        )
    },
)
