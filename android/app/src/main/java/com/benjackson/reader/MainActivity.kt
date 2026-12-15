package com.benjackson.reader

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.view.KeyEvent
import android.view.WindowManager
import android.webkit.*
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.documentfile.provider.DocumentFile
import androidx.webkit.WebViewAssetLoader
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream

class MainActivity : ComponentActivity() {
    private lateinit var web: WebView
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private val prefs by lazy { getSharedPreferences("reader", MODE_PRIVATE) }
    private val host = "appassets.androidplatform.net"
    @Volatile private var volumeKeys = false

    private val pickFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        fileCallback?.onReceiveValue(uris.toTypedArray()); fileCallback = null
    }
    private val pickTree = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            prefs.edit().putString("tree", uri.toString()).apply()
            web.evaluateJavascript("window.onAndroidFolder&&onAndroidFolder()", null)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        immersive()

        val loader = WebViewAssetLoader.Builder()
            .setDomain(host)
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .addPathHandler("/book/") { path ->
                try {
                    val uri = Uri.parse(Uri.decode(path))
                    WebResourceResponse("application/epub+zip", null, contentResolver.openInputStream(uri))
                } catch (e: Exception) {
                    WebResourceResponse("text/plain", null, 404, "Not found", mapOf("Access-Control-Allow-Origin" to "*"), ByteArrayInputStream(ByteArray(0)))
                }
            }
            .build()

        web = WebView(this)
        setContentView(web)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = false
            mediaPlaybackRequiresUserGesture = false
            setSupportMultipleWindows(false)
        }
        web.setBackgroundColor(0xff0c0c0c.toInt())
        web.addJavascriptInterface(Bridge(), "AndroidBridge")
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(request.url)
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.url.host == host) return false
                try { startActivity(Intent(Intent.ACTION_VIEW, request.url)) } catch (_: Exception) {}
                return true
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(v: WebView, cb: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                fileCallback?.onReceiveValue(null); fileCallback = cb
                try { pickFiles.launch(arrayOf("application/epub+zip", "application/octet-stream", "application/zip")) }
                catch (e: Exception) { fileCallback = null; return false }
                return true
            }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                web.evaluateJavascript("window.androidBack?androidBack():false") { r ->
                    if (r != "true") { isEnabled = false; onBackPressedDispatcher.onBackPressed(); isEnabled = true }
                }
            }
        })
        if (savedInstanceState != null) web.restoreState(savedInstanceState)
        else web.loadUrl("https://$host/assets/index.html")
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handleIntent(intent) }

    private fun handleIntent(i: Intent?) {
        val uri = i?.data ?: return
        if (i.action != Intent.ACTION_VIEW) return
        val name = DocumentFile.fromSingleUri(this, uri)?.name ?: "book.epub"
        val js = "window.androidOpen?androidOpen(${JSONObject.quote(bookUrl(uri))},${JSONObject.quote(name)}):(window.pendingOpen=[${JSONObject.quote(bookUrl(uri))},${JSONObject.quote(name)}])"
        web.postDelayed({ web.evaluateJavascript(js, null) }, 600)
    }

    private fun bookUrl(uri: Uri) = "https://$host/book/" + Uri.encode(uri.toString())

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); web.saveState(outState) }
    override fun onWindowFocusChanged(hasFocus: Boolean) { super.onWindowFocusChanged(hasFocus); if (hasFocus) immersive() }

    private fun immersive() {
        val c = WindowInsetsControllerCompat(window, window.decorView)
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        c.hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val k = event.keyCode
        if (volumeKeys && (k == KeyEvent.KEYCODE_VOLUME_DOWN || k == KeyEvent.KEYCODE_VOLUME_UP)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                val dir = if (k == KeyEvent.KEYCODE_VOLUME_DOWN) "next" else "prev"
                web.evaluateJavascript("window.androidKey&&androidKey('$dir')", null)
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    inner class Bridge {
        @JavascriptInterface fun setVolumeKeys(on: Boolean) { volumeKeys = on }
        @JavascriptInterface fun keepAwake(on: Boolean) {
            runOnUiThread { if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        }
        @JavascriptInterface fun pickFolder() { runOnUiThread { pickTree.launch(null) } }
        @JavascriptInterface fun folderName(): String {
            val t = prefs.getString("tree", null) ?: return ""
            return DocumentFile.fromTreeUri(this@MainActivity, Uri.parse(t))?.name ?: "Books"
        }
        @JavascriptInterface fun hasAccess(): Boolean {
            val t = prefs.getString("tree", null) ?: return false
            return contentResolver.persistedUriPermissions.any { it.uri.toString() == t && it.isReadPermission }
        }
        @JavascriptInterface fun listBooks(): String {
            val out = JSONArray()
            val t = prefs.getString("tree", null) ?: return out.toString()
            val root = DocumentFile.fromTreeUri(this@MainActivity, Uri.parse(t)) ?: return out.toString()
            fun walk(d: DocumentFile, path: List<String>, depth: Int) {
                for (f in d.listFiles()) {
                    val n = f.name ?: continue
                    if (f.isDirectory) { if (depth < 5 && !n.startsWith(".")) walk(f, path + n, depth + 1) }
                    else if (n.endsWith(".epub", true)) {
                        val p = JSONArray(); (path + n).forEach { p.put(it) }
                        out.put(JSONObject().put("name", n).put("size", f.length()).put("url", bookUrl(f.uri)).put("path", p))
                    }
                }
            }
            try { walk(root, emptyList(), 0) } catch (_: Exception) {}
            return out.toString()
        }
    }
}
