package asia.iceleo.study.data.update

import android.app.DownloadManager
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.net.toUri
import asia.iceleo.study.BuildConfig
import java.io.File
import java.io.IOException
import java.security.MessageDigest

internal const val MAX_APK_BYTES = 250L * 1024 * 1024
private const val APK_MIME = "application/vnd.android.package-archive"

internal sealed interface UpdateDownload {
    data class Progress(val percent: Int?, val paused: Boolean) : UpdateDownload
    data object Complete : UpdateDownload
    data class Failed(val message: String) : UpdateDownload
}

internal class UpdatePackage(private val context: Context) {
    private val manager = context.getSystemService(DownloadManager::class.java)
    private val stagingDir get() = File(context.filesDir, "updates")

    fun enqueue(offer: UpdateOffer): Long {
        val external = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: throw IOException("Download directory is unavailable")
        val directory = File(external, "updates")
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create download directory")
        val request = DownloadManager.Request(offer.url.toUri())
            .setTitle("知学 ${offer.name}")
            .setDescription("正在下载更新")
            .setMimeType(APK_MIME)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setDestinationInExternalFilesDir(
                context, Environment.DIRECTORY_DOWNLOADS, "updates/${offer.code}-${java.util.UUID.randomUUID()}.apk",
            )
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(false)
        return manager.enqueue(request)
    }

    fun status(id: Long): UpdateDownload = manager.query(DownloadManager.Query().setFilterById(id))?.use { row ->
        if (!row.moveToFirst()) return@use UpdateDownload.Failed("下载记录已失效，请重试。")
        val status = row.getInt(row.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
        when (status) {
            DownloadManager.STATUS_SUCCESSFUL -> UpdateDownload.Complete
            DownloadManager.STATUS_FAILED -> {
                val reason = row.getInt(row.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                UpdateDownload.Failed(when (reason) {
                    DownloadManager.ERROR_INSUFFICIENT_SPACE -> "存储空间不足，请清理空间后重试。"
                    403, 404, 410 -> "下载地址已失效，请重新检查更新。"
                    else -> "更新下载失败，请检查网络后重试。"
                })
            }
            else -> {
                val bytes = row.getLong(row.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                val total = row.getLong(row.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                if (bytes > MAX_APK_BYTES || total > MAX_APK_BYTES) {
                    UpdateDownload.Failed("安装包超出下载大小限制。")
                } else {
                    val percent = if (total > 0) (bytes * 100 / total).toInt().coerceIn(0, 100) else null
                    UpdateDownload.Progress(percent, status == DownloadManager.STATUS_PAUSED)
                }
            }
        }
    } ?: UpdateDownload.Failed("无法读取下载状态，请重试。")

    fun stageAndVerify(id: Long, offer: UpdateOffer, installedCode: Long) {
        val staged = stagedApk(offer)
        if (staged.exists()) {
            validate(staged, offer, installedCode)
            return
        }
        if (!stagingDir.isDirectory && !stagingDir.mkdirs()) throw IOException("Cannot create staging directory")
        val temporary = File.createTempFile("download-", ".apk", stagingDir)
        try {
            ParcelFileDescriptor.AutoCloseInputStream(manager.openDownloadedFile(id)).use { input ->
                temporary.outputStream().use { output ->
                    val cap = offer.size ?: MAX_APK_BYTES
                    val buffer = ByteArray(64 * 1024)
                    var copied = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        copied += count
                        if (copied > cap) throw IOException("APK is larger than expected")
                        output.write(buffer, 0, count)
                    }
                }
            }
            validate(temporary, offer, installedCode)
            if (!temporary.renameTo(staged)) throw IOException("Cannot stage verified APK")
        } finally {
            temporary.delete()
        }
    }

    internal fun validate(apk: File, offer: UpdateOffer, installedCode: Long) {
        val size = apk.length()
        if (size !in 1..MAX_APK_BYTES || (offer.size != null && size != offer.size)) throw IOException("APK size mismatch")
        val digest = MessageDigest.getInstance("SHA-256")
        apk.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        if (digest.digest().hex() != offer.sha256) throw IOException("APK hash mismatch")
        @Suppress("DEPRECATION")
        val archive = context.packageManager.getPackageArchiveInfo(apk.absolutePath, signingFlags())
            ?: throw IOException("APK could not be parsed")
        val archiveCode = PackageInfoCompat.getLongVersionCode(archive)
        if (archive.packageName != context.packageName || archiveCode != offer.code || archiveCode <= installedCode) {
            throw IOException("APK package or version mismatch")
        }
        val installedSigners = trustedInstalledSigners()
        if (installedSigners.isEmpty() || archive.signerFingerprints() != installedSigners) {
            throw IOException("APK signer does not match the installed app")
        }
    }

    @Suppress("DEPRECATION")
    fun trustedInstalledSigners(): Set<String> {
        val signers = context.packageManager.getPackageInfo(context.packageName, signingFlags()).signerFingerprints()
        val expected = BuildConfig.UPDATE_SIGNER_SHA256
        return when {
            expected.isNotEmpty() && signers == setOf(expected) -> signers
            expected.isEmpty() && BuildConfig.DEBUG -> signers
            else -> emptySet()
        }
    }

    /**
     * Explains why the update channel is off. Signature verification itself is never skipped: the
     * downloaded APK must always carry the certificate of the installed app.
     */
    fun channelUnavailableMessage(): String =
        if (BuildConfig.UPDATE_SIGNER_SHA256.isEmpty()) {
            "当前安装渠道未配置受信任签名指纹，已停用应用内更新。"
        } else {
            "当前安装包的签名与渠道配置不一致，已停用应用内更新。"
        }

    fun installIntent(offer: UpdateOffer): Intent {
        if (!context.packageManager.canRequestPackageInstalls()) {
            return Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", context.packageName, null))
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", stagedApk(offer))
        return Intent(Intent.ACTION_VIEW).setDataAndType(uri, APK_MIME)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .apply { clipData = ClipData.newRawUri("知学更新", uri) }
    }

    fun remove(id: Long, offer: UpdateOffer? = null) {
        try {
            manager.remove(id)
        } finally {
            offer?.let { stagedApk(it).delete() }
        }
    }

    fun cleanStaging(keep: UpdateOffer?) {
        val retained = keep?.let(::stagedApk)
        stagingDir.listFiles()?.filter { it != retained }?.forEach { it.delete() }
    }

    private fun stagedApk(offer: UpdateOffer) = File(stagingDir, "${offer.code}-${offer.sha256}.apk")
}

@Suppress("DEPRECATION")
private fun signingFlags() =
    if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

@Suppress("DEPRECATION")
private fun PackageInfo.signerFingerprints(): Set<String> {
    val signatures = if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures
    return signatures.orEmpty().mapTo(mutableSetOf()) {
        MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).hex()
    }
}

private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }
