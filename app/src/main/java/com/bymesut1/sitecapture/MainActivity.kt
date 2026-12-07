package com.bymesut1.sitecapture

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Intent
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
import android.os.PowerManager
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
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.Writer
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Bir siteye ait veriler. HER ŞEY DİSKE yazılır (bölüm başına bir dosya), hafızada sadece sayaçlar tutulur.
 * Böylece çok büyük sitelerde bile hafıza dolmaz ve uygulama kapansa bile veri kaybolmaz.
 */
class SiteData(val host: String, private val dir: File) {
    private val counts = HashMap<String, Int>()
    private val seen = HashSet<String>()
    private val counters = HashMap<String, Int>()
    private val writers = HashMap<String, BufferedWriter>()
    private var bytes = 0L

    init {
        try {
            dir.mkdirs()
            dir.listFiles()?.forEach { f ->
                if (f.name.endsWith(".dat")) {
                    val sec = f.name.removeSuffix(".dat")
                    var n = 0
                    BufferedReader(InputStreamReader(FileInputStream(f), Charsets.UTF_8), 1 shl 16).use { r ->
                        val buf = CharArray(1 shl 16)
                        while (true) {
                            val k = r.read(buf)
                            if (k < 0) break
                            for (i in 0 until k) if (buf[i] == '\u0002') n++
                        }
                    }
                    counts[sec] = n
                    bytes += f.length()
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun writer(sec: String): BufferedWriter =
        writers.getOrPut(sec) {
            BufferedWriter(OutputStreamWriter(FileOutputStream(File(dir, "$sec.dat"), true), Charsets.UTF_8), 1 shl 16)
        }

    @Synchronized
    fun add(sec: String, text: String) {
        counts[sec] = (counts[sec] ?: 0) + 1
        bytes += text.length
        try {
            val t = if (text.indexOf('\u0002') >= 0) text.replace('\u0002', ' ') else text
            val w = writer(sec)
            w.write(t)
            w.write('\u0002'.code)
            w.flush()
        } catch (_: Exception) {
        }
    }

    /** Bir bölümün kayıtlarını diskten akıtarak okur (hepsini hafızaya almaz). */
    fun forEach(sec: String, fn: (String) -> Unit) {
        synchronized(this) {
            try {
                writers[sec]?.flush()
            } catch (_: Exception) {
            }
        }
        val f = File(dir, "$sec.dat")
        if (!f.exists()) return
        try {
            BufferedReader(InputStreamReader(FileInputStream(f), Charsets.UTF_8), 1 shl 16).use { r ->
                val sb = StringBuilder()
                val buf = CharArray(1 shl 16)
                while (true) {
                    val k = r.read(buf)
                    if (k < 0) break
                    var start = 0
                    for (i in 0 until k) {
                        if (buf[i] == '\u0002') {
                            sb.append(buf, start, i - start)
                            val rec = sb.toString()
                            sb.setLength(0)
                            try {
                                fn(rec)
                            } catch (_: Exception) {
                            }
                            start = i + 1
                        }
                    }
                    if (start < k) sb.append(buf, start, k - start)
                }
            }
        } catch (_: Exception) {
        }
    }

    /** Sadece küçük bölümler (URL listeleri) için. */
    fun list(sec: String): List<String> {
        val out = ArrayList<String>()
        forEach(sec) { out.add(it) }
        return out
    }

    @Synchronized
    fun bytesStored(): Long = bytes

    @Synchronized
    fun once(key: String): Boolean = seen.add(key)

    @Synchronized
    fun inc(key: String): Int {
        val n = (counters[key] ?: 0) + 1
        counters[key] = n
        return n
    }

    @Synchronized
    fun counterList(prefix: String): List<Pair<String, Int>> =
        counters.filterKeys { it.startsWith(prefix) }.map { it.key.removePrefix(prefix) to it.value }

    @Synchronized
    fun count(sec: String): Int = counts[sec] ?: 0

    @Synchronized
    fun clear() {
        for (w in writers.values) {
            try {
                w.close()
            } catch (_: Exception) {
            }
        }
        writers.clear()
        counts.clear()
        seen.clear()
        counters.clear()
        bytes = 0
        try {
            dir.deleteRecursively()
        } catch (_: Exception) {
        }
    }
}

class Resp(val code: Int, val headers: String, val body: ByteArray, val err: String? = null)

class Probe(val url: String, val ref: String, val code: Int, val ct: String, val len: String, val kind: String)

class DlHandle(val out: OutputStream, val path: String)

/** Bir tarayıcı sekmesi. */
class Tab(val web: WebView, val id: Int) {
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

    private val tabs = CopyOnWriteArrayList<Tab>()
    private var tabSeq = 0
    private var lockOn = true
    private val prefs by lazy { getSharedPreferences("sy", MODE_PRIVATE) }

    private val ui = Handler(Looper.getMainLooper())
    private val sites = HashMap<String, SiteData>()
    private var ua = ""

    private var customView: View? = null
    private var customCb: WebChromeClient.CustomViewCallback? = null

    // CDP (DevTools) durumu
    private val sessions = ConcurrentHashMap<String, CdpSession>()
    private val recs = ConcurrentHashMap<String, NetRec>()
    private val extraReq = ConcurrentHashMap<String, String>()
    private val extraResp = ConcurrentHashMap<String, String>()
    private val cookieReq = ConcurrentHashMap<String, String>()
    private val cookieResp = ConcurrentHashMap<String, String>()
    private val meta = ConcurrentHashMap<String, String>()
    private val timNums = ConcurrentHashMap<String, DoubleArray>()
    private val fallbackPool = Executors.newFixedThreadPool(3)

    @Volatile
    private var cdpOk = false

    @Volatile
    private var running = true

    @Volatile
    private var destroyed = false
    private val activeReports = AtomicInteger(0)

    private val jsExt = setOf("js", "mjs")
    private val imgExt = setOf("png", "jpg", "jpeg", "gif", "webp", "svg", "ico", "avif", "bmp", "tiff")
    private val fontExt = setOf("woff", "woff2", "ttf", "otf", "eot")
    private val videoExt = setOf("mp4", "m4v", "webm", "mkv", "avi", "mov", "flv", "wmv", "3gp", "mpg", "mpeg", "ogv", "f4v", "mts", "m2ts", "asf")
    private val audioExt = setOf("mp3", "m4a", "aac", "wav", "flac", "opus", "ogg", "oga", "wma")
    private val subExt = setOf("vtt", "srt", "ass", "ssa", "sub")
    private val segExt = setOf("ts", "m4s", "cmfv", "cmfa")
    private val engines = listOf("google.", "bing.com", "duckduckgo.com", "yandex.", "yahoo.")
    private val junkJs = listOf(
        "google-analytics", "googletagmanager", "gstatic", "doubleclick", "googlesyndication", "adsbygoogle",
        "facebook.net", "connect.facebook", "cloudflareinsights", "histats", "mc.yandex", "metrika",
        "jquery", "bootstrap", "popper", "fontawesome", "gtag", "recaptcha", "disqus", "addthis",
        "sharethis", "hotjar", "clarity.ms"
    )
    private val interesting = Regex("m3u8|\\.mp4|source|file|player|decrypt|atob|hls|token|embed|ajax|fetch|XMLHttp|AES|CryptoJS|key|iframe|http")

    private fun isJunk(u: String): Boolean = junkJs.any { u.contains(it, ignoreCase = true) }

    private val refresh = Runnable {
        if (::cur.isInitialized) {
            val s = siteOf(cur)
            val cdp = if (cdpOk) "✓" else "✗"
            status.text = if (s == null) {
                "Bir siteye gir, her kaynağı bir kez aç, sonunda İŞLEM TAMAM'a bas  (DevTools:$cdp)"
            } else {
                "${s.host} | ağ:${s.count("AG_CDP") + s.count("ISTEKLER")} js:${s.count("B_JS")} medya:${s.count("MEDYA")} tık:${s.count("TIKLAMA")} çözülen:${s.count("COZULEN")} DevTools:$cdp"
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
        val perms = ArrayList<String>()
        if (Build.VERSION.SDK_INT < 29 &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) perms.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        if (perms.isNotEmpty()) requestPermissions(perms.toTypedArray(), 1)

        startKeepAlive()
        // DevTools kanalı: WebView'in ağ trafiğini (yanıt başlıkları, POST gövdesi, MIME) okumak için
        WebView.setWebContentsDebuggingEnabled(true)
        buildUi()
        val t = newTab()
        tabs.add(t)
        switchTo(t)
        t.web.loadUrl("https://www.google.com")
        startCdp()
    }

    override fun onDestroy() {
        destroyed = true
        running = false
        sessions.values.forEach { it.close() }
        if (activeReports.get() == 0) stopKeepAlive()
        super.onDestroy()
    }

    private fun startKeepAlive() {
        try {
            val i = Intent(this, KeepAliveService::class.java)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
        } catch (_: Exception) {
        }
    }

    private fun stopKeepAlive() {
        try {
            stopService(Intent(this, KeepAliveService::class.java))
        } catch (_: Exception) {
        }
    }

    private fun notifyUser(text: String) {
        try {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            val b: Notification.Builder
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(NotificationChannel("sy_done", "Rapor", NotificationManager.IMPORTANCE_DEFAULT))
                b = Notification.Builder(this, "sy_done")
            } else {
                @Suppress("DEPRECATION")
                b = Notification.Builder(this)
            }
            b.setContentTitle("Site Yakalayıcı")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setAutoCancel(true)
            nm.notify(2, b.build())
        } catch (_: Exception) {
        }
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
        val t = Tab(w, ++tabSeq)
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
            // DevTools'taki "Disable cache": 304 olmasın, her kaynak tam gövdesiyle gelsin
            cacheMode = WebSettings.LOAD_NO_CACHE
        }
        if (ua.isEmpty()) ua = w.settings.userAgentString
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true)
        w.addJavascriptInterface(Bridge(t), "Cap")

        // Sekme numarası: DevTools oturumunu doğru sekmeye eşlemek için
        val script = "window.__TABID__=${t.id};\n" + CapScript.JS
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(w, script, setOf("*"))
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
                if (t.fallback) view.evaluateJavascript(script, null)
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

    private fun siteByHost(h: String): SiteData? = synchronized(sites) {
        if (h.isEmpty()) null
        else sites.getOrPut(h) {
            SiteData(h, File(filesDir, "cap_" + h.replace(Regex("[^a-zA-Z0-9.-]"), "_")))
        }
    }

    private fun siteOf(t: Tab): SiteData? = siteByHost(t.host)

    private fun scheduleRefresh() {
        ui.removeCallbacks(refresh)
        ui.postDelayed(refresh, 400)
    }

    /** shouldInterceptRequest tarafı: DevTools kanalı çalışmasa da istek tarafı yakalanır. */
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
        val acc = r.requestHeaders["Accept"] ?: ""
        fun hdr() = r.requestHeaders.entries.joinToString("\n") { "  ${it.key}: ${it.value}" }
        fun hdrShort() = r.requestHeaders.entries
            .filter { it.key != "User-Agent" && it.key != "Referer" }
            .joinToString("; ") { "${it.key}=${it.value}" }

        val type = when {
            r.isForMainFrame -> "Document"
            ext in jsExt -> "Script"
            ext == "css" -> "Stylesheet"
            ext in imgExt -> "Image"
            ext in fontExt -> "Font"
            low.contains(".m3u8") -> "Media/HLS"
            low.contains(".mpd") -> "Media/DASH"
            ext in videoExt -> "Media/Video"
            ext in audioExt -> "Media/Audio"
            ext in segExt -> "Media/Segment"
            ext in subExt -> "Subtitle"
            ext == "json" -> "JSON"
            acc.contains("text/html") -> "Subframe/Document"
            acc.contains("application/json") -> "XHR/JSON"
            else -> "XHR/Fetch/Other"
        }

        if (s.count("ISTEKLER") < 8000 && s.once("R" + r.method + u)) {
            s.add("ISTEKLER", "${ts()} [$type] ${r.method} $u | ref=$ref | ${hdrShort()}")
        }

        when {
            low.contains(".m3u8") || low.contains(".mpd") -> {
                if (s.once("M$u")) {
                    s.add("MEDYA", "[PLAYLIST] ${ts()} ${r.method}\n$u\nRequest headers:\n${hdr()}")
                    s.add("_PL", u + "\t" + ref)
                }
            }
            ext in videoExt -> {
                if (s.once("V$u")) s.add("MEDYA", "[VIDEO DOSYASI .$ext] ${ts()} ${r.method}\n$u\nRequest headers:\n${hdr()}")
            }
            ext in audioExt -> {
                if (s.once("A$u")) s.add("MEDYA", "[SES DOSYASI .$ext] ${ts()} ${r.method}\n$u\nRequest headers:\n${hdr()}")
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
            ext in segExt -> {
                val folder = u.substringBeforeLast('/')
                val n = s.inc("SEG:$folder")
                if (n <= 3) s.add("MEDYA", "[SEGMENT .$ext #$n] ${ts()}\n$u\nRequest headers:\n${hdr()}")
            }
            ext in jsExt -> {
                if (s.once("J$u")) s.add("_JS", u)
            }
            type.startsWith("XHR") && r.method == "GET" && s.count("_UNK") < 400 &&
                (ext.isEmpty() || ext.length > 5) && !isJunk(low) && s.once("U$u") -> {
                s.add("_UNK", u + "\t" + ref)
            }
            else -> {}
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
                    "perf" -> "PERFORMANS"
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

    // ---------- DevTools (CDP) — Chrome Ağ + Kaynaklar (Debugger) sekmesinin kendisi ----------

    private fun startCdp() {
        Thread {
            while (running) {
                try {
                    for (t in Cdp.listTargets()) {
                        val id = t.optString("id")
                        if (t.optString("type") != "page" || id.isEmpty() || sessions.containsKey(id)) continue
                        val se = CdpSession(id, t.optString("url"), { a, m, p -> cdpEvent(a, m, p) }, { a -> sessions.remove(a.targetId) })
                        sessions[id] = se
                        if (se.connect()) {
                            cdpOk = true
                            se.send(
                                "Network.enable",
                                JSONObject().put("maxTotalBufferSize", 200_000_000).put("maxResourceBufferSize", 50_000_000)
                            )
                            se.send("Network.setCacheDisabled", JSONObject().put("cacheDisabled", true))
                            se.send("Network.setBypassServiceWorker", JSONObject().put("bypass", true))
                            se.send("Page.enable")
                            se.send("Debugger.enable")
                            se.send("Debugger.setSkipAllPauses", JSONObject().put("skip", true))
                            mapTab(se)
                        } else {
                            sessions.remove(id)
                        }
                    }
                } catch (_: Exception) {
                }
                try {
                    Thread.sleep(2000)
                } catch (_: Exception) {
                }
            }
        }.apply { isDaemon = true }.start()
    }

    /** Oturumu sekmeye eşler: sayfadaki window.__TABID__ değeri. */
    private fun mapTab(se: CdpSession) {
        se.send("Runtime.evaluate", JSONObject().put("expression", "window.__TABID__").put("returnByValue", true)) { res ->
            val v = res.optJSONObject("result")?.optJSONObject("result")?.opt("value")
            if (v is Number) mapTo(se, v.toInt())
        }
    }

    private fun mapTo(se: CdpSession, id: Int) {
        val pending: List<Pair<String, JSONObject>>
        synchronized(se) {
            if (se.tabId >= 0) return
            se.tabId = id
            pending = ArrayList(se.buffered)
            se.buffered.clear()
        }
        val tab = tabs.firstOrNull { it.id == id } ?: return
        for ((m, p) in pending) handleNet(se, tab, m, p)
    }

    private fun fallbackMap(se: CdpSession) {
        if (System.currentTimeMillis() - se.created < 5000) return
        val t = tabs.firstOrNull { it.pageUrl == se.curUrl } ?: (if (::cur.isInitialized) cur else null) ?: return
        mapTo(se, t.id)
    }

    private fun cdpEvent(se: CdpSession, m: String, p: JSONObject) {
        if (m.startsWith("Page.")) {
            if (m == "Page.frameNavigated") {
                val fr = p.optJSONObject("frame")
                if (fr != null && !fr.has("parentId")) se.curUrl = fr.optString("url")
            }
            if (se.tabId < 0) mapTab(se)
            return
        }
        if (!m.startsWith("Network.") && !m.startsWith("Debugger.")) return
        if (se.tabId < 0) {
            synchronized(se) {
                if (se.tabId < 0) {
                    if (se.buffered.size < 6000) se.buffered.add(m to p)
                    return@synchronized
                }
            }
            if (se.tabId < 0) {
                fallbackMap(se)
                return
            }
        }
        val tab = tabs.firstOrNull { it.id == se.tabId } ?: return
        handleNet(se, tab, m, p)
    }

    private fun hdrs(o: JSONObject?): String {
        if (o == null) return ""
        val sb = StringBuilder()
        val it = o.keys()
        while (it.hasNext()) {
            val k = it.next()
            sb.append("    ").append(k).append(": ").append(o.opt(k)).append("\n")
        }
        return sb.toString()
    }

    /** DevTools "Initiator" sekmesi: tür, kaynak ve çağrı yığını. */
    private fun stackText(ini: JSONObject?): String {
        if (ini == null) return ""
        val sb = StringBuilder("  Initiator: ${ini.optString("type")}")
        val u = ini.optString("url")
        if (u.isNotEmpty()) sb.append(" ").append(u).append(":").append(ini.optInt("lineNumber"))
        sb.append("\n")
        var st = ini.optJSONObject("stack")
        var depth = 0
        while (st != null && depth < 3) {
            val cf = st.optJSONArray("callFrames")
            if (cf != null) {
                for (i in 0 until minOf(cf.length(), 10)) {
                    val f = cf.getJSONObject(i)
                    sb.append("    at ${f.optString("functionName").ifEmpty { "(anonim)" }} (${f.optString("url")}:${f.optInt("lineNumber")}:${f.optInt("columnNumber")})\n")
                }
            }
            st = st.optJSONObject("parent")
            depth++
            if (st != null) sb.append("    -- async: ${st.optString("description")} --\n")
        }
        return sb.toString()
    }

    /** DevTools "Timing" sekmesi: DNS, bağlanma, SSL, gönderme, TTFB. */
    private fun timingText(tm: JSONObject, queued: Double, recvH: Double): String {
        fun d(a: String, b: String): Double {
            val x = tm.optDouble(a, -1.0)
            val y = tm.optDouble(b, -1.0)
            return if (x < 0 || y < 0) -1.0 else y - x
        }
        fun f(v: Double): String = if (v < 0) "-" else String.format(Locale.US, "%.1f", v)
        val sendEnd = tm.optDouble("sendEnd", -1.0)
        return "  ZAMANLAMA (ms): sıraya alma=${f(queued)} | DNS=${f(d("dnsStart", "dnsEnd"))} | bağlanma=${f(d("connectStart", "connectEnd"))} | " +
            "SSL=${f(d("sslStart", "sslEnd"))} | istek gönderme=${f(d("sendStart", "sendEnd"))} | bekleme(TTFB)=${f(if (sendEnd < 0 || recvH < 0) -1.0 else recvH - sendEnd)}"
    }

    private fun applyResp(r: NetRec, resp: JSONObject) {
        r.status = resp.optInt("status")
        r.statusText = resp.optString("statusText")
        r.mime = resp.optString("mimeType")
        r.proto = resp.optString("protocol")
        r.ip = resp.optString("remoteIPAddress") + (if (resp.has("remotePort")) ":" + resp.optInt("remotePort") else "")
        r.respHeaders = hdrs(resp.optJSONObject("headers"))
        r.fromCache = resp.optBoolean("fromDiskCache") || resp.optBoolean("fromServiceWorker") || resp.optBoolean("fromPrefetchCache")
        val tm = resp.optJSONObject("timing")
        if (tm != null) {
            val queued = (tm.optDouble("requestTime", 0.0) - r.t0) * 1000
            val recvH = tm.optDouble("receiveHeadersEnd", -1.0)
            timNums[r.key] = doubleArrayOf(queued, recvH)
            meta[r.key + "|t"] = timingText(tm, queued, recvH)
        }
    }

    private fun handleNet(se: CdpSession, tab: Tab, m: String, p: JSONObject) {
        val reqId = p.optString("requestId")
        val key = se.targetId + ":" + reqId
        if (recs.size > 6000) recs.clear()
        when (m) {
            "Debugger.scriptParsed" -> onScriptParsed(se, tab, p)
            "Network.requestWillBeSent" -> {
                val req = p.optJSONObject("request") ?: return
                val red = p.optJSONObject("redirectResponse")
                if (red != null) {
                    val old = recs[key]
                    if (old != null) {
                        applyResp(old, red)
                        finishRec(se, old, false)
                    }
                }
                val r = NetRec(key, tab.host)
                r.reqId = reqId
                r.url = req.optString("url")
                r.method = req.optString("method")
                r.type = p.optString("type", "Other")
                r.docUrl = p.optString("documentURL")
                r.reqHeaders = hdrs(req.optJSONObject("headers"))
                r.postData = req.optString("postData")
                r.hasPost = req.optBoolean("hasPostData")
                r.t0 = p.optDouble("timestamp", 0.0)
                r.initiator = stackText(p.optJSONObject("initiator"))
                meta[key + "|g"] = "  Referrer-Policy: ${req.optString("referrerPolicy")} | İstek önceliği: ${req.optString("initialPriority")}\n"
                recs[key] = r
                if (r.hasPost && r.postData.isEmpty()) {
                    se.send("Network.getRequestPostData", JSONObject().put("requestId", reqId)) { res ->
                        r.postData = res.optJSONObject("result")?.optString("postData") ?: ""
                    }
                }
            }
            "Network.requestWillBeSentExtraInfo" -> {
                extraReq[key] = hdrs(p.optJSONObject("headers"))
                val ac = p.optJSONArray("associatedCookies")
                if (ac != null && ac.length() > 0) {
                    val sb = StringBuilder()
                    for (i in 0 until ac.length()) {
                        val c = ac.getJSONObject(i)
                        val ck = c.optJSONObject("cookie")
                        val br = c.optJSONArray("blockedReasons")
                        sb.append("    ${ck?.optString("name")}=${ck?.optString("value")?.take(60)} | domain=${ck?.optString("domain")} path=${ck?.optString("path")}")
                        if (br != null && br.length() > 0) sb.append(" | ENGELLENDİ: $br") else sb.append(" | gönderildi")
                        sb.append("\n")
                    }
                    cookieReq[key] = sb.toString()
                }
            }
            "Network.responseReceived" -> {
                val r = recs[key] ?: return
                val resp = p.optJSONObject("response") ?: return
                r.type = p.optString("type", r.type)
                applyResp(r, resp)
            }
            "Network.responseReceivedExtraInfo" -> {
                extraResp[key] = "    :status ${p.optInt("statusCode")}\n" + hdrs(p.optJSONObject("headers"))
                val bc = p.optJSONArray("blockedCookies")
                if (bc != null && bc.length() > 0) {
                    val sb = StringBuilder()
                    for (i in 0 until bc.length()) {
                        val c = bc.getJSONObject(i)
                        sb.append("    ${c.optString("cookieLine").take(200)} | ENGELLENDİ: ${c.optJSONArray("blockedReasons")}\n")
                    }
                    cookieResp[key] = sb.toString()
                }
            }
            "Network.loadingFinished" -> {
                val r = recs.remove(key) ?: return
                r.size = p.optLong("encodedDataLength")
                r.dt = p.optDouble("timestamp", 0.0) - r.t0
                finishRec(se, r, true)
            }
            "Network.loadingFailed" -> {
                val r = recs.remove(key) ?: return
                r.error = p.optString("errorText") + (if (p.optBoolean("canceled")) " (iptal)" else "") +
                    (if (p.has("blockedReason")) " engel=" + p.optString("blockedReason") else "")
                r.dt = p.optDouble("timestamp", 0.0) - r.t0
                finishRec(se, r, false)
            }
            "Network.webSocketCreated" -> {
                siteByHost(tab.host)?.add("WEBSOCKET", "${ts()} [WS AÇILDI] ${p.optString("url")}")
            }
            "Network.webSocketFrameReceived", "Network.webSocketFrameSent" -> {
                val s = siteByHost(tab.host) ?: return
                if (s.inc("WSF") <= 500) {
                    val fr = p.optJSONObject("response")
                    s.add(
                        "WEBSOCKET",
                        "${ts()} [${if (m.endsWith("Sent")) "GİDEN" else "GELEN"}] op=${fr?.optInt("opcode")} ${fr?.optString("payloadData")?.take(8000)}"
                    )
                }
            }
            "Network.eventSourceMessageReceived" -> {
                val s = siteByHost(tab.host) ?: return
                if (s.inc("SSE") <= 500) {
                    s.add("WEBSOCKET", "${ts()} [SSE ${p.optString("eventName")}] ${p.optString("data").take(8000)}")
                }
            }
            else -> {}
        }
    }

    /** Debugger: eval / new Function ile üretilen kod, cache'ten gelen JS ve source map adresleri. */
    private fun onScriptParsed(se: CdpSession, tab: Tab, p: JSONObject) {
        val s = siteByHost(tab.host) ?: return
        val url = p.optString("url")
        val sid = p.optString("scriptId")
        val len = p.optLong("length", 0)
        val sm = p.optString("sourceMapURL")
        if (sm.isNotEmpty()) {
            if (sm.startsWith("data:")) {
                if (s.count("B_MAP") < 30 && s.once("MAPI" + (url + sm.take(80)).hashCode())) {
                    try {
                        val b64 = sm.substringAfter("base64,", "")
                        val txt = if (b64.isNotEmpty()) String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8) else Uri.decode(sm.substringAfter(",", ""))
                        s.add("B_MAP", "[satır içi source map] $url\n\n" + txt.take(3_000_000))
                    } catch (_: Exception) {
                    }
                }
            } else {
                try {
                    val abs = URL(URL(if (url.isNotEmpty()) url else tab.pageUrl), sm).toString()
                    if (s.count("_MAP") < 30 && s.once("MAP$abs")) s.add("_MAP", abs + "\t" + url)
                } catch (_: Exception) {
                }
            }
        }
        val startLine = p.optInt("startLine")
        val startCol = p.optInt("startColumn")
        val dynamic = url.isEmpty()
        val remoteJs = url.startsWith("http") && startLine == 0 && startCol == 0
        if (!dynamic && !remoteJs) return
        if (len > 15_000_000) {
            s.add("SKIPPED", "$url [JS ${len}B çok büyük, Debugger'dan alınmadı]")
            return
        }
        if (dynamic) {
            if (len in 1..79) return
            if (!s.once("DYN" + p.optString("hash")) || s.count("B_DYN") >= 400) return
        } else {
            if (isJunk(url) || !s.once("JSBODY$url") || s.count("B_JS") >= 400) return
        }
        se.send("Debugger.getScriptSource", JSONObject().put("scriptId", sid)) { res ->
            try {
                val src = res.optJSONObject("result")?.optString("scriptSource")
                if (src != null) {
                    if (dynamic) {
                        if (src.length >= 80 && (src.length > 1500 || interesting.containsMatchIn(src))) {
                            s.add("B_DYN", "[DİNAMİK KOD — eval / new Function / inline] uzunluk=${src.length} sayfa=${tab.pageUrl}\n\n" + src.take(400_000))
                        }
                    } else {
                        s.add("B_JS", "$url\n[Debugger kaynağı, ${src.length} karakter]\n\n$src")
                    }
                    scheduleRefresh()
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun finishRec(se: CdpSession, r: NetRec, wantBody: Boolean) {
        val gmeta = meta.remove(r.key + "|g")
        val tmeta = meta.remove(r.key + "|t")
        val tn = timNums.remove(r.key)
        val rawReq = extraReq.remove(r.key)
        val rawResp = extraResp.remove(r.key)
        val ckReq = cookieReq.remove(r.key)
        val ckResp = cookieResp.remove(r.key)
        val s = siteByHost(r.siteHost) ?: return
        val detailed = r.type != "Image" && r.type != "Font" && r.type != "Stylesheet"
        if (s.count("AG_CDP") < 20000) {
            val sb = StringBuilder()
            sb.append("${ts()} [${r.type}] ${r.method} ${r.status} ${r.mime} ${r.size}B ${r.proto} ${r.url}")
            if (r.error.isNotEmpty()) sb.append("  HATA: ${r.error}")
            sb.append("\n")
            if (detailed) {
                sb.append("  GENEL: Request URL: ${r.url}\n")
                sb.append("  Request Method: ${r.method} | Status Code: ${r.status} ${r.statusText} | Remote Address: ${r.ip} | Protokol: ${r.proto}")
                if (r.fromCache) sb.append(" | ÖNBELLEKTEN")
                sb.append("\n")
                if (gmeta != null) sb.append(gmeta)
                sb.append("  MIME: ${r.mime} | Aktarılan: ${r.size}B | Toplam süre: ${(r.dt * 1000).toLong()}ms\n")
                if (r.docUrl.isNotEmpty()) sb.append("  Sayfa (document): ${r.docUrl}\n")
                sb.append(r.initiator)
                if (tmeta != null) {
                    sb.append(tmeta)
                    if (tn != null && tn[1] >= 0 && r.dt > 0) {
                        sb.append(" | içerik indirme=").append(String.format(Locale.US, "%.1f", r.dt * 1000 - tn[0] - tn[1]))
                    }
                    sb.append("\n")
                }
                sb.append("  İSTEK BAŞLIKLARI:\n").append(if (!rawReq.isNullOrEmpty()) rawReq else r.reqHeaders)
                if (r.postData.isNotEmpty()) sb.append("  POST GÖVDESİ:\n").append(r.postData.take(100_000)).append("\n")
                sb.append("  YANIT BAŞLIKLARI:\n").append(if (!rawResp.isNullOrEmpty()) rawResp else r.respHeaders)
                if (!ckReq.isNullOrEmpty() || !ckResp.isNullOrEmpty()) {
                    sb.append("  ÇEREZLER (DevTools Cookies sekmesi):\n")
                    if (!ckReq.isNullOrEmpty()) sb.append("   İstek çerezleri:\n").append(ckReq)
                    if (!ckResp.isNullOrEmpty()) sb.append("   Yanıtta engellenen çerezler:\n").append(ckResp)
                }
            }
            s.add("AG_CDP", sb.toString())
        }

        val mime = r.mime.lowercase(Locale.ROOT)
        // Site yapısı: hangi uç noktalar JSON/API, hangileri HTML
        if (r.type == "XHR" || r.type == "Fetch" || mime.contains("json")) {
            if (s.once("API" + r.method + r.url.substringBefore('?'))) s.add("S_API", "${r.method} ${r.status} ${r.type} ${r.mime} ${r.url}")
        }
        if (r.type == "Document" || mime.contains("html")) {
            if (s.once("HTM" + r.method + r.url)) s.add("S_HTML", "${r.method} ${r.status} ${r.type} ${r.url}")
        }
        if ((mime.contains("mpegurl") || mime.contains("dash+xml")) && s.once("M${r.url}")) {
            s.add("MEDYA", "[PLAYLIST (mime: ${r.mime})] ${ts()}\n${r.url}\nSayfa: ${r.docUrl}")
        }
        if (wantBody) maybeBody(se, s, r)
        scheduleRefresh()
    }

    private fun maybeBody(se: CdpSession, s: SiteData, r: NetRec) {
        if (r.error.isNotEmpty()) return
        if (r.status in setOf(0, 204, 301, 302, 303, 307, 308)) return
        val low = r.url.lowercase(Locale.ROOT)
        val ext = low.substringBefore('?').substringAfterLast('.', "")
        val mime = r.mime.lowercase(Locale.ROOT)
        // Gerçek video/ses/segment gövdelerini çekme (çok büyük)
        if (ext in segExt || ext in videoExt || ext in audioExt || mime.startsWith("video/") || mime.startsWith("audio/")) return
        if (r.type == "Stylesheet" || mime.contains("css") || r.type == "Font" || r.type == "Image" && r.size < 50_000) return
        if (s.bytesStored() > 800_000_000) return

        val textual = mime.contains("json") || mime.contains("xml") || mime.contains("text") || mime.contains("mpegurl") ||
            mime.contains("javascript") || mime.contains("html")
        val xhrGroup = r.type in setOf("XHR", "Fetch", "Other", "EventSource", "Ping", "Prefetch", "Preflight", "SignedExchange", "CSPViolationReport", "Manifest", "TextTrack", "Media")
        val sz = r.size
        val tooBig = if (r.type == "Document" || r.type == "Script") sz > 15_000_000 else sz > 10_000_000

        val wanted = when {
            r.type == "Document" -> true
            r.type == "Script" -> !isJunk(r.url)
            xhrGroup && textual -> true
            xhrGroup && !textual -> {
                // ikili/şifreli yanıt: her klasörden ilk 2'si + toplam 80, en fazla 1.5MB (gizlenmiş segment/anahtar/şifreli veri yakalamak için)
                val folder = r.url.substringBeforeLast('/')
                sz <= 1_500_000 && s.inc("SNF:$folder") <= 2 && s.inc("SNIFFS") <= 80
            }
            r.type == "Image" -> sz in 50_000..1_500_000 && s.inc("SNIFFS") <= 80
            else -> textual
        }
        if (!wanted) return
        if (tooBig) {
            s.add("SKIPPED", "${r.url} [${r.type}, ${sz}B — gövde çok büyük, alınmadı]")
            return
        }
        se.send("Network.getResponseBody", JSONObject().put("requestId", r.reqId)) { res ->
            var done = false
            try {
                val rr = res.optJSONObject("result")
                if (rr != null) {
                    val raw = rr.optString("body")
                    val b64 = rr.optBoolean("base64Encoded")
                    val bytes = if (b64) Base64.decode(raw, Base64.DEFAULT) else raw.toByteArray(Charsets.UTF_8)
                    storeBody(s, r, bytes, if (b64) null else raw, "DevTools")
                    done = true
                }
            } catch (_: Throwable) {
            }
            // Gövde alınamadıysa (ör. önbellek / 304): aynı adresi ikinci istekle indir
            if (!done && r.method == "GET") {
                fallbackPool.execute {
                    try {
                        val rs = fetch(r.url, r.docUrl, 10_000_000)
                        if (rs.err == null && rs.code in 200..299 && rs.body.isNotEmpty()) {
                            storeBody(s, r, rs.body, null, "ikinci istek (DevTools gövdeyi vermedi)")
                        }
                    } catch (_: Throwable) {
                    }
                }
            }
        }
    }

    /** DevTools "Preview" sekmesi: JSON'u girintili gösterir. */
    private fun prettyJson(t: String): String? {
        val tt = t.trim()
        if (tt.length > 3_000_000) return null
        return try {
            when {
                tt.startsWith("{") -> JSONObject(tt).toString(2).replace("\\/", "/")
                tt.startsWith("[") -> JSONArray(tt).toString(2).replace("\\/", "/")
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun storeBody(s: SiteData, r: NetRec, bytes: ByteArray, text: String?, via: String) {
        val kind = sniff(bytes)
        val low = r.url.lowercase(Locale.ROOT)
        val ext = low.substringBefore('?').substringAfterLast('.', "")
        val mime = r.mime.lowercase(Locale.ROOT)
        val head = "${r.url}\nHTTP ${r.status} ${r.mime} ${r.size}B  [tür: ${r.type}${if (kind.isNotEmpty()) ", içerik: $kind" else ""}, kaynak: $via]\n\n"
        val mediaKinds = listOf("MPEG-TS", "MP4/M4V", "WebM/MKV", "AVI", "FLV", "OGG", "MP3")
        when {
            kind.contains("HLS") || kind.contains("DASH") || low.contains(".m3u8") || low.contains(".mpd") ||
                mime.contains("mpegurl") || mime.contains("dash") -> {
                s.add("B_PL", head + decodeText(bytes).take(300_000))
                if (s.once("M${r.url}")) s.add("MEDYA", "[PLAYLIST (içerikten)] ${ts()}\n${r.url}\nSayfa: ${r.docUrl}")
            }
            kind in mediaKinds -> {
                if (s.once("G${r.url}")) {
                    s.add(
                        "MEDYA",
                        "[GİZLENMİŞ MEDYA: $kind] ${ts()}\n${r.url}\n  tür=${r.type} mime=${r.mime} boyut=${r.size}B\n  Sayfa: ${r.docUrl}"
                    )
                }
            }
            r.type == "Image" -> {}
            ext == "key" || (low.contains("key") && bytes.size == 16) -> {
                s.add("B_KEY", head + "HEX: " + bytes.joinToString("") { "%02x".format(it) })
            }
            r.type == "TextTrack" || ext in subExt || kind.contains("WebVTT") -> {
                s.add("B_SUB", head + decodeText(bytes).take(500_000))
            }
            r.type == "Document" -> {
                if (s.count("B_DOC") < 150) s.add("B_DOC", head + decodeText(bytes).take(5_000_000))
            }
            r.type == "Script" || ext in jsExt -> {
                if (!isJunk(r.url) && s.count("B_JS") < 400 && s.once("JSBODY${r.url}")) {
                    s.add("B_JS", head + decodeText(bytes))
                }
            }
            else -> {
                val t = text ?: decodeText(bytes)
                if (printable(t)) {
                    if (s.count("B_OTHER") < 800) {
                        val pj = prettyJson(t)
                        s.add("B_OTHER", head + (if (pj != null) "[ÖNİZLEME — JSON biçimli]\n$pj" else t.take(3_000_000)))
                    }
                } else if (s.count("B_BIN") < 150) {
                    val n = minOf(bytes.size, 48_000)
                    s.add(
                        "B_BIN",
                        head + "[İKİLİ/ŞİFRELİ VERİ ${bytes.size} bayt]\nHEX(ilk 64): " +
                            bytes.take(64).joinToString("") { "%02x".format(it) } +
                            "\nBASE64(ilk $n bayt):\n" + Base64.encodeToString(bytes, 0, n, Base64.NO_WRAP)
                    )
                }
            }
        }
        scheduleRefresh()
    }

    // ---------- İşlem tamam (arka planda, ekran/uygulama değişse de devam eder) ----------

    private fun openDownload(name: String): DlHandle {
        if (Build.VERSION.SDK_INT >= 29) {
            val cv = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                ?: throw Exception("Dosya oluşturulamadı")
            val os = contentResolver.openOutputStream(uri) ?: throw Exception("Dosya açılamadı")
            return DlHandle(os, "Download/$name")
        }
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        dir.mkdirs()
        return DlHandle(FileOutputStream(File(dir, name)), "Download/$name")
    }

    private fun finishSite() {
        val t = cur
        val s = siteOf(t)
        if (s == null) {
            Toast.makeText(this, "Önce bir siteye gir", Toast.LENGTH_SHORT).show()
            return
        }
        val host = s.host
        val page = t.pageUrl
        status.text = "Rapor hazırlanıyor… (uygulamadan çıksan da devam eder)"
        doneBtn.isEnabled = false
        activeReports.incrementAndGet()
        startKeepAlive()
        Thread {
            var wl: PowerManager.WakeLock? = null
            try {
                wl = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sy:report")
                wl.acquire(60 * 60 * 1000L)
            } catch (_: Exception) {
            }
            var msg: String
            var ok = false
            try {
                val name = "CS_${host}_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.txt"
                val h = openDownload(name)
                val w = BufferedWriter(OutputStreamWriter(h.out, Charsets.UTF_8), 1 shl 16)
                try {
                    buildReport(s, page, w)
                    ok = true
                } catch (e: Throwable) {
                    try {
                        w.append("\n\n[RAPOR HATASI: $e]\n")
                    } catch (_: Throwable) {
                    }
                }
                try {
                    w.flush()
                } catch (_: Throwable) {
                }
                try {
                    w.close()
                } catch (_: Throwable) {
                }
                if (ok) {
                    s.clear()
                    synchronized(sites) { sites.remove(host) }
                    msg = "Kaydedildi: ${h.path}"
                } else {
                    msg = "Kısmen kaydedildi (hata var, veriler korundu): ${h.path}"
                }
            } catch (e: Throwable) {
                msg = "Hata: ${e.message}"
            }
            try {
                wl?.release()
            } catch (_: Exception) {
            }
            notifyUser(msg)
            ui.post {
                doneBtn.isEnabled = true
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                scheduleRefresh()
            }
            if (activeReports.decrementAndGet() == 0 && destroyed) stopKeepAlive()
        }.start()
    }

    private fun buildReport(s: SiteData, page: String, out: Writer) {
        val sb: Appendable = out
        val dec = StringBuilder()
        val subs = LinkedHashMap<String, String>()
        val subRe = Regex("""https?://[^\s"'\\<>()]+?\.(?:vtt|srt|ass|ssa)(?:\?[^\s"'\\<>()]*)?""", RegexOption.IGNORE_CASE)
        val cdpOn = s.count("AG_CDP") > 0

        fun h(t: String) {
            sb.append("\n\n################ ").append(t).append(" ################\n")
        }

        /** Metni tek tek tarar: packer/base64/hex çözer, altyazı adreslerini toplar (metni hafızada tutmaz). */
        fun scan(label: String, text: String) {
            try {
                if (dec.length < 40_000_000) {
                    val d = deepDecode(text)
                    if (d.isNotBlank()) dec.append("\n=== ").append(label).append(" ===\n").append(d)
                }
                if (subs.size < 200 && text.length <= 3_000_000) {
                    for (m in subRe.findAll(text.replace("\\/", "/"))) {
                        subs.putIfAbsent(m.value, page)
                        if (subs.size >= 200) break
                    }
                }
            } catch (_: Throwable) {
            }
        }

        fun section(key: String, title: String, scanIt: Boolean) {
            try {
                val n = s.count(key)
                if (n == 0) return
                h("$title [$n]")
                var i = 0
                s.forEach(key) { x ->
                    i++
                    sb.append("\n--- #").append(i.toString()).append(" ---\n").append(x).append("\n")
                    if (scanIt) scan("$key #$i", x)
                }
            } catch (e: Throwable) {
                sb.append("\n[BÖLÜM HATASI $key: ${e.message}]\n")
            }
        }

        // ---- Başlık ----
        sb.append("===== CLOUDSTREAM SİTE ANALİZ RAPORU =====\n")
        sb.append("Site: ${s.host}\nSon sayfa: $page\nTarih: ${Date()}\nUser-Agent: $ua\n")
        sb.append("Cookie (site): ${CookieManager.getInstance().getCookie("https://" + s.host) ?: "-"}\n")
        sb.append(
            "DevTools (CDP) bağlantısı: " +
                (if (cdpOn) "AÇIK — Headers/Response/Preview/Initiator/Timing/Cookies + Debugger (eval kodu, source map) WebView'in kendi katmanından alındı; önbellek kapalı (304 yok)"
                else "KAPALI — sadece istek tarafı + ikinci istekler kullanıldı") + "\n"
        )
        sb.append("NOT: HTML bölümü sunucunun döndürdüğü ham HTML'dir (CloudStream/Jsoup'un göreceği), 'RENDERED HTML' ise JS çalıştıktan sonraki sayfadır.\n")

        // ---- Özet ----
        try {
            val typeCount = LinkedHashMap<String, Int>()
            val methodCount = LinkedHashMap<String, Int>()
            val statusCount = LinkedHashMap<String, Int>()
            val lineRe = Regex("^\\S+ \\[(.*?)\\] (\\S+)(?: (\\d{3}))?")
            s.forEach(if (cdpOn) "AG_CDP" else "ISTEKLER") { rec ->
                val m = lineRe.find(rec.substringBefore('\n'))
                if (m != null) {
                    val t = m.groupValues[1]
                    val me = m.groupValues[2]
                    val st = m.groupValues[3]
                    typeCount[t] = (typeCount[t] ?: 0) + 1
                    methodCount[me] = (methodCount[me] ?: 0) + 1
                    if (st.isNotEmpty()) statusCount[st] = (statusCount[st] ?: 0) + 1
                }
            }
            h("0) ÖZET — site yapısı (HTML mi JSON mu), istek türleri, metotlar, durum kodları")
            sb.append("Toplam istek: ${typeCount.values.sum()}\n")
            sb.append("İstek türleri: ").append(typeCount.entries.joinToString(", ") { "${it.key}=${it.value}" }).append("\n")
            sb.append("HTTP metotları: ").append(methodCount.entries.joinToString(", ") { "${it.key}=${it.value}" }).append("\n")
            sb.append("Durum kodları: ").append(statusCount.entries.joinToString(", ") { "${it.key}=${it.value}" }).append("\n")
            val nApi = s.count("S_API")
            val nHtml = s.count("S_HTML")
            sb.append("\nJSON / API uç noktaları (XHR, Fetch, JSON yanıtlar): $nApi\n")
            var c = 0
            s.forEach("S_API") { if (c++ < 600) sb.append("  ").append(it).append("\n") }
            sb.append("\nHTML sayfalar (Document ve html yanıtlar): $nHtml\n")
            c = 0
            s.forEach("S_HTML") { if (c++ < 600) sb.append("  ").append(it).append("\n") }
        } catch (e: Throwable) {
            sb.append("\n[ÖZET HATASI: ${e.message}]\n")
        }

        // ---- Sayfa içinden toplananlar ----
        section("NAVIGASYON", "1) NAVİGASYON (gidilen sayfalar, POST'lar)", false)
        section("TIKLAMA", "2) TIKLAMALAR (kaynak/buton tıklamaları)", false)
        section("SITE_HARITASI", "3) SİTE HARİTASI (menü, tür/kategori bağlantıları, tüm başlıklar, bölüm blokları, yol özeti)", true)
        section("MEDYA", "4) MEDYA (m3u8/mpd/mp4/webm/avi/mkv/ts/ses/altyazı/gizlenmiş medya/video elemanı)", false)
        section("ALTYAZI", "5) ALTYAZI / <track> ETİKETLERİ", false)
        section("IFRAME", "6) IFRAME / EMBED adresleri", false)
        section("XHR_FETCH", "7) XHR / FETCH / BEACON (istek başlıkları+gövde, yanıt başlıkları+içerik — sayfa JS'inin gördüğü)", true)
        section("PERFORMANS", "8) AĞ ZAMANLAMASI (initiator | HTTP durum | boyut | süre | protokol | URL)", false)
        section("WEBSOCKET", "9) WEBSOCKET KARELERİ / SSE (DevTools)", false)
        section("COZULEN", "10) ÇALIŞMA ANINDA ÇÖZÜLEN VERİLER (atob/btoa, AES/DES/HMAC/SHA/MD5 CryptoJS, WebCrypto tüm işlemler+anahtarlar, JSON.parse, new Function, postMessage...)", true)
        section("POPUP", "11) window.open ile AÇILAN PENCERELER", false)
        section("SNAPSHOT", "12) SAYFA / PLAYER YAPISI (RENDERED HTML, inline JS, player config, global değişkenler, formlar, kart yapısı, kaynak butonları)", true)

        // ---- HTML ----
        if (s.count("B_DOC") > 0) {
            section("B_DOC", "13) HTML YANITLARI — WebView'in sunucudan aldığı ham HTML (ana sayfalar + iframe/embed)", true)
        } else {
            try {
                val navs = s.list("_NAV").take(25)
                if (navs.isNotEmpty()) {
                    h("13) HAM HTML — ikinci istekle indirildi [${navs.size}]")
                    navs.forEach { u ->
                        val t = http(u, "https://${s.host}/", 2_000_000)
                        sb.append("\n--- HAM HTML: $u ---\n").append(t).append("\n")
                        scan("HAM HTML $u", t)
                    }
                }
                val ifs = s.list("_IF").distinct().take(20)
                if (ifs.isNotEmpty()) {
                    h("13b) IFRAME / EMBED SAYFALARI (ikinci istekle) [${ifs.size}]")
                    ifs.forEach { e ->
                        val p = e.split("\t")
                        val t = http(p[0], p.getOrElse(1) { page }, 1_000_000)
                        sb.append("\n--- IFRAME: ${p[0]} (Referer: ${p.getOrElse(1) { "" }}) ---\n").append(t).append("\n")
                        scan("IFRAME ${p[0]}", t)
                    }
                }
            } catch (e: Throwable) {
                sb.append("\n[HTML BÖLÜMÜ HATASI: ${e.message}]\n")
            }
        }

        // ---- JS ----
        if (s.count("B_JS") > 0) {
            section("B_JS", "14) JS DOSYALARI — bundle/chunk/player kodları, tam içerik (WebView'in çalıştırdığı)", true)
        } else {
            try {
                val js = s.list("_JS").filter { u -> !isJunk(u) }.take(80)
                if (js.isNotEmpty()) {
                    h("14) JS DOSYALARI (ikinci istekle indirildi) [${js.size}]")
                    js.forEach { u ->
                        val t = http(u, page, 15_000_000)
                        sb.append("\n--- JS: $u ---\n").append(t).append("\n")
                        scan("JS $u", t)
                    }
                }
            } catch (e: Throwable) {
                sb.append("\n[JS BÖLÜMÜ HATASI: ${e.message}]\n")
            }
        }
        section("B_DYN", "15) DİNAMİK KOD — eval / new Function / packer'ın açtığı kod (Debugger'dan, çalıştığı hâliyle)", true)

        // ---- Source map ----
        try {
            val maps = s.list("_MAP").distinct().take(15)
            if (s.count("B_MAP") > 0 || maps.isNotEmpty()) {
                h("16) SOURCE MAP — bundle'ın orijinal kaynak kodu")
                s.forEach("B_MAP") { sb.append("\n--- MAP (satır içi) ---\n").append(it).append("\n") }
                maps.forEach { e ->
                    val p = e.split("\t")
                    val r = fetch(p[0], page, 4_000_000)
                    sb.append("\n--- SOURCE MAP: ${p[0]} (script: ${p.getOrElse(1) { "" }}) ---\nHTTP ${r.code}\n")
                    sb.append(if (r.err != null) "İNDİRME HATASI: ${r.err}" else decodeText(r.body)).append("\n")
                }
            }
        } catch (e: Throwable) {
            sb.append("\n[SOURCE MAP HATASI: ${e.message}]\n")
        }

        // ---- Playlist / anahtar ----
        try {
            val gotPl = HashSet<String>()
            s.forEach("B_PL") { gotPl.add(it.substringBefore('\n')) }
            val pl = s.list("_PL").distinct().toMutableList()

            if (!cdpOn) {
                val unk = s.list("_UNK").distinct().take(300)
                if (unk.isNotEmpty()) {
                    h("17a) TÜR TESPİTİ — uzantısız/bilinmeyen isteklerin gerçek türü (ikinci istek) [${unk.size}]")
                    val ex = Executors.newFixedThreadPool(6)
                    try {
                        val futs = unk.map { e ->
                            ex.submit(Callable {
                                val p = e.split("\t")
                                probe(p[0], p.getOrElse(1) { page })
                            })
                        }
                        for (f in futs) {
                            val pr = try { f.get() } catch (_: Exception) { null } ?: continue
                            sb.append("${pr.kind.ifEmpty { "?" }} | HTTP ${pr.code} | ${pr.ct} | ${pr.len} | ${pr.url}\n")
                            if ((pr.kind.contains("HLS") || pr.kind.contains("DASH")) && pl.none { it.startsWith(pr.url + "\t") }) {
                                pl.add(pr.url + "\t" + pr.ref)
                            }
                        }
                    } finally {
                        ex.shutdown()
                    }
                }
            }

            val plFetch = pl.filter { e -> e.substringBefore("\t") !in gotPl }.take(20)
            if (s.count("B_PL") + plFetch.size + s.count("B_KEY") > 0) {
                h("17) M3U8 / MPD İÇERİKLERİ + ANAHTARLAR + ALTYAZI PLAYLIST'LERİ")
                var i = 0
                s.forEach("B_PL") { x ->
                    i++
                    sb.append("\n--- PLAYLIST #$i (WebView'in aldığı) ---\n").append(x).append("\n")
                }
                s.forEach("B_KEY") { sb.append("\n--- ANAHTAR (WebView'in aldığı) ---\n").append(it).append("\n") }
                plFetch.forEach { e ->
                    val p = e.split("\t")
                    val ref = p.getOrElse(1) { page }
                    val r = fetch(p[0], ref, 300_000)
                    val body = if (r.err != null) "İNDİRME HATASI: ${r.err}" else decodeText(r.body)
                    sb.append("\n--- PLAYLIST: ${p[0]} (ikinci istek, Referer: $ref) ---\nHTTP ${r.code}\n${r.headers}\n\n$body\n")
                    if (r.err == null) expand(p[0], ref, body, sb)
                }
            }
        } catch (e: Throwable) {
            sb.append("\n[PLAYLIST BÖLÜMÜ HATASI: ${e.message}]\n")
        }

        // ---- Altyazı dosyaları ----
        try {
            val gotSub = HashSet<String>()
            s.forEach("B_SUB") { gotSub.add(it.substringBefore('\n')) }
            s.list("_SUB").forEach { e ->
                val p = e.split("\t")
                subs.putIfAbsent(p[0], p.getOrElse(1) { page })
            }
            val subFetch = subs.entries.filter { it.key !in gotSub }.take(30)
            if (s.count("B_SUB") + subFetch.size > 0) {
                h("18) ALTYAZI DOSYALARI (içerik)")
                s.forEach("B_SUB") { sb.append("\n--- ALTYAZI (WebView'in aldığı) ---\n").append(it).append("\n") }
                for ((u, ref) in subFetch) {
                    sb.append("\n--- ALTYAZI: $u (ikinci istek, Referer: $ref) ---\n").append(http(u, ref, 500_000)).append("\n")
                }
            }
        } catch (e: Throwable) {
            sb.append("\n[ALTYAZI BÖLÜMÜ HATASI: ${e.message}]\n")
        }

        val segs = s.counterList("SEG:")
        if (segs.isNotEmpty()) {
            h("19) SEGMENT ÖZETİ (.ts/.m4s klasörleri ve kaç parça istendi)")
            segs.forEach { (folder, n) -> sb.append("$n adet  →  $folder/\n") }
        }

        section("B_OTHER", "20) DİĞER YANITLAR — json/xml/metin gövdeleri, Preview/Response (WebView'in aldığı)", true)
        section("B_BIN", "21) İKİLİ / ŞİFRELİ YANITLAR (hex + base64 önizleme — şifre çözme için)", false)
        section("SKIPPED", "22) ALINMAYAN (çok büyük) GÖVDELER", false)

        if (dec.isNotEmpty()) {
            h("23) STATİK ÇÖZÜLEN VERİLER (packer eval açıldı, base64/hex/unicode/url-encode çözüldü)")
            sb.append(dec)
        }

        // ---- Ağ sekmesi (tümü, akıtılarak) ----
        try {
            val key = if (cdpOn) "AG_CDP" else "ISTEKLER"
            val n = s.count(key)
            if (n > 0) {
                h("24) AĞ SEKMESİ — tüm istekler${if (cdpOn) " (DevTools: Headers, Initiator, Timing, Cookies, POST gövdesi)" else ""} [$n]")
                s.forEach(key) { sb.append(it).append("\n") }
            }
        } catch (e: Throwable) {
            sb.append("\n[AĞ SEKMESİ HATASI: ${e.message}]\n")
        }
        sb.append("\n\n===== RAPOR SONU =====\n")
    }

    // ---------- Ağ (DevTools yoksa / gövde alınamazsa yedek yol) ----------

    private fun fetch(u: String, referer: String, max: Int, extra: Map<String, String> = emptyMap()): Resp {
        return try {
            val c = URL(u).openConnection() as HttpURLConnection
            c.connectTimeout = 12000
            c.readTimeout = 20000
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
            extra.forEach { (k, v) -> c.setRequestProperty(k, v) }
            CookieManager.getInstance().getCookie(u)?.let { c.setRequestProperty("Cookie", it) }
            val code = c.responseCode
            val stream = if (code >= 400) c.errorStream else c.inputStream
            val buf = ByteArrayOutputStream()
            stream?.use { ins ->
                val tmp = ByteArray(16384)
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
        } catch (e: Throwable) {
            Resp(0, "", ByteArray(0), e.message ?: "hata")
        }
    }

    private fun headerValue(r: Resp, name: String): String =
        r.headers.lines().firstOrNull { it.startsWith("$name:", ignoreCase = true) }?.substringAfter(":")?.trim() ?: ""

    /** İlk baytlara bakarak gerçek dosya türünü bulur (m3u8, mp4, ts, webm/mkv, avi, flv, mpd...). */
    private fun sniff(b: ByteArray): String {
        fun a(off: Int, len: Int): String = if (off + len <= b.size) String(b, off, len, Charsets.ISO_8859_1) else ""
        return when {
            a(0, 7) == "#EXTM3U" -> "HLS m3u8"
            a(4, 4) == "ftyp" -> "MP4/M4V"
            b.size > 188 && b[0] == 0x47.toByte() && b[188] == 0x47.toByte() -> "MPEG-TS"
            b.size >= 4 && b[0] == 0x1A.toByte() && b[1] == 0x45.toByte() && b[2] == 0xDF.toByte() && b[3] == 0xA3.toByte() -> "WebM/MKV"
            a(0, 4) == "RIFF" && a(8, 4) == "AVI " -> "AVI"
            a(0, 3) == "FLV" -> "FLV"
            a(0, 6) == "WEBVTT" -> "WebVTT altyazı"
            a(0, 4) == "OggS" -> "OGG"
            a(0, 3) == "ID3" -> "MP3"
            String(b, 0, minOf(b.size, 1024), Charsets.ISO_8859_1).contains("<MPD") -> "DASH mpd"
            else -> ""
        }
    }

    private fun probe(u: String, ref: String): Probe {
        val r = fetch(u, ref, 1024, mapOf("Range" to "bytes=0-1023"))
        if (r.err != null) return Probe(u, ref, 0, "-", "-", "HATA: ${r.err}")
        val ct = headerValue(r, "Content-Type")
        val len = headerValue(r, "Content-Range").ifEmpty { headerValue(r, "Content-Length") }.ifEmpty { "-" }
        var kind = sniff(r.body)
        if (kind.isEmpty()) {
            val lc = ct.lowercase(Locale.ROOT)
            kind = when {
                lc.contains("mpegurl") -> "HLS m3u8"
                lc.contains("dash") -> "DASH mpd"
                lc.contains("video") -> "video ($ct)"
                lc.contains("audio") -> "ses ($ct)"
                lc.contains("json") -> "JSON"
                lc.contains("html") -> "HTML"
                lc.contains("javascript") -> "JS"
                lc.contains("text") -> "metin"
                else -> ""
            }
        }
        return Probe(u, ref, r.code, ct.ifEmpty { "-" }, len, kind)
    }

    /** UTF-8 değilse (eski Türkçe içerikler) windows-1254 olarak çözer. */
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
    private fun expand(base: String, ref: String, body: String, sb: Appendable) {
        var variants = 0
        var segs = 0
        for (line in body.lines()) {
            val l = line.trim()
            if (l.startsWith("#EXT-X-MEDIA") && l.contains("SUBTITLES")) {
                val uri = Regex("URI=\"([^\"]+)\"").find(l)?.groupValues?.get(1) ?: continue
                val su = try { URL(URL(base), uri).toString() } catch (_: Exception) { continue }
                sb.append("\n[ALTYAZI PLAYLIST] $su\n").append(http(su, ref, 100_000)).append("\n")
            } else if (l.startsWith("#EXT-X-KEY") || l.startsWith("#EXT-X-SESSION-KEY")) {
                val uri = Regex("URI=\"([^\"]+)\"").find(l)?.groupValues?.get(1) ?: continue
                val ku = try { URL(URL(base), uri).toString() } catch (_: Exception) { continue }
                val r = fetch(ku, ref, 256)
                sb.append("\n[ANAHTAR] $ku\nHTTP ${r.code}\nHEX: ${r.body.joinToString("") { "%02x".format(it) }}\nTEXT: ${String(r.body, Charsets.ISO_8859_1).take(200)}\n")
            } else if (l.isNotEmpty() && !l.startsWith("#")) {
                val abs = try { URL(URL(base), l).toString() } catch (_: Exception) { continue }
                if (l.contains("m3u8") && variants < 4) {
                    variants++
                    sb.append("\n--- ALT PLAYLIST: $abs ---\n").append(http(abs, ref, 150_000)).append("\n")
                } else if (!l.contains("m3u8") && segs < 3) {
                    segs++
                    sb.append("[İLK SEGMENT] $abs\n")
                }
            }
        }
    }

    // ---------- Statik çözücüler ----------

    private fun printable(s: String): Boolean =
        s.isNotEmpty() && s.count { it.code in 32..126 || it == '\n' || it == '\t' || it == '\r' || it.code > 160 } > s.length * 0.9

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
        val t = if (text.length > 3_000_000) text.substring(0, 3_000_000) else text
        val sb = StringBuilder()
        for (u in unpack(t)) sb.append("[PACKER AÇILDI]\n").append(u.take(150_000)).append("\n\n")

        val interesting = Regex("https?:|m3u8|\\.mp4|file|source|iframe|\\{\"")
        var n = 0
        for (m in Regex("[A-Za-z0-9+/]{40,}={0,2}").findAll(t)) {
            if (n >= 40) break
            val padded = m.value + "=".repeat((4 - m.value.length % 4) % 4)
            val d = try { String(Base64.decode(padded, Base64.DEFAULT), Charsets.UTF_8) } catch (_: Exception) { continue }
            if (printable(d) && interesting.containsMatchIn(d)) {
                n++
                sb.append("[BASE64]\n").append(m.value.take(120)).append("…\n=> ").append(d.take(8000)).append("\n\n")
            }
        }
        n = 0
        for (m in Regex("(?:\\\\x[0-9a-fA-F]{2}){6,}").findAll(t)) {
            if (n++ >= 40) break
            val d = Regex("\\\\x([0-9a-fA-F]{2})").replace(m.value) { it.groupValues[1].toInt(16).toChar().toString() }
            if (interesting.containsMatchIn(d)) sb.append("[HEX ESCAPE]\n").append(d.take(4000)).append("\n\n")
        }
        n = 0
        for (m in Regex("(?:\\\\u[0-9a-fA-F]{4}){6,}").findAll(t)) {
            if (n++ >= 40) break
            val d = Regex("\\\\u([0-9a-fA-F]{4})").replace(m.value) { it.groupValues[1].toInt(16).toChar().toString() }
            if (interesting.containsMatchIn(d)) sb.append("[UNICODE ESCAPE]\n").append(d.take(4000)).append("\n\n")
        }
        n = 0
        for (m in Regex("(?:%[0-9A-Fa-f]{2}[\\w.\\-~]*){8,}").findAll(t)) {
            if (n++ >= 40) break
            val d = Uri.decode(m.value)
            if (interesting.containsMatchIn(d)) sb.append("[URL-ENCODED]\n").append(d.take(4000)).append("\n\n")
        }
        return sb.toString()
    }
}
