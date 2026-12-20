package world.yemyat.slicepilot.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import world.yemyat.slicepilot.ui.theme.BrandButton
import world.yemyat.slicepilot.ui.theme.BrandCard
import world.yemyat.slicepilot.ui.theme.ButtonRole
import world.yemyat.slicepilot.ui.theme.Space
import androidx.compose.ui.res.stringResource
import world.yemyat.slicepilot.R

/** One answer on the first-run question: the stored key and the label shown for it. */
data class OwnedPrinterOption(val key: String, val label: String)

/**
 * First launch, no printer connected: one tap on which printer the user owns. Nearly half of
 * new installs never connected a printer, and nothing said whether they own an Elegoo at all
 * or found the app looking for another brand. The answer also picks the profile that
 * "Just slice it" starts from.
 */
@Composable
fun OwnedPrinterDialog(
    options: List<OwnedPrinterOption>,
    onAnswer: (String) -> Unit,
    onSkip: () -> Unit,
) {
    Dialog(onDismissRequest = onSkip) {
        BrandCard(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = Space.lg,
            background = MaterialTheme.colorScheme.surface,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                Text(
                    stringResource(R.string.which_printer_do_you_have),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(Space.xs))
                Text(
                    stringResource(R.string.we_ll_set_slicing_up_for_it_you_can_connect_it_a),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(Space.md))
                Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    options.forEachIndexed { i, opt ->
                        BrandButton(
                            text = opt.label,
                            onClick = { onAnswer(opt.key) },
                            modifier = Modifier.fillMaxWidth(),
                            height = 48.dp,
                            role = if (i == 0) ButtonRole.Primary else ButtonRole.Secondary,
                        )
                    }
                }
                TextButton(onClick = onSkip) {
                    Text(stringResource(R.string.skip), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
