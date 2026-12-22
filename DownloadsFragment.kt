package com.maha.videodownloader.ui.downloads

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.maha.videodownloader.databinding.FragmentDownloadsBinding
import com.maha.videodownloader.databinding.ItemActiveDownloadBinding
import com.maha.videodownloader.databinding.ItemDownloadBinding
import com.maha.videodownloader.download.DownloadManagerService
import com.maha.videodownloader.download.DownloadRepository
import com.maha.videodownloader.model.ActiveDownloadTask
import com.maha.videodownloader.model.DownloadStatus
import com.maha.videodownloader.model.DownloadedVideoItem
import com.maha.videodownloader.ui.player.VideoPlayerActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class DownloadsFragment : Fragment() {

    private var _binding: FragmentDownloadsBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentDownloadsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.rvActiveDownloads.layoutManager = LinearLayoutManager(requireContext())
        binding.rvDownloads.layoutManager = LinearLayoutManager(requireContext())

        viewLifecycleOwner.lifecycleScope.launch {
            DownloadRepository.tasks.collectLatest { tasks ->
                val ongoing = tasks.filter { it.status != DownloadStatus.COMPLETED && it.status != DownloadStatus.CANCELED }
                if (ongoing.isEmpty()) {
                    binding.tvActiveHeader.visibility = View.GONE
                    binding.rvActiveDownloads.visibility = View.GONE
                } else {
                    binding.tvActiveHeader.visibility = View.VISIBLE
                    binding.rvActiveDownloads.visibility = View.VISIBLE
                    binding.rvActiveDownloads.adapter = ActiveDownloadsAdapter(
                        items = ongoing,
                        onPauseResume = { task ->
                            if (task.status == DownloadStatus.PAUSED || task.status == DownloadStatus.FAILED) {
                                DownloadManagerService.resumeDownload(requireContext(), task.id)
                            } else {
                                DownloadManagerService.pauseDownload(requireContext(), task.id)
                            }
                        },
                        onCancel = { task ->
                            DownloadManagerService.cancelDownload(requireContext(), task.id)
                        }
                    )
                }
                if (tasks.any { it.status == DownloadStatus.COMPLETED }) {
                    loadSavedVideos()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        loadSavedVideos()
    }

    private fun loadSavedVideos() {
        viewLifecycleOwner.lifecycleScope.launch {
            val items = withContext(Dispatchers.IO) { querySavedVideos() }
            if (_binding == null) return@launch
            if (items.isEmpty()) {
                binding.tvEmptyDownloads.visibility = View.VISIBLE
                binding.rvDownloads.visibility = View.GONE
            } else {
                binding.tvEmptyDownloads.visibility = View.GONE
                binding.rvDownloads.visibility = View.VISIBLE
                binding.rvDownloads.adapter = SavedVideosAdapter(
                    items = items,
                    onPlay = { video ->
                        startActivity(Intent(requireContext(), VideoPlayerActivity::class.java).apply {
                            putExtra(VideoPlayerActivity.EXTRA_VIDEO_URI, video.uri.toString())
                        })
                    },
                    onShare = { video ->
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "video/*"
                            putExtra(Intent.EXTRA_STREAM, video.uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        startActivity(Intent.createChooser(shareIntent, "Share Video"))
                    },
                    onDelete = { video -> confirmDelete(video) }
                )
            }
        }
    }

    private fun confirmDelete(video: DownloadedVideoItem) {
        AlertDialog.Builder(requireContext())
            .setTitle("Delete Video?")
            .setMessage("Delete ${video.name} from device storage?")
            .setPositiveButton("Delete") { _, _ ->
                try {
                    if (video.filePath != null) {
                        File(video.filePath).delete()
                    } else {
                        requireContext().contentResolver.delete(video.uri, null, null)
                    }
                    loadSavedVideos()
                } catch (_: Exception) {
                    Toast.makeText(requireContext(), "Could not delete file", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun querySavedVideos(): List<DownloadedVideoItem> {
        val result = mutableListOf<DownloadedVideoItem>()
        val resolver = requireContext().contentResolver

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val projection = arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.SIZE,
                MediaStore.Video.Media.DATE_ADDED,
                MediaStore.Video.Media.RELATIVE_PATH
            )
            resolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection,
                "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?",
                arrayOf("%${DownloadManagerService.SUBFOLDER}%"),
                "${MediaStore.Video.Media.DATE_ADDED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val uri = Uri.withAppendedPath(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id.toString())
                    result.add(
                        DownloadedVideoItem(
                            name = cursor.getString(nameCol) ?: "Video",
                            uri = uri,
                            sizeBytes = cursor.getLong(sizeCol),
                            dateAddedSeconds = cursor.getLong(dateCol)
                        )
                    )
                }
            }
        } else {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                DownloadManagerService.SUBFOLDER
            )
            dir.listFiles()?.sortedByDescending { it.lastModified() }?.forEach { file ->
                if (file.isFile) {
                    result.add(
                        DownloadedVideoItem(
                            name = file.name,
                            uri = Uri.fromFile(file),
                            sizeBytes = file.length(),
                            dateAddedSeconds = file.lastModified() / 1000L,
                            filePath = file.absolutePath
                        )
                    )
                }
            }
        }
        return result
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private class ActiveDownloadsAdapter(
        private val items: List<ActiveDownloadTask>,
        private val onPauseResume: (ActiveDownloadTask) -> Unit,
        private val onCancel: (ActiveDownloadTask) -> Unit
    ) : RecyclerView.Adapter<ActiveDownloadsAdapter.VH>() {
        class VH(val b: ItemActiveDownloadBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(ItemActiveDownloadBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.b.tvActiveTitle.text = item.title
            holder.b.pbActiveProgress.progress = item.progressPercent
            holder.b.tvActiveStats.text = item.formattedStats()
            holder.b.btnPauseResume.text =
                if (item.status == DownloadStatus.PAUSED || item.status == DownloadStatus.FAILED) "Resume" else "Pause"
            holder.b.btnPauseResume.setOnClickListener { onPauseResume(item) }
            holder.b.btnCancel.setOnClickListener { onCancel(item) }
        }

        override fun getItemCount(): Int = items.size
    }

    private class SavedVideosAdapter(
        private val items: List<DownloadedVideoItem>,
        private val onPlay: (DownloadedVideoItem) -> Unit,
        private val onShare: (DownloadedVideoItem) -> Unit,
        private val onDelete: (DownloadedVideoItem) -> Unit
    ) : RecyclerView.Adapter<SavedVideosAdapter.VH>() {
        class VH(val b: ItemDownloadBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(ItemDownloadBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.b.tvFileName.text = item.name
            holder.b.tvFileMeta.text = item.formattedSize()
            holder.b.btnShare.setOnClickListener { onShare(item) }
            holder.b.btnDelete.setOnClickListener { onDelete(item) }
            holder.itemView.setOnClickListener { onPlay(item) }
        }

        override fun getItemCount(): Int = items.size
    }
}
