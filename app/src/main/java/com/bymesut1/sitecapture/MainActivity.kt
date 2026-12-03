package com.bymesut1.sitecapture

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.provider.MediaStore
import android.text.InputType
import android.text.TextUtils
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
import android.widget.HorizontalScrollView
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

/** Bir tarayıcı sekmesi. */
class Tab(val web: WebView) {
    @Volatile
    var host = ""

    @Volatile
    var pageUrl = ""

    @Volatile
    var allowCrossUntil = 0L
    var title = ""
    var fallback = false
}

class MainActivity : Activity() {

    private val MP = ViewGroup.LayoutParams.MATCH_PARENT
    private val WC = ViewGroup.LayoutParams.WRAP_CONTENT

    private lateinit var urlBox: EditText
    private lateinit var status: TextView
    private lateinit var doneBtn: Button
    private lateinit var lockBtn: Button
    private lateinit var root: LinearLayout
    private lateinit var fullFrame: FrameLayout
    private lateinit var container: FrameLayout
    private lateinit var tabRow: LinearLayout
    private lateinit var cur: Tab

    private val tabs = ArrayList<Tab>()
    private var lockOn = true
    private val prefs by lazy { getSharedPreferences("sy", MODE_PRIVATE) }

    private val ui = Handler(Looper.getMainLooper())
    private val sites = HashMap<String, SiteData>()
    private var ua = ""

    private var customView: View? = null
    private var customCb: WebChromeClient.CustomViewCallback? = null

    private val skipExt = setOf("png", "jpg", "jpeg", "gif", "webp", "svg", "ico", "css", "woff", "woff2", "ttf", "otf", "avif", "bmp")
    private val videoExt = setOf("mp4", "webm", "mkv", "mp3", "m4a", "mov", "flv")
    private val subExt = setOf("vtt", "srt", "ass", "ssa")
    private val engines = listOf("google.", "bing.com", "duckduckgo.com", "yandex.", "yahoo.")
    private val junkJs = listOf(
        "google", "gstatic", "facebook", "doubleclick", "analytics", "cloudflareinsights", "histats",
        "yandex", "jquery", "bootstrap", "googletagmanager", "adsbygoogle", "popper", "fontawesome",
        "gtag", "recaptcha"
    )

    private val refresh = Runnable {
        if (::cur.isInitialized) {
            val s = siteOf(cur)
            status.text = if (s == null) {
                "Bir siteye gir, her kaynağı bir kez aç, sonunda İŞLEM TAMAM'a bas"
            } else {
                "${s.host} | medya:${s.count("MEDYA")} tık:${s.count("TIKLAMA")} çözülen:${s.count("COZULEN")} altyazı:${s.count("_SUB")} snap:${s.count("SNAPSHOT")}"
            }
        }
    }

    // ---------- Görünüm yardımcıları ----------

    private fun dp(i: Int): Int = (i * resources.displayMetrics.density).toInt()

    private fun bg(color: Int, r: Int): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(r).toFloat()
    }

    private fun ripple(hex: String, r: Int = 12): RippleDrawable =
        RippleDrawable(ColorStateList.valueOf(Color.parseColor("#55FFFFFF")), bg(Color.parseColor(hex), r), null)

    private fun lp(w: Int, h: Int, weight: Float = 0f, m: Int = 3): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(w, h, weight).apply { setMargins(dp(m), dp(m), dp(m), dp(m)) }

    private fun fancyBtn(label: String, hex: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        isAllCaps = false
        setTextColor(Color.WHITE)
        typeface = Typeface.DEFAULT_BOLD
        textSize = 13f
        background = ripple(hex)
        stateListAnimator = null
        minHeight = 0
        minimumHeight = 0
        minWidth = 0
        minimumWidth = 0
        setPadding(dp(12), dp(8), dp(12), dp(8))
        setOnClickListener { onClick() }
    }

    private fun updateLockBtn() {
        lockBtn.text = if (lockOn) "🔒 Kilit: AÇIK" else "🔓 Kilit: KAPALI"
        lockBtn.background = ripple(if (lockOn) "#7E57C2" else "#90A4AE")
    }

    // ---------- Yaşam döngüsü ----------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT < 29 &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
        }
        buildUi()
        val t = newTab()
        tabs.add(t)
        switchTo(t)
        t.web.loadUrl("https://www.google.com")
    }

    private fun buildUi() {
        urlBox = EditText(this).apply {
            setSingleLine()
            hint = "Adres veya arama"
            textSize = 14f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            background = bg(Color.WHITE, 10)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            setOnEditorActionListener { _, _, _ -> go(); true }
        }
        val goBtn = fancyBtn("Git ➜", "#2E9E5B") { go() }
        val urlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(urlBox, lp(0, WC, 1f))
            addView(goBtn, lp(WC, WC))
        }

        val histBtn = fancyBtn("🕘 Geçmiş", "#F29D38") { showHistory() }
        lockBtn = fancyBtn("", "#7E57C2") {
            lockOn = !lockOn
            updateLockBtn()
        }
        updateLockBtn()
        val newBtn = fancyBtn("＋ Sekme", "#2979FF") {
            val t = openBackground(null)
            if (t != null) {
                switchTo(t)
                t.web.loadUrl("https://www.google.com")
            } else {
                Toast.makeText(this, "En fazla 10 sekme", Toast.LENGTH_SHORT).show()
            }
        }
        val reloadBtn = fancyBtn("⟳", "#00ACC1") { cur.web.reload() }
        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(histBtn, lp(0, WC, 1f))
            addView(lockBtn, lp(0, WC, 1.3f))
            addView(newBtn, lp(0, WC, 1f))
            addView(reloadBtn, lp(0, WC, 0.5f))
        }

        tabRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val tabScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(tabRow)
        }

        container = FrameLayout(this).apply { setBackgroundColor(Color.WHITE) }

        status = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#37474F"))
            setPadding(dp(8), dp(4), dp(8), 0)
        }
        doneBtn = fancyBtn("✔ İŞLEM TAMAM (raporu kaydet)", "#00B85C") { finishSite() }.apply {
            textSize = 16f
            setPadding(dp(12), dp(14), dp(12), dp(14))
        }

        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(Color.parseColor("#EAF0F7"))
            addView(urlRow, LinearLayout.LayoutParams(MP, WC))
            addView(actionRow, LinearLayout.LayoutParams(MP, WC))
            addView(tabScroll, LinearLayout.LayoutParams(MP, WC))
            addView(container, LinearLayout.LayoutParams(MP, 0, 1f))
            addView(status, LinearLayout.LayoutParams(MP, WC))
            addView(doneBtn, lp(MP, WC, 0f, 4))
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

    // ---------- Sekmeler ----------

    private fun newTab(): Tab {
        val w = WebView(this)
        val t = Tab(w)
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            useWideViewPort = true
            loadWithOverviewMode = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
        }
        if (ua.isEmpty()) ua = w.settings.userAgentString
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true)
        w.addJavascriptInterface(Bridge(t), "Cap")

        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(w, CapScript.JS, setOf("*"))
        } else {
            t.fallback = true
        }

        w.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                if (url != null) {
                    val h = hostOf(url)
                    if (h.isNotEmpty()) t.host = h
                    t.pageUrl = url
                    if (t === cur) urlBox.setText(url)
                }
                if (t.fallback) view.evaluateJavascript(CapScript.JS, null)
                renderTabs()
                scheduleRefresh()
            }

            override fun onPageFinished(view: WebView, url: String?) {
                t.title = view.title ?: ""
                if (url != null) addHistory(t.title, url)
                renderTabs()
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val sch = request.url.scheme ?: ""
                if (sch != "http" && sch != "https") return true
                if (!request.isForMainFrame) return false
                val target = hostOf(request.url.toString())
                val now = System.currentTimeMillis()
                if (lockOn && t.host.isNotEmpty() && target.isNotEmpty() && now > t.allowCrossUntil &&
                    root(target) != root(t.host) && engines.none { t.host.contains(it) }
                ) {
                    val bt = openBackground(request.url.toString())
                    Toast.makeText(
                        this@MainActivity,
                        if (bt != null) "Başka siteye gidiyordu, arka sekmede açıldı: $target" else "Başka siteye gidiş engellendi: $target",
                        Toast.LENGTH_SHORT
                    ).show()
                    return true
                }
                return false
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                try {
                    onRequest(t, request)
                } catch (_: Exception) {
                }
                return null
            }
        }

        w.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?): Boolean {
                val msg = resultMsg ?: return false
                val bt = openBackground(null) ?: return false
                bt.allowCrossUntil = System.currentTimeMillis() + 60000
                val tr = msg.obj as? WebView.WebViewTransport ?: return false
                tr.webView = bt.web
                msg.sendToTarget()
                return true
            }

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
        return t
    }

    /** Arka planda yeni sekme açar (aktif sekme değişmez). */
    private fun openBackground(url: String?): Tab? {
        if (tabs.size >= 10) return null
        val t = newTab()
        tabs.add(t)
        if (url != null) {
            t.allowCrossUntil = System.currentTimeMillis() + 15000
            t.web.loadUrl(url)
        }
        renderTabs()
        return t
    }

    private fun switchTo(t: Tab) {
        cur = t
        container.removeAllViews()
        (t.web.parent as? ViewGroup)?.removeView(t.web)
        container.addView(t.web, FrameLayout.LayoutParams(MP, MP))
        urlBox.setText(t.pageUrl)
        renderTabs()
        scheduleRefresh()
    }

    private fun closeTab(t: Tab) {
        val idx = tabs.indexOf(t)
        if (idx < 0) return
        tabs.removeAt(idx)
        t.web.stopLoading()
        (t.web.parent as? ViewGroup)?.removeView(t.web)
        t.web.destroy()
        if (tabs.isEmpty()) {
            val nt = newTab()
            tabs.add(nt)
            switchTo(nt)
            nt.web.loadUrl("https://www.google.com")
        } else if (t === cur) {
            switchTo(tabs[minOf(idx, tabs.size - 1)])
        } else {
            renderTabs()
        }
    }

    private fun renderTabs() {
        if (!::tabRow.isInitialized) return
        tabRow.removeAllViews()
        for (t in tabs.toList()) {
            val active = t === cur
            val label = TextView(this).apply {
                text = if (t.host.isNotEmpty()) t.host else "Yeni"
                setTextColor(if (active) Color.WHITE else Color.parseColor("#37474F"))
                textSize = 12f
                maxLines = 1
                maxWidth = dp(130)
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(10), dp(6), dp(6), dp(6))
                setOnClickListener { switchTo(t) }
            }
            val close = TextView(this).apply {
                text = "✕"
                setTextColor(if (active) Color.WHITE else Color.parseColor("#C62828"))
                textSize = 12f
                setPadding(dp(6), dp(6), dp(10), dp(6))
                setOnClickListener { closeTab(t) }
            }
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                background = bg(Color.parseColor(if (active) "#3F51B5" else "#CFD8DC"), 16)
                addView(label)
                addView(close)
            }
            tabRow.addView(chip, lp(WC, WC, 0f, 3))
        }
    }

    // ---------- Geçmiş ----------

    private fun loadHistory(): JSONArray = try {
        JSONArray(prefs.getString("hist", "[]"))
    } catch (_: Exception) {
        JSONArray()
    }

    private fun addHistory(title: String, url: String) {
        if (!url.startsWith("http")) return
        try {
            val old = loadHistory()
            val out = JSONArray()
            out.put(JSONObject().put("t", title).put("u", url))
            for (i in 0 until old.length()) {
                val o = old.getJSONObject(i)
                if (o.optString("u") != url && out.length() < 300) out.put(o)
            }
            prefs.edit().putString("hist", out.toString()).apply()
        } catch (_: Exception) {
        }
    }

    private fun showHistory() {
        val arr = loadHistory()
        if (arr.length() == 0) {
            Toast.makeText(this, "Geçmiş boş", Toast.LENGTH_SHORT).show()
            return
        }
        val items = Array(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            (o.optString("t").ifEmpty { "(başlıksız)" }) + "\n" + o.optString("u")
        }
        AlertDialog.Builder(this)
            .setTitle("Geçmiş")
            .setItems(items) { _, i ->
                val u = arr.getJSONObject(i).optString("u")
                cur.allowCrossUntil = System.currentTimeMillis() + 15000
                cur.web.loadUrl(u)
            }
            .setNeutralButton("Temizle") { _, _ -> prefs.edit().remove("hist").apply() }
            .setNegativeButton("Kapat", null)
            .show()
    }

    // ---------- Gezinme ----------

    private fun go() {
        var t = urlBox.text.toString().trim()
        if (t.isEmpty()) return
        t = if (t.startsWith("http://") || t.startsWith("https://")) t
        else if (t.contains(" ") || !t.contains(".")) "https://www.google.com/search?q=" + Uri.encode(t)
        else "https://$t"
        cur.allowCrossUntil = System.currentTimeMillis() + 15000
        cur.web.loadUrl(t)
        cur.web.requestFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(urlBox.windowToken, 0)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (customView != null) {
            cur.web.webChromeClient?.onHideCustomView()
        } else if (cur.web.canGoBack()) {
            cur.web.goBack()
        } else if (tabs.size > 1) {
            closeTab(cur)
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    // ---------- Yakalama ----------

    private fun hostOf(u: String): String = Uri.parse(u).host?.removePrefix("www.") ?: ""

    private fun root(h: String): String = h.split(".").takeLast(2).joinToString(".")

    private fun ts(): String = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())

    private fun siteOf(t: Tab): SiteData? = synchronized(sites) {
        val h = t.host
        if (h.isEmpty()) null
        else sites.getOrPut(h) {
            SiteData(h, File(filesDir, "cap_" + h.replace(Regex("[^a-zA-Z0-9.-]"), "_") + ".log"))
        }
    }

    private fun scheduleRefresh() {
        ui.removeCallbacks(refresh)
        ui.postDelayed(refresh, 400)
    }

    private fun onRequest(t: Tab, r: WebResourceRequest) {
        val u = r.url.toString()
        if (r.isForMainFrame) {
            val h = hostOf(u)
            if (h.isNotEmpty()) t.host = h
            t.pageUrl = u
            val s0 = siteOf(t)
            s0?.add("NAVIGASYON", "${ts()} ${r.method} $u")
            if (r.method == "GET" && s0 != null && s0.once("N$u")) s0.add("_NAV", u)
        }
        val s = siteOf(t) ?: return
        val low = u.lowercase(Locale.ROOT)
        val path = (r.url.path ?: "").lowercase(Locale.ROOT)
        val ext = path.substringAfterLast('.', "")
        val ref = r.requestHeaders["Referer"] ?: t.pageUrl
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
                if (s.once("S$u")) {
                    s.add("MEDYA", "[ALTYAZI] ${ts()}\n$u\nReferer: $ref")
                    s.add("_SUB", u + "\t" + ref)
                }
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

    inner class Bridge(private val tab: Tab) {
        @JavascriptInterface
        fun emit(type: String, json: String) {
            val s = siteOf(tab) ?: return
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
                    "navmap" -> "SITE_HARITASI"
                    "subtitle" -> "ALTYAZI"
                    else -> return
                }
                val key = type + json.hashCode()
                if (type != "click" && !s.once(key)) return
                if (type == "iframe") {
                    val src = o.optString("src")
                    if (src.startsWith("http")) s.add("_IF", src + "\t" + o.optString("page"))
                }
                if (type == "subtitle") {
                    val src = o.optString("src")
                    if (src.startsWith("http")) s.add("_SUB", src + "\t" + o.optString("frame"))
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
        val t = cur
        val s = siteOf(t)
        if (s == null) {
            Toast.makeText(this, "Önce bir siteye gir", Toast.LENGTH_SHORT).show()
            return
        }
        val host = s.host
        val page = t.pageUrl
        status.text = "Rapor hazırlanıyor (ham HTML, JS, m3u8, altyazı indiriliyor ve çözülüyor)…"
        doneBtn.isEnabled = false
        Thread {
            var msg: String
            try {
                val txt = buildReport(s, page)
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

    private fun buildReport(s: SiteData, page: String): String {
        val sb = StringBuilder()
        val decSources = ArrayList<Pair<String, String>>()
        fun h(t: String) {
            sb.append("\n\n################ ").append(t).append(" ################\n")
        }
        sb.append("===== CLOUDSTREAM SİTE ANALİZ RAPORU =====\n")
        sb.append("Site: ${s.host}\nSon sayfa: $page\nTarih: ${Date()}\nUser-Agent: $ua\n")
        sb.append("Cookie (site): ${CookieManager.getInstance().getCookie("https://" + s.host) ?: "-"}\n")
        sb.append("NOT: 'HAM HTML' bölümü sunucunun düz döndürdüğü HTML'dir (CloudStream/Jsoup'un göreceği), 'RENDERED HTML' ise JS çalıştıktan sonraki sayfadır.\n")

        val order = listOf(
            "NAVIGASYON" to "1) NAVİGASYON (gidilen sayfalar, POST'lar)",
            "TIKLAMA" to "2) TIKLAMALAR (kaynak/buton tıklamaları)",
            "SITE_HARITASI" to "3) SİTE HARİTASI (menü, tür/kategori bağlantıları, tüm başlıklar, bölüm blokları, yol özeti)",
            "MEDYA" to "4) MEDYA (m3u8/mpd/mp4/altyazı/video elemanı + istek başlıkları)",
            "ALTYAZI" to "5) ALTYAZI / <track> ETİKETLERİ",
            "IFRAME" to "6) IFRAME / EMBED adresleri",
            "XHR_FETCH" to "7) XHR / FETCH istekleri ve yanıtları",
            "COZULEN" to "8) ÇALIŞMA ANINDA ÇÖZÜLEN VERİLER (atob, AES/CryptoJS, subtle.decrypt+anahtar, JSON.parse, new Function, postMessage, WebSocket...)",
            "POPUP" to "9) window.open ile AÇILAN PENCERELER",
            "SNAPSHOT" to "10) SAYFA / PLAYER YAPISI (RENDERED HTML, inline JS, player config, global değişkenler, formlar, kart yapısı, kaynak butonları)"
        )
        for ((k, t) in order) {
            val l = s.list(k)
            if (l.isEmpty()) continue
            h("$t [${l.size}]")
            l.forEachIndexed { i, x ->
                sb.append("\n--- #${i + 1} ---\n").append(x).append("\n")
                if (k == "XHR_FETCH" || k == "SNAPSHOT" || k == "COZULEN" || k == "SITE_HARITASI") decSources.add("$k #${i + 1}" to x)
            }
        }

        val navs = s.list("_NAV").take(25)
        if (navs.isNotEmpty()) {
            h("11) HAM HTML — sunucunun döndürdüğü düz sayfa (CloudStream'in göreceği) [${navs.size}]")
            navs.forEach { u ->
                val t = http(u, "https://${s.host}/", 400_000)
                sb.append("\n--- HAM HTML: $u ---\n").append(t).append("\n")
                decSources.add("HAM HTML $u" to t)
            }
        }

        val ifs = s.list("_IF").distinct().take(20)
        if (ifs.isNotEmpty()) {
            h("12) IFRAME / EMBED SAYFALARI (ham HTML) [${ifs.size}]")
            ifs.forEach { e ->
                val p = e.split("\t")
                val t = http(p[0], p.getOrElse(1) { page }, 300_000)
                sb.append("\n--- IFRAME: ${p[0]} (Referer: ${p.getOrElse(1) { "" }}) ---\n").append(t).append("\n")
                decSources.add("IFRAME ${p[0]}" to t)
            }
        }

        val js = s.list("_JS").filter { u -> junkJs.none { u.contains(it, true) } }.take(60)
        if (js.isNotEmpty()) {
            h("13) JS DOSYALARI (site + player kodları, indirildi) [${js.size}]")
            js.forEach { u ->
                val t = http(u, page, 500_000)
                sb.append("\n--- JS: $u ---\n").append(t).append("\n")
                decSources.add("JS $u" to t)
            }
        }

        val pl = s.list("_PL").distinct().take(15)
        if (pl.isNotEmpty()) {
            h("14) M3U8 / MPD İÇERİKLERİ + ANAHTARLAR + ALTYAZI PLAYLIST'LERİ [${pl.size}]")
            pl.forEach { e ->
                val p = e.split("\t")
                val ref = p.getOrElse(1) { page }
                val r = fetch(p[0], ref, 120_000)
                val body = if (r.err != null) "İNDİRME HATASI: ${r.err}" else decodeText(r.body)
                sb.append("\n--- PLAYLIST: ${p[0]} (Referer: $ref) ---\nHTTP ${r.code}\n${r.headers}\n\n$body\n")
                if (r.err == null) expand(p[0], ref, body, sb)
            }
        }

        // Altyazı dosyaları: yakalananlar + metinlerde geçen .vtt/.srt/.ass adresleri
        val subs = LinkedHashMap<String, String>()
        s.list("_SUB").forEach { e ->
            val p = e.split("\t")
            subs.putIfAbsent(p[0], p.getOrElse(1) { page })
        }
        val subRe = Regex("""https?://[^\s"'\\<>()]+?\.(?:vtt|srt|ass|ssa)(?:\?[^\s"'\\<>()]*)?""", RegexOption.IGNORE_CASE)
        for ((_, text) in decSources) {
            for (m in subRe.findAll(text.replace("\\/", "/"))) subs.putIfAbsent(m.value, page)
        }
        if (subs.isNotEmpty()) {
            val list = subs.entries.take(25)
            h("15) ALTYAZI DOSYALARI (içerik indirildi) [${list.size}]")
            for ((u, ref) in list) {
                sb.append("\n--- ALTYAZI: $u (Referer: $ref) ---\n").append(http(u, ref, 300_000)).append("\n")
            }
        }

        val dsb = StringBuilder()
        for ((label, text) in decSources) {
            val d = deepDecode(text)
            if (d.isNotBlank()) dsb.append("\n=== $label ===\n").append(d)
        }
        if (dsb.isNotBlank()) {
            h("16) STATİK ÇÖZÜLEN VERİLER (packer eval açıldı, base64/hex/unicode/url-encode çözüldü)")
            sb.append(dsb)
        }

        val rq = s.list("ISTEKLER")
        if (rq.isNotEmpty()) {
            h("17) TÜM AĞ İSTEKLERİ (özet) [${rq.size}]")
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

    /** UTF-8 değilse (eski Türkçe altyazılar) windows-1254 olarak çözer. */
    private fun decodeText(b: ByteArray): String {
        val head = if (b.size >= 4) b.copyOf(b.size - 4) else b
        return try {
            java.nio.charset.Charset.forName("UTF-8").newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(head))
            String(b, Charsets.UTF_8)
        } catch (_: Exception) {
            try {
                String(b, charset("windows-1254"))
            } catch (_: Exception) {
                String(b, Charsets.ISO_8859_1)
            }
        }
    }

    private fun http(u: String, referer: String, max: Int): String {
        val r = fetch(u, referer, max)
        if (r.err != null) return "İNDİRME HATASI: ${r.err}"
        return "HTTP ${r.code}\n${r.headers}\n\n" + decodeText(r.body)
    }

    /** Master m3u8'deki anahtarları (hex), altyazı playlist'lerini ve ilk alt playlistleri indirir. */
    private fun expand(base: String, ref: String, body: String, sb: StringBuilder) {
        var variants = 0
        var segs = 0
        for (line in body.lines()) {
            val l = line.trim()
            if (l.startsWith("#EXT-X-MEDIA") && l.contains("SUBTITLES")) {
                val uri = Regex("URI=\"([^\"]+)\"").find(l)?.groupValues?.get(1) ?: continue
                val su = try { URL(URL(base), uri).toString() } catch (_: Exception) { continue }
                sb.append("\n[ALTYAZI PLAYLIST] $su\n").append(http(su, ref, 30_000)).append("\n")
            } else if (l.startsWith("#EXT-X-KEY") || l.startsWith("#EXT-X-SESSION-KEY")) {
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
