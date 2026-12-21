package world.yemyat.slicepilot.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import world.yemyat.slicepilot.tracking.EventNotifier
import world.yemyat.slicepilot.ui.theme.LanternGold
import world.yemyat.slicepilot.ui.theme.Radius
import androidx.compose.ui.res.stringResource
import world.yemyat.slicepilot.R

/**
 * Custom SlicePilot Pro paywall sheet.
 *
 * Currently presented in Early Access mode: users get 3D Text Engraving & Embossing unlocked for
 * free with one tap (zero credit card or account required), while establishing the Pro tier and
 * logging real upgrade intent ahead of live RevenueCat subscription plans.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProPaywallSheet(
    trigger: String,
    fromSliceGate: Boolean,
    stampCount: Int,
    onUnlockFreeEarlyAccess: () -> Unit,
    onSliceWithoutText: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    LaunchedEffect(trigger, stampCount) {
        EventNotifier.trackEvent(
            "pro_paywall_shown",
            mapOf(
                "trigger" to trigger,
                "from_slice_gate" to fromSliceGate.toString(),
                "stamp_count" to stampCount.toString(),
            ),
        )
    }

    ModalBottomSheet(
        onDismissRequest = {
            EventNotifier.trackEvent(
                "pro_paywall_dismissed",
                mapOf("trigger" to trigger, "removed_text" to "false"),
            )
            onDismiss()
        },
        sheetState = sheetState,
        containerColor = scheme.surface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Header badge + title
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(42.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                Brush.linearGradient(
                                    listOf(scheme.primary, LanternGold),
                                ),
                            ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.AutoAwesome,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "SlicePilot Pro",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = scheme.onSurface,
                        )
                        Surface(
                            color = LanternGold.copy(alpha = 0.20f),
                            shape = RoundedCornerShape(6.dp),
                            border = BorderStroke(1.dp, LanternGold.copy(alpha = 0.55f)),
                        ) {
                            Text(
                                text = stringResource(R.string.early_access),
                                color = scheme.onSurface,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = 0.6.sp,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                    Text(
                        text = stringResource(R.string.modify_and_personalize_3d_models_right_on_your_p),
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }

            // Feature highlights
            Surface(
                color = scheme.surfaceVariant.copy(alpha = 0.45f),
                shape = RoundedCornerShape(Radius.md),
                border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.55f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ProFeatureRow(
                        icon = Icons.Filled.TextFields,
                        title = stringResource(R.string.str_3d_text_engraving_and_embossing),
                        subtitle = stringResource(R.string.carve_or_raise_custom_text_on_any_face_with_bund),
                        badge = stringResource(R.string.ui_available_now),
                        highlight = true,
                    )
                    ProFeatureRow(
                        icon = Icons.Filled.Draw,
                        title = stringResource(R.string.svg_logo_and_icon_stamping),
                        subtitle = stringResource(R.string.stamp_icons_and_custom_svg_logos_directly_onto_k),
                        badge = stringResource(R.string.ui_coming_soon),
                        highlight = false,
                    )
                    ProFeatureRow(
                        icon = Icons.Filled.ContentCut,
                        title = stringResource(R.string.smart_cutouts_and_model_splitting),
                        subtitle = stringResource(R.string.punch_exact_magnet_screw_holes_and_split_oversiz),
                        badge = stringResource(R.string.ui_coming_soon),
                        highlight = false,
                    )
                }
            }

            // Transparent Early Access offer card
            Surface(
                color = scheme.primaryContainer.copy(alpha = 0.55f),
                shape = RoundedCornerShape(Radius.md),
                border = BorderStroke(1.dp, scheme.primary.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.CheckCircle,
                        contentDescription = null,
                        tint = scheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.free_during_early_access),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = scheme.onSurface,
                        )
                        Text(
                            text = stringResource(R.string.pro_subscriptions_are_coming_later_unlock_3d_tex),
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // Primary CTA
            Button(
                onClick = onUnlockFreeEarlyAccess,
                shape = RoundedCornerShape(Radius.md),
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = scheme.primary,
                        contentColor = scheme.onPrimary,
                    ),
                contentPadding = PaddingValues(vertical = 14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.Filled.AutoAwesome,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(if (fromSliceGate) R.string.ui_unlock_free_early_access_and_slice else R.string.ui_unlock_free_early_access),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                )
            }

            // Secondary escape hatch when gated at Slice time
            if (fromSliceGate && onSliceWithoutText != null) {
                TextButton(
                    onClick = {
                        EventNotifier.trackEvent(
                            "pro_paywall_dismissed",
                            mapOf("trigger" to trigger, "removed_text" to "true"),
                        )
                        onSliceWithoutText()
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.remove_text_and_slice_without_pro),
                        color = scheme.onSurfaceVariant,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            } else {
                Spacer(Modifier.height(2.dp))
            }
        }
    }
}

@Composable
private fun ProFeatureRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    badge: String,
    highlight: Boolean,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier =
                Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(
                        if (highlight) {
                            scheme.primary.copy(alpha = 0.16f)
                        } else {
                            scheme.onSurface.copy(alpha = 0.08f)
                        },
                    ).border(
                        width = if (highlight) 1.dp else 0.dp,
                        color = if (highlight) scheme.primary.copy(alpha = 0.35f) else Color.Transparent,
                        shape = CircleShape,
                    ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (highlight) scheme.primary else scheme.onSurfaceVariant,
                modifier = Modifier.size(17.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.onSurface,
                )
                Surface(
                    color =
                        if (highlight) {
                            scheme.primary.copy(alpha = 0.14f)
                        } else {
                            scheme.onSurface.copy(alpha = 0.08f)
                        },
                    shape = RoundedCornerShape(4.dp),
                ) {
                    Text(
                        text = badge,
                        color = if (highlight) scheme.primary else scheme.onSurfaceVariant,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                lineHeight = 16.sp,
            )
        }
    }
}
