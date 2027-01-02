package com.elymbot.android.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.os.ParcelFileDescriptor
import android.text.format.Formatter
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.elymbot.android.R
import com.elymbot.android.data.MaterialArchiveItem
import com.elymbot.android.data.MaterialArchiveKey
import com.elymbot.android.data.MaterialArchiveCursor
import com.elymbot.android.data.MaterialArchivePage
import com.elymbot.android.data.MaterialAvailability
import com.elymbot.android.data.MaterialCategory
import com.elymbot.android.data.MaterialEntry
import com.elymbot.android.data.MaterialResult
import com.elymbot.android.data.MaterialSession
import java.io.File
import java.io.InputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class MaterialTintColors(
    val background: Color,
    val foreground: Color,
)

@Composable
internal fun materialCategoryTint(category: MaterialCategory, lost: Boolean = false, pdf: Boolean = false): MaterialTintColors {
    val dark = SurfaceColor.luminance() < 0.5f
    if (lost) {
        return if (dark) MaterialTintColors(Color(0xFF38302C), Color(0xFFB0A095))
        else MaterialTintColors(Color(0xFFEBE5DE), Color(0xFF927E72))
    }
    if (pdf) {
        return if (dark) MaterialTintColors(Color(0xFF4A2B26), Color(0xFFFFA99A))
        else MaterialTintColors(Color(0xFFF7DDD4), Color(0xFF96392C))
    }
    return when (category) {
        MaterialCategory.CHAT -> if (dark) MaterialTintColors(Color(0xFF473327), Color(0xFFF0B798))
        else MaterialTintColors(Color(0xFFF1DFCF), Color(0xFF90512F))
        MaterialCategory.SUMMARY -> if (dark) MaterialTintColors(Color(0xFF2B3B2D), Color(0xFFB3D9B0))
        else MaterialTintColors(Color(0xFFE2EADB), Color(0xFF537150))
        MaterialCategory.CHECKPOINT -> if (dark) MaterialTintColors(Color(0xFF27373F), Color(0xFFA8CFE0))
        else MaterialTintColors(Color(0xFFE0E9EE), Color(0xFF4D7386))
        MaterialCategory.TOOL_RESULT -> if (dark) MaterialTintColors(Color(0xFF392D3E), Color(0xFFD7B9E0))
        else MaterialTintColors(Color(0xFFEBE1EE), Color(0xFF785483))
        MaterialCategory.ATTACHMENT -> if (dark) MaterialTintColors(Color(0xFF423623), Color(0xFFF0CB8D))
        else MaterialTintColors(Color(0xFFF6E6C7), Color(0xFF996524))
        MaterialCategory.WORKSPACE, MaterialCategory.USER_FILE ->
            if (dark) MaterialTintColors(Color(0xFF433228), Color(0xFFE7BEA2))
            else MaterialTintColors(Color(0xFFEFDFD0), Color(0xFF915735))
    }
}

@Composable
internal fun materialTypeTint(filter: MaterialTypeFilter): MaterialTintColors = when (filter) {
    MaterialTypeFilter.IMAGE -> materialCategoryTint(MaterialCategory.ATTACHMENT)
    MaterialTypeFilter.AUDIO -> materialCategoryTint(MaterialCategory.TOOL_RESULT)
    MaterialTypeFilter.VIDEO -> materialCategoryTint(MaterialCategory.CHECKPOINT)
    MaterialTypeFilter.DOCUMENT -> materialCategoryTint(MaterialCategory.SUMMARY)
    MaterialTypeFilter.CHAT -> materialCategoryTint(MaterialCategory.CHAT)
    MaterialTypeFilter.SUMMARY -> materialCategoryTint(MaterialCategory.SUMMARY)
    MaterialTypeFilter.CHECKPOINT -> materialCategoryTint(MaterialCategory.CHECKPOINT)
    MaterialTypeFilter.TOOL_RESULT -> materialCategoryTint(MaterialCategory.TOOL_RESULT)
}

internal enum class MaterialGlyphKind {
    FOLDER, CHAT, SUMMARY, CHECKPOINT, TOOL_RESULT, ATTACHMENT,
    IMAGE, AUDIO, VIDEO, DOCUMENT, SESSION, TYPE,
    SORT, SHARE, EXPORT, RENAME, DELETE, MOVE,
}

@Composable
internal fun MaterialGlyph(
    kind: MaterialGlyphKind,
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 21.dp,
) {
    Canvas(modifier.size(size)) {
        val sx = this.size.width / 24f
        val sy = this.size.height / 24f
        val strokeWidth = 1.75f * minOf(sx, sy)
        val stroke = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
        when (kind) {
            MaterialGlyphKind.FOLDER -> {
                val p = Path().apply {
                    moveTo(2.5f * sx, 7f * sy)
                    lineTo(2.5f * sx, 5.5f * sy)
                    quadraticTo(2.5f * sx, 4f * sy, 4f * sx, 4f * sy)
                    lineTo(9f * sx, 4f * sy)
                    lineTo(11.5f * sx, 7f * sy)
                    lineTo(20f * sx, 7f * sy)
                    quadraticTo(21.5f * sx, 7f * sy, 21.5f * sx, 8.5f * sy)
                    lineTo(21.5f * sx, 18f * sy)
                    quadraticTo(21.5f * sx, 19.5f * sy, 20f * sx, 19.5f * sy)
                    lineTo(4f * sx, 19.5f * sy)
                    quadraticTo(2.5f * sx, 19.5f * sy, 2.5f * sx, 18f * sy)
                    close()
                }
                drawPath(p, color = color, style = stroke)
            }
            MaterialGlyphKind.CHAT -> {
                val p = Path().apply {
                    moveTo(3.5f * sx, 15.5f * sy)
                    lineTo(3.5f * sx, 7f * sy)
                    quadraticTo(3.5f * sx, 4.5f * sy, 6f * sx, 4.5f * sy)
                    lineTo(18f * sx, 4.5f * sy)
                    quadraticTo(20.5f * sx, 4.5f * sy, 20.5f * sx, 7f * sy)
                    lineTo(20.5f * sx, 15f * sy)
                    quadraticTo(20.5f * sx, 17.5f * sy, 18f * sx, 17.5f * sy)
                    lineTo(9f * sx, 17.5f * sy)
                    lineTo(3.5f * sx, 20.5f * sy)
                    close()
                }
                drawPath(p, color = color, style = stroke)
                drawLine(color, Offset(8f * sx, 9.5f * sy), Offset(16f * sx, 9.5f * sy), strokeWidth, StrokeCap.Round)
                drawLine(color, Offset(8f * sx, 13.5f * sy), Offset(13f * sx, 13.5f * sy), strokeWidth, StrokeCap.Round)
            }
            MaterialGlyphKind.SUMMARY, MaterialGlyphKind.DOCUMENT -> {
                drawRoundRect(
                    color = color,
                    topLeft = Offset(5f * sx, 3.5f * sy),
                    size = Size(14f * sx, 17f * sy),
                    cornerRadius = CornerRadius(2f * sx, 2f * sy),
                    style = stroke,
                )
                drawLine(color, Offset(9f * sx, 8.5f * sy), Offset(15f * sx, 8.5f * sy), strokeWidth, StrokeCap.Round)
                drawLine(color, Offset(9f * sx, 12.5f * sy), Offset(15f * sx, 12.5f * sy), strokeWidth, StrokeCap.Round)
                drawLine(color, Offset(9f * sx, 16.5f * sy), Offset(12.5f * sx, 16.5f * sy), strokeWidth, StrokeCap.Round)
            }
            MaterialGlyphKind.CHECKPOINT -> {
                drawLine(color, Offset(6f * sx, 21f * sy), Offset(6f * sx, 4f * sy), strokeWidth, StrokeCap.Round)
                val flag = Path().apply {
                    moveTo(6f * sx, 4.5f * sy)
                    quadraticTo(9.5f * sx, 3f * sy, 13f * sx, 4.5f * sy)
                    quadraticTo(16.5f * sx, 6f * sy, 19.5f * sx, 4.5f * sy)
                    lineTo(19.5f * sx, 13.5f * sy)
                    quadraticTo(16.5f * sx, 15f * sy, 13f * sx, 13.5f * sy)
                    quadraticTo(9.5f * sx, 12f * sy, 6f * sx, 13.5f * sy)
                }
                drawPath(flag, color = color, style = stroke)
            }
            MaterialGlyphKind.TOOL_RESULT -> {
                drawRoundRect(
                    color = color,
                    topLeft = Offset(3.5f * sx, 5f * sy),
                    size = Size(17f * sx, 14f * sy),
                    cornerRadius = CornerRadius(2.5f * sx, 2.5f * sy),
                    style = stroke,
                )
                val chevron = Path().apply {
                    moveTo(7.5f * sx, 9.5f * sy)
                    lineTo(10.5f * sx, 12f * sy)
                    lineTo(7.5f * sx, 14.5f * sy)
                }
                drawPath(chevron, color = color, style = stroke)
                drawLine(color, Offset(13f * sx, 14.5f * sy), Offset(17f * sx, 14.5f * sy), strokeWidth, StrokeCap.Round)
            }
            MaterialGlyphKind.ATTACHMENT -> {
                val clip = Path().apply {
                    moveTo(19.5f * sx, 11f * sy)
                    lineTo(11f * sx, 19.5f * sy)
                    quadraticTo(7f * sx, 22.5f * sy, 4f * sx, 19.5f * sy)
                    quadraticTo(1.5f * sx, 16.5f * sy, 4.5f * sx, 13.5f * sy)
                    lineTo(13.5f * sx, 4.5f * sy)
                    quadraticTo(16f * sx, 2f * sy, 18.5f * sx, 4.5f * sy)
                    quadraticTo(21f * sx, 7f * sy, 18.5f * sx, 9.5f * sy)
                    lineTo(10f * sx, 18f * sy)
                    quadraticTo(8.5f * sx, 19.5f * sy, 7f * sx, 18f * sy)
                    quadraticTo(5.5f * sx, 16.5f * sy, 7f * sx, 15f * sy)
                    lineTo(14.5f * sx, 7.5f * sy)
                }
                drawPath(clip, color = color, style = stroke)
            }
            MaterialGlyphKind.IMAGE -> {
                drawRoundRect(
                    color = color,
                    topLeft = Offset(3.5f * sx, 4.5f * sy),
                    size = Size(17f * sx, 15f * sy),
                    cornerRadius = CornerRadius(2.5f * sx, 2.5f * sy),
                    style = stroke,
                )
                val hill = Path().apply {
                    moveTo(3.5f * sx, 16.5f * sy)
                    lineTo(9f * sx, 11f * sy)
                    lineTo(14f * sx, 16f * sy)
                    lineTo(16.5f * sx, 13.5f * sy)
                    lineTo(20.5f * sx, 17.5f * sy)
                }
                drawPath(hill, color = color, style = stroke)
                drawCircle(color, radius = 1.4f * minOf(sx, sy), center = Offset(15.5f * sx, 8.5f * sy))
            }
            MaterialGlyphKind.AUDIO -> {
                val bars = listOf(4.5f to (9.5f to 14.5f), 8.2f to (6.5f to 17.5f), 12f to (4.5f to 19.5f), 15.8f to (7.5f to 16.5f), 19.5f to (10f to 14f))
                for ((x, span) in bars) {
                    drawLine(color, Offset(x * sx, span.first * sy), Offset(x * sx, span.second * sy), strokeWidth, StrokeCap.Round)
                }
            }
            MaterialGlyphKind.VIDEO -> {
                drawRoundRect(
                    color = color,
                    topLeft = Offset(3.5f * sx, 5f * sy),
                    size = Size(17f * sx, 14f * sy),
                    cornerRadius = CornerRadius(2.5f * sx, 2.5f * sy),
                    style = stroke,
                )
                val tri = Path().apply {
                    moveTo(10f * sx, 9f * sy)
                    lineTo(15.5f * sx, 12f * sy)
                    lineTo(10f * sx, 15f * sy)
                    close()
                }
                drawPath(tri, color = color, style = stroke)
            }
            MaterialGlyphKind.SESSION -> {
                drawCircle(color, radius = 4f * minOf(sx, sy), center = Offset(12f * sx, 8f * sy), style = stroke)
                val arc = Path().apply {
                    moveTo(4.5f * sx, 20.5f * sy)
                    quadraticTo(5.5f * sx, 14.5f * sy, 12f * sx, 14.5f * sy)
                    quadraticTo(18.5f * sx, 14.5f * sy, 19.5f * sx, 20.5f * sy)
                }
                drawPath(arc, color = color, style = stroke)
            }
            MaterialGlyphKind.TYPE -> {
                val r = CornerRadius(1.5f * sx, 1.5f * sy)
                drawRoundRect(color, Offset(4f * sx, 4f * sy), Size(6.5f * sx, 6.5f * sy), r, style = stroke)
                drawRoundRect(color, Offset(13.5f * sx, 4f * sy), Size(6.5f * sx, 6.5f * sy), r, style = stroke)
                drawRoundRect(color, Offset(4f * sx, 13.5f * sy), Size(6.5f * sx, 6.5f * sy), r, style = stroke)
                drawRoundRect(color, Offset(13.5f * sx, 13.5f * sy), Size(6.5f * sx, 6.5f * sy), r, style = stroke)
            }
            MaterialGlyphKind.SORT -> {
                drawLine(color, Offset(3.5f * sx, 6f * sy), Offset(14.5f * sx, 6f * sy), strokeWidth, StrokeCap.Round)
                drawLine(color, Offset(3.5f * sx, 12f * sy), Offset(12f * sx, 12f * sy), strokeWidth, StrokeCap.Round)
                drawLine(color, Offset(3.5f * sx, 18f * sy), Offset(9.5f * sx, 18f * sy), strokeWidth, StrokeCap.Round)
                drawLine(color, Offset(18f * sx, 9.5f * sy), Offset(18f * sx, 19.5f * sy), strokeWidth, StrokeCap.Round)
                drawLine(color, Offset(15.5f * sx, 17f * sy), Offset(18f * sx, 19.5f * sy), strokeWidth, StrokeCap.Round)
                drawLine(color, Offset(20.5f * sx, 17f * sy), Offset(18f * sx, 19.5f * sy), strokeWidth, StrokeCap.Round)
            }
            MaterialGlyphKind.SHARE -> {
                drawCircle(color, radius = 2.6f * minOf(sx, sy), center = Offset(6f * sx, 12f * sy), style = stroke)
                drawCircle(color, radius = 2.6f * minOf(sx, sy), center = Offset(18f * sx, 5.5f * sy), style = stroke)
                drawCircle(color, radius = 2.6f * minOf(sx, sy), center = Offset(18f * sx, 18.5f * sy), style = stroke)
                drawLine(color, Offset(8.4f * sx, 10.7f * sy), Offset(15.6f * sx, 6.8f * sy), strokeWidth, StrokeCap.Round)
                drawLine(color, Offset(8.4f * sx, 13.3f * sy), Offset(15.6f * sx, 17.2f * sy), strokeWidth, StrokeCap.Round)
            }
            MaterialGlyphKind.EXPORT -> {
                drawLine(color, Offset(12f * sx, 3.5f * sy), Offset(12f * sx, 15f * sy), strokeWidth, StrokeCap.Round)
                drawLine(color, Offset(7.5f * sx, 10.5f * sy), Offset(12f * sx, 15f * sy), strokeWidth, StrokeCap.Round)
                drawLine(color, Offset(16.5f * sx, 10.5f * sy), Offset(12f * sx, 15f * sy), strokeWidth, StrokeCap.Round)
                val tray = Path().apply {
                    moveTo(4f * sx, 15f * sy)
                    lineTo(4f * sx, 19.5f * sy)
                    lineTo(20f * sx, 19.5f * sy)
                    lineTo(20f * sx, 15f * sy)
                }
                drawPath(tray, color = color, style = stroke)
            }
            MaterialGlyphKind.RENAME -> {
                val pen = Path().apply {
                    moveTo(4f * sx, 15.5f * sy)
                    lineTo(15.5f * sx, 4f * sy)
                    lineTo(20f * sx, 8.5f * sy)
                    lineTo(8.5f * sx, 20f * sy)
                    lineTo(4f * sx, 20f * sy)
                    close()
                }
                drawPath(pen, color = color, style = stroke)
                drawLine(color, Offset(12.5f * sx, 7f * sy), Offset(17f * sx, 11.5f * sy), strokeWidth, StrokeCap.Round)
            }
            MaterialGlyphKind.DELETE -> {
                drawLine(color, Offset(3.5f * sx, 6.5f * sy), Offset(20.5f * sx, 6.5f * sy), strokeWidth, StrokeCap.Round)
                drawLine(color, Offset(9f * sx, 3.5f * sy), Offset(15f * sx, 3.5f * sy), strokeWidth, StrokeCap.Round)
                val bin = Path().apply {
                    moveTo(6.5f * sx, 6.5f * sy)
                    lineTo(7.5f * sx, 20.5f * sy)
                    lineTo(16.5f * sx, 20.5f * sy)
                    lineTo(17.5f * sx, 6.5f * sy)
                }
                drawPath(bin, color = color, style = stroke)
                drawLine(color, Offset(10f * sx, 10.5f * sy), Offset(10f * sx, 17f * sy), strokeWidth, StrokeCap.Round)
                drawLine(color, Offset(14f * sx, 10.5f * sy), Offset(14f * sx, 17f * sy), strokeWidth, StrokeCap.Round)
            }
            MaterialGlyphKind.MOVE -> {
                drawLine(color, Offset(4f * sx, 12f * sy), Offset(19f * sx, 12f * sy), strokeWidth, StrokeCap.Round)
                drawLine(color, Offset(14f * sx, 7f * sy), Offset(19f * sx, 12f * sy), strokeWidth, StrokeCap.Round)
                drawLine(color, Offset(14f * sx, 17f * sy), Offset(19f * sx, 12f * sy), strokeWidth, StrokeCap.Round)
            }
        }
    }
}

internal fun materialGlyphForCategory(category: MaterialCategory): MaterialGlyphKind = when (category) {
    MaterialCategory.CHAT -> MaterialGlyphKind.CHAT
    MaterialCategory.SUMMARY -> MaterialGlyphKind.SUMMARY
    MaterialCategory.CHECKPOINT -> MaterialGlyphKind.CHECKPOINT
    MaterialCategory.TOOL_RESULT -> MaterialGlyphKind.TOOL_RESULT
    MaterialCategory.ATTACHMENT -> MaterialGlyphKind.ATTACHMENT
    MaterialCategory.WORKSPACE, MaterialCategory.USER_FILE -> MaterialGlyphKind.FOLDER
}

internal fun materialGlyphForType(filter: MaterialTypeFilter): MaterialGlyphKind = when (filter) {
    MaterialTypeFilter.IMAGE -> MaterialGlyphKind.IMAGE
    MaterialTypeFilter.AUDIO -> MaterialGlyphKind.AUDIO
    MaterialTypeFilter.VIDEO -> MaterialGlyphKind.VIDEO
    MaterialTypeFilter.DOCUMENT -> MaterialGlyphKind.DOCUMENT
    MaterialTypeFilter.CHAT -> MaterialGlyphKind.CHAT
    MaterialTypeFilter.SUMMARY -> MaterialGlyphKind.SUMMARY
    MaterialTypeFilter.CHECKPOINT -> MaterialGlyphKind.CHECKPOINT
    MaterialTypeFilter.TOOL_RESULT -> MaterialGlyphKind.TOOL_RESULT
}

@Composable
internal fun MaterialIconBadge(
    kind: MaterialGlyphKind,
    tint: MaterialTintColors,
    modifier: Modifier = Modifier,
    pdfText: Boolean = false,
) {
    Box(
        modifier = modifier
            .size(40.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(tint.background),
        contentAlignment = Alignment.Center,
    ) {
        if (pdfText) {
            Text(
                text = "PDF",
                color = tint.foreground,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        } else {
            MaterialGlyph(kind = kind, color = tint.foreground, size = 21.dp)
        }
    }
}

@Composable
internal fun MaterialThumbnailBadge(
    controller: MaterialSpaceController,
    fallbackKind: MaterialGlyphKind,
    fallbackTint: MaterialTintColors,
    modifier: Modifier = Modifier,
    entry: MaterialEntry? = null,
    archiveItem: MaterialArchiveItem? = null,
    lost: Boolean = false,
    pdf: Boolean = false,
) {
    val canLoadDocument = !lost &&
        entry != null &&
        !entry.directory &&
        !entry.category.managed &&
        isImageFile(entry.mimeType, entry.name)
    val canLoadArchive = !lost &&
        !canLoadDocument &&
        archiveItem != null &&
        archiveItem.key.category == MaterialCategory.ATTACHMENT &&
        isImageFile(archiveItem.mimeType, archiveItem.label.orEmpty())
    val cacheKey = when {
        canLoadDocument && entry != null -> controller.documentThumbnailKey(entry, 128)
        canLoadArchive && archiveItem != null -> controller.archiveThumbnailKey(archiveItem, 128)
        else -> null
    }
    val generation = controller.previewGeneration
    var bitmap by remember(cacheKey, generation) {
        mutableStateOf(cacheKey?.let(controller::cachedThumbnail))
    }

    if (cacheKey != null && bitmap == null) {
        LaunchedEffect(cacheKey, generation) {
            if (generation != controller.previewGeneration) return@LaunchedEffect
            val cached = controller.cachedThumbnail(cacheKey)
            if (cached != null) {
                bitmap = cached
                return@LaunchedEffect
            }
            val result = when {
                canLoadDocument && entry != null -> controller.loadDocumentThumbnail(entry, 128)
                canLoadArchive && archiveItem != null -> controller.loadArchiveImageThumbnail(archiveItem, 128)
                else -> null
            }
            if (generation == controller.previewGeneration) bitmap = result
        }
    }

    val loaded = bitmap
    if (loaded != null) {
        val shape = RoundedCornerShape(14.dp)
        Image(
            bitmap = loaded,
            contentDescription = null,
            modifier = modifier
                .size(40.dp)
                .clip(shape)
                .background(fallbackTint.background)
                .border(0.5.dp, Line.copy(alpha = 0.7f), shape),
            contentScale = ContentScale.Crop,
        )
    } else {
        MaterialIconBadge(
            kind = fallbackKind,
            tint = fallbackTint,
            modifier = modifier,
            pdfText = pdf,
        )
    }
}

@Composable
internal fun MaterialRecentPreviewBox(
    card: MaterialRecentCard,
    controller: MaterialSpaceController,
    modifier: Modifier = Modifier,
) {
    val tint = if (card.unavailable) {
        materialCategoryTint(card.category, lost = true)
    } else {
        materialTypeTint(card.typeFilter)
    }
    val entry = card.entry
    val archiveItem = card.archiveItem
    val canLoadDocumentThumb = !card.unavailable &&
        entry != null &&
        !entry.directory &&
        !entry.category.managed &&
        isImageFile(entry.mimeType, entry.name)
    val canLoadArchiveThumb = !card.unavailable &&
        !canLoadDocumentThumb &&
        archiveItem != null &&
        archiveItem.key.category == MaterialCategory.ATTACHMENT &&
        isImageFile(archiveItem.mimeType, archiveItem.label.orEmpty())
    val thumbKey = when {
        canLoadDocumentThumb && entry != null -> controller.documentThumbnailKey(entry, 360)
        canLoadArchiveThumb && archiveItem != null -> controller.archiveThumbnailKey(archiveItem, 360)
        else -> null
    }
    val generation = controller.previewGeneration
    var thumbBitmap by remember(thumbKey, generation) {
        mutableStateOf(thumbKey?.let(controller::cachedThumbnail))
    }

    if (thumbKey != null && thumbBitmap == null) {
        LaunchedEffect(thumbKey, generation) {
            if (generation != controller.previewGeneration) return@LaunchedEffect
            val cached = controller.cachedThumbnail(thumbKey)
            if (cached != null) {
                thumbBitmap = cached
                return@LaunchedEffect
            }
            val result = when {
                canLoadDocumentThumb && entry != null -> controller.loadDocumentThumbnail(entry, 360)
                canLoadArchiveThumb && archiveItem != null -> controller.loadArchiveImageThumbnail(archiveItem, 360)
                else -> null
            }
            if (generation == controller.previewGeneration) thumbBitmap = result
        }
    }

    val canLoadTextSnippet = !card.unavailable &&
        thumbKey == null &&
        entry != null &&
        !entry.directory &&
        !entry.category.managed &&
        isPreviewableTextFile(entry.mimeType, entry.name)
    val snippetKey = if (canLoadTextSnippet && entry != null) controller.documentSnippetKey(entry) else null
    var textSnippet by remember(snippetKey, generation) {
        mutableStateOf(snippetKey?.let(controller::cachedSnippet))
    }

    if (snippetKey != null && entry != null && textSnippet == null) {
        LaunchedEffect(snippetKey, generation) {
            if (generation != controller.previewGeneration) return@LaunchedEffect
            val cached = controller.cachedSnippet(snippetKey)
            if (cached != null) {
                textSnippet = cached
                return@LaunchedEffect
            }
            val result = controller.loadRecentDocumentSnippet(entry)
            if (generation == controller.previewGeneration) textSnippet = result
        }
    }

    val shape = RoundedCornerShape(15.dp)
    val dark = SurfaceColor.luminance() < 0.5f
    val loadedThumb = thumbBitmap
    val loadedSnippet = textSnippet
    val pdf = !card.unavailable && (
        (entry != null && isPdfFile(entry.mimeType, entry.name)) ||
            (archiveItem != null && isPdfFile(archiveItem.mimeType, archiveItem.label.orEmpty()))
        )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(1.38f)
            .clip(shape)
            .background(
                when {
                    loadedThumb != null -> SurfaceColor
                    loadedSnippet != null -> if (dark) Color(0xFF42322A) else Color(0xFFD9C0AB)
                    else -> tint.background
                },
            )
            .border(1.dp, Line.copy(alpha = 0.65f), shape),
        contentAlignment = Alignment.Center,
    ) {
        when {
            loadedThumb != null -> {
                Image(
                    bitmap = loadedThumb,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            }
            loadedSnippet != null -> {
                val sheetShape = RoundedCornerShape(8.dp)
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(7.dp)
                        .clip(sheetShape)
                        .background(SurfaceColor)
                        .border(0.5.dp, Line.copy(alpha = 0.65f), sheetShape)
                        .padding(horizontal = 7.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .width(18.dp)
                            .height(2.dp)
                            .clip(CircleShape)
                            .background(Accent.copy(alpha = 0.75f)),
                    )
                    Text(
                        text = card.title,
                        color = Ink,
                        fontSize = 8.5.sp,
                        lineHeight = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = loadedSnippet,
                        color = Muted,
                        fontSize = 7.sp,
                        lineHeight = 9.5.sp,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            pdf -> {
                Text(
                    text = "PDF",
                    color = tint.foreground,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            }
            else -> {
                MaterialGlyph(
                    kind = if (card.unavailable) MaterialGlyphKind.ATTACHMENT else materialGlyphForType(card.typeFilter),
                    color = tint.foreground,
                    size = 24.dp,
                )
            }
        }
    }
}

@Composable
internal fun MaterialGroupedCardItem(
    index: Int,
    count: Int,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val isFirst = index == 0
    val isLast = index >= count - 1
    val borderColor = Line.copy(alpha = 0.85f)
    val shape = RoundedCornerShape(
        topStart = if (isFirst) 22.dp else 0.dp,
        topEnd = if (isFirst) 22.dp else 0.dp,
        bottomStart = if (isLast) 22.dp else 0.dp,
        bottomEnd = if (isLast) 22.dp else 0.dp,
    )
    val cardModifier = if (isFirst && isLast) {
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(SurfaceColor)
            .border(1.dp, borderColor, shape)
    } else {
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(SurfaceColor)
            .drawWithContent {
                drawContent()
                val strokePx = 1.dp.toPx()
                val half = strokePx / 2f
                val radius = minOf(22.dp.toPx() - half, size.width / 2f - half, size.height / 2f - half).coerceAtLeast(0f)
                val stroke = Stroke(width = strokePx)
                when {
                    isFirst -> {
                        val path = Path().apply {
                            moveTo(half, size.height)
                            lineTo(half, half + radius)
                            arcTo(Rect(half, half, half + 2f * radius, half + 2f * radius), 180f, 90f, false)
                            lineTo(size.width - half - radius, half)
                            arcTo(Rect(size.width - half - 2f * radius, half, size.width - half, half + 2f * radius), 270f, 90f, false)
                            lineTo(size.width - half, size.height)
                        }
                        drawPath(path, color = borderColor, style = stroke)
                    }
                    isLast -> {
                        val path = Path().apply {
                            moveTo(half, 0f)
                            lineTo(half, size.height - half - radius)
                            arcTo(
                                Rect(half, size.height - half - 2f * radius, half + 2f * radius, size.height - half),
                                180f,
                                -90f,
                                false,
                            )
                            lineTo(size.width - half - radius, size.height - half)
                            arcTo(
                                Rect(size.width - half - 2f * radius, size.height - half - 2f * radius, size.width - half, size.height - half),
                                90f,
                                -90f,
                                false,
                            )
                            lineTo(size.width - half, 0f)
                        }
                        drawPath(path, color = borderColor, style = stroke)
                    }
                    else -> {
                        drawLine(borderColor, Offset(half, 0f), Offset(half, size.height), strokeWidth = strokePx)
                        drawLine(borderColor, Offset(size.width - half, 0f), Offset(size.width - half, size.height), strokeWidth = strokePx)
                    }
                }
            }
    }
    Column(modifier = cardModifier) {
        if (!isFirst) {
            HorizontalDivider(Modifier.padding(start = 66.dp, end = 16.dp), color = Line.copy(alpha = 0.7f))
        }
        content()
    }
}

private val TimeOnlyFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
private val MonthDayFormatter = DateTimeFormatter.ofPattern("M/d", Locale.ROOT)
private val YearMonthDayFormatter = DateTimeFormatter.ofPattern("yyyy/M/d", Locale.ROOT)

@Composable
internal fun formatMaterialTime(epochMillis: Long?): String {
    if (epochMillis == null || epochMillis <= 0L) return ""
    val zone = ZoneId.systemDefault()
    val zoned = Instant.ofEpochMilli(epochMillis).atZone(zone)
    val today = LocalDate.now(zone)
    val date = zoned.toLocalDate()
    val hhmm = TimeOnlyFormatter.format(zoned)
    return when {
        date == today -> stringResource(R.string.ms_time_today, hhmm)
        date == today.minusDays(1) -> stringResource(R.string.ms_time_yesterday, hhmm)
        date.year == today.year -> MonthDayFormatter.format(zoned)
        else -> YearMonthDayFormatter.format(zoned)
    }
}

internal fun formatDurationMillis(millis: Long): String {
    val totalSeconds = (millis.coerceAtLeast(0L) / 1000L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return String.format(Locale.ROOT, "%02d:%02d", minutes, seconds)
}

@Composable
internal fun sessionDisplayTitle(session: MaterialSession?): String {
    if (session == null) return stringResource(R.string.ms_session_unnamed)
    val trimmed = session.title?.trim()
    if (!trimmed.isNullOrEmpty()) return trimmed
    return if (session.kind.equals("MAIN", ignoreCase = true)) {
        stringResource(R.string.ms_session_main)
    } else {
        stringResource(R.string.ms_session_unnamed)
    }
}

@Composable
internal fun sessionKindLabel(kind: String?): String =
    if (kind.equals("MAIN", ignoreCase = true)) stringResource(R.string.ms_session_main)
    else stringResource(R.string.ms_session_dedicated)

private sealed interface PreviewLoadState {
    data object Loading : PreviewLoadState
    data class Text(
        val content: String,
        val truncated: Boolean,
        val monospace: Boolean,
        val markdown: MaterialMarkdownDocument? = null,
    ) : PreviewLoadState
    data class ImageReady(val bitmap: ImageBitmap) : PreviewLoadState
    data class PdfFile(val file: File, val firstPage: PdfPagePreview) : PreviewLoadState
    data class VideoInfo(val thumbnail: ImageBitmap?, val durationMillis: Long?) : PreviewLoadState
    data object AudioReady : PreviewLoadState
    data object MetadataOnly : PreviewLoadState
    data object OriginalUnavailable : PreviewLoadState
    data object TooLarge : PreviewLoadState
    data class Error(val messageRes: Int) : PreviewLoadState
}

private data class PdfPagePreview(val pageCount: Int, val bitmap: ImageBitmap?, val failed: Boolean)

private suspend fun prepareTextPreview(
    content: Pair<String, Boolean>,
    mimeType: String,
    name: String,
    palette: MaterialMarkdownPalette,
): PreviewLoadState.Text = PreviewLoadState.Text(
    content = content.first,
    truncated = content.second,
    monospace = isMonospacePreviewFile(mimeType, name),
    markdown = if (isMarkdownFile(mimeType, name)) prepareMaterialMarkdown(content.first, palette) else null,
)

private suspend fun preparePdfPreview(file: File): PreviewLoadState.PdfFile {
    var prepared = false
    try {
        return PreviewLoadState.PdfFile(file, renderPdfPage(file, 0)).also { prepared = true }
    } finally {
        if (!prepared) deleteStagedPreviewFile(file)
    }
}

internal suspend fun stageInputToTempFile(context: Context, input: InputStream, maxBytes: Long): File =
    withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "material-preview")
        if (!dir.isDirectory) dir.mkdirs()
        val file = File(dir, "preview-${UUID.randomUUID()}.tmp")
        try {
            file.outputStream().use { out -> copyStreamBounded(input, out, maxBytes) }
            file
        } catch (t: Throwable) {
            file.delete()
            throw t
        }
    }

// Disposal can happen after the composition's scope is cancelled. Keep this cleanup off the UI thread.
private val previewCleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

private fun deleteStagedPreviewFile(file: File?) {
    if (file != null) previewCleanupScope.launch { file.delete() }
}

internal suspend fun decodeSampledBitmapFromFile(file: File, maxDimension: Int = 1600): ImageBitmap? =
    withContext(Dispatchers.IO) {
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxDimension) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeFile(file.absolutePath, opts)?.asImageBitmap()?.also { it.prepareToDraw() }
        } catch (_: Exception) {
            null
        }
    }

@Composable
internal fun MaterialFilePreviewScreen(
    entry: MaterialEntry,
    controller: MaterialSpaceController,
    onNavigateParent: () -> Unit,
    onRequestSaveAs: (MaterialActionTarget, String) -> Unit,
    onRequestShare: (MaterialActionTarget) -> Unit,
    onOpenExternalVideo: ((MaterialActionTarget) -> Unit)? = null,
) {
    val context = LocalContext.current
    val generation = controller.previewGeneration
    val markdownPalette = materialMarkdownPalette()
    var state by remember(entry.ref, generation) { mutableStateOf<PreviewLoadState>(PreviewLoadState.Loading) }
    var stagedPdfFile by remember(entry.ref, generation) { mutableStateOf<File?>(null) }
    var videoSourceChecked by remember(entry.ref, generation) { mutableStateOf(false) }

    DisposableEffect(entry.ref, generation) {
        onDispose { deleteStagedPreviewFile(stagedPdfFile) }
    }

    LaunchedEffect(entry.ref, controller.dataRevision, controller.fileRefreshRevision, generation) {
        val mf = controller.files ?: run {
            state = PreviewLoadState.Error(R.string.ms_err_no_directory)
            return@LaunchedEffect
        }
        val isImage = isImageFile(entry.mimeType, entry.name)
        val isPdf = isPdfFile(entry.mimeType, entry.name)
        val isAudio = isAudioFile(entry.mimeType, entry.name)
        val isVideo = isVideoFile(entry.mimeType, entry.name)
        val isText = isPreviewableTextFile(entry.mimeType, entry.name)
        if (isAudio) {
            val checked = mf.inspect(entry.ref, MATERIAL_PREVIEW_MEDIA_MAX_BYTES)
            state = when (checked) {
                is MaterialResult.Success -> if (sameMaterialRoot(entry.ref, checked.value.ref) &&
                    entry.name == checked.value.name && !checked.value.category.managed
                ) PreviewLoadState.AudioReady else PreviewLoadState.Error(materialResultMessageRes(MaterialResult.Conflict))
                MaterialResult.TooLarge -> PreviewLoadState.TooLarge
                else -> PreviewLoadState.Error(materialResultMessageRes(checked))
            }
            return@LaunchedEffect
        }
        if (!isImage && !isPdf && !isVideo && !isText) {
            state = PreviewLoadState.MetadataOnly
            return@LaunchedEffect
        }
        val maxRead = if (isText) MATERIAL_PREVIEW_TEXT_MAX_BYTES else MATERIAL_PREVIEW_MEDIA_MAX_BYTES
        val inspected = when (val res = mf.inspect(entry.ref, maxRead)) {
            is MaterialResult.Success -> res.value
            MaterialResult.TooLarge -> {
                videoSourceChecked = isVideo
                state = PreviewLoadState.TooLarge
                return@LaunchedEffect
            }
            else -> {
                videoSourceChecked = false
                state = PreviewLoadState.Error(materialResultMessageRes(res))
                return@LaunchedEffect
            }
        }
        if (!sameMaterialRoot(entry.ref, inspected.ref) || entry.name != inspected.name || inspected.category.managed) {
            videoSourceChecked = false
            state = PreviewLoadState.Error(materialResultMessageRes(MaterialResult.Conflict))
            return@LaunchedEffect
        }
        videoSourceChecked = isVideo
        if (generation != controller.previewGeneration) return@LaunchedEffect
        when {
            isText -> {
                val res = mf.read(inspected.ref, MATERIAL_PREVIEW_TEXT_MAX_BYTES, { true }) { input ->
                    readBoundedText(input, MATERIAL_PREVIEW_TEXT_MAX_BYTES)
                }
                val prepared = when (res) {
                    is MaterialResult.Success -> prepareTextPreview(res.value, entry.mimeType, entry.name, markdownPalette)
                    MaterialResult.TooLarge -> PreviewLoadState.TooLarge
                    else -> PreviewLoadState.Error(materialResultMessageRes(res))
                }
                if (generation == controller.previewGeneration) state = prepared
            }
            isImage -> {
                val res = mf.read(inspected.ref, MATERIAL_PREVIEW_MEDIA_MAX_BYTES, { true }) { input ->
                    val temp = stageInputToTempFile(context, input, MATERIAL_PREVIEW_MEDIA_MAX_BYTES)
                    try {
                        decodeSampledBitmapFromFile(temp)
                    } finally {
                        temp.delete()
                    }
                }
                state = when (res) {
                    is MaterialResult.Success -> res.value?.let { PreviewLoadState.ImageReady(it) }
                        ?: PreviewLoadState.Error(R.string.ms_preview_unavailable)
                    MaterialResult.TooLarge -> PreviewLoadState.TooLarge
                    else -> PreviewLoadState.Error(materialResultMessageRes(res))
                }
            }
            isPdf -> {
                val res = mf.read(inspected.ref, MATERIAL_PREVIEW_MEDIA_MAX_BYTES, { true }) { input ->
                    stageInputToTempFile(context, input, MATERIAL_PREVIEW_MEDIA_MAX_BYTES)
                }
                if (generation != controller.previewGeneration) {
                    deleteStagedPreviewFile((res as? MaterialResult.Success)?.value)
                    return@LaunchedEffect
                }
                state = when (res) {
                    is MaterialResult.Success -> {
                        val prepared = preparePdfPreview(res.value)
                        if (generation != controller.previewGeneration) {
                            deleteStagedPreviewFile(prepared.file)
                            return@LaunchedEffect
                        }
                        deleteStagedPreviewFile(stagedPdfFile)
                        stagedPdfFile = prepared.file
                        prepared
                    }
                    MaterialResult.TooLarge -> PreviewLoadState.TooLarge
                    else -> PreviewLoadState.Error(materialResultMessageRes(res))
                }
            }
            isVideo -> {
                val res = mf.read(inspected.ref, MATERIAL_PREVIEW_MEDIA_MAX_BYTES, { true }) { input ->
                    val temp = stageInputToTempFile(context, input, MATERIAL_PREVIEW_MEDIA_MAX_BYTES)
                    try {
                        extractVideoPreview(temp)
                    } finally {
                        temp.delete()
                    }
                }
                state = when (res) {
                    is MaterialResult.Success -> res.value
                    MaterialResult.TooLarge -> PreviewLoadState.TooLarge
                    else -> PreviewLoadState.Error(materialResultMessageRes(res))
                }
            }
        }
    }

    val target = MaterialActionTarget.OrdinaryFile(entry)
    val currentPreviewState = state
    val canOpenVideoExternally = !entry.directory && !entry.category.managed &&
        isVideoFile(entry.mimeType, entry.name) && onOpenExternalVideo != null &&
        (currentPreviewState !is PreviewLoadState.Error || videoSourceChecked || currentPreviewState.messageRes == R.string.ms_err_failed)
    val locationLabel = entry.path.dropLast(1).lastOrNull()
        ?: controller.rootEntry?.name
        ?: stringResource(materialCategoryLabelRes(entry.category))
    val timeText = formatMaterialTime(entry.modifiedEpochMillis)
    val sizeText = entry.size?.let { Formatter.formatFileSize(context, it) }.orEmpty()
    val infoSubtitle = listOf(timeText, sizeText).filter { it.isNotEmpty() }.joinToString(" · ")

    Column(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            MaterialPreviewContentCard(
                state = state,
                title = entry.name,
                mimeType = entry.mimeType,
                sizeBytes = entry.size,
                onStageAudio = {
                    val mf = controller.files ?: return@MaterialPreviewContentCard null
                    val inspected = (mf.inspect(entry.ref, MATERIAL_PREVIEW_MEDIA_MAX_BYTES) as? MaterialResult.Success)?.value
                        ?: return@MaterialPreviewContentCard null
                    (mf.read(inspected.ref, MATERIAL_PREVIEW_MEDIA_MAX_BYTES, { true }) { input ->
                        stageInputToTempFile(context, input, MATERIAL_PREVIEW_MEDIA_MAX_BYTES)
                    } as? MaterialResult.Success)?.value
                },
                onOpenExternalVideo = if (canOpenVideoExternally) ({ onOpenExternalVideo.invoke(target) }) else null,
                externalActionBusy = controller.busy,
            )
            if (state != PreviewLoadState.Loading) {
                PreviewSectionLabel(stringResource(R.string.ms_file_info))
                Group {
                    MaterialEntryRow(
                        title = locationLabel,
                        subtitle = infoSubtitle.ifEmpty { entry.mimeType },
                        badge = { MaterialIconBadge(MaterialGlyphKind.FOLDER, materialCategoryTint(entry.category)) },
                        onClick = onNavigateParent,
                    )
                }
            }
        }
        MaterialPreviewFooter(
            busy = controller.busy,
            onSaveAs = { onRequestSaveAs(target, entry.name) },
            onShare = { onRequestShare(target) },
        )
    }
}

@Composable
internal fun MaterialArchivePreviewScreen(
    item: MaterialArchiveItem,
    session: MaterialSession?,
    controller: MaterialSpaceController,
    onViewOriginalMessage: (MaterialSession, String?, String?) -> Unit,
    onOpenOriginalSession: (String, String?, String?) -> Unit,
    onNavigateCategory: (MaterialCategory) -> Unit,
    onRequestSaveAs: (MaterialActionTarget, String) -> Unit,
    onRequestShare: (MaterialActionTarget) -> Unit,
    onOpenExternalVideo: ((MaterialActionTarget) -> Unit)? = null,
) {
    val context = LocalContext.current
    val generation = controller.previewGeneration
    val markdownPalette = materialMarkdownPalette()
    var inspectedItem by remember(item.key, generation) { mutableStateOf(item) }
    var state by remember(item.key, generation) { mutableStateOf<PreviewLoadState>(PreviewLoadState.Loading) }
    var rawArchiveJson by remember(item.key, generation) { mutableStateOf<String?>(null) }
    var structuredMode by remember(item.key) { mutableStateOf(true) }
    var stagedPdfFile by remember(item.key, generation) { mutableStateOf<File?>(null) }

    DisposableEffect(item.key, generation) {
        onDispose { deleteStagedPreviewFile(stagedPdfFile) }
    }

    LaunchedEffect(item.key, controller.dataRevision, controller.archiveRevision, generation) {
        val arc = controller.archive ?: run {
            state = PreviewLoadState.Error(R.string.ms_err_unavailable)
            return@LaunchedEffect
        }
        val inspection = arc.inspect(item.key)
        if (generation != controller.previewGeneration) return@LaunchedEffect
        val inspected = when (val res = inspection) {
            is MaterialResult.Success -> res.value
            else -> {
                controller.availabilityByKey[item.key] = MaterialAvailability.UNAVAILABLE
                state = PreviewLoadState.OriginalUnavailable
                return@LaunchedEffect
            }
        }
        inspectedItem = inspected
        controller.availabilityByKey[item.key] = inspected.availability
        if (inspected.availability == MaterialAvailability.UNAVAILABLE) {
            state = PreviewLoadState.OriginalUnavailable
            return@LaunchedEffect
        }
        if (item.key.category != MaterialCategory.ATTACHMENT) {
            val res = arc.read(item.key, MATERIAL_PREVIEW_TEXT_MAX_BYTES, { true }) { input ->
                readBoundedText(input, MATERIAL_PREVIEW_TEXT_MAX_BYTES)
            }
            when (res) {
                is MaterialResult.Success -> {
                    rawArchiveJson = res.value.first
                    state = PreviewLoadState.Text(res.value.first, res.value.second, monospace = true)
                }
                MaterialResult.TooLarge -> state = PreviewLoadState.TooLarge
                else -> state = PreviewLoadState.Error(materialResultMessageRes(res))
            }
            return@LaunchedEffect
        }

        val fileName = inspected.label.orEmpty()
        val isImage = isImageFile(inspected.mimeType, fileName)
        val isPdf = isPdfFile(inspected.mimeType, fileName)
        val isAudio = isAudioFile(inspected.mimeType, fileName)
        val isVideo = isVideoFile(inspected.mimeType, fileName)
        val isText = isPreviewableTextFile(inspected.mimeType, fileName)
        when {
            isAudio -> state = PreviewLoadState.AudioReady
            !isImage && !isPdf && !isVideo && !isText -> state = PreviewLoadState.MetadataOnly
            isText -> {
                val res = arc.read(item.key, MATERIAL_PREVIEW_TEXT_MAX_BYTES, { true }) { input ->
                    readBoundedText(input, MATERIAL_PREVIEW_TEXT_MAX_BYTES)
                }
                val prepared = when (res) {
                    is MaterialResult.Success -> prepareTextPreview(res.value, inspected.mimeType, fileName, markdownPalette)
                    MaterialResult.TooLarge -> PreviewLoadState.TooLarge
                    else -> PreviewLoadState.Error(materialResultMessageRes(res))
                }
                if (generation == controller.previewGeneration) state = prepared
            }
            isImage -> {
                val res = arc.read(item.key, MATERIAL_PREVIEW_MEDIA_MAX_BYTES, { true }) { input ->
                    val temp = stageInputToTempFile(context, input, MATERIAL_PREVIEW_MEDIA_MAX_BYTES)
                    try {
                        decodeSampledBitmapFromFile(temp)
                    } finally {
                        temp.delete()
                    }
                }
                state = when (res) {
                    is MaterialResult.Success -> res.value?.let { PreviewLoadState.ImageReady(it) }
                        ?: PreviewLoadState.Error(R.string.ms_preview_unavailable)
                    MaterialResult.TooLarge -> PreviewLoadState.TooLarge
                    else -> PreviewLoadState.Error(materialResultMessageRes(res))
                }
            }
            isPdf -> {
                val res = arc.read(item.key, MATERIAL_PREVIEW_MEDIA_MAX_BYTES, { true }) { input ->
                    stageInputToTempFile(context, input, MATERIAL_PREVIEW_MEDIA_MAX_BYTES)
                }
                if (generation != controller.previewGeneration) {
                    deleteStagedPreviewFile((res as? MaterialResult.Success)?.value)
                    return@LaunchedEffect
                }
                state = when (res) {
                    is MaterialResult.Success -> {
                        val prepared = preparePdfPreview(res.value)
                        if (generation != controller.previewGeneration) {
                            deleteStagedPreviewFile(prepared.file)
                            return@LaunchedEffect
                        }
                        deleteStagedPreviewFile(stagedPdfFile)
                        stagedPdfFile = prepared.file
                        prepared
                    }
                    MaterialResult.TooLarge -> PreviewLoadState.TooLarge
                    else -> PreviewLoadState.Error(materialResultMessageRes(res))
                }
            }
            isVideo -> {
                val res = arc.read(item.key, MATERIAL_PREVIEW_MEDIA_MAX_BYTES, { true }) { input ->
                    val temp = stageInputToTempFile(context, input, MATERIAL_PREVIEW_MEDIA_MAX_BYTES)
                    try {
                        extractVideoPreview(temp)
                    } finally {
                        temp.delete()
                    }
                }
                state = when (res) {
                    is MaterialResult.Success -> res.value
                    MaterialResult.TooLarge -> PreviewLoadState.TooLarge
                    else -> PreviewLoadState.Error(materialResultMessageRes(res))
                }
            }
        }
    }

    val isUnavailable = state is PreviewLoadState.OriginalUnavailable ||
        inspectedItem.availability == MaterialAvailability.UNAVAILABLE ||
        controller.availabilityByKey[item.key] == MaterialAvailability.UNAVAILABLE
    val canOpenVideoExternally = !isUnavailable &&
        item.key.category == MaterialCategory.ATTACHMENT &&
        isVideoFile(inspectedItem.mimeType, inspectedItem.label.orEmpty()) &&
        onOpenExternalVideo != null
    val displayTitle = inspectedItem.label?.takeIf { it.isNotBlank() }
        ?: if (item.key.category == MaterialCategory.CHECKPOINT && item.ordinal != null) {
            stringResource(R.string.ms_checkpoint_number, item.ordinal)
        } else {
            item.key.recordId
        }
    val suggestedSaveName = if (item.key.category == MaterialCategory.ATTACHMENT) {
        inspectedItem.label?.takeIf { it.isNotBlank() } ?: "${item.key.recordId}.bin"
    } else {
        "${item.key.category.name.lowercase(Locale.ROOT)}-${item.key.recordId.take(12)}.json"
    }
    val target = MaterialActionTarget.ArchiveItem(inspectedItem, session)
    val timeText = formatMaterialTime(inspectedItem.modifiedEpochMillis)
    val sizeText = inspectedItem.size?.let { Formatter.formatFileSize(context, it) }.orEmpty()
    val infoSubtitle = listOf(timeText, sizeText).filter { it.isNotEmpty() }.joinToString(" · ")
    val resolvedSession = session ?: MaterialSession(item.key.sessionId, null, "DEDICATED", 0L)
    val sessionName = sessionDisplayTitle(resolvedSession)

    Column(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (item.key.category != MaterialCategory.ATTACHMENT && rawArchiveJson != null) {
                AnimatedSegmentBar(
                    items = listOf(true, false),
                    selected = structuredMode,
                    labelOf = { isStructured ->
                        stringResource(if (isStructured) R.string.ms_preview_structured else R.string.ms_preview_raw_json)
                    },
                    onSelect = { structuredMode = it },
                )
                if (structuredMode) {
                    StructuredArchiveRecordCard(category = item.key.category, rawJson = rawArchiveJson.orEmpty())
                } else {
                    MaterialPreviewContentCard(
                        state = state,
                        title = displayTitle,
                        mimeType = inspectedItem.mimeType,
                        sizeBytes = inspectedItem.size,
                        onStageAudio = { null },
                    )
                }
            } else {
                MaterialPreviewContentCard(
                    state = if (isUnavailable) PreviewLoadState.OriginalUnavailable else state,
                    title = displayTitle,
                    mimeType = inspectedItem.mimeType,
                    sizeBytes = inspectedItem.size,
                    onStageAudio = {
                        val arc = controller.archive ?: return@MaterialPreviewContentCard null
                        (arc.read(item.key, MATERIAL_PREVIEW_MEDIA_MAX_BYTES, { true }) { input ->
                            stageInputToTempFile(context, input, MATERIAL_PREVIEW_MEDIA_MAX_BYTES)
                        } as? MaterialResult.Success)?.value
                    },
                    onOpenExternalVideo = if (canOpenVideoExternally) ({ onOpenExternalVideo.invoke(target) }) else null,
                    externalActionBusy = controller.busy,
                )
            }

            if (state != PreviewLoadState.Loading || isUnavailable) {
                PreviewSectionLabel(stringResource(R.string.ms_file_info))
                Group {
                    MaterialEntryRow(
                        title = stringResource(materialCategoryLabelRes(item.key.category)),
                        subtitle = infoSubtitle.ifEmpty { inspectedItem.mimeType },
                        badge = {
                            MaterialIconBadge(
                                kind = materialGlyphForCategory(item.key.category),
                                tint = materialCategoryTint(item.key.category, lost = isUnavailable),
                            )
                        },
                        onClick = { onNavigateCategory(item.key.category) },
                    )
                }

                PreviewSectionLabel(stringResource(R.string.ms_related_message))
                Group {
                    MaterialEntryRow(
                        title = sessionName,
                        subtitle = listOf(stringResource(R.string.ms_view_original_message), timeText)
                            .filter { it.isNotEmpty() }.joinToString(" · "),
                        badge = { MaterialIconBadge(MaterialGlyphKind.CHAT, materialCategoryTint(MaterialCategory.CHAT)) },
                        onClick = {
                            onViewOriginalMessage(resolvedSession, item.key.messageId, item.key.recordId)
                        },
                        modifier = Modifier.testTag("ms_view_original_message_row"),
                    )
                    HorizontalDivider(Modifier.padding(start = 66.dp, end = 16.dp), color = Line.copy(alpha = 0.7f))
                    MaterialEntryRow(
                        title = stringResource(R.string.ms_open_original_session),
                        subtitle = sessionKindLabel(resolvedSession.kind),
                        badge = { MaterialIconBadge(MaterialGlyphKind.SESSION, materialCategoryTint(MaterialCategory.SUMMARY)) },
                        onClick = {
                            onOpenOriginalSession(item.key.sessionId, item.key.messageId, item.key.recordId)
                        },
                        modifier = Modifier.testTag("ms_open_original_session_row"),
                    )
                }
            }
        }
        if (!isUnavailable) {
            MaterialPreviewFooter(
                busy = controller.busy,
                onSaveAs = { onRequestSaveAs(target, suggestedSaveName) },
                onShare = { onRequestShare(target) },
            )
        }
    }
}

@Composable
private fun StructuredArchiveRecordCard(
    category: MaterialCategory,
    rawJson: String,
) {
    val cardShape = RoundedCornerShape(21.dp)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = cardShape,
        color = SurfaceColor,
        border = BorderStroke(1.dp, Line.copy(alpha = 0.85f)),
    ) {
        SelectionContainer {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when (category) {
                    MaterialCategory.SUMMARY -> {
                        val parsed = remember(rawJson) { parseSummaryJson(rawJson) }
                        if (parsed != null) {
                            if (parsed.fromTurnInclusive != null && parsed.toTurnInclusive != null) {
                                Text(
                                    text = stringResource(R.string.ms_summary_turns, parsed.fromTurnInclusive, parsed.toTurnInclusive),
                                    color = Muted,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            Text(parsed.text, color = Ink, fontSize = 15.sp, lineHeight = 25.sp)
                        } else {
                            Text(rawJson, color = Ink, fontSize = 13.sp, fontFamily = FontFamily.Monospace, lineHeight = 20.sp)
                        }
                    }
                    MaterialCategory.CHECKPOINT -> {
                        val parsed = remember(rawJson) { parseCheckpointJson(rawJson) }
                        if (parsed != null) {
                            parsed.displayNumber?.let { num ->
                                Text(
                                    text = stringResource(R.string.ms_checkpoint_number, num),
                                    color = Ink,
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                            val time = formatMaterialTime(parsed.createdAtEpochMillis)
                            if (time.isNotEmpty()) {
                                Text(time, color = Muted, fontSize = 13.sp)
                            }
                            Text(rawJson, color = Muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace, lineHeight = 19.sp)
                        } else {
                            Text(rawJson, color = Ink, fontSize = 13.sp, fontFamily = FontFamily.Monospace, lineHeight = 20.sp)
                        }
                    }
                    MaterialCategory.TOOL_RESULT -> {
                        val parsed = remember(rawJson) { parseToolResultJson(rawJson) }
                        if (parsed != null) {
                            Text(parsed.toolName, color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                            parsed.state?.takeIf { it.isNotBlank() }?.let { st ->
                                Text(stringResource(R.string.ms_tool_state, st), color = Muted, fontSize = 13.sp)
                            }
                            parsed.argumentsSummary?.takeIf { it.isNotBlank() }?.let { args ->
                                Text(stringResource(R.string.ms_tool_arguments), color = Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                Text(args, color = Ink, fontSize = 13.sp, fontFamily = FontFamily.Monospace, lineHeight = 20.sp)
                            }
                            Text(stringResource(R.string.ms_tool_result_body), color = Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            val body = parsed.resultText?.takeIf { it.isNotBlank() }
                                ?: parsed.resultSummary?.takeIf { it.isNotBlank() }
                            if (body != null) {
                                Text(body, color = Ink, fontSize = 14.sp, lineHeight = 22.sp)
                            } else if (!parsed.resultAvailable) {
                                Text(stringResource(R.string.ms_tool_result_unavailable), color = Muted, fontSize = 13.sp)
                            }
                        } else {
                            Text(rawJson, color = Ink, fontSize = 13.sp, fontFamily = FontFamily.Monospace, lineHeight = 20.sp)
                        }
                    }
                    else -> {
                        Text(rawJson, color = Ink, fontSize = 13.sp, fontFamily = FontFamily.Monospace, lineHeight = 20.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewLoadingCard() {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(180)
        visible = true
    }
    if (visible) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(21.dp),
            color = SurfaceColor,
            border = BorderStroke(1.dp, Line.copy(alpha = 0.85f)),
        ) {
            Box(Modifier.fillMaxWidth().padding(28.dp), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.ms_loading), color = Muted, fontSize = 14.sp)
            }
        }
    }
}

@Composable
private fun MaterialPreviewContentCard(
    state: PreviewLoadState,
    title: String,
    mimeType: String,
    sizeBytes: Long?,
    onStageAudio: suspend () -> File?,
    onOpenExternalVideo: (() -> Unit)? = null,
    externalActionBusy: Boolean = false,
) {
    val context = LocalContext.current
    val cardShape = RoundedCornerShape(21.dp)
    when (state) {
        PreviewLoadState.Loading -> {
            PreviewLoadingCard()
        }
        PreviewLoadState.OriginalUnavailable -> {
            Surface(
                modifier = Modifier.fillMaxWidth().testTag("ms_original_unavailable_card"),
                shape = cardShape,
                color = SurfaceColor,
                border = BorderStroke(1.dp, Danger.copy(alpha = 0.35f)),
            ) {
                Row(
                    Modifier.padding(18.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MaterialIconBadge(
                        kind = MaterialGlyphKind.ATTACHMENT,
                        tint = materialCategoryTint(MaterialCategory.ATTACHMENT, lost = true),
                    )
                    Text(
                        text = stringResource(R.string.ms_original_unavailable),
                        color = Danger,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
        PreviewLoadState.TooLarge -> {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = cardShape,
                color = SurfaceColor,
                border = BorderStroke(1.dp, Line.copy(alpha = 0.85f)),
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = stringResource(R.string.ms_preview_too_large),
                        color = Muted,
                        fontSize = 14.sp,
                    )
                    if (onOpenExternalVideo != null) {
                        MaterialFullWidthPillButton(
                            label = stringResource(R.string.ms_video_open_with),
                            glyph = MaterialGlyphKind.VIDEO,
                            primary = true,
                            enabled = !externalActionBusy,
                            onClick = onOpenExternalVideo,
                            modifier = Modifier.testTag("ms_video_open_external"),
                        )
                    }
                }
            }
        }
        is PreviewLoadState.Error -> {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = cardShape,
                color = SurfaceColor,
                border = BorderStroke(1.dp, Line.copy(alpha = 0.85f)),
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(text = stringResource(state.messageRes), color = Muted, fontSize = 14.sp)
                    if (onOpenExternalVideo != null) {
                        MaterialFullWidthPillButton(
                            label = stringResource(R.string.ms_video_open_with),
                            glyph = MaterialGlyphKind.VIDEO,
                            primary = true,
                            enabled = !externalActionBusy,
                            onClick = onOpenExternalVideo,
                            modifier = Modifier.testTag("ms_video_open_external"),
                        )
                    }
                }
            }
        }
        is PreviewLoadState.Text -> {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = cardShape,
                color = SurfaceColor,
                border = BorderStroke(1.dp, Line.copy(alpha = 0.85f)),
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (state.truncated) {
                        Badge(stringResource(R.string.ms_preview_truncated))
                    }
                    SelectionContainer {
                        val markdown = state.markdown
                        if (markdown != null) {
                            MaterialMarkdownContent(
                                document = markdown,
                                modifier = Modifier.fillMaxWidth().testTag("ms_markdown_preview"),
                            )
                        } else {
                            Text(
                                text = state.content,
                                color = Ink,
                                fontSize = if (state.monospace) 13.sp else 15.sp,
                                lineHeight = if (state.monospace) 21.sp else 25.sp,
                                fontFamily = if (state.monospace) FontFamily.Monospace else FontFamily.Default,
                            )
                        }
                    }
                }
            }
        }
        is PreviewLoadState.ImageReady -> {
            Image(
                bitmap = state.bitmap,
                contentDescription = title,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp)
                    .clip(cardShape)
                    .border(1.dp, Line.copy(alpha = 0.85f), cardShape),
                contentScale = ContentScale.Fit,
            )
        }
        is PreviewLoadState.PdfFile -> {
            PdfDocumentPreviewCard(file = state.file, firstPage = state.firstPage, title = title)
        }
        is PreviewLoadState.VideoInfo -> {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = cardShape,
                color = SurfaceColor,
                border = BorderStroke(1.dp, Line.copy(alpha = 0.85f)),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (state.thumbnail != null) {
                        Image(
                            bitmap = state.thumbnail,
                            contentDescription = title,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 260.dp)
                                .clip(RoundedCornerShape(14.dp)),
                            contentScale = ContentScale.Crop,
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MaterialIconBadge(MaterialGlyphKind.VIDEO, materialTypeTint(MaterialTypeFilter.VIDEO))
                        Column(Modifier.weight(1f)) {
                            Text(title, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            val dur = state.durationMillis?.let { stringResource(R.string.ms_video_duration, formatDurationMillis(it)) }
                            val sz = sizeBytes?.let { Formatter.formatFileSize(context, it) }
                            val sub = listOfNotNull(dur, sz).joinToString(" · ")
                            if (sub.isNotEmpty()) Text(sub, color = Muted, fontSize = 12.sp)
                        }
                    }
                    if (onOpenExternalVideo != null) {
                        MaterialFullWidthPillButton(
                            label = stringResource(R.string.ms_video_open_with),
                            glyph = MaterialGlyphKind.VIDEO,
                            primary = true,
                            enabled = !externalActionBusy,
                            onClick = onOpenExternalVideo,
                            modifier = Modifier.testTag("ms_video_open_external"),
                        )
                    }
                }
            }
        }
        PreviewLoadState.AudioReady -> {
            AudioPreviewCard(
                title = title,
                mimeType = mimeType,
                sizeBytes = sizeBytes,
                onStageAudio = onStageAudio,
            )
        }
        PreviewLoadState.MetadataOnly -> {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = cardShape,
                color = SurfaceColor,
                border = BorderStroke(1.dp, Line.copy(alpha = 0.85f)),
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val isVideo = isVideoFile(mimeType, title)
                        MaterialIconBadge(
                            kind = if (isVideo) MaterialGlyphKind.VIDEO else MaterialGlyphKind.DOCUMENT,
                            tint = if (isVideo) materialTypeTint(MaterialTypeFilter.VIDEO) else materialCategoryTint(MaterialCategory.USER_FILE),
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(title, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            val sz = sizeBytes?.let { Formatter.formatFileSize(context, it) }
                            val sub = listOfNotNull(mimeType.takeIf { it.isNotBlank() }, sz).joinToString(" · ")
                            if (sub.isNotEmpty()) Text(sub, color = Muted, fontSize = 12.sp)
                        }
                    }
                    if (onOpenExternalVideo != null) {
                        MaterialFullWidthPillButton(
                            label = stringResource(R.string.ms_video_open_with),
                            glyph = MaterialGlyphKind.VIDEO,
                            primary = true,
                            enabled = !externalActionBusy,
                            onClick = onOpenExternalVideo,
                            modifier = Modifier.testTag("ms_video_open_external"),
                        )
                    }
                }
            }
        }
    }
}

private suspend fun renderPdfPage(file: File, pageIndex: Int): PdfPagePreview =
    withContext(Dispatchers.IO) {
        try {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    val count = renderer.pageCount
                    if (count <= 0) return@withContext PdfPagePreview(0, null, true)
                    val safeIndex = pageIndex.coerceIn(0, count - 1)
                    renderer.openPage(safeIndex).use { page ->
                        val maxW = 1200
                        val scale = if (page.width > 0) (maxW.toFloat() / page.width.toFloat()).coerceIn(0.5f, 2f) else 1f
                        val width = (page.width * scale).toInt().coerceIn(1, maxW)
                        val height = (page.height * scale).toInt().coerceIn(1, 2000)
                        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        AndroidCanvas(bmp).drawColor(AndroidColor.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val image = bmp.asImageBitmap()
                        image.prepareToDraw()
                        PdfPagePreview(count, image, false)
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            PdfPagePreview(0, null, true)
        }
    }

@Composable
private fun PdfDocumentPreviewCard(file: File, firstPage: PdfPagePreview, title: String) {
    var requestedPage by remember(file) { mutableIntStateOf(0) }
    var visiblePage by remember(file) { mutableStateOf(0 to firstPage) }

    LaunchedEffect(file, requestedPage) {
        val requested = requestedPage
        if (requested == visiblePage.first) return@LaunchedEffect
        val rendered = if (requested == 0) firstPage else renderPdfPage(file, requested)
        if (requested == requestedPage) visiblePage = requested to rendered
    }

    val pageIndex = visiblePage.first
    val rendered = visiblePage.second
    val pageCount = rendered.pageCount
    val pageBitmap = rendered.bitmap
    val failed = rendered.failed
    val cardShape = RoundedCornerShape(21.dp)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = cardShape,
        color = SurfaceColor,
        border = BorderStroke(1.dp, Line.copy(alpha = 0.85f)),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (failed) {
                Text(stringResource(R.string.ms_preview_unavailable), color = Muted, fontSize = 14.sp)
            } else {
                pageBitmap?.let { bmp ->
                    Image(
                        bitmap = bmp,
                        contentDescription = title,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .border(1.dp, Line.copy(alpha = 0.7f), RoundedCornerShape(12.dp)),
                        contentScale = ContentScale.Fit,
                    )
                } ?: Box(Modifier.fillMaxWidth().height(180.dp), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.ms_loading), color = Muted, fontSize = 13.sp)
                }
                if (pageCount > 0) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Action(
                            label = stringResource(R.string.ms_pdf_prev_page),
                            onClick = { if (requestedPage > 0) requestedPage-- },
                            enabled = requestedPage > 0,
                        )
                        Text(
                            text = stringResource(R.string.ms_pdf_page_indicator, pageIndex + 1, pageCount),
                            color = Muted,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Action(
                            label = stringResource(R.string.ms_pdf_next_page),
                            onClick = { if (requestedPage + 1 < pageCount) requestedPage++ },
                            enabled = requestedPage + 1 < pageCount,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AudioPreviewCard(
    title: String,
    mimeType: String,
    sizeBytes: Long?,
    onStageAudio: suspend () -> File?,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var playing by remember { mutableStateOf(false) }
    var preparing by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var stagedFile by remember { mutableStateOf<File?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { player?.stop() }
            runCatching { player?.release() }
            player = null
            deleteStagedPreviewFile(stagedFile)
            stagedFile = null
        }
    }

    LaunchedEffect(playing, player) {
        while (playing && isActive) {
            val mp = player ?: break
            positionMs = runCatching { mp.currentPosition.toLong() }.getOrDefault(positionMs)
            durationMs = runCatching { mp.duration.toLong() }.getOrDefault(durationMs)
            delay(250L)
        }
    }

    val cardShape = RoundedCornerShape(21.dp)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = cardShape,
        color = SurfaceColor,
        border = BorderStroke(1.dp, Line.copy(alpha = 0.85f)),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MaterialIconBadge(MaterialGlyphKind.AUDIO, materialTypeTint(MaterialTypeFilter.AUDIO))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(title, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val sz = sizeBytes?.let { Formatter.formatFileSize(context, it) }
                    val sub = listOfNotNull(mimeType.takeIf { it.isNotBlank() }, sz).joinToString(" · ")
                    if (sub.isNotEmpty()) Text(sub, color = Muted, fontSize = 12.sp)
                }
                RoundAction(
                    icon = if (playing) R.drawable.elym_stop else R.drawable.elym_play,
                    label = stringResource(if (playing) R.string.ms_audio_pause else R.string.ms_audio_play),
                    primary = true,
                    enabled = !preparing,
                    onClick = {
                        val existing = player
                        if (existing != null) {
                            if (playing) {
                                runCatching { existing.pause() }
                                playing = false
                            } else {
                                runCatching { existing.start() }
                                playing = true
                            }
                            return@RoundAction
                        }
                        preparing = true
                        failed = false
                        scope.launch {
                            try {
                                val file = onStageAudio()
                                if (file == null) {
                                    failed = true
                                    return@launch
                                }
                                stagedFile = file
                                val mp = MediaPlayer().apply {
                                    setDataSource(file.absolutePath)
                                    prepare()
                                    setOnCompletionListener {
                                        playing = false
                                        positionMs = durationMs
                                    }
                                    setOnErrorListener { _, _, _ ->
                                        playing = false
                                        failed = true
                                        true
                                    }
                                }
                                player = mp
                                durationMs = mp.duration.toLong().coerceAtLeast(0L)
                                positionMs = 0L
                                mp.start()
                                playing = true
                            } catch (c: CancellationException) {
                                throw c
                            } catch (_: Exception) {
                                failed = true
                            } finally {
                                preparing = false
                            }
                        }
                    },
                )
            }
            if (durationMs > 0L) {
                val progress = (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth().height(5.dp).clip(CircleShape),
                    color = Accent,
                    trackColor = Soft,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(formatDurationMillis(positionMs), color = Muted, fontSize = 12.sp)
                    Text(formatDurationMillis(durationMs), color = Muted, fontSize = 12.sp)
                }
            }
            if (failed) {
                Text(stringResource(R.string.ms_audio_unavailable), color = Danger, fontSize = 12.sp)
            }
        }
    }
}

private suspend fun extractVideoPreview(file: File): PreviewLoadState = withContext(Dispatchers.IO) {
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(file.absolutePath)
        val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        val frame = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.asImageBitmap()?.also {
            it.prepareToDraw()
        }
        PreviewLoadState.VideoInfo(thumbnail = frame, durationMillis = duration)
    } catch (_: Exception) {
        PreviewLoadState.MetadataOnly
    } finally {
        runCatching { retriever.release() }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MaterialSessionChatPreviewScreen(
    session: MaterialSession,
    initialRaw: Boolean,
    anchorMessageId: String?,
    anchorRecordId: String?,
    controller: MaterialSpaceController,
    onOpenAttachment: (MaterialArchiveItem) -> Unit,
    onOpenOriginalSession: (String, String?, String?) -> Unit,
    onRequestSaveAs: (MaterialActionTarget, String) -> Unit,
    onRequestShare: (MaterialActionTarget) -> Unit,
) {
    var showRaw by remember(session.id, initialRaw) { mutableStateOf(initialRaw) }
    var loading by remember(session.id, anchorMessageId, anchorRecordId) { mutableStateOf(true) }
    var rawJsonl by remember(session.id, anchorMessageId, anchorRecordId) { mutableStateOf("") }
    var cursor by remember(session.id, anchorMessageId, anchorRecordId) { mutableStateOf<MaterialArchiveCursor?>(null) }
    var page by remember(session.id, anchorMessageId, anchorRecordId) { mutableStateOf<MaterialArchivePage?>(null) }
    var loadError by remember(session.id, anchorMessageId, anchorRecordId) { mutableStateOf<Int?>(null) }

    LaunchedEffect(session.id, controller.dataRevision, controller.archiveRevision, anchorMessageId, anchorRecordId, cursor) {
        loading = page == null
        loadError = null
        val arc = controller.archive ?: run {
            loadError = R.string.ms_err_unavailable
            loading = false
            return@LaunchedEffect
        }
        val result = try {
            arc.page(session.id, MaterialCategory.CHAT, cursor, anchorMessageId.takeIf { cursor == null })
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            MaterialResult.Failed
        }
        when (val res = result) {
            is MaterialResult.Success -> {
                page = res.value
                rawJsonl = res.value.lines.joinToString("\n") { it.jsonl }
            }
            else -> loadError = materialResultMessageRes(res)
        }
        loading = false
    }

    val records = remember(rawJsonl) { parseSessionChatJsonl(rawJsonl) }
    val anchor = remember(records, anchorMessageId, anchorRecordId, cursor) {
        resolveMaterialChatAnchor(records, anchorMessageId.takeIf { cursor == null }, anchorRecordId.takeIf { cursor == null })
    }
    val previewGeneration = controller.previewGeneration
    val inspectedAttachments = remember(session.id, previewGeneration) {
        androidx.compose.runtime.mutableStateMapOf<MaterialArchiveKey, MaterialArchiveItem>()
    }

    val target = MaterialActionTarget.SessionJsonl(session, MaterialCategory.CHAT)
    val suggestedName = "${sessionDisplayTitle(session)}.jsonl"

    Column(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
            AnimatedSegmentBar(
                items = listOf(false, true),
                selected = showRaw,
                labelOf = { isRaw ->
                    stringResource(if (isRaw) R.string.ms_tab_jsonl else R.string.ms_tab_conversation)
                },
                onSelect = { showRaw = it },
                modifier = Modifier.testTag("ms_chat_mode_switcher"),
            )
        }

        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.ms_meta_pair, sessionKindLabel(session.kind),
                    pluralStringResource(R.plurals.ms_message_count, records.size, records.size)),
                color = Muted, fontSize = 13.sp, modifier = Modifier.weight(1f),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(R.string.ms_open_original_session),
                color = Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(CircleShape).clickable(role = Role.Button) {
                    onOpenOriginalSession(session.id, anchorMessageId, anchorRecordId)
                }.padding(horizontal = 10.dp, vertical = 6.dp).testTag("ms_jump_to_chat_action"),
            )
        }

        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            page?.before?.let { previous ->
                Action(label = stringResource(R.string.ms_previous_page), onClick = { cursor = previous }, enabled = !loading)
            } ?: Spacer(Modifier.size(1.dp))
            page?.after?.let { next ->
                Action(label = stringResource(R.string.ms_next_page), onClick = { cursor = next }, enabled = !loading)
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            val currentError = loadError
            when {
                loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.ms_loading), color = Muted, fontSize = 14.sp)
                }
                currentError != null -> Box(Modifier.fillMaxSize().padding(18.dp), contentAlignment = Alignment.Center) {
                    EmptyMessage(stringResource(currentError), R.drawable.elym_chat)
                }
                cursor == null && anchorMessageId != null && (page?.anchorFound == false || !anchor.anchorFound) -> {
                    Box(Modifier.fillMaxSize().padding(18.dp).testTag("ms_anchor_not_found_banner"), contentAlignment = Alignment.Center) {
                        EmptyMessage(stringResource(R.string.ms_original_message_not_found), R.drawable.elym_chat)
                    }
                }
                showRaw -> {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Surface(
                            modifier = Modifier.fillMaxWidth().testTag("ms_jsonl_preview"),
                            shape = RoundedCornerShape(21.dp),
                            color = SurfaceColor,
                            border = BorderStroke(1.dp, Line.copy(alpha = 0.85f)),
                        ) {
                            SelectionContainer {
                                Text(
                                    text = rawJsonl.ifBlank { stringResource(R.string.ms_empty_records) },
                                    color = Ink,
                                    fontSize = 13.sp,
                                    lineHeight = 20.sp,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.padding(16.dp),
                                )
                            }
                        }
                    }
                }
                records.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        EmptyMessage(stringResource(R.string.ms_empty_records), R.drawable.elym_chat)
                    }
                }
                else -> {
                    val listState = rememberLazyListState()
                    LaunchedEffect(anchor, records.size, cursor) {
                        if (anchor.anchorFound && anchor.messageIndex != null) {
                            // Scroll directly to the anchored message. Never jump to the bottom when anchorFound == false.
                            listState.scrollToItem(anchor.messageIndex)
                        } else listState.scrollToItem(0)
                    }
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().testTag("ms_chat_transcript_list"),
                        state = listState,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (anchor.requested && !anchor.anchorFound) {
                            item(key = "anchor-not-found") {
                                Surface(
                                    modifier = Modifier.fillMaxWidth().testTag("ms_anchor_not_found_banner"),
                                    shape = RoundedCornerShape(16.dp),
                                    color = ElymColors.warningBackground,
                                    border = BorderStroke(1.dp, ElymColors.warning.copy(alpha = 0.35f)),
                                ) {
                                    Text(
                                        text = stringResource(R.string.ms_original_message_not_found),
                                        color = ElymColors.warning,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                    )
                                }
                            }
                        }
                        itemsIndexed(records, key = { _, rec -> rec.messageId }) { index, record ->
                            val focused = anchor.anchorFound && anchor.messageIndex == index
                            val bubbleShape = if (record.isUser) {
                                RoundedCornerShape(20.dp, 6.dp, 20.dp, 20.dp)
                            } else {
                                RoundedCornerShape(6.dp, 20.dp, 20.dp, 20.dp)
                            }
                            val bubbleBg = if (record.isUser) Soft else SurfaceColor
                            val borderStroke = when {
                                focused -> BorderStroke(2.dp, Accent)
                                !record.isUser -> BorderStroke(1.dp, Line.copy(alpha = 0.85f))
                                else -> null
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(if (focused) Modifier.testTag("ms_chat_anchor_focused") else Modifier),
                                horizontalAlignment = if (record.isUser) Alignment.End else Alignment.Start,
                            ) {
                                Surface(
                                    modifier = Modifier.widthIn(max = 320.dp),
                                    shape = bubbleShape,
                                    color = bubbleBg,
                                    border = borderStroke,
                                ) {
                                    Column(
                                        Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        val timeLabel = formatMaterialTime(record.createdAtEpochMillis)
                                        val senderLabel = record.author?.takeIf { it.isNotBlank() }
                                            ?: stringResource(if (record.isUser) R.string.ms_role_user else R.string.ms_role_assistant)
                                        val headerText = if (focused) {
                                            listOf(stringResource(R.string.ms_original_message_tag), senderLabel, timeLabel)
                                                .filter { it.isNotEmpty() }.joinToString(" · ")
                                        } else {
                                            listOf(senderLabel, timeLabel).filter { it.isNotEmpty() }.joinToString(" · ")
                                        }
                                        Text(
                                            text = headerText,
                                            color = if (focused) Accent else Muted,
                                            fontSize = 11.sp,
                                            fontWeight = if (focused) FontWeight.Bold else FontWeight.Medium,
                                        )
                                        if (record.attachments.isNotEmpty()) {
                                            FlowRow(
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                record.attachments.forEach { att ->
                                                    val fallback = MaterialArchiveItem(
                                                            key = MaterialArchiveKey(
                                                                sessionId = session.id,
                                                                category = MaterialCategory.ATTACHMENT,
                                                                recordId = att.id,
                                                                messageId = record.messageId,
                                                            ),
                                                            label = null,
                                                            mimeType = att.mimeType,
                                                            modifiedEpochMillis = record.createdAtEpochMillis,
                                                            size = att.size,
                                                        )
                                                    val arcItem = inspectedAttachments[fallback.key] ?: fallback
                                                    LaunchedEffect(fallback.key, previewGeneration) {
                                                        val archive = controller.archive ?: return@LaunchedEffect
                                                        val result = try {
                                                            archive.inspect(fallback.key)
                                                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                                            throw cancelled
                                                        } catch (_: Exception) {
                                                            MaterialResult.Unavailable
                                                        }
                                                        if (previewGeneration != controller.previewGeneration) return@LaunchedEffect
                                                        inspectedAttachments[fallback.key] = when (result) {
                                                            is MaterialResult.Success -> result.value
                                                            else -> fallback.copy(availability = MaterialAvailability.UNAVAILABLE)
                                                        }
                                                    }
                                                    val availability = controller.availabilityByKey[arcItem.key] ?: arcItem.availability
                                                    val lost = availability == MaterialAvailability.UNAVAILABLE
                                                    val attFocused = focused && anchor.matchedAttachmentId == att.id
                                                    val attName = arcItem.label?.takeIf { it.isNotBlank() } ?: att.id
                                                    val label = if (lost) {
                                                        stringResource(R.string.ms_meta_pair, attName, stringResource(R.string.ms_original_unavailable))
                                                    } else {
                                                        attName
                                                    }
                                                    Surface(
                                                        modifier = Modifier
                                                            .clip(RoundedCornerShape(10.dp))
                                                            .clickable(role = Role.Button) { onOpenAttachment(arcItem) }
                                                            .then(
                                                                if (attFocused) Modifier.testTag("ms_chat_attachment_focused_${att.id}")
                                                                else Modifier,
                                                            ),
                                                        shape = RoundedCornerShape(10.dp),
                                                        color = if (record.isUser) SurfaceColor.copy(alpha = 0.85f) else PaperTop,
                                                        border = BorderStroke(
                                                            if (attFocused) 1.5.dp else 1.dp,
                                                            if (attFocused) Accent else Line,
                                                        ),
                                                    ) {
                                                        Row(
                                                            Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                            verticalAlignment = Alignment.CenterVertically,
                                                        ) {
                                                            MaterialGlyph(
                                                                kind = materialGlyphForType(
                                                                    classifyMaterialType(att.mimeType, attName, MaterialCategory.ATTACHMENT),
                                                                ),
                                                                color = if (lost) Muted else Accent,
                                                                size = 15.dp,
                                                            )
                                                            Text(
                                                                text = label,
                                                                color = if (lost) Muted else Ink,
                                                                fontSize = 12.sp,
                                                                fontWeight = if (attFocused) FontWeight.Bold else FontWeight.Medium,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis,
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                        if (record.text.isNotEmpty()) {
                                            SelectionContainer {
                                                Text(
                                                    text = record.text,
                                                    color = Ink,
                                                    fontSize = 15.sp,
                                                    lineHeight = 23.sp,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        MaterialPreviewFooter(
            busy = controller.busy,
            onSaveAs = { onRequestSaveAs(target, suggestedName) },
            onShare = { onRequestShare(target) },
        )
    }
}

@Composable
internal fun PreviewSectionLabel(title: String) {
    Text(
        text = title,
        color = Muted,
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 4.dp, top = 4.dp),
    )
}

@Composable
internal fun MaterialPreviewFooter(
    busy: Boolean,
    onSaveAs: () -> Unit,
    onShare: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f)) {
            MaterialFullWidthPillButton(
                label = stringResource(R.string.ms_save_as),
                glyph = MaterialGlyphKind.EXPORT,
                primary = false,
                enabled = !busy,
                onClick = onSaveAs,
                modifier = Modifier.testTag("ms_footer_save_as"),
            )
        }
        Box(Modifier.weight(1f)) {
            MaterialFullWidthPillButton(
                label = stringResource(R.string.ms_share),
                glyph = MaterialGlyphKind.SHARE,
                primary = true,
                enabled = !busy,
                onClick = onShare,
                modifier = Modifier.testTag("ms_footer_share"),
            )
        }
    }
}

@Composable
internal fun MaterialFullWidthPillButton(
    label: String,
    glyph: MaterialGlyphKind,
    primary: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bg = (if (primary) Accent else Soft).copy(alpha = if (enabled) 1f else 0.55f)
    val fg = if (primary) AccentInk else Accent
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(CircleShape)
            .background(bg)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MaterialGlyph(kind = glyph, color = fg, size = 18.dp)
        Text(
            text = label,
            color = fg,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun MaterialEntryRow(
    title: String,
    subtitle: String? = null,
    badge: @Composable () -> Unit,
    onClick: () -> Unit,
    onMore: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = 14.dp, end = if (onMore != null) 4.dp else 14.dp, top = 10.dp, bottom = 10.dp)
            .semantics(mergeDescendants = false) {},
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        badge()
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = title,
                color = Ink,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrEmpty()) {
                Text(
                    text = subtitle,
                    color = Muted,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (onMore != null) {
            RoundAction(
                icon = R.drawable.elym_more,
                label = stringResource(R.string.ms_more_actions),
                onClick = onMore,
            )
        } else {
            Glyph(R.drawable.elym_chevron, Modifier.size(16.dp), color = Muted)
        }
    }
}
