package com.cortex.glasses

import android.util.Base64
import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MultiAiClient(private val settings: AppSettings) {

    sealed class Part {
        class Image(val bytes: ByteArray, val mime: String = "image/jpeg") : Part()
        class Text(val text: String) : Part()
    }

    data class ProviderConfig(
        val provider: String,
        val apiKey: String,
        val model: String,
        val label: String = ""
    )

    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    private val pool: ExecutorService = Executors.newCachedThreadPool()

    private val prompts get() = Prompts(settings.cloudPrompts())
    private val providers: List<ProviderConfig>
        get() {
            val fromCloud = settings.aiProviders
            if (fromCloud.isNotEmpty()) return fromCloud

            val key = settings.geminiApiKey
            val model = settings.geminiModel
            return if (key.isNotEmpty()) {
                listOf(ProviderConfig("gemini", key, model, label = "Gemini (legacy)"))
            } else {
                emptyList()
            }
        }

    fun hasProviders(): Boolean = providers.isNotEmpty()

    fun generate(parts: List<Part>, maxOutputTokens: Int = 400): String {
        val currentProviders = providers
        if (currentProviders.isEmpty()) {
            throw IllegalStateException("Не налаштовано жодного AI-провайдера")
        }

        if (currentProviders.size == 1) {
            return callProvider(currentProviders[0], parts, maxOutputTokens)
        }

        val futures = currentProviders.map { cfg ->
            CompletableFuture.supplyAsync({
                try {
                    val result = callProvider(cfg, parts, maxOutputTokens)
                    Pair(cfg, result)
                } catch (e: Exception) {
                    Log.w(TAG, "${cfg.label}: не вдалося — ${e.message}")
                    throw e
                }
            }, pool)
        }

        val done = CompletableFuture<String>()
        val remaining = java.util.concurrent.atomic.AtomicInteger(futures.size)
        val errors = java.util.Collections.synchronizedList(mutableListOf<String>())

        for (f in futures) {
            f.whenComplete { pair, ex ->
                if (ex == null && pair != null && pair.second.isNotBlank()) {
                    if (done.complete(pair.second)) {
                        futures.forEach { other -> if (other !== f && !other.isDone) other.cancel(true) }
                    }
                } else {
                    val cause = ex?.cause ?: ex
                    errors.add(cause?.message ?: "помилка")
                    if (remaining.decrementAndGet() == 0) {
                        done.completeExceptionally(
                            IOException("Усі AI-провайдери не відповіли: ${errors.joinToString(" | ")}")
                        )
                    }
                }
            }
        }

        return try {
            done.get(12, TimeUnit.SECONDS)
        } catch (e: java.util.concurrent.ExecutionException) {
            throw (e.cause as? IOException) ?: IOException(e.cause?.message ?: "Помилка AI")
        } catch (_: Exception) {
            futures.forEach { if (!it.isDone) it.cancel(true) }
            throw IOException("Час очікування AI вичерпано")
        }
    }



    private fun callProvider(cfg: ProviderConfig, parts: List<Part>, maxOutputTokens: Int): String {
        return when (cfg.provider) {
            "gemini" -> callGemini(cfg, parts, maxOutputTokens)
            "openrouter" -> callOpenRouter(cfg, parts, maxOutputTokens)
            else -> throw IOException("Невідомий провайдер: ${cfg.provider}")
        }
    }

    private fun callGemini(cfg: ProviderConfig, parts: List<Part>, maxOutputTokens: Int): String {
        val model = cfg.model.removePrefix("models/")
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"

        val jsonParts = JSONArray()
        for (p in parts) {
            when (p) {
                is Part.Image -> jsonParts.put(
                    JSONObject().put(
                        "inline_data",
                        JSONObject()
                            .put("mime_type", p.mime)
                            .put("data", Base64.encodeToString(p.bytes, Base64.NO_WRAP))
                    )
                )

                is Part.Text -> jsonParts.put(JSONObject().put("text", p.text))
            }
        }
        val genConfig = JSONObject()
            .put("maxOutputTokens", maxOutputTokens)
            .put("temperature", 0.2)

        if (model.startsWith("gemini-3")) {
            genConfig.put("thinkingConfig", JSONObject().put("thinkingLevel", "minimal"))
        }

        val body = JSONObject()
            .put(
                "contents",
                JSONArray().put(JSONObject().put("role", "user").put("parts", jsonParts))
            )
            .put("generationConfig", genConfig)
            .toString()

            try {
                val req = Request.Builder()
                    .url(url)
                    .header("x-goog-api-key", cfg.apiKey)
                    .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                http.newCall(req).execute().use { resp ->
                    val text = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        throw IOException("Gemini HTTP ${resp.code}: ${text.take(200)}")
                    }
                    return extractGeminiText(JSONObject(text))
                }
            } catch (_: SocketTimeoutException) {
                throw IOException("Gemini таймаут")
            }
        }

            private fun extractGeminiText(json: JSONObject): String {
        val candidates = json.optJSONArray("candidates") ?: return ""
        if (candidates.length() == 0) return ""
        val parts = candidates.getJSONObject(0).optJSONObject("content")?.optJSONArray("parts") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val p = parts.getJSONObject(i)
            if (p.optBoolean("thought", false)) continue
            sb.append(p.optString("text", ""))
        }
        return sb.toString().trim()
    }

    private fun callOpenRouter(cfg: ProviderConfig, parts: List<Part>, maxOutputTokens: Int): String {
        val url = "https://openrouter.ai" + "/api/v1/chat/completions"
        val content = JSONArray()
        for (p in parts) {
            when (p) {
                is Part.Image -> {
                    val b64 = Base64.encodeToString(p.bytes, Base64.NO_WRAP)
                    if (p.mime.startsWith("audio/")) {
                        val fmt = p.mime.substringAfter("/").substringBefore(";")
                        content.put(
                            JSONObject()
                                .put("type", "input_audio")
                                .put(
                                    "input_audio",
                                    JSONObject()
                                        .put("data", b64)
                                        .put("format", fmt)
                                )
                        )
                    } else {
                        content.put(
                            JSONObject()
                                .put("type", "image_url")
                                .put("image_url", JSONObject().put("url", "data:${p.mime};base64,$b64"))
                        )
                    }
                }
                is Part.Text -> content.put(JSONObject().put("type", "text").put("text", p.text))
            }
        }

        val body = JSONObject()
            .put("model", cfg.model)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
            .put("max_tokens", maxOutputTokens)
            .put("temperature", 0.2)
            .toString()

        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${cfg.apiKey}")
            .header("Content-Type", "application/json")
            .header("HTTP-Referer", "https://cortex-glasses.app")
            .header("X-Title", "Cortex Smart Glasses")
            .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (resp.code == 429) throw IOException("OpenRouter 429 (ліміт)")
            if (resp.code in 500..599) throw IOException("OpenRouter HTTP ${resp.code}")
            if (resp.code in 400..499) throw IOException("OpenRouter HTTP ${resp.code}: ${text.take(300)}")
            return extractOpenRouterText(JSONObject(text))
        }
    }

    private fun extractOpenRouterText(json: JSONObject): String {
        val choices = json.optJSONArray("choices") ?: return ""
        if (choices.length() == 0) return ""
        val msg = choices.getJSONObject(0).optJSONObject("message") ?: return ""
        return msg.optString("content", "").trim()
    }

    fun readTextFromImage(image: ByteArray): String =
        generate(listOf(Part.Image(image), Part.Text(prompts.readText)), 600)

    fun answerQuestion(image: ByteArray, question: String, personName: String?): String {
        val ctx = if (personName != null) "На фото присутня знайома людина на ім'я: $personName." else ""
        val prompt = prompts.ask.replace("{question}", question).replace("{person_context}", ctx)
        return generate(listOf(Part.Image(image), Part.Text(prompt)))
    }
    fun answerQuestionWithRefs(
        image: ByteArray,
        question: String,
        reference: List<Pair<String, ByteArray>>
    ): String {
        if (reference.isEmpty()) return answerQuestion(image, question, null)

        val parts = ArrayList<Part>()
        for ((name, bytes) in reference) {
            parts.add(Part.Image(bytes))
            parts.add(Part.Text("Це знайома людина на ім'я: $name."))
        }
        parts.add(Part.Image(image))
        val ctx = "Якщо на останньому фото є хтось із показаних вище знайомих людей — обов'язково назви їх на ім'я. Якщо обличчя не збігається — не вигадуй ім'я."
        val prompt = prompts.ask.replace("{question}", question).replace("{person_context}", ctx)
        parts.add(Part.Text(prompt))

        return generate(parts)
    }


    fun describeScene(image: ByteArray, personName: String?): String {
        val ctx = if (personName != null) {
            "На фото присутня знайома людина на ім'я: $personName. Назви її на ім'я."
        } else {
            "Якщо на фото є людина, яку неможливо впізнати, скажи просто \"бачу людину\", не вигадуй ім'я."
        }
        return generate(listOf(Part.Image(image), Part.Text(prompts.describe.replace("{person_context}", ctx))), 200)
    }

    fun identifyPerson(query: ByteArray, reference: List<Pair<String, ByteArray>>): String? {
        if (reference.isEmpty()) return null
        val parts = ArrayList<Part>()
        for ((name, bytes) in reference) {
            parts.add(Part.Image(bytes))
            parts.add(Part.Text("Це людина на ім'я: $name."))
        }
        parts.add(Part.Image(query))
        parts.add(Part.Text(prompts.identify))

        val result = generate(parts, 30).trim().trim('"').trim('.').trim()
        if (result.isEmpty() || result.uppercase() == "НЕВІДОМО") return null
        val known = reference.map { it.first }.toSet()
        if (result in known) return result
        return known.firstOrNull { result.lowercase().contains(it.lowercase()) }
    }

    fun transcribeAudio(audio: ByteArray, mime: String): String =
        generate(listOf(Part.Image(audio, mime), Part.Text(prompts.transcribe)), 200)

    data class Intent(val intent: String, val question: String, val name: String)

    fun classifyCommand(text: String): Intent {
        var raw = generate(listOf(Part.Text(prompts.classify.replace("{text}", text))), 150).trim()
        if (raw.startsWith("```")) {
            raw = raw.trim('`').trim()
            if (raw.lowercase().startsWith("json")) raw = raw.substring(4)
            raw = raw.trim()
        }
        return try {
            val start = raw.indexOf('{')
            val end = raw.lastIndexOf('}')
            val obj = JSONObject(raw.substring(start, end + 1))
            val intent = obj.optString("intent", "")
            if (intent.isEmpty()) throw IllegalArgumentException()
            Intent(intent, obj.optString("question", ""), obj.optString("name", ""))
        } catch (e: Exception) {
            Intent("ask", text, "")
        }
    }
    data class AudioCommandResult(val transcript: String, val intent: String, val question: String, val name: String)

    fun parseAudioCommand(audio: ByteArray, mime: String): AudioCommandResult {
        val prompt = settings.cloudPrompts().optString("command_audio", "").ifBlank {
            """Це аудіозапис голосової команди українською мовою. Ігноруй звертання "окуляри".
1. Дослівно розпізнай текст.
2. Визнач intent: "read_text" (прочитати текст/чек/етикетку), "remember_person" (запам'ятати людину, вкажи name) або "ask" (усі інші питання про те, що перед камерою, перефразуй у question).
Відповідай СТРОГО JSON без обгорток: {"transcript":"...","intent":"...","question":"...","name":"..."}"""
        }
        var raw = generate(listOf(Part.Image(audio, mime), Part.Text(prompt)), 1024).trim()
        if (raw.startsWith("```")) {
            raw = raw.trim('`').removePrefix("json").removePrefix("JSON").trim()
        }
        return try {
            val s = raw.indexOf('{')
            val e = raw.lastIndexOf('}')
            val obj = JSONObject(raw.substring(s, e + 1))
            AudioCommandResult(
                transcript = obj.optString("transcript", "").trim(),
                intent = obj.optString("intent", "ask").ifBlank { "ask" },
                question = obj.optString("question", "").trim(),
                name = obj.optString("name", "").trim()
            )
        } catch (e: Exception) {
            AudioCommandResult("", "ask", "", "")
        }

    }


    companion object {
        private const val TAG = "CortexMultiAi"
    }
}
