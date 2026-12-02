package com.bymesut1.sitecapture

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.InputType
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.LinkedHashMap
import java.util.Locale

/** Bir siteye ait toplanan veriler (diske de eklenir, uygulama kapanırsa kaybolmaz). */
class SiteData(val host: String, private val file: File) {
    private val sections = LinkedHashMap<String, MutableList<String>>()
    private val seen = HashSet<String>()

    init {
        try {
            if (file.exists()) {
                file.readText().split('\u0002').forEach { rec ->
                    val i = rec.indexOf('\u0001')
                    if (i > 0) sections.getOrPut(rec.substring(0, i)) { mutableListOf() }.add(rec.substring(i + 1))
                }
            }
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun add(sec: String, text: String) {
        sections.getOrPut(sec) { mutableListOf() }.add(text)
        try {
            file.appendText(sec + "\u0001" + text + "\u0002")
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun once(key: String): Boolean = seen.add(key)

    @Synchronized
    fun count(sec: String): Int = sections[sec]?.size ?: 0

    @Synchronized
    fun list(sec: String): List<String> = sections[sec]?.toList() ?: emptyList()

    @Synchronized
    fun clear() {
        sections.clear()
        seen.clear()
        file.delete()
    }
}

class Resp(val code: Int, val headers: String, val body: ByteArray, val err: String? = null)

class MainActivity : Activity() {

    private val MP = ViewGroup.LayoutParams.MATCH_PARENT
    private val WC = ViewGroup.LayoutParams.WRAP_CONTENT

    private lateinit var web: WebView
    private lateinit var urlBox: EditText
    private lateinit var status: TextView
    private lateinit var doneBtn: Button
    private lateinit var root: LinearLayout
    private lateinit var fullFrame: FrameLayout

    private val ui = Handler(Looper.getMainLooper())
    private val sites = HashMap<String, SiteData>()

    @Volatile
    private var siteHost = ""

    @Volatile
    private var pageUrl = ""
    private var ua = ""
    private var useFallbackInject = false

    private var customView: View? = null
    private var customCb: WebChromeClient.CustomViewCallback? = null

    private val skipExt = setOf("png", "jpg", "jpeg", "gif", "webp", "svg", "ico", "css", "woff", "woff2", "ttf", "otf", "avif", "bmp")
    private val videoExt = setOf("mp4", "webm", "mkv", "mp3", "m4a", "mov", "flv")
    private val subExt = setOf("vtt", "srt", "ass", "ssa")
    private val junkJs = listOf(
        "google", "gstatic", "facebook", "doubleclick", "analytics", "cloudflareinsights", "histats",
        "yandex", "jquery", "bootstrap", "googletagmanager", "adsbygoogle", "popper", "fontawesome",
        "gtag", "recaptcha"
    )

    private val refresh = Runnable {
        val s = site()
        status.text = if (s == null) {
            "Bir siteye gir, her kaynağı bir kez aç, sonunda İŞLEM TAMAM'a bas"
        } else {
            "${s.host} | medya:${s.count("MEDYA")} tık:${s.count("TIKLAMA")} çözülen:${s.count("COZULEN")} snap:${s.count("SNAPSHOT")}"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT < 29 &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
        }
        buildUi()
        setupWeb()
        scheduleRefresh()
        web.loadUrl("https://www.google.com")
    }

    private fun buildUi() {
        urlBox = EditText(this).apply {
            setSingleLine()
            hint = "Adres veya arama"
            textSize = 14f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            setOnEditorActionListener { _, _, _ -> go(); true }
        }
        val goBtn = Button(this).apply {
            text = "Git"
            setOnClickListener { go() }
        }
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(urlBox, LinearLayout.LayoutParams(0, WC, 1f))
            addView(goBtn, LinearLayout.LayoutParams(WC, WC))
        }
        web = WebView(this)
        status = TextView(this).apply {
            textSize = 12f
            setPadding(16, 8, 16, 0)
        }
        doneBtn = Button(this).apply {
            text = "✔ İŞLEM TAMAM (raporu kaydet)"
            setOnClickListener { finishSite() }
        }
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            addView(topBar, LinearLayout.LayoutParams(MP, WC))
            addView(web, LinearLayout.LayoutParams(MP, 0, 1f))
            addView(status, LinearLayout.LayoutParams(MP, WC))
            addView(doneBtn, LinearLayout.LayoutParams(MP, WC))
        }
        fullFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
        }
        setContentView(FrameLayout(this).apply {
            addView(root, FrameLayout.LayoutParams(MP, MP))
            addView(fullFrame, FrameLayout.LayoutParams(MP, MP))
        })
    }

    private fun setupWeb() {
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            useWideViewPort = true
            loadWithOverviewMode = true
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
        }
        ua = web.settings.userAgentString
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.addJavascriptInterface(Bridge(), "Cap")

        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(web, CapScript.JS, setOf("*"))
        } else {
            useFallbackInject = true
        }

        web.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                if (url != null) {
                    urlBox.setText(url)
                    val h = hostOf(url)
                    if (h.isNotEmpty()) siteHost = h
                    pageUrl = url
                }
                if (useFallbackInject) view.evaluateJavascript(CapScript.JS, null)
                scheduleRefresh()
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val sch = request.url.scheme ?: ""
                return !(sch == "http" || sch == "https")
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                try {
                    onRequest(request)
                } catch (_: Exception) {
                }
                return null
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (view == null) return
                customView = view
                customCb = callback
                fullFrame.addView(view, FrameLayout.LayoutParams(MP, MP))
                fullFrame.visibility = View.VISIBLE
                root.visibility = View.GONE
            }

            override fun onHideCustomView() {
                customView?.let { fullFrame.removeView(it) }
                customView = null
                customCb?.onCustomViewHidden()
                customCb = null
                fullFrame.visibility = View.GONE
                root.visibility = View.VISIBLE
            }
        }
    }

    private fun go() {
        var t = urlBox.text.toString().trim()
        if (t.isEmpty()) return
        t = if (t.startsWith("http://") || t.startsWith("https://")) t
        else if (t.contains(" ") || !t.contains(".")) "https://www.google.com/search?q=" + Uri.encode(t)
        else "https://$t"
        web.loadUrl(t)
        web.requestFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(urlBox.windowToken, 0)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (customView != null) {
            web.webChromeClient?.onHideCustomView()
        } else if (web.canGoBack()) {
            web.goBack()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    // ---------- Yakalama ----------

    private fun hostOf(u: String): String = Uri.parse(u).host?.removePrefix("www.") ?: ""

    private fun ts(): String = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())

    private fun site(): SiteData? = synchronized(sites) {
        val h = siteHost
        if (h.isEmpty()) null
        else sites.getOrPut(h) {
            SiteData(h, File(filesDir, "cap_" + h.replace(Regex("[^a-zA-Z0-9.-]"), "_") + ".log"))
        }
    }

    private fun scheduleRefresh() {
        ui.removeCallbacks(refresh)
        ui.postDelayed(refresh, 400)
    }

    private fun onRequest(r: WebResourceRequest) {
        val u = r.url.toString()
        if (r.isForMainFrame) {
            val h = hostOf(u)
            if (h.isNotEmpty()) siteHost = h
            pageUrl = u
            val s0 = site()
            s0?.add("NAVIGASYON", "${ts()} ${r.method} $u")
            if (r.method == "GET" && s0 != null && s0.once("N$u")) s0.add("_NAV", u)
        }
        val s = site() ?: return
        val low = u.lowercase(Locale.ROOT)
        val path = (r.url.path ?: "").lowercase(Locale.ROOT)
        val ext = path.substringAfterLast('.', "")
        val ref = r.requestHeaders["Referer"] ?: pageUrl
        fun hdr() = r.requestHeaders.entries.joinToString("\n") { "  ${it.key}: ${it.value}" }

        when {
            ext in skipExt -> {}
            low.contains(".m3u8") || low.contains(".mpd") -> {
                if (s.once("M$u")) {
                    s.add("MEDYA", "[PLAYLIST] ${ts()} ${r.method}\n$u\nRequest headers:\n${hdr()}")
                    s.add("_PL", u + "\t" + ref)
                }
            }
            ext in videoExt -> {
                if (s.once("V$u")) s.add("MEDYA", "[VIDEO DOSYASI] ${ts()} ${r.method}\n$u\nRequest headers:\n${hdr()}")
            }
            ext in subExt -> {
                if (s.once("S$u")) s.add("MEDYA", "[ALTYAZI] ${ts()}\n$u\nReferer: $ref")
            }
            ext == "key" -> {
                if (s.once("K$u")) s.add("MEDYA", "[KEY] ${ts()}\n$u\nReferer: $ref")
            }
            ext == "ts" || ext == "m4s" -> {
                if (s.once("SEG" + u.substringBeforeLast('/'))) s.add("MEDYA", "[SEGMENT KLASÖRÜ] ${ts()}\n$u\nReferer: $ref")
            }
            ext == "js" -> {
                if (s.once("J$u")) {
                    s.add("_JS", u)
                    s.add("ISTEKLER", "JS $u")
                }
            }
            else -> {
                if (s.count("ISTEKLER") < 1500 && s.once("R" + r.method + u)) {
                    s.add("ISTEKLER", "${r.method} $u   (Referer: $ref)")
                }
            }
        }
        scheduleRefresh()
    }

    inner class Bridge {
        @JavascriptInterface
        fun emit(type: String, json: String) {
            val s = site() ?: return
            try {
                val o = JSONObject(json)
                val sec = when (type) {
                    "xhr" -> "XHR_FETCH"
                    "click" -> "TIKLAMA"
                    "video" -> "MEDYA"
                    "iframe" -> "IFRAME"
                    "decode", "atob" -> "COZULEN"
                    "open" -> "POPUP"
                    "snap" -> "SNAPSHOT"
                    else -> return
                }
                val key = type + json.hashCode()
                if (type != "click" && !s.once(key)) return
                if (type == "iframe") {
                    val src = o.optString("src")
                    if (src.startsWith("http")) s.add("_IF", src + "\t" + o.optString("page"))
                }
                val head = if (type == "video") "[VIDEO ELEMANI] ${ts()}\n" else "${ts()}\n"
                s.add(sec, head + pretty(o, ""))
                scheduleRefresh()
            } catch (_: Exception) {
            }
        }
    }

    private fun pretty(o: JSONObject, ind: String): String {
        val sb = StringBuilder()
        val it = o.keys()
        while (it.hasNext()) {
            val k = it.next()
            val v = o.opt(k)
            when (v) {
                is JSONArray -> {
                    sb.append("$ind$k [${v.length()}]:\n")
                    for (i in 0 until v.length()) {
                        val e = v.opt(i)
                        if (e is JSONObject) {
                            sb.append("$ind  -\n").append(pretty(e, "$ind      "))
                        } else {
                            sb.append("$ind  - ").append(e.toString().replace("\n", "\n$ind    ")).append("\n")
                        }
                    }
                }
                is JSONObject -> sb.append("$ind$k:\n").append(pretty(v, "$ind  "))
                else -> {
                    val t = v.toString()
                    if (t.length > 120 || t.contains('\n')) sb.append("$ind$k:\n").append(t).append("\n")
                    else sb.append("$ind$k: $t\n")
                }
            }
        }
        return sb.toString()
    }

    // ---------- İşlem tamam ----------

    private fun finishSite() {
        val s = site()
        if (s == null) {
            Toast.makeText(this, "Önce bir siteye gir", Toast.LENGTH_SHORT).show()
            return
        }
        val host = s.host
        status.text = "Rapor hazırlanıyor (ham HTML, JS, m3u8, anahtarlar indiriliyor ve çözülüyor)…"
        doneBtn.isEnabled = false
        Thread {
            var msg: String
            try {
                val txt = buildReport(s)
                val name = "CS_${host}_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.txt"
                val path = saveToDownloads(name, txt)
                s.clear()
                synchronized(sites) { sites.remove(host) }
                msg = "Kaydedildi: $path"
            } catch (e: Exception) {
                msg = "Hata: ${e.message}"
            }
            ui.post {
                doneBtn.isEnabled = true
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                scheduleRefresh()
            }
        }.start()
    }

    private fun buildReport(s: SiteData): String {
        val sb = StringBuilder()
        val decSources = ArrayList<Pair<String, String>>()
        fun h(t: String) {
            sb.append("\n\n################ ").append(t).append(" ################\n")
        }
        sb.append("===== CLOUDSTREAM SİTE ANALİZ RAPORU =====\n")
        sb.append("Site: ${s.host}\nSon sayfa: $pageUrl\nTarih: ${Date()}\nUser-Agent: $ua\n")
        sb.append("Cookie (site): ${CookieManager.getInstance().getCookie("https://" + s.host) ?: "-"}\n")
        sb.append("NOT: 'HAM HTML' bölümü sunucunun düz döndürdüğü HTML'dir (CloudStream/Jsoup'un göreceği), 'RENDERED HTML' ise JS çalıştıktan sonraki sayfadır.\n")

        val order = listOf(
            "NAVIGASYON" to "1) NAVİGASYON (gidilen sayfalar, POST'lar)",
            "TIKLAMA" to "2) TIKLAMALAR (kaynak/buton tıklamaları)",
            "MEDYA" to "3) MEDYA (m3u8/mpd/mp4/altyazı/video elemanı + istek başlıkları)",
            "IFRAME" to "4) IFRAME / EMBED adresleri",
            "XHR_FETCH" to "5) XHR / FETCH istekleri ve yanıtları",
            "COZULEN" to "6) ÇALIŞMA ANINDA ÇÖZÜLEN VERİLER (atob, AES/CryptoJS, subtle.decrypt+anahtar, JSON.parse, new Function, postMessage, WebSocket...)",
            "POPUP" to "7) ENGELLENEN POPUP'LAR",
            "SNAPSHOT" to "8) SAYFA / PLAYER YAPISI (RENDERED HTML, inline JS, player config, global değişkenler, formlar, kart yapısı, kaynak butonları)"
        )
        for ((k, t) in order) {
            val l = s.list(k)
            if (l.isEmpty()) continue
            h("$t [${l.size}]")
            l.forEachIndexed { i, x ->
                sb.append("\n--- #${i + 1} ---\n").append(x).append("\n")
                if (k == "XHR_FETCH" || k == "SNAPSHOT" || k == "COZULEN") decSources.add("$k #${i + 1}" to x)
            }
        }

        val navs = s.list("_NAV").take(25)
        if (navs.isNotEmpty()) {
            h("9) HAM HTML — sunucunun döndürdüğü düz sayfa (CloudStream'in göreceği) [${navs.size}]")
            navs.forEach { u ->
                val t = http(u, "https://${s.host}/", 400_000)
                sb.append("\n--- HAM HTML: $u ---\n").append(t).append("\n")
                decSources.add("HAM HTML $u" to t)
            }
        }

        val ifs = s.list("_IF").distinct().take(20)
        if (ifs.isNotEmpty()) {
            h("10) IFRAME / EMBED SAYFALARI (ham HTML) [${ifs.size}]")
            ifs.forEach { e ->
                val p = e.split("\t")
                val t = http(p[0], p.getOrElse(1) { pageUrl }, 300_000)
                sb.append("\n--- IFRAME: ${p[0]} (Referer: ${p.getOrElse(1) { "" }}) ---\n").append(t).append("\n")
                decSources.add("IFRAME ${p[0]}" to t)
            }
        }

        val js = s.list("_JS").filter { u -> junkJs.none { u.contains(it, true) } }.take(60)
        if (js.isNotEmpty()) {
            h("11) JS DOSYALARI (site + player kodları, indirildi) [${js.size}]")
            js.forEach { u ->
                val t = http(u, pageUrl, 500_000)
                sb.append("\n--- JS: $u ---\n").append(t).append("\n")
                decSources.add("JS $u" to t)
            }
        }

        val pl = s.list("_PL").distinct().take(15)
        if (pl.isNotEmpty()) {
            h("12) M3U8 / MPD İÇERİKLERİ + ANAHTARLAR (indirildi) [${pl.size}]")
            pl.forEach { e ->
                val p = e.split("\t")
                val ref = p.getOrElse(1) { pageUrl }
                val r = fetch(p[0], ref, 120_000)
                val body = if (r.err != null) "İNDİRME HATASI: ${r.err}" else String(r.body, Charsets.UTF_8)
                sb.append("\n--- PLAYLIST: ${p[0]} (Referer: $ref) ---\nHTTP ${r.code}\n${r.headers}\n\n$body\n")
                if (r.err == null) expand(p[0], ref, body, sb)
            }
        }

        val dsb = StringBuilder()
        for ((label, text) in decSources) {
            val d = deepDecode(text)
            if (d.isNotBlank()) dsb.append("\n=== $label ===\n").append(d)
        }
        if (dsb.isNotBlank()) {
            h("13) STATİK ÇÖZÜLEN VERİLER (packer eval açıldı, base64/hex/unicode/url-encode çözüldü)")
            sb.append(dsb)
        }

        val rq = s.list("ISTEKLER")
        if (rq.isNotEmpty()) {
            h("14) TÜM AĞ İSTEKLERİ (özet) [${rq.size}]")
            rq.forEach { sb.append(it).append("\n") }
        }
        return sb.toString()
    }

    // ---------- Ağ ----------

    private fun fetch(u: String, referer: String, max: Int): Resp {
        return try {
            val c = URL(u).openConnection() as HttpURLConnection
            c.connectTimeout = 12000
            c.readTimeout = 15000
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", ua)
            c.setRequestProperty("Accept", "*/*")
            c.setRequestProperty("Accept-Language", "tr-TR,tr;q=0.9,en;q=0.8")
            if (referer.isNotEmpty()) {
                c.setRequestProperty("Referer", referer)
                try {
                    val p = Uri.parse(referer)
                    c.setRequestProperty("Origin", "${p.scheme}://${p.host}")
                } catch (_: Exception) {
                }
            }
            CookieManager.getInstance().getCookie(u)?.let { c.setRequestProperty("Cookie", it) }
            val code = c.responseCode
            val stream = if (code >= 400) c.errorStream else c.inputStream
            val buf = ByteArrayOutputStream()
            stream?.use { ins ->
                val tmp = ByteArray(8192)
                while (buf.size() < max) {
                    val n = ins.read(tmp)
                    if (n < 0) break
                    buf.write(tmp, 0, n)
                }
            }
            val hs = StringBuilder("Final URL: ${c.url}\n")
            for ((k, v) in c.headerFields) {
                if (k != null) hs.append("$k: ${v.joinToString("; ")}\n")
            }
            Resp(code, hs.toString().trimEnd(), buf.toByteArray())
        } catch (e: Exception) {
            Resp(0, "", ByteArray(0), e.message ?: "hata")
        }
    }

    private fun http(u: String, referer: String, max: Int): String {
        val r = fetch(u, referer, max)
        if (r.err != null) return "İNDİRME HATASI: ${r.err}"
        return "HTTP ${r.code}\n${r.headers}\n\n" + String(r.body, Charsets.UTF_8)
    }

    /** Master m3u8'deki anahtarları (hex) ve ilk alt playlistleri indirir. */
    private fun expand(base: String, ref: String, body: String, sb: StringBuilder) {
        var variants = 0
        var segs = 0
        for (line in body.lines()) {
            val l = line.trim()
            if (l.startsWith("#EXT-X-KEY") || l.startsWith("#EXT-X-SESSION-KEY")) {
                val uri = Regex("URI=\"([^\"]+)\"").find(l)?.groupValues?.get(1) ?: continue
                val ku = try { URL(URL(base), uri).toString() } catch (_: Exception) { continue }
                val r = fetch(ku, ref, 256)
                sb.append("\n[ANAHTAR] $ku\nHTTP ${r.code}\nHEX: ${r.body.joinToString("") { "%02x".format(it) }}\nTEXT: ${String(r.body, Charsets.ISO_8859_1).take(200)}\n")
            } else if (l.isNotEmpty() && !l.startsWith("#")) {
                val abs = try { URL(URL(base), l).toString() } catch (_: Exception) { continue }
                if (l.contains("m3u8") && variants < 3) {
                    variants++
                    sb.append("\n--- ALT PLAYLIST: $abs ---\n").append(http(abs, ref, 40_000)).append("\n")
                } else if (!l.contains("m3u8") && segs < 3) {
                    segs++
                    sb.append("[İLK SEGMENT] $abs\n")
                }
            }
        }
    }

    // ---------- Statik çözücüler ----------

    private fun printable(s: String): Boolean =
        s.isNotEmpty() && s.count { it.code in 32..126 || it == '\n' || it == '\t' || it == '\r' } > s.length * 0.9

    private fun unpack(src: String, depth: Int = 0): List<String> {
        val out = ArrayList<String>()
        if (depth > 2) return out
        val re = Regex("""\}\('((?:[^'\\]|\\.)*)',\s*(\d+),\s*(\d+),\s*'((?:[^'\\]|\\.)*)'\.split\('\|'\)""")
        for (m in re.findAll(src).take(10)) {
            try {
                var res = m.groupValues[1].replace("\\'", "'").replace("\\\\", "\\")
                val radix = m.groupValues[2].toInt()
                val count = m.groupValues[3].toInt()
                val words = m.groupValues[4].split("|")
                fun enc(c: Int): String {
                    val head = if (c < radix) "" else enc(c / radix)
                    val d = c % radix
                    return head + if (d > 35) (d + 29).toChar().toString() else Integer.toString(d, 36)
                }
                for (c in minOf(count, words.size) - 1 downTo 0) {
                    if (words[c].isNotEmpty()) {
                        res = Regex("\\b" + Regex.escape(enc(c)) + "\\b").replace(res, Regex.escapeReplacement(words[c]))
                    }
                }
                out.add(res)
                out.addAll(unpack(res, depth + 1))
            } catch (_: Exception) {
            }
        }
        return out
    }

    private fun deepDecode(text: String): String {
        val t = if (text.length > 800_000) text.substring(0, 800_000) else text
        val sb = StringBuilder()
        for (u in unpack(t)) sb.append("[PACKER AÇILDI]\n").append(u.take(80_000)).append("\n\n")

        val interesting = Regex("https?:|m3u8|\\.mp4|file|source|iframe|\\{\"")
        var n = 0
        for (m in Regex("[A-Za-z0-9+/]{40,}={0,2}").findAll(t)) {
            if (n >= 40) break
            val padded = m.value + "=".repeat((4 - m.value.length % 4) % 4)
            val d = try { String(Base64.decode(padded, Base64.DEFAULT), Charsets.UTF_8) } catch (_: Exception) { continue }
            if (printable(d) && interesting.containsMatchIn(d)) {
                n++
                sb.append("[BASE64]\n").append(m.value.take(120)).append("…\n=> ").append(d.take(5000)).append("\n\n")
            }
        }
        n = 0
        for (m in Regex("(?:\\\\x[0-9a-fA-F]{2}){6,}").findAll(t)) {
            if (n++ >= 40) break
            val d = Regex("\\\\x([0-9a-fA-F]{2})").replace(m.value) { it.groupValues[1].toInt(16).toChar().toString() }
            if (interesting.containsMatchIn(d)) sb.append("[HEX ESCAPE]\n").append(d.take(3000)).append("\n\n")
        }
        n = 0
        for (m in Regex("(?:\\\\u[0-9a-fA-F]{4}){6,}").findAll(t)) {
            if (n++ >= 40) break
            val d = Regex("\\\\u([0-9a-fA-F]{4})").replace(m.value) { it.groupValues[1].toInt(16).toChar().toString() }
            if (interesting.containsMatchIn(d)) sb.append("[UNICODE ESCAPE]\n").append(d.take(3000)).append("\n\n")
        }
        n = 0
        for (m in Regex("(?:%[0-9A-Fa-f]{2}[\\w.\\-~]*){8,}").findAll(t)) {
            if (n++ >= 40) break
            val d = Uri.decode(m.value)
            if (interesting.containsMatchIn(d)) sb.append("[URL-ENCODED]\n").append(d.take(3000)).append("\n\n")
        }
        return sb.toString()
    }

    private fun saveToDownloads(name: String, text: String): String {
        if (Build.VERSION.SDK_INT >= 29) {
            val cv = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                ?: throw Exception("Dosya oluşturulamadı")
            contentResolver.openOutputStream(uri)!!.use { it.write(text.toByteArray(Charsets.UTF_8)) }
        } else {
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            dir.mkdirs()
            File(dir, name).writeText(text)
        }
        return "Download/$name"
    }
}
