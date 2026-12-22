package com.maha.videodownloader.ui.browser

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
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

    private val mobileUA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    private val desktopUA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    private val videoHookJs = """
        (function() {
            if (window.__mahaHooked) return;
            window.__mahaHooked = true;
            function scanVideos() {
                document.querySelectorAll('video').forEach(function(v) {
                    if (v.currentSrc && v.currentSrc.startsWith('http')) {
                        MahaBridge.onVideoDetected(v.currentSrc);
                    }
                    v.querySelectorAll('source').forEach(function(s) {
                        if (s.src && s.src.startsWith('http')) {
                            MahaBridge.onVideoDetected(s.src);
                        }
                    });
                });
            }
            document.addEventListener('play', function(e) {
                scanVideos();
            }, true);
            setInterval(scanVideos, 2500);
        })();
    """.trimIndent()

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
            userAgentString = mobileUA
        }
        binding.webView.addJavascriptInterface(MahaJsBridge(), "MahaBridge")

        binding.webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (_binding == null) return
                binding.webProgress.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
                binding.webProgress.progress = newProgress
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

        binding.fabDetectedVideos.setOnClickListener { inspectDetectedAndShowSheet() }
        binding.webView.loadUrl("https://www.google.com")
    }

    private fun loadUserInput(input: String) {
        detectedUrls.clear()
        updateFabState()
        val trimmed = input.trim()
        val target = when {
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            trimmed.contains(".") && !trimmed.contains(" ") -> "https://$trimmed"
            else -> "https://www.google.com/search?q=${android.net.Uri.encode(trimmed)}"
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
            }
        }
    }

    override fun onDestroyView() {
        binding.webView.destroy()
        super.onDestroyView()
        _binding = null
    }
}
