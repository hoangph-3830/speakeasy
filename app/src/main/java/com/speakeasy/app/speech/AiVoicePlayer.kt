package com.speakeasy.app.speech

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.widget.Toast
import com.speakeasy.app.data.AiVoiceSettings
import com.speakeasy.app.data.GeminiVoice
import com.speakeasy.app.data.GeminiVoiceClient
import com.speakeasy.app.data.VoiceError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Plays sentences in the Gemini AI voice. Every sentence is a WAV file in the cache dir (named by a
 * hash of voice|accent|slow|text), which doubles as the replay cache: a sentence heard once plays at
 * once with no request. The next sentence is fetched while the current one plays.
 */
class AiVoicePlayer(context: Context, val settings: AiVoiceSettings) {
    private val appContext = context.applicationContext
    private val client = GeminiVoiceClient()
    private val dir = File(appContext.cacheDir, "ai-voice")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile
    private var job: Job? = null
    private var player: MediaPlayer? = null

    // A VoiceError is shown once per app session, like the web app's toast.
    @Volatile
    private var warned = false

    val active: Boolean get() = settings.active

    /**
     * Plays [pieces] in order at the learner's [rate]. [onChunk] gets the index starting to play,
     * [onDone] runs after the last one, and [onFail] gets the index that could not be played so the
     * caller can read the rest with the device voice. All three run on the main thread and never
     * after [stop] or a newer [play].
     */
    fun play(
        pieces: List<String>,
        pitch: Float,
        slow: Boolean,
        accent: String,
        rate: Float,
        onChunk: (Int) -> Unit,
        onDone: () -> Unit,
        onFail: (Int) -> Unit,
    ) {
        stop()
        val voice = GeminiVoice.voiceForPitch(settings.voice.value, pitch)
        val speed = GeminiVoice.playbackSpeed(rate, slow)
        val fetch = { i: Int -> scope.async(Dispatchers.IO) { runCatching { file(pieces[i], voice, accent, slow) } } }
        job = scope.launch {
            var next: Deferred<Result<File>>? = if (pieces.isNotEmpty()) fetch(0) else null
            for (i in pieces.indices) {
                val failure = try {
                    val file = next!!.await().getOrThrow()
                    next = if (i + 1 < pieces.size) fetch(i + 1) else null
                    onChunk(i)
                    playFile(file, speed)
                    null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    e
                }
                if (failure != null) {
                    next?.cancel()
                    warn(failure)
                    onFail(i)
                    return@launch
                }
            }
            onDone()
        }
    }

    /** Safe from any thread; the player itself is only touched on the main thread. */
    fun stop() {
        job?.cancel()
        job = null
        scope.launch { release() }
    }

    private fun warn(e: Throwable) {
        if (e !is VoiceError || warned) return
        warned = true
        Toast.makeText(appContext, e.message, Toast.LENGTH_LONG).show()
    }

    /** The cached WAV for one sentence, asking Gemini only when it is not on disk yet. */
    private fun file(text: String, voice: String, accent: String, slow: Boolean): File {
        val target = File(dir, GeminiVoice.cacheName(voice, accent, slow, text))
        if (target.length() > 44) return target
        val wav = client.synthesize(text, settings.apiKey, voice, GeminiVoice.styleFor(accent, slow))
        dir.mkdirs()
        // Written to a temp file first, so a half-written sentence is never replayed.
        val tmp = File.createTempFile("tts", ".part", dir)
        tmp.writeBytes(wav)
        if (!tmp.renameTo(target)) {
            tmp.delete()
            throw VoiceError("Không lưu được giọng AI trên máy.")
        }
        return target
    }

    private suspend fun playFile(file: File, speed: Float) = withContext(Dispatchers.Main.immediate) {
        suspendCancellableCoroutine { cont ->
            val mp = MediaPlayer()
            player = mp
            cont.invokeOnCancellation { scope.launch { release() } }
            try {
                mp.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                mp.setDataSource(file.path)
                mp.setOnCompletionListener { if (cont.isActive) { release(); cont.resume(Unit) } }
                mp.setOnErrorListener { _, what, _ ->
                    // A broken file must not stay in the cache and fail every replay.
                    file.delete()
                    release()
                    if (cont.isActive) cont.resumeWithException(IllegalStateException("MediaPlayer error $what"))
                    true
                }
                mp.prepare()
                // Some players start as soon as a non-zero speed is set; start() then does nothing more.
                runCatching { mp.playbackParams = PlaybackParams().setSpeed(speed) }
                mp.start()
            } catch (e: Exception) {
                file.delete()
                release()
                if (cont.isActive) cont.resumeWithException(e)
            }
        }
    }

    private fun release() {
        val mp = player ?: return
        player = null
        runCatching { mp.stop() }
        mp.release()
    }
}
