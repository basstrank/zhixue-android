package asia.iceleo.study.data

import android.annotation.TargetApi
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale

private const val MAX_SOURCE_BYTES = 64 * 1024 * 1024
private const val MAX_SOURCE_PIXELS = 64L * 1024 * 1024
private const val MAX_SOURCE_EDGE = 16_384
private const val VALIDATION_EDGE = 512
private const val COMPRESSION_EDGE = 2_048
private const val COMPRESSION_ATTEMPTS = 5

internal class FeedbackImageException(message: String) : IOException(message)

internal fun prepareFeedbackUpload(input: InputStream, cacheDir: File, originalName: String?): StudyUpload {
    val source = File.createTempFile("feedback-", ".image", cacheDir)
    try {
        val sourceSize = source.outputStream().use { output ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var total = 0
            while (true) {
                val count = input.read(buffer, 0, minOf(buffer.size, MAX_SOURCE_BYTES - total + 1))
                if (count < 0) break
                total += count
                if (total > MAX_SOURCE_BYTES) throw sourceTooLarge()
                output.write(buffer, 0, count)
            }
            total
        }
        if (sourceSize == 0) throw FeedbackImageException("无法读取截图")

        val keepOriginal = sourceSize <= FEEDBACK_MAX_IMAGE_BYTES
        val maxEdge = if (keepOriginal) VALIDATION_EDGE else COMPRESSION_EDGE
        val (bitmap, mime) = if (Build.VERSION.SDK_INT >= 28) {
            decodeFeedbackImage(source, maxEdge)
        } else {
            decodeLegacyFeedbackImage(source, maxEdge, applyOrientation = !keepOriginal)
        }
        val bytes = try {
            if (keepOriginal) source.readBytes() else compressFeedbackImage(bitmap, mime)
        } finally {
            bitmap.recycle()
        }
        return StudyUpload(feedbackImageName(originalName, mime), mime, bytes)
    } finally {
        source.delete()
    }
}

@TargetApi(28)
private fun decodeFeedbackImage(source: File, maxEdge: Int): Pair<Bitmap, String> {
    var mime = ""
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(source)) { decoder, info, _ ->
        mime = requireFeedbackMime(info.mimeType)
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        decoder.setTargetSampleSize(feedbackSampleSize(info.size.width, info.size.height, maxEdge))
    }
    return bitmap to mime
}

private fun decodeLegacyFeedbackImage(source: File, maxEdge: Int, applyOrientation: Boolean): Pair<Bitmap, String> {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(source.path, options)
    val mime = requireFeedbackMime(options.outMimeType)
    options.inSampleSize = feedbackSampleSize(options.outWidth, options.outHeight, maxEdge)
    options.inJustDecodeBounds = false
    options.inPreferredConfig = Bitmap.Config.ARGB_8888
    options.inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
    val bitmap = BitmapFactory.decodeFile(source.path, options) ?: throw FeedbackImageException("无法读取截图")
    return (if (applyOrientation && mime == "image/jpeg") orientLegacyJpeg(bitmap, source) else bitmap) to mime
}

private fun requireFeedbackMime(mime: String?): String = mime?.takeIf { it in feedbackImageTypes }
    ?: throw FeedbackImageException("截图需要为 JPEG、PNG 或 WebP 格式")

private fun feedbackSampleSize(width: Int, height: Int, maxEdge: Int): Int {
    if (width <= 0 || height <= 0) throw FeedbackImageException("无法读取截图")
    val edge = maxOf(width, height)
    if (edge > MAX_SOURCE_EDGE || width.toLong() * height > MAX_SOURCE_PIXELS) throw sourceTooLarge()
    var sample = 1
    while (edge > maxEdge * sample) sample *= 2
    return sample
}

private fun orientLegacyJpeg(bitmap: Bitmap, source: File): Bitmap {
    val orientation = try {
        ExifInterface(source.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    } catch (_: IOException) {
        return bitmap
    }
    val matrix = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> {
            matrix.setRotate(90f)
            matrix.postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
        ExifInterface.ORIENTATION_TRANSVERSE -> {
            matrix.setRotate(-90f)
            matrix.postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
        else -> return bitmap
    }
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).also {
        if (it !== bitmap) bitmap.recycle()
    }
}

@Suppress("DEPRECATION")
private fun compressFeedbackImage(original: Bitmap, mime: String): ByteArray {
    val format = when (mime) {
        "image/jpeg" -> Bitmap.CompressFormat.JPEG
        "image/png" -> Bitmap.CompressFormat.PNG
        else -> if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
    }
    var bitmap = original
    try {
        repeat(COMPRESSION_ATTEMPTS) { attempt ->
            val output = BoundedFeedbackOutput()
            if (!bitmap.compress(format, 86, output)) throw FeedbackImageException("无法压缩截图，请换一张图片")
            output.bytesIfWithinLimit()?.let { return it }
            if (attempt + 1 < COMPRESSION_ATTEMPTS) {
                val smaller = Bitmap.createScaledBitmap(
                    bitmap, (bitmap.width * 3 / 4).coerceAtLeast(1), (bitmap.height * 3 / 4).coerceAtLeast(1), true,
                )
                if (bitmap !== original && bitmap !== smaller) bitmap.recycle()
                bitmap = smaller
            }
        }
        throw FeedbackImageException("无法将截图压缩到 2 MB，请裁剪后重试")
    } finally {
        if (bitmap !== original) bitmap.recycle()
    }
}

private class BoundedFeedbackOutput : OutputStream() {
    private val content = ByteArrayOutputStream()
    private var exceededLimit = false

    override fun write(value: Int) {
        if (exceededLimit || content.size() == FEEDBACK_MAX_IMAGE_BYTES) exceededLimit = true
        else content.write(value)
    }

    override fun write(bytes: ByteArray, offset: Int, count: Int) {
        if (exceededLimit || count > FEEDBACK_MAX_IMAGE_BYTES - content.size()) exceededLimit = true
        else content.write(bytes, offset, count)
    }

    fun bytesIfWithinLimit(): ByteArray? = if (exceededLimit || content.size() == 0) null else content.toByteArray()
}

private fun feedbackImageName(originalName: String?, mime: String): String {
    val name = originalName.orEmpty().substringAfterLast('/').substringAfterLast('\\').trim()
    val extension = if (mime == "image/jpeg") "jpg" else mime.substringAfter('/')
    val originalExtension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    if (originalExtension == extension || (extension == "jpg" && originalExtension == "jpeg")) return name
    return "${name.substringBeforeLast('.').ifBlank { "截图" }}.$extension"
}

private fun sourceTooLarge() = FeedbackImageException("截图原图过大，请裁剪后重试")
