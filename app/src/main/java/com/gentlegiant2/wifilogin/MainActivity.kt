package com.gentlegiant2.wifilogin

import android.app.Activity
import android.content.ContentValues
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONTokener
import java.util.Collections
import kotlin.concurrent.thread

private const val PORTAL = "https://controller.access.network/"

/** Version one: shows the portal and saves its code, so the automatic login can be written. */
class MainActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var status: TextView
    private val main = Handler(Looper.getMainLooper())
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private var wifi: Network? = null

    private val events = Collections.synchronizedList(mutableListOf<String>())
    private val urls = Collections.synchronizedSet(linkedSetOf<String>())
    private val typed = Collections.synchronizedSet(mutableSetOf<String>())
    private val pages = LinkedHashMap<String, String>()

    private val wifiCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = main.post {
            if (wifi == null) {
                wifi = network
                // The portal is only reachable over Wi-Fi, even when mobile data is on.
                connectivity.bindProcessToNetwork(network)
                status.text = "Go through your whole login here, then tap Save capture."
                web.loadUrl(PORTAL)
            }
        }.let {}

        override fun onLost(network: Network) = main.post {
            if (wifi == network) {
                wifi = null
                connectivity.bindProcessToNetwork(null)
                status.text = "Wi-Fi lost. Reconnect to the guest network."
            }
        }.let {}
    }

    private val snapshot = object : Runnable {
        override fun run() {
            web.evaluateJavascript(SNAPSHOT) { json ->
                val page = JSONTokener(json).nextValue() as? String ?: return@evaluateJavascript
                // One copy per screen: typing alone does not count as a new one.
                val key = page.replace(Regex("value=\"[^\"]*\""), "")
                if (pages.size < 60) pages[key] = page
            }
            main.postDelayed(this, 700)
        }
    }

    inner class Bridge {
        @JavascriptInterface fun log(entry: String) { if (events.size < 500) events.add(entry) }
        @JavascriptInterface fun typed(value: String) { typed.add(value) }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        status = TextView(this).apply { text = "Waiting for Wi-Fi…"; setPadding(32, 24, 32, 24) }
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.addJavascriptInterface(Bridge(), "Cap")
        val early = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        if (early) WebViewCompat.addDocumentStartJavaScript(web, HOOK, setOf("*"))
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                urls.add("${request.method} ${request.url}")
                return null
            }
            override fun onPageFinished(view: WebView, url: String) {
                if (!early) view.evaluateJavascript(HOOK, null)
            }
        }
        val save = Button(this).apply { text = "Save capture"; setOnClickListener { save() } }
        val reload = Button(this).apply {
            text = "Open portal"
            setOnClickListener { web.loadUrl(PORTAL) }
        }
        val buttons = LinearLayout(this).apply {
            addView(reload, LinearLayout.LayoutParams(0, -2, 1f))
            addView(save, LinearLayout.LayoutParams(0, -2, 1f))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            addView(status)
            addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(buttons)
        }
        setContentView(root)
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        connectivity.registerNetworkCallback(request, wifiCallback)
        main.post(snapshot)
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        connectivity.unregisterNetworkCallback(wifiCallback)
        connectivity.bindProcessToNetwork(null)
        web.destroy()
        super.onDestroy()
    }

    private fun save() {
        val requested = urls.toList()
        val seen = events.toList()
        val screens = pages.values.toList()
        val values = typed.toList()
        val network = wifi
        status.text = "Saving…"
        thread {
            val out = StringBuilder("== REQUESTS ==\n")
            requested.forEach { out.appendLine(it) }
            out.appendLine("\n== EVENTS ==")
            seen.forEach { out.appendLine(it) }
            screens.forEachIndexed { i, page -> out.appendLine("\n== SCREEN ${i + 1} ==\n$page") }
            requested.map { it.substringAfter(' ') }.distinct()
                .filter { Uri.parse(it).path?.endsWith(".js") == true }
                .take(30)
                .forEach { url ->
                    val code = runCatching {
                        val c = network!!.openConnection(java.net.URL(url))
                        c.connectTimeout = 5000
                        c.readTimeout = 5000
                        c.getInputStream().bufferedReader().use { it.readText().take(400_000) }
                    }.getOrElse { "could not download: $it" }
                    out.appendLine("\n== SCRIPT $url ==\n$code")
                }
            val ok = runCatching { write(blank(out.toString(), values, requested)) }
            main.post {
                val message = ok.fold({ "Saved to Downloads: $it" }, { "Could not save: ${it.message}" })
                status.text = message
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Blanks what was typed in and anything that looks like a password or token. */
    private fun blank(text: String, values: List<String>, requested: List<String>): String {
        var result = text
        values.filter { v -> v.length >= 3 && requested.none { it.contains(v) } }
            .sortedByDescending { it.length }
            .forEach { v ->
                result = result.replace(v, "[blanked]").replace(Uri.encode(v), "[blanked]")
            }
        val secret = "(?i)(\\\\?\"[a-z_]*(?:passw|pwd|token|secret)[a-z_]*\\\\?\"\\s*:\\s*\\\\?\")[^\"\\\\]+"
        return result.replace(Regex(secret), "$1[blanked]")
    }

    private fun write(text: String): String {
        val name = "portal-capture-${System.currentTimeMillis() / 1000}.txt"
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
        contentResolver.openOutputStream(uri)!!.use { it.write(text.toByteArray()) }
        return name
    }
}
