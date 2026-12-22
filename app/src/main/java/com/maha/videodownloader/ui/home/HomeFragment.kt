package com.maha.videodownloader.ui.home

import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.maha.videodownloader.MainActivity
import com.maha.videodownloader.databinding.FragmentHomeBinding
import com.maha.videodownloader.network.MediaAnalyzer
import com.maha.videodownloader.ui.common.QualityPickerBottomSheet
import kotlinx.coroutines.launch

class HomeFragment : Fragment() {

    private var _binding: FragmentHomeBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentHomeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.btnPaste.setOnClickListener {
            val clipboard = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
            if (clip.isNotBlank()) binding.etVideoUrl.setText(clip.trim())
        }

        binding.btnAnalyze.setOnClickListener {
            val url = binding.etVideoUrl.text?.toString()?.trim().orEmpty()
            if (url.isNotBlank()) analyzeAndPrompt(url)
        }

        binding.btnOpenBrowser.setOnClickListener {
            (activity as? MainActivity)?.openBrowserTab(privateMode = false)
        }

        binding.btnOpenPrivateBrowser.setOnClickListener {
            (activity as? MainActivity)?.openBrowserTab(privateMode = true)
        }
    }

    fun prefillAndAnalyze(url: String) {
        if (_binding != null) {
            binding.etVideoUrl.setText(url)
            analyzeAndPrompt(url)
        }
    }

    private fun analyzeAndPrompt(url: String) {
        binding.progressAnalyze.visibility = View.VISIBLE
        binding.tvStatus.visibility = View.VISIBLE
        binding.tvStatus.text = "Scanning link & available qualities…"

        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val options = MediaAnalyzer.analyzeUrl(url)
                binding.progressAnalyze.visibility = View.GONE
                if (options.isEmpty()) {
                    binding.tvStatus.text =
                        "No direct non-DRM video found. Try opening this link in the Browser tab and playing the video."
                } else {
                    binding.tvStatus.text = "Found ${options.size} format(s). Choose quality below."
                    QualityPickerBottomSheet(options).show(parentFragmentManager, "quality_sheet")
                }
            } catch (e: Exception) {
                binding.progressAnalyze.visibility = View.GONE
                binding.tvStatus.text = "Error: ${e.localizedMessage}"
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
