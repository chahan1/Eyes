package com.chahan.eyes

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * 休息腳本：第幾秒說哪一句。以「看遠處」「完整眨眼」為主，眼球運動放中間當放鬆。
 * 眼球運動用語音帶，眼睛不必看螢幕。
 */
object Guide {
    fun script(type: Int, durSec: Int): List<Pair<Int, String>> {
        val s = mutableListOf<Pair<Int, String>>()
        if (type == EyeService.REST_LONG) {
            s += 0 to "長休息開始。放下手機，站起來走一走"
            val cycle = listOf(
                "到窗邊或戶外，看最遠的地方，停留一下",
                "慢慢、完整地眨眼，眨十次",
                "眼睛往左看", "往右看", "往上看", "往下看", "回到遠方，放鬆",
                "轉轉肩膀，伸展一下脖子",
                "深呼吸，吸氣，吐氣",
                "閉上眼睛休息一下",
                "睜開眼睛，再看向遠方",
            )
            val gaps = listOf(15, 15, 4, 4, 4, 4, 10, 15, 12, 15, 15)  // 每句之後隔幾秒
            var t = 12
            var i = 0
            while (t < durSec - 20) {
                s += t to cycle[i % cycle.size]
                t += gaps[i % gaps.size]
                i++
            }
            s += (durSec - 15).coerceAtLeast(1) to "休息快結束了，再看一次遠方"
        } else {
            val base = listOf(
                0 to "看向遠方，六公尺以外",
                8 to "慢慢、完整地眨眼",
                17 to "眼睛往左看",
                20 to "往右看",
                23 to "往上看",
                26 to "往下看",
                30 to "再看回遠方，放鬆",
                40 to "閉上眼睛，休息一下",
                55 to "睜開眼睛，看向遠方",
                65 to "慢慢眨眼",
                75 to "眼睛往左看", 78 to "往右看", 81 to "往上看", 84 to "往下看",
                88 to "回到遠方，放鬆",
                100 to "深呼吸，再看遠一點",
            )
            s += base.filter { it.first == 0 || it.first <= durSec - 5 }
        }
        return s
    }
}

/** 休息時的語音指導（TTS）與背景音樂。手機在靜音／震動模式時可設定不出聲。 */
class RestAudio(private val ctx: Context) {
    private val am = ctx.getSystemService(AudioManager::class.java)
    private val h = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var player: MediaPlayer? = null
    private var focus: AudioFocusRequest? = null

    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    init { if (Prefs.bool(ctx, "voice")) initTts() }

    private fun initTts() {
        if (tts != null) return
        val cb = TextToSpeech.OnInitListener { st ->
            val t = tts ?: return@OnInitListener
            if (st == TextToSpeech.SUCCESS) {
                val r = t.setLanguage(Locale.TRADITIONAL_CHINESE)
                if (r < 0) t.setLanguage(Locale.CHINESE)
                t.setAudioAttributes(attrs)
                t.setSpeechRate(0.9f)
                ttsReady = true
            }
        }
        // 優先用 Google 語音引擎，沒有就用系統預設
        tts = try { TextToSpeech(ctx, cb, "com.google.android.tts") } catch (_: Exception) { TextToSpeech(ctx, cb) }
    }

    private fun allowed(): Boolean =
        !(Prefs.bool(ctx, "silentMute") && am.ringerMode != AudioManager.RINGER_MODE_NORMAL)

    fun begin() {
        if (!allowed()) return
        val voice = Prefs.bool(ctx, "voice")
        val music = Prefs.bool(ctx, "music")
        if (!voice && !music) return
        if (voice) initTts()
        // 暫時壓低其他 App 的聲音
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs).build().also { am.requestAudioFocus(it) }
        if (music) {
            try {
                player = MediaPlayer.create(ctx, R.raw.rest_music)?.apply {
                    isLooping = true
                    val v = Prefs.int(ctx, "musicVol") / 100f
                    setVolume(v, v)
                    start()
                }
            } catch (_: Exception) { player = null }
        }
    }

    fun say(text: String) {
        if (!Prefs.bool(ctx, "voice") || !allowed() || !ttsReady) return
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "g" + System.nanoTime())
    }

    fun end() {
        tts?.stop()
        player?.let { p ->
            // 音樂慢慢淡出
            val start = Prefs.int(ctx, "musicVol") / 100f
            for (i in 1..10) h.postDelayed({
                try { val v = start * (10 - i) / 10f; p.setVolume(v, v) } catch (_: Exception) {}
                if (i == 10) { try { p.stop(); p.release() } catch (_: Exception) {} }
            }, i * 100L)
        }
        player = null
        focus?.let { f -> h.postDelayed({ am.abandonAudioFocusRequest(f) }, 1200) }
        focus = null
    }

    fun shutdown() {
        end()
        tts?.shutdown(); tts = null; ttsReady = false
    }
}
