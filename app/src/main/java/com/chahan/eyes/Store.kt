package com.chahan.eyes

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** 設定值（SharedPreferences）。 */
object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("eyes", Context.MODE_PRIVATE)

    // 預設值：依研究報告與使用者決定（微休息 20 分／40 秒、長休息 60 分／5 分、每天跳過 3 次）
    val DEFAULTS = mapOf(
        "microMin" to 20, "microSec" to 40,
        "longMin" to 60, "longRestMin" to 5,
        "skips" to 3, "musicVol" to 35, "musicType" to 0,
        "voiceRate" to 85, "voicePitch" to 95,
        "quietFrom" to 23 * 60, "quietTo" to 7 * 60,
    )
    val BOOL_DEFAULTS = mapOf(
        "enabled" to true, "prewarn" to true, "touchRestart" to true,
        "sound" to true, "vibrate" to true, "pauseCall" to true, "quiet" to false,
        "voice" to true, "music" to true, "silentMute" to true,
        "alarmMode" to false, "alarmScreen" to true,
    )

    fun int(c: Context, k: String) = sp(c).getInt(k, DEFAULTS[k] ?: 0)
    fun setInt(c: Context, k: String, v: Int) = sp(c).edit().putInt(k, v).apply()
    fun bool(c: Context, k: String) = sp(c).getBoolean(k, BOOL_DEFAULTS[k] ?: false)
    fun setBool(c: Context, k: String, v: Boolean) = sp(c).edit().putBoolean(k, v).apply()

    fun str(c: Context, k: String): String = sp(c).getString(k, "") ?: ""
    fun setStr(c: Context, k: String, v: String) = sp(c).edit().putString(k, v).apply()

    fun long(c: Context, k: String) = sp(c).getLong(k, 0L)
    fun setLong(c: Context, k: String, v: Long) = sp(c).edit().putLong(k, v).apply()

    fun whitelist(c: Context): Set<String> = sp(c).getStringSet("whitelist", emptySet()) ?: emptySet()
    fun setWhitelist(c: Context, v: Set<String>) = sp(c).edit().putStringSet("whitelist", HashSet(v)).apply()

    fun microMs(c: Context) = int(c, "microMin") * 60_000L
    fun microRestMs(c: Context) = int(c, "microSec") * 1000L
    fun longMs(c: Context) = int(c, "longMin") * 60_000L
    fun longRestMs(c: Context) = int(c, "longRestMin") * 60_000L

    /** 現在是否在「睡眠時段」（不跳休息）。 */
    fun inQuiet(c: Context): Boolean {
        if (!bool(c, "quiet")) return false
        val cal = Calendar.getInstance()
        val m = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val f = int(c, "quietFrom"); val t = int(c, "quietTo")
        return if (f <= t) m in f until t else (m >= f || m < t)
    }
}

/** 每日統計：亮屏時間、最長連續、完成與跳過次數。 */
object Stats {
    private fun sp(c: Context) = c.getSharedPreferences("stats", Context.MODE_PRIVATE)
    private val fmt get() = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    fun today(): String = fmt.format(Date())
    fun dayOffset(back: Int): String {
        val cal = Calendar.getInstance(); cal.add(Calendar.DAY_OF_YEAR, -back)
        return fmt.format(cal.time)
    }

    fun get(c: Context, day: String, f: String) = sp(c).getLong("${day}_$f", 0L)
    private fun add(c: Context, f: String, v: Long) {
        val k = "${today()}_$f"
        sp(c).edit().putLong(k, sp(c).getLong(k, 0L) + v).apply()
    }

    // 亮屏時間每秒都會加，先存在記憶體，每 30 秒寫一次
    private var pendingScreen = 0L
    private var pendingDay = ""
    fun addScreen(c: Context, ms: Long, contMs: Long) {
        val d = today()
        if (d != pendingDay) { flush(c); pendingDay = d }
        pendingScreen += ms
        if (pendingScreen >= 30_000) flush(c)
        val lk = "${d}_longest"
        if (contMs > sp(c).getLong(lk, 0L) + 30_000) sp(c).edit().putLong(lk, contMs).apply()
    }
    fun flush(c: Context) {
        if (pendingScreen > 0 && pendingDay.isNotEmpty()) {
            val k = "${pendingDay}_screen"
            sp(c).edit().putLong(k, sp(c).getLong(k, 0L) + pendingScreen).apply()
        }
        pendingScreen = 0
    }
    fun screenToday(c: Context): Long =
        get(c, today(), "screen") + if (pendingDay == today()) pendingScreen else 0L

    fun microDone(c: Context) = add(c, "micro", 1)
    fun longDone(c: Context) = add(c, "long", 1)
    fun skipped(c: Context) = add(c, "skip", 1)
    fun skipsLeft(c: Context) = (Prefs.int(c, "skips") - get(c, today(), "skip")).coerceAtLeast(0L).toInt()
}

fun fmtMin(ms: Long): String {
    val m = (ms / 60_000).coerceAtLeast(0)
    return if (m >= 60) "${m / 60} 小時 ${m % 60} 分" else "$m 分"
}

/** 牆上時間 → 「14:05」 */
fun fmtHm(wallMs: Long): String = SimpleDateFormat("HH:mm", Locale.US).format(Date(wallMs))

fun fmtClock(ms: Long): String {
    val s = ((ms + 999) / 1000).coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}
