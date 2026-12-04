package com.maha.videodownloadererp

import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var erpWebView: WebView
    private lateinit var browserWebView: WebView
    private val mediaRegex = Regex("""\.(mp4|webm|mov|m4v|ogg|mp3|m4a)(\?.*)?$""", RegexOption.IGNORE_CASE)

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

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

        erpWebView = findViewById(R.id.erpWebView)
        browserWebView = findViewById(R.id.browserWebView)

        configureWebView(erpWebView)
        configureWebView(browserWebView)

        erpWebView.addJavascriptInterface(MahaAndroidBridge(this), "MahaAndroidBridge")
        erpWebView.webViewClient = WebViewClient()
        erpWebView.webChromeClient = WebChromeClient()
        erpWebView.loadUrl("file:///android_asset/MAHA_VIDEO_DOWNLOADER_ERP.html")

        browserWebView.webViewClient = object : WebViewClient() {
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
                        browserWebView.visibility = View.GONE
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

    inner class MahaAndroidBridge(private val context: Context) {
        @JavascriptInterface
        fun openUrl(url: String) {
            runOnUiThread {
                browserWebView.visibility = View.VISIBLE
                browserWebView.loadUrl(url)
            }
        }

        @JavascriptInterface
        fun closeBrowserPanel() {
            runOnUiThread {
                browserWebView.visibility = View.GONE
            }
        }

        @JavascriptInterface
        fun startDownload(url: String, fileName: String, mimeType: String) {
            runOnUiThread {
                try {
                    val req = DownloadManager.Request(Uri.parse(url)).apply {
                        setTitle(fileName)
                        setDescription("Downloading via MAHA Video Downloader ERP")
                        setMimeType(mimeType.ifBlank { "video/mp4" })
                        setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                        setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
                        setAllowedOverMetered(true)
                        setAllowedOverRoaming(true)
                    }
                    val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                    dm.enqueue(req)
                    Toast.makeText(context, "Download started: $fileName", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(context, "Download failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
