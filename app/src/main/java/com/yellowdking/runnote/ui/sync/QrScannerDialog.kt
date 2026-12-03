package com.yellowdking.runnote.ui.sync

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.yellowdking.runnote.sync.RelayConfig
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun QrScannerDialog(
    onScanned: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val delivered = remember { AtomicBoolean(false) }
    var cameraProviderRef by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var scanError by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val decoded = withContext(Dispatchers.IO) {
                    decodeQrFromGalleryUri(context, uri)
                }
                if (decoded != null && delivered.compareAndSet(false, true)) {
                    onScanned(decoded)
                } else if (decoded == null) {
                    scanError = "未识别到二维码"
                }
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasPermission = granted
    }

    LaunchedEffect(Unit) {
        if (!hasPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(RunNoteRadii.modal),
            color = colors.bgSurface,
            border = BorderStroke(1.dp, colors.border),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "扫描二维码",
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.textPrimary,
                )

                if (hasPermission) {
                    val executor = remember { Executors.newSingleThreadExecutor() }
                    DisposableEffect(Unit) {
                        onDispose {
                            cameraProviderRef?.unbindAll()
                            executor.shutdown()
                        }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(RunNoteRadii.card)),
                    ) {
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { ctx ->
                                val previewView = PreviewView(ctx)
                                val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                                cameraProviderFuture.addListener(
                                    {
                                        val cameraProvider = cameraProviderFuture.get()
                                        cameraProviderRef = cameraProvider
                                        val preview = Preview.Builder().build().also {
                                            it.surfaceProvider = previewView.surfaceProvider
                                        }
                                        val reader = buildQrReader()
                                        val analysis = ImageAnalysis.Builder()
                                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                            .build()
                                            .also { imageAnalysis ->
                                                imageAnalysis.setAnalyzer(executor) { imageProxy ->
                                                    val decoded = decodeQrFromProxy(imageProxy, reader)
                                                    imageProxy.close()
                                                    if (decoded != null && delivered.compareAndSet(false, true)) {
                                                        previewView.post { onScanned(decoded) }
                                                    }
                                                }
                                            }
                                        runCatching {
                                            cameraProvider.unbindAll()
                                            cameraProvider.bindToLifecycle(
                                                lifecycleOwner,
                                                CameraSelector.DEFAULT_BACK_CAMERA,
                                                preview,
                                                analysis,
                                            )
                                        }
                                    },
                                    ContextCompat.getMainExecutor(ctx),
                                )
                                previewView
                            },
                        )
                    }
                } else {
                    Text(
                        text = "需要相机权限以扫描二维码",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary,
                    )
                    Button(
                        onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accent,
                            contentColor = colors.onAccent,
                        ),
                    ) {
                        Text("授予权限")
                    }
                }

                if (scanError.isNotEmpty()) {
                    Text(
                        text = scanError,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.danger,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { galleryLauncher.launch("image/*") },
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("从相册识别", color = colors.textPrimary)
                    }
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("取消", color = colors.textSecondary)
                    }
                }
            }
        }
    }
}

private fun buildQrReader(): MultiFormatReader = MultiFormatReader().apply {
    setHints(
        mapOf(
            DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
            DecodeHintType.TRY_HARDER to true,
        )
    )
}

private fun decodeQrFromProxy(image: ImageProxy, reader: MultiFormatReader): String? {
    val plane = image.planes.firstOrNull() ?: return null
    val w = image.width
    val h = image.height
    if (w <= 0 || h <= 0) return null

    val rowStride = plane.rowStride
    val pixelStride = plane.pixelStride
    val buffer = plane.buffer
    buffer.rewind()

    val yBytes = ByteArray(w * h)
    if (pixelStride == 1 && rowStride == w) {
        val toRead = minOf(buffer.remaining(), yBytes.size)
        buffer.get(yBytes, 0, toRead)
    } else {
        val rowBuf = ByteArray(rowStride)
        for (row in 0 until h) {
            val remaining = buffer.remaining()
            if (remaining <= 0) break
            val rowRead = minOf(rowStride, remaining)
            buffer.get(rowBuf, 0, rowRead)
            if (pixelStride == 1) {
                System.arraycopy(rowBuf, 0, yBytes, row * w, minOf(w, rowRead))
            } else {
                for (col in 0 until w) {
                    val idx = col * pixelStride
                    if (idx < rowRead) {
                        yBytes[row * w + col] = rowBuf[idx]
                    }
                }
            }
        }
    }

    val (rotData, rotW, rotH) = rotateYPlane(yBytes, w, h, image.imageInfo.rotationDegrees)
    val source = PlanarYUVLuminanceSource(
        rotData,
        rotW,
        rotH,
        0,
        0,
        rotW,
        rotH,
        false,
    )
    val bitmap = BinaryBitmap(HybridBinarizer(source))
    return try {
        reader.decodeWithState(bitmap).text
    } catch (_: Exception) {
        null
    } finally {
        reader.reset()
    }
}

private fun rotateYPlane(data: ByteArray, w: Int, h: Int, degrees: Int): Triple<ByteArray, Int, Int> {
    return when (((degrees % 360) + 360) % 360) {
        90 -> {
            val out = ByteArray(w * h)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    out[x * h + (h - 1 - y)] = data[y * w + x]
                }
            }
            Triple(out, h, w)
        }
        180 -> {
            val out = ByteArray(w * h)
            for (i in data.indices) {
                out[data.size - 1 - i] = data[i]
            }
            Triple(out, w, h)
        }
        270 -> {
            val out = ByteArray(w * h)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    out[(w - 1 - x) * h + y] = data[y * w + x]
                }
            }
            Triple(out, h, w)
        }
        else -> Triple(data, w, h)
    }
}

private fun decodeQrFromGalleryUri(context: android.content.Context, uri: android.net.Uri): String? {
    return try {
        val raw = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        var inSample = 1
        val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
        while (maxDim / inSample > 1600) {
            inSample *= 2
        }
        val bmp = BitmapFactory.decodeByteArray(
            raw,
            0,
            raw.size,
            BitmapFactory.Options().apply { inSampleSize = inSample },
        ) ?: return null
        val w = bmp.width
        val h = bmp.height
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        bmp.recycle()
        val source = RGBLuminanceSource(w, h, pixels)
        val reader = buildQrReader()
        try {
            reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
        } finally {
            reader.reset()
        }
    } catch (_: Throwable) {
        null
    }
}

@Composable
internal fun SasResponderDisplayDialog(
    sas: String,
    onCancel: () -> Unit,
) {
    val colors = com.yellowdking.runnote.ui.theme.RunNoteTheme.colors
    val formattedSas = if (sas.length == 6) "${sas.take(3)} ${sas.drop(3)}" else sas
    AlertDialog(
        onDismissRequest = {},
        containerColor = colors.bgSurface,
        title = { Text("核验码", color = colors.textPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = formattedSas,
                    style = MaterialTheme.typography.headlineMedium,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = colors.accent,
                )
                Text(
                    text = "等待对方输入 6 位码",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                )
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onCancel) {
                Text("取消", color = colors.danger)
            }
        },
    )
}

@Composable
internal fun SasInitiatorInputDialog(
    draft: String,
    retryHint: String,
    onDraftChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onCancel: () -> Unit,
) {
    val colors = com.yellowdking.runnote.ui.theme.RunNoteTheme.colors
    AlertDialog(
        onDismissRequest = {},
        containerColor = colors.bgSurface,
        title = { Text("输入 6 位核验码", color = colors.textPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (retryHint.isNotBlank()) {
                    Text(
                        text = retryHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.danger,
                    )
                }
                OutlinedTextField(
                    value = draft,
                    onValueChange = { raw -> onDraftChange(raw.filter { it.isDigit() }.take(6)) },
                    placeholder = { Text("对方显示的 6 位数字", color = colors.textMuted) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { if (draft.length == 6) onSubmit() }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                enabled = draft.length == 6,
                onClick = onSubmit,
                colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
            ) {
                Text("确定")
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel) {
                Text("取消", color = colors.danger)
            }
        },
    )
}

@Composable
fun RelayDeployGuideCard(
    onCopy: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = com.yellowdking.runnote.ui.theme.RunNoteTheme.colors
    val radii = com.yellowdking.runnote.ui.theme.RunNoteRadii
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(radii.card),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, colors.border),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "自建中转部署命令（Docker，放行 TCP 54843）",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.textSecondary,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onCopy) {
                    Text("复制命令", color = colors.accent)
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(radii.sm))
                    .background(colors.bgInset)
                    .horizontalScroll(rememberScrollState())
                    .padding(10.dp),
            ) {
                Text(
                    text = RelayConfig.RELAY_DEPLOY_CMD,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                    ),
                    color = colors.textPrimary,
                )
            }
        }
    }
}
