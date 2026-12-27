package asia.iceleo.study

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import androidx.room.Room
import asia.iceleo.study.data.CourseTaskRepository
import asia.iceleo.study.data.EncryptedOfflineCourseCache
import asia.iceleo.study.data.EncryptedStudySessionStore
import asia.iceleo.study.data.NotificationStore
import asia.iceleo.study.data.OfflineCourseCache
import asia.iceleo.study.data.StudyApi
import asia.iceleo.study.data.StudySessionStore
import asia.iceleo.study.database.RoomNotificationStore
import asia.iceleo.study.database.RoomReceiptStore
import asia.iceleo.study.database.StudyDatabase
import asia.iceleo.study.database.StudyDatabaseMigrations
import asia.iceleo.study.notify.NotificationCenter
import asia.iceleo.study.notify.DeadlineCenter
import asia.iceleo.study.notify.DeadlineNotifier
import asia.iceleo.study.notify.NotificationSyncScheduler
import asia.iceleo.study.notify.SystemNotifier
import asia.iceleo.study.widget.WidgetDisplay
import asia.iceleo.study.widget.WidgetSync
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.HiltAndroidApp
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@HiltAndroidApp
class StudyApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // App 在后台或已关闭时靠这个周期任务把新完成的刷课任务用系统通知提醒出来。
        NotificationSyncScheduler.schedule(this)
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal object StudyModule {
    @Provides
    @Singleton
    fun api(@ApplicationContext context: Context): StudyApi {
        val network = context.getSystemService(ConnectivityManager::class.java)
        return StudyApi(networkAvailable = network?.let { manager -> { manager.activeNetwork != null } })
    }

    @Provides
    @Singleton
    fun sessionStore(@ApplicationContext context: Context): StudySessionStore = EncryptedStudySessionStore(context)

    @Provides
    @Singleton
    fun widgetSync(@ApplicationContext context: Context, sessions: StudySessionStore, api: StudyApi): WidgetSync {
        val display = WidgetDisplay(context)
        return WidgetSync(sessions, api, display::installed, display::show)
    }

    @Provides
    @Singleton
    fun courses(@ApplicationContext context: Context): OfflineCourseCache = EncryptedOfflineCourseCache(context)

    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): StudyDatabase =
        Room.databaseBuilder(context, StudyDatabase::class.java, "study.db")
            .addMigrations(*StudyDatabaseMigrations)
            .build()

    @Provides
    @Singleton
    fun tasks(api: StudyApi, database: StudyDatabase) =
        CourseTaskRepository(api, RoomReceiptStore(database.receipts()))

    @Provides
    @Singleton
    fun notificationStore(database: StudyDatabase): NotificationStore =
        RoomNotificationStore(database.notifications())

    @Provides
    @Singleton
    fun systemNotifier(@ApplicationContext context: Context) = SystemNotifier(context)

    @Provides
    @Singleton
    fun deadlines(@ApplicationContext context: Context, api: StudyApi) = DeadlineCenter(
        context.getSharedPreferences("course_deadlines", Context.MODE_PRIVATE), api, DeadlineNotifier(context),
    )

    @Provides
    @Singleton
    fun notificationCenter(
        api: StudyApi,
        store: NotificationStore,
        notifier: SystemNotifier,
    ) = NotificationCenter(api, store, notifier)
}
