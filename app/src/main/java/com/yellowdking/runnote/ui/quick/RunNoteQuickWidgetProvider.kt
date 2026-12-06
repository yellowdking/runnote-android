package com.yellowdking.runnote.ui.quick

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import com.yellowdking.runnote.MainActivity
import com.yellowdking.runnote.R
import com.yellowdking.runnote.data.NoteSummary
import com.yellowdking.runnote.data.QuickCaptureHelper
import com.yellowdking.runnote.data.WidgetPreviewState
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class RunNoteQuickWidgetProvider : AppWidgetProvider() {

    companion object {
        private const val REQ_OPEN_MAIN: Int = 3700
        private const val REQ_QUICK_TEXT: Int = 3701
        private const val REQ_QUICK_CLIPBOARD: Int = 3702
        private const val REQ_QUICK_VOICE: Int = 3703

        private val widgetScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun formatSummaryLabel(summary: NoteSummary): String =
            QuickCaptureHelper.formatWidgetSummaryLabel(summary)

        fun updateAllWidgets(context: Context) {
            val appCtx = context.applicationContext
            widgetScope.launch {
                runCatching {
                    val manager = AppWidgetManager.getInstance(appCtx)
                    val component = ComponentName(appCtx, RunNoteQuickWidgetProvider::class.java)
                    val ids = manager.getAppWidgetIds(component)
                    if (ids != null && ids.isNotEmpty()) {
                        val preview = QuickCaptureHelper.loadWidgetPreviewFromDisk(
                            dataDir = File(appCtx.filesDir, "RunNoteConfig"),
                            maxItems = 3,
                        )
                        val views = buildRemoteViews(appCtx, preview)
                        manager.updateAppWidget(ids, views)
                    }
                }
            }
        }

        internal fun buildRemoteViews(
            context: Context,
            preview: WidgetPreviewState,
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_quick_capture)
            val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

            val openMainIntent = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val openMainPi = PendingIntent.getActivity(context, REQ_OPEN_MAIN, openMainIntent, piFlags)
            views.setOnClickPendingIntent(R.id.widget_header_brand, openMainPi)
            views.setOnClickPendingIntent(R.id.widget_body_container, openMainPi)

            views.setOnClickPendingIntent(
                R.id.widget_btn_text,
                PendingIntent.getActivity(
                    context,
                    REQ_QUICK_TEXT,
                    QuickCaptureActivity.createIntent(context, QUICK_MODE_TEXT),
                    piFlags,
                ),
            )
            views.setOnClickPendingIntent(
                R.id.widget_btn_clipboard,
                PendingIntent.getActivity(
                    context,
                    REQ_QUICK_CLIPBOARD,
                    QuickCaptureActivity.createIntent(context, QUICK_MODE_CLIPBOARD),
                    piFlags,
                ),
            )
            views.setOnClickPendingIntent(
                R.id.widget_btn_voice,
                PendingIntent.getActivity(
                    context,
                    REQ_QUICK_VOICE,
                    QuickCaptureActivity.createIntent(context, QUICK_MODE_VOICE),
                    piFlags,
                ),
            )

            val noteSlots = intArrayOf(R.id.widget_note_1, R.id.widget_note_2, R.id.widget_note_3)
            if (preview.isPasswordProtected || preview.titles.isEmpty()) {
                for (slotId in noteSlots) {
                    views.setViewVisibility(slotId, View.GONE)
                }
                val label = if (preview.isPasswordProtected) {
                    "已加密保护"
                } else {
                    preview.statusText.ifBlank { "暂无笔记" }
                }
                views.setTextViewText(R.id.widget_status_text, label)
                views.setViewVisibility(R.id.widget_status_text, View.VISIBLE)
            } else {
                views.setViewVisibility(R.id.widget_status_text, View.GONE)
                for (i in noteSlots.indices) {
                    val slotId = noteSlots[i]
                    val title = preview.titles.getOrNull(i)
                    if (title != null) {
                        views.setTextViewText(slotId, title)
                        views.setViewVisibility(slotId, View.VISIBLE)
                    } else {
                        views.setViewVisibility(slotId, View.GONE)
                    }
                }
            }
            return views
        }
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        if (appWidgetIds.isEmpty()) return
        val appCtx = context.applicationContext
        val pendingResult = goAsync()
        widgetScope.launch {
            try {
                val preview = QuickCaptureHelper.loadWidgetPreviewFromDisk(
                    dataDir = File(appCtx.filesDir, "RunNoteConfig"),
                    maxItems = 3,
                )
                val views = buildRemoteViews(appCtx, preview)
                appWidgetManager.updateAppWidget(appWidgetIds, views)
            } finally {
                runCatching { pendingResult.finish() }
            }
        }
    }
}
