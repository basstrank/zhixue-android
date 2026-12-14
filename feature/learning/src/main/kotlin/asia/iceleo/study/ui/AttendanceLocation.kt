package asia.iceleo.study.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.location.LocationCompat
import androidx.core.location.LocationManagerCompat
import asia.iceleo.study.data.AttendanceProof
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

internal fun Context.hasPreciseAttendanceLocation(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

@SuppressLint("MissingPermission")
internal suspend fun currentAttendanceLocation(context: Context): AttendanceProof.Position? {
    if (!context.hasPreciseAttendanceLocation()) return null
    val manager = context.getSystemService(LocationManager::class.java) ?: return null
    val provider = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        .firstOrNull(manager::isProviderEnabled) ?: return null

    return withTimeoutOrNull(18_000) {
        suspendCancellableCoroutine { continuation ->
            val cancellation = CancellationSignal()
            continuation.invokeOnCancellation { cancellation.cancel() }
            try {
                LocationManagerCompat.getCurrentLocation(manager, provider, cancellation, ContextCompat.getMainExecutor(context)) { location ->
                    val age = location?.let { SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos }
                    val proof = if (location != null && age != null && age in 0..30_000_000_000 && !LocationCompat.isMock(location)) {
                        AttendanceProof.Position(location.latitude, location.longitude)
                    } else null
                    if (continuation.isActive) continuation.resume(proof)
                }
            } catch (_: SecurityException) {
                if (continuation.isActive) continuation.resume(null)
            } catch (_: IllegalArgumentException) {
                if (continuation.isActive) continuation.resume(null)
            }
        }
    }
}
