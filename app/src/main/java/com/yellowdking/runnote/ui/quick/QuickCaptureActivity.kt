package com.yellowdking.runnote.ui.quick

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.VaultStatus
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class QuickCaptureActivity : ComponentActivity() {

    companion object {
        const val EXTRA_QUICK_MODE: String = "quick_mode"

        fun createIntent(context: Context, mode: String = QUICK_MODE_TEXT): Intent {
            return Intent(context, QuickCaptureActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(EXTRA_QUICK_MODE, mode)
            }
        }
    }

    private lateinit var vault: VaultManager
    private var launchMode by mutableStateOf(QUICK_MODE_TEXT)
    private var sharedInitialText by mutableStateOf("")
    private var launchToken by mutableIntStateOf(0)
    private var windowFocusedState by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        vault = VaultManager(File(filesDir, "RunNoteConfig"))
        applyIncomingIntent(intent)

        setContent {
            var vaultStatus by remember { mutableStateOf(VaultStatus(exists = false, unlocked = false)) }
            var themeMode by remember { mutableStateOf("system") }
            var ready by remember { mutableStateOf(false) }

            LaunchedEffect(launchToken) {
                val (st, resolvedTheme) = withContext(Dispatchers.IO) {
                    val cur = vault.status()
                    val nextStatus = when {
                        !cur.exists && !cur.corrupt -> runCatching { vault.initVault("local", "") }.getOrDefault(cur)
                        !cur.unlocked && cur.authMode == "local" -> runCatching { vault.unlock("") }.getOrDefault(cur)
                        else -> cur
                    }
                    val th = if (nextStatus.unlocked) {
                        runCatching { vault.getConfig().theme }.getOrDefault("system")
                    } else {
                        "system"
                    }
                    nextStatus to th
                }
                vaultStatus = st
                themeMode = resolvedTheme
                if (st.hasPassword) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
                ready = true
            }

            RunNoteTheme(
                themeMode = themeMode,
                windowSecure = vaultStatus.hasPassword,
            ) {
                val dismissInteraction = remember { MutableInteractionSource() }
                val cardInteraction = remember { MutableInteractionSource() }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable(
                            interactionSource = dismissInteraction,
                            indication = null,
                            onClick = { finish() },
                        )
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .imePadding()
                        .padding(horizontal = 16.dp, vertical = 20.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (ready) {
                        Box(
                            modifier = Modifier
                                .widthIn(max = 520.dp)
                                .clickable(
                                    interactionSource = cardInteraction,
                                    indication = null,
                                    onClick = {},
                                ),
                        ) {
                            QuickCapturePanel(
                                initialMode = launchMode,
                                initialSharedText = sharedInitialText,
                                windowFocused = windowFocusedState,
                                launchToken = launchToken,
                                requiresPasswordUnlock = vaultStatus.hasPassword && !vaultStatus.unlocked,
                                onUnlockAndSaveText = { pw, rawText, imgBytes, imgMime, appendDaily ->
                                    saveQuickTextWithVault(pw, rawText, imgBytes, imgMime, appendDaily)
                                },
                                onUnlockAndSaveVoice = { pw, audioBytes, durationMs, rawText, appendDaily ->
                                    saveQuickVoiceWithVault(pw, audioBytes, durationMs, rawText, appendDaily)
                                },
                                onDismiss = { finish() },
                                onSaved = {
                                    RunNoteQuickWidgetProvider.updateAllWidgets(applicationContext)
                                    Toast.makeText(applicationContext, "已保存", Toast.LENGTH_SHORT).show()
                                    finish()
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyIncomingIntent(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        windowFocusedState = hasFocus
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::vault.isInitialized) {
            vault.forceClearMemory()
        }
    }

    private fun applyIncomingIntent(incoming: Intent?) {
        val rawMode = incoming?.getStringExtra(EXTRA_QUICK_MODE)?.trim()?.lowercase().orEmpty()
        val actionSendText = if (incoming?.action == Intent.ACTION_SEND) {
            incoming.getStringExtra(Intent.EXTRA_TEXT).orEmpty().trim()
        } else {
            ""
        }
        launchMode = when (rawMode) {
            QUICK_MODE_VOICE -> QUICK_MODE_VOICE
            QUICK_MODE_CLIPBOARD -> QUICK_MODE_CLIPBOARD
            else -> QUICK_MODE_TEXT
        }
        sharedInitialText = actionSendText
        windowFocusedState = hasWindowFocus()
        launchToken++
    }

    private suspend fun ensureUnlockedForSave(password: String?) = withContext(Dispatchers.IO) {
        val st = vault.status()
        when {
            !st.exists && !st.corrupt -> vault.initVault("local", "")
            !st.unlocked && st.authMode == "local" -> vault.unlock("")
            !st.unlocked && st.authMode == "password" -> {
                vault.unlock(password.orEmpty())
            }
            else -> st
        }
    }

    private suspend fun saveQuickTextWithVault(
        password: String?,
        rawText: String,
        imageBytes: ByteArray?,
        imageMime: String,
        appendToDaily: Boolean,
    ): Result<Note> = withContext(Dispatchers.IO) {
        runCatching {
            ensureUnlockedForSave(password)
            vault.captureQuickNote(
                rawText = rawText,
                imageBytes = imageBytes,
                imageMime = imageMime,
                appendToDaily = appendToDaily,
            )
        }
    }

    private suspend fun saveQuickVoiceWithVault(
        password: String?,
        audioBytes: ByteArray,
        durationMs: Long,
        rawText: String,
        appendToDaily: Boolean,
    ): Result<Note> = withContext(Dispatchers.IO) {
        runCatching {
            ensureUnlockedForSave(password)
            vault.captureQuickVoice(
                audioBytes = audioBytes,
                durationMs = durationMs,
                rawNoteText = rawText,
                appendToDaily = appendToDaily,
            )
        }
    }
}
