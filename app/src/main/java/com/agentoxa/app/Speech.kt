package com.agentoxa.app

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/** Oxa's mouth: Bengali text-to-speech, if the phone has a Bengali voice. */
object Speech {
    private var tts: TextToSpeech? = null
    private var ready = false

    fun init(context: Context) {
        if (tts != null) return
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val result = tts?.setLanguage(Locale("bn", "BD"))
                ready = result != TextToSpeech.LANG_MISSING_DATA &&
                    result != TextToSpeech.LANG_NOT_SUPPORTED
                if (!ready) {
                    // Some phones expose generic Bengali instead of bn-BD.
                    val fallback = tts?.setLanguage(Locale("bn"))
                    ready = fallback != TextToSpeech.LANG_MISSING_DATA &&
                        fallback != TextToSpeech.LANG_NOT_SUPPORTED
                }
            }
        }
    }

    fun speakBengali(text: String) {
        if (!ready || text.isBlank()) return
        tts?.speak(text, TextToSpeech.QUEUE_ADD, null, "oxa-${System.nanoTime()}")
    }

    fun stop() {
        tts?.stop()
    }
}
