package com.avitocheker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED && Store.wanted(context)) {
            try {
                WatchService.start(context)
            } catch (e: Exception) {
                // система не разрешила запуск — пользователь запустит из приложения
            }
        }
    }
}
