package com.chahan.eyes

import android.app.Activity
import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.AppOpsManager
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * 常駐的前景服務：計算「解鎖後連續亮屏」的時間，時間到就蓋上休息黑幕。
 * 螢幕關掉夠久就當作已經休息，計時歸零。
 */
class EyeService : Service() {

    companion object {
        const val REST_NONE = 0
        const val REST_MICRO = 1
        const val REST_LONG = 2
        private const val NOTIF_ID = 1
        private const val PREWARN_MS = 15_000L
        private const val DELAY_MS = 120_000L

        @Volatile var instance: EyeService? = null
        var contMs = 0L        // 距離上次休息的連續用眼時間（微休息用）
        var longMs = 0L        // 距離上次長休息的用眼時間
        var resting = REST_NONE
        var restEnd = 0L       // elapsedRealtime
        var counting = false
        var whitelisted = false  // 白名單 App 在前景（不計時）
        var microDue = 0L      // 鬧鐘模式：下次微休息（elapsedRealtime）
        var longDue = 0L       // 鬧鐘模式：下次長休息

        /** elapsedRealtime → 牆上時間 */
        fun wall(elapsed: Long) = System.currentTimeMillis() + (elapsed - SystemClock.elapsedRealtime())

        /** 是否已開啟「使用情況存取」（白名單需要）。 */
        fun hasUsage(c: Context): Boolean {
            val ops = c.getSystemService(AppOpsManager::class.java)
            return ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                android.os.Process.myUid(), c.packageName) == AppOpsManager.MODE_ALLOWED
        }

        fun start(c: Context) {
            ContextCompat.startForegroundService(c, Intent(c, EyeService::class.java))
        }
        fun stop(c: Context) { c.stopService(Intent(c, EyeService::class.java)) }
    }

    private val h = Handler(Looper.getMainLooper())
    private var lastTick = 0L
    private var offAt = 0L
    private var prewarned = false
    private var delayed = false
    private var lastNotif = 0L
    private var overlay: RestOverlay? = null
    private var banner: PrewarnBanner? = null
    private lateinit var audio: RestAudio
    private var restStartAt = 0L
    private var script: List<Pair<Int, String>> = emptyList()
    private var scriptIdx = 0
    private var fgPkg: String? = null
    private var lastFgQuery = 0L
    private var lastFgCheck = 0L
    private var lastTip = ""
    private var wake: PowerManager.WakeLock? = null

    private val ticker = object : Runnable {
        override fun run() {
            tick()
            h.removeCallbacks(this)   // 避免 tick 裡又排了一次，造成重複計時器
            if (counting || resting != REST_NONE) h.postDelayed(this, 1000)
        }
    }

    private val screenRx = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_OFF -> onScreenOff()
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> onScreenOn()
            }
        }
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        audio = RestAudio(this)
        makeChannels()
        val n = buildNotif()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, n)
        }
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        ContextCompat.registerReceiver(this, screenRx, f, ContextCompat.RECEIVER_NOT_EXPORTED)
        onScreenOn()
        if (alarmMode()) {
            loadDue()
            // 可能是被鬧鐘叫起來的：已經到點就直接開始休息
            h.postDelayed({ onAlarm() }, 500)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        try { unregisterReceiver(screenRx) } catch (_: Exception) {}
        h.removeCallbacksAndMessages(null)
        overlay?.remove(); overlay = null
        banner?.remove(); banner = null
        audio.shutdown()
        if (!Prefs.bool(this, "enabled")) cancelAlarm()   // 被系統關掉時保留鬧鐘，到點會再叫醒
        releaseWake()
        getSystemService(NotificationManager::class.java).cancel(3)
        resting = REST_NONE
        counting = false
        whitelisted = false
        Stats.flush(this)
        instance = null
        super.onDestroy()
    }

    // ---------- 螢幕狀態 ----------

    private fun unlockedAndOn(): Boolean {
        val pm = getSystemService(PowerManager::class.java)
        val km = getSystemService(KeyguardManager::class.java)
        return pm.isInteractive && !km.isKeyguardLocked
    }

    private fun onScreenOff() {
        if (counting) tick()
        counting = false
        offAt = SystemClock.elapsedRealtime()
        banner?.remove(); banner = null
        prewarned = false
        Stats.flush(this)
        updateNotif(force = true)
    }

    private fun onScreenOn() {
        if (counting || !unlockedAndOn()) return
        val now = SystemClock.elapsedRealtime()
        val off = if (offAt > 0) now - offAt else 0L
        offAt = 0
        if (resting == REST_NONE && !alarmMode()) {
            // 螢幕關掉的時間夠長，就算眼睛已經休息過
            if (off >= Prefs.longRestMs(this)) { longMs = 0; contMs = 0 }
            else if (off >= Prefs.microRestMs(this)) contMs = 0
        }
        counting = true
        lastTick = now
        h.removeCallbacks(ticker)
        h.post(ticker)
        updateNotif(force = true)
    }

    // ---------- 計時 ----------

    private fun tick() {
        val now = SystemClock.elapsedRealtime()
        val d = (now - lastTick).coerceIn(0, 5000)
        lastTick = now

        if (resting != REST_NONE) {
            if (now >= restEnd) { finishRest(); return }
            overlay?.update(restEnd - now)
            val el = (now - restStartAt) / 1000
            var line: String? = null
            while (scriptIdx < script.size && script[scriptIdx].first <= el) { line = script[scriptIdx].second; scriptIdx++ }
            if (line != null) { lastTip = line; overlay?.setTip(line); audio.say(line) }
            return
        }

        // 鬧鐘模式：照時鐘走，不管螢幕開關；螢幕關著時由系統鬧鐘叫醒
        if (alarmMode()) {
            contMs = (Prefs.microMs(this) - (microDue - now)).coerceAtLeast(0)
            longMs = (Prefs.longMs(this) - (longDue - now)).coerceAtLeast(0)
            if (!unlockedAndOn()) counting = false
            else if (counting) Stats.addScreen(this, d, 0)
            if (now >= minOf(microDue, longDue)) onAlarm() else updateNotif()
            return
        }
        if (!counting) return
        if (!unlockedAndOn()) { counting = false; return }

        // 白名單 App 在前景：暫停計時（每 3 秒查一次前景 App）
        if (now - lastFgCheck >= 3000) {
            lastFgCheck = now
            val wl = Prefs.whitelist(this)
            whitelisted = wl.isNotEmpty() && foregroundPkg()?.let { it in wl } == true
        }
        if (whitelisted) {
            banner?.remove(); banner = null; prewarned = false
            updateNotif()
            return
        }

        contMs += d; longMs += d
        Stats.addScreen(this, d, contMs)

        val callPause = Prefs.bool(this, "pauseCall") && inCall()
        if (Prefs.inQuiet(this) || callPause) {
            banner?.remove(); banner = null
            updateNotif()
            return
        }

        val microLeft = Prefs.microMs(this) - contMs
        val longLeft = Prefs.longMs(this) - longMs
        val type = if (longLeft <= microLeft) REST_LONG else REST_MICRO
        val left = minOf(microLeft, longLeft)

        if (left <= 0) {
            startRest(type)
        } else if (Prefs.bool(this, "prewarn") && left <= PREWARN_MS) {
            if (!prewarned) {
                prewarned = true
                val b = PrewarnBanner(this, type, canDelay = !delayed)
                banner = if (b.show()) b else null
            }
            banner?.update(left)
        }
        updateNotif()
    }

    /** 用「使用情況存取」找出目前在前景的 App。 */
    private fun foregroundPkg(): String? {
        if (!hasUsage(this)) return null
        val now = System.currentTimeMillis()
        val from = if (lastFgQuery == 0L) now - 10 * 60_000L else lastFgQuery - 2000
        try {
            val ev = getSystemService(UsageStatsManager::class.java).queryEvents(from, now)
            val e = UsageEvents.Event()
            while (ev.hasNextEvent()) {
                ev.getNextEvent(e)
                if (e.eventType == UsageEvents.Event.ACTIVITY_RESUMED) fgPkg = e.packageName
            }
        } catch (_: Exception) {}
        lastFgQuery = now
        return fgPkg
    }

    private fun inCall(): Boolean {
        val m = getSystemService(AudioManager::class.java).mode
        return m == AudioManager.MODE_IN_CALL || m == AudioManager.MODE_IN_COMMUNICATION ||
            m == AudioManager.MODE_RINGTONE
    }

    // ---------- 休息 ----------

    fun startRest(type: Int) {
        if (resting != REST_NONE) return
        banner?.remove(); banner = null
        val dur = if (type == REST_LONG) Prefs.longRestMs(this) else Prefs.microRestMs(this)
        resting = type
        restEnd = SystemClock.elapsedRealtime() + dur
        if (alarmMode()) { startAlarmRest(type, dur); return }
        val o = RestOverlay(this, type)
        if (o.show()) {
            overlay = o
            o.update(dur)
            restStartAt = SystemClock.elapsedRealtime()
            script = Guide.script(type, (dur / 1000).toInt())
            scriptIdx = 0
            audio.begin()
        } else {
            // 沒有「上層顯示」權限：退回用通知提醒，計時重新開始
            overlay = null
            resting = REST_NONE
            alertNotif(type)
            contMs = 0
            if (type == REST_LONG) longMs = 0
            prewarned = false; delayed = false
            return
        }
        h.removeCallbacks(ticker)
        h.post(ticker)
        updateNotif(force = true)
    }

    // ---------- 鬧鐘模式 ----------

    private fun alarmMode() = Prefs.bool(this, "alarmMode")

    /** 主畫面的開關。開啟時接續目前累積的用眼時間。 */
    fun setAlarmMode(on: Boolean) {
        Prefs.setBool(this, "alarmMode", on)
        if (on) {
            val now = SystemClock.elapsedRealtime()
            microDue = now + (Prefs.microMs(this) - contMs).coerceAtLeast(30_000)
            longDue = now + (Prefs.longMs(this) - longMs).coerceAtLeast(30_000)
            banner?.remove(); banner = null; prewarned = false
            saveDue()
            scheduleAlarm()
        } else {
            cancelAlarm()
            offAt = 0
        }
        updateNotif(force = true)
    }

    private fun saveDue() {
        Prefs.setLong(this, "alarmMicroAt", wall(microDue))
        Prefs.setLong(this, "alarmLongAt", wall(longDue))
    }

    private fun loadDue() {
        val mw = Prefs.long(this, "alarmMicroAt"); val lw = Prefs.long(this, "alarmLongAt")
        if (mw == 0L || lw == 0L) { setAlarmMode(true); return }
        val off = SystemClock.elapsedRealtime() - System.currentTimeMillis()
        microDue = mw + off; longDue = lw + off
        // 錯過太久（例如關機好幾個小時）：重新開始一輪，不要一開機就跳休息
        if (minOf(microDue, longDue) < SystemClock.elapsedRealtime() - 30 * 60_000L) {
            contMs = 0; longMs = 0; setAlarmMode(true)
        }
    }

    private fun alarmPi(): PendingIntent = PendingIntent.getBroadcast(this, 10,
        Intent(this, AlarmReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** 用系統鬧鐘排下一次休息：手機休眠、省電模式也會準時叫醒。 */
    private fun scheduleAlarm() {
        if (!alarmMode() || resting != REST_NONE) return
        val am = getSystemService(AlarmManager::class.java)
        val inMs = (minOf(microDue, longDue) - SystemClock.elapsedRealtime()).coerceAtLeast(1000)
        val at = System.currentTimeMillis() + inMs
        try {
            if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms())
                am.setAlarmClock(AlarmManager.AlarmClockInfo(at, openApp()), alarmPi())
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, alarmPi())
        } catch (_: Exception) {
            try { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, alarmPi()) } catch (_: Exception) {}
        }
    }

    private fun cancelAlarm() {
        try { getSystemService(AlarmManager::class.java).cancel(alarmPi()) } catch (_: Exception) {}
    }

    /** 鬧鐘到點（AlarmReceiver 或計時器呼叫）。 */
    fun onAlarm() {
        if (!alarmMode() || resting != REST_NONE) return
        val now = SystemClock.elapsedRealtime()
        if (now + 1500 < minOf(microDue, longDue)) { scheduleAlarm(); return }
        if (Prefs.bool(this, "pauseCall") && inCall()) {
            // 通話中：1 分鐘後再看看
            microDue = maxOf(microDue, now + 60_000); longDue = maxOf(longDue, now + 60_000)
            saveDue(); scheduleAlarm(); return
        }
        startRest(if (longDue <= now + 1500) REST_LONG else REST_MICRO)
    }

    private fun startAlarmRest(type: Int, dur: Long) {
        cancelAlarm()
        acquireWake(dur + 15_000)   // 螢幕關著也要讓語音、音樂、倒數繼續跑
        restStartAt = SystemClock.elapsedRealtime()
        script = Guide.script(type, (dur / 1000).toInt())
        scriptIdx = 0
        lastTip = ""
        if (unlockedAndOn() && Settings.canDrawOverlays(this)) {
            // 正在用手機：跟平常一樣蓋黑幕
            val o = RestOverlay(this, type)
            if (o.show()) { overlay = o; o.update(dur) }
        } else if (Prefs.bool(this, "alarmScreen")) {
            launchRestActivity(type)
        }
        alarmSignal()
        audio.begin()
        h.removeCallbacks(ticker)
        h.post(ticker)
        updateNotif(force = true)
    }

    /** 點亮螢幕、蓋過鎖定畫面顯示休息畫面。 */
    private fun launchRestActivity(type: Int) {
        val i = Intent(this, RestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try { startActivity(i) } catch (_: Exception) {}
        // 備援：全螢幕通知（有些手機不讓背景直接開畫面）
        val pi = PendingIntent.getActivity(this, 3, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(this, "rest")
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (type == REST_LONG) "起身休息 ${Prefs.int(this, "longRestMin")} 分鐘" else "看遠處 ${Prefs.int(this, "microSec")} 秒")
            .setContentText("鬧鐘模式提醒")
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setFullScreenIntent(pi, true)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(3, n)
    }

    fun attachActivity(a: Activity): Boolean {
        if (resting == REST_NONE || overlay != null) return false
        val o = RestOverlay(this, resting, a)
        if (!o.show()) return false
        overlay = o
        o.update(restEnd - SystemClock.elapsedRealtime())
        if (lastTip.isNotEmpty()) o.setTip(lastTip)
        return true
    }

    fun detachActivity(a: Activity) {
        if (overlay?.host === a) overlay = null   // 畫面關了，休息照樣在背景跑完
    }

    /** 鬧鐘模式開始休息時：響兩聲＋震動，靜音模式也會響。 */
    private fun alarmSignal() {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_ALARM, 80)
            tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 600)
            h.postDelayed({ tg.release() }, 1000)
        } catch (_: Exception) {}
        if (Prefs.bool(this, "vibrate")) {
            try {
                getSystemService(Vibrator::class.java)
                    .vibrate(VibrationEffect.createWaveform(longArrayOf(0, 400, 200, 400, 200, 400), -1))
            } catch (_: Exception) {}
        }
    }

    /** 休息結束或跳過後，排下一輪。 */
    private fun afterAlarmRest(type: Int, skipped: Boolean) {
        val now = SystemClock.elapsedRealtime()
        microDue = now + Prefs.microMs(this)
        if (type == REST_LONG) longDue = now + if (skipped) 10 * 60_000L else Prefs.longMs(this)
        saveDue()
        releaseWake()
        getSystemService(NotificationManager::class.java).cancel(3)
        scheduleAlarm()
    }

    private fun acquireWake(ms: Long) {
        releaseWake()
        wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "eyes:rest").apply { acquire(ms) }
    }

    private fun releaseWake() {
        wake?.let { try { if (it.isHeld) it.release() } catch (_: Exception) {} }
        wake = null
    }

    /** 休息黑幕上的「關閉／開啟人聲」：只關語音指導，背景音樂照常。 */
    fun toggleVoice() {
        val on = !Prefs.bool(this, "voice")
        Prefs.setBool(this, "voice", on)
        if (on) audio.resumeVoice() else audio.stopVoice()
    }

    private fun finishRest() {
        val type = resting
        resting = REST_NONE
        if (type == REST_LONG) { Stats.longDone(this); longMs = 0; contMs = 0 }
        else { Stats.microDone(this); contMs = 0 }
        prewarned = false; delayed = false
        audio.end()
        chime()
        overlay?.finish(); overlay = null
        lastTick = SystemClock.elapsedRealtime()
        counting = false
        if (alarmMode()) afterAlarmRest(type, skipped = false)
        onScreenOn()
        updateNotif(force = true)
    }

    /** 黑幕上的「跳過」。 */
    fun skipRest() {
        if (resting == REST_NONE || Stats.skipsLeft(this) <= 0) return
        val type = resting
        resting = REST_NONE
        Stats.skipped(this)
        contMs = 0
        // 長休息被跳過：10 分鐘後再提醒一次
        if (type == REST_LONG) longMs = (Prefs.longMs(this) - 10 * 60_000L).coerceAtLeast(0)
        prewarned = false; delayed = false
        audio.end()
        overlay?.remove(); overlay = null
        lastTick = SystemClock.elapsedRealtime()
        counting = false
        if (alarmMode()) afterAlarmRest(type, skipped = true)
        onScreenOn()
        updateNotif(force = true)
    }

    /** 休息中碰到螢幕：微休息重新倒數（長休息只提醒）。 */
    fun onRestTouched(): Boolean {
        if (resting == REST_MICRO && Prefs.bool(this, "touchRestart")) {
            restEnd = SystemClock.elapsedRealtime() + Prefs.microRestMs(this)
            restStartAt = SystemClock.elapsedRealtime()
            scriptIdx = 0
            return true
        }
        return false
    }

    /** 預告橫幅上的「延後 2 分鐘」，每輪只能用一次。 */
    fun delayRest() {
        if (delayed) return
        delayed = true
        contMs = (contMs - DELAY_MS).coerceAtLeast(0)
        longMs = (longMs - DELAY_MS).coerceAtLeast(0)
        prewarned = false
        banner?.remove(); banner = null
    }

    private fun chime() {
        if (Prefs.bool(this, "sound")) {
            try {
                val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 70)
                tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 400)
                h.postDelayed({ tg.release() }, 800)
            } catch (_: Exception) {}
        }
        if (Prefs.bool(this, "vibrate")) {
            try {
                getSystemService(Vibrator::class.java)
                    .vibrate(VibrationEffect.createWaveform(longArrayOf(0, 120, 120, 120), -1))
            } catch (_: Exception) {}
        }
    }

    // ---------- 通知 ----------

    private fun makeChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("status", "用眼計時", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel("alert", "休息提醒", NotificationManager.IMPORTANCE_HIGH))
        // 鬧鐘模式的全螢幕提醒；聲音由 App 自己放，通知本身不出聲
        nm.createNotificationChannel(NotificationChannel("rest", "鬧鐘模式提醒", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null); enableVibration(false)
        })
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(this, 0,
        Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun buildNotif(): Notification {
        val text = when {
            resting == REST_MICRO -> "微休息中，看遠處"
            resting == REST_LONG -> "長休息中，起身走走"
            alarmMode() ->
                if (longDue <= microDue) "⏰ 鬧鐘模式・${fmtHm(wall(longDue))} 長休息"
                else "⏰ 鬧鐘模式・${fmtHm(wall(microDue))} 看遠處・${fmtHm(wall(longDue))} 長休息"
            !counting -> "螢幕關閉中（眼睛休息中）"
            whitelisted -> "白名單 App 使用中，暫停計時"
            else -> {
                val m = fmtMin(Prefs.microMs(this) - contMs)
                val l = fmtMin(Prefs.longMs(this) - longMs)
                "連續用眼 ${fmtMin(contMs)}・微休息 $m 後・長休息 $l 後"
            }
        }
        return NotificationCompat.Builder(this, "status")
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("護眼休息")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp())
            .build()
    }

    private fun updateNotif(force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastNotif < 30_000) return
        lastNotif = now
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotif())
    }

    private fun alertNotif(type: Int) {
        val n = NotificationCompat.Builder(this, "alert")
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (type == REST_LONG) "該起身休息 ${Prefs.int(this, "longRestMin")} 分鐘了" else "看遠處 ${Prefs.int(this, "microSec")} 秒")
            .setContentText("沒有「顯示在其他應用程式上層」權限，無法蓋上黑幕。點這裡開啟 App 設定。")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openApp())
            .build()
        getSystemService(NotificationManager::class.java).notify(2, n)
    }
}
