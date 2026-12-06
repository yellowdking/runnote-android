package com.yellowdking.runnote.core.todo

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

object TodoReminderScheduler {
    const val CHANNEL_ID: String = "runnote_todo_reminders"
    const val CHANNEL_NAME: String = "待办提醒"
    const val WINDOW_LENGTH_MS: Long = 60_000L
    const val ACTION_TODO_REMINDER: String = "com.yellowdking.runnote.action.TODO_REMINDER"

    const val EXTRA_TODO_ID: String = "extra_todo_id"
    const val EXTRA_NOTE_ID: String = "extra_note_id"
    const val EXTRA_ITEM_INDEX: String = "extra_item_index"
    const val EXTRA_TASK_TEXT: String = "extra_task_text"
    const val EXTRA_OPEN_TODO_BOARD: String = "extra_open_todo_board"

    const val MASKED_REMINDER_BODY: String = "您有一项待办已到期"

    private const val PREFS_NAME: String = "runnote_todo_alarms"
    private const val PREFS_KEY_ACTIVE_IDS: String = "active_todo_ids"
    private const val MAX_SCHEDULED_ALARMS: Int = 120

    fun resolveNotificationBody(
        taskText: String,
        isPasswordProtected: Boolean,
    ): String {
        if (isPasswordProtected) return MASKED_REMINDER_BODY
        return taskText.trim().ifEmpty { MASKED_REMINDER_BODY }
    }

    fun selectUpcomingRemindableTodos(
        todos: List<TodoItemEntry>,
        nowMillis: Long = System.currentTimeMillis(),
        maxAlarms: Int = MAX_SCHEDULED_ALARMS,
    ): List<TodoItemEntry> = todos
        .filter { !it.checked && it.dueEpochMillis != null && it.dueEpochMillis > nowMillis }
        .sortedBy { it.dueEpochMillis }
        .take(maxAlarms.coerceAtLeast(1))

    fun stableRequestCode(key: String): Int {
        var hash = -0x7ee3623b
        for (ch in key) {
            hash = (hash xor ch.code) * 0x01000193
        }
        return (hash and 0x7FFFFFFF).coerceAtLeast(1000)
    }

    fun ensureNotificationChannel(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            enableVibration(true)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildAlarmIntent(
        context: Context,
        todoId: String,
        noteId: String = "",
        itemIndex: Int = -1,
        taskText: String = "",
    ): Intent = Intent(context, TodoReminderReceiver::class.java).apply {
        action = ACTION_TODO_REMINDER
        putExtra(EXTRA_TODO_ID, todoId)
        if (noteId.isNotEmpty()) {
            putExtra(EXTRA_NOTE_ID, noteId)
        }
        if (itemIndex >= 0) {
            putExtra(EXTRA_ITEM_INDEX, itemIndex)
        }
        if (taskText.isNotEmpty()) {
            putExtra(EXTRA_TASK_TEXT, taskText)
        }
    }

    private fun cancelAlarmById(
        appContext: Context,
        alarmManager: AlarmManager,
        todoId: String,
    ) {
        if (todoId.isBlank()) return
        val existingPi = PendingIntent.getBroadcast(
            appContext,
            stableRequestCode(todoId),
            buildAlarmIntent(appContext, todoId),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        ) ?: return
        runCatching { alarmManager.cancel(existingPi) }
        runCatching { existingPi.cancel() }
    }

    internal fun markReminderFired(context: Context, todoId: String) {
        if (todoId.isBlank()) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val current = prefs.getStringSet(PREFS_KEY_ACTIVE_IDS, emptySet()).orEmpty()
        if (todoId in current) {
            prefs.edit().putStringSet(PREFS_KEY_ACTIVE_IDS, current - todoId).apply()
        }
    }

    fun scheduleReminder(
        context: Context,
        entry: TodoItemEntry,
        isPasswordProtected: Boolean,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        val appCtx = context.applicationContext
        ensureNotificationChannel(appCtx)
        val alarmManager = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val triggerAt = entry.dueEpochMillis
        if (entry.checked || triggerAt == null || triggerAt <= nowMillis) {
            cancelReminder(appCtx, entry.id)
            return
        }

        val pi = PendingIntent.getBroadcast(
            appCtx,
            stableRequestCode(entry.id),
            buildAlarmIntent(
                context = appCtx,
                todoId = entry.id,
                noteId = entry.noteId,
                itemIndex = entry.itemIndex,
                taskText = if (isPasswordProtected) "" else entry.text,
            ),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        ) ?: return

        runCatching {
            alarmManager.setWindow(
                AlarmManager.RTC_WAKEUP,
                triggerAt,
                WINDOW_LENGTH_MS,
                pi,
            )
        }

        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val prev = prefs.getStringSet(PREFS_KEY_ACTIVE_IDS, emptySet()).orEmpty()
        prefs.edit().putStringSet(PREFS_KEY_ACTIVE_IDS, prev + entry.id).apply()
    }

    fun cancelReminder(context: Context, todoId: String) {
        if (todoId.isBlank()) return
        val appCtx = context.applicationContext
        val alarmManager = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        cancelAlarmById(appCtx, alarmManager, todoId)
        markReminderFired(appCtx, todoId)
    }

    fun syncAllReminders(
        context: Context,
        todos: List<TodoItemEntry>,
        isPasswordProtected: Boolean,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        val appCtx = context.applicationContext
        ensureNotificationChannel(appCtx)
        val alarmManager = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val prevIds = prefs.getStringSet(PREFS_KEY_ACTIVE_IDS, emptySet()).orEmpty()

        val upcoming = selectUpcomingRemindableTodos(todos, nowMillis)
        val upcomingIds = upcoming.mapTo(LinkedHashSet(upcoming.size)) { it.id }

        for (staleId in prevIds) {
            if (staleId !in upcomingIds) {
                cancelAlarmById(appCtx, alarmManager, staleId)
            }
        }

        for (entry in upcoming) {
            val triggerAt = entry.dueEpochMillis ?: continue
            val pi = PendingIntent.getBroadcast(
                appCtx,
                stableRequestCode(entry.id),
                buildAlarmIntent(
                    context = appCtx,
                    todoId = entry.id,
                    noteId = entry.noteId,
                    itemIndex = entry.itemIndex,
                    taskText = if (isPasswordProtected) "" else entry.text,
                ),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ) ?: continue
            runCatching {
                alarmManager.setWindow(
                    AlarmManager.RTC_WAKEUP,
                    triggerAt,
                    WINDOW_LENGTH_MS,
                    pi,
                )
            }
        }

        prefs.edit().putStringSet(PREFS_KEY_ACTIVE_IDS, upcomingIds).apply()
    }
}
