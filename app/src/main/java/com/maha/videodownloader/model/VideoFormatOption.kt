package com.maha.videodownloader.model

enum class StreamType { DIRECT, HLS, DASH }

data class VideoFormatOption(
    val url: String,
    val title: String,
    val qualityLabel: String,
    val mimeType: String,
    val fileSizeBytes: Long = -1L,
    val streamType: StreamType = StreamType.DIRECT,
    val referer: String? = null
) {
    fun formattedSize(): String {
        if (fileSizeBytes <= 0L) {
            return when (streamType) {
                StreamType.HLS -> "HLS Stream"
                StreamType.DASH -> "DASH Stream"
                StreamType.DIRECT -> "Size unknown"
            }
        }
        val kb = fileSizeBytes / 1024.0
        val mb = kb / 1024.0
        val gb = mb / 1024.0
        return when {
            gb >= 1.0 -> String.format("%.2f GB", gb)
            mb >= 1.0 -> String.format("%.1f MB", mb)
            else -> String.format("%.0f KB", kb)
        }
    }
}
