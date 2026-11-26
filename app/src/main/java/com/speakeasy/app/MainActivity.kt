package com.speakeasy.app

import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.speakeasy.app.data.AiSettings
import com.speakeasy.app.data.AiVoiceSettings
import com.speakeasy.app.data.ContentRepository
import com.speakeasy.app.data.DictEntry
import com.speakeasy.app.data.Dictionary
import com.speakeasy.app.data.NewsRepository
import com.speakeasy.app.data.ProgressStore
import com.speakeasy.app.data.ReviewStore
import com.speakeasy.app.reminder.ReminderScheduler
import com.speakeasy.app.speech.AiVoicePlayer
import com.speakeasy.app.speech.Speaker
import com.speakeasy.app.ui.AppNav
import com.speakeasy.app.ui.theme.SpeakEasyTheme

/** App-wide singletons; small enough that no DI framework is needed. */
class AppContainer(app: Application) {
    val content = ContentRepository(app)
    val progress = ProgressStore(app)
    val review = ReviewStore(app)
    val ai = AiSettings(app)
    val aiVoice = AiVoiceSettings(app)
    val news = NewsRepository(app)
    val dictionary = Dictionary { content.vocabWords.map(DictEntry::of) + content.allWords.map(DictEntry::of) }
    val speaker = Speaker(app).also {
        it.rate = progress.progress.value.speechRate
        it.accent = progress.progress.value.accent
        it.voiceName = progress.progress.value.voiceName
        it.ai = AiVoicePlayer(app, aiVoice)
    }
}

val LocalApp = staticCompositionLocalOf<AppContainer> { error("AppContainer not provided") }

class SpeakEasyApp : Application(), ImageLoaderFactory {
    val container by lazy { AppContainer(this) }

    // Picture-book pages never change, so cached ones are shown without asking the server again,
    // which also lets a book read once be re-read offline.
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .respectCacheHeaders(false)
        .crossfade(true)
        .build()
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as SpeakEasyApp).container
        // Keeps the daily reminder alarm in place (it is lost on force-stop); setting it again is harmless.
        container.progress.progress.value.let { if (it.reminderOn) ReminderScheduler.apply(this, true, it.reminderTime) }
        setContent {
            SpeakEasyTheme {
                CompositionLocalProvider(LocalApp provides container) {
                    AppNav()
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        (application as SpeakEasyApp).container.speaker.stop()
    }
}
