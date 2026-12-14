package asia.iceleo.study.data

import androidx.core.content.pm.PackageInfoCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import asia.iceleo.study.data.update.UpdateOffer
import asia.iceleo.study.data.update.UpdatePackage
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UpdatePackageTest {
    @Suppress("DEPRECATION")
    @Test
    fun verifiesRealApkAndRejectsHashVersionPackageAndDowngradeMismatches() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        val apk = File(app.applicationInfo.sourceDir)
        val installed = PackageInfoCompat.getLongVersionCode(app.packageManager.getPackageInfo(app.packageName, 0))
        val offer = UpdateOffer(installed, "fixture", apk.length(), fileHash(apk), "", "", false)
        val verification = UpdatePackage(app)
        verification.validate(apk, offer, installed - 1)
        assertThrows(IOException::class.java) { verification.validate(apk, offer, installed) }
        assertThrows(IOException::class.java) {
            verification.validate(apk, offer.copy(code = installed + 1), installed - 1)
        }
        assertThrows(IOException::class.java) {
            verification.validate(apk, offer.copy(sha256 = "00".repeat(32)), installed - 1)
        }
        assertThrows(IOException::class.java) {
            verification.validate(apk, offer.copy(size = apk.length() + 1), installed - 1)
        }
        val other = File(instrumentation.context.applicationInfo.sourceDir)
        assertThrows(IOException::class.java) {
            verification.validate(other, offer.copy(size = other.length(), sha256 = fileHash(other)), 0)
        }
    }

    private fun fileHash(file: File): String = MessageDigest.getInstance("SHA-256")
        .digest(file.readBytes()).joinToString("") { "%02x".format(it) }
}
