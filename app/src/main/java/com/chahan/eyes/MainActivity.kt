package com.chahan.eyes

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private val h = Handler(Looper.getMainLooper())
    private lateinit var page: LinearLayout
    private var liveTv: TextView? = null
    private var nextTv: TextView? = null

    private val refresher = object : Runnable {
        override fun run() { refreshLive(); h.postDelayed(this, 1000) }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        page = vbox(16)
        setContentView(ScrollView(this).apply { addView(page); isFillViewport = true })
    }

    override fun onResume() {
        super.onResume()
        if (Prefs.bool(this, "enabled") && EyeService.instance == null) EyeService.start(this)
        build()
        h.post(refresher)
    }

    override fun onPause() {
        super.onPause()
        h.removeCallbacks(refresher)
    }

    // ---------- 權限 ----------

    private fun hasOverlay() = Settings.canDrawOverlays(this)
    private fun hasNotif() = Build.VERSION.SDK_INT < 33 ||
        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    private fun hasBattery() = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    private fun openOverlay() = startActivity(
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))

    private fun openBattery() {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (_: Exception) { openAppDetails() }
    }

    private fun openAutostart() {
        // 小米 HyperOS／MIUI 的自啟動管理；找不到就開 App 資訊頁
        try {
            startActivity(Intent().setComponent(ComponentName("com.miui.securitycenter",
                "com.miui.permcenter.autostart.AutoStartManagementActivity")))
        } catch (_: Exception) { openAppDetails() }
    }

    private fun openAppDetails() = startActivity(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))

    // ---------- 畫面 ----------

    private fun build() {
        page.removeAllViews()
        page.addView(label("護眼休息", 26f, bold = true).lp(top = 8))
        page.addView(label("連續用眼 ${Prefs.int(this, "microMin")} 分看遠處 ${Prefs.int(this, "microSec")} 秒・" +
            "${Prefs.int(this, "longMin")} 分起身休息 ${Prefs.int(this, "longRestMin")} 分", 13f,
            colorId = R.color.text_sub).lp(top = 2))
        page.addView(spacer(12))

        if (!hasOverlay() || !hasNotif() || !hasBattery()) page.addView(permCard())
        page.addView(statusCard())
        page.addView(alarmCard())
        page.addView(todayCard())
        page.addView(weekCard())
        page.addView(hbox().apply {
            addView(pill("試試微休息") { tryRest(EyeService.REST_MICRO) }.lp(weight = 1f, end = 8, w = 0))
            addView(pill("試試長休息") { tryRest(EyeService.REST_LONG) }.lp(weight = 1f, end = 8, w = 0))
            addView(pill("⚙ 設定", filled = true) {
                startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
            }.lp(weight = 1f, w = 0))
        })
        page.addView(spacer(12))
        page.addView(whyCard())
        page.addView(xiaomiCard())
    }

    private fun spacer(dp: Int) = TextView(this).lp(h = dpi(dp))

    private fun permCard() = card().apply {
        background = rounded(col(R.color.card), 18f, col(R.color.warn))
        addView(label("⚠️ 還需要開啟的權限", 16f, bold = true, colorId = R.color.warn))
        fun row(ok: Boolean, name: String, why: String, act: () -> Unit) {
            addView(hbox().apply {
                addView(vbox().apply {
                    addView(label((if (ok) "✅ " else "⬜ ") + name, 15f, bold = true))
                    addView(label(why, 12f, colorId = R.color.text_sub))
                }.lp(weight = 1f, w = 0))
                if (!ok) addView(pill("開啟") { act() })
            }.lp(w = ViewGroup.LayoutParams.MATCH_PARENT, top = 10))
        }
        row(hasOverlay(), "顯示在其他應用程式上層", "蓋上休息黑幕一定要有") { openOverlay() }
        row(hasNotif(), "通知", "常駐通知顯示用眼時間") {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        row(hasBattery(), "省電無限制", "避免背景被系統關掉") { openBattery() }
    }

    private fun statusCard() = card().apply {
        val on = Prefs.bool(this@MainActivity, "enabled")
        addView(hbox().apply {
            addView(label("背景監控", 16f, bold = true).lp(weight = 1f, w = 0))
            addView(Switch(this@MainActivity).apply {
                isChecked = on
                setOnCheckedChangeListener { _, v ->
                    Prefs.setBool(this@MainActivity, "enabled", v)
                    if (v) EyeService.start(this@MainActivity) else EyeService.stop(this@MainActivity)
                    h.postDelayed({ build() }, 300)
                }
            })
        }.lp(w = ViewGroup.LayoutParams.MATCH_PARENT))
        liveTv = label("", 34f, bold = true).also { addView(it.lp(top = 8)) }
        nextTv = label("", 13f, colorId = R.color.text_sub).also { addView(it) }
        refreshLive()
    }

    private fun refreshLive() {
        val live = liveTv ?: return
        val next = nextTv ?: return
        if (EyeService.instance == null) {
            live.text = "已關閉"
            next.text = "打開「背景監控」才會計時與提醒"
            return
        }
        if (EyeService.resting == EyeService.REST_NONE && Prefs.bool(this, "alarmMode")) {
            val now = SystemClock.elapsedRealtime()
            live.text = "⏰ " + fmtClock(minOf(EyeService.microDue, EyeService.longDue) - now)
            next.text = if (EyeService.longDue <= EyeService.microDue)
                "鬧鐘模式・${fmtHm(EyeService.wall(EyeService.longDue))} 長休息"
            else "鬧鐘模式・${fmtHm(EyeService.wall(EyeService.microDue))} 看遠處・" +
                "${fmtHm(EyeService.wall(EyeService.longDue))} 長休息"
            return
        }
        when (EyeService.resting) {
            EyeService.REST_MICRO, EyeService.REST_LONG -> {
                live.text = "休息中 " + fmtClock(EyeService.restEnd - SystemClock.elapsedRealtime())
                next.text = if (EyeService.resting == EyeService.REST_LONG) "長休息" else "微休息"
            }
            else -> {
                live.text = "連續用眼 " + fmtClock(EyeService.contMs)
                val m = Prefs.microMs(this) - EyeService.contMs
                val l = Prefs.longMs(this) - EyeService.longMs
                next.text = "微休息還有 ${fmtClock(m)}・長休息還有 ${fmtClock(l)}"
            }
        }
    }

    /** 鬧鐘模式：改用電腦、平板時，手機放旁邊照時鐘提醒。 */
    private fun alarmCard() = card().apply {
        val on = Prefs.bool(this@MainActivity, "alarmMode")
        addView(hbox().apply {
            addView(label("⏰ 鬧鐘模式", 16f, bold = true).lp(weight = 1f, w = 0))
            addView(Switch(this@MainActivity).apply {
                isChecked = on
                setOnCheckedChangeListener { _, v ->
                    val s = EyeService.instance
                    if (s == null) {
                        isChecked = false
                        Toast.makeText(this@MainActivity, "請先打開「背景監控」", Toast.LENGTH_SHORT).show()
                        return@setOnCheckedChangeListener
                    }
                    s.setAlarmMode(v)
                    h.postDelayed({ build() }, 200)
                }
            })
        }.lp(w = ViewGroup.LayoutParams.MATCH_PARENT))
        addView(label(
            if (on) "照時鐘計時，螢幕關著、手機休眠也會準時響。休息時會點亮螢幕、響鈴＋震動，靜音模式也會出聲（走鬧鐘音量）。\n回來用手機時記得關掉。"
            else "改用電腦、平板時打開：手機放旁邊，不看手機也會照時間提醒你休息。",
            12f, colorId = R.color.text_sub).lp(top = 4))
        if (on) addView(label("小米手機：App 資訊 →「其他權限」裡把「鎖定畫面顯示」「後台彈出界面」打開，螢幕才會亮起來。",
            12f, colorId = R.color.warn).lp(top = 6))
    }

    private fun todayCard() = card().apply {
        val d = Stats.today()
        addView(label("今天", 16f, bold = true))
        fun line(k: String, v: String) = addView(hbox().apply {
            addView(label(k, 14f, colorId = R.color.text_sub).lp(weight = 1f, w = 0))
            addView(label(v, 15f, bold = true))
        }.lp(w = ViewGroup.LayoutParams.MATCH_PARENT, top = 6))
        line("亮屏使用", fmtMin(Stats.screenToday(this@MainActivity)))
        line("最長連續用眼", fmtMin(Stats.get(this@MainActivity, d, "longest")))
        line("微休息完成", "${Stats.get(this@MainActivity, d, "micro")} 次")
        line("長休息完成", "${Stats.get(this@MainActivity, d, "long")} 次")
        line("跳過", "${Stats.get(this@MainActivity, d, "skip")} 次（還剩 ${Stats.skipsLeft(this@MainActivity)} 次）")
    }

    private fun weekCard() = card().apply {
        addView(label("最近 7 天亮屏時數", 16f, bold = true))
        val wk = listOf("日", "一", "二", "三", "四", "五", "六")
        val rows = (6 downTo 0).map { back ->
            val day = Stats.dayOffset(back)
            val ms = if (back == 0) Stats.screenToday(this@MainActivity) else Stats.get(this@MainActivity, day, "screen")
            val cal = java.util.Calendar.getInstance().apply { add(java.util.Calendar.DAY_OF_YEAR, -back) }
            val lab = if (back == 0) "今天" else wk[cal.get(java.util.Calendar.DAY_OF_WEEK) - 1]
            lab to ms / 3_600_000.0
        }
        addView(BarChart(this@MainActivity).apply { data = rows }.lp(w = ViewGroup.LayoutParams.MATCH_PARENT, top = 8))
    }

    private fun whyCard() = card().apply {
        addView(label("為什麼這樣設定", 16f, bold = true))
        addView(label(
            "• 盯著螢幕時眨眼次數會大幅減少，容易乾澀疲勞。\n" +
            "• 20-20-20 只是口訣，20 秒可能太短；研究顯示更頻繁或更長的休息較有效，所以預設 40 秒。\n" +
            "• 看 6 公尺以外，眼睛的調節幾乎可以完全放鬆；同時慢慢完整眨眼。\n" +
            "• 每連續用眼約 1 小時，起身離開螢幕幾分鐘（美國驗光協會建議每 2 小時休息 15 分鐘）。\n" +
            "• 休息時改滑另一支手機不算休息。若休息後仍持續乾澀、疼痛、模糊，請就醫檢查。",
            13f, colorId = R.color.text_sub).lp(top = 6))
    }

    private fun xiaomiCard() = card().apply {
        addView(label("小米手機請再確認", 16f, bold = true))
        addView(label("1. 自啟動：開啟\n2. 省電策略：無限制\n3. 在「最近任務」把本 App 的卡片鎖住（長按或下拉卡片點鎖頭）",
            13f, colorId = R.color.text_sub).lp(top = 6))
        addView(hbox().apply {
            addView(pill("自啟動設定") { openAutostart() }.lp(end = 8))
            addView(pill("App 資訊") { openAppDetails() })
        }.lp(top = 10))
    }

    private fun tryRest(type: Int) {
        val s = EyeService.instance
        if (s == null) { Toast.makeText(this, "請先打開「背景監控」", Toast.LENGTH_SHORT).show(); return }
        if (!hasOverlay()) { Toast.makeText(this, "請先開啟「顯示在其他應用程式上層」", Toast.LENGTH_SHORT).show(); openOverlay(); return }
        s.startRest(type)
    }
}
