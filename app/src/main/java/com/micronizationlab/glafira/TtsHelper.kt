package com.micronizationlab.glafira

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

object TtsHelper {
    private var tts: TextToSpeech? = null
    @Volatile private var isReady = false
    @Volatile private var enabled = true
    @Volatile private var speechRate = 1f
    private var pendingText: String? = null
    private var pendingCallback: (() -> Unit)? = null
    private val utteranceIds = AtomicLong(0)
    private val callbacks = ConcurrentHashMap<String, () -> Unit>()

    fun setSpeechRate(context: Context, value: Float) {
        speechRate = value.coerceIn(0.5f, 2f)
        context.getSharedPreferences("glafira_audio", Context.MODE_PRIVATE)
            .edit().putFloat("voice_speech_rate", speechRate).apply()
        tts?.setSpeechRate(speechRate)
    }

    fun setEnabled(context: Context, value: Boolean) {
        enabled = value
        context.getSharedPreferences("glafira_audio", Context.MODE_PRIVATE)
            .edit().putBoolean("voice_output_enabled", value).apply()
        if (!value) stop()
    }

    fun init(context: Context) {
        val preferences = context.getSharedPreferences("glafira_audio", Context.MODE_PRIVATE)
        enabled = preferences.getBoolean("voice_output_enabled", true)
        speechRate = preferences.getFloat("voice_speech_rate", 1f).coerceIn(0.5f, 2f)
        if (tts != null) {
            tts?.setSpeechRate(speechRate)
            return
        }
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val result = tts?.setLanguage(Locale("ru", "RU"))
                isReady = result != TextToSpeech.LANG_MISSING_DATA &&
                    result != TextToSpeech.LANG_NOT_SUPPORTED
                if (isReady) {
                    tts?.setSpeechRate(speechRate)
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) = Unit

                        override fun onDone(utteranceId: String?) {
                            utteranceId?.let { callbacks.remove(it)?.invoke() }
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            utteranceId?.let { callbacks.remove(it)?.invoke() }
                        }
                    })
                    val text = pendingText
                    val callback = pendingCallback
                    pendingText = null
                    pendingCallback = null
                    if (text != null && enabled) speak(text, callback)
                }
            } else {
                isReady = false
                pendingText = null
                pendingCallback = null
            }
        }
    }

    fun isLanguageAvailable(): Boolean = isReady

    @Synchronized
    fun speak(text: String, onDone: (() -> Unit)? = null) {
        if (!enabled || text.isBlank()) return
        if (!isReady) {
            pendingText = text
            pendingCallback = onDone
            return
        }
        val engine = tts ?: return
        // QUEUE_FLUSH cancels older utterances, so their callbacks must not leak
        // into the completion callback for the new utterance.
        callbacks.clear()
        val utteranceId = "glafira_${utteranceIds.incrementAndGet()}"
        if (onDone != null) callbacks[utteranceId] = onDone
        val result = engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        if (result == TextToSpeech.ERROR) callbacks.remove(utteranceId)
    }

    @Synchronized
    fun stop() {
        pendingText = null
        val canceledCallbacks = (callbacks.values.toList() + listOfNotNull(pendingCallback)).distinct()
        pendingCallback = null
        callbacks.clear()
        tts?.stop()
        canceledCallbacks.forEach { it.invoke() }
    }

    @Synchronized
    fun shutdown() {
        stop()
        tts?.shutdown()
        tts = null
        isReady = false
    }
}
