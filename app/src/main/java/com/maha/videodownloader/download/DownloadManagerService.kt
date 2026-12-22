package com.maha.videodownloader.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.maha.videodownloader.R
import com.maha.videodownloader.model.ActiveDownloadTask
import com.maha.videodownloader.model.DownloadStatus
import com.maha.videodownloader.model.StreamType
import com.maha.videodownloader.model.VideoFormatOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.URL
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Full-featured download engine:
 * - Multi-threaded HTTP Range downloader (4 parallel streams) for fast large-file downloads
 * - Pause, Resume, and Cancel per download task
 * - Non-DRM HLS (.m3u8) segment downloader with ordered streaming merge
 * - Saves directly into Gallery (Movies/MahaVideoDownloader) via MediaStore
 */
class DownloadManagerService : Service() {

    companion object {
        const val SUBFOLDER = "MahaVideoDownloader"
        private const val ACTION_START = "action_start"
        private const val ACTION_PAUSE = "action_pause"
        private const val ACTION_RESUME = "action_resume"
        private const val ACTION_CANCEL = "action_cancel"

        private const val EXTRA_TASK_ID = "extra_task_id"
        private const val EXTRA_URL = "extra_url"
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_MIME = "extra_mime"
        private const val EXTRA_STREAM_TYPE = "extra_stream_type"
        private const val EXTRA_REFERER = "extra_referer"

        private const val CHANNEL_ID = "maha_downloads_v2"
        private const val NOTIF_ID = 5001
        private const val THREAD_COUNT = 4
        private const val MIN_MULTITHREAD_BYTES = 2L * 1024L * 1024L

        fun startDownload(context: Context, option: VideoFormatOption) {
            val intent = Intent(context, DownloadManagerService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_URL, option.url)
                putExtra(EXTRA_TITLE, option.title)
                putExtra(EXTRA_MIME, option.mimeType)
                putExtra(EXTRA_STREAM_TYPE, option.streamType.name)
                putExtra(EXTRA_REFERER, option.referer)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun pauseDownload(context: Context, taskId: String) {
            context.startService(Intent(context, DownloadManagerService::class.java).apply {
                action = ACTION_PAUSE
                putExtra(EXTRA_TASK_ID, taskId)
            })
        }

        fun resumeDownload(context: Context, taskId: String) {
            ContextCompat.startForegroundService(context, Intent(context, DownloadManagerService::class.java).apply {
                action = ACTION_RESUME
                putExtra(EXTRA_TASK_ID, taskId)
            })
        }

        fun cancelDownload(context: Context, taskId: String) {
            context.startService(Intent(context, DownloadManagerService::class.java).apply {
                action = ACTION_CANCEL
                putExtra(EXTRA_TASK_ID, taskId)
            })
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val url = intent.getStringExtra(EXTRA_URL) ?: return START_NOT_STICKY
                val title = intent.getStringExtra(EXTRA_TITLE) ?: "maha_video_${System.currentTimeMillis()}"
                val mime = intent.getStringExtra(EXTRA_MIME) ?: "video/mp4"
                val type = StreamType.valueOf(intent.getStringExtra(EXTRA_STREAM_TYPE) ?: StreamType.DIRECT.name)
                val referer = intent.getStringExtra(EXTRA_REFERER)

                val taskId = UUID.randomUUID().toString()
                val task = ActiveDownloadTask(
                    id = taskId,
                    title = title,
                    url = url,
                    mimeType = mime,
                    streamType = type,
                    referer = referer,
                    status = DownloadStatus.DOWNLOADING
                )
                DownloadRepository.upsert(task)
                startForeground(NOTIF_ID, buildNotification("Downloading $title…", 0))
                launchTask(task)
            }
            ACTION_PAUSE -> {
                val id = intent.getStringExtra(EXTRA_TASK_ID) ?: return START_NOT_STICKY
                activeJobs.remove(id)?.cancel()
                DownloadRepository.update(id) { it.copy(status = DownloadStatus.PAUSED, speedBytesPerSec = 0L) }
            }
            ACTION_RESUME -> {
                val id = intent.getStringExtra(EXTRA_TASK_ID) ?: return START_NOT_STICKY
                val existing = DownloadRepository.get(id) ?: return START_NOT_STICKY
                val resumed = existing.copy(status = DownloadStatus.DOWNLOADING, errorMessage = null)
                DownloadRepository.upsert(resumed)
                startForeground(NOTIF_ID, buildNotification("Resuming ${resumed.title}…", resumed.progressPercent))
                launchTask(resumed)
            }
            ACTION_CANCEL -> {
                val id = intent.getStringExtra(EXTRA_TASK_ID) ?: return START_NOT_STICKY
                activeJobs.remove(id)?.cancel()
                File(cacheDir, "dl_$id.part").delete()
                DownloadRepository.remove(id)
                stopIfIdle()
            }
        }
        return START_NOT_STICKY
    }

    private fun launchTask(task: ActiveDownloadTask) {
        val job = scope.launch {
            try {
                if (task.streamType == StreamType.HLS) {
                    downloadHls(task)
                } else {
                    downloadDirect(task)
                }
                DownloadRepository.update(task.id) {
                    it.copy(status = DownloadStatus.COMPLETED, progressPercent = 100, speedBytesPerSec = 0L)
                }
                updateNotification("Saved: ${task.title}", 100)
            } catch (_: CancellationException) {
                // Paused or canceled cleanly
            } catch (e: Exception) {
                DownloadRepository.update(task.id) {
                    it.copy(
                        status = DownloadStatus.FAILED,
                        speedBytesPerSec = 0L,
                        errorMessage = e.localizedMessage ?: "Download failed"
                    )
                }
                updateNotification("Failed: ${task.title}", 0)
            } finally {
                activeJobs.remove(task.id)
                stopIfIdle()
            }
        }
        activeJobs[task.id] = job
    }

    private suspend fun downloadDirect(task: ActiveDownloadTask) {
        val headReq = Request.Builder().url(task.url).head().apply {
            if (!task.referer.isNullOrBlank()) header("Referer", task.referer)
        }.build()

        var totalBytes = -1L
        var supportsRange = false
        try {
            client.newCall(headReq).execute().use { resp ->
                totalBytes = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                supportsRange = resp.header("Accept-Ranges")?.equals("bytes", ignoreCase = true) == true
            }
        } catch (_: Exception) {
        }

        DownloadRepository.update(task.id) { it.copy(totalBytes = totalBytes) }
        val tempFile = File(cacheDir, "dl_${task.id}.part")

        if (supportsRange && totalBytes >= MIN_MULTITHREAD_BYTES && !tempFile.exists()) {
            downloadMultiThreaded(task, tempFile, totalBytes)
        } else {
            downloadSingleStream(task, tempFile, totalBytes, supportsRange)
        }

        DownloadRepository.update(task.id) { it.copy(status = DownloadStatus.SAVING, speedBytesPerSec = 0L) }
        val ext = when {
            task.mimeType.contains("webm") -> ".webm"
            task.mimeType.contains("matroska") -> ".mkv"
            else -> ".mp4"
        }
        val finalName = "${task.title.replace(Regex("[^a-zA-Z0-9._-]"), "_")}$ext"
        saveFileToGallery(tempFile, finalName, task.mimeType)
        tempFile.delete()
    }

    private suspend fun downloadMultiThreaded(task: ActiveDownloadTask, tempFile: File, totalBytes: Long) =
        coroutineScope {
            RandomAccessFile(tempFile, "rw").use { it.setLength(totalBytes) }
            val downloaded = AtomicLong(0L)
            val startTime = System.currentTimeMillis()
            val chunkSize = totalBytes / THREAD_COUNT

            val jobs = (0 until THREAD_COUNT).map { idx ->
                val rangeStart = idx * chunkSize
                val rangeEnd = if (idx == THREAD_COUNT - 1) totalBytes - 1 else (idx + 1) * chunkSize - 1
                async(Dispatchers.IO) {
                    val req = Request.Builder()
                        .url(task.url)
                        .header("Range", "bytes=$rangeStart-$rangeEnd")
                        .apply { if (!task.referer.isNullOrBlank()) header("Referer", task.referer) }
                        .build()

                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                        val input = resp.body?.byteStream() ?: throw IllegalStateException("Empty stream")
                        RandomAccessFile(tempFile, "rw").use { raf ->
                            raf.seek(rangeStart)
                            val buf = ByteArray(64 * 1024)
                            var read = 0
                            var lastReport = System.currentTimeMillis()
                            while (isActive && input.read(buf).also { read = it } != -1) {
                                raf.write(buf, 0, read)
                                val current = downloaded.addAndGet(read.toLong())
                                val now = System.currentTimeMillis()
                                if (now - lastReport >= 350L) {
                                    lastReport = now
                                    val elapsedSec = ((now - startTime).coerceAtLeast(1L)) / 1000.0
                                    val speed = (current / elapsedSec).toLong()
                                    val pct = ((current * 100) / totalBytes).toInt().coerceIn(0, 100)
                                    DownloadRepository.update(task.id) {
                                        it.copy(downloadedBytes = current, progressPercent = pct, speedBytesPerSec = speed)
                                    }
                                    updateNotification("Downloading ${task.title} ($pct%)", pct)
                                }
                            }
                        }
                    }
                }
            }
            jobs.awaitAll()
        }

    private suspend fun downloadSingleStream(
        task: ActiveDownloadTask,
        tempFile: File,
        totalBytes: Long,
        supportsRange: Boolean
    ) = coroutineScope {
        val existingLen = if (supportsRange && tempFile.exists()) tempFile.length() else 0L
        val reqBuilder = Request.Builder().url(task.url).apply {
            if (!task.referer.isNullOrBlank()) header("Referer", task.referer)
            if (existingLen > 0L) header("Range", "bytes=$existingLen-")
        }

        client.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            val append = existingLen > 0L && resp.code == 206
            val finalTotal = if (totalBytes > 0L) totalBytes else (resp.body?.contentLength() ?: -1L) + if (append) existingLen else 0L
            DownloadRepository.update(task.id) { it.copy(totalBytes = finalTotal) }

            val input = resp.body?.byteStream() ?: throw IllegalStateException("Empty body")
            FileOutputStream(tempFile, append).use { out ->
                val buf = ByteArray(64 * 1024)
                var read = 0
                var totalRead = if (append) existingLen else 0L
                val startTime = System.currentTimeMillis()
                var lastReport = startTime

                while (isActive && input.read(buf).also { read = it } != -1) {
                    out.write(buf, 0, read)
                    totalRead += read
                    val now = System.currentTimeMillis()
                    if (now - lastReport >= 350L) {
                        lastReport = now
                        val elapsed = ((now - startTime).coerceAtLeast(1L)) / 1000.0
                        val sessionBytes = (totalRead - if (append) existingLen else 0L).coerceAtLeast(0L)
                        val speed = (sessionBytes / elapsed).toLong()
                        val pct = if (finalTotal > 0L) ((totalRead * 100) / finalTotal).toInt().coerceIn(0, 100) else 0
                        DownloadRepository.update(task.id) {
                            it.copy(downloadedBytes = totalRead, progressPercent = pct, speedBytesPerSec = speed)
                        }
                        updateNotification("Downloading ${task.title} ($pct%)", pct)
                    }
                }
                out.flush()
            }
        }
    }

    private suspend fun downloadHls(task: ActiveDownloadTask) = coroutineScope {
        val req = Request.Builder().url(task.url).apply {
            if (!task.referer.isNullOrBlank()) header("Referer", task.referer)
        }.build()

        val body = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }
        if (body.contains("METHOD=SAMPLE-AES", true) || (body.contains("KEYFORMAT=", true) && body.contains("urn:uuid:", true))) {
            throw IllegalStateException("DRM-protected streams are not supported")
        }

        val segments = body.lines().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { URL(URL(task.url), it).toString() }
        if (segments.isEmpty()) throw IllegalStateException("No segments found")

        val tempFile = File(cacheDir, "dl_${task.id}.part")
        var totalBytes = 0L
        val startTime = System.currentTimeMillis()

        FileOutputStream(tempFile).use { out ->
            val buf = ByteArray(64 * 1024)
            segments.forEachIndexed { idx, segUrl ->
                if (!isActive) throw CancellationException()
                val segReq = Request.Builder().url(segUrl).apply {
                    if (!task.referer.isNullOrBlank()) header("Referer", task.referer)
                }.build()
                client.newCall(segReq).execute().use { resp ->
                    val input = resp.body?.byteStream() ?: return@use
                    var read = 0
                    while (isActive && input.read(buf).also { read = it } != -1) {
                        out.write(buf, 0, read)
                        totalBytes += read
                    }
                }
                val pct = ((idx + 1) * 100) / segments.size
                val elapsed = ((System.currentTimeMillis() - startTime).coerceAtLeast(1L)) / 1000.0
                val speed = (totalBytes / elapsed).toLong()
                DownloadRepository.update(task.id) {
                    it.copy(downloadedBytes = totalBytes, progressPercent = pct, speedBytesPerSec = speed)
                }
                updateNotification("Downloading ${task.title} ($pct%)", pct)
            }
            out.flush()
        }

        DownloadRepository.update(task.id) { it.copy(status = DownloadStatus.SAVING, speedBytesPerSec = 0L) }
        val finalName = "${task.title.replace(Regex("[^a-zA-Z0-9._-]"), "_")}.ts"
        saveFileToGallery(tempFile, finalName, "video/mp2t")
        tempFile.delete()
    }

    private fun saveFileToGallery(source: File, fileName: String, mimeType: String) {
        openGalleryOutputStream(fileName, mimeType).use { out ->
            FileInputStream(source).use { input ->
                val buf = ByteArray(64 * 1024)
                var read = 0
                while (input.read(buf).also { read = it } != -1) {
                    out.write(buf, 0, read)
                }
                out.flush()
            }
        }
    }

    private fun openGalleryOutputStream(fileName: String, mimeType: String): OutputStream {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Video.Media.MIME_TYPE, mimeType)
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/$SUBFOLDER")
            }
            val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Could not create MediaStore entry")
            contentResolver.openOutputStream(uri)
                ?: throw IllegalStateException("Could not open MediaStore stream")
        } else {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                SUBFOLDER
            )
            if (!dir.exists()) dir.mkdirs()
            FileOutputStream(File(dir, fileName))
        }
    }

    private fun stopIfIdle() {
        if (activeJobs.isEmpty()) {
            stopForeground(STOP_FOREGROUND_DETACH)
            stopSelf()
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Maha Downloads", NotificationManager.IMPORTANCE_LOW)
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String, progress: Int): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_downloads)
            .setContentTitle("Maha Video Downloader")
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setProgress(100, progress, progress == 0)
            .build()
    }

    private fun updateNotification(text: String, progress: Int) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(text, progress))
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
