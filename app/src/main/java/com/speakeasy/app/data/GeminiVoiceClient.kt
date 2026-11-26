package com.speakeasy.app.data

import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit

/** Asks Gemini TTS for one sentence; blocking, so call it on a background dispatcher. */
class GeminiVoiceClient {

    // 20 s per model: a slow one must not hold a lesson up, the next model gets its own try.
    private val http = OkHttpClient.Builder()
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var workingModel: TtsModel? = null

    /** WAV bytes for [text], or a [VoiceError] the caller shows once and then falls back from. */
    fun synthesize(text: String, apiKey: String, voice: String, style: String): ByteArray {
        if (!GeminiVoice.usable(apiKey)) throw VoiceError("Giọng AI đang tạm nghỉ, dùng giọng thường.")
        val models = listOfNotNull(workingModel) + (GeminiVoice.MODELS - setOfNotNull(workingModel))
        var last = "Giọng AI chưa trả lời."
        for (m in models) {
            val req = GeminiVoice.requestFor(m, text, voice, style)
            val request = Request.Builder()
                .url(req.url)
                .header("x-goog-api-key", apiKey)
                .post(req.body.toString().toRequestBody(JSON_TYPE))
                .build()
            val (code, body) = try {
                http.newCall(request).execute().use { it.code to it.body?.string().orEmpty() }
            } catch (e: IOException) {
                // A timeout or a dropped connection is the network, not the model: trying the next
                // model would only keep the learner waiting longer before the device voice reads it.
                throw VoiceError(if (e is InterruptedIOException) "Giọng AI phản hồi quá chậm." else "Không kết nối được giọng AI.")
            }
            when (val outcome = outcome(code, body)) {
                is Outcome.Fail -> throw outcome.error
                is Outcome.Skip -> last = "${outcome.reason} (${m.model})."
                is Outcome.Audio -> {
                    workingModel = m
                    return GeminiVoice.toWav(outcome.audio.data, outcome.audio.mime)
                }
            }
        }
        throw VoiceError(last)
    }

    sealed interface Outcome {
        data class Audio(val audio: FoundAudio) : Outcome
        /** This model did not work; try the next one. */
        data class Skip(val reason: String) : Outcome
        /** Stop trying: no other model will do better. */
        data class Fail(val error: VoiceError) : Outcome
    }

    companion object {
        private val JSON_TYPE = "application/json".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }

        /** What one HTTP answer means; a 429 also rests the AI voice for [GeminiVoice.REST_MS]. */
        fun outcome(code: Int, body: String, now: Long = System.currentTimeMillis()): Outcome = when {
            code == 429 -> {
                GeminiVoice.pausedUntil = now + GeminiVoice.REST_MS
                Outcome.Fail(VoiceError("Giọng AI đã hết lượt miễn phí, tạm dùng giọng thường."))
            }
            (code == 400 || code == 403) && body.contains("api key", ignoreCase = true) ->
                Outcome.Fail(VoiceError("Gemini API key không hợp lệ."))
            code !in 200..299 -> Outcome.Skip("Giọng AI lỗi $code")
            else -> runCatching { GeminiVoice.findAudio(json.parseToJsonElement(body)) }.getOrNull()
                ?.let { Outcome.Audio(it) } ?: Outcome.Skip("Giọng AI không trả về âm thanh")
        }
    }
}
