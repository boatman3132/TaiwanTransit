package com.louishsueh.taiwantransit.feature.bike.navigation

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.util.Locale

/** 導航語音（測試時換成只記錄文字的版本） */
interface VoiceGuide {
    fun say(text: String)
    fun stop()
}

/** 挑導航用的系統語音：手機裡有高音質的台灣中文語音就用它，沒有就用系統預設的台灣中文語音 */
object NavigationVoice {
    data class Option(val id: String, val language: String, val quality: Int)

    const val language = "zh-TW"

    /** 音質比預設語音好的台灣中文語音；沒有更好的就是 null（照系統預設） */
    fun better(options: List<Option>, than: Int): Option? =
        options.filter { it.language == language && it.quality > than }.maxByOrNull { it.quality }

    /** 在這個語音引擎上挑；需要連網的語音不用（騎車途中網路不穩） */
    fun choose(engine: TextToSpeech): Voice? {
        val voices = runCatching { engine.voices }.getOrNull().orEmpty()
            .filter { !it.isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty() }
        val best = better(voices.map { Option(it.name, it.locale.toLanguageTag(), it.quality) }, engine.voice?.quality ?: 0)
        return voices.firstOrNull { it.name == best?.id }
    }
}

/** 用系統語音唸出導航指示：播放時把使用者正在聽的音樂調小聲，唸完恢復 */
class SpeechVoiceGuide(private val context: Context) : VoiceGuide {
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val main = Handler(Looper.getMainLooper())
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes)
        .build()

    private var engine: TextToSpeech? = null
    private var isReady = false

    /** 語音引擎還沒準備好時先排著 */
    private val queue = ArrayList<String>()
    private var speaking = 0
    private var nextID = 0

    override fun say(text: String) {
        if (engine == null) start()
        if (isReady) speak(text) else queue += text
    }

    private fun start() {
        var started: TextToSpeech? = null
        // 準備好之前就停掉、又重新開始時，不理會舊的那一個
        started = TextToSpeech(context) { status -> main.post { if (engine === started) ready(status) } }
        engine = started
    }

    private fun ready(status: Int) {
        val engine = engine ?: return
        // 沒有台灣中文語音時用其他中文語音；都沒有就不唸（別的語言念不出中文），下一句再試一次
        val speaksChinese = status == TextToSpeech.SUCCESS &&
            listOf(Locale.TAIWAN, Locale.CHINA).any { engine.setLanguage(it) >= TextToSpeech.LANG_AVAILABLE }
        if (!speaksChinese) {
            engine.shutdown()
            this.engine = null
            queue.clear()
            return
        }
        engine.setAudioAttributes(attributes)
        NavigationVoice.choose(engine)?.let { engine.voice = it }
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) { main.post { finished() } }

            @Deprecated("舊版 Android 會呼叫")
            override fun onError(id: String?) { main.post { finished() } }
        })
        isReady = true
        for (text in queue) speak(text)
        queue.clear()
    }

    private fun speak(text: String) {
        val engine = engine ?: return
        audio.requestAudioFocus(focus)
        nextID += 1
        if (engine.speak(text, TextToSpeech.QUEUE_ADD, null, "nav-$nextID") == TextToSpeech.SUCCESS) speaking += 1 else release()
    }

    /** 還有下一句要唸時先不還給其他 App，音樂才不會忽大忽小 */
    private fun finished() {
        speaking = maxOf(0, speaking - 1)
        release()
    }

    private fun release() {
        if (speaking == 0) audio.abandonAudioFocusRequest(focus)
    }

    override fun stop() {
        queue.clear()
        engine?.stop()
        // 下次導航重新挑語音：剛下載的高音質語音才用得到
        engine?.shutdown()
        engine = null
        isReady = false
        speaking = 0
        release()
    }
}
