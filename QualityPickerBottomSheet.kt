package com.maha.videodownloader.ui.common

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.maha.videodownloader.databinding.BottomSheetQualityBinding
import com.maha.videodownloader.databinding.ItemQualityOptionBinding
import com.maha.videodownloader.download.DownloadManagerService
import com.maha.videodownloader.model.VideoFormatOption
import com.maha.videodownloader.util.PermissionHelper

class QualityPickerBottomSheet(
    private val options: List<VideoFormatOption>
) : BottomSheetDialogFragment() {

    private var _binding: BottomSheetQualityBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = BottomSheetQualityBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.tvSheetSubtitle.text = "${options.size} downloadable format(s) ready"
        binding.rvQualities.layoutManager = LinearLayoutManager(requireContext())
        binding.rvQualities.adapter = QualityAdapter(options) { selected ->
            if (!PermissionHelper.hasLegacyWritePermission(requireContext())) {
                PermissionHelper.showSettingsDialog(requireContext())
                return@QualityAdapter
            }
            DownloadManagerService.startDownload(requireContext(), selected)
            Toast.makeText(requireContext(), "Downloading ${selected.qualityLabel}…", Toast.LENGTH_SHORT).show()
            dismiss()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private class QualityAdapter(
        private val items: List<VideoFormatOption>,
        private val onDownload: (VideoFormatOption) -> Unit
    ) : RecyclerView.Adapter<QualityAdapter.VH>() {
        class VH(val b: ItemQualityOptionBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(ItemQualityOptionBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.b.tvQualityLabel.text = item.qualityLabel
            holder.b.tvQualityDetails.text = "${item.title} • ${item.formattedSize()}"
            holder.b.btnSelectDownload.setOnClickListener { onDownload(item) }
        }

        override fun getItemCount(): Int = items.size
    }
}
