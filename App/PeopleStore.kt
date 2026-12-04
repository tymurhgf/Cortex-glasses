package com.cortex.glasses

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

class PeopleStore(context: Context) {
    private val dir: File = AppSettings(context).peopleDir
    private val indexFile = File(dir, "index.json")

    private fun load(file: File = indexFile): LinkedHashMap<String, MutableList<String>> {
        val result = LinkedHashMap<String, MutableList<String>>()
        val json = AppSettings.readJson(file)
        val keys = json.keys()
        while (keys.hasNext()) {
            val name = keys.next()
            val arr = json.optJSONArray(name) ?: continue
            val list = ArrayList<String>()
            for (i in 0 until arr.length()) list.add(arr.optString(i))
            result[name] = list
        }
        return result
    }

    private fun save(index: Map<String, List<String>>) {
        val json = JSONObject()
        index.forEach { (name, files) -> json.put(name, JSONArray(files)) }
        indexFile.writeText(json.toString(2), Charsets.UTF_8)
    }

    fun add(name: String, imageBytes: ByteArray): String = synchronized(LOCK) {
        val index = load()
        val filename = UUID.randomUUID().toString().replace("-", "") + ".jpg"
        File(dir, filename).writeBytes(imageBytes)
        index.getOrPut(name) { ArrayList() }.add(filename)
        save(index)
        filename
    }

    fun remove(name: String): Boolean = synchronized(LOCK) {
        val index = load()
        val files = index.remove(name) ?: return false
        files.forEach { File(dir, it).delete() }
        save(index)
        true
    }

    fun list(): List<String> = synchronized(LOCK) { load().keys.sorted() }

    fun referencePhotos(maxPeople: Int = 15, photosPerPerson: Int = 1): List<Pair<String, ByteArray>> =
        synchronized(LOCK) {
            val out = ArrayList<Pair<String, ByteArray>>()
            load().entries.take(maxPeople).forEach { (name, files) ->
                files.take(photosPerPerson).forEach { fn ->
                    val f = File(dir, fn)
                    if (f.exists()) out.add(name to f.readBytes())
                }
            }
            out
        }

    fun mergeFrom(srcDir: File) = synchronized(LOCK) {
        val srcIndex = File(srcDir, "index.json")
        if (!srcIndex.exists()) return@synchronized
        val cloud = load(srcIndex)
        val local = load()
        cloud.forEach { (name, files) ->
            val list = local.getOrPut(name) { ArrayList() }
            files.forEach { fn ->
                val src = File(srcDir, fn)
                if (src.exists() && fn !in list) {
                    src.copyTo(File(dir, fn), overwrite = true)
                    list.add(fn)
                }
            }
        }
        save(local)
    }

    companion object {
        private val LOCK = Any()
    }
}
