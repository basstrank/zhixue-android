package asia.iceleo.study.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.text.Editable
import android.text.Html
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BulletSpan
import android.text.style.ImageSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.SubscriptSpan
import android.text.style.SuperscriptSpan
import android.text.style.TypefaceSpan
import android.text.style.URLSpan
import android.text.style.UnderlineSpan
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import asia.iceleo.study.data.STUDY_ORIGIN
import asia.iceleo.study.data.isStudyOrigin
import asia.iceleo.study.data.secureWebUrl
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xml.sax.XMLReader

private const val MAX_ANNOUNCEMENT_IMAGES = 8
private const val MAX_ANNOUNCEMENT_IMAGE_BYTES = 2 * 1024 * 1024
private const val MAX_ANNOUNCEMENT_SOURCE_DIMENSION = 8192
private const val MAX_ANNOUNCEMENT_BITMAP_DIMENSION = 1024
private val announcementImageTypes = setOf("image/png", "image/jpeg", "image/webp", "image/gif", "image/avif")
private val announcementOrigin = URI.create("$STUDY_ORIGIN/")
private val hiddenAnnouncementTags = setOf("script", "style", "iframe", "object", "template")

@Composable
internal fun AnnouncementContent(html: String) {
    var linkToCopy by remember(html) { mutableStateOf<String?>(null) }
    val linkStyles = TextLinkStyles(
        style = SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline),
    )
    val blocks = remember(html, linkStyles) { announcementBlocks(html, linkStyles) { linkToCopy = it } }
    val imageSources = remember(blocks) {
        blocks.filterIsInstance<AnnouncementBlock.Picture>().mapNotNull { it.source }
            .distinct().take(MAX_ANNOUNCEMENT_IMAGES)
    }
    val images = remember(imageSources) { mutableStateMapOf<URI, ImageBitmap?>() }
    LaunchedEffect(imageSources) {
        for (source in imageSources) {
            images[source] = withContext(Dispatchers.IO) { readAnnouncementImage(source) }
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (block in blocks) {
            when (block) {
                is AnnouncementBlock.Copy -> Text(
                    block.text,
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.bodyLarge,
                )
                is AnnouncementBlock.Picture -> {
                    val source = block.source
                    val link = block.link
                    val modifier = if (link == null) Modifier else Modifier.clickable { linkToCopy = link }
                    AnnouncementImage(
                        bitmap = images[source],
                        loading = source != null && source in imageSources && !images.containsKey(source),
                        modifier = modifier,
                    )
                }
            }
        }
    }

    linkToCopy?.let { address ->
        val clipboard = LocalContext.current.getSystemService(ClipboardManager::class.java)
        AlertDialog(
            onDismissRequest = { linkToCopy = null },
            title = { Text("公告链接") },
            text = { Text(address) },
            dismissButton = { TextButton(onClick = { linkToCopy = null }) { Text("关闭") } },
            confirmButton = {
                TextButton(onClick = {
                    clipboard?.setPrimaryClip(ClipData.newPlainText("公告链接", address))
                    linkToCopy = null
                }) { Text("复制链接") }
            },
        )
    }
}

@Composable
private fun AnnouncementImage(bitmap: ImageBitmap?, loading: Boolean, modifier: Modifier) {
    if (bitmap == null) {
        Surface(
            modifier = modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            shape = MaterialTheme.shapes.medium,
        ) {
            Text(
                if (loading) "正在读取公告图片" else "公告图片暂不可用",
                Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    } else {
        Image(
            bitmap,
            contentDescription = "公告图片",
            modifier = modifier.fillMaxWidth().heightIn(max = 400.dp),
            contentScale = ContentScale.Fit,
        )
    }
}

private sealed interface AnnouncementBlock {
    data class Copy(val text: AnnotatedString) : AnnouncementBlock
    data class Picture(val source: URI?, val link: String?) : AnnouncementBlock
}

private fun announcementBlocks(
    html: String,
    linkStyles: TextLinkStyles,
    onLink: (String) -> Unit,
): List<AnnouncementBlock> {
    val flags = Html.FROM_HTML_MODE_COMPACT and Html.FROM_HTML_SEPARATOR_LINE_BREAK_PARAGRAPH.inv()
    val text = SpannableStringBuilder(Html.fromHtml(html, flags, null, AnnouncementTags()))
    text.labelListItems()
    val pictures = text.getSpans(0, text.length, ImageSpan::class.java).sortedBy { text.getSpanStart(it) }
    return buildList {
        var start = 0
        for (picture in pictures) {
            val imageStart = text.getSpanStart(picture)
            val imageEnd = text.getSpanEnd(picture)
            text.announcementText(start, imageStart, linkStyles, onLink)?.let { add(AnnouncementBlock.Copy(it)) }
            val imageLink = text.getSpans(imageStart, imageEnd, URLSpan::class.java).firstOrNull()?.url
            add(AnnouncementBlock.Picture(announcementImageSource(picture.source), announcementUrl(imageLink)?.toASCIIString()))
            start = imageEnd
        }
        text.announcementText(start, text.length, linkStyles, onLink)?.let { add(AnnouncementBlock.Copy(it)) }
    }
}

private fun Spanned.announcementText(
    from: Int,
    to: Int,
    linkStyles: TextLinkStyles,
    onLink: (String) -> Unit,
): AnnotatedString? {
    var start = from
    var end = to
    while (start < end && this[start].isWhitespace()) start++
    while (end > start && this[end - 1].isWhitespace()) end--
    if (start == end) return null

    val result = AnnotatedString.Builder(subSequence(start, end).toString())
    for (span in getSpans(start, end, Any::class.java)) {
        val spanStart = getSpanStart(span).coerceAtLeast(start) - start
        val spanEnd = getSpanEnd(span).coerceAtMost(end) - start
        if (spanStart >= spanEnd) continue

        if (span is URLSpan) {
            val address = announcementUrl(span.url)?.toASCIIString() ?: continue
            result.addLink(LinkAnnotation.Clickable(address, linkStyles) { onLink(address) }, spanStart, spanEnd)
        } else {
            span.announcementStyle()?.let { result.addStyle(it, spanStart, spanEnd) }
        }
    }
    return result.toAnnotatedString()
}

private fun Any.announcementStyle(): SpanStyle? = when (this) {
    is StyleSpan -> SpanStyle(
        fontWeight = if (style and Typeface.BOLD != 0) FontWeight.Bold else null,
        fontStyle = if (style and Typeface.ITALIC != 0) FontStyle.Italic else null,
    )
    is RelativeSizeSpan -> SpanStyle(fontSize = sizeChange.em)
    is TypefaceSpan -> if (family == "monospace") SpanStyle(fontFamily = FontFamily.Monospace) else null
    is StrikethroughSpan -> SpanStyle(textDecoration = TextDecoration.LineThrough)
    is UnderlineSpan -> SpanStyle(textDecoration = TextDecoration.Underline)
    is SuperscriptSpan -> SpanStyle(baselineShift = BaselineShift.Superscript)
    is SubscriptSpan -> SpanStyle(baselineShift = BaselineShift.Subscript)
    else -> null
}

private class OrderedList

private data class AnnouncementListItem(val start: Int, val end: Int, val order: OrderedList?)

private class AnnouncementTags : Html.TagHandler {
    private data class TagStart(val name: String)

    override fun handleTag(opening: Boolean, tag: String, output: Editable, xmlReader: XMLReader) {
        if (tag != "ol" && tag !in hiddenAnnouncementTags) return
        if (opening) {
            output.setSpan(TagStart(tag), output.length, output.length, Spanned.SPAN_MARK_MARK)
            return
        }

        val marker = output.getSpans(0, output.length, TagStart::class.java).lastOrNull { it.name == tag } ?: return
        val start = output.getSpanStart(marker)
        output.removeSpan(marker)
        if (start >= output.length) return
        if (tag == "ol") {
            output.setSpan(OrderedList(), start, output.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        } else {
            output.delete(start, output.length)
        }
    }
}

private fun SpannableStringBuilder.labelListItems() {
    val items = getSpans(0, length, BulletSpan::class.java).map { bullet ->
        val start = getSpanStart(bullet)
        val orderedList = getSpans(start, start, OrderedList::class.java)
            .filter { getSpanEnd(it) > start }
            .maxWithOrNull(compareBy<OrderedList>(::getSpanStart).thenByDescending(::getSpanEnd))
        AnnouncementListItem(start, getSpanEnd(bullet), orderedList)
    }.sortedWith(compareBy<AnnouncementListItem> { it.start }.thenByDescending { it.end }).distinctBy { it.start }

    val counts = mutableMapOf<OrderedList, Int>()
    val parents = ArrayDeque<AnnouncementListItem>()
    val labels = items.map { item ->
        while (parents.isNotEmpty() && parents.last().end <= item.start) parents.removeLast()
        val list = item.order
        val label = if (list == null || list == parents.lastOrNull()?.order) {
            "•"
        } else {
            val number = counts.getOrDefault(list, 0) + 1
            counts[list] = number
            "$number."
        }
        val indent = "\u00a0\u00a0".repeat(parents.size.coerceAtMost(6))
        parents.addLast(item)
        item.start to "$indent$label\u00a0"
    }
    for ((start, label) in labels.asReversed()) insert(start, label)
}

private fun announcementUrl(raw: String?): URI? {
    if (raw.isNullOrBlank()) return null
    val absolute = try {
        announcementOrigin.resolve(raw.trim())
    } catch (_: IllegalArgumentException) {
        return null
    }
    return secureWebUrl(absolute.toString())
}

internal fun announcementImageSource(raw: String?): URI? = announcementUrl(raw)?.takeIf(::isStudyOrigin)

private fun readAnnouncementImage(source: URI): ImageBitmap? = try {
    val connection = source.toURL().openConnection() as HttpsURLConnection
    try {
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.connectTimeout = 8_000
        connection.readTimeout = 8_000
        connection.setRequestProperty("Accept", announcementImageTypes.joinToString(", "))
        if (connection.responseCode != 200 || connection.contentLengthLong > MAX_ANNOUNCEMENT_IMAGE_BYTES) {
            null
        } else if (connection.contentType?.substringBefore(';')?.trim()?.lowercase() !in announcementImageTypes) {
            null
        } else {
            val bytes = connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > MAX_ANNOUNCEMENT_IMAGE_BYTES) return null
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            decodeAnnouncementImage(bytes)
        }
    } finally {
        connection.disconnect()
    }
} catch (_: IOException) {
    null
} catch (_: SecurityException) {
    null
}

private fun decodeAnnouncementImage(bytes: ByteArray): ImageBitmap? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    if (options.outWidth !in 1..MAX_ANNOUNCEMENT_SOURCE_DIMENSION ||
        options.outHeight !in 1..MAX_ANNOUNCEMENT_SOURCE_DIMENSION
    ) return null

    val largestDimension = maxOf(options.outWidth, options.outHeight)
    options.inJustDecodeBounds = false
    options.inSampleSize = 1
    while (largestDimension > MAX_ANNOUNCEMENT_BITMAP_DIMENSION * options.inSampleSize) {
        options.inSampleSize *= 2
    }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
}
