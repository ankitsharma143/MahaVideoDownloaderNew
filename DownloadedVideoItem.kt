package com.maha.videodownloader.model

import android.net.Uri

data class DownloadedVideoItem(
    val name: String,
    val uri: Uri,
    val sizeBytes: Long,
    val dateAddedSeconds: Long,
    val filePath: String? = null
) {
    fun formattedSize(): String {
        val mb = sizeBytes / (1024.0 * 1024.0)
        val gb = mb / 1024.0
        return if (gb >= 1.0) String.format("%.2f GB", gb) else String.format("%.1f MB", mb)
    }
}
