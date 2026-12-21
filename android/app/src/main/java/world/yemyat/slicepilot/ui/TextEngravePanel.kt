package world.yemyat.slicepilot.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import world.yemyat.slicepilot.model.TextFont
import world.yemyat.slicepilot.model.TextFitWarning
import world.yemyat.slicepilot.model.TextStamp
import world.yemyat.slicepilot.model.TextStampMode
import world.yemyat.slicepilot.ui.theme.LanternGold
import java.util.Locale
import kotlin.math.roundToInt
import androidx.compose.ui.res.stringResource
import world.yemyat.slicepilot.R

/**
 * Compact dark-glass bottom dock panel inside Edit 3D for adding and styling 3D text engravings
 * and embossings directly on the active model surface.
 */
@Composable
internal fun TextEngraveToolPanel(
    stamps: List<TextStamp>,
    selectedId: Long?,
    warnings: Map<Long, List<TextFitWarning>>,
    amsColorsHex: List<String>,
    onSelectStamp: (Long) -> Unit,
    onAddStamp: () -> Unit,
    onDeleteStamp: (Long) -> Unit,
    onUpdateStamp: (Long, (TextStamp) -> TextStamp) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val active = stamps.firstOrNull { it.id == selectedId } ?: stamps.lastOrNull()

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Header: tap-to-place hint + multi-stamp strip (+ Add / Delete).
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.TouchApp,
                contentDescription = null,
                tint = LanternGold,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = stringResource(if (active == null) R.string.ui_tap_model_to_place_text else R.string.ui_tap_any_face_to_reposition),
                color = Color.White.copy(alpha = 0.78f),
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier =
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(LanternGold.copy(alpha = 0.22f))
                        .border(1.dp, LanternGold.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                        .clickable(onClick = onAddStamp)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = stringResource(R.string.add_text),
                        tint = LanternGold,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = stringResource(R.string.add),
                        color = LanternGold,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            if (active != null) {
                IconButton(
                    onClick = { onDeleteStamp(active.id) },
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.DeleteOutline,
                        contentDescription = stringResource(R.string.delete_text),
                        tint = Color(0xFFFFB49E),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        if (stamps.size > 1) {
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                itemsIndexed(stamps, key = { _, s -> s.id }) { idx, stamp ->
                    val isSel = stamp.id == active?.id
                    val pillShape = RoundedCornerShape(8.dp)
                    Box(
                        modifier =
                            Modifier
                                .clip(pillShape)
                                .background(if (isSel) LanternGold else Color.White.copy(alpha = 0.10f))
                                .clickable { onSelectStamp(stamp.id) }
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                    ) {
                        Text(
                            text = stamp.text.ifBlank { stringResource(R.string.ui_text_n, idx + 1) },
                            color = if (isSel) Color(0xFF1A1C20) else Color.White,
                            fontSize = 11.sp,
                            fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 96.dp),
                        )
                    }
                }
            }
        }

        if (active == null) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.White.copy(alpha = 0.08f))
                        .clickable(onClick = onAddStamp)
                        .padding(vertical = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(R.string.tap_plus_add_or_touch_the_3d_model_to_engrave_te),
                    color = Color.White.copy(alpha = 0.85f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            return
        }

        // Row 1: Text input + Mode toggle (Engrave | Emboss).
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .heightIn(min = 36.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(Color.White.copy(alpha = 0.12f))
                        .border(1.dp, Color.White.copy(alpha = 0.20f), RoundedCornerShape(9.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (active.text.isEmpty()) {
                    Text(
                        text = stringResource(R.string.enter_text),
                        color = Color.White.copy(alpha = 0.45f),
                        fontSize = 13.sp,
                    )
                }
                BasicTextField(
                    value = active.text,
                    onValueChange = { raw ->
                        val cleaned = raw.replace("\r", "").take(48)
                        onUpdateStamp(active.id) { it.copy(text = cleaned) }
                    },
                    singleLine = true,
                    textStyle =
                        TextStyle(
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    cursorBrush = SolidColor(LanternGold),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Row(
                modifier =
                    Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .background(Color.White.copy(alpha = 0.08f))
                        .padding(2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                TextStampMode.entries.forEach { mode ->
                    val selected = active.mode == mode
                    Box(
                        modifier =
                            Modifier
                                .clip(RoundedCornerShape(7.dp))
                                .background(
                                    when {
                                        selected && mode == TextStampMode.ENGRAVE -> Color(0xFFD84315)
                                        selected -> LanternGold
                                        else -> Color.Transparent
                                    },
                                ).clickable {
                                    onUpdateStamp(active.id) { it.copy(mode = mode) }
                                }.padding(horizontal = 9.dp, vertical = 7.dp),
                    ) {
                        Text(
                            text = mode.label,
                            color =
                                when {
                                    selected && mode == TextStampMode.EMBOSS -> Color(0xFF1A1C20)
                                    selected -> Color.White
                                    else -> Color.White.copy(alpha = 0.78f)
                                },
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        )
                    }
                }
            }
        }

        // Row 2: Bundled print-friendly font chips (+ optional AMS spool color dots for Emboss).
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            TextFont.BUNDLED.forEach { font ->
                val selected = active.fontId == font.id
                Box(
                    modifier =
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (selected) Color.White else Color.White.copy(alpha = 0.10f))
                            .clickable { onUpdateStamp(active.id) { it.copy(fontId = font.id) } }
                            .padding(vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = font.label,
                        color = if (selected) Color(0xFF1A1C20) else Color.White.copy(alpha = 0.85f),
                        fontSize = 10.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }

        // Fit checks for the active stamp: past the edge, too steep a curve, engraving through
        // the wall, raised text facing the plate.
        warnings[active.id].orEmpty().forEach { warning ->
            TextFitWarningRow(warning)
        }

        // Row 3: Size & Depth compact sliders side-by-side.
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CompactSliderControl(
                label = stringResource(R.string.size),
                valueText = "${active.sizeMm.roundToInt()} mm",
                value = active.sizeMm,
                range = TextStamp.MIN_SIZE_MM..40f,
                modifier = Modifier.weight(1f),
                onChange = { v ->
                    onUpdateStamp(active.id) {
                        it.copy(sizeMm = (v * 2f).roundToInt() / 2f)
                    }
                },
            )
            CompactSliderControl(
                label = stringResource(R.string.depth),
                valueText = String.format(Locale.US, "%.1f mm", active.depthMm),
                value = active.depthMm,
                range = TextStamp.MIN_DEPTH_MM..4.0f,
                modifier = Modifier.weight(1f),
                onChange = { v ->
                    onUpdateStamp(active.id) {
                        it.copy(depthMm = (v * 5f).roundToInt() / 5f)
                    }
                },
            )
        }

        // Row 4: In-plane rotation + tangent nudge arrows (1 mm steps).
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CompactSliderControl(
                label = stringResource(R.string.angle),
                valueText = "${active.rotationDeg.roundToInt()}°",
                value = active.rotationDeg,
                range = -180f..180f,
                modifier = Modifier.weight(1f),
                onChange = { v ->
                    val snapped = (v / 5f).roundToInt() * 5f
                    onUpdateStamp(active.id) { it.copy(rotationDeg = snapped) }
                },
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                NudgeMiniButton(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.ui_nudge_left)) {
                    onUpdateStamp(active.id) { it.copy(shiftU = it.shiftU - 1f) }
                }
                NudgeMiniButton(Icons.Filled.ArrowUpward, stringResource(R.string.ui_nudge_up)) {
                    onUpdateStamp(active.id) { it.copy(shiftV = it.shiftV + 1f) }
                }
                NudgeMiniButton(Icons.Filled.ArrowDownward, stringResource(R.string.ui_nudge_down)) {
                    onUpdateStamp(active.id) { it.copy(shiftV = it.shiftV - 1f) }
                }
                NudgeMiniButton(Icons.AutoMirrored.Filled.ArrowForward, stringResource(R.string.ui_nudge_right)) {
                    onUpdateStamp(active.id) { it.copy(shiftU = it.shiftU + 1f) }
                }
            }
        }

        // Optional AMS color selector for raised Emboss text when multi-color spools are configured.
        if (!active.isEngrave && amsColorsHex.size > 1) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = stringResource(R.string.text_filament),
                    color = Color.White.copy(alpha = 0.72f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.width(2.dp))
                amsColorsHex.forEachIndexed { idx, hex ->
                    val slot = idx + 1
                    val selected = active.extruder == slot || (active.extruder == 0 && idx == 0)
                    val dotColor = parseHexColorOrDefault(hex)
                    Box(
                        modifier =
                            Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(dotColor)
                                .border(
                                    width = if (selected) 2.dp else 1.dp,
                                    color = if (selected) LanternGold else Color.White.copy(alpha = 0.35f),
                                    shape = CircleShape,
                                ).clickable {
                                    onUpdateStamp(active.id) { it.copy(extruder = slot) }
                                },
                    )
                }
            }
        }
    }
}

@Composable
private fun TextFitWarningRow(warning: TextFitWarning) {
    val tint = if (warning.blocking) Color(0xFFFF7043) else LanternGold
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(tint.copy(alpha = 0.14f))
                .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = Icons.Filled.Warning,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = warning.message,
            color = Color.White.copy(alpha = 0.9f),
            fontSize = 11.sp,
            lineHeight = 14.sp,
        )
    }
}

@Composable
private fun CompactSliderControl(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
    onChange: (Float) -> Unit,
) {
    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                color = Color.White.copy(alpha = 0.72f),
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = valueText,
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            colors =
                SliderDefaults.colors(
                    thumbColor = LanternGold,
                    activeTrackColor = LanternGold,
                    inactiveTrackColor = Color.White.copy(alpha = 0.18f),
                ),
            modifier = Modifier.fillMaxWidth().height(24.dp),
        )
    }
}

@Composable
private fun NudgeMiniButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
) {
    Box(
        modifier =
            Modifier
                .size(30.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color.White.copy(alpha = 0.12f))
                .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = Color.White,
            modifier = Modifier.size(16.dp),
        )
    }
}

private fun parseHexColorOrDefault(hex: String): Color =
    try {
        val clean = hex.trim().removePrefix("#")
        val rgb = clean.take(6).toLong(16)
        Color(0xFF000000L or rgb)
    } catch (_: Exception) {
        Color(0xFF90A4AE)
    }
