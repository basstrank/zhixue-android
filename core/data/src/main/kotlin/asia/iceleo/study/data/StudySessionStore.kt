package asia.iceleo.study.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

/**
 * A session restored from or written to device storage.
 *
 * [saved] is false when the value could not be durably written, for example while migrating a
 * legacy session that has no [StudySession.localId] yet. Callers keep working with the in-memory
 * session but must tell the user that it will not survive a restart.
 */
data class SavedStudySession(val email: String, val session: StudySession, val saved: Boolean = true)

interface StudySessionStore {
    suspend fun load(): SavedStudySession?
    suspend fun save(value: SavedStudySession): Boolean
    suspend fun clear(): Boolean
}

class EncryptedStudySessionStore(
    context: Context,
    name: String = "study-session",
) : StudySessionStore {
    private val path = File(context.noBackupFilesDir, name)
    private val file = AtomicFile(path)
    private val keyAlias = "${context.packageName}.$name"
    private val invalidation = context.getSharedPreferences("study-session-invalidations", Context.MODE_PRIVATE)
    private val invalidationKey = name

    override suspend fun load(): SavedStudySession? = accessStorage(null) {
        if (invalidation.getBoolean(invalidationKey, false)) return@accessStorage null
        val stored = file.openRead().use { input ->
            if (input.available() > MAX_CACHE_SIZE) throw IOException("Invalid session cache size")
            JSONObject(input.readBytes().toString(Charsets.UTF_8))
        }
        val key = keyStore().getKey(keyAlias, null) as? SecretKey ?: return@accessStorage null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val iv = Base64.decode(stored.getString("iv"), Base64.NO_WRAP)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        val data = Base64.decode(stored.getString("data"), Base64.NO_WRAP)
        val secret = JSONObject(cipher.doFinal(data).toString(Charsets.UTF_8))
        val email = secret.getString("email").takeIf(String::isNotBlank) ?: return@accessStorage null
        val token = secret.getString("accessToken").takeIf(String::isNotBlank) ?: return@accessStorage null
        val platform = secret.opt("platformToken") as? String
        val id = secret.optString("localId").takeIf(String::isNotBlank)
        if (id != null) return@accessStorage SavedStudySession(email, StudySession(token, platform, id))
        // Legacy sessions carry no local id. Assign one and try to persist it so the same id is
        // reused after a restart; keep the session usable when the write is not possible.
        val migrated = SavedStudySession(email, StudySession(token, platform), saved = false)
        val persisted = try {
            writeSession(migrated)
        } catch (_: Exception) {
            false
        }
        migrated.copy(saved = persisted)
    }

    override suspend fun save(value: SavedStudySession): Boolean = accessStorage(false) { writeSession(value) }

    private fun writeSession(value: SavedStudySession): Boolean {
        val payload = JSONObject()
            .put("email", value.email)
            .put("accessToken", value.session.accessToken)
            .put("platformToken", value.session.platformToken)
            .put("localId", value.session.localId)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, encryptionKey())
        val data = cipher.doFinal(payload.toString().toByteArray(Charsets.UTF_8))
        val encoded = JSONObject()
            .put("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .put("data", Base64.encodeToString(data, Base64.NO_WRAP))
            .toString().toByteArray(Charsets.UTF_8)
        if (encoded.size > MAX_CACHE_SIZE) return false
        val output = file.startWrite()
        try {
            output.write(encoded)
            file.finishWrite(output)
        } catch (error: IOException) {
            file.failWrite(output)
            throw error
        }
        return file.readFully().contentEquals(encoded) && invalidation.edit().remove(invalidationKey).commit()
    }

    override suspend fun clear(): Boolean = accessStorage(false) {
        val invalidated = invalidation.edit().putBoolean(invalidationKey, true).commit()
        try {
            file.delete()
            if (path.exists() || File(path.path + ".bak").exists() || File(path.path + ".new").exists()) {
                keyStore().deleteEntry(keyAlias)
            }
            true
        } catch (error: Exception) {
            if (!invalidated || !error.isStorageFailure()) throw error
            true
        }
    }

    private fun encryptionKey(): SecretKey {
        (keyStore().getKey(keyAlias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    private suspend fun <T> accessStorage(fallback: T, operation: () -> T): T =
        withContext(Dispatchers.IO) {
            synchronized(cacheLock) {
                try {
                    operation()
                } catch (error: Exception) {
                    if (error.isStorageFailure()) fallback else throw error
                }
            }
        }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val MAX_CACHE_SIZE = 128 * 1024
        val cacheLock = Any()
    }
}

private fun Exception.isStorageFailure(): Boolean = this is IOException || this is GeneralSecurityException ||
    this is ProviderException || this is SecurityException || this is JSONException || this is IllegalArgumentException
