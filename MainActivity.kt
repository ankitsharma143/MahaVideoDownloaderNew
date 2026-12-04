package com.maha.videodownloadererp

import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.BufferedInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var erpWebView: WebView
    private lateinit var browserWebView: WebView
    private lateinit var nativeBrowserBar: LinearLayout
    private lateinit var txtNativeUrl: TextView

    private val mainHandler = Handler(Looper.getMainLooper())
    private val mediaRegex = Regex("""\.(mp4|webm|mov|m4v|ogg|mp3|m4a|m3u8|mpd)(\?.*)?$""", RegexOption.IGNORE_CASE)
    private var selectedTreeUri: Uri? = null

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    private val folderPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            } catch (_: Exception) { }
            selectedTreeUri = uri
            getSharedPreferences("maha_erp_prefs", Context.MODE_PRIVATE)
                .edit().putString("tree_uri", uri.toString()).apply()
            val name = extractFolderName(uri)
            erpWebView.post {
                val safeName = JSONObject.quote(name)
                erpWebView.evaluateJavascript(
                    "window.MahaMediaBridge && window.MahaMediaBridge.onFolderSelected($safeName);",
                    null
                )
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        val savedUri = getSharedPreferences("maha_erp_prefs", Context.MODE_PRIVATE).getString("tree_uri", null)
        if (!savedUri.isNullOrBlank()) {
            selectedTreeUri = Uri.parse(savedUri)
        }

        erpWebView = findViewById(R.id.erpWebView)
        browserWebView = findViewById(R.id.browserWebView)
        nativeBrowserBar = findViewById(R.id.nativeBrowserBar)
        txtNativeUrl = findViewById(R.id.txtNativeUrl)

        findViewById<Button>(R.id.btnNativeBack).setOnClickListener {
            if (browserWebView.canGoBack()) browserWebView.goBack()
        }
        findViewById<Button>(R.id.btnNativeFwd).setOnClickListener {
            if (browserWebView.canGoForward()) browserWebView.goForward()
        }
        findViewById<Button>(R.id.btnNativeScan).setOnClickListener {
            injectVideoDetector(browserWebView)
            Toast.makeText(this, "Scanning page for playable videos...", Toast.LENGTH_SHORT).show()
        }
        findViewById<Button>(R.id.btnNativeClose).setOnClickListener {
            hideNativeBrowser()
        }

        configureWebView(erpWebView)
        configureWebView(browserWebView)

        erpWebView.addJavascriptInterface(MahaAndroidBridge(this), "MahaAndroidBridge")
        erpWebView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                selectedTreeUri?.let { uri ->
                    val safeName = JSONObject.quote(extractFolderName(uri))
                    erpWebView.evaluateJavascript(
                        "window.MahaMediaBridge && window.MahaMediaBridge.onFolderSelected($safeName);",
                        null
                    )
                }
            }
        }
        erpWebView.webChromeClient = WebChromeClient()
        erpWebView.loadUrl("file:///android_asset/MAHA_VIDEO_DOWNLOADER_ERP.html")

        browserWebView.addJavascriptInterface(PageSnifferBridge(), "MahaPageSniffer")
        browserWebView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                txtNativeUrl.text = url ?: "In-App Browser"
                view?.let { injectVideoDetector(it) }
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val url = request?.url?.toString().orEmpty()
                if (url.startsWith("https://") && mediaRegex.containsMatchIn(url)) {
                    val mime = guessMime(url)
                    val title = Uri.parse(url).lastPathSegment ?: "detected_media.mp4"
                    notifyErpMediaDetected(url, title, mime)
                }
                return super.shouldInterceptRequest(view, request)
            }
        }
        browserWebView.webChromeClient = WebChromeClient()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (browserWebView.visibility == View.VISIBLE) {
                    if (browserWebView.canGoBack()) {
                        browserWebView.goBack()
                    } else {
                        hideNativeBrowser()
                    }
                } else if (erpWebView.canGoBack()) {
                    erpWebView.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    private fun hideNativeBrowser() {
        nativeBrowserBar.visibility = View.GONE
        browserWebView.visibility = View.GONE
        erpWebView.visibility = View.VISIBLE
    }

    private fun showNativeBrowser(url: String) {
        erpWebView.visibility = View.GONE
        nativeBrowserBar.visibility = View.VISIBLE
        browserWebView.visibility = View.VISIBLE
        txtNativeUrl.text = url
        browserWebView.loadUrl(url)
    }

    private fun injectVideoDetector(wv: WebView) {
        val js = """
            (function(){
              if (window.__mahaSniffed) {
                scanNow();
                return;
              }
              window.__mahaSniffed = true;
              function report(src, title, mime) {
                if (!src || src.startsWith('blob:') || src.startsWith('data:')) return;
                if (window.MahaPageSniffer) {
                  window.MahaPageSniffer.onVideoFound(src, title || document.title || 'video', mime || 'video/mp4');
                }
              }
              function scanNow() {
                document.querySelectorAll('video, audio').forEach(function(el) {
                  if (el.mediaKeys) return;
                  var src = el.currentSrc || el.src;
                  if (!src) {
                    var s = el.querySelector('source[src]');
                    if (s) src = s.src;
                  }
                  if (src) report(src, document.title, el.tagName === 'AUDIO' ? 'audio/mpeg' : 'video/mp4');
                  if (!el.__mahaBound) {
                    el.__mahaBound = true;
                    el.addEventListener('play', function() {
                      if (el.mediaKeys) return;
                      var pSrc = el.currentSrc || el.src;
                      if (pSrc) report(pSrc, document.title, el.tagName === 'AUDIO' ? 'audio/mpeg' : 'video/mp4');
                    });
                  }
                });
              }
              scanNow();
              new MutationObserver(scanNow).observe(document.documentElement || document.body, { childList: true, subtree: true });
            })();
        """.trimIndent()
        wv.evaluateJavascript(js, null)
    }

    private fun extractFolderName(uri: Uri): String {
        val last = uri.lastPathSegment ?: return "Selected Folder"
        return last.substringAfter(':', last).ifBlank { "Selected Folder" }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView(wv: WebView) {
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            userAgentString = WebSettings.getDefaultUserAgent(this@MainActivity)
        }
    }

    private fun guessMime(url: String): String {
        val lower = url.lowercase(Locale.US)
        return when {
            lower.contains(".webm") -> "video/webm"
            lower.contains(".mov") -> "video/quicktime"
            lower.contains(".ogg") -> "audio/ogg"
            lower.contains(".mp3") -> "audio/mpeg"
            lower.contains(".m4a") -> "audio/mp4"
            else -> "video/mp4"
        }
    }

    private fun notifyErpMediaDetected(url: String, title: String, mime: String) {
        val json = JSONObject().apply {
            put("url", url)
            put("title", title)
            put("mime", mime)
            put("resolution", "Original Quality")
        }.toString()

        erpWebView.post {
            erpWebView.evaluateJavascript(
                "window.MahaMediaBridge && window.MahaMediaBridge.onNativeMediaDetected($json);",
                null
            )
        }
    }

    private fun sendDownloadUpdate(
        dlId: String,
        status: String,
        progress: Int,
        totalBytes: Long,
        receivedBytes: Long,
        errorMsg: String = ""
    ) {
        val sId = JSONObject.quote(dlId)
        val sStatus = JSONObject.quote(status)
        val sErr = JSONObject.quote(errorMsg)
        erpWebView.post {
            erpWebView.evaluateJavascript(
                "window.MahaMediaBridge && window.MahaMediaBridge.onNativeDownloadUpdate($sId, $sStatus, $progress, $totalBytes, $receivedBytes, $sErr);",
                null
            )
        }
    }

    inner class PageSnifferBridge {
        @JavascriptInterface
        fun onVideoFound(url: String, title: String, mime: String) {
            notifyErpMediaDetected(url, title, mime)
        }
    }

    inner class MahaAndroidBridge(private val context: Context) {
        @JavascriptInterface
        fun openUrl(url: String) {
            runOnUiThread { showNativeBrowser(url) }
        }

        @JavascriptInterface
        fun closeBrowserPanel() {
            runOnUiThread { hideNativeBrowser() }
        }

        @JavascriptInterface
        fun pickFolder() {
            runOnUiThread { folderPickerLauncher.launch(null) }
        }

        @JavascriptInterface
        fun saveBase64File(dlId: String, fileName: String, mimeType: String, base64Data: String) {
            Thread {
                try {
                    val bytes = android.util.Base64.decode(base64Data, android.util.Base64.DEFAULT)
                    val treeUri = selectedTreeUri
                    if (treeUri != null) {
                        val docId = DocumentsContract.getTreeDocumentId(treeUri)
                        val dirUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        val targetUri = DocumentsContract.createDocument(contentResolver, dirUri, mimeType, fileName)
                            ?: throw IllegalStateException("Could not create file in selected folder")
                        contentResolver.openOutputStream(targetUri)?.use { it.write(bytes) }
                            ?: throw IllegalStateException("Cannot write to selected folder")
                    } else {
                        val outDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                        if (!outDir.exists()) outDir.mkdirs()
                        val outFile = java.io.File(outDir, fileName)
                        outFile.writeBytes(bytes)
                    }
                    val total = bytes.size.toLong()
                    sendDownloadUpdate(dlId, "completed", 100, total, total)
                    runOnUiThread {
                        Toast.makeText(context, "Saved: $fileName", Toast.LENGTH_SHORT).show()
                    }
                } catch (e: Exception) {
                    sendDownloadUpdate(dlId, "failed", 0, 0, 0, e.message ?: "Blob save failed")
                }
            }.start()
        }

        @JavascriptInterface
        fun startDownload(dlId: String, url: String, fileName: String, mimeType: String) {
            Thread {
                try {
                    val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                        requestMethod = "HEAD"
                        instanceFollowRedirects = true
                        connectTimeout = 10000
                        readTimeout = 10000
                        setRequestProperty("User-Agent", WebSettings.getDefaultUserAgent(context))
                    }
                    val code = conn.responseCode
                    val ct = (conn.contentType ?: "").lowercase(Locale.US)
                    val len = conn.contentLengthLong
                    conn.disconnect()

                    if (ct.contains("text/html")) {
                        sendDownloadUpdate(
                            dlId, "failed", 0, 0, 0,
                            "This URL is a webpage (HTML), not a direct video file. Open it in Smart Browser and play the video to detect the real media stream."
                        )
                        runOnUiThread {
                            Toast.makeText(context, "Webpage detected — play video in browser first!", Toast.LENGTH_LONG).show()
                        }
                        return@Thread
                    }

                    val treeUri = selectedTreeUri
                    if (treeUri != null) {
                        downloadToSafFolder(dlId, url, fileName, mimeType.ifBlank { ct.ifBlank { "video/mp4" } }, treeUri, len)
                    } else {
                        enqueueSystemDownloadManager(dlId, url, fileName, mimeType.ifBlank { "video/mp4" }, code)
                    }
                } catch (e: Exception) {
                    val treeUri = selectedTreeUri
                    if (treeUri != null) {
                        sendDownloadUpdate(dlId, "failed", 0, 0, 0, e.message ?: "Download error")
                    } else {
                        enqueueSystemDownloadManager(dlId, url, fileName, mimeType.ifBlank { "video/mp4" }, 0)
                    }
                }
            }.start()
        }

        private fun downloadToSafFolder(
            dlId: String,
            url: String,
            fileName: String,
            mimeType: String,
            treeUri: Uri,
            expectedLen: Long
        ) {
            try {
                val docId = DocumentsContract.getTreeDocumentId(treeUri)
                val dirUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                val targetUri = DocumentsContract.createDocument(contentResolver, dirUri, mimeType, fileName)
                    ?: throw IllegalStateException("Could not create file in selected folder")

                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 15000
                    readTimeout = 20000
                    setRequestProperty("User-Agent", WebSettings.getDefaultUserAgent(context))
                }
                val total = if (conn.contentLengthLong > 0) conn.contentLengthLong else expectedLen
                val ct = (conn.contentType ?: "").lowercase(Locale.US)
                if (ct.contains("text/html")) {
                    conn.disconnect()
                    DocumentsContract.deleteDocument(contentResolver, targetUri)
                    sendDownloadUpdate(dlId, "failed", 0, 0, 0, "URL returned HTML webpage instead of video.")
                    return
                }

                var received = 0L
                var lastPct = -1
                BufferedInputStream(conn.inputStream).use { input ->
                    contentResolver.openOutputStream(targetUri)?.use { output ->
                        val buf = ByteArray(16384)
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            output.write(buf, 0, read)
                            received += read
                            if (total > 0) {
                                val pct = ((received * 100) / total).toInt().coerceIn(0, 99)
                                if (pct != lastPct && pct % 5 == 0) {
                                    lastPct = pct
                                    sendDownloadUpdate(dlId, "active", pct, total, received)
                                }
                            }
                        }
                    } ?: throw IllegalStateException("Cannot write to selected folder")
                }
                conn.disconnect()
                sendDownloadUpdate(dlId, "completed", 100, if (total > 0) total else received, received)
                runOnUiThread {
                    Toast.makeText(context, "Saved to folder: $fileName", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                sendDownloadUpdate(dlId, "failed", 0, 0, 0, e.message ?: "Folder write failed")
            }
        }

        private fun enqueueSystemDownloadManager(
            dlId: String,
            url: String,
            fileName: String,
            mimeType: String,
            headCode: Int
        ) {
            runOnUiThread {
                try {
                    val req = DownloadManager.Request(Uri.parse(url)).apply {
                        setTitle(fileName)
                        setDescription("Downloading via MAHA Video Downloader ERP")
                        setMimeType(mimeType)
                        setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                        setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
                        setAllowedOverMetered(true)
                        setAllowedOverRoaming(true)
                    }
                    val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                    val sysId = dm.enqueue(req)
                    Toast.makeText(context, "Download started: $fileName", Toast.LENGTH_SHORT).show()
                    pollDownloadManager(dlId, dm, sysId)
                } catch (e: Exception) {
                    sendDownloadUpdate(dlId, "failed", 0, 0, 0, e.message ?: "DownloadManager error")
                }
            }
        }

        private fun pollDownloadManager(dlId: String, dm: DownloadManager, sysId: Long) {
            val poller = object : Runnable {
                override fun run() {
                    val q = DownloadManager.Query().setFilterById(sysId)
                    val c: Cursor? = dm.query(q)
                    if (c != null && c.moveToFirst()) {
                        val status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                        val bytesDown = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                        val bytesTotal = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                        c.close()

                        val pct = if (bytesTotal > 0) ((bytesDown * 100) / bytesTotal).toInt().coerceIn(0, 100) else 10
                        when (status) {
                            DownloadManager.STATUS_SUCCESSFUL -> {
                                sendDownloadUpdate(dlId, "completed", 100, bytesTotal, bytesDown)
                                return
                            }
                            DownloadManager.STATUS_FAILED -> {
                                sendDownloadUpdate(dlId, "failed", pct, bytesTotal, bytesDown, "Android DownloadManager failed")
                                return
                            }
                            else -> {
                                sendDownloadUpdate(dlId, "active", pct, bytesTotal, bytesDown)
                                mainHandler.postDelayed(this, 600)
                            }
                        }
                    } else {
                        c?.close()
                    }
                }
            }
            mainHandler.postDelayed(poller, 500)
        }
    }
}
