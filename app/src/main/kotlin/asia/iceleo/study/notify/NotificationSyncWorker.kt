package asia.iceleo.study.notify

import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import asia.iceleo.study.data.StudyApiException
import asia.iceleo.study.data.StudySessionStore
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface NotificationWorkerDependencies {
    fun center(): NotificationCenter
    fun deadlines(): DeadlineCenter
    fun sessions(): StudySessionStore
}

/**
 * App 在后台或已关闭时轮询主站，把新完成的刷课任务用系统通知提醒用户。
 *
 * App 在前台时不发系统通知，交给应用内横幅，避免同一个任务提醒两次。
 */
class NotificationSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (isForeground()) return Result.success()
        val dependencies = EntryPointAccessors.fromApplication(
            applicationContext, NotificationWorkerDependencies::class.java,
        )
        return try {
            val saved = dependencies.sessions().load() ?: return Result.success()
            val owner = saved.session.localId
            val deadlines = dependencies.deadlines()
            if (deadlines.resumeBackground(owner)) {
                deadlines.sync(saved.session, background = true)
                deadlines.rollover(owner)
                if (dependencies.sessions().load()?.session?.localId == owner) {
                    deadlines.deliver(owner, background = true) { !isForeground() }
                }
            }
            val center = dependencies.center()
            val pending = center.sync(saved.session, owner)
            center.notifyInBackground(owner, pending, saved.session.localId) {
                dependencies.sessions().load()?.session?.localId == saved.session.localId && !isForeground()
            }
            Result.success()
        } catch (error: CancellationException) {
            throw error
        } catch (error: StudyApiException) {
            if (error.httpStatus in setOf(401, 403, 404, 405)) Result.success() else Result.retry()
        } catch (_: Exception) {
            Result.retry()
        }
    }

    private fun isForeground(): Boolean = runCatching {
        ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    }.getOrDefault(false)

}

object NotificationSyncScheduler {
    private const val WORK_NAME = "course-notification-sync"
    private const val INTERVAL_MINUTES = 15L

    fun schedule(context: Context) {
        val request = PeriodicWorkRequestBuilder<NotificationSyncWorker>(INTERVAL_MINUTES, TimeUnit.MINUTES)
            .setConstraints(
                Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(),
            )
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }
}
