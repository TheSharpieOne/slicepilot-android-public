package world.yemyat.slicepilot.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import world.yemyat.slicepilot.ui.theme.Radius
import world.yemyat.slicepilot.ui.theme.Space
import world.yemyat.slicepilot.ui.theme.filamentColor
import androidx.compose.ui.res.stringResource
import world.yemyat.slicepilot.R

/**
 * Per-pair flush volume editor: the n x n matrix for the colours the next slice swaps between,
 * row = the colour being purged out, column = the colour coming in. Each cell shows the volume the
 * engine computes (the defaults come from `nativeComputeFlushMatrix`, the same code the slice runs)
 * until the user overrides it; overrides are stored per colour pair in [SliceConfig.flushPairs].
 */
@Composable
fun FlushMatrixDialog(
    vm: AppViewModel,
    swapSet: FlushSwapSet,
    onDismiss: () -> Unit,
) {
    val config by vm.config.collectAsStateWithLifecycle()
    var computed by remember(swapSet) { mutableStateOf<List<List<Int>>?>(null) }
    var failed by remember(swapSet) { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    LaunchedEffect(swapSet) {
        computed = vm.computedFlushMatrix(swapSet)
        failed = computed == null
    }
    val colours = swapSet.colours
    val pairKey = { r: Int, c: Int -> flushPairKey(colours[r], colours[c]) }
    val editedHere =
        colours.indices.sumOf { r -> colours.indices.count { c -> r != c && pairKey(r, c)?.let(config.flushPairs::containsKey) == true } }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.flushing_volumes)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                Text(
                    stringResource(R.string.mm3_purged_when_changing_from_a_row_colour_to_a) +
                        (config.flushMultiplier?.let { " " + stringResource(R.string.ui_flush_multiplier_applies, multiplierLabel(it)) } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                when {
                    failed -> Text(stringResource(R.string.couldn_t_compute_the_volumes_for_these_filaments), color = MaterialTheme.colorScheme.error)
                    computed == null ->
                        Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    else ->
                        MatrixGrid(
                            colours = colours,
                            valueAt = { r, c -> pairKey(r, c)?.let(config.flushPairs::get) ?: computed!![r][c] },
                            editedAt = { r, c -> pairKey(r, c)?.let(config.flushPairs::containsKey) == true },
                            onCellClick = { r, c -> editing = r to c },
                        )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.done)) } },
        dismissButton = {
            if (editedHere > 0) {
                TextButton(onClick = {
                    for (r in colours.indices) for (c in colours.indices) if (r != c) vm.setFlushPair(colours[r], colours[c], null)
                }) { Text(stringResource(R.string.reset_all)) }
            }
        },
    )

    val cell = editing
    val auto = computed
    if (cell != null && auto != null) {
        val (r, c) = cell
        FlushCellDialog(
            fromHex = colours[r],
            fromTool = r + 1,
            toHex = colours[c],
            toTool = c + 1,
            computed = auto[r][c],
            current = pairKey(r, c)?.let(config.flushPairs::get),
            onSave = {
                vm.setFlushPair(colours[r], colours[c], it)
                editing = null
            },
            onDismiss = { editing = null },
        )
    }
}

@Composable
private fun MatrixGrid(
    colours: List<String>,
    valueAt: (Int, Int) -> Int,
    editedAt: (Int, Int) -> Boolean,
    onCellClick: (Int, Int) -> Unit,
) {
    val cellWidth = 58.dp
    val cellHeight = 44.dp
    Column(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.from_down_to_to),
                modifier = Modifier.width(cellWidth),
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            colours.forEachIndexed { i, hex ->
                Box(Modifier.width(cellWidth), contentAlignment = Alignment.Center) { Swatch(hex, i + 1) }
            }
        }
        colours.indices.forEach { r ->
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(cellWidth), contentAlignment = Alignment.Center) { Swatch(colours[r], r + 1) }
                colours.indices.forEach { c ->
                    val diagonal = r == c
                    val edited = !diagonal && editedAt(r, c)
                    Box(
                        modifier =
                            Modifier
                                .size(cellWidth, cellHeight)
                                .clip(RoundedCornerShape(Radius.sm))
                                .background(
                                    when {
                                        diagonal -> Color.Transparent
                                        edited -> MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                                        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                                    },
                                ).then(if (diagonal) Modifier else Modifier.clickable { onCellClick(r, c) }),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            if (diagonal) "–" else valueAt(r, c).toString(),
                            fontSize = 13.sp,
                            fontWeight = if (edited) FontWeight.Bold else FontWeight.Medium,
                            color =
                                when {
                                    diagonal -> MaterialTheme.colorScheme.onSurfaceVariant
                                    edited -> MaterialTheme.colorScheme.primary
                                    else -> MaterialTheme.colorScheme.onSurface
                                },
                        )
                    }
                }
            }
        }
    }
}

/** A spool chip: its colour, numbered like the tool (T1, T2, ...) the rest of the app shows. */
@Composable
private fun Swatch(
    hex: String,
    number: Int,
) {
    val fill = filamentColor(hex) ?: MaterialTheme.colorScheme.outline
    Box(
        modifier =
            Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(fill)
                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            number.toString(),
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            color = if (fill.luminance() > 0.5f) Color.Black else Color.White,
        )
    }
}

@Composable
private fun FlushCellDialog(
    fromHex: String,
    fromTool: Int,
    toHex: String,
    toTool: Int,
    computed: Int,
    current: Int?,
    onSave: (Int?) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf((current ?: computed).toString()) }
    val value = text.toIntOrNull()
    val valid = value != null && value in 0..MAX_FLUSH_VOLUME
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                Swatch(fromHex, fromTool)
                Text("→")
                Swatch(toHex, toTool)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { v -> text = v.filter(Char::isDigit).take(5) },
                    label = { Text(stringResource(R.string.flush_volume)) },
                    suffix = { Text("mm³") },
                    singleLine = true,
                    isError = !valid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    stringResource(R.string.ui_computed_mm3, computed),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                // Typing the computed value back in is the same as "use computed".
                onClick = { onSave(value?.takeIf { it != computed }) },
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            Row {
                if (current != null) TextButton(onClick = { onSave(null) }) { Text(stringResource(R.string.use_computed)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        },
    )
}

/** "1.5×" for the dialog copy; mirrors the stepper label. */
private fun multiplierLabel(v: Float): String =
    if (Math.round(v * 100) % 10 == 0) String.format(java.util.Locale.US, "%.1f×", v) else String.format(java.util.Locale.US, "%.2f×", v)
