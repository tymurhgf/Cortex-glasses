package com.cortex.glasses

import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

class TelegramClient(private val settings: AppSettings) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    val isConfigured: Boolean
        get() = settings.telegramBotToken.isNotEmpty() && settings.telegramChatId.isNotEmpty()

    private fun post(method: String, body: RequestBody) {
        val url = "https://api.telegram.org/bot${settings.telegramBotToken}/$method"
        http.newCall(Request.Builder().url(url).post(body).build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                val errBody = resp.body?.string().orEmpty().take(300)
                val hint = when (resp.code) {
                    401 -> "Невірний токен Telegram-бота. Перевірте його в налаштуваннях програми."
                    403 -> "Бот заблований або користувач не натиснув /start у боті. Попросіть родича відкрити бот і натиснути Start."
                    400 -> "Невірний chat_id або проблема з текстом повідомлення."
                    404 -> "Бот з таким токеном не знайдений. Перевірте токен Telegram-бота."
                    in 500..599 -> "Telegram-сервер тимчасово недоступний. Спробуйте пізніше."
                    else -> ""
                }
                throw IOException("Telegram HTTP ${resp.code}${if (hint.isNotEmpty()) " — $hint" else ""}: ${errBody}")
            }
        }
    }

    fun sendMessageToRelative(message: String, image: ByteArray?) {
        var text = "💬 Повідомлення від власника окулярів"
        if (message.isNotBlank()) text += "\n\n$message"

        if (image != null && image.isNotEmpty()) {
            post(
                "sendPhoto",
                MultipartBody.Builder().setType(MultipartBody.FORM)
                    .addFormDataPart("chat_id", settings.telegramChatId)
                    .addFormDataPart("caption", text.take(1024))
                    .addFormDataPart("photo", "photo.jpg", image.toRequestBody("image/jpeg".toMediaType()))
                    .build()
            )
        } else {
            post(
                "sendMessage",
                FormBody.Builder()
                    .add("chat_id", settings.telegramChatId)
                    .add("text", text)
                    .build()
            )
        }
    }
}
