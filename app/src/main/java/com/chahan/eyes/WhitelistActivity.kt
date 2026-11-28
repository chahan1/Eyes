package com.chahan.eyes

import android.app.Activity
import android.content.Intent
import android.content.pm.ResolveInfo
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch

/** 白名單 App：這些 App 在前景時不計算用眼時間（例如導航、投影到電視）。 */
class WhitelistActivity : Activity() {

    private lateinit var page: LinearLayout
    private lateinit var listBox: LinearLayout
    private var apps: List<Pair<String, ResolveInfo>> = emptyList()
    private var filter = ""

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        page = vbox(16)
        setContentView(ScrollView(this).apply { addView(page) })
        val pm = packageManager
        val q = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        apps = pm.queryIntentActivities(q, 0)
            .filter { it.activityInfo.packageName != packageName }
            .distinctBy { it.activityInfo.packageName }
            .map { it.loadLabel(pm).toString() to it }
            .sortedBy { it.first }
    }

    override fun onResume() {
        super.onResume()
        build()
    }

    private fun build() {
        page.removeAllViews()
        page.addView(hbox().apply {
            addView(pill("←") { finish() }.lp(end = 12))
            addView(label("白名單 App", 22f, bold = true))
        }.lp(top = 8))
        page.addView(label("勾選的 App 在畫面最上層時，暫停計算用眼時間，也不跳休息。適合導航、投影到電視、只聽聲音的 App。",
            13f, colorId = R.color.text_sub).lp(top = 6))

        if (!EyeService.hasUsage(this)) {
            page.addView(card().apply {
                background = rounded(col(R.color.card), 18f, col(R.color.warn))
                addView(label("⚠️ 需要「使用情況存取」權限", 15f, bold = true, colorId = R.color.warn))
                addView(label("App 要知道目前在用哪個 App，才能判斷白名單。只在手機內判斷，不會上傳。",
                    12f, colorId = R.color.text_sub).lp(top = 4))
                addView(pill("開啟", filled = true) {
                    startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                }.lp(top = 8))
            }.lp(w = ViewGroup.LayoutParams.MATCH_PARENT, top = 12))
        }

        page.addView(EditText(this).apply {
            hint = "搜尋 App"
            setText(filter)
            setSingleLine()
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { filter = s?.toString() ?: ""; fillList() }
            })
        }.lp(w = ViewGroup.LayoutParams.MATCH_PARENT, top = 12))

        listBox = card()
        page.addView(listBox)
        fillList()
    }

    private fun fillList() {
        listBox.removeAllViews()
        val wl = Prefs.whitelist(this)
        // 已勾選的排前面
        val shown = apps.filter { filter.isBlank() || it.first.contains(filter, ignoreCase = true) }
            .sortedBy { if (it.second.activityInfo.packageName in wl) 0 else 1 }
        for ((name, ri) in shown) {
            val pkg = ri.activityInfo.packageName
            listBox.addView(hbox().apply {
                addView(ImageView(this@WhitelistActivity).apply {
                    setImageDrawable(ri.loadIcon(packageManager))
                }.lp(w = dpi(32), h = dpi(32), end = 12))
                addView(label(name, 15f).lp(weight = 1f, w = 0))
                addView(Switch(this@WhitelistActivity).apply {
                    isChecked = pkg in wl
                    setOnCheckedChangeListener { _, v ->
                        val cur = Prefs.whitelist(this@WhitelistActivity).toMutableSet()
                        if (v) cur += pkg else cur -= pkg
                        Prefs.setWhitelist(this@WhitelistActivity, cur)
                    }
                })
            }.lp(w = ViewGroup.LayoutParams.MATCH_PARENT, top = 10))
        }
    }
}
