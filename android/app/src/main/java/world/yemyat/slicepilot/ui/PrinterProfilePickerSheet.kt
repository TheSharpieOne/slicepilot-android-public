package world.yemyat.slicepilot.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import world.yemyat.slicepilot.ui.theme.BrandSectionLabel
import world.yemyat.slicepilot.ui.theme.Radius
import world.yemyat.slicepilot.ui.theme.Space
import androidx.compose.ui.res.stringResource
import world.yemyat.slicepilot.R

/**
 * Field styled like [world.yemyat.slicepilot.ui.theme.DropdownRow] that opens a searchable
 * [PrinterProfilePickerSheet] so users can switch cleanly across all bundled multi-vendor
 * slicer profiles (Snapmaker, Bambu Lab, Creality, Prusa, FlashForge, Anycubic, Elegoo,
 * Voron, Qidi, Generic Klipper/Marlin) without lag or being locked to a single vendor.
 */
@Composable
fun PrinterProfileSelectorRow(
    label: String,
    selected: String?,
    recommended: List<String>,
    allProfiles: List<String>,
    enabled: Boolean = true,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        BrandSectionLabel(label)
        Box(modifier = Modifier.fillMaxWidth()) {
            OutlinedTextField(
                value = selected ?: stringResource(R.string.ui_not_set),
                onValueChange = {},
                readOnly = true,
                enabled = enabled,
                maxLines = 2,
                trailingIcon = {
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.ui_choose_named, label),
                    )
                },
                shape = RoundedCornerShape(Radius.md),
                modifier = Modifier.fillMaxWidth(),
            )
            if (enabled) {
                Box(
                    modifier =
                        Modifier
                            .matchParentSize()
                            .clickable { open = true },
                )
            }
        }
    }

    if (open) {
        PrinterProfilePickerSheet(
            selected = selected,
            recommended = recommended,
            allProfiles = allProfiles,
            onSelect = {
                onSelect(it)
                open = false
            },
            onDismiss = { open = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrinterProfilePickerSheet(
    selected: String?,
    recommended: List<String>,
    allProfiles: List<String>,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var query by remember { mutableStateOf("") }
    val trimmed = query.trim()

    val recommendedSet = remember(recommended) { recommended.toSet() }
    val filteredRecommended =
        remember(recommended, trimmed) {
            if (trimmed.isEmpty()) {
                recommended
            } else {
                recommended.filter { matchesQuery(it, trimmed) }
            }
        }
    val filteredOther =
        remember(allProfiles, recommendedSet, trimmed) {
            val base =
                if (trimmed.isEmpty()) {
                    allProfiles.filterNot { it in recommendedSet }
                } else {
                    allProfiles.filter { it !in recommendedSet && matchesQuery(it, trimmed) }
                }
            base
        }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = scheme.surface,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp),
        ) {
            Text(
                stringResource(R.string.slicer_printer_profile),
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
                color = scheme.onSurface,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.choose_the_machine_and_nozzle_profile_used_when),
                fontSize = 13.sp,
                color = scheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(stringResource(R.string.search_snapmaker_bambu_creality_klipper)) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon =
                    if (query.isNotEmpty()) {
                        {
                            IconButton(onClick = { query = "" }) {
                                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.clear_search))
                            }
                        }
                    } else {
                        null
                    },
                singleLine = true,
                shape = RoundedCornerShape(Radius.md),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            LazyColumn(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 180.dp, max = 440.dp),
            ) {
                if (filteredRecommended.isNotEmpty() && filteredRecommended.size < allProfiles.size) {
                    item(key = "hdr_recommended") {
                        BrandSectionLabel(
                            stringResource(R.string.for_this_printer),
                            modifier = Modifier.padding(vertical = 6.dp),
                        )
                    }
                    items(filteredRecommended, key = { "rec:$it" }) { profile ->
                        ProfilePickerRow(
                            profile = profile,
                            selected = profile == selected,
                            onClick = { onSelect(profile) },
                        )
                    }
                    if (filteredOther.isNotEmpty()) {
                        item(key = "hdr_other") {
                            Spacer(Modifier.height(10.dp))
                            BrandSectionLabel(
                                stringResource(R.string.all_profiles),
                                modifier = Modifier.padding(vertical = 6.dp),
                            )
                        }
                    }
                }
                val rest =
                    if (filteredRecommended.size == allProfiles.size) {
                        filteredRecommended
                    } else {
                        filteredOther
                    }
                items(rest, key = { "all:$it" }) { profile ->
                    ProfilePickerRow(
                        profile = profile,
                        selected = profile == selected,
                        onClick = { onSelect(profile) },
                    )
                }
                if (filteredRecommended.isEmpty() && filteredOther.isEmpty()) {
                    item(key = "empty") {
                        Text(
                            stringResource(R.string.ui_no_profiles_matching, trimmed),
                            fontSize = 14.sp,
                            color = scheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 24.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun ProfilePickerRow(
    profile: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onClick)
                    .padding(vertical = 12.dp, horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = profile,
                fontSize = 14.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) scheme.primary else scheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (selected) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = stringResource(R.string.selected),
                    tint = scheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.45f))
    }
}

private fun matchesQuery(
    profile: String,
    query: String,
): Boolean {
    val tokens = query.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
    val hay = profile.lowercase()
    return tokens.all { hay.contains(it) }
}
