package asia.iceleo.study.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.os.SystemClock

internal object VaultPasswordClipboard {
    private const val EXPIRES_AT = "asia.iceleo.study.vault.expires_at"
    private const val KEEP_MILLIS = 30_000L

    fun copy(context: Context, password: String): Boolean {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
        val clip = ClipData.newPlainText("密码", password)
        clip.description.extras = PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
            putLong(EXPIRES_AT, SystemClock.elapsedRealtime() + KEEP_MILLIS)
        }
        return try {
            clipboard.setPrimaryClip(clip)
            val application = context.applicationContext
            Handler(Looper.getMainLooper()).postDelayed({ clearExpired(application) }, KEEP_MILLIS)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    fun clearExpired(context: Context) {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        try {
            val deadline = clipboard.primaryClipDescription?.extras?.getLong(EXPIRES_AT) ?: return
            if (deadline <= 0 || SystemClock.elapsedRealtime() < deadline) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                clipboard.clearPrimaryClip()
            } else {
                clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
            }
        } catch (_: SecurityException) {
            // Android can restrict clipboard access when the app is out of focus.
        }
    }
}
