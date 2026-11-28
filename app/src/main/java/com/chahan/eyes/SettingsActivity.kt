package com.chahan.eyes

import android.app.Activity
import android.os.Bundle
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

class SettingsActivity : Activity() {

    private lateinit var page: LinearLayout

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        page = vbox(16)
        setContentView(ScrollView(this).apply { addView(page) })
    }

    override fun onResume() {
        super.onResume()
        build()
    }

    private fun build() {
        page.removeAllViews()
        page.addView(hbox().apply {
            addView(pill("←") { finish() }.lp(end = 12))
            addView(label("設定", 22f, bold = true))
        }.lp(top = 8))
        page.addView(TextView(this).lp(h = dpi(12)))

        page.addView(card().apply {
            addView(label("👀 微休息", 16f, bold = true))
            addView(stepper("連續用眼幾分鐘後", "microMin", 10, 40, 5, "分"))
            addView(stepper("看遠處幾秒", "microSec", 20, 120, 10, "秒"))
        })
        page.addView(card().apply {
            addView(label("🚶 長休息", 16f, bold = true))
            addView(stepper("連續用眼幾分鐘後", "longMin", 30, 120, 10, "分"))
            addView(stepper("休息幾分鐘", "longRestMin", 3, 15, 1, "分"))
        })
        page.addView(card().apply {
            addView(label("🎧 休息時的聲音", 16f, bold = true))
            addView(label("語音會帶你看遠處、眨眼、轉動眼球，眼睛不用看螢幕，可以閉著做。", 12f, colorId = R.color.text_sub))
            addView(toggle("語音指導", "voice"))
            addView(toggle("背景音樂", "music"))
            addView(stepper("音樂音量", "musicVol", 10, 100, 10, "%"))
            addView(toggle("手機靜音或震動時不出聲", "silentMute"))
        })
        page.addView(card().apply {
            addView(label("📱 白名單 App", 16f, bold = true))
            addView(label("這些 App 在前景時暫停計時。目前 ${Prefs.whitelist(this@SettingsActivity).size} 個。",
                12f, colorId = R.color.text_sub))
            addView(pill("選擇 App") {
                startActivity(android.content.Intent(this@SettingsActivity, WhitelistActivity::class.java))
            }.lp(top = 8))
        })
        page.addView(card().apply {
            addView(label("規則", 16f, bold = true))
            addView(stepper("每天可跳過次數", "skips", 0, 10, 1, "次"))
            addView(toggle("休息前 15 秒預告（可延後 2 分鐘一次）", "prewarn"))
            addView(toggle("微休息中碰螢幕就重新倒數", "touchRestart"))
            addView(toggle("通話中（含 Line）不跳休息", "pauseCall"))
            addView(toggle("休息結束響一聲", "sound"))
            addView(toggle("休息結束震動", "vibrate"))
        })
        page.addView(card().apply {
            addView(label("🌙 睡眠時段", 16f, bold = true))
            addView(label("這段時間只計時、不跳休息。", 12f, colorId = R.color.text_sub))
            addView(toggle("啟用睡眠時段", "quiet"))
            addView(stepper("開始", "quietFrom", 0, 23 * 60 + 30, 30, "", clock = true))
            addView(stepper("結束", "quietTo", 0, 23 * 60 + 30, 30, "", clock = true))
        })
        page.addView(pill("恢復預設值") {
            Prefs.DEFAULTS.forEach { (k, v) -> Prefs.setInt(this, k, v) }
            Prefs.BOOL_DEFAULTS.forEach { (k, v) -> if (k != "enabled") Prefs.setBool(this, k, v) }
            build()
        }.lp(top = 4))
    }

    private fun stepper(name: String, key: String, min: Int, max: Int, step: Int, unit: String,
                        clock: Boolean = false) = hbox().apply {
        fun show(v: Int) = if (clock) "%02d:%02d".format(v / 60, v % 60) else "$v $unit"
        val value = label(show(Prefs.int(this@SettingsActivity, key)), 15f, bold = true)
        fun change(d: Int) {
            var v = Prefs.int(this@SettingsActivity, key) + d
            v = if (clock) ((v % 1440) + 1440) % 1440 else v.coerceIn(min, max)
            Prefs.setInt(this@SettingsActivity, key, v)
            value.text = show(v)
        }
        addView(label(name, 14f).lp(weight = 1f, w = 0))
        addView(pill("－") { change(-step) }.lp(end = 8))
        addView(value.apply { gravity = android.view.Gravity.CENTER; minWidth = dpi(68) }.lp(end = 8))
        addView(pill("＋") { change(step) })
    }.lp(w = ViewGroup.LayoutParams.MATCH_PARENT, top = 10)

    private fun toggle(name: String, key: String) = hbox().apply {
        addView(label(name, 14f).lp(weight = 1f, w = 0))
        addView(Switch(this@SettingsActivity).apply {
            isChecked = Prefs.bool(this@SettingsActivity, key)
            setOnCheckedChangeListener { _, v -> Prefs.setBool(this@SettingsActivity, key, v) }
        })
    }.lp(w = ViewGroup.LayoutParams.MATCH_PARENT, top = 10)
}
