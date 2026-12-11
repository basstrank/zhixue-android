package asia.iceleo.study.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AnnouncementImageSourceTest {
    @Test
    fun resolvesSiteRelativeAndAbsoluteHttpsImages() {
        assertEquals(
            "https://study.iceleo.asia/images/notice.png",
            announcementImageSource("/images/notice.png")?.toString(),
        )
        assertEquals(
            "https://study.iceleo.asia:443/images/notice.png",
            announcementImageSource("https://study.iceleo.asia:443/images/notice.png")?.toString(),
        )
    }

    @Test
    fun rejectsImageSourcesOutsideTheStudyOrigin() {
        val rejected = listOf(
            "//cdn.example.org/notice.png",
            "https://study.iceleo.asia.example.org/notice.png",
            "https://study.iceleo.asia@other.example.org/notice.png",
            "https://account@study.iceleo.asia/notice.png",
            "https://study.iceleo.asia:8443/notice.png",
            "http://study.iceleo.asia/notice.png",
            "data:image/png;base64,AA",
            "file:///notice.png",
            "https://study.iceleo.asia/invalid image.png",
            "",
        )
        rejected.forEach { assertNull(it, announcementImageSource(it)) }
    }
}
