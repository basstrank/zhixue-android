package asia.iceleo.study.ui

import android.app.Application
import androidx.core.content.pm.PackageInfoCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import asia.iceleo.study.ui.update.UpdateViewModel
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection
import java.net.URLStreamHandler
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

// Run this class alone in a fresh AndroidJUnitRunner process on an isolated emulator.
// The process-local HTTPS handler never opens a socket and ends with this test process.
@RunWith(AndroidJUnit4::class)
class IndependentUpdateReviewTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val app = ins.targetContext.applicationContext as Application
    private val hits = AtomicInteger(0)
    private val prefs = app.getSharedPreferences("app_update",0)
    @Suppress("DEPRECATION")
    private val installedCode = PackageInfoCompat.getLongVersionCode(
        app.packageManager.getPackageInfo(app.packageName,0)
    )
    private val nextCode = installedCode + 1
    private val response = """{"update_available":true,"force":true,"policy":{"checkIntervalHours":24},"latest":{"versionName":"fixture","versionCode":$nextCode,"minSupportedVersionCode":$nextCode,"sha256":"${"ab".repeat(32)}","downloadUrl":"https://study.iceleo.asia/download/android/fixture.apk"}}"""
    private fun check(model:UpdateViewModel,manual:Boolean=false) {
        ins.runOnMainSync { model.check(manual) }
    }
    @Test fun requiredOfferIsRestoredBeforeAutomaticThrottle()=runBlocking {
        val before=prefs.all.toMap()
        try {
            URL.setURLStreamHandlerFactory { scheme ->
                if (scheme!="https") null else object:URLStreamHandler() {
                    override fun openConnection(url:URL):URLConnection {
                        require(url.host=="study.iceleo.asia" && url.path=="/api/v1/app/update")
                        hits.incrementAndGet()
                        return object:HttpURLConnection(url) {
                            override fun getResponseCode()=200
                            override fun getInputStream()=response.byteInputStream()
                            override fun disconnect()=Unit
                            override fun connect()=Unit
                            override fun usingProxy()=false
                        }
                    }
                }
            }
            prefs.edit().clear().commit()
            val first=UpdateViewModel(app)
            check(first)
            withTimeout(5_000) { first.state.first { it.visible && it.offer?.required==true } }
            assertEquals(1,hits.get())
            assertTrue(prefs.getLong("lastSuccessAt",0)>0)
            val reopened=UpdateViewModel(app)
            check(reopened)
            val blocked=withTimeoutOrNull(2_000) { reopened.state.first { it.visible && it.offer?.required==true } }!=null
            val requests=hits.get()
            check(reopened,true)
            withTimeout(5_000) { reopened.state.first { it.visible && it.offer?.required==true } }
            assertTrue("Required on first open, auto-checks after recreation="+(requests-1)+", blocked="+blocked+", manual check brings back required offer=true",blocked)
        } finally {
            val edit=prefs.edit().clear()
            for ((k,v) in before) when(v) {
                is String->edit.putString(k,v)
                is Int->edit.putInt(k,v)
                is Boolean->edit.putBoolean(k,v)
                is Long->edit.putLong(k,v)
                is Float->edit.putFloat(k,v)
            }
            edit.commit()
        }
    }
}
