package com.yellowdking.runnote.core.todo

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.yellowdking.runnote.MainActivity
import com.yellowdking.runnote.R
import com.yellowdking.runnote.data.VaultManager
import java.io.File

class TodoReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action
        if (action != null && action != TodoReminderScheduler.ACTION_TODO_REMINDER) return

        val appCtx = context.applicationContext
        val todoId = intent?.getStringExtra(TodoReminderScheduler.EXTRA_TODO_ID).orEmpty()
        val noteId = intent?.getStringExtra(TodoReminderScheduler.EXTRA_NOTE_ID).orEmpty()
        val itemIndex = intent?.getIntExtra(TodoReminderScheduler.EXTRA_ITEM_INDEX, -1) ?: -1
        val intentTaskText = intent?.getStringExtra(TodoReminderScheduler.EXTRA_TASK_TEXT).orEmpty()

        TodoReminderScheduler.markReminderFired(appCtx, todoId)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(appCtx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val vaultDir = File(appCtx.filesDir, "RunNoteConfig")
        val tempVault = VaultManager(vaultDir)
        var isPasswordProtected = true
        var resolvedTaskText = intentTaskText
        var shouldNotify = true

        try {
            val status = runCatching { tempVault.status() }.getOrNull()
            if (status == null || !status.exists) {
                return
            }
            isPasswordProtected = status.corrupt || status.authMode != "local"
            if (!isPasswordProtected) {
                val unlocked = runCatching { tempVault.unlock("") }.getOrNull()
                if (unlocked != null && unlocked.unlocked) {
                    if (noteId.isNotBlank() && itemIndex >= 0) {
                        val note = runCatching { tempVault.getNote(noteId) }.getOrNull()
                        if (note == null || note.trashed) {
                            shouldNotify = false
                        } else {
                            val items = TodoAggregator.extractTodosFromNote(note)
                            val target = items.firstOrNull { it.itemIndex == itemIndex }
                            if (target == null || target.checked) {
                                shouldNotify = false
                            } else {
                                resolvedTaskText = target.text
                            }
                        }
                    }
                } else {
                    isPasswordProtected = true
                }
            }
        } finally {
            runCatching { tempVault.forceClearMemory() }
        }

        if (!shouldNotify) return

        val bodyText = TodoReminderScheduler.resolveNotificationBody(
            taskText = resolvedTaskText,
            isPasswordProtected = isPasswordProtected,
        )

        TodoReminderScheduler.ensureNotificationChannel(appCtx)

        val openIntent = Intent(appCtx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(TodoReminderScheduler.EXTRA_OPEN_TODO_BOARD, true)
        }
        val contentPi = PendingIntent.getActivity(
            appCtx,
            TodoReminderScheduler.stableRequestCode("open:${todoId.ifEmpty { "todo" }}"),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(appCtx, TodoReminderScheduler.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_todo)
            .setContentTitle(TodoReminderScheduler.CHANNEL_NAME)
            .setContentText(bodyText)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(
                if (isPasswordProtected) {
                    NotificationCompat.VISIBILITY_PRIVATE
                } else {
                    NotificationCompat.VISIBILITY_PUBLIC
                }
            )
            .setAutoCancel(true)
            .setContentIntent(contentPi)
            .build()

        runCatching {
            NotificationManagerCompat.from(appCtx).notify(
                TodoReminderScheduler.stableRequestCode("notif:${todoId.ifEmpty { "todo" }}"),
                notification,
            )
        }
    }
}
