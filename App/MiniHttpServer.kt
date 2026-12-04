package com.cortex.glasses

import android.util.Log
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MultipartPart(val name: String, val filename: String?, val contentType: String?, val data: ByteArray) {
    fun text(): String = String(data, Charsets.UTF_8)
}

class HttpRequest(
    val method: String,
    val path: String,
    val query: Map<String, String>,
    val headers: Map<String, String>,
    val body: ByteArray,
    val remoteIp: String
) {
    private val contentType = headers["content-type"].orEmpty()

    val parts: Map<String, MultipartPart> by lazy {
        if (contentType.lowercase().startsWith("multipart/")) Multipart.parse(body, contentType) else emptyMap()
    }

    private val urlEncoded: Map<String, String> by lazy {
        if (contentType.lowercase().startsWith("application/x-www-form-urlencoded"))
            MiniHttpServer.parseUrlEncoded(String(body, Charsets.UTF_8)) else emptyMap()
    }

    fun field(name: String): String? =
        parts[name]?.takeIf { it.filename == null }?.text() ?: urlEncoded[name] ?: query[name]

    fun file(name: String): MultipartPart? = parts[name]?.takeIf { it.data.isNotEmpty() }
}

class HttpResponse(
    val status: Int,
    val contentType: String,
    val body: ByteArray,
    val headers: Map<String, String> = emptyMap()
) {
    companion object {
        fun json(status: Int, obj: JSONObject) =
            HttpResponse(status, "application/json; charset=utf-8", obj.toString().toByteArray(Charsets.UTF_8))
    }
}

object Multipart {
    private val CRLFCRLF = byteArrayOf(13, 10, 13, 10)

    fun parse(body: ByteArray, contentType: String): Map<String, MultipartPart> {
        val m = Regex("boundary=\"?([^\";]+)\"?", RegexOption.IGNORE_CASE).find(contentType) ?: return emptyMap()
        val delim = ("--" + m.groupValues[1].trim()).toByteArray(Charsets.ISO_8859_1)
        val result = LinkedHashMap<String, MultipartPart>()
        var pos = indexOf(body, delim, 0)
        if (pos < 0) return result
        while (true) {
            var start = pos + delim.size
            if (start + 1 < body.size && body[start] == '-'.code.toByte() && body[start + 1] == '-'.code.toByte()) break
            if (start + 1 < body.size && body[start] == 13.toByte() && body[start + 1] == 10.toByte()) start += 2
            val next = indexOf(body, delim, start)
            if (next < 0) break
            var end = next
            if (end - 2 >= start && body[end - 2] == 13.toByte() && body[end - 1] == 10.toByte()) end -= 2
            val hdrEnd = indexOf(body, CRLFCRLF, start)
            if (hdrEnd >= start && hdrEnd + 4 <= end) {
                val hdr = String(body, start, hdrEnd - start, Charsets.UTF_8)
                var name: String? = null
                var filename: String? = null
                var ct: String? = null
                for (line in hdr.split("\r\n")) {
                    val lower = line.lowercase()
                    if (lower.startsWith("content-disposition:")) {
                        name = Regex("(?:^|[;\\s])name=\"([^\"]*)\"").find(line)?.groupValues?.get(1)
                        filename = Regex("filename=\"([^\"]*)\"").find(line)?.groupValues?.get(1)
                    } else if (lower.startsWith("content-type:")) {
                        ct = line.substringAfter(':').trim()
                    }
                }
                if (name != null) result[name] = MultipartPart(name, filename, ct, body.copyOfRange(hdrEnd + 4, end))
            }
            pos = next
        }
        return result
    }

    private fun indexOf(data: ByteArray, pattern: ByteArray, from: Int): Int {
        if (pattern.isEmpty()) return from
        var i = from.coerceAtLeast(0)
        val last = data.size - pattern.size
        outer@ while (i <= last) {
            for (j in pattern.indices) {
                if (data[i + j] != pattern[j]) { i++; continue@outer }
            }
            return i
        }
        return -1
    }
}

class MiniHttpServer(private val port: Int, private val handler: (HttpRequest) -> HttpResponse) {
    @Volatile private var socket: ServerSocket? = null
    private val pool: ExecutorService = Executors.newFixedThreadPool(4)

    fun start() {
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(port))
        socket = ss
        Thread({
            while (!ss.isClosed) {
                val client = try { ss.accept() } catch (e: IOException) { break }
                pool.execute { serve(client) }
            }
        }, "cortex-http").start()
    }

    fun stop() {
        try { socket?.close() } catch (_: IOException) {}
        pool.shutdownNow()
    }

    private fun serve(s: Socket) {
        s.use { sock ->
            try {
                sock.soTimeout = 30_000
                val input = BufferedInputStream(sock.getInputStream())
                val out = BufferedOutputStream(sock.getOutputStream())
                val req = readRequest(input, sock) ?: return
                val resp = try {
                    handler(req)
                } catch (e: Exception) {
                    Log.e(TAG, "handler failed", e)
                    HttpResponse.json(500, JSONObject().put("error", e.message ?: "error"))
                }
                write(out, resp)
            } catch (e: Exception) {
                Log.w(TAG, "connection error: ${e.message}")
            }
        }
    }

    private fun readRequest(input: InputStream, sock: Socket): HttpRequest? {
        val headerBuf = ByteArrayOutputStream()
        val pattern = intArrayOf(13, 10, 13, 10)
        var matched = 0
        while (true) {
            val b = input.read()
            if (b < 0) return null
            headerBuf.write(b)
            matched = if (b == pattern[matched]) matched + 1 else if (b == 13) 1 else 0
            if (matched == 4) break
            if (headerBuf.size() > 32 * 1024) throw IOException("header too large")
        }
        val lines = headerBuf.toString("ISO-8859-1").split("\r\n")
        val first = lines[0].split(" ")
        if (first.size < 2) return null
        val headers = HashMap<String, String>()
        for (l in lines.drop(1)) {
            val i = l.indexOf(':')
            if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
        }
        val len = headers["content-length"]?.toIntOrNull() ?: 0
        if (len < 0 || len > 20 * 1024 * 1024) throw IOException("body too large")
        val body = ByteArray(len)
        var read = 0
        while (read < len) {
            val n = input.read(body, read, len - read)
            if (n < 0) break
            read += n
        }
        val target = first[1]
        return HttpRequest(
            method = first[0].uppercase(),
            path = URLDecoder.decode(target.substringBefore('?'), "UTF-8"),
            query = parseUrlEncoded(target.substringAfter('?', "")),
            headers = headers,
            body = if (read == len) body else body.copyOf(read),
            remoteIp = sock.inetAddress?.hostAddress ?: ""
        )
    }

    private fun write(out: OutputStream, r: HttpResponse) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(r.status).append(' ').append(reason(r.status)).append("\r\n")
        sb.append("Content-Type: ").append(r.contentType).append("\r\n")
        sb.append("Content-Length: ").append(r.body.size).append("\r\n")
        sb.append("Connection: close\r\n")
        r.headers.forEach { (k, v) -> sb.append(k).append(": ").append(v).append("\r\n") }
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        out.write(r.body)
        out.flush()
    }

    private fun reason(code: Int) = when (code) {
        200 -> "OK"; 400 -> "Bad Request"; 404 -> "Not Found"; 500 -> "Internal Server Error"; else -> "OK"
    }

    companion object {
        private const val TAG = "CortexHttp"

        fun parseUrlEncoded(s: String): Map<String, String> {
            if (s.isEmpty()) return emptyMap()
            val map = HashMap<String, String>()
            for (pair in s.split('&')) {
                if (pair.isEmpty()) continue
                val k = pair.substringBefore('=')
                val v = pair.substringAfter('=', "")
                try {
                    map[URLDecoder.decode(k, "UTF-8")] = URLDecoder.decode(v, "UTF-8")
                } catch (_: Exception) {}
            }
            return map
        }
    }
}
