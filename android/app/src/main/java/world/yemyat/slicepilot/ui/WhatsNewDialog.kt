package world.yemyat.slicepilot.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Straighten
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import world.yemyat.slicepilot.ui.theme.LanternGold
import world.yemyat.slicepilot.ui.theme.Radius
import world.yemyat.slicepilot.update.WhatsNewEntry
import world.yemyat.slicepilot.update.WhatsNewIcon
import world.yemyat.slicepilot.update.WhatsNewPresentation
import androidx.compose.ui.res.stringResource
import world.yemyat.slicepilot.R

private const val DISCORD_INVITE_URL = "https://discord.gg/CszyhdSh3a"
private val DiscordBlurple = Color(0xFF5865F2)

@Composable
fun WhatsNewDialog(
    presentation: WhatsNewPresentation,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    val versionPill =
        if (presentation.previousVersionName != null) {
            "v${presentation.previousVersionName} \u2192 v${presentation.currentVersionName}"
        } else {
            "v${presentation.currentVersionName}"
        }
    val subtitle =
        if (presentation.isRecentHighlightsFallback) {
            stringResource(R.string.ui_recent_highlights)
        } else if (presentation.entries.size == 1) {
            stringResource(R.string.ui_new_in_this_update)
        } else {
            stringResource(R.string.ui_everything_added_since)
        }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
            shape = RoundedCornerShape(24.dp),
            color = scheme.surface,
            tonalElevation = 6.dp,
            border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.55f)),
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(13.dp))
                                .background(
                                    Brush.linearGradient(listOf(scheme.primary, LanternGold)),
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
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.what_s_new),
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = scheme.onSurface,
                            )
                            Surface(
                                color = LanternGold.copy(alpha = 0.22f),
                                shape = RoundedCornerShape(6.dp),
                                border = BorderStroke(1.dp, LanternGold.copy(alpha = 0.55f)),
                            ) {
                                Text(
                                    text = versionPill,
                                    color = scheme.onSurface,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                }

                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .heightIn(max = 360.dp)
                            .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    presentation.entries.forEachIndexed { index, entry ->
                        WhatsNewFeatureCard(
                            entry = entry,
                            featured = index == 0,
                        )
                    }
                }

                WhatsNewDiscordCard(
                    onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(DISCORD_INVITE_URL)),
                            )
                        }
                    },
                )

                Button(
                    onClick = onDismiss,
                    shape = RoundedCornerShape(Radius.md),
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = scheme.primary,
                            contentColor = scheme.onPrimary,
                        ),
                    contentPadding = PaddingValues(vertical = 13.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.got_it),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

@Composable
private fun WhatsNewDiscordCard(onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        color = DiscordBlurple.copy(alpha = 0.12f),
        shape = RoundedCornerShape(Radius.md),
        border = BorderStroke(1.dp, DiscordBlurple.copy(alpha = 0.32f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier =
                    Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(DiscordBlurple.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.Forum,
                    contentDescription = null,
                    tint = DiscordBlurple,
                    modifier = Modifier.size(18.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Text(
                    text = stringResource(R.string.join_our_discord),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = scheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.share_feedback_and_feature_ideas),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                contentDescription = stringResource(R.string.open_discord_invite),
                tint = DiscordBlurple,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun WhatsNewFeatureCard(
    entry: WhatsNewEntry,
    featured: Boolean,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        color =
            if (featured) {
                scheme.primaryContainer.copy(alpha = 0.45f)
            } else {
                scheme.surfaceVariant.copy(alpha = 0.45f)
            },
        shape = RoundedCornerShape(Radius.md),
        border =
            BorderStroke(
                width = 1.dp,
                color =
                    if (featured) {
                        scheme.primary.copy(alpha = 0.35f)
                    } else {
                        scheme.outlineVariant.copy(alpha = 0.45f)
                    },
            ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier =
                    Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(
                            if (featured) {
                                scheme.primary.copy(alpha = 0.16f)
                            } else {
                                scheme.onSurface.copy(alpha = 0.08f)
                            },
                        ).border(
                            width = if (featured) 1.dp else 0.dp,
                            color = if (featured) scheme.primary.copy(alpha = 0.35f) else Color.Transparent,
                            shape = CircleShape,
                        ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = entry.icon.toVector(),
                    contentDescription = null,
                    tint = if (featured) scheme.primary else scheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = entry.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = scheme.onSurface,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Surface(
                        color =
                            if (entry.badge != null) {
                                LanternGold.copy(alpha = 0.24f)
                            } else {
                                scheme.onSurface.copy(alpha = 0.08f)
                            },
                        shape = RoundedCornerShape(4.dp),
                    ) {
                        Text(
                            text = entry.badge ?: entry.versionLabel,
                            color = scheme.onSurface,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.ExtraBold,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp),
                        )
                    }
                }
                Text(
                    text = entry.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    lineHeight = 17.sp,
                )
            }
        }
    }
}

private fun WhatsNewIcon.toVector(): ImageVector =
    when (this) {
        WhatsNewIcon.TEXT_ENGRAVE -> Icons.Filled.TextFields
        WhatsNewIcon.GCODE_PREVIEW -> Icons.Filled.Layers
        WhatsNewIcon.SAFETY_CHECK -> Icons.Filled.VerifiedUser
        WhatsNewIcon.MULTI_PLATE -> Icons.Filled.GridView
        WhatsNewIcon.AUTO_ORIENT_PRESETS -> Icons.Filled.Tune
        WhatsNewIcon.MODEL_RESIZE -> Icons.Filled.AspectRatio
        WhatsNewIcon.BED_LEVELING -> Icons.Filled.Straighten
        WhatsNewIcon.PRINTABLES_SIGN_IN -> Icons.Filled.CloudDownload
        WhatsNewIcon.SLICE_WITHOUT_PRINTER -> Icons.Filled.ContentCut
        WhatsNewIcon.FLUSH_COLOURS -> Icons.Filled.Palette
        WhatsNewIcon.MULTI_PRINTER_LAN -> Icons.Filled.Wifi
        WhatsNewIcon.MULTI_VENDOR_PROFILES -> Icons.Filled.Print
        WhatsNewIcon.LIVE_TEMP_SPEED -> Icons.Filled.Speed
        WhatsNewIcon.CAMERA_AND_SIGNIN -> Icons.Filled.Videocam
        WhatsNewIcon.BAMBU_CLOUD -> Icons.Filled.CloudUpload
        WhatsNewIcon.LAN_UPLOAD_PROGRESS -> Icons.Filled.Upload
        WhatsNewIcon.FILAMENT_PROFILE -> Icons.Filled.Tune
        WhatsNewIcon.PARAMETRIC_CUSTOMIZER -> Icons.Filled.AutoAwesome
    }
