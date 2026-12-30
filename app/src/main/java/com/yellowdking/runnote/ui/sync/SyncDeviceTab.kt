package com.yellowdking.runnote.ui.sync

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.yellowdking.runnote.sync.PairedDevice
import com.yellowdking.runnote.ui.components.PillToggleGroup
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.synctool.crypto.Handshake

@Composable
internal fun SyncDeviceTabContent(
    devices: List<PairedDevice>,
    offerMode: Int,
    pairAcceptInput: String,
    busy: Boolean,
    onOfferModeChange: (Int) -> Unit,
    onGeneratePairOffer: () -> Unit,
    onPairAcceptInputChange: (String) -> Unit,
    onScanPairQr: () -> Unit,
    onSubmitPairAccept: () -> Unit,
    onPullFromDevice: (PairedDevice) -> Unit,
    onRevokeDevice: (PairedDevice) -> Unit,
) {
    val colors = RunNoteTheme.colors

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("发起配对", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
        PillToggleGroup(
            options = listOf("qr" to "二维码", "sas" to "8 位码"),
            selectedKey = if (offerMode == Handshake.MODE_COMMIT_SAS) "sas" else "qr",
            onSelect = { key ->
                onOfferModeChange(if (key == "sas") Handshake.MODE_COMMIT_SAS else Handshake.MODE_QR_OOB)
            },
        )
        Button(
            onClick = onGeneratePairOffer,
            enabled = !busy,
            shape = RoundedCornerShape(RunNoteRadii.pill),
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.accent,
                contentColor = colors.onAccent,
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (offerMode == Handshake.MODE_COMMIT_SAS) "生成 8 位配对码" else "生成配对二维码")
        }

        Spacer(Modifier.height(2.dp))
        Text("加入配对", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
        OutlinedTextField(
            value = pairAcceptInput,
            onValueChange = onPairAcceptInputChange,
            placeholder = { Text("粘贴配对链接、8 位配对码或扫码", color = colors.textMuted) },
            singleLine = true,
            trailingIcon = {
                IconButton(onClick = onScanPairQr) {
                    Icon(Icons.Rounded.QrCodeScanner, contentDescription = "扫码", tint = colors.accent)
                }
            },
            shape = RoundedCornerShape(RunNoteRadii.sm),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedButton(
            onClick = onSubmitPairAccept,
            enabled = !busy && pairAcceptInput.isNotBlank(),
            shape = RoundedCornerShape(RunNoteRadii.pill),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("加入配对", color = colors.textPrimary)
        }

        if (devices.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text("已配对设备", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
            devices.forEach { dev ->
                Surface(
                    shape = RoundedCornerShape(RunNoteRadii.card),
                    color = colors.bgInset,
                    border = BorderStroke(1.dp, colors.borderSubtle),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(dev.label, style = MaterialTheme.typography.bodyLarge, color = colors.textPrimary)
                            if (dev.platform.isNotBlank()) {
                                Text(dev.platform, style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                onClick = { onPullFromDevice(dev) },
                                enabled = !busy,
                            ) {
                                Text("获取", color = colors.accent)
                            }
                            IconButton(
                                onClick = { onRevokeDevice(dev) },
                                enabled = !busy,
                            ) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "移除", tint = colors.danger)
                            }
                        }
                    }
                }
            }
        }
    }
}
