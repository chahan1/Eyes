package com.chahan.eyes

import android.app.Activity
import android.os.Bundle
import android.view.WindowManager

/**
 * 鬧鐘模式用：螢幕關著或鎖著時，點亮螢幕、蓋過鎖定畫面顯示休息黑幕。
 * 畫面內容由 EyeService 透過 RestOverlay(host = this) 放進來。
 */
class RestActivity : Activity() {

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val svc = EyeService.instance
        if (svc == null || !svc.attachActivity(this)) finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { /* 返回鍵關不掉 */ }

    override fun onDestroy() {
        EyeService.instance?.detachActivity(this)
        super.onDestroy()
    }
}
