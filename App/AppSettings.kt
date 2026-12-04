package com.cortex.glasses

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class AppSettings(context: Context) {
    private val ctx = context.applicationContext
    private val prefs = ctx.getSharedPreferences("cortex", Context.MODE_PRIVATE)

    val cloudDir: File get() = File(ctx.filesDir, "cloud").apply { mkdirs() }
    val peopleDir: File get() = File(ctx.filesDir, "known_people").apply { mkdirs() }

    private fun cloudConfig(): JSONObject = readJson(File(cloudDir, "config.json"))
    fun cloudPrompts(): JSONObject = readJson(File(cloudDir, "prompts.json"))

    private fun pick(key: String, default: String = ""): String {
        val local = prefs.getString(key, "")?.trim().orEmpty()
        if (local.isNotEmpty()) return local
        val cloud = cloudConfig().optString(key, "").trim()
        return cloud.ifEmpty { default }
    }

    val geminiApiKey: String get() = pick(KEY_GEMINI_KEY)
    val geminiModel: String get() = pick(KEY_GEMINI_MODEL, "models/gemini-3.1-flash-lite")
    val telegramBotToken: String get() = pick(KEY_TG_TOKEN)
    val telegramChatId: String get() = pick(KEY_TG_CHAT)

    val aiProviders: List<MultiAiClient.ProviderConfig> get() {
        val cfg = cloudConfig()
        val arr = cfg.optJSONArray("ai_providers") ?: return emptyList()
        val result = ArrayList<MultiAiClient.ProviderConfig>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val provider = obj.optString("provider", "").trim()
            val key = obj.optString("api_key", "").trim()
            val model = obj.optString("model", "").trim()
            if (provider.isEmpty() || key.isEmpty() || model.isEmpty()) continue
            val label = obj.optString("label", "").trim().ifEmpty { provider }
            result.add(MultiAiClient.ProviderConfig(provider, key, model, label))
        }
        return result
    }

    fun getLocal(key: String): String = prefs.getString(key, "") ?: ""
    fun setLocal(key: String, value: String) = prefs.edit().putString(key, value.trim()).apply()

    var manifestUrl: String
        get() = prefs.getString(KEY_MANIFEST, null)?.takeIf { it.isNotBlank() } ?: BuildConfig.CLOUD_MANIFEST_URL
        set(v) = prefs.edit().putString(KEY_MANIFEST, v.trim()).apply()

    var syncedVersion: Int
        get() = prefs.getInt("synced_version", 0)
        set(v) = prefs.edit().putInt("synced_version", v).apply()

    var lastSyncAt: Long
        get() = prefs.getLong("last_sync_at", 0L)
        set(v) = prefs.edit().putLong("last_sync_at", v).apply()

    var setupDone: Boolean
        get() = prefs.getBoolean("setup_done", false)
        set(v) = prefs.edit().putBoolean("setup_done", v).apply()

    companion object {
        const val KEY_GEMINI_KEY = "gemini_api_key"
        const val KEY_GEMINI_MODEL = "gemini_model"
        const val KEY_TG_TOKEN = "telegram_bot_token"
        const val KEY_TG_CHAT = "telegram_chat_id"
        const val KEY_MANIFEST = "manifest_url"

        fun readJson(f: File): JSONObject = try {
            if (f.exists()) JSONObject(f.readText(Charsets.UTF_8)) else JSONObject()
        } catch (e: Exception) {
            JSONObject()
        }
    }
}
