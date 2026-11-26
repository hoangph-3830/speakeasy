package com.speakeasy.app.data

import android.content.Context
import com.speakeasy.app.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * "Giọng AI Gemini" preferences, on this device only. [on] null means "on whenever a Gemini key exists".
 * The key is the AI chat's own (BuildConfig, from local.properties), never stored or logged here.
 */
class AiVoiceSettings(context: Context) {
    private val prefs = context.getSharedPreferences("ai_voice", Context.MODE_PRIVATE)

    private val _on = MutableStateFlow(if (prefs.contains("on")) prefs.getBoolean("on", false) else null)
    val on: StateFlow<Boolean?> = _on.asStateFlow()

    private val _voice = MutableStateFlow(prefs.getString("voice", null) ?: GeminiVoice.DEFAULT_VOICE)
    val voice: StateFlow<String> = _voice.asStateFlow()

    val apiKey: String get() = BuildConfig.GEMINI_API_KEY.trim()

    /** The switch as the learner sees it. */
    val enabled: Boolean get() = enabled(_on.value, apiKey)

    /** The AI voice is on, a key exists and it is not resting after running out of quota. */
    val active: Boolean get() = enabled && GeminiVoice.usable(apiKey)

    fun setOn(on: Boolean) {
        _on.value = on
        prefs.edit().putBoolean("on", on).apply()
    }

    fun setVoice(id: String) {
        _voice.value = id
        prefs.edit().putString("voice", id).apply()
    }

    companion object {
        fun enabled(on: Boolean?, apiKey: String) = on ?: apiKey.isNotBlank()
    }
}
