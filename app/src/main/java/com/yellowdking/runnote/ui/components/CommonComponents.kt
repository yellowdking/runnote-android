package com.yellowdking.runnote.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Brush
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.yellowdking.runnote.ui.theme.MorandiPalette
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.runnote.ui.theme.parseHexColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

fun noteTypeLabel(type: String): String = when (type) {
    "sketch" -> "涂鸦"
    "mindmap" -> "导图"
    "topology" -> "拓扑"
    "voice" -> "语音"
    else -> "图文"
}

fun noteTypeIcon(type: String): ImageVector = when (type) {
    "sketch" -> Icons.Rounded.Brush
    "mindmap" -> Icons.Rounded.AccountTree
    "topology" -> Icons.Rounded.Hub
    "voice" -> Icons.Rounded.GraphicEq
    else -> Icons.Rounded.Description
}

@Composable
fun RunNoteBrandMark(
    modifier: Modifier = Modifier,
    tint: Color = RunNoteTheme.colors.accent,
    onBadge: Boolean = false,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val sx = w / 108f
        val sy = h / 108f
        if (onBadge) {
            drawRoundRect(
                brush = Brush.linearGradient(
                    colors = listOf(Color(0xFF7DD0CE), Color(0xFF2E8B8A), Color(0xFF154752)),
                    start = Offset.Zero,
                    end = Offset(w, h),
                ),
                cornerRadius = CornerRadius(24f * sx, 24f * sy),
            )
        }
        val strokeCol = if (onBadge) Color(0xFFF4FEFE) else tint
        val wingRight = Path().apply {
            moveTo(63.5f * sx, 26.5f * sy)
            quadraticTo(73.8f * sx, 38.8f * sy, 80.5f * sx, 54.0f * sy)
            lineTo(63.5f * sx, 54.0f * sy)
            close()
        }
        val wingLeft = Path().apply {
            moveTo(27.5f * sx, 54.0f * sy)
            quadraticTo(34.2f * sx, 69.2f * sy, 44.5f * sx, 81.5f * sy)
            lineTo(44.5f * sx, 54.0f * sy)
            close()
        }
        drawPath(wingRight, color = strokeCol.copy(alpha = if (onBadge) 0.28f else 0.22f))
        drawPath(wingLeft, color = strokeCol.copy(alpha = if (onBadge) 0.22f else 0.16f))

        val strokes = Path().apply {
            moveTo(44.5f * sx, 26.5f * sy)
            lineTo(44.5f * sx, 81.5f * sy)
            moveTo(63.5f * sx, 26.5f * sy)
            lineTo(63.5f * sx, 81.5f * sy)
            moveTo(27.5f * sx, 54.0f * sy)
            lineTo(80.5f * sx, 54.0f * sy)
            moveTo(63.5f * sx, 26.5f * sy)
            quadraticTo(73.8f * sx, 38.8f * sy, 80.5f * sx, 54.0f * sy)
            moveTo(27.5f * sx, 54.0f * sy)
            quadraticTo(34.2f * sx, 69.2f * sy, 44.5f * sx, 81.5f * sy)
        }
        drawPath(
            path = strokes,
            color = strokeCol,
            style = Stroke(
                width = (if (onBadge) 5.6f else 6.4f) * minOf(sx, sy),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            ),
        )
    }
}

@Composable
fun NoteTypeBadge(
    type: String,
    modifier: Modifier = Modifier,
) {
    val colors = RunNoteTheme.colors
    val tint = when (type) {
        "sketch" -> colors.amber
        "mindmap" -> colors.info
        "topology" -> colors.accent
        "voice" -> colors.accent
        else -> colors.textSecondary
    }
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(RunNoteRadii.pill),
        color = tint.copy(alpha = 0.12f),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = noteTypeIcon(type),
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(12.dp),
            )
            Text(
                text = noteTypeLabel(type),
                style = MaterialTheme.typography.labelSmall,
                color = tint,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
fun PillToggleGroup(
    options: List<Pair<String, String>>,
    selectedKey: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RunNoteTheme.colors
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(RunNoteRadii.pill),
        color = colors.bgInset,
        border = BorderStroke(1.dp, colors.borderSubtle),
    ) {
        Row(
            modifier = Modifier.padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            options.forEach { (key, label) ->
                val selected = key == selectedKey
                Surface(
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    color = if (selected) colors.bgSurface else Color.Transparent,
                    shadowElevation = if (selected) 1.dp else 0.dp,
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(RunNoteRadii.pill))
                        .clickable { onSelect(key) },
                ) {
                    Box(
                        modifier = Modifier.padding(vertical = 8.dp, horizontal = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) colors.textPrimary else colors.textSecondary,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun MorandiColorRow(
    selectedHex: String,
    onSelectHex: (String) -> Unit,
    modifier: Modifier = Modifier,
    swatchSize: Dp = 26.dp,
) {
    val colors = RunNoteTheme.colors
    val selectedColor = parseHexColor(selectedHex, colors.accent)
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MorandiPalette.forEach { item ->
            val swatch = item.color(colors.isDark)
            val hex = item.hex(colors.isDark)
            val isSelected = selectedHex.equals(item.lightHex, ignoreCase = true) ||
                selectedHex.equals(item.darkHex, ignoreCase = true) ||
                selectedColor == swatch
            Box(
                modifier = Modifier
                    .size(swatchSize)
                    .clip(CircleShape)
                    .background(swatch)
                    .border(
                        width = if (isSelected) 2.dp else 1.dp,
                        color = if (isSelected) colors.textPrimary else colors.border,
                        shape = CircleShape,
                    )
                    .clickable { onSelectHex(hex) },
                contentAlignment = Alignment.Center,
            ) {
                if (isSelected) {
                    val checkTint = if (swatch.luminance() > 0.30f) Color(0xFF0F1715) else Color.White
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = item.label,
                        tint = checkTint,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
    }
}

@Composable
fun TagChip(
    tag: String,
    selected: Boolean = false,
    onRemove: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val colors = RunNoteTheme.colors
    Surface(
        shape = RoundedCornerShape(RunNoteRadii.pill),
        color = if (selected) colors.accentSoft else colors.bgInset,
        border = BorderStroke(1.dp, if (selected) colors.accent.copy(alpha = 0.45f) else colors.borderSubtle),
        modifier = if (onClick != null) {
            Modifier.clip(RoundedCornerShape(RunNoteRadii.pill)).clickable { onClick() }
        } else {
            Modifier
        },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "#$tag",
                style = MaterialTheme.typography.labelSmall,
                color = if (selected) colors.accent else colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (onRemove != null) {
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "移除标签",
                    tint = colors.textMuted,
                    modifier = Modifier
                        .size(13.dp)
                        .clickable { onRemove() },
                )
            }
        }
    }
}

@Composable
fun QrCodeImage(
    content: String,
    sizeDp: Dp = 200.dp,
    modifier: Modifier = Modifier,
) {
    val colors = RunNoteTheme.colors
    var bitmap by remember(content) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(content) {
        bitmap = null
        bitmap = withContext(Dispatchers.Default) {
            runCatching {
                val sizePx = 512
                val hints = mapOf(
                    EncodeHintType.MARGIN to 1,
                    EncodeHintType.CHARACTER_SET to "UTF-8",
                )
                val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
                val pixels = IntArray(sizePx * sizePx)
                val fg = 0xFF232B27.toInt()
                val bg = 0xFFFFFFFF.toInt()
                for (y in 0 until sizePx) {
                    val offset = y * sizePx
                    for (x in 0 until sizePx) {
                        pixels[offset + x] = if (matrix.get(x, y)) fg else bg
                    }
                }
                Bitmap.createBitmap(pixels, sizePx, sizePx, Bitmap.Config.ARGB_8888).asImageBitmap()
            }.getOrNull()
        }
    }

    Surface(
        modifier = modifier.size(sizeDp),
        shape = RoundedCornerShape(RunNoteRadii.card),
        color = if (bitmap != null) Color.White else colors.bgInset,
        border = BorderStroke(1.dp, colors.border),
    ) {
        bitmap?.let { bmp ->
            Image(
                bitmap = bmp,
                contentDescription = "配对二维码",
                modifier = Modifier.padding(10.dp),
            )
        }
    }
}

fun formatRelativeTime(iso: String): String {
    if (iso.isBlank()) return ""
    return runCatching {
        val instant = Instant.parse(iso)
        val now = Instant.now()
        val mins = Duration.between(instant, now).toMinutes()
        when {
            mins < 1 -> "刚刚"
            mins < 60 -> "${mins}分钟前"
            mins < 60 * 24 -> {
                val local = instant.atZone(ZoneId.systemDefault()).toLocalTime()
                String.format("%02d:%02d", local.hour, local.minute)
            }
            else -> {
                val local = instant.atZone(ZoneId.systemDefault()).toLocalDateTime()
                local.format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
            }
        }
    }.getOrDefault(iso.take(10))
}
