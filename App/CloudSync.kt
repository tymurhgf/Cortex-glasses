package com.cortex.glasses

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class CloudSync(context: Context) {
    private val appCtx = context.applicationContext
    private val settings = AppSettings(appCtx)
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    data class Result(val ok: Boolean, val message: String)

    fun sync(
        force: Boolean = false,
        progress: (done: Int, total: Int, name: String) -> Unit = { _, _, _ -> }
    ): Result {
        val manifestUrl = settings.manifestUrl
        val manifest = try {
            JSONObject(download(manifestUrl).toString(Charsets.UTF_8))
        } catch (e: Exception) {
            return Result(false, "Не вдалося отримати файли з сервера. Перевірте інтернет. (${e.message})")
        }

        val version = manifest.optInt("version", 1)
        val root = settings.cloudDir.canonicalFile
        if (!force && version <= settings.syncedVersion && File(root, "config.json").exists()) {
            return Result(true, "Файли актуальні (версія $version)")
        }

        var base = manifest.optString("base_url", "").trim()
        if (base.isEmpty()) base = manifestUrl.substringBeforeLast('/') + "/"
        if (!base.endsWith("/")) base += "/"

        val files = manifest.optJSONArray("files") ?: JSONArray()
        val total = files.length()
        for (i in 0 until total) {
            val rel = files.optString(i, "").trim().trimStart('/')
            if (rel.isEmpty()) continue
            progress(i, total, rel)
            val target = File(root, rel).canonicalFile
            if (!target.path.startsWith(root.path + File.separator)) continue
            val bytes = try {
                download(base + encodePath(rel))
            } catch (e: Exception) {
                return Result(false, "Помилка завантаження $rel: ${e.message}")
            }
            target.parentFile?.mkdirs()
            val tmp = File(target.path + ".part")
            tmp.writeBytes(bytes)
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }
        progress(total, total, "")

        PeopleStore(appCtx).mergeFrom(File(root, "known_people"))
        settings.syncedVersion = version
        settings.lastSyncAt = System.currentTimeMillis()
        return Result(true, "Завантажено файлів: $total (версія $version)")
    }

    private fun encodePath(rel: String): String =
        rel.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

    private fun download(url: String): ByteArray {
        val req = Request.Builder().url(url).header("Cache-Control", "no-cache").build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return resp.body?.bytes() ?: throw IOException("порожня відповідь")
        }
    }
}
