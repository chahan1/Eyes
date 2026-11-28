package com.chahan.eyes

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

private fun overlayType() = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

private fun Context.whiteText(size: Float, alpha: Int = 255, bold: Boolean = false) = TextView(this).apply {
    setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
    setTextColor(Color.argb(alpha, 255, 255, 255))
    gravity = Gravity.CENTER
    if (bold) typeface = Typeface.DEFAULT_BOLD
    setLineSpacing(0f, 1.25f)
}

/**
 * 全螢幕休息黑幕：倒數、引導文字、限次跳過、人聲開關；返回鍵無效。
 * host 不是 null 時（鬧鐘模式、螢幕關著或鎖著），畫面放在 RestActivity 裡，能蓋過鎖定畫面。
 */
class RestOverlay(private val svc: EyeService, private val type: Int, val host: Activity? = null) {
    private val wm = svc.getSystemService(WindowManager::class.java)
    private val h = Handler(Looper.getMainLooper())
    private var root: View? = null
    private lateinit var timeTv: TextView
    private lateinit var tipTv: TextView
    private lateinit var noteTv: TextView
    private lateinit var titleTv: TextView
    private lateinit var skipTv: TextView
    private lateinit var voiceTv: TextView
    private inner class Root(c: Context) : FrameLayout(c) {
        override fun dispatchKeyEvent(e: KeyEvent): Boolean {
            if (e.keyCode == KeyEvent.KEYCODE_BACK) return true   // 返回鍵關不掉黑幕
            return super.dispatchKeyEvent(e)
        }
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.action == MotionEvent.ACTION_DOWN) {
                if (svc.onRestTouched()) flashNote("碰到螢幕了，重新倒數。眼睛看遠處喔")
                else flashNote("休息中，眼睛離開螢幕吧")
            }
            return true
        }
    }

    @Suppress("DEPRECATION")
    fun show(): Boolean {
        if (host == null && !Settings.canDrawOverlays(svc)) return false
        val c = svc
        val r = Root(c).apply { setBackgroundColor(Color.BLACK); isFocusable = true; isFocusableInTouchMode = true }

        val box = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(c.dpi(32), 0, c.dpi(32), 0)
        }
        titleTv = c.whiteText(22f, 230, bold = true).apply {
            text = if (type == EyeService.REST_LONG)
                "🚶 起身休息 ${Prefs.int(c, "longRestMin")} 分鐘" else "👀 看遠處 ${Prefs.int(c, "microSec")} 秒"
        }
        timeTv = c.whiteText(64f, 255, bold = true).apply { setPadding(0, c.dpi(20), 0, c.dpi(20)) }
        tipTv = c.whiteText(18f, 200)
        noteTv = c.whiteText(14f, 150).apply { setPadding(0, c.dpi(24), 0, 0) }
        box.addView(titleTv); box.addView(timeTv); box.addView(tipTv); box.addView(noteTv)
        r.addView(box, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        val left = Stats.skipsLeft(c)
        skipTv = c.whiteText(14f, if (left > 0) 140 else 70).apply {
            text = if (left > 0) "跳過（今天還剩 $left 次）" else "今天的跳過次數已用完"
            setPadding(c.dpi(20), c.dpi(12), c.dpi(20), c.dpi(12))
            background = c.rounded(Color.argb(40, 255, 255, 255), 22f)
            if (left > 0) setOnClickListener { svc.skipRest() }
        }
        r.addView(skipTv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = c.dpi(64)
        })

        // 右上角：人聲開關（關掉只剩背景音樂）
        voiceTv = c.whiteText(14f, 170).apply {
            setPadding(c.dpi(16), c.dpi(10), c.dpi(16), c.dpi(10))
            background = c.rounded(Color.argb(40, 255, 255, 255), 20f)
            setOnClickListener { svc.toggleVoice(); refreshVoice() }
        }
        refreshVoice()
        r.addView(voiceTv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
            topMargin = c.dpi(48); rightMargin = c.dpi(20)
        })

        r.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_FULLSCREEN,
            PixelFormat.OPAQUE
        ).apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        if (host != null) {
            host.setContentView(r); root = r; r.requestFocus(); return true
        }
        return try {
            wm.addView(r, lp); root = r; r.requestFocus(); true
        } catch (_: Exception) { false }
    }

    private fun refreshVoice() {
        voiceTv.text = if (Prefs.bool(svc, "voice")) "🔇 關閉人聲" else "🔊 開啟人聲"
    }

    fun update(remainingMs: Long) {
        if (root == null) return
        timeTv.text = fmtClock(remainingMs)
    }

    fun setTip(s: String) { if (root != null) tipTv.text = s }

    private fun flashNote(s: String) {
        noteTv.text = s
        h.removeCallbacksAndMessages(null)
        h.postDelayed({ noteTv.text = "" }, 3000)
    }

    /** 休息完成：顯示「完成」一下再移除。 */
    fun finish() {
        if (root == null) return
        titleTv.text = "✓ 休息完成"
        timeTv.text = "😊"
        tipTv.text = "可以繼續了"
        noteTv.text = ""
        skipTv.visibility = View.GONE
        voiceTv.visibility = View.GONE
        h.removeCallbacksAndMessages(null)
        h.postDelayed({ remove() }, 1200)
    }

    fun remove() {
        h.removeCallbacksAndMessages(null)
        if (host != null) { if (root != null) try { host.finish() } catch (_: Exception) {} }
        else root?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        root = null
    }
}

/** 休息前 15 秒的上方小橫幅，可「延後 2 分鐘」（每輪一次）。不擋觸控。 */
class PrewarnBanner(private val svc: EyeService, private val type: Int, private val canDelay: Boolean) {
    private val wm = svc.getSystemService(WindowManager::class.java)
    private var root: View? = null
    private lateinit var tv: TextView

    fun show(): Boolean {
        if (host == null && !Settings.canDrawOverlays(svc)) return false
        val c = svc
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(c.dpi(16), c.dpi(10), c.dpi(10), c.dpi(10))
            background = c.rounded(Color.argb(235, 30, 34, 32), 20f)
        }
        tv = c.whiteText(14f).apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }
        row.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (canDelay) {
            val b = c.whiteText(14f, bold = true).apply {
                text = "延後 2 分"
                setPadding(c.dpi(14), c.dpi(8), c.dpi(14), c.dpi(8))
                background = c.rounded(c.col(R.color.brand), 18f)
                setOnClickListener { svc.delayRest() }
            }
            row.addView(b)
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP
            y = c.dpi(36)
            horizontalMargin = 0.03f
        }
        return try { wm.addView(row, lp); root = row; true } catch (_: Exception) { false }
    }

    fun update(leftMs: Long) {
        if (root == null) return
        val what = if (type == EyeService.REST_LONG) "長休息" else "看遠處"
        tv.text = "⏳ ${(leftMs + 999) / 1000} 秒後$what，先把手邊的事告一段落"
    }

    fun remove() {
        root?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        root = null
    }
}
