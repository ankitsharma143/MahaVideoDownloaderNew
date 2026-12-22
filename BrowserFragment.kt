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
import com.maha.videodownloader.model.VideoFormatOption
import com.maha.videodownloader.network.MediaAnalyzer
import com.maha.videodownloader.ui.common.QualityPickerBottomSheet
import kotlinx.coroutines.launch
import java.util.Collections

class BrowserFragment : Fragment() {

    private var _binding: FragmentBrowserBinding? = null
    private val binding get() = _binding!!

    private val detectedUrls = Collections.synchronizedSet(LinkedHashSet<String>())
    private var currentPageUrl: String? = null
    private var isDesktopMode = false
    private var isPrivateMode = false

    private val mobileUA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    private val desktopUA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    private val videoHookJs =
        "(function(){" +
            "if(window.__mahaHooked)return;window.__mahaHooked=true;" +
            "function scan(){" +
            "document.querySelectorAll('video').forEach(function(v){" +
            "if(v.currentSrc&&v.currentSrc.startsWith('http')){MahaBridge.onVideoDetected(v.currentSrc);}" +
            "v.querySelectorAll('source').forEach(function(s){" +
            "if(s.src&&s.src.startsWith('http')){MahaBridge.onVideoDetected(s.src);}" +
            "});});}" +
            "document.addEventListener('play',function(){scan();},true);" +
            "setInterval(scan,2500);" +
        "})();"

    inner class MahaJsBridge {
        @JavascriptInterface
        fun onVideoDetected(url: String) {
            if (url.startsWith("http") && detectedUrls.add(url)) {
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
            override fun onPageFinished(view: WebView?, url: String?) {
                currentPageUrl = url
                if (_binding != null && !url.isNullOrBlank()) {
                    binding.etAddressBar.setText(url)
                }
                view?.evaluateJavascript(videoHookJs, null)
                super.onPageFinished(view, url)
            }

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val url = request?.url?.toString().orEmpty()
                if (isCandidateMediaUrl(url)) {
                    if (detectedUrls.add(url)) {
                        activity?.runOnUiThread { updateFabState() }
                    }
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
            if (binding.webView.canGoBack()) binding.webView.goBack()
        }

        binding.btnForward.setOnClickListener {
            if (binding.webView.canGoForward()) binding.webView.goForward()
        }

        binding.btnReload.setOnClickListener {
            detectedUrls.clear()
            updateFabState()
            binding.webView.reload()
        }

        binding.btnDesktopToggle.setOnClickListener {
            isDesktopMode = !isDesktopMode
            binding.btnDesktopToggle.text = if (isDesktopMode) "Desk" else "Mob"
            binding.webView.settings.userAgentString = if (isDesktopMode) desktopUA else mobileUA
            binding.webView.reload()
        }

        binding.btnPrivateToggle.setOnClickListener {
            setPrivateMode(!isPrivateMode)
        }

        binding.btnExitPrivate.setOnClickListener {
            setPrivateMode(false)
        }

        binding.fabDetectedVideos.setOnClickListener { inspectDetectedAndShowSheet() }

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

    private fun clearPrivateData() {
        detectedUrls.clear()
        updateFabState()
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
        WebStorage.getInstance().deleteAllData()
        binding.webView.clearCache(true)
        binding.webView.clearHistory()
        binding.webView.clearFormData()
    }

    fun handleBackPress(): Boolean {
        if (_binding != null && binding.webView.canGoBack()) {
            binding.webView.goBack()
            return true
        }
        return false
    }

    private fun loadUserInput(input: String) {
        detectedUrls.clear()
        updateFabState()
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
        val count = detectedUrls.size
        if (count > 0) {
            binding.fabDetectedVideos.visibility = View.VISIBLE
            binding.fabDetectedVideos.text = "Download ($count)"
        } else {
            binding.fabDetectedVideos.visibility = View.GONE
        }
    }

    private fun inspectDetectedAndShowSheet() {
        val snapshot = synchronized(detectedUrls) { detectedUrls.toList() }
        viewLifecycleOwner.lifecycleScope.launch {
            val allOptions = mutableListOf<VideoFormatOption>()
            for (u in snapshot.take(10)) {
                try {
                    allOptions.addAll(MediaAnalyzer.analyzeUrl(u, currentPageUrl))
                } catch (_: Exception) {
                }
            }
            if (allOptions.isNotEmpty() && isAdded) {
                QualityPickerBottomSheet(allOptions.distinctBy { it.url })
                    .show(parentFragmentManager, "browser_quality_sheet")
            } else if (isAdded) {
                Toast.makeText(requireContext(), "No non-DRM video stream found on this page", Toast.LENGTH_SHORT).show()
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
