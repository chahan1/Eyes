package com.chahan.eyes

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 鬧鐘模式：系統鬧鐘到點（就算手機在休眠）叫醒服務，開始休息。 */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (!Prefs.bool(c, "enabled") || !Prefs.bool(c, "alarmMode")) return
        val s = EyeService.instance
        if (s != null) s.onAlarm()
        else try { EyeService.start(c) } catch (_: Exception) {}   // 服務啟動時會自己檢查是否到點
    }
}
