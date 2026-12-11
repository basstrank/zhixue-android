package asia.iceleo.study.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.zip.CRC32
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FeedbackAttachmentsTest {
    @get:Rule
    val cache = TemporaryFolder(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)

    @Suppress("DEPRECATION")
    @Test
    fun keepsSmallSupportedImagesByteForByte() {
        val cases = listOf(
            Triple(Bitmap.CompressFormat.JPEG, "相机.JPEG", "image/jpeg"),
            Triple(Bitmap.CompressFormat.PNG, "截图.png", "image/png"),
            Triple(Bitmap.CompressFormat.WEBP, "截图.webp", "image/webp"),
        )
        for ((format, name, mime) in cases) {
            val original = encodeImage(32, format)

            val upload = original.inputStream().use { prepareFeedbackUpload(it, cache.root, name) }

            assertArrayEquals(original, upload.bytes)
            assertEquals(name, upload.name)
            assertEquals(mime, upload.mimeType)
        }
    }

    @Test
    fun usesTheDecodedFormatForTheNameAndData() {
        val original = encodeImage(32, Bitmap.CompressFormat.PNG)

        val upload = original.inputStream().use { prepareFeedbackUpload(it, cache.root, "截图.jpg") }

        assertArrayEquals(original, upload.bytes)
        assertEquals("截图.png", upload.name)
        assertEquals("image/png", upload.mimeType)
    }

    @Test
    fun keepsPngAtExactlyTwoMebibytes() {
        val png = encodeImage(32, Bitmap.CompressFormat.PNG)
        val limit = 2 * 1024 * 1024
        val chunkType = "tEXt".encodeToByteArray()
        val text = ByteArray(limit - png.size - 12) { 'A'.code.toByte() }
        "Comment\u0000".encodeToByteArray().copyInto(text)
        val checksum = CRC32().apply {
            update(chunkType)
            update(text)
        }
        val endChunk = png.size - 12
        val original = ByteBuffer.allocate(limit)
            .put(png, 0, endChunk)
            .putInt(text.size).put(chunkType).put(text).putInt(checksum.value.toInt())
            .put(png, endChunk, 12)
            .array()

        val upload = original.inputStream().use { prepareFeedbackUpload(it, cache.root, "截图.png") }

        assertArrayEquals(original, upload.bytes)
    }

    @Test
    fun compressesLargePngWithinTheLimitAndRemovesTemporarySource() {
        val original = encodeImage(1600, Bitmap.CompressFormat.PNG)
        assertTrue(original.size > 2 * 1024 * 1024)

        val upload = original.inputStream().use { prepareFeedbackUpload(it, cache.root, "截图.png") }

        assertEquals("截图.png", upload.name)
        assertEquals("image/png", upload.mimeType)
        assertTrue(upload.bytes.size in 1..(2 * 1024 * 1024))
        val decoded = BitmapFactory.decodeByteArray(upload.bytes, 0, upload.bytes.size)
        assertNotNull(decoded)
        try {
            assertTrue(decoded!!.hasAlpha())
            assertTrue(decoded.width < 1600)
        } finally {
            decoded?.recycle()
        }
        assertTrue(cache.root.list().orEmpty().isEmpty())
    }

    @Test
    fun rejectsInvalidDataEvenWithARecognizedExtension() {
        assertThrows(IOException::class.java) {
            "not an image".byteInputStream().use { prepareFeedbackUpload(it, cache.root, "截图.jpeg") }
        }
    }

    private fun encodeImage(edge: Int, format: Bitmap.CompressFormat): ByteArray {
        val random = Random(17)
        val colors = IntArray(edge * edge) { random.nextInt() }
        val bitmap = Bitmap.createBitmap(colors, edge, edge, Bitmap.Config.ARGB_8888)
        return try {
            ByteArrayOutputStream().use { output ->
                assertTrue(bitmap.compress(format, 90, output))
                output.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }
}
