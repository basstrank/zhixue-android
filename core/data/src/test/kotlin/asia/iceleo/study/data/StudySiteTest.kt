package asia.iceleo.study.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StudySiteTest {
    @Test
    fun firstPartyResourcesRequireTheExactHttpsOrigin() {
        assertTrue(isStudyOrigin(checkNotNull(secureWebUrl("https://study.iceleo.asia:443/wallet"))))
        assertFalse(isStudyOrigin(checkNotNull(secureWebUrl("https://study.iceleo.asia.example.org"))))
        assertFalse(isStudyOrigin(checkNotNull(secureWebUrl("https://study.iceleo.asia:8443/wallet"))))
        assertNotNull(secureWebUrl("https://example.org/authorization"))
    }

    @Test
    fun rejectsInsecureOrCredentialBearingUrls() {
        assertNull(secureWebUrl("http://study.iceleo.asia"))
        assertNull(secureWebUrl("https://account@study.iceleo.asia"))
        assertNull(secureWebUrl("javascript:void(0)"))
        assertNull(secureWebUrl("file:///data/local/example.html"))
    }

    @Test
    fun allFiveLearningPagesMapToTheirNativeDestinations() {
        assertEquals(5, LearningPage.entries.size)
        LearningPage.entries.forEach { learning ->
            assertEquals(learning, LearningPage.forName(learning.page.name))
        }
        assertNull(LearningPage.forName(StudyPage.WALLET.name))
    }
}
