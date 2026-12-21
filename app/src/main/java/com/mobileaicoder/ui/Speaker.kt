package com.mobileaicoder.ui

import android.app.Application
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import java.io.File

/** Reads text aloud: Android's built-in voice, or MP3 audio from a cloud voice API. */
class Speaker(private val app: Application) {
    private var tts: TextToSpeech? = null
    private var ready = false
    private var pending: String? = null
    private var player: MediaPlayer? = null

    fun speakSystem(text: String) {
        val t = clean(text); if (t.isBlank()) return
        if (tts == null) tts = TextToSpeech(app) { st -> ready = st == TextToSpeech.SUCCESS; if (ready) pending?.let { tts?.speak(it, TextToSpeech.QUEUE_FLUSH, null, "a") }; pending = null }
        if (ready) tts?.speak(t, TextToSpeech.QUEUE_FLUSH, null, "a") else pending = t
    }

    fun playMp3(bytes: ByteArray) {
        val f = File(app.cacheDir, "speech.mp3").also { it.writeBytes(bytes) }
        player?.release()
        player = MediaPlayer().apply { setDataSource(f.path); prepare(); start() }
    }

    fun stop() { tts?.stop(); player?.release(); player = null }

    companion object {
        /** Removes code blocks and markdown marks so the voice does not read symbols. */
        fun clean(text: String) = text.replace(Regex("```.*?```", RegexOption.DOT_MATCHES_ALL), " (code) ").replace(Regex("[*_#`>|]"), "").take(3000)
    }
}
