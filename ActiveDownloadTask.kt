package com.maha.videodownloader.model

enum class DownloadStatus { QUEUED, DOWNLOADING, PAUSED, SAVING, COMPLETED, FAILED, CANCELED }

data class ActiveDownloadTask(
    val id: String,
    val title: String,
    val url: String,
    val mimeType: String,
    val streamType: StreamType,
    val referer: String? = null,
    val totalBytes: Long = -1L,
    val downloadedBytes: Long = 0L,
    val progressPercent: Int = 0,
    val speedBytesPerSec: Long = 0L,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val errorMessage: String? = null
) {
    fun formattedStats(): String {
        val dlMb = downloadedBytes / (1024.0 * 1024.0)
        val totalStr = if (totalBytes > 0L) {
            String.format("%.1f / %.1f MB", dlMb, totalBytes / (1024.0 * 1024.0))
        } else {
            String.format("%.1f MB", dlMb)
        }
        val speedStr = when {
            speedBytesPerSec >= 1024 * 1024 -> String.format("%.1f MB/s", speedBytesPerSec / (1024.0 * 1024.0))
            speedBytesPerSec >= 1024 -> String.format("%.0f KB/s", speedBytesPerSec / 1024.0)
            else -> ""
        }
        return when (status) {
            DownloadStatus.PAUSED -> "Paused • $totalStr ($progressPercent%)"
            DownloadStatus.SAVING -> "Saving to Gallery…"
            DownloadStatus.FAILED -> "Failed: ${errorMessage ?: "Network error"}"
            DownloadStatus.COMPLETED -> "Completed • $totalStr"
            else -> if (speedStr.isNotEmpty()) "$totalStr • $speedStr ($progressPercent%)" else "$totalStr ($progressPercent%)"
        }
    }
}
