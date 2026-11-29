package com.yellowdking.runnote.ui.editors

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.Notebook
import com.yellowdking.runnote.data.OcrClient
import com.yellowdking.runnote.data.OcrConfig
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.htmlToMarkdown
import com.yellowdking.runnote.data.markdownToHtml
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

private data class TextEmbedItem(
    val assetId: String,
    val mime: String,
    val name: String,
)

@Composable
fun TextNoteEditor(
    note: Note,
    notebooks: List<Notebook>,
    ocrConfig: OcrConfig,
    vault: VaultManager,
    onBack: () -> Unit,
    onShare: () -> Unit,
    onSaveNote: (Note) -> Unit,
    onDeleteNote: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var title by remember(note.id) { mutableStateOf(note.title) }
    var body by remember(note.id) {
        val md = note.content["markdown"]?.jsonPrimitive?.contentOrNull
        val html = note.content["html"]?.jsonPrimitive?.contentOrNull.orEmpty()
        mutableStateOf(if (!md.isNullOrBlank()) md else htmlToMarkdown(html))
    }
    var embeds by remember(note.id) {
        mutableStateOf(parseEmbeds(note.content))
    }
    var currentMetaNote by remember(note.id) { mutableStateOf(note) }
    var saveStatus by remember { mutableStateOf("") }
    var ocrBusyId by remember { mutableStateOf<String?>(null) }

    fun buildUpdatedNote(
        newTitle: String = title,
        newBody: String = body,
        newEmbeds: List<TextEmbedItem> = embeds,
        base: Note = currentMetaNote,
    ): Note {
        val newContent = buildJsonObject {
            put("html", markdownToHtml(newBody))
            put("markdown", newBody)
            put("embeds", buildJsonArray {
                newEmbeds.forEach { item ->
                    add(buildJsonObject {
                        put("assetId", item.assetId)
                        put("mime", item.mime)
                        put("name", item.name)
                    })
                }
            })
        }
        return base.copy(title = newTitle, content = newContent)
    }

    fun commitSave(updated: Note) {
        currentMetaNote = updated
        onSaveNote(updated)
        saveStatus = "已保存"
    }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val mime = context.contentResolver.getType(uri) ?: "image/png"
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: error("无法读取图片")
                    val (assetId, resolvedMime) = vault.saveAsset(bytes, mime)
                    TextEmbedItem(assetId = assetId, mime = resolvedMime, name = "image")
                }
            }
            result.onSuccess { item ->
                val nextEmbeds = embeds + item
                embeds = nextEmbeds
                commitSave(buildUpdatedNote(newEmbeds = nextEmbeds))
            }.onFailure { err ->
                snackbarHostState.showSnackbar(err.message ?: "添加图片失败")
            }
        }
    }

    fun runOcrForAsset(assetId: String) {
        if (!ocrConfig.configured) {
            scope.launch { snackbarHostState.showSnackbar("请先在设置中填写 OCR 服务地址") }
            return
        }
        if (ocrBusyId != null) return
        ocrBusyId = assetId
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val (bytes, mime) = vault.getAssetBytes(assetId)
                    OcrClient.recognizeBytes(
                        imageBytes = bytes,
                        mime = mime,
                        host = ocrConfig.host,
                        port = ocrConfig.port,
                    )
                }.getOrElse {
                    com.yellowdking.runnote.data.OcrRecognizeResult(
                        ok = false,
                        error = it.message ?: "识别失败",
                    )
                }
            }
            ocrBusyId = null
            if (res.ok && res.text.isNotBlank()) {
                withContext(Dispatchers.IO) {
                    vault.updateNoteOcrText(currentMetaNote.id, res.text, append = true)
                    vault.recordNoteOcrAsset(currentMetaNote.id, assetId)
                }
                val appendedBody = if (body.isBlank()) res.text else "$body\n\n${res.text}"
                body = appendedBody
                commitSave(buildUpdatedNote(newBody = appendedBody))
                snackbarHostState.showSnackbar("已识别并插入文字")
            } else {
                snackbarHostState.showSnackbar(res.error.ifBlank { "未识别到文字" })
            }
        }
    }

    Scaffold(
        containerColor = colors.bgApp,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            EditorTopBar(
                note = currentMetaNote,
                notebooks = notebooks,
                saveStatusText = saveStatus,
                onBack = {
                    commitSave(buildUpdatedNote())
                    onBack()
                },
                onShare = {
                    commitSave(buildUpdatedNote())
                    onShare()
                },
                onUpdateNoteMeta = { updatedMeta ->
                    commitSave(buildUpdatedNote(base = updatedMeta))
                },
                onDeleteNote = onDeleteNote,
            )
        },
        bottomBar = {
            Surface(
                color = colors.bgSurface,
                border = BorderStroke(1.dp, colors.borderSubtle),
                modifier = Modifier.imePadding(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { imagePicker.launch("image/*") }) {
                            Icon(
                                imageVector = Icons.Rounded.AddPhotoAlternate,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("图片", color = colors.textPrimary)
                        }
                        if (embeds.isNotEmpty()) {
                            TextButton(
                                onClick = { runOcrForAsset(embeds.last().assetId) },
                                enabled = ocrBusyId == null,
                            ) {
                                if (ocrBusyId != null) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = colors.accent,
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.DocumentScanner,
                                        contentDescription = null,
                                        tint = colors.accent,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                Spacer(Modifier.width(6.dp))
                                Text("文字识别", color = colors.textPrimary)
                            }
                        }
                    }

                    TextButton(onClick = { commitSave(buildUpdatedNote()) }) {
                        Text("保存", color = colors.accent, fontWeight = FontWeight.Medium)
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            BasicTextField(
                value = title,
                onValueChange = {
                    title = it
                    saveStatus = "未保存"
                },
                textStyle = MaterialTheme.typography.headlineSmall.copy(color = colors.textPrimary),
                cursorBrush = SolidColor(colors.accent),
                decorationBox = { inner ->
                    if (title.isEmpty()) {
                        Text(
                            text = "标题",
                            style = MaterialTheme.typography.headlineSmall,
                            color = colors.textMuted,
                        )
                    }
                    inner()
                },
                modifier = Modifier.fillMaxWidth(),
            )

            if (embeds.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    embeds.forEach { item ->
                        EmbedImageCard(
                            assetId = item.assetId,
                            vault = vault,
                            ocrBusy = ocrBusyId == item.assetId,
                            onOcr = { runOcrForAsset(item.assetId) },
                            onRemove = {
                                val nextEmbeds = embeds.filterNot { it.assetId == item.assetId }
                                embeds = nextEmbeds
                                commitSave(buildUpdatedNote(newEmbeds = nextEmbeds))
                            },
                        )
                    }
                }
            }

            BasicTextField(
                value = body,
                onValueChange = {
                    body = it
                    saveStatus = "未保存"
                },
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.textPrimary),
                cursorBrush = SolidColor(colors.accent),
                decorationBox = { inner ->
                    if (body.isEmpty()) {
                        Text(
                            text = "开始记录…",
                            style = MaterialTheme.typography.bodyLarge,
                            color = colors.textMuted,
                        )
                    }
                    inner()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(420.dp),
            )
        }
    }
}

@Composable
private fun EmbedImageCard(
    assetId: String,
    vault: VaultManager,
    ocrBusy: Boolean,
    onOcr: () -> Unit,
    onRemove: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    var bitmap by remember(assetId) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }

    LaunchedEffect(assetId) {
        bitmap = withContext(Dispatchers.IO) {
            runCatching {
                val (bytes, _) = vault.getAssetBytes(assetId)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }.getOrNull()
        }
    }

    Surface(
        shape = RoundedCornerShape(RunNoteRadii.card),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, colors.border),
        modifier = Modifier.size(width = 156.dp, height = 128.dp),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap!!,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(colors.bgInset),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("图片", style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
                }
            }

            IconButton(
                onClick = onRemove,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(26.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(colors.bgSurface.copy(alpha = 0.85f)),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "移除图片",
                    tint = colors.textPrimary,
                    modifier = Modifier.size(14.dp),
                )
            }

            Surface(
                shape = RoundedCornerShape(RunNoteRadii.pill),
                color = colors.bgSurface.copy(alpha = 0.9f),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(RunNoteRadii.pill))
                    .clickable(enabled = !ocrBusy, onClick = onOcr),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DocumentScanner,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(12.dp),
                    )
                    Text(
                        text = if (ocrBusy) "识别中" else "识图",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textPrimary,
                    )
                }
            }
        }
    }
}

private fun parseEmbeds(content: JsonObject): List<TextEmbedItem> {
    val arr = content["embeds"] as? JsonArray ?: return emptyList()
    return arr.mapNotNull { el ->
        val obj = el as? JsonObject ?: return@mapNotNull null
        val id = obj["assetId"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
        val mime = obj["mime"]?.jsonPrimitive?.contentOrNull ?: "image/png"
        val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: "image"
        TextEmbedItem(id, mime, name)
    }
}