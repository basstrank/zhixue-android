package asia.iceleo.study.ui

import android.database.sqlite.SQLiteDatabase
import androidx.lifecycle.*
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import asia.iceleo.study.data.*
import asia.iceleo.study.database.*
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class IndependentReviewTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val ctx = ins.targetContext
    private val session = StudySession("test-session", null)
    private val owners = mutableListOf<ViewModelStoreOwner>()
    private val db = Room.inMemoryDatabaseBuilder(ctx, StudyDatabase::class.java).build()
    private val rows = RoomReceiptStore(db.receipts())
    private val course = CourseTaskKey(LearningPage.CHAOXING_COURSES,"81_104_207")
    private val attendance = LearningPage.CHAOXING_ATTENDANCE
    private val writes = AtomicInteger(0)
    private lateinit var model: StudyViewModel
    private val current get() = model.state.value as SessionState.SignedIn
    private fun main(act:()->Unit) = ins.runOnMainSync(act)
    @After fun cleanup() {
        main { owners.forEach { it.viewModelStore.clear() } }
        db.close()
    }
    private suspend fun waitSigned(f:(SessionState.SignedIn)->Boolean) =
        withTimeout(8_000) { model.state.filterIsInstance<SessionState.SignedIn>().first(f) }
    private suspend fun setup(store:ReceiptStore=rows, reply:(String) -> Pair<Int,String>) {
        val sessions = object : StudySessionStore {
            override suspend fun load() = SavedStudySession("sample@example.com",session)
            override suspend fun save(value:SavedStudySession) = true
            override suspend fun clear() = true
        }
        val api=StudyApi(networkAvailable={ false },openConnection={ url->
            object: HttpURLConnection(url) {
                val buf=ByteArrayOutputStream()
                val result by lazy {
                    when(val path=url.path.removePrefix("/api/v1")) {
                        "/points/balance" -> 200 to """{"balance":"70"}"""
                        "/chaoxing/courses" -> 200 to """{"courses":[{"id":"81_104_207","name":"sample"}]}"""
                        "/course/chapters/81_104_207" -> 200 to """{"chapters":[]}"""
                        "/chaoxing/history" -> 200 to """{"data":[]}"""
                        "/chaoxing/tasks" -> 200 to """{"data":[{"courseId":"A","type":"normal","status":"active"},{"courseId":"B","type":"normal","status":"active"}]}"""
                        else -> {
                            if (path in listOf("/chaoxing/sign","/course/start","/icve/sign")) {
                                check(buf.size()>0)
                                writes.incrementAndGet()
                            }
                            reply(path)
                        }
                    }
                }
                override fun getResponseCode() = result.first
                override fun getInputStream() = result.second.byteInputStream()
                override fun getErrorStream() = result.second.byteInputStream()
                override fun getOutputStream() = buf
                override fun connect() = Unit
                override fun disconnect() = Unit
                override fun usingProxy() = false
            }
        })
        main {
            val owner = object:ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }
            owners.add(owner)
            val factory=viewModelFactory { initializer { StudyViewModel(sessions,api,null,CourseTaskRepository(api,store)) } }
            model=ViewModelProvider(owner,factory)[StudyViewModel::class.java]
        }
        waitSigned { true }
    }
    private suspend fun targets():List<AttendanceTarget> {
        main { model.loadChaoxingPendingAttendance() }
        val value = waitSigned { it.learning.chaoxingPendingAttendance is LoadState.Ready }
        return (value.learning.chaoxingPendingAttendance as LoadState.Ready).value.map { it.target!! }
    }
    private fun sign(t:AttendanceTarget):Boolean {
        var accepted=false
        main { accepted=model.submitAttendance(attendance,null,t,"sample","sample") }
        return accepted
    }
    @Test fun blocksAAfterUnconfirmedAThenB() = runBlocking {
        setup { path ->
            check(path=="/chaoxing/sign")
            if(writes.get()==1) 503 to "{}" else 200 to """{"success":true}"""
        }
        val (a,b)=targets()
        assertTrue(sign(a))
        waitSigned { it.learning.attendanceSubmission?.unconfirmed==true }
        assertFalse(sign(a))
        assertTrue(sign(b))
        waitSigned { it.learning.attendanceSubmission?.result is LoadState.Ready }
        val again=sign(a)
        if(again) waitSigned { it.learning.attendanceSubmission?.result is LoadState.Ready }
        assertFalse("A accepted again after B. Total writes="+writes.get(),again)
    }
    @Test fun offlineAfterBodyWasSentBlocksRetry() = runBlocking {
        setup { path -> check(path=="/chaoxing/sign"); throw IOException("offline after writing body") }
        val a=targets().first()
        assertTrue(sign(a))
        val state=waitSigned { it.learning.attendanceSubmission?.result is LoadState.Failed }
        val reason=(state.learning.attendanceSubmission!!.result as LoadState.Failed).problem
        val again=sign(a)
        if(again) waitSigned { it.learning.attendanceSubmission?.result is LoadState.Failed }
        assertFalse("Second submission accepted. Reason="+reason+" writes="+writes.get(),again)
    }
    @Test fun icveSignedResultReconcilesUnconfirmedSubmission() = runBlocking {
        setup { path ->
            when(path) {
                "/icve/status"->200 to """{"success":true}"""
                "/icve/courses"->200 to """{"courses":[{"courseId":"42","courseName":"test"}]}"""
                "/icve/signs" -> 200 to if(writes.get()==0) """{"signs":[{"signId":"6","myStatus":0}]}""" else """{"signs":[{"signId":"6","myStatus":1}]}"""
                "/icve/sign"->503 to "{}"
                else->error(path)
            }
        }
        val p=LearningPage.ICVE_ATTENDANCE
        main { model.loadCourses(p.platform) }
        val state=waitSigned { it.learning.catalog(p.platform) is LoadState.Ready }
        val key=(state.learning.catalog(p.platform) as LoadState.Ready).value.single().detailKey!!
        main { model.loadCourseDetail(p,key) }
        fun entry(s:SessionState.SignedIn)=((s.learning.detail?.content as? LoadState.Ready)?.value as? CourseContent.Attendance)?.entries?.single()
        val target=entry(waitSigned { entry(it)?.target!=null })!!.target!!
        main { check(model.submitAttendance(p,key,target,"","")) }
        val signed=waitSigned { entry(it)?.status==AttendanceStatus.SIGNED }
        assertFalse("Activity SIGNED still has an unconfirmed receipt",signed.learning.attendanceSubmission?.unconfirmed==true)
    }
    private suspend fun courseReady() {
        main { model.loadCourses(course.page.platform) }
        waitSigned { it.learning.catalog(course.page.platform) is LoadState.Ready }
        main { model.loadCourseDetail(course.page,course.courseKey) }
        waitSigned { it.learning.detail?.content is LoadState.Ready }
    }
    @Test fun confirmedCourseLinkSurvivesSecondRejection() = runBlocking {
        setup { path ->
            check(path=="/course/start")
            if(writes.get()==1) 200 to """{"task_id":"old-id"}""" else 402 to """{"detail":"insufficient"}"""
        }
        courseReady()
        main { model.startCourseTask(course,CourseTaskOptions()) }
        waitSigned { it.courseTaskReceipts[course]==LoadState.Ready("old-id") }
        main { model.startCourseTask(course,CourseTaskOptions()) }
        waitSigned { (it.courseTaskReceipts[course] as? LoadState.Failed)?.problem==ApiProblem.INSUFFICIENT_POINTS }
        assertEquals("old-id",rows.list(session.localId).single().taskId)
        main { model.dismissCourseTaskFailure(course,ApiProblem.INSUFFICIENT_POINTS) }
        ins.waitForIdleSync()
        assertEquals("Old ID persisted but unreachable via the course receipt",LoadState.Ready("old-id"),current.courseTaskReceipts[course])
    }
    @Test fun confirmationWriteFailureSurvivesViewModelRecreation() = runBlocking {
        val broken=object:ReceiptStore by rows {
            override suspend fun confirm(owner:String,page:LearningPage,course:String,taskId:String) {
                throw StudyApiException(ApiProblem.RECEIPT_STORAGE)
            }
        }
        setup(broken) { 200 to """{"task_id":"server-id"}""" }
        courseReady()
        main { model.startCourseTask(course,CourseTaskOptions()) }
        waitSigned { it.courseTaskReceipts[course]==LoadState.Ready("server-id") }
        main { owners.last().viewModelStore.clear() }
        setup { error(it) }
        assertEquals(1,writes.get())
        assertEquals("After reopen",LoadState.Ready("server-id"),current.courseTaskReceipts[course])
    }
    @Test fun v1NullReceiptRemainsBlockedAfterMigration() = runBlocking {
        val name="audit-"+UUID.randomUUID()+".db"
        val file=ctx.getDatabasePath(name)
        file.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file,null).use {
            it.execSQL("CREATE TABLE course_receipts (owner TEXT NOT NULL, page TEXT NOT NULL, course TEXT NOT NULL, taskId TEXT, PRIMARY KEY(owner,page,course))")
            it.execSQL("INSERT INTO course_receipts VALUES(?,?,?,NULL)",arrayOf(session.localId,course.page.name,course.courseKey))
            it.version=1
        }
        val real=Room.databaseBuilder(ctx,StudyDatabase::class.java,name).addMigrations(*StudyDatabaseMigrations).build()
        try {
            val store=RoomReceiptStore(real.receipts())
            assertFalse("v1 pending allowed a new reservation",store.reserve(session.localId,course.page,course.courseKey))
        } finally {
            real.close()
            ctx.deleteDatabase(name)
        }
    }
    @Test fun staleSessionExpiryDoesNotLogOutCurrentUser() = runBlocking {
        setup { error(it) }
        main { model.expireSession(StudySession("old",null)) }
        ins.waitForIdleSync()
        assertSame(session,current.session)
    }
}
