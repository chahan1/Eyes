package com.chahan.eyes

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 開機或 App 更新後，自動重新開始背景監控。 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (Prefs.bool(c, "enabled")) {
            try { EyeService.start(c) } catch (_: Exception) {}
        }
    }
}
