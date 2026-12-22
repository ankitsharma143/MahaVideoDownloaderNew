package com.maha.videodownloader.ui.browser

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.maha.videodownloader.MainActivity
import com.maha.videodownloader.R
import com.maha.videodownloader.databinding.FragmentBrowserBinding
import com.maha.videodownloader.network.MediaAnalyzer
import com.maha.videodownloader.ui.common.QualityPickerBottomSheet
import kotlinx.coroutines.launch

class BrowserFragment : Fragment() {

    private var _binding: FragmentBrowserBinding? = null
    private val binding get() = _binding!!

    // Holds ONLY the single video that the user actively played
    @Volatile
    private var activePlayingUrl: String? = null
    @Volatile
    private var activePlayingTitle: String? = null

    // Recent media request fallback ONLY used when a played <video> uses blob:/MSE
    @Volatile
    private var lastMediaRequestUrl: String? = null
    @Volatile
    private var lastMediaRequestTimeMs: Long = 0L

    private var currentPageUrl: String? = null
    private var isDesktopMode = false
    private var isPrivateMode = false

    private val mobileUA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    private val desktopUA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    // Triggers ONLY when a <video> actually starts playing (play / playing events)
    private val videoPlayHookJs =
        "(function(){" +
            "if(window.__mahaPlayHooked)return;window.__mahaPlayHooked=true;" +
            "function handlePlay(e){" +
            "var v=e.target;" +
            "if(!v||v.tagName!=='VIDEO')return;" +
            "var src=v.currentSrc||v.src||'';" +
            "if(!src){var s=v.querySelector('source');if(s)src=s.src||'';}" +
            "var title=document.title||'Playing Video';" +
            "if(src.startsWith('http://')||src.startsWith('https://')){" +
            "MahaBridge.onVideoPlayed(src,title);" +
            "}else if(src.startsWith('blob:')){" +
            "MahaBridge.onBlobVideoPlayed(title);" +
            "}" +
            "}" +
            "document.addEventListener('play',handlePlay,true);" +
            "document.addEventListener('playing',handlePlay,true);" +
        "})();"

    inner class MahaJsBridge {
        @JavascriptInterface
        fun onVideoPlayed(url: String, pageTitle: String) {
            if (url.startsWith("http://") || url.startsWith("https://")) {
                activePlayingUrl = url
                activePlayingTitle = pageTitle.ifBlank { null }
                activity?.runOnUiThread { updateFabState() }
            }
        }

        @JavascriptInterface
        fun onBlobVideoPlayed(pageTitle: String) {
            val now = System.currentTimeMillis()
            val candidate = lastMediaRequestUrl
            if (candidate != null && (now - lastMediaRequestTimeMs) <= 15_000L) {
                activePlayingUrl = candidate
                activePlayingTitle = pageTitle.ifBlank { null }
                activity?.runOnUiThread { updateFabState() }
            }
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentBrowserBinding.inflate(inflater, container, false)
        return binding.root
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            userAgentString = mobileUA
        }
        binding.webView.addJavascriptInterface(MahaJsBridge(), "MahaBridge")

        binding.webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (_binding == null) return
                binding.webProgress.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
                binding.webProgress.progress = newProgress
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                (activity as? MainActivity)?.enterFullscreen(view, callback)
            }

            override fun onHideCustomView() {
                (activity as? MainActivity)?.exitFullscreen()
            }
        }

        binding.webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                clearActiveVideo()
                super.onPageStarted(view, url, favicon)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                currentPageUrl = url
                if (_binding != null && !url.isNullOrBlank()) {
                    binding.etAddressBar.setText(url)
                }
                view?.evaluateJavascript(videoPlayHookJs, null)
                super.onPageFinished(view, url)
            }

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val url = request?.url?.toString().orEmpty()
                if (isCandidateMediaUrl(url)) {
                    // Only record quietly; do NOT show FAB until the user actually plays a video
                    lastMediaRequestUrl = url
                    lastMediaRequestTimeMs = System.currentTimeMillis()
                }
                return super.shouldInterceptRequest(view, request)
            }
        }

        binding.etAddressBar.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO) {
                loadUserInput(binding.etAddressBar.text.toString())
                true
            } else false
        }

        binding.btnBack.setOnClickListener {
            if (binding.webView.canGoBack()) {
                clearActiveVideo()
                binding.webView.goBack()
            }
        }

        binding.btnForward.setOnClickListener {
            if (binding.webView.canGoForward()) {
                clearActiveVideo()
                binding.webView.goForward()
            }
        }

        binding.btnReload.setOnClickListener {
            clearActiveVideo()
            binding.webView.reload()
        }

        binding.btnDesktopToggle.setOnClickListener {
            isDesktopMode = !isDesktopMode
            binding.btnDesktopToggle.text = if (isDesktopMode) "Desk" else "Mob"
            binding.webView.settings.userAgentString = if (isDesktopMode) desktopUA else mobileUA
            clearActiveVideo()
            binding.webView.reload()
        }

        binding.btnPrivateToggle.setOnClickListener { setPrivateMode(!isPrivateMode) }
        binding.btnExitPrivate.setOnClickListener { setPrivateMode(false) }

        binding.fabDetectedVideos.setOnClickListener { inspectPlayingVideoAndShowSheet() }

        applyPrivateModeUi()
        binding.webView.loadUrl(if (isPrivateMode) "https://duckduckgo.com" else "https://www.google.com")
    }

    fun setPrivateMode(enabled: Boolean) {
        isPrivateMode = enabled
        if (_binding == null) return
        clearPrivateData()
        applyPrivateModeUi()
        if (enabled) {
            Toast.makeText(requireContext(), "Private Browsing ON", Toast.LENGTH_SHORT).show()
            binding.webView.loadUrl("https://duckduckgo.com")
        } else {
            Toast.makeText(requireContext(), "Private data cleared", Toast.LENGTH_SHORT).show()
            binding.webView.loadUrl("https://www.google.com")
        }
    }

    private fun applyPrivateModeUi() {
        val cookieManager = CookieManager.getInstance()
        if (isPrivateMode) {
            binding.privateBanner.visibility = View.VISIBLE
            binding.webView.settings.cacheMode = WebSettings.LOAD_NO_CACHE
            cookieManager.setAcceptCookie(false)
            binding.btnPrivateToggle.setColorFilter(
                ContextCompat.getColor(requireContext(), R.color.brand_primary)
            )
        } else {
            binding.privateBanner.visibility = View.GONE
            binding.webView.settings.cacheMode = WebSettings.LOAD_DEFAULT
            cookieManager.setAcceptCookie(true)
            binding.btnPrivateToggle.clearColorFilter()
        }
    }

    private fun clearActiveVideo() {
        activePlayingUrl = null
        activePlayingTitle = null
        lastMediaRequestUrl = null
        lastMediaRequestTimeMs = 0L
        activity?.runOnUiThread { updateFabState() }
    }

    private fun clearPrivateData() {
        clearActiveVideo()
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
        WebStorage.getInstance().deleteAllData()
        binding.webView.clearCache(true)
        binding.webView.clearHistory()
        binding.webView.clearFormData()
    }

    fun handleBackPress(): Boolean {
        if (_binding != null && binding.webView.canGoBack()) {
            clearActiveVideo()
            binding.webView.goBack()
            return true
        }
        return false
    }

    private fun loadUserInput(input: String) {
        clearActiveVideo()
        val trimmed = input.trim()
        val searchBase = if (isPrivateMode) "https://duckduckgo.com/?q=" else "https://www.google.com/search?q="
        val target = when {
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            trimmed.contains(".") && !trimmed.contains(" ") -> "https://$trimmed"
            else -> "$searchBase${android.net.Uri.encode(trimmed)}"
        }
        binding.webView.loadUrl(target)
    }

    private fun isCandidateMediaUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains(".mp4") ||
            lower.contains(".webm") ||
            lower.contains(".m3u8") ||
            lower.contains(".mpd") ||
            lower.contains(".mkv")
    }

    private fun updateFabState() {
        if (_binding == null) return
        if (!activePlayingUrl.isNullOrBlank()) {
            binding.fabDetectedVideos.visibility = View.VISIBLE
            binding.fabDetectedVideos.text = "Download Video"
        } else {
            binding.fabDetectedVideos.visibility = View.GONE
        }
    }

    private fun inspectPlayingVideoAndShowSheet() {
        val playingUrl = activePlayingUrl ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val options = MediaAnalyzer.analyzeUrl(playingUrl, currentPageUrl)
                if (options.isNotEmpty() && isAdded) {
                    val customTitle = activePlayingTitle?.replace(Regex("[^a-zA-Z0-9._ -]"), "")?.trim()?.take(40)
                    val labeled = if (!customTitle.isNullOrBlank()) {
                        options.map { it.copy(title = "${customTitle}_${it.qualityLabel.substringBefore(" ")}") }
                    } else {
                        options
                    }
                    QualityPickerBottomSheet(labeled.distinctBy { it.url })
                        .show(parentFragmentManager, "browser_quality_sheet")
                } else if (isAdded) {
                    Toast.makeText(requireContext(), "This playing video is DRM-protected or cannot be downloaded", Toast.LENGTH_SHORT).show()
                }
            } catch (_: Exception) {
                if (isAdded) {
                    Toast.makeText(requireContext(), "Could not fetch playing video formats", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onDestroyView() {
        if (isPrivateMode) clearPrivateData()
        binding.webView.destroy()
        super.onDestroyView()
        _binding = null
    }
}
