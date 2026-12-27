package asia.iceleo.study.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import asia.iceleo.study.MainActivity
import asia.iceleo.study.R
import asia.iceleo.study.ui.TodayMetric
import asia.iceleo.study.ui.TodaySummary
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

private const val REFRESH = "asia.iceleo.study.widget.REFRESH"
private const val WORK = "today-widget-refresh"

internal enum class WidgetTarget(val metric: TodayMetric?) {
    HOME(null), DONE(TodayMetric.DONE), COURSES(TodayMetric.COURSES), SIGNS(TodayMetric.SIGNS);

    val action get() = "asia.iceleo.study.widget.OPEN.$name"

    companion object {
        fun from(intent: Intent) = entries.firstOrNull { it.action == intent.action }
    }
}

class TodayWidget : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == REFRESH) enqueue(context) else super.onReceive(context, intent)
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = enqueue(context)

    override fun onDisabled(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK)
    }

    private fun enqueue(context: Context) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            WORK, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<TodayWidgetWorker>().build(),
        )
    }

    companion object {
        fun pin(context: Context): Boolean = runCatching {
            val manager = AppWidgetManager.getInstance(context)
            manager.isRequestPinAppWidgetSupported &&
                manager.requestPinAppWidget(ComponentName(context, TodayWidget::class.java), null, null)
        }.getOrDefault(false)
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface WidgetDependencies {
    fun widgetSync(): WidgetSync
}

class TodayWidgetWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        EntryPointAccessors.fromApplication(applicationContext, WidgetDependencies::class.java)
            .widgetSync().refresh()
        return Result.success()
    }
}

internal sealed interface WidgetState {
    data object SignedOut : WidgetState
    data object Loading : WidgetState
    data object Failed : WidgetState
    data class Ready(val summary: TodaySummary, val time: ZonedDateTime) : WidgetState
}

internal class WidgetDisplay(private val context: Context) {
    private val manager = AppWidgetManager.getInstance(context)
    private val component = ComponentName(context, TodayWidget::class.java)

    fun installed() = manager.getAppWidgetIds(component).isNotEmpty()

    fun show(state: WidgetState) {
        if (installed()) manager.updateAppWidget(component, views(state))
    }

    private fun open(target: WidgetTarget): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .setAction(target.action)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
    }

    fun views(state: WidgetState) = RemoteViews(context.packageName, R.layout.today_widget).apply {
        val ready = state as? WidgetState.Ready
        val summary = ready?.summary
        val unknown = context.getString(R.string.widget_unknown)
        setTextViewText(R.id.widget_completed, summary?.completed ?: unknown)
        setTextViewText(R.id.widget_courses, summary?.courses ?: unknown)
        setTextViewText(R.id.widget_pending, summary?.pending ?: unknown)
        val status = when (state) {
            WidgetState.SignedOut -> context.getString(R.string.widget_sign_in)
            WidgetState.Loading -> context.getString(R.string.widget_loading)
            WidgetState.Failed -> context.getString(R.string.widget_retry)
            is WidgetState.Ready -> when {
                state.summary.partial -> context.getString(R.string.widget_partial)
                state.summary.estimate != null -> context.getString(R.string.widget_estimate, state.summary.estimate)
                else -> context.getString(R.string.widget_initial)
            }
        }
        setTextViewText(R.id.widget_status, status)
        setTextViewText(R.id.widget_updated, ready?.let {
            context.getString(R.string.widget_updated, it.time.format(DateTimeFormatter.ofPattern("M/d HH:mm")))
        }.orEmpty())
        setOnClickPendingIntent(R.id.widget_root, open(WidgetTarget.HOME))
        setOnClickPendingIntent(R.id.widget_completed_target, open(WidgetTarget.DONE))
        setOnClickPendingIntent(R.id.widget_courses_target, open(WidgetTarget.COURSES))
        setOnClickPendingIntent(R.id.widget_pending_target, open(WidgetTarget.SIGNS))
        setOnClickPendingIntent(R.id.widget_refresh, PendingIntent.getBroadcast(
            context, 0, Intent(context, TodayWidget::class.java).setAction(REFRESH), PendingIntent.FLAG_IMMUTABLE,
        ))
    }
}
