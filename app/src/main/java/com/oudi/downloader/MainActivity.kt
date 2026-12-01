package com.oudi.downloader

import android.app.DownloadManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.webkit.URLUtil
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

private val Gold = Color(0xFFD6AE45)
private val Black = Color(0xFF101010)
private val Panel = Color(0xFF1B1B1B)
private val Muted = Color(0xFFB9B2A1)

private data class DownloadFormat(
    val id: String,
    val label: String,
    val mimeType: String,
    val url: String,
    val sourcePageUrl: String
)

private fun buildDownloadFileName(requestedName: String, guessedName: String): String {
    val fallback = guessedName.substringAfterLast('/').substringAfterLast('\\').ifBlank { "download" }
    val cleaned = requestedName.trim()
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .map { ch ->
            if (ch.isISOControl() || ch in ":*?\"<>|") '_' else ch
        }
        .joinToString("")
        .take(120)
    if (cleaned.isBlank()) return fallback

    val hasExtension = cleaned.substringAfterLast('.', "").isNotBlank() && !cleaned.endsWith('.')
    val fallbackExtension = fallback.substringAfterLast('.', "").takeIf { it.isNotBlank() }
    return if (hasExtension || fallbackExtension == null) cleaned else "$cleaned.$fallbackExtension"
}

private fun existingDownloadTitles(manager: DownloadManager): Set<String> {
    val titles = mutableSetOf<String>()
    runCatching {
        manager.query(DownloadManager.Query())?.use { cursor ->
            val titleColumn = cursor.getColumnIndex(DownloadManager.COLUMN_TITLE)
            if (titleColumn >= 0) {
                while (cursor.moveToNext()) {
                    cursor.getString(titleColumn)?.takeIf { it.isNotBlank() }?.let(titles::add)
                }
            }
        }
    }
    return titles
}

private fun uniqueDownloadFileName(fileName: String, existingTitles: Set<String>): String {
    if (fileName !in existingTitles) return fileName

    val extensionStart = fileName.lastIndexOf('.').takeIf { it > 0 } ?: fileName.length
    val baseName = fileName.substring(0, extensionStart)
    val extension = fileName.substring(extensionStart)
    var suffix = 2
    var candidate: String
    do {
        candidate = "$baseName ($suffix)$extension"
        suffix += 1
    } while (candidate in existingTitles)
    return candidate
}

private fun describeDownloadPause(reason: Int): String = when (reason) {
    DownloadManager.PAUSED_WAITING_TO_RETRY ->
        "الاتصال انقطع مؤقتًا؛ سيحاول Android استكمال التنزيل تلقائيًا."
    DownloadManager.PAUSED_WAITING_FOR_NETWORK ->
        "التنزيل ينتظر اتصالًا بالإنترنت."
    DownloadManager.PAUSED_QUEUED_FOR_WIFI ->
        "التنزيل ينتظر الاتصال بشبكة Wi-Fi."
    DownloadManager.PAUSED_UNKNOWN ->
        "التنزيل متوقف مؤقتًا لسبب غير معروف."
    else -> "التنزيل متوقف مؤقتًا (رمز السبب: $reason)."
}

private fun describeDownloadFailure(reason: Int): String = when (reason) {
    DownloadManager.ERROR_UNHANDLED_HTTP_CODE ->
        "رفض الخادم طلب التنزيل أو أعاد استجابة HTTP غير مقبولة. قد يكون الرابط منتهي الصلاحية أو يتطلب صلاحية وصول."
    DownloadManager.ERROR_HTTP_DATA_ERROR ->
        "حدث خطأ أثناء استقبال بيانات الملف من الخادم."
    DownloadManager.ERROR_TOO_MANY_REDIRECTS ->
        "الخادم أعاد تحويلات كثيرة؛ استخدم رابط الملف المباشر النهائي."
    DownloadManager.ERROR_INSUFFICIENT_SPACE ->
        "مساحة التخزين غير كافية لإكمال التنزيل."
    DownloadManager.ERROR_DEVICE_NOT_FOUND ->
        "تعذر الوصول إلى وحدة التخزين لحفظ الملف."
    DownloadManager.ERROR_CANNOT_RESUME ->
        "تعذر استكمال التنزيل المتوقف؛ أعد المحاولة برابط صالح."
    DownloadManager.ERROR_FILE_ALREADY_EXISTS ->
        "يوجد ملف بالاسم نفسه في مجلد Downloads."
    DownloadManager.ERROR_FILE_ERROR ->
        "حدث خطأ أثناء إنشاء الملف أو حفظه."
    DownloadManager.ERROR_UNKNOWN ->
        "حدث خطأ غير معروف في مدير تنزيلات Android."
    else -> "فشل التنزيل (رمز الخطأ: $reason)."
}


private fun saveToDownloads(
    context: Context,
    startUrl: String,
    fileName: String,
    mimeType: String,
    referer: String?,
    onProgress: (Long, Long) -> Unit
): String {
    var current = startUrl
    var redirects = 0
    var connection: HttpURLConnection
    while (true) {
        connection = URL(current).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 20000
        connection.readTimeout = 30000
        connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36")
        connection.setRequestProperty("Accept", "*/*")
        if (referer != null) connection.setRequestProperty("Referer", referer)
        val code = connection.responseCode
        if (code in listOf(301, 302, 303, 307, 308)) {
            val location = connection.getHeaderField("Location") ?: throw java.io.IOException("تحويل بدون عنوان")
            val next = URL(URL(current), location).toString()
            connection.disconnect()
            if (!isAllowedRedirectTarget(next)) throw java.io.IOException("تم رفض التحويل إلى نطاق غير مسموح أو اتصال غير آمن")
            redirects += 1
            if (redirects > 5) throw java.io.IOException("تحويلات كثيرة")
            current = next
            continue
        }
        if (code !in 200..299) {
            connection.disconnect()
            throw java.io.IOException("الخادم رد بالكود $code (ممكن الرابط انتهت صلاحيته، افحصه من جديد)")
        }
        break
    }
    val total = connection.contentLengthLong
    val mime = mimeType.ifBlank { connection.contentType?.substringBefore(';')?.trim().orEmpty() }.ifBlank { "application/octet-stream" }
    try {
        val resolver = context.contentResolver
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mime)
                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw java.io.IOException("تعذر إنشاء الملف في Downloads")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    copyWithProgress(connection, out, total, onProgress)
                } ?: throw java.io.IOException("تعذر فتح الملف للكتابة")
                val done = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0)
                }
                resolver.update(uri, done, null, null)
            } catch (e: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                throw e
            }
            val savedName = resolver.query(uri, arrayOf(android.provider.MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
            return savedName ?: fileName
        } else {
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            dir.mkdirs()
            var target = java.io.File(dir, fileName)
            var n = 2
            while (target.exists()) {
                val dot = fileName.lastIndexOf('.').takeIf { it > 0 } ?: fileName.length
                target = java.io.File(dir, fileName.substring(0, dot) + " ($n)" + fileName.substring(dot))
                n += 1
            }
            try {
                java.io.FileOutputStream(target).use { out -> copyWithProgress(connection, out, total, onProgress) }
            } catch (e: Exception) {
                runCatching { target.delete() }
                throw e
            }
            return target.name
        }
    } finally {
        connection.disconnect()
    }
}

private fun copyWithProgress(
    connection: HttpURLConnection,
    out: java.io.OutputStream,
    total: Long,
    onProgress: (Long, Long) -> Unit
) {
    connection.inputStream.use { input ->
        val buffer = ByteArray(64 * 1024)
        var done = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            out.write(buffer, 0, read)
            done += read
            onProgress(done, total)
        }
        out.flush()
    }
}

private fun notifyDownloadResult(context: Context, title: String, text: String, success: Boolean) {
    runCatching {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channelId = "oudi_downloads"
        manager.createNotificationChannel(
            android.app.NotificationChannel(channelId, "تنزيلات OUDI", NotificationManager.IMPORTANCE_DEFAULT)
        )
        val openIntent = Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val pending = android.app.PendingIntent.getActivity(
            context, 0, openIntent,
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
        )
        val notification = android.app.Notification.Builder(context, channelId)
            .setSmallIcon(
                if (success) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_notify_error
            )
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(android.app.Notification.BigTextStyle().bigText(text))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        manager.notify((System.currentTimeMillis() and 0x7FFFFFFF).toInt(), notification)
    }
}

private fun openFollowing(startUrl: String, referer: String?): HttpURLConnection {
    var current = startUrl
    var redirects = 0
    while (true) {
        val connection = URL(current).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 20000
        connection.readTimeout = 30000
        connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36")
        connection.setRequestProperty("Accept", "*/*")
        if (referer != null) connection.setRequestProperty("Referer", referer)
        val code = connection.responseCode
        if (code in listOf(301, 302, 303, 307, 308)) {
            val location = connection.getHeaderField("Location") ?: throw java.io.IOException("تحويل بدون عنوان")
            val next = URL(URL(current), location).toString()
            connection.disconnect()
            if (!isAllowedRedirectTarget(next)) throw java.io.IOException("تم رفض التحويل إلى نطاق غير مسموح أو اتصال غير آمن")
            redirects += 1
            if (redirects > 5) throw java.io.IOException("تحويلات كثيرة")
            current = next
            continue
        }
        if (code !in 200..299) {
            connection.disconnect()
            throw java.io.IOException("الخادم رد بالكود $code (ممكن الرابط انتهت صلاحيته، افحصه من جديد)")
        }
        return connection
    }
}

private class OutTarget(val stream: java.io.OutputStream, val finish: () -> String, val abort: () -> Unit)

private fun openDownloadsTarget(context: Context, fileName: String, mime: String): OutTarget {
    val resolver = context.contentResolver
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mime)
            put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw java.io.IOException("تعذر إنشاء الملف في Downloads")
        val stream = resolver.openOutputStream(uri) ?: throw java.io.IOException("تعذر فتح الملف للكتابة")
        return OutTarget(
            stream,
            {
                stream.close()
                val done = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0)
                }
                resolver.update(uri, done, null, null)
                resolver.query(uri, arrayOf(android.provider.MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                } ?: fileName
            },
            {
                runCatching { stream.close() }
                runCatching { resolver.delete(uri, null, null) }
            }
        )
    }
    val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
    dir.mkdirs()
    var target = java.io.File(dir, fileName)
    var n = 2
    while (target.exists()) {
        val dot = fileName.lastIndexOf('.').takeIf { it > 0 } ?: fileName.length
        target = java.io.File(dir, fileName.substring(0, dot) + " ($n)" + fileName.substring(dot))
        n += 1
    }
    val finalTarget = target
    val stream = java.io.FileOutputStream(finalTarget)
    return OutTarget(
        stream,
        { stream.close(); finalTarget.name },
        { runCatching { stream.close() }; runCatching { finalTarget.delete() } }
    )
}

private fun downloadAsMp3(
    context: Context,
    url: String,
    fileName: String,
    referer: String?,
    onStatus: (String) -> Unit
): String {
    val temp = java.io.File(context.cacheDir, "oudi_video_tmp")
    temp.delete()
    var target: OutTarget? = null
    var codec: android.media.MediaCodec? = null
    val extractor = android.media.MediaExtractor()
    var lameStarted = false
    try {
        val connection = openFollowing(url, referer)
        try {
            val total = connection.contentLengthLong
            var lastPost = 0L
            java.io.FileOutputStream(temp).use { out ->
                connection.inputStream.use { input ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        done += read
                        val now = System.currentTimeMillis()
                        if (now - lastPost > 500) {
                            lastPost = now
                            onStatus(
                                if (total > 0) "جارٍ تنزيل الفيديو • ${(done * 100 / total).coerceIn(0, 100)}%"
                                else "جارٍ تنزيل الفيديو • ${done / 1024} كيلوبايت"
                            )
                        }
                    }
                }
            }
        } finally {
            connection.disconnect()
        }

        onStatus("جارٍ التحويل إلى MP3...")
        extractor.setDataSource(temp.absolutePath)
        var track = -1
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(android.media.MediaFormat.KEY_MIME).orEmpty()
            if (mime.startsWith("audio/")) { track = i; break }
        }
        if (track < 0) throw java.io.IOException("الفيديو ده مفيهوش صوت")
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val mime = format.getString(android.media.MediaFormat.KEY_MIME).orEmpty()
        var sampleRate = format.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE)
        var channels = format.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT)
        val durationUs = if (format.containsKey(android.media.MediaFormat.KEY_DURATION)) format.getLong(android.media.MediaFormat.KEY_DURATION) else 0L

        val mp3Name = fileName.substringBeforeLast('.', fileName).ifBlank { "audio" } + ".mp3"
        target = openDownloadsTarget(context, mp3Name, "audio/mpeg")
        val decoder = android.media.MediaCodec.createDecoderByType(mime)
        codec = decoder
        decoder.configure(format, null, null, 0)
        decoder.start()
        val info = android.media.MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        var lastPost = 0L
        while (!outputDone) {
            if (!inputDone) {
                val inIndex = decoder.dequeueInputBuffer(10000)
                if (inIndex >= 0) {
                    val inBuf = decoder.getInputBuffer(inIndex)!!
                    val size = extractor.readSampleData(inBuf, 0)
                    if (size < 0) {
                        decoder.queueInputBuffer(inIndex, 0, 0, 0, android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        decoder.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val outIndex = decoder.dequeueOutputBuffer(info, 10000)
            if (outIndex == android.media.MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val of = decoder.outputFormat
                sampleRate = of.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE)
                channels = of.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT)
            } else if (outIndex >= 0) {
                if (info.size > 0) {
                    val outBuf = decoder.getOutputBuffer(outIndex)!!
                    outBuf.position(info.offset)
                    outBuf.limit(info.offset + info.size)
                    val shortBuf = outBuf.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer()
                    val pcm = ShortArray(shortBuf.remaining())
                    shortBuf.get(pcm)
                    if (!lameStarted) {
                        com.hualee.lame.LameControl.init(sampleRate, 2, sampleRate, 128, 2)
                        lameStarted = true
                    }
                    val ch = channels.coerceAtLeast(1)
                    val frames = pcm.size / ch
                    val stereo = ShortArray(frames * 2)
                    for (f in 0 until frames) {
                        stereo[f * 2] = pcm[f * ch]
                        stereo[f * 2 + 1] = if (ch > 1) pcm[f * ch + 1] else pcm[f * ch]
                    }
                    val mp3buf = ByteArray((1.25 * frames).toInt() + 7200)
                    val written = com.hualee.lame.LameControl.encodeInterleaved(stereo, frames, mp3buf)
                    if (written > 0) target.stream.write(mp3buf, 0, written)
                    val now = System.currentTimeMillis()
                    if (durationUs > 0 && now - lastPost > 500) {
                        lastPost = now
                        onStatus("جارٍ التحويل إلى MP3 • ${(info.presentationTimeUs * 100 / durationUs).coerceIn(0, 100)}%")
                    }
                }
                decoder.releaseOutputBuffer(outIndex, false)
                if ((info.flags and android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true
            }
        }
        if (lameStarted) {
            val tail = ByteArray(7200)
            val written = com.hualee.lame.LameControl.flush(tail)
            if (written > 0) target.stream.write(tail, 0, written)
        }
        return target.finish()
    } catch (e: Exception) {
        target?.abort?.invoke()
        throw e
    } finally {
        if (lameStarted) runCatching { com.hualee.lame.LameControl.close() }
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        runCatching { extractor.release() }
        temp.delete()
    }
}

private data class DownloadSnapshot(
    val id: Long,
    val title: String,
    val detail: String,
    val lastModified: Long
)

private fun loadRecentDownloads(manager: DownloadManager): List<DownloadSnapshot> = runCatching {
    val downloads = mutableListOf<DownloadSnapshot>()
    val query = DownloadManager.Query()
    manager.query(query)?.use { cursor ->
        val idColumn = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
        val titleColumn = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE)
        val statusColumn = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
        val reasonColumn = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)
        val downloadedColumn = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
        val totalColumn = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
        val lastModifiedColumn = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_LAST_MODIFIED_TIMESTAMP)

        while (cursor.moveToNext() && downloads.size < 8) {
            val downloadStatus = cursor.getInt(statusColumn)
            val reason = cursor.getInt(reasonColumn)
            val downloaded = cursor.getLong(downloadedColumn).coerceAtLeast(0L)
            val total = cursor.getLong(totalColumn)
            val progress = if (total > 0L) {
                ((downloaded * 100L) / total).coerceIn(0L, 100L).toInt()
            } else {
                null
            }
            val detail = when (downloadStatus) {
                DownloadManager.STATUS_PENDING -> "في انتظار البدء"
                DownloadManager.STATUS_RUNNING -> progress?.let { "جارٍ التنزيل • $it%" }
                    ?: "جارٍ التنزيل • ${downloaded / 1024} كيلوبايت"
                DownloadManager.STATUS_PAUSED -> describeDownloadPause(reason)
                DownloadManager.STATUS_SUCCESSFUL -> "اكتمل التنزيل"
                DownloadManager.STATUS_FAILED -> describeDownloadFailure(reason)
                else -> "حالة التنزيل غير معروفة"
            }
            downloads += DownloadSnapshot(
                id = cursor.getLong(idColumn),
                title = cursor.getString(titleColumn)?.ifBlank { "تنزيل بدون اسم" } ?: "تنزيل بدون اسم",
                detail = detail,
                lastModified = cursor.getLong(lastModifiedColumn)
            )
        }
    }
    downloads.sortedByDescending { it.lastModified }.take(8)
}.getOrDefault(emptyList())

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { OudiApp(this) }
    }
}

@Composable
private fun OudiApp(context: Context) {
    var url by remember { mutableStateOf("") }
    var title by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("ألصق رابط ملف يسمح مالكه بتنزيله") }
    var availableFormats by remember { mutableStateOf<List<DownloadFormat>>(emptyList()) }
    var selectedFormat by remember { mutableStateOf<DownloadFormat?>(null) }
    var inspectedFileName by remember { mutableStateOf("") }
    var isInspecting by remember { mutableStateOf(false) }
    var formatMenuExpanded by remember { mutableStateOf(false) }
    var inspectionGeneration by remember { mutableStateOf(0) }
    val downloadManager = remember {
        context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    }
    var recentDownloads by remember { mutableStateOf<List<DownloadSnapshot>>(emptyList()) }
    val lifecycleOwner = context as? LifecycleOwner
    val appVersion = remember {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "غير معروف"
    }
    val notificationManager = remember {
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    }
    var notificationsEnabled by remember {
        mutableStateOf(notificationManager.areNotificationsEnabled())
    }
    var legacyStoragePermissionGranted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT > Build.VERSION_CODES.P ||
                context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        )
    }
    val legacyStoragePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        legacyStoragePermissionGranted = granted
        if (!granted) {
            status = "يلزم السماح بحفظ الملفات في مجلد التنزيلات على إصدارات Android القديمة."
        }
    }
    val notificationSettingsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        notificationsEnabled = notificationManager.areNotificationsEnabled()
    }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        notificationsEnabled = granted && notificationManager.areNotificationsEnabled()
        if (!notificationsEnabled) {
            status = "إشعارات التنزيل متوقفة. فعّل إشعارات OUDI من إعدادات الهاتف حتى تظهر حالة التنزيل في لوحة الإشعارات."
        }
    }

    LaunchedEffect(Unit) {
        notificationsEnabled = notificationManager.areNotificationsEnabled()
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    LaunchedEffect(lifecycleOwner, downloadManager) {
        val lifecycle = lifecycleOwner?.lifecycle ?: return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                recentDownloads = loadRecentDownloads(downloadManager)
                delay(1000L)
            }
        }
    }

    MaterialTheme(colorScheme = darkColorScheme(
        primary = Gold, onPrimary = Black, background = Black, surface = Panel,
        onBackground = Color.White, onSurface = Color.White
    )) {
        Surface(Modifier.fillMaxSize(), color = Black) {
            Column(
                Modifier.fillMaxSize().padding(20.dp).verticalScroll(rememberScrollState())
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(46.dp).background(Gold, RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
                        Text("O", color = Black, fontSize = 27.sp, fontWeight = FontWeight.Black)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text("OUDI", color = Gold, fontSize = 25.sp, fontWeight = FontWeight.ExtraBold)
                        Text("DOWNLOADER", color = Muted, fontSize = 11.sp, letterSpacing = 2.sp)
                    }
                }
                Spacer(Modifier.height(28.dp))
                Text("مدير التحميلات", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text(
                    "حمّل الفيديوهات من Facebook وYouTube والملفات من الروابط المباشرة المسموح بتنزيلها. تظهر الجودات فقط إذا أتاحها المصدر.",
                    color = Muted,
                    fontSize = 13.sp
                )
                Spacer(Modifier.height(22.dp))
                Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(20.dp)) {
                    Column(Modifier.padding(16.dp)) {
                        OutlinedTextField(
                            value = url,
                            onValueChange = {
                                url = it
                                inspectionGeneration += 1
                                isInspecting = false
                                availableFormats = emptyList()
                                selectedFormat = null
                                inspectedFileName = ""
                            },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("رابط التحميل") },
                            leadingIcon = { Icon(Icons.Default.Link, null, tint = Gold) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            singleLine = true,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = Gold, focusedLabelColor = Gold,
                                cursorColor = Gold, unfocusedBorderColor = Color.DarkGray
                            )
                        )
                        Spacer(Modifier.height(10.dp))
                        OutlinedTextField(
                            value = title, onValueChange = { title = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("اسم الملف (اختياري)") },
                            singleLine = true,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = Gold, focusedLabelColor = Gold,
                                cursorColor = Gold, unfocusedBorderColor = Color.DarkGray
                            )
                        )
                        Spacer(Modifier.height(14.dp))
                        Button(
                            onClick = {
                                val clean = url.trim()
                                val isYouTubePage = isYouTubePageUrl(clean)
                                if (!(clean.startsWith("https://") || clean.startsWith("http://"))) {
                                    status = "أدخل رابط HTTP أو HTTPS صحيحًا"
                                } else if (isYouTubeUrl(clean) && !isYouTubePage) {
                                    availableFormats = emptyList()
                                    selectedFormat = null
                                    status = "روابط وسائط YouTube المباشرة (googlevideo) غير مدعومة لأنها مؤقتة ومقيّدة. الصق رابط صفحة الفيديو بدلًا منها."
                                } else if (!isYouTubePage && !isAllowedDownloadTarget(clean)) {
                                    availableFormats = emptyList()
                                    selectedFormat = null
                                    status = "الرابط غير صالح أو يحتوي على بيانات دخول مضمّنة. أزل اسم المستخدم وكلمة المرور من الرابط قبل الفحص."
                                } else {
                                    inspectionGeneration += 1
                                    val requestGeneration = inspectionGeneration
                                    isInspecting = true
                                    availableFormats = emptyList()
                                    selectedFormat = null
                                    status = "جاري فحص الرابط وتجهيز خيارات الملف..."
                                    Thread {
                                        var resultMessage = ""
                                        var foundFormats: List<DownloadFormat> = emptyList()
                                        var foundFileName: String? = null
                                        try {
                                            val encoded = URLEncoder.encode(clean, "UTF-8")
                                            // YouTube page links go to the OUDI server
                                            // (yt-dlp extraction, slower + free-tier cold
                                            // starts, hence the longer timeouts); every
                                            // other link keeps using the Cloudflare worker.
                                            val inspectBase = if (isYouTubePage) {
                                                "$YOUTUBE_SERVER_BASE_URL/api/youtube/inspect"
                                            } else {
                                                "https://oudi-downloader.mangalefi.workers.dev/api/inspect"
                                            }
                                            val inspectTimeout = if (isYouTubePage) 90000 else 15000
                                            val connection = (URL("$inspectBase?url=$encoded").openConnection() as HttpURLConnection).apply {
                                                requestMethod = "GET"
                                                connectTimeout = inspectTimeout
                                                readTimeout = inspectTimeout
                                                setRequestProperty("Accept", "application/json")
                                            }
                                            try {
                                                val code = connection.responseCode
                                                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                                                val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                                                val json = JSONObject(body.ifBlank { "{}" })
                                                if (code !in 200..299 || !json.optBoolean("ok", false)) {
                                                    resultMessage = json.optString("error", "تعذر فحص رابط الملف")
                                                } else {
                                                    val formats = json.optJSONArray("formats")
                                                    if (formats == null || formats.length() == 0) {
                                                        resultMessage = "لم يعثر السيرفر على صيغة تنزيل متاحة"
                                                    } else {
                                                        foundFormats = buildList {
                                                            for (index in 0 until formats.length()) {
                                                                val item = formats.optJSONObject(index) ?: continue
                                                                val itemUrl = item.optString("url").takeIf(::isAllowedDownloadTarget) ?: continue
                                                                add(
                                                                    DownloadFormat(
                                                                        id = item.optString("id", "format-$index"),
                                                                        label = item.optString("label").takeIf { it.isNotBlank() && it != "null" }
                                                                            ?: "خيار ${index + 1}",
                                                                        mimeType = item.optString("mimeType").takeIf { it.isNotBlank() && it != "null" }.orEmpty(),
                                                                        url = itemUrl,
                                                                        sourcePageUrl = clean
                                                                    )
                                                                )
                                                            }
                                                        }
                                                        foundFileName = json.optString("fileName")
                                                            .takeIf { it.isNotBlank() && it != "null" }
                                                        if (foundFormats.isEmpty()) {
                                                            resultMessage = "لم يعثر السيرفر على روابط تنزيل صالحة ضمن النتائج"
                                                        } else {
                                                            resultMessage = "تم فحص الرابط بنجاح"
                                                        }
                                                    }
                                                }
                                            } finally {
                                                connection.disconnect()
                                            }
                                        } catch (e: Exception) {
                                            resultMessage = "تعذر الاتصال بسيرفر OUDI: ${e.message ?: "تحقق من الإنترنت وحاول مجددًا"}"
                                        }

                                        Handler(Looper.getMainLooper()).post {
                                            if (requestGeneration != inspectionGeneration) return@post
                                            isInspecting = false
                                            availableFormats = foundFormats
                                            selectedFormat = foundFormats.firstOrNull()
                                            inspectedFileName = foundFileName.orEmpty()
                                            status = when (foundFormats.size) {
                                                0 -> resultMessage
                                                1 -> "المصدر أتاح خيار تنزيل واحدًا فقط. لا توجد جودات أخرى معلنة من المصدر."
                                                else -> "تم العثور على ${foundFormats.size} خيارات. اختر الصيغة والجودة التي تريدها."
                                            }
                                        }
                                    }.start()
                                }
                            },
                            enabled = !isInspecting,
                            modifier = Modifier.fillMaxWidth().height(52.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Black),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Default.Link, null)
                            Spacer(Modifier.width(8.dp))
                            Text(if (isInspecting) "جاري فحص الرابط..." else "افحص الرابط واعرض الصيغ", fontWeight = FontWeight.Bold)
                        }

                        if (availableFormats.isNotEmpty()) {
                            Spacer(Modifier.height(16.dp))
                            Text("الصيغة والجودة المتاحة", color = Gold, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(6.dp))
                            Box(Modifier.fillMaxWidth()) {
                                OutlinedButton(
                                    onClick = { formatMenuExpanded = true },
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Text(
                                        selectedFormat?.let {
                                            if (it.mimeType.isBlank()) it.label else "${it.label} • ${it.mimeType}"
                                        } ?: "اختر الصيغة"
                                    )
                                }
                                DropdownMenu(
                                    expanded = formatMenuExpanded,
                                    onDismissRequest = { formatMenuExpanded = false }
                                ) {
                                    availableFormats.forEach { format ->
                                        DropdownMenuItem(
                                            text = {
                                                Column {
                                                    Text(format.label)
                                                    if (format.mimeType.isNotBlank()) {
                                                        Text(format.mimeType, color = Muted, fontSize = 11.sp)
                                                    }
                                                }
                                            },
                                            onClick = {
                                                selectedFormat = format
                                                formatMenuExpanded = false
                                            }
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            Button(
                                onClick = {
                                    selectedFormat?.let { format ->
                                        try {
                                            if (!isAllowedDownloadTarget(format.url)) {
                                                status = "رابط التنزيل الناتج غير صالح أو غير مسموح؛ لا تُقبل روابط YouTube أو googlevideo المباشرة، فقط روابط خادم OUDI والمصادر المباشرة."
                                            } else {
                                                val guessedFileName = URLUtil.guessFileName(format.url, null, format.mimeType)
                                                val preferredName = title.ifBlank { inspectedFileName }
                                                val requestedFileName = buildDownloadFileName(preferredName, guessedFileName)
                                                val mediaHost = runCatching { Uri.parse(format.url).host?.lowercase() }.getOrNull().orEmpty()
                                                val sourceHost = runCatching { Uri.parse(format.sourcePageUrl).host?.lowercase() }.getOrNull().orEmpty()
                                                val isFacebookSource = sourceHost == "facebook.com" || sourceHost.endsWith(".facebook.com") || sourceHost == "fb.watch"
                                                val isFacebookCdn = mediaHost == "fbcdn.net" || mediaHost.endsWith(".fbcdn.net")
                                                val referer = if (isFacebookSource && isFacebookCdn) "https://www.facebook.com/" else null
                                                val appContext = context.applicationContext
                                                val mainHandler = Handler(Looper.getMainLooper())
                                                status = "بدأ التنزيل... لا تقفل التطبيق لحد ما يخلص."
                                                Thread {
                                                    var lastPost = 0L
                                                    val message = try {
                                                        val savedName = saveToDownloads(
                                                            appContext, format.url, requestedFileName, format.mimeType, referer
                                                        ) { done, total ->
                                                            val now = System.currentTimeMillis()
                                                            if (now - lastPost > 500) {
                                                                lastPost = now
                                                                val text = if (total > 0) {
                                                                    "جارٍ التنزيل • ${(done * 100 / total).coerceIn(0, 100)}%"
                                                                } else {
                                                                    "جارٍ التنزيل • ${done / 1024} كيلوبايت"
                                                                }
                                                                mainHandler.post { status = text }
                                                            }
                                                        }
                                                        notifyDownloadResult(appContext, "اكتمل التنزيل", savedName, true)
                                                        "اكتمل التنزيل وتم الحفظ في مجلد Downloads باسم: $savedName"
                                                    } catch (e: Exception) {
                                                        val failure = "فشل التنزيل: ${e.message ?: "خطأ غير معروف"}"
                                                        notifyDownloadResult(appContext, "فشل التنزيل", failure, false)
                                                        failure
                                                    }
                                                    mainHandler.post { status = message }
                                                }.start()
                                            }
                                        } catch (e: Exception) {
                                            status = "تعذر بدء التنزيل: ${e.message ?: "خطأ غير معروف"}"
                                        }
                                    }
                                },
                                enabled = selectedFormat != null && legacyStoragePermissionGranted,
                                modifier = Modifier.fillMaxWidth().height(50.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Black),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Icon(Icons.Default.Download, null)
                                Spacer(Modifier.width(8.dp))
                                Text("تحميل الصيغة المختارة", fontWeight = FontWeight.Bold)
                            }
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = {
                                    selectedFormat?.let { format ->
                                        if (!isAllowedDownloadTarget(format.url)) {
                                            status = "رابط التنزيل الناتج غير صالح أو غير مسموح."
                                        } else {
                                            val guessedFileName = URLUtil.guessFileName(format.url, null, format.mimeType)
                                            val preferredName = title.ifBlank { inspectedFileName }
                                            val requestedFileName = buildDownloadFileName(preferredName, guessedFileName)
                                            val mediaHost = runCatching { Uri.parse(format.url).host?.lowercase() }.getOrNull().orEmpty()
                                            val sourceHost = runCatching { Uri.parse(format.sourcePageUrl).host?.lowercase() }.getOrNull().orEmpty()
                                            val isFacebookSource = sourceHost == "facebook.com" || sourceHost.endsWith(".facebook.com") || sourceHost == "fb.watch"
                                            val isFacebookCdn = mediaHost == "fbcdn.net" || mediaHost.endsWith(".fbcdn.net")
                                            val referer = if (isFacebookSource && isFacebookCdn) "https://www.facebook.com/" else null
                                            val appContext = context.applicationContext
                                            val mainHandler = Handler(Looper.getMainLooper())
                                            status = "بدأ التحويل إلى MP3... لا تقفل التطبيق لحد ما يخلص."
                                            Thread {
                                                val message = try {
                                                    val savedName = downloadAsMp3(appContext, format.url, requestedFileName, referer) { text ->
                                                        mainHandler.post { status = text }
                                                    }
                                                    notifyDownloadResult(appContext, "اكتمل التحويل إلى MP3", savedName, true)
                                                    "اكتمل التحويل وتم الحفظ في مجلد Downloads باسم: $savedName"
                                                } catch (e: Throwable) {
                                                    val failure = "فشل التحويل: ${e.message ?: "خطأ غير معروف"}"
                                                    notifyDownloadResult(appContext, "فشل التحويل إلى MP3", failure, false)
                                                    failure
                                                }
                                                mainHandler.post { status = message }
                                            }.start()
                                        }
                                    }
                                },
                                enabled = selectedFormat != null && legacyStoragePermissionGranted,
                                modifier = Modifier.fillMaxWidth().height(50.dp),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Gold),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Icon(Icons.Default.Download, null)
                                Spacer(Modifier.width(8.dp))
                                Text("تحميل كـ MP3", fontWeight = FontWeight.Bold)
                            }
                        }

                        val cleanForYouTube = url.trim()
                        val isYouTubeLink = isYouTubeUrl(cleanForYouTube)
                        if (isYouTubeLink) {
                            Spacer(Modifier.height(10.dp))
                            OutlinedButton(
                                onClick = {
                                    try {
                                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(cleanForYouTube))
                                        context.startActivity(intent)
                                    } catch (e: Exception) {
                                        status = "تعذر فتح رابط يوتيوب"
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().height(50.dp),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Gold),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Icon(Icons.Default.PlayArrow, null)
                                Spacer(Modifier.width(8.dp))
                                Text("افتح الفيديو على يوتيوب")
                            }
                        }
                    }
                }
                if (availableFormats.isNotEmpty() &&
                    Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
                    !legacyStoragePermissionGranted
                ) {
                    Spacer(Modifier.height(12.dp))
                    Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(16.dp)) {
                        Column(Modifier.padding(14.dp)) {
                            Text("إذن حفظ الملفات مطلوب", color = Gold, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "على Android 8 و9 يحتاج OUDI إلى إذن التخزين لحفظ الملفات داخل مجلد Downloads.",
                                color = Muted,
                                fontSize = 12.sp
                            )
                            Spacer(Modifier.height(10.dp))
                            OutlinedButton(
                                onClick = {
                                    legacyStoragePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                                },
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Gold)
                            ) {
                                Text("السماح بحفظ الملفات")
                            }
                        }
                    }
                }
                if (!notificationsEnabled) {
                    Spacer(Modifier.height(12.dp))
                    Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(16.dp)) {
                        Column(Modifier.padding(14.dp)) {
                            Text("إشعارات التنزيل متوقفة", color = Gold, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "قد يستمر التنزيل، لكن لن يظهر في لوحة الإشعارات حتى تسمح بإشعارات OUDI.",
                                color = Muted,
                                fontSize = 12.sp
                            )
                            Spacer(Modifier.height(10.dp))
                            OutlinedButton(
                                onClick = {
                                    val settingsIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                    }
                                    notificationSettingsLauncher.launch(settingsIntent)
                                },
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Gold)
                            ) {
                                Text("فتح إعدادات الإشعارات")
                            }
                        }
                    }
                }
                Spacer(Modifier.height(18.dp))
                Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(16.dp)) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.PlayArrow, null, tint = Gold)
                        Spacer(Modifier.width(10.dp))
                        Text(status, color = Muted, fontSize = 13.sp)
                    }
                }
                if (recentDownloads.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Panel),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Column(Modifier.fillMaxWidth().padding(16.dp)) {
                            Text("التنزيلات الأخيرة", color = Gold, fontWeight = FontWeight.Bold)
                            recentDownloads.forEach { item ->
                                Spacer(Modifier.height(10.dp))
                                Text(item.title, color = Color.White, fontWeight = FontWeight.SemiBold)
                                Text(item.detail, color = Muted, fontSize = 12.sp)
                                Text("رقم التنزيل: ${item.id}", color = Color.Gray, fontSize = 10.sp)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
                Text("الإصدار $appVersion • OUDI", color = Color.Gray, fontSize = 11.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
            }
        }
    }
}
