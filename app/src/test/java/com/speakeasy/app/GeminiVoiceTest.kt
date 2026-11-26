package com.speakeasy.app

import com.speakeasy.app.data.AiVoiceSettings
import com.speakeasy.app.data.FoundAudio
import com.speakeasy.app.data.GeminiVoice
import com.speakeasy.app.data.GeminiVoiceClient
import com.speakeasy.app.data.GeminiVoiceClient.Outcome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

class GeminiVoiceTest {
    @After
    fun wakeVoice() {
        GeminiVoice.pausedUntil = 0L
    }

    private fun JsonObject.obj(key: String) = getValue(key).jsonObject
    private fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content

    @Test
    fun bothRequestShapes() {
        val (now, _, legacy) = GeminiVoice.MODELS
        val a = GeminiVoice.requestFor(now, "Hello there.", "Kore", GeminiVoice.styleFor("UK", true))
        assertTrue(a.url.endsWith("/v1beta/interactions"))
        assertEquals("gemini-3.8-flash-tts", a.body.str("model"))
        val content = a.body.getValue("input").jsonArray[0].jsonObject.getValue("content").jsonArray[0].jsonObject
        assertEquals("Hello there.", content.str("text")) // the transcript stays verbatim
        val style = content.getValue("annotations").jsonArray[0].jsonObject.str("style")
        assertTrue(style, style.contains("British accent, speaking slowly"))
        assertEquals("[{\"voice\":\"Kore\"}]", a.body.obj("generation_config").getValue("speech_config").toString())
        assertEquals("audio/wav", a.body.obj("response_format").str("mime_type"))

        val b = GeminiVoice.requestFor(legacy, "Hi", "Charon", GeminiVoice.styleFor("US", false))
        assertTrue(b.url.endsWith("/models/gemini-2.5-flash-preview-tts:generateContent"))
        val config = b.body.obj("generationConfig")
        assertEquals("[\"AUDIO\"]", config.getValue("responseModalities").toString())
        assertEquals("Charon", config.obj("speechConfig").obj("voiceConfig").obj("prebuiltVoiceConfig").str("voiceName"))
        assertTrue(GeminiVoice.styleFor("US", false).endsWith("American accent"))
    }

    @Test
    fun findsAudioInAnyShape() {
        val pcm = "A".repeat(400)
        val wav = "UklGR" + "A".repeat(400)
        val json = Json
        val legacy = json.parseToJsonElement("""{"candidates":[{"content":{"parts":[{"inlineData":{"mimeType":"audio/L16;codec=pcm;rate=24000","data":"$pcm"}}]}}]}""")
        assertEquals(FoundAudio(pcm, "audio/L16;codec=pcm;rate=24000"), GeminiVoice.findAudio(legacy))
        val now = json.parseToJsonElement("""{"steps":[{"content":[{"type":"text","text":"x"},{"type":"audio","mime_type":"audio/wav","data":"$wav"}]}]}""")
        assertEquals(FoundAudio(wav, "audio/wav"), GeminiVoice.findAudio(now))
        assertNull(GeminiVoice.findAudio(json.parseToJsonElement("""{"candidates":[{"content":{"parts":[{"text":"no audio"}]}}]}""")))
        // Short data, or long data that is neither audio-typed nor a RIFF file, is not audio.
        assertNull(GeminiVoice.findAudio(json.parseToJsonElement("""{"mimeType":"audio/wav","data":"${"A".repeat(100)}"}""")))
        assertNull(GeminiVoice.findAudio(json.parseToJsonElement("""{"mimeType":"image/png","data":"$pcm"}""")))
    }

    @Test
    fun wrapsRawPcmInAWavHeader() {
        val h = GeminiVoice.wavHeader(48000, 24000)
        val ascii = { from: Int, to: Int -> String(h.copyOfRange(from, to)) }
        assertEquals(listOf(44, "RIFF", "WAVE", "data"), listOf(h.size, ascii(0, 4), ascii(8, 12), ascii(36, 40)))
        val view = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(listOf(48036, 24000, 16, 48000), listOf(view.getInt(4), view.getInt(24), view.getShort(34).toInt(), view.getInt(40)))

        val b64 = { bytes: ByteArray -> Base64.getEncoder().encodeToString(bytes) }
        val raw = GeminiVoice.toWav(b64(ByteArray(100)), "audio/L16;rate=16000")
        assertEquals(144, raw.size)
        assertEquals(16000, ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).getInt(24))
        val noRate = GeminiVoice.toWav(b64(ByteArray(10)), "audio/pcm")
        assertEquals(24000, ByteBuffer.wrap(noRate).order(ByteOrder.LITTLE_ENDIAN).getInt(24))
        val whole = GeminiVoice.wavHeader(4) + byteArrayOf(1, 2, 3, 4)
        assertArrayEquals(whole, GeminiVoice.toWav(b64(whole), "audio/wav")) // already a WAV: no second header
    }

    @Test
    fun voicesPerCharacter() {
        val v = GeminiVoice::voiceForPitch
        assertEquals(listOf("Kore", "Charon", "Kore"), listOf(v("Kore", 1f), v("Kore", 0.8f), v("Kore", 1.3f)))
        assertEquals(listOf("Iapetus", "Kore", "Kore"), listOf(v("Iapetus", 0.8f), v("Iapetus", 1.3f), v("Nope", 1f)))
        // The edges themselves keep the learner's voice.
        assertEquals(listOf("Kore", "Iapetus"), listOf(v("Kore", 0.95f), v("Iapetus", 1.1f)))
        assertEquals(6, GeminiVoice.VOICES.size)
    }

    @Test
    fun playbackSpeedFollowsTheLearnersRate() {
        assertEquals(0.9f, GeminiVoice.playbackSpeed(1.3f, slow = true), 1e-4f)
        assertEquals(1f, GeminiVoice.playbackSpeed(0.9f, slow = false), 1e-4f)
        assertEquals(0.6f, GeminiVoice.playbackSpeed(0.5f, slow = false), 1e-4f)
        assertEquals(1.3f, GeminiVoice.playbackSpeed(1.3f, slow = false), 1e-4f)
    }

    @Test
    fun cacheNameDependsOnEveryPart() {
        val base = GeminiVoice.cacheName("Kore", "US", false, "Hi")
        assertTrue(base.matches(Regex("[0-9a-f]{64}\\.wav")))
        assertEquals(base, GeminiVoice.cacheName("Kore", "US", false, "Hi"))
        val others = listOf(
            GeminiVoice.cacheName("Charon", "US", false, "Hi"),
            GeminiVoice.cacheName("Kore", "UK", false, "Hi"),
            GeminiVoice.cacheName("Kore", "US", true, "Hi"),
            GeminiVoice.cacheName("Kore", "US", false, "Hi!"),
        )
        assertFalse(base in others)
        assertEquals(4, others.toSet().size)
    }

    @Test
    fun usableOnlyWithAKeyAndNotResting() {
        assertFalse(GeminiVoice.usable(""))
        assertFalse(GeminiVoice.usable("  "))
        assertTrue(GeminiVoice.usable("key"))
        // null means "on whenever a key exists"; an explicit choice wins.
        assertTrue(AiVoiceSettings.enabled(null, "key"))
        assertFalse(AiVoiceSettings.enabled(null, ""))
        assertFalse(AiVoiceSettings.enabled(false, "key"))
        assertTrue(AiVoiceSettings.enabled(true, ""))
    }

    @Test
    fun quotaErrorRestsTheVoiceForTenMinutes() {
        val now = 1_000_000L
        val out = GeminiVoiceClient.outcome(429, "", now)
        assertTrue(out is Outcome.Fail)
        assertFalse(GeminiVoice.usable("key", now + GeminiVoice.REST_MS - 1))
        assertTrue(GeminiVoice.usable("key", now + GeminiVoice.REST_MS + 1))
    }

    @Test
    fun httpAnswersMapToFailSkipOrAudio() {
        val bad = GeminiVoiceClient.outcome(400, """{"error":{"message":"API key not valid."}}""")
        assertEquals("Gemini API key không hợp lệ.", (bad as Outcome.Fail).error.message)
        assertTrue(GeminiVoiceClient.outcome(400, "bad request") is Outcome.Skip)
        assertTrue(GeminiVoiceClient.outcome(404, "not found") is Outcome.Skip)
        assertTrue(GeminiVoiceClient.outcome(503, "") is Outcome.Skip)
        assertTrue(GeminiVoiceClient.outcome(200, "not json") is Outcome.Skip)
        assertTrue(GeminiVoiceClient.outcome(200, """{"candidates":[]}""") is Outcome.Skip)
        val pcm = "A".repeat(400)
        val ok = GeminiVoiceClient.outcome(200, """{"x":{"mimeType":"audio/L16;rate=24000","data":"$pcm"}}""")
        assertEquals(pcm, (ok as Outcome.Audio).audio.data)
        assertTrue(GeminiVoice.usable("key")) // only a 429 rests the voice
    }
}
