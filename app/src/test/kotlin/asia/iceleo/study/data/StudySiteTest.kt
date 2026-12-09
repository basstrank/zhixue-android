package asia.iceleo.study.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StudySiteTest {
    @Test
    fun everyPageOpensOnTheStudyOrigin() {
        StudyPage.entries.forEach { page ->
            val target = checkNotNull(secureWebUrl(page.url))
            assertTrue(isStudyOrigin(target))
        }
    }

    @Test
    fun onlyTheExactHttpsOriginIsKeptInTheInAppPage() {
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
    fun onlyTheFiveStudyOriginLearningLinksOpenNativeDestinations() {
        assertEquals(5, LearningPage.entries.size)
        LearningPage.entries.forEach { learning ->
            assertEquals(learning, LearningPage.forName(learning.page.name))
            assertEquals(learning, LearningPage.forUrl(learning.page.url + "/?from=menu"))
        }
        assertNull(LearningPage.forUrl("https://study.iceleo.asia.example.org/icve-signin"))
        assertNull(LearningPage.forUrl("https://study.iceleo.asia:8443/icve-signin"))
        assertNull(LearningPage.forUrl("https://study.iceleo.asia/tutorial.html"))
        assertNull(LearningPage.forName(StudyPage.WALLET.name))
    }
}
