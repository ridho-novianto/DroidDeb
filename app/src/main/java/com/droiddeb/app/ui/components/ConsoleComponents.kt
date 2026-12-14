/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app.ui.components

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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddeb.app.R
import com.droiddeb.app.core.ServiceHealth
import com.droiddeb.app.ui.theme.DroidDebColors
import com.droiddeb.app.ui.theme.DroidDebShapes

@Composable
fun CrimsonCard(
    modifier: Modifier = Modifier,
    title: String? = null,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = DroidDebShapes.Card,
        color = DroidDebColors.SurfaceCard,
        border = BorderStroke(1.dp, DroidDebColors.BorderSubtle)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            if (title != null || trailing != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        if (title != null) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleMedium,
                                color = DroidDebColors.TextPrimary
                            )
                        }
                        if (subtitle != null) {
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = DroidDebColors.TextMuted
                            )
                        }
                    }
                    if (trailing != null) {
                        Spacer(Modifier.width(10.dp))
                        trailing()
                    }
                }
                Spacer(Modifier.height(14.dp))
            }
            content()
        }
    }
}

@Composable
fun StatusBanner(
    message: String,
    health: ServiceHealth,
    modifier: Modifier = Modifier
) {
    val dotColor = when (health) {
        ServiceHealth.RUNNING -> DroidDebColors.StatusHealthy
        ServiceHealth.WARNING -> DroidDebColors.StatusWarning
        ServiceHealth.ERROR -> DroidDebColors.StatusError
        ServiceHealth.STOPPED -> DroidDebColors.TextMuted
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(DroidDebShapes.Card)
            .background(DroidDebColors.SurfaceCard)
            .border(1.dp, DroidDebColors.BorderSubtle, DroidDebShapes.Card)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = DroidDebColors.TextPrimary
        )
    }
}

@Composable
fun StatusBadge(
    label: String,
    color: Color,
    fillColor: Color = DroidDebColors.SurfaceElevated
) {
    Row(
        modifier = Modifier
            .clip(DroidDebShapes.Control)
            .background(fillColor)
            .border(1.dp, DroidDebColors.BorderSubtle, DroidDebShapes.Control)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = DroidDebColors.TextPrimary,
            maxLines = 1
        )
    }
}

@Composable
fun DroidDebBrandLogo(
    size: Dp = 32.dp,
    modifier: Modifier = Modifier
) {
    Image(
        painter = painterResource(id = R.drawable.ic_launcher_foreground),
        contentDescription = "DroidDeb Logo",
        contentScale = ContentScale.Crop,
        modifier = modifier
            .size(size)
            .clip(DroidDebShapes.Control)
    )
}

@Composable
fun MetricSparkline(
    values: List<Float>,
    color: Color,
    modifier: Modifier = Modifier
) {
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(28.dp)
    ) {
        val w = size.width
        val h = size.height
        val padY = 3f
        val usableH = (h - padY * 2f).coerceAtLeast(1f)
        val series = when {
            values.isEmpty() -> listOf(0f, 0f)
            values.size == 1 -> listOf(values[0], values[0])
            else -> values
        }
        val minV = series.min()
        val maxV = series.max()
        val span = (maxV - minV)

        val points = series.mapIndexed { idx, v ->
            val x = (idx.toFloat() / (series.size - 1).coerceAtLeast(1)) * w
            val norm = if (span > 0.001f) {
                ((v - minV) / span) * 0.76f + 0.14f
            } else {
                0.5f
            }
            val y = h - padY - (norm * usableH)
            Offset(x, y)
        }

        val linePath = Path().apply {
            moveTo(points.first().x, points.first().y)
            for (i in 1 until points.size) {
                val prev = points[i - 1]
                val curr = points[i]
                val midX = (prev.x + curr.x) / 2f
                cubicTo(midX, prev.y, midX, curr.y, curr.x, curr.y)
            }
        }
        val fillPath = Path().apply {
            addPath(linePath)
            lineTo(points.last().x, h)
            lineTo(points.first().x, h)
            close()
        }

        drawPath(
            path = fillPath,
            brush = Brush.verticalGradient(
                colors = listOf(color.copy(alpha = 0.22f), color.copy(alpha = 0.0f)),
                startY = 0f,
                endY = h
            )
        )
        drawPath(
            path = linePath,
            color = color,
            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

@Composable
fun TelemetryMetricCard(
    label: String,
    value: String,
    sublabel: String,
    progress: Float,
    accentColor: Color = DroidDebColors.DebianCrimsonBright,
    history: List<Float> = emptyList(),
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = DroidDebShapes.Card,
        color = DroidDebColors.SurfaceCard,
        border = BorderStroke(1.dp, DroidDebColors.BorderSubtle)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = DroidDebColors.TextSecondary,
                maxLines = 1
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = value,
                fontSize = 21.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.4).sp,
                color = DroidDebColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(8.dp))
            if (history.isNotEmpty()) {
                MetricSparkline(values = history, color = accentColor)
            } else {
                CrimsonProgressBar(progress = progress, color = accentColor)
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = sublabel,
                style = MaterialTheme.typography.bodySmall,
                color = DroidDebColors.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun CrimsonProgressBar(
    progress: Float,
    color: Color = DroidDebColors.DebianCrimson,
    modifier: Modifier = Modifier
) {
    val clamped = progress.coerceIn(0f, 1f)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(4.dp)
            .clip(DroidDebShapes.Control)
            .background(DroidDebColors.SurfaceElevated)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(clamped)
                .height(4.dp)
                .clip(DroidDebShapes.Control)
                .background(color)
        )
    }
}

@Composable
fun CrimsonPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = DroidDebShapes.Control,
        colors = ButtonDefaults.buttonColors(
            containerColor = DroidDebColors.DebianCrimson,
            contentColor = Color.White,
            disabledContainerColor = DroidDebColors.SurfaceElevated,
            disabledContentColor = DroidDebColors.TextMuted
        ),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
    ) {
        if (icon != null) {
            Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(text = text, style = MaterialTheme.typography.titleSmall, color = Color.White, maxLines = 1)
    }
}

@Composable
fun CrimsonSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = DroidDebShapes.Control,
        border = BorderStroke(1.dp, DroidDebColors.BorderSubtle),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = DroidDebColors.SurfaceElevated,
            contentColor = DroidDebColors.TextPrimary
        ),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp)
    ) {
        if (icon != null) {
            Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(text = text, style = MaterialTheme.typography.titleSmall, color = DroidDebColors.TextPrimary, maxLines = 1)
    }
}

@Composable
fun SelectableChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bg = if (selected) DroidDebColors.DebianSoftFill else DroidDebColors.SurfaceElevated
    val border = if (selected) DroidDebColors.DebianCrimson else DroidDebColors.BorderSubtle
    val textColor = if (selected) DroidDebColors.TextPrimary else DroidDebColors.TextSecondary

    Box(
        modifier = modifier
            .clip(DroidDebShapes.Control)
            .background(bg)
            .border(1.dp, border, DroidDebShapes.Control)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun CopyableCommandBox(
    label: String,
    command: String,
    modifier: Modifier = Modifier
) {
    val clipboard = LocalClipboardManager.current
    Column(modifier = modifier.fillMaxWidth()) {
        Text(text = label, style = MaterialTheme.typography.bodySmall, color = DroidDebColors.TextMuted)
        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(DroidDebShapes.Control)
                .background(DroidDebColors.BgMain)
                .border(1.dp, DroidDebColors.BorderSubtle, DroidDebShapes.Control)
                .padding(start = 10.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = command,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = DroidDebColors.TextPrimary,
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = { clipboard.setText(AnnotatedString(command)) },
                modifier = Modifier.size(30.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.ContentCopy,
                    contentDescription = "Copy $label",
                    tint = DroidDebColors.TextSecondary,
                    modifier = Modifier.size(15.dp)
                )
            }
        }
    }
}

@Composable
fun KeyValueRow(
    key: String,
    value: String,
    copyable: Boolean = false
) {
    val clipboard = LocalClipboardManager.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = key, style = MaterialTheme.typography.bodySmall, color = DroidDebColors.TextSecondary)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = value,
                style = MaterialTheme.typography.labelMedium,
                color = DroidDebColors.TextPrimary
            )
            if (copyable) {
                Spacer(Modifier.width(6.dp))
                Icon(
                    imageVector = Icons.Outlined.ContentCopy,
                    contentDescription = "Copy $key",
                    tint = DroidDebColors.TextSecondary,
                    modifier = Modifier
                        .size(14.dp)
                        .clickable { clipboard.setText(AnnotatedString(value)) }
                )
            }
        }
    }
}
