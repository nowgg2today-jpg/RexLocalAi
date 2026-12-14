package com.rexizz.rexlocalai
import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.webkit.*
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewClientCompat
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : AppCompatActivity() {
    private lateinit var webView: WebView
    private var serverProc: Process? = null
    private var fileCb: ValueCallback<Array<Uri>>? = null

    private val pickFile = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val uris = WebChromeClient.FileChooserParams.parseResult(res.resultCode, res.data)
        fileCb?.onReceiveValue(uris)
        fileCb = null
    }

    inner class RexBridge {
        @JavascriptInterface
        fun downloadAndStart(modelId: String, urlStr: String) {
            Thread {
                try {
                    val dir = File(filesDir, "models").apply { mkdirs() }
                    val file = File(dir, "$modelId.gguf")
                    if (!file.exists() || file.length() < 1024 * 1024) {
                        val tmp = File(dir, "$modelId.tmp")
                        var conn = URL(urlStr).openConnection() as HttpURLConnection
                        conn.instanceFollowRedirects = true
                        conn.connect()
                        while (conn.responseCode in 300..399) {
                            val next = conn.getHeaderField("Location")
                            conn.disconnect()
                            conn = URL(next).openConnection() as HttpURLConnection
                            conn.connect()
                        }
                        if (conn.responseCode !in 200..299) throw Exception("HTTP ${conn.responseCode}")
                        val total = conn.contentLengthLong.coerceAtLeast(1L)
                        conn.inputStream.use { input ->
                            FileOutputStream(tmp).use { out ->
                                val buf = ByteArray(32768)
                                var loaded = 0L
                                var lastPct = -1
                                while (true) {
                                    val n = input.read(buf)
                                    if (n <= 0) break
                                    out.write(buf, 0, n)
                                    loaded += n
                                    val pct = ((loaded * 100) / total).toInt().coerceIn(0, 100)
                                    if (pct != lastPct) {
                                        lastPct = pct
                                        runOnUiThread { webView.evaluateJavascript("window.onDlProgress($pct)", null) }
                                    }
                                }
                            }
                        }
                        tmp.renameTo(file)
                    }
                    runOnUiThread { webView.evaluateJavascript("window.onDlProgress(100,'Starting native AI...')", null) }
                    serverProc?.destroy()
                    val bin = File(applicationInfo.nativeLibraryDir, "libllamaserver.so").absolutePath
                    serverProc = ProcessBuilder(bin, "-m", file.absolutePath, "-c", "2048", "-t", "4", "--host", "127.0.0.1", "--port", "8085")
                        .redirectErrorStream(true).start()
                    var ready = false
                    for (i in 1..40) {
                        try {
                            val c = URL("http://127.0.0.1:8085/health").openConnection() as HttpURLConnection
                            if (c.responseCode == 200) { ready = true; break }
                        } catch (_: Exception) {}
                        Thread.sleep(250)
                    }
                    runOnUiThread {
                        if (ready) webView.evaluateJavascript("window.onModelReady('$modelId')", null)
                        else webView.evaluateJavascript("window.onModelError('Engine timeout')", null)
                    }
                } catch (e: Exception) {
                    val msg = (e.message ?: "Error").replace("'", "")
                    runOnUiThread { webView.evaluateJavascript("window.onModelError('$msg')", null) }
                }
            }.start()
        }

        @JavascriptInterface
        fun isDownloaded(modelId: String): Boolean {
            val f = File(File(filesDir, "models"), "$modelId.gguf")
            return f.exists() && f.length() > 1024 * 1024
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#070A10")
        window.navigationBarColor = Color.parseColor("#070A10")
        val loader = WebViewAssetLoader.Builder().addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this)).build()
        webView = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#070A10"))
            settings.apply { javaScriptEnabled = true; domStorageEnabled = true; databaseEnabled = true }
            addJavascriptInterface(RexBridge(), "RexNative")
            webViewClient = object : WebViewClientCompat() {
                override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? = loader.shouldInterceptRequest(r.url)
            }
            webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(v: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean {
                    fileCb?.onReceiveValue(null)
                    fileCb = cb
                    pickFile.launch(p.createIntent())
                    return true
                }
            }
        }
        setContentView(webView)
        webView.loadUrl("https://appassets.androidplatform.net/assets/index.html")
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (webView.canGoBack()) webView.goBack() else finish() }
        })
    }

    override fun onDestroy() { super.onDestroy(); serverProc?.destroy() }
}
