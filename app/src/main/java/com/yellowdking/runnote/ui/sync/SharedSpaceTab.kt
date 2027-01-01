package com.yellowdking.runnote.ui.sync

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.yellowdking.runnote.sync.IncomingSpaceInvite
import com.yellowdking.runnote.sync.PairedDevice
import com.yellowdking.runnote.sync.SharedSpaceRecord
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SharedSpaceTabContent(
    spaces: List<SharedSpaceRecord>,
    invites: List<IncomingSpaceInvite>,
    devices: List<PairedDevice>,
    localDeviceId: String = "",
    busy: Boolean,
    autoOpenCreate: Boolean = false,
    onOpenBatchAdd: ((SharedSpaceRecord) -> Unit)? = null,
    onCreateSpace: (name: String, deviceIds: List<String>) -> Unit,
    onRespondInvite: (spaceId: String, accept: Boolean) -> Unit,
    onInviteDevices: (spaceId: String, deviceIds: List<String>) -> Unit,
    onRemoveMember: (spaceId: String, memberDeviceId: String) -> Unit,
    onReconcileSpace: (spaceId: String) -> Unit,
    onLeaveSpace: (spaceId: String) -> Unit,
) {
    val colors = RunNoteTheme.colors
    var createOpen by remember(autoOpenCreate) { mutableStateOf(autoOpenCreate) }
    var nameDraft by remember { mutableStateOf("") }
    var selectedCreateDevs by remember { mutableStateOf<Set<String>>(emptySet()) }
    var inviteTargetSpaceId by remember { mutableStateOf<String?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (invites.isNotEmpty()) {
            Text("空间邀请", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
            invites.forEach { inv ->
                Surface(
                    shape = RoundedCornerShape(RunNoteRadii.card),
                    color = colors.bgInset,
                    border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(inv.name, style = MaterialTheme.typography.bodyLarge, color = colors.textPrimary)
                            Text("来自 ${inv.fromLabel}", style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            TextButton(
                                onClick = { onRespondInvite(inv.spaceId, false) },
                                enabled = !busy,
                            ) {
                                Text("拒绝", color = colors.textSecondary)
                            }
                            Button(
                                onClick = { onRespondInvite(inv.spaceId, true) },
                                enabled = !busy,
                                shape = RoundedCornerShape(RunNoteRadii.pill),
                                colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                            ) {
                                Text("同意")
                            }
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            Button(
                onClick = {
                    createOpen = !createOpen
                    inviteTargetSpaceId = null
                },
                enabled = !busy,
                shape = RoundedCornerShape(RunNoteRadii.pill),
                colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("新建空间")
            }
        }

        if (createOpen) {
            Surface(
                shape = RoundedCornerShape(RunNoteRadii.card),
                color = colors.bgInset,
                border = BorderStroke(1.dp, colors.borderSubtle),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        value = nameDraft,
                        onValueChange = { if (it.length <= 48) nameDraft = it },
                        placeholder = { Text("空间名称", color = colors.textMuted) },
                        singleLine = true,
                        shape = RoundedCornerShape(RunNoteRadii.sm),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (devices.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            devices.forEach { dev ->
                                val id = dev.deviceId.lowercase()
                                val sel = id in selectedCreateDevs
                                FilterChip(
                                    selected = sel,
                                    onClick = {
                                        selectedCreateDevs = if (sel) selectedCreateDevs - id else selectedCreateDevs + id
                                    },
                                    label = { Text(dev.label) },
                                )
                            }
                        }
                    } else {
                        Text("暂无已配对设备，可先创建后邀请", style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(onClick = { createOpen = false }) {
                            Text("取消", color = colors.textSecondary)
                        }
                        Spacer(Modifier.width(6.dp))
                        Button(
                            onClick = {
                                val clean = nameDraft.trim()
                                if (clean.isNotEmpty()) {
                                    onCreateSpace(clean, selectedCreateDevs.toList())
                                    nameDraft = ""
                                    selectedCreateDevs = emptySet()
                                    createOpen = false
                                }
                            },
                            enabled = !busy && nameDraft.isNotBlank(),
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                        ) {
                            Text("创建")
                        }
                    }
                }
            }
        }

        if (spaces.isEmpty()) {
            Text(
                text = "暂无共享空间",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textMuted,
                modifier = Modifier.padding(vertical = 12.dp).align(Alignment.CenterHorizontally),
            )
        } else {
            val cleanLocalId = localDeviceId.trim().lowercase()
            spaces.forEach { sp ->
                val ownerId = sp.ownerDeviceId.trim().lowercase()
                val isOwner = ownerId.isEmpty() || cleanLocalId.isEmpty() || ownerId == cleanLocalId
                val ownerLabel = if (isOwner) {
                    ""
                } else {
                    devices.firstOrNull { it.deviceId.equals(ownerId, ignoreCase = true) }?.label
                        ?: sp.members[ownerId]?.label
                        ?: "已配对设备"
                }
                val memberIds = sp.members.keys.map { it.lowercase() }.toSet()
                val availDevs = if (isOwner) devices.filter { it.deviceId.lowercase() !in memberIds } else emptyList()
                Surface(
                    shape = RoundedCornerShape(RunNoteRadii.card),
                    color = colors.bgInset,
                    border = BorderStroke(1.dp, colors.borderSubtle),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Rounded.Groups, contentDescription = null, tint = colors.accent, modifier = Modifier.size(16.dp))
                                Text(sp.name, style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (onOpenBatchAdd != null) {
                                    TextButton(
                                        onClick = { onOpenBatchAdd(sp) },
                                        enabled = !busy,
                                    ) {
                                        Text("共享笔记", color = colors.accent)
                                    }
                                }
                                if (isOwner && availDevs.isNotEmpty()) {
                                    TextButton(
                                        onClick = {
                                            inviteTargetSpaceId = if (inviteTargetSpaceId == sp.id) null else sp.id
                                            createOpen = false
                                        },
                                        enabled = !busy,
                                    ) {
                                        Text("邀请", color = colors.accent)
                                    }
                                }
                                TextButton(
                                    onClick = { onReconcileSpace(sp.id) },
                                    enabled = !busy,
                                ) {
                                    Text("同步", color = colors.textSecondary)
                                }
                                TextButton(
                                    onClick = { onLeaveSpace(sp.id) },
                                    enabled = !busy,
                                ) {
                                    Text(if (isOwner) "解散" else "退出", color = colors.danger)
                                }
                            }
                        }

                        if (!isOwner) {
                            Text("由 $ownerLabel 创建", style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
                        } else if (sp.members.isEmpty()) {
                            Text("仅本机", style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
                        } else {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                sp.members.values.forEach { m ->
                                    val st = if (m.status == "active") "已加入" else "待同意"
                                    Surface(
                                        shape = RoundedCornerShape(RunNoteRadii.pill),
                                        color = colors.bgSurface,
                                        border = BorderStroke(1.dp, colors.borderSubtle),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = "${m.label} · $st",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colors.textSecondary,
                                            )
                                            IconButton(
                                                onClick = { onRemoveMember(sp.id, m.deviceId) },
                                                enabled = !busy,
                                                modifier = Modifier.size(22.dp),
                                            ) {
                                                Icon(
                                                    Icons.Rounded.Close,
                                                    contentDescription = "移除",
                                                    tint = colors.textMuted,
                                                    modifier = Modifier.size(13.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (isOwner && inviteTargetSpaceId == sp.id && availDevs.isNotEmpty()) {
                            Spacer(Modifier.height(2.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                availDevs.forEach { dev ->
                                    OutlinedButton(
                                        onClick = {
                                            inviteTargetSpaceId = null
                                            onInviteDevices(sp.id, listOf(dev.deviceId))
                                        },
                                        enabled = !busy,
                                        shape = RoundedCornerShape(RunNoteRadii.pill),
                                    ) {
                                        Text("+ ${dev.label}", color = colors.accent)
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
