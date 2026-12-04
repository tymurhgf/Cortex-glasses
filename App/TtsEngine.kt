package com.cortex.glasses

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class TtsEngine(context: Context) : TextToSpeech.OnInitListener {
    private val ctx = context.applicationContext
    private val ready = CountDownLatch(1)
    private val lock = Any()

    @Volatile private var initOk = false
    @Volatile var ukrainianAvailable = false
        private set

    private val tts: TextToSpeech = TextToSpeech(ctx, this).apply {
        setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val r = tts.setLanguage(Locale("uk", "UA"))
            ukrainianAvailable = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
            initOk = ukrainianAvailable
            if (!ukrainianAvailable) {
                Log.w(TAG, "TTS: українська мова не встановлена на телефоні (код=$r)")
            }
            ServerState.ttsUkrainian.value = ukrainianAvailable
        } else {
            Log.e(TAG, "TTS: init failed, status=$status")
        }
        ready.countDown()
    }

    fun synthesize(text: String): ByteArray = synchronized(lock) {
        if (!ready.await(20, TimeUnit.SECONDS)) {
            throw IOException("Синтез мовлення: двигун TTS не запустився за 20 секунд")
        }
        if (!initOk) {
            throw IOException(
                if (!ukrainianAvailable) "На телефоні не встановлено український голос. Встановіть його в Налаштуваннях → Мова та введення."
                else "Синтез мовлення недоступний на цьому телефоні"
            )
        }

        val maxLen = TextToSpeech.getMaxSpeechInputLength() - 1
        val clean = text.ifBlank { "Не вдалося отримати відповідь." }.let { if (it.length > maxLen) it.take(maxLen) else it }
        val out = File(ctx.cacheDir, "tts_${System.nanoTime()}.wav")
        val id = UUID.randomUUID().toString()
        val done = CountDownLatch(1)
        var failed = false

        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                if (utteranceId == id) done.countDown()
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (utteranceId == id) { failed = true; done.countDown() }
            }
            override fun onError(utteranceId: String?, errorCode: Int) {
                if (utteranceId == id) { failed = true; done.countDown() }
            }
        })

        if (tts.synthesizeToFile(clean, Bundle(), out, id) != TextToSpeech.SUCCESS) {
            throw IOException("Не вдалося запустити синтез мовлення")
        }
        if (!done.await(30, TimeUnit.SECONDS) || failed) {
            out.delete()
            throw IOException("Помилка синтезу мовлення (тайм-аут або помилка TTS)")
        }
        if (!out.exists() || out.length() < 64) {
            out.delete()
            throw IOException(
                "Синтез мовчення повернув порожній файл. " +
                "Можливо, на телефоні не встановлено український голос."
            )
        }
        val wav = out.readBytes()
        out.delete()
        WavUtils.to16kMonoWav(wav)
    }

    fun shutdown() {
        try { tts.shutdown() } catch (_: Exception) {}
    }

    companion object { private const val TAG = "CortexTts" }
}
