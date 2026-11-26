package com.speakeasy.app.ui.screens

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.speakeasy.app.LocalApp
import com.speakeasy.app.data.AiVoiceSettings
import com.speakeasy.app.data.GeminiVoice
import com.speakeasy.app.ui.components.VSpace
import com.speakeasy.app.ui.theme.Muted

/** "🎙️ Giọng AI Gemini": on/off, the six Gemini voices, and what it needs (the AI chat's key). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AiVoiceSettingsSection() {
    val app = LocalApp.current
    val context = LocalContext.current
    val settings = app.aiVoice
    val on by settings.on.collectAsState()
    val chosen by settings.voice.collectAsState()
    val hasKey = settings.apiKey.isNotEmpty()
    val enabled = AiVoiceSettings.enabled(on, settings.apiKey)

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("🎙️ Giọng AI Gemini (tự nhiên nhất)", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        Switch(
            checked = enabled,
            modifier = Modifier.testTag("switch_ai_voice"),
            onCheckedChange = { value ->
                settings.setOn(value)
                if (value && !hasKey) {
                    Toast.makeText(context, "Cần Gemini API key (giống phần trò chuyện AI) để dùng giọng AI.", Toast.LENGTH_LONG).show()
                } else {
                    app.speaker.say(if (value) "Hi! This is the AI voice. Does it sound natural to you?" else "AI voice is off.")
                }
            },
        )
    }
    if (enabled) {
        VSpace(6.dp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GeminiVoice.VOICES.forEach { v ->
                FilterChip(
                    selected = chosen == v.id,
                    onClick = {
                        settings.setVoice(v.id)
                        app.speaker.say("Hi! This is how I sound. Shall we practise together?")
                    },
                    label = { Text(v.label) },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.testTag("chip_ai_voice_${v.id}"),
                )
            }
        }
    }
    VSpace(4.dp)
    Text(
        if (hasKey) "Đọc bằng giọng AI của Google Gemini với key của bạn, nghe như người thật. Câu nào đã nghe được lưu lại trên máy, nghe lại không tốn lượt. Hết lượt miễn phí thì app tự chuyển sang giọng thường."
        else "Cần Gemini API key (giống phần trò chuyện AI) để dùng giọng AI. Chưa có key thì app dùng giọng thường.",
        color = Muted,
        style = MaterialTheme.typography.bodySmall,
    )
}
