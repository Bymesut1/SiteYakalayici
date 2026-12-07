package com.bymesut1.sitecapture

import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Process
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Chrome DevTools Protocol (CDP): WebView'in kendi hata ayıklama soketine bağlanır. */
object Cdp {
    fun socketName(): String = "webview_devtools_remote_" + Process.myPid()

    fun connectSocket(): LocalSocket {
        val s = LocalSocket()
        s.connect(LocalSocketAddress(socketName(), LocalSocketAddress.Namespace.ABSTRACT))
        return s
    }

    fun readFully(ins: InputStream, buf: ByteArray) {
        var off = 0
        while (off < buf.size) {
            val n = ins.read(buf, off, buf.size - off)
            if (n < 0) throw EOFException()
            off += n
        }
    }

    /** HTTP başlıklarını (\r\n\r\n'e kadar) okur. */
    fun readHeaders(ins: InputStream): String? {
        val hb = ByteArrayOutputStream()
        val pat = byteArrayOf(13, 10, 13, 10)
        var m = 0
        while (m < 4) {
            val b = ins.read()
            if (b < 0) return null
            hb.write(b)
            m = if (b == pat[m].toInt()) m + 1 else if (b == 13) 1 else 0
        }
        return String(hb.toByteArray(), Charsets.ISO_8859_1)
    }

    /** Açık sekmelerin (hedeflerin) listesi. */
    fun listTargets(): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        var s: LocalSocket? = null
        try {
            s = connectSocket()
            s.soTimeout = 4000
            s.outputStream.write("GET /json HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n".toByteArray())
            s.outputStream.flush()
            val ins = s.inputStream
            val head = readHeaders(ins) ?: return out
            val cl = Regex("Content-Length: *(\\d+)", RegexOption.IGNORE_CASE).find(head)?.groupValues?.get(1)?.toInt() ?: -1
            val body = if (cl >= 0) ByteArray(cl).also { readFully(ins, it) } else ins.readBytes()
            val text = String(body, Charsets.UTF_8)
            val a = text.indexOf('[')
            val b = text.lastIndexOf(']')
            if (a >= 0 && b > a) {
                val arr = JSONArray(text.substring(a, b + 1))
                for (i in 0 until arr.length()) out.add(arr.getJSONObject(i))
            }
        } catch (_: Exception) {
        } finally {
            try {
                s?.close()
            } catch (_: Exception) {
            }
        }
        return out
    }
}

/** Tek bir sekmeye (hedefe) bağlı CDP oturumu (WebSocket istemcisi). */
class CdpSession(
    val targetId: String,
    @Volatile var curUrl: String,
    private val handler: (CdpSession, String, JSONObject) -> Unit,
    private val onClosed: (CdpSession) -> Unit
) {
    private val sock = LocalSocket()
    private lateinit var ins: InputStream
    private lateinit var outs: OutputStream
    private val ids = AtomicInteger(1)
    private val pending = ConcurrentHashMap<Int, (JSONObject) -> Unit>()
    private val rnd = SecureRandom()

    val created = System.currentTimeMillis()

    @Volatile
    var tabId = -1
    val buffered = ArrayList<Pair<String, JSONObject>>()

    fun connect(): Boolean {
        return try {
            sock.connect(LocalSocketAddress("webview_devtools_remote_" + Process.myPid(), LocalSocketAddress.Namespace.ABSTRACT))
            ins = sock.inputStream
            outs = sock.outputStream
            val key = Base64.encodeToString(ByteArray(16).also { rnd.nextBytes(it) }, Base64.NO_WRAP)
            outs.write(
                ("GET /devtools/page/$targetId HTTP/1.1\r\nHost: localhost\r\nUpgrade: websocket\r\n" +
                    "Connection: Upgrade\r\nSec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n\r\n").toByteArray()
            )
            outs.flush()
            val head = Cdp.readHeaders(ins)
            if (head == null || !head.startsWith("HTTP/1.1 101")) {
                false
            } else {
                Thread { readLoop() }.apply { isDaemon = true }.start()
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    fun send(method: String, params: JSONObject = JSONObject(), cb: ((JSONObject) -> Unit)? = null) {
        val id = ids.getAndIncrement()
        if (cb != null) pending[id] = cb
        val m = JSONObject().put("id", id).put("method", method).put("params", params)
        try {
            sendFrame(1, m.toString().toByteArray(Charsets.UTF_8))
        } catch (_: Exception) {
        }
    }

    @Synchronized
    private fun sendFrame(op: Int, p: ByteArray) {
        val hdr = ByteArrayOutputStream()
        hdr.write(0x80 or op)
        when {
            p.size < 126 -> hdr.write(0x80 or p.size)
            p.size < 65536 -> {
                hdr.write(0x80 or 126)
                hdr.write(p.size shr 8)
                hdr.write(p.size and 0xFF)
            }
            else -> {
                hdr.write(0x80 or 127)
                for (i in 7 downTo 0) hdr.write(((p.size.toLong() shr (8 * i)) and 0xFF).toInt())
            }
        }
        val mask = ByteArray(4)
        rnd.nextBytes(mask)
        hdr.write(mask)
        val body = ByteArray(p.size) { (p[it].toInt() xor mask[it % 4].toInt()).toByte() }
        outs.write(hdr.toByteArray())
        outs.write(body)
        outs.flush()
    }

    private fun readLoop() {
        val msg = ByteArrayOutputStream()
        try {
            while (true) {
                val b0 = ins.read()
                if (b0 < 0) break
                val b1 = ins.read()
                if (b1 < 0) break
                val fin = (b0 and 0x80) != 0
                val op = b0 and 0x0F
                var len = (b1 and 0x7F).toLong()
                val masked = (b1 and 0x80) != 0
                if (len == 126L) {
                    val h1 = ins.read()
                    val h2 = ins.read()
                    len = ((h1 shl 8) or h2).toLong()
                } else if (len == 127L) {
                    var l = 0L
                    repeat(8) { l = (l shl 8) or ins.read().toLong() }
                    len = l
                }
                val mask = ByteArray(4)
                if (masked) Cdp.readFully(ins, mask)
                if (len > 128L * 1024 * 1024) break
                val payload = ByteArray(len.toInt())
                Cdp.readFully(ins, payload)
                if (masked) for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
                when (op) {
                    0, 1, 2 -> {
                        msg.write(payload)
                        if (fin) {
                            val text = String(msg.toByteArray(), Charsets.UTF_8)
                            msg.reset()
                            dispatch(text)
                        }
                    }
                    8 -> break
                    9 -> sendFrame(10, payload)
                    else -> {}
                }
            }
        } catch (_: Throwable) {
        }
        try {
            sock.close()
        } catch (_: Exception) {
        }
        onClosed(this)
    }

    private fun dispatch(text: String) {
        try {
            val o = JSONObject(text)
            if (o.has("id")) {
                pending.remove(o.optInt("id"))?.invoke(o)
            } else {
                handler(this, o.optString("method"), o.optJSONObject("params") ?: JSONObject())
            }
        } catch (_: Exception) {
        }
    }

    fun close() {
        try {
            sock.close()
        } catch (_: Exception) {
        }
    }
}

/** DevTools Ağ sekmesindeki tek bir istek satırı. */
class NetRec(val key: String, val siteHost: String) {
    var reqId = ""
    var url = ""
    var method = ""
    var type = ""
    var docUrl = ""
    var postData = ""
    var hasPost = false
    var reqHeaders = ""
    var initiator = ""
    var status = 0
    var statusText = ""
    var mime = ""
    var proto = ""
    var ip = ""
    var respHeaders = ""
    var fromCache = false
    var size = 0L
    var error = ""
    var t0 = 0.0
    var dt = 0.0
}
