package com.yellowdking.runnote

import android.app.Application
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.ui.quick.RunNoteQuickWidgetProvider

class RunNoteApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        val appCtx = applicationContext
        VaultManager.onMutationListener = {
            RunNoteQuickWidgetProvider.updateAllWidgets(appCtx)
        }
        RunNoteQuickWidgetProvider.updateAllWidgets(appCtx)
    }
}
