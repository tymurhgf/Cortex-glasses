package com.cortex.glasses

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

class GlassesApi(context: Context, private val tts: TtsEngine) {
    private val settings = AppSettings(context)
    private val gemini = MultiAiClient(settings)
    private val people = PeopleStore(context)
    private val telegram = TelegramClient(settings)


    private class TranscriptionError(msg: String) : Exception(msg)

    fun handle(req: HttpRequest): HttpResponse {
        ServerState.glassesSeen(req.remoteIp)
        val path = req.path.trimEnd('/')
        val post = req.method == "POST"
        return try {
            when {
                path == "/api/health" -> HttpResponse.json(200, JSONObject().put("status", "ok"))
                path == "/api/say" && post -> say(req)
                path == "/api/read-text" && post -> readText(req)
                path == "/api/ask" && post -> ask(req)
                path == "/api/describe" && post -> describe(req)
                path == "/api/remember-person" && post -> rememberPerson(req)
                path == "/api/command" && post -> command(req)
                path == "/api/call-relative" && post -> callRelative(req)
                path == "/api/people" && req.method == "GET" ->
                    HttpResponse.json(200, JSONObject().put("people", JSONArray(people.list())))

                path.startsWith("/api/people/") && req.method == "DELETE" -> {
                    val name = path.removePrefix("/api/people/")
                    if (!people.remove(name)) HttpResponse.json(
                        404,
                        JSONObject().put("error", "людину не знайдено")
                    )
                    else audio("Я забув $name.")
                }

                else -> HttpResponse.json(404, JSONObject().put("error", "not found"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "unhandled", e)
            safeAudio("Сталася технічна помилка. Спробуйте ще раз.")
        }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun audio(text: String, extra: Map<String, String?> = emptyMap()): HttpResponse {
        val wav = tts.synthesize(text)
        ServerState.log("🔊 $text")
        val headers = LinkedHashMap<String, String>()
        headers["X-Speak-Text"] = enc(text)
        extra.forEach { (k, v) -> if (!v.isNullOrEmpty()) headers[k] = enc(v) }
        return HttpResponse(200, "audio/wav", wav, headers)
    }

    private fun safeAudio(text: String): HttpResponse = try {
        audio(text)
    } catch (e: Exception) {
        Log.e(TAG, "safeAudio failed", e)
        HttpResponse.json(500, JSONObject().put("error", text).put("detail", e.message ?: ""))
    }

    private fun image(req: HttpRequest): ByteArray? = req.file("image")?.data

    private fun badRequest(msg: String) = HttpResponse.json(400, JSONObject().put("error", msg))

    private fun textField(req: HttpRequest, name: String): String {
        val direct = req.field(name)?.trim()
        if (!direct.isNullOrEmpty()) return direct
        val audioPart = req.file("${name}_audio") ?: return ""
        val mime = audioPart.contentType?.takeIf { it.isNotBlank() } ?: "audio/wav"
        return try {
            gemini.transcribeAudio(audioPart.data, mime).also { ServerState.log("🎤 $it") }
        } catch (e: Exception) {
            Log.e(TAG, "transcribe failed", e)
            throw TranscriptionError("[$mime, ${audioPart.data.size}B] ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun resizeJpegForFaceCheck(rawBytes: ByteArray, maxSide: Int = 320): ByteArray {
        val bmp = android.graphics.BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: return rawBytes
        val scale = maxSide.toFloat() / maxOf(bmp.width, bmp.height)
        if (scale >= 1f) {
            bmp.recycle()
            return rawBytes
        }
        val w = (bmp.width * scale).toInt().coerceAtLeast(64)
        val h = (bmp.height * scale).toInt().coerceAtLeast(64)
        val scaled = android.graphics.Bitmap.createScaledBitmap(bmp, w, h, true)
        bmp.recycle()
        val out = java.io.ByteArrayOutputStream()
        scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 75, out)
        scaled.recycle()
        return out.toByteArray()
    }

    private fun identify(img: ByteArray): String? {
        val refs = people.referencePhotos()
        if (refs.isEmpty()) return null
        return try {
            val lightImg = resizeJpegForFaceCheck(img, 360)
            val lightRefs = refs.takeLast(5).map { (name, photoBytes) ->
                name to resizeJpegForFaceCheck(photoBytes, 320)
            }
            gemini.identifyPerson(lightImg, lightRefs)
        } catch (_: Exception) {
            null
        }
    }


    private fun noKey(): HttpResponse? =
        if (!gemini.hasProviders()) safeAudio("Програму на телефоні ще не налаштовано. Немає ключа штучного інтелекту.") else null


    private fun say(req: HttpRequest): HttpResponse {
        val text = req.field("text")?.trim().orEmpty()
        if (text.isEmpty()) return badRequest("поле 'text' обов'язкове")
        return audio(text)
    }

    private fun readText(req: HttpRequest): HttpResponse {
        val img = image(req) ?: return badRequest("поле 'image' обов'язкове")
        noKey()?.let { return it }
        return try {
            audio(gemini.readTextFromImage(img))
        } catch (e: Exception) {
            Log.e(TAG, "read-text", e)
            safeAudio("Не вдалося прочитати текст. Спробуйте ще раз.")
        }
    }

    private fun ask(req: HttpRequest): HttpResponse {
        val img = image(req) ?: return badRequest("поле 'image' обов'язкове")
        noKey()?.let { return it }
        val heard = try {
            textField(req, "question")
        } catch (e: TranscriptionError) {
            return safeAudio("Не розпізнав мовлення. Спробуйте ще раз.")
        }
        val question = heard.ifEmpty { "Що знаходиться перед камерою?" }
        val person = identify(img)
        return try {
            audio(
                gemini.answerQuestion(img, question, person),
                mapOf("X-Recognized-Person" to person)
            )
        } catch (e: Exception) {
            Log.e(TAG, "ask", e)
            safeAudio("Не вдалося обробити питання. Спробуйте ще раз.")
        }
    }

    private fun describe(req: HttpRequest): HttpResponse {
        val img = image(req) ?: return badRequest("поле 'image' обов'язкове")
        noKey()?.let { return it }
        val person = identify(img)
        return try {
            audio(gemini.describeScene(img, person), mapOf("X-Recognized-Person" to person))
        } catch (e: Exception) {
            Log.e(TAG, "describe", e)
            safeAudio("Не вдалося описати зображення. Спробуйте ще раз.")
        }
    }

    private fun rememberPerson(req: HttpRequest): HttpResponse {
        val img = image(req) ?: return badRequest("поле 'image' обов'язкове")
        val name = try {
            textField(req, "name")
        } catch (e: TranscriptionError) {
            return safeAudio("Не розпізнав мовлення. Спробуйте ще раз.")
        }
        if (name.isEmpty()) return badRequest("поле 'name' або 'name_audio' обов'язкове")
        people.add(name, resizeJpegForFaceCheck(img, 480))
        return audio("Добре, я запам'ятав $name.", mapOf("X-Person-Name" to name))
    }

    private fun shouldIdentifyPerson(question: String): Boolean {
        val q = question.lowercase()
        val personKeywords = listOf(
            "хто", "людин", "чоловік", "жінк", "хлопец", "дівчин",
            "дитин", "знайом", "поруч", "переді", "опиши", "бачиш", "це "
        )
        return personKeywords.any { q.contains(it) }
    }


    private fun enhanceAndCropJpeg(rawBytes: ByteArray): ByteArray {
        val bmp = android.graphics.BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: return rawBytes
        val mx = (bmp.width * 0.12f).toInt()
        val my = (bmp.height * 0.12f).toInt()
        val w = bmp.width - mx * 2
        val h = bmp.height - my * 2
        if (w <= 100 || h <= 100) return rawBytes

        val cropped = android.graphics.Bitmap.createBitmap(bmp, mx, my, w, h)
        if (cropped != bmp) bmp.recycle()

        val enhanced = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(enhanced)
        val paint = android.graphics.Paint()
        val cm = android.graphics.ColorMatrix(
            floatArrayOf(
                1.1f, 0f, 0f, 0f, -25f,
                0f, 1.1f, 0f, 0f, -25f,
                0f, 0f, 1.1f, 0f, -25f,
                0f, 0f, 0f, 1f, 0f
            )
        )
        paint.colorFilter = android.graphics.ColorMatrixColorFilter(cm)
        canvas.drawBitmap(cropped, 0f, 0f, paint)
        cropped.recycle()

        val out = java.io.ByteArrayOutputStream()
        enhanced.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, out)
        enhanced.recycle()
        return out.toByteArray()
    }

    private fun command(req: HttpRequest): HttpResponse {
        val rawImg = image(req) ?: return badRequest("поле 'image' обов'язкове")
        noKey()?.let { return it }

        val audioPart = req.file("command_audio")
        val parsed = if (audioPart != null) {
            val mime = audioPart.contentType?.takeIf { it.isNotBlank() } ?: "audio/wav"
            try {
                gemini.parseAudioCommand(audioPart.data, mime).also {
                    if (it.transcript.isNotEmpty()) ServerState.log("🎤 ${it.transcript}")
                }
            } catch (e: Exception) {
                Log.e(TAG, "parseAudioCommand failed", e)
                return safeAudio("Не вдалося розпізнати голосову команду.")
            }
        } else {
            val txt = req.field("command")?.trim().orEmpty()
            val cls = if (txt.isNotEmpty()) gemini.classifyCommand(txt) else MultiAiClient.Intent("ask", "", "")
            MultiAiClient.AudioCommandResult(txt, cls.intent, cls.question, cls.name)
        }

        if (parsed.transcript.isEmpty()) return safeAudio("Я вас не почув. Спробуйте ще раз.")

        return try {
            when (parsed.intent) {
                "read_text" -> audio(gemini.readTextFromImage(enhanceAndCropJpeg(rawImg)))
                "remember_person" -> {
                    val name = parsed.name.trim()
                    if (name.isEmpty()) audio("Скажіть ще раз і чітко назвіть ім'я людини.")
                    else {
                        people.add(name, resizeJpegForFaceCheck(rawImg, 480))
                        audio("Добре, я запам'ятав $name.", mapOf("X-Person-Name" to name))
                    }
                }
                else -> {
                    var question = parsed.question.trim().ifEmpty { parsed.transcript }
                    if (question.lowercase().let { it.contains("грош") || it.contains("купюр") || it.contains("скільки") || it.contains("грив") }) {
                        question += " (Увага: перевір кожну купюру окремо за кольором паперу та цифрою: 100 жовта, 200 рожева, 500 бежева. Не множ одну купюру на всі! Якщо бачиш край ще однієї купюри, але цифра на ній закрита — скажи, що її перекрито і попроси розправити.)"
                    }

                    val lightRefs = if (shouldIdentifyPerson(question)) {
                        people.referencePhotos().takeLast(3).map { (name, photoBytes) ->
                            name to resizeJpegForFaceCheck(photoBytes, 320)
                        }
                    } else {
                        emptyList()
                    }

                    val img = enhanceAndCropJpeg(rawImg)
                    audio(gemini.answerQuestionWithRefs(img, question, lightRefs))
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "command", e)
            safeAudio("Не вдалося виконати команду. Спробуйте ще раз.")
        }
    }
    private fun callRelative(req: HttpRequest): HttpResponse {
        if (!telegram.isConfigured) return safeAudio("Контакт родича ще не налаштовано в програмі на телефоні.")
        val message = try {
            textField(req, "message")
        } catch (e: TranscriptionError) {
            ""
        }
        return try {
            telegram.sendMessageToRelative(message, image(req))
            ServerState.log("📨 Родичу: ${message.ifEmpty { "(фото)" }}")
            audio("Повідомлення надіслано родичу.")
        } catch (e: Exception) {
            Log.e(TAG, "call-relative", e)
            val detail = e.message.orEmpty()
            val userMessage = if (detail.contains("токен", ignoreCase = true)
                || detail.contains("chat_id", ignoreCase = true)
                || detail.contains("/start", ignoreCase = true)
                || detail.contains("заблов", ignoreCase = true)
            ) {
                "Не вдалося надіслати повідомлення. Перевірте налаштування Telegram у програмі."
            } else {
                "Не вдалося надіслати повідомлення. Спробуйте пізніше."
            }
            safeAudio(userMessage)
        }
    }


    companion object {
        private const val TAG = "CortexApi"
    }
}
