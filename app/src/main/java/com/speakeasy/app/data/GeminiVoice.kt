package com.speakeasy.app.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Base64

/** A failure the learner should hear about (bad key, quota used up, too slow); the caller falls back to the device voice. */
class VoiceError(message: String) : Exception(message)

/** One TTS model and the API shape it answers on: "interactions" (current) or "generate" (legacy generateContent). */
data class TtsModel(val api: String, val model: String)

data class AiVoice(val id: String, val label: String, val female: Boolean)

data class TtsRequest(val url: String, val body: JsonObject)

data class FoundAudio(val data: String, val mime: String)

/**
 * "Giọng AI Gemini": the pure parts of natural speech from Gemini TTS (request shapes, finding the
 * audio in a response, WAV wrapping, voices per story character). Network and playback live elsewhere.
 */
object GeminiVoice {
    private const val BASE = "https://generativelanguage.googleapis.com/v1beta"

    /** Newest first; the first that answers is remembered by the client. */
    val MODELS = listOf(
        TtsModel("interactions", "gemini-3.8-flash-tts"),
        TtsModel("interactions", "gemini-3.8-flash-lite-tts"),
        TtsModel("generate", "gemini-2.5-flash-preview-tts"),
    )

    val VOICES = listOf(
        AiVoice("Kore", "Kore · nữ, rõ ràng", true),
        AiVoice("Erinome", "Erinome · nữ, trong trẻo", true),
        AiVoice("Sulafat", "Sulafat · nữ, ấm áp", true),
        AiVoice("Charon", "Charon · nam, truyền cảm", false),
        AiVoice("Iapetus", "Iapetus · nam, rõ ràng", false),
        AiVoice("Achird", "Achird · nam, thân thiện", false),
    )

    const val DEFAULT_VOICE = "Kore"

    /** After a quota error (HTTP 429) the AI voice rests this long instead of failing every sentence. */
    const val REST_MS = 10 * 60_000L

    @Volatile
    var pausedUntil = 0L

    /** True while the AI voice should be tried at all: a key exists and it is not resting after a 429. */
    fun usable(apiKey: String, now: Long = System.currentTimeMillis()) = apiKey.isNotBlank() && now > pausedUntil

    /** Story characters keep different voices: a low pitch gets a man's voice, a high one a woman's. */
    fun voiceForPitch(chosen: String, pitch: Float = 1f): String {
        val me = VOICES.firstOrNull { it.id == chosen } ?: VOICES.first()
        if (pitch < 0.95f) return if (me.female) "Charon" else me.id
        if (pitch > 1.1f) return if (me.female) me.id else "Kore"
        return me.id
    }

    fun styleFor(accent: String, slow: Boolean) =
        "natural, warm and clear, like a friendly English teacher, ${if (accent == "UK") "British" else "American"} accent" +
            if (slow) ", speaking slowly and carefully" else ""

    /** The AI voice already speaks at a natural pace; the learner's rate is applied around it. */
    fun playbackSpeed(rate: Float, slow: Boolean) = if (slow) 0.9f else (rate / 0.9f).coerceIn(0.6f, 1.3f)

    /** Cache file name for one sentence, so a sentence heard once replays with no request. */
    fun cacheName(voice: String, accent: String, slow: Boolean, text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest("$voice|$accent|${if (slow) 1 else 0}|$text".toByteArray())
        return digest.joinToString("") { "%02x".format(it) } + ".wav"
    }

    fun requestFor(m: TtsModel, text: String, voice: String, style: String): TtsRequest =
        if (m.api == "interactions") TtsRequest(
            "$BASE/interactions",
            buildJsonObject {
                put("model", m.model)
                putJsonArray("input") {
                    addJsonObject {
                        put("type", "user_input")
                        putJsonArray("content") {
                            addJsonObject {
                                put("type", "text")
                                put("text", text)
                                putJsonArray("annotations") { addJsonObject { put("type", "speech_metadata"); put("style", style) } }
                            }
                        }
                    }
                }
                putJsonObject("response_format") { put("type", "audio"); put("mime_type", "audio/wav") }
                putJsonObject("generation_config") { putJsonArray("speech_config") { addJsonObject { put("voice", voice) } } }
            },
        ) else TtsRequest(
            "$BASE/models/${m.model}:generateContent",
            buildJsonObject {
                putJsonArray("contents") {
                    addJsonObject { putJsonArray("parts") { addJsonObject { put("text", "Say in a $style voice: $text") } } }
                }
                putJsonObject("generationConfig") {
                    putJsonArray("responseModalities") { add("AUDIO") }
                    putJsonObject("speechConfig") {
                        putJsonObject("voiceConfig") { putJsonObject("prebuiltVoiceConfig") { put("voiceName", voice) } }
                    }
                }
            },
        )

    private val audioMime = Regex("audio|l16|pcm|wav", RegexOption.IGNORE_CASE)

    /** The first base64 audio in a response, whatever the API shape ({ data, mimeType|mime_type }). */
    fun findAudio(node: JsonElement?): FoundAudio? = when (node) {
        is JsonObject -> {
            val mime = node.str("mimeType") ?: node.str("mime_type") ?: ""
            val data = node.str("data")
            if (data != null && data.length > 100 && (audioMime.containsMatchIn(mime) || data.startsWith("UklGR"))) FoundAudio(data, mime)
            else node.values.firstNotNullOfOrNull { findAudio(it) }
        }
        is JsonArray -> node.firstNotNullOfOrNull { findAudio(it) }
        else -> null
    }

    private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    /** A 44-byte RIFF header for 16-bit mono PCM, so raw audio/L16 plays as a WAV file. */
    fun wavHeader(byteLength: Int, sampleRate: Int = 24000): ByteArray =
        ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + byteLength); put("WAVE".toByteArray()); put("fmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(sampleRate)
            putInt(sampleRate * 2); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(byteLength)
        }.array()

    private val rateParam = Regex("""rate=(\d+)""")

    /** Audio bytes as a playable WAV; raw PCM gets a header (rate from the mime type), WAV is kept as it is. */
    fun toWav(base64: String, mime: String): ByteArray {
        val bytes = Base64.getMimeDecoder().decode(base64)
        val isWav = bytes.size >= 4 && bytes[0] == 0x52.toByte() && bytes[1] == 0x49.toByte() &&
            bytes[2] == 0x46.toByte() && bytes[3] == 0x46.toByte() // "RIFF"
        if (isWav) return bytes
        val rate = rateParam.find(mime)?.groupValues?.get(1)?.toIntOrNull() ?: 24000
        return wavHeader(bytes.size, rate) + bytes
    }
}
