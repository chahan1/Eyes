package com.chahan.eyes

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice

/**
 * 休息時的語音指導（TTS）與背景音樂。
 * - 語音：可選聲音、語速、音調；說話時音樂自動變小聲
 * - 音樂：鋼琴／海浪／頌缽三種循環，結束時淡出
 * - 手機在靜音／震動模式時可設定不出聲
 */
class RestAudio(private val ctx: Context, private val onReady: (() -> Unit)? = null) {

    companion object {
        val MUSIC_NAMES = listOf("柔和鋼琴", "海浪", "頌缽")
        private val MUSIC_RES = listOf(R.raw.rest_piano, R.raw.rest_waves, R.raw.rest_bowl)
    }

    private val am = ctx.getSystemService(AudioManager::class.java)
    private val h = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    var ttsReady = false
        private set
    private var player: MediaPlayer? = null
    private var focus: AudioFocusRequest? = null
    private var musicVol = 0.4f

    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    // 鬧鐘模式：走鬧鐘音量，靜音模式也會響
    private val alarmAttrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private fun alarmMode() = Prefs.bool(ctx, "alarmMode")
    private fun curAttrs() = if (alarmMode()) alarmAttrs else attrs

    init { if (Prefs.bool(ctx, "voice") || onReady != null) initTts() }

    private fun initTts() {
        if (tts != null) return
        val cb = TextToSpeech.OnInitListener { st ->
            val t = tts ?: return@OnInitListener
            if (st == TextToSpeech.SUCCESS) {
                t.setAudioAttributes(attrs)
                t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) { h.post { duck(true) } }
                    override fun onDone(id: String?) { h.post { duck(false) } }
                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) { h.post { duck(false) } }
                })
                applyVoice()
                ttsReady = true
                onReady?.invoke()
            }
        }
        // 優先用 Google 語音引擎，沒有就用系統預設
        tts = try { TextToSpeech(ctx, cb, "com.google.android.tts") } catch (_: Exception) { TextToSpeech(ctx, cb) }
    }

    /** 手機上可用的中文（台灣優先）聲音，品質高的排前面。 */
    fun chineseVoices(): List<Voice> {
        val all = try { tts?.voices?.toList() ?: emptyList() } catch (_: Exception) { emptyList() }
        val zh = all.filter { it.locale.language == "zh" || it.locale.language == "cmn" }
            .filter { !it.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) }
        return zh.sortedWith(compareBy<Voice>(
            { if (it.locale.country == "TW") 0 else 1 },
            { -it.quality },
            { it.isNetworkConnectionRequired },
            { it.name }))
    }

    /** 套用設定裡選的聲音、語速、音調。 */
    fun applyVoice() {
        val t = tts ?: return
        val want = Prefs.str(ctx, "voiceName")
        val list = chineseVoices()
        val v = list.firstOrNull { it.name == want }
            ?: list.firstOrNull { !it.isNetworkConnectionRequired }
            ?: list.firstOrNull()
        if (v != null) t.setVoice(v)
        else if (t.setLanguage(java.util.Locale.TRADITIONAL_CHINESE) < 0) t.setLanguage(java.util.Locale.CHINESE)
        t.setSpeechRate(Prefs.int(ctx, "voiceRate") / 100f)
        t.setPitch(Prefs.int(ctx, "voicePitch") / 100f)
    }

    private fun allowed(): Boolean = alarmMode() ||
        !(Prefs.bool(ctx, "silentMute") && am.ringerMode != AudioManager.RINGER_MODE_NORMAL)

    private fun duck(on: Boolean) {
        val v = if (on) musicVol * 0.35f else musicVol
        try { player?.setVolume(v, v) } catch (_: Exception) {}
    }

    private fun requestFocus() {
        if (focus != null) return
        // 暫時壓低其他 App 的聲音
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(curAttrs()).build().also { am.requestAudioFocus(it) }
    }

    private fun startMusic(type: Int) {
        stopMusicNow()
        musicVol = Prefs.int(ctx, "musicVol") / 100f
        try {
            val res = MUSIC_RES[type.coerceIn(0, MUSIC_RES.size - 1)]
            val mp = if (alarmMode()) MediaPlayer.create(ctx, res, alarmAttrs, am.generateAudioSessionId())
                     else MediaPlayer.create(ctx, res)
            player = mp?.apply {
                isLooping = true
                setVolume(0f, 0f)
                start()
            }
            // 3 秒慢慢淡入
            val p = player
            for (i in 1..15) h.postDelayed({
                if (player === p) try { val v = musicVol * i / 15f; p?.setVolume(v, v) } catch (_: Exception) {}
            }, i * 200L)
        } catch (_: Exception) { player = null }
    }

    private fun stopMusicNow() {
        player?.let { try { it.stop(); it.release() } catch (_: Exception) {} }
        player = null
    }

    fun begin() {
        if (!allowed()) return
        val voice = Prefs.bool(ctx, "voice")
        val music = Prefs.bool(ctx, "music")
        if (!voice && !music) return
        if (voice) { initTts(); if (ttsReady) { tts?.setAudioAttributes(curAttrs()); applyVoice() } }
        requestFocus()
        if (music) startMusic(Prefs.int(ctx, "musicType"))
    }

    fun say(text: String) {
        if (!Prefs.bool(ctx, "voice") || !allowed() || !ttsReady) return
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "g" + System.nanoTime())
    }

    /** 休息中按「關閉人聲」：馬上停止說話，音樂照常。 */
    fun stopVoice() {
        tts?.stop()
        duck(false)
    }

    /** 休息中按「開啟人聲」：還沒載入語音就先載入，下一句開始說。 */
    fun resumeVoice() {
        initTts()
        if (ttsReady) { tts?.setAudioAttributes(curAttrs()); applyVoice() }
        if (focus == null && allowed()) requestFocus()
    }

    /** 設定頁試聽（不管靜音模式）。 */
    fun previewVoice(text: String) {
        if (!ttsReady) return
        tts?.setAudioAttributes(attrs)
        applyVoice()
        requestFocus()
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "p" + System.nanoTime())
    }

    fun previewMusic(type: Int, ms: Long = 12_000) {
        requestFocus()
        startMusic(type)
        val p = player
        h.postDelayed({ if (player === p) end() }, ms)
    }

    fun end() {
        tts?.stop()
        player?.let { p ->
            // 音樂 2 秒慢慢淡出
            val start = musicVol
            for (i in 1..10) h.postDelayed({
                try { val v = start * (10 - i) / 10f; p.setVolume(v, v) } catch (_: Exception) {}
                if (i == 10) { try { p.stop(); p.release() } catch (_: Exception) {} }
            }, i * 200L)
        }
        player = null
        focus?.let { f -> h.postDelayed({ am.abandonAudioFocusRequest(f) }, 2200) }
        focus = null
    }

    fun shutdown() {
        end()
        tts?.shutdown(); tts = null; ttsReady = false
    }
}
