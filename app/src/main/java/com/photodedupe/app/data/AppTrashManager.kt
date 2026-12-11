package com.photodedupe.app.data

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import com.photodedupe.app.model.PhotoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID
import kotlin.math.max

data class TrashedPhotoEntry(
    val trashId: String,
    val backupFileName: String,
    val originalDisplayName: String,
    val originalRelativePath: String,
    val originalBucketName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val dateTakenMillis: Long,
    val trashedAtMillis: Long,
    val isVideo: Boolean = false,
    val durationMillis: Long = 0L
) {
    val displayFolder: String
        get() = originalRelativePath.trim('/').ifBlank { originalBucketName.ifBlank { "Pictures" } }
}

/**
 * 本应用内置隔离回收站管理器：
 * 1. 移入回收站前先无损备份完整原图字节（保留 GPS/EXIF）至应用隔离目录（含 .nomedia，不污染系统相册）。
 * 2. 支持一键无损恢复回原相册目录，或彻底删除释放存储空间。
 */
class AppTrashManager(private val context: Context) {

    private val contentResolver: ContentResolver = context.contentResolver

    private val trashDir: File by lazy {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        File(base, "photo_dedupe_trash").apply {
            if (!exists()) mkdirs()
            val noMedia = File(this, ".nomedia")
            if (!noMedia.exists()) {
                runCatching { noMedia.createNewFile() }
            }
        }
    }

    private val indexFile: File
        get() = File(trashDir, "trash_index.json")

    suspend fun loadTrashedEntries(): List<TrashedPhotoEntry> = withContext(Dispatchers.IO) {
        if (!indexFile.exists()) return@withContext emptyList()
        val raw = runCatching { indexFile.readText(Charsets.UTF_8) }.getOrNull().orEmpty()
        if (raw.isBlank()) return@withContext emptyList()

        val list = mutableListOf<TrashedPhotoEntry>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val backupName = obj.optString("backupFileName")
                if (backupName.isBlank() || !File(trashDir, backupName).exists()) continue
                list.add(
                    TrashedPhotoEntry(
                        trashId = obj.getString("trashId"),
                        backupFileName = backupName,
                        originalDisplayName = obj.optString("originalDisplayName", "restored.jpg"),
                        originalRelativePath = obj.optString("originalRelativePath", "Pictures/"),
                        originalBucketName = obj.optString("originalBucketName", "Pictures"),
                        mimeType = obj.optString("mimeType", "image/jpeg"),
                        sizeBytes = obj.optLong("sizeBytes", 0L),
                        width = obj.optInt("width", 0),
                        height = obj.optInt("height", 0),
                        dateTakenMillis = obj.optLong("dateTakenMillis", 0L),
                        trashedAtMillis = obj.optLong("trashedAtMillis", System.currentTimeMillis()),
                        isVideo = obj.optBoolean("isVideo", false),
                        durationMillis = obj.optLong("durationMillis", 0L)
                    )
                )
            }
        }
        list.sortedByDescending { it.trashedAtMillis }
    }

    /**
     * 第一阶段：将待清理照片无损备份到隔离回收站目录（尚未写入索引，待系统删除确认后提交）。
     */
    suspend fun stageBackupForItems(items: List<PhotoItem>): List<TrashedPhotoEntry> =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val staged = mutableListOf<TrashedPhotoEntry>()
            for (item in items) {
                val trashId = UUID.randomUUID().toString()
                val backupName = "$trashId.img"
                val destFile = File(trashDir, backupName)
                val baseUri = Uri.parse(item.contentUri)
                val originalUri = runCatching { MediaStore.setRequireOriginal(baseUri) }.getOrDefault(baseUri)

                val copied = runCatching {
                    val input = runCatching { contentResolver.openInputStream(originalUri) }.getOrNull()
                        ?: contentResolver.openInputStream(baseUri)
                        ?: return@runCatching false
                    input.use { src ->
                        FileOutputStream(destFile).use { dst ->
                            src.copyTo(dst, bufferSize = 64 * 1024)
                        }
                    }
                    destFile.exists() && destFile.length() > 0L
                }.getOrDefault(false)

                if (copied) {
                    staged.add(
                        TrashedPhotoEntry(
                            trashId = trashId,
                            backupFileName = backupName,
                            originalDisplayName = item.displayName,
                            originalRelativePath = item.relativePath.ifBlank { "Pictures/" },
                            originalBucketName = item.bucketName.ifBlank { "Pictures" },
                            mimeType = item.mimeType.ifBlank { "image/jpeg" },
                            sizeBytes = destFile.length(),
                            width = item.width,
                            height = item.height,
                            dateTakenMillis = item.effectiveTimestampMillis,
                            trashedAtMillis = now,
                            isVideo = item.isVideo,
                            durationMillis = item.durationMillis
                        )
                    )
                } else {
                    destFile.delete()
                }
            }
            staged
        }

    /**
     * 系统删除确认成功后，提交备份记录到回收站索引。
     */
    suspend fun commitStagedEntries(staged: List<TrashedPhotoEntry>): List<TrashedPhotoEntry> =
        withContext(Dispatchers.IO) {
            if (staged.isEmpty()) return@withContext loadTrashedEntries()
            val existing = loadTrashedEntries().toMutableList()
            existing.addAll(0, staged)
            saveIndex(existing)
            existing.sortedByDescending { it.trashedAtMillis }
        }

    /**
     * 用户取消系统删除弹窗时，立即清理临时备份文件。
     */
    suspend fun discardStagedEntries(staged: List<TrashedPhotoEntry>) = withContext(Dispatchers.IO) {
        staged.forEach { entry ->
            runCatching { File(trashDir, entry.backupFileName).delete() }
        }
    }

    /**
     * 将回收站中的照片无损恢复回原相册目录。
     * @return 成功恢复的条数
     */
    suspend fun restoreEntries(entries: List<TrashedPhotoEntry>): Int = withContext(Dispatchers.IO) {
        if (entries.isEmpty()) return@withContext 0
        var restoredCount = 0
        val restoredIds = mutableSetOf<String>()

        for (entry in entries) {
            val backupFile = File(trashDir, entry.backupFileName)
            if (!backupFile.exists()) {
                restoredIds.add(entry.trashId)
                continue
            }

            val relativePath = normalizeRelativePath(entry.originalRelativePath)
            val targetCollection = if (entry.isVideo) {
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            } else {
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, entry.originalDisplayName)
                put(
                    MediaStore.MediaColumns.MIME_TYPE,
                    entry.mimeType.ifBlank { if (entry.isVideo) "video/mp4" else "image/jpeg" }
                )
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                if (entry.dateTakenMillis > 0L) {
                    put(MediaStore.MediaColumns.DATE_TAKEN, entry.dateTakenMillis)
                }
                if (entry.isVideo && entry.durationMillis > 0L) {
                    put(MediaStore.Video.Media.DURATION, entry.durationMillis)
                }
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }

            val ok = runCatching {
                val insertedUri = contentResolver.insert(
                    targetCollection,
                    values
                ) ?: return@runCatching false

                contentResolver.openOutputStream(insertedUri)?.use { out ->
                    FileInputStream(backupFile).use { input ->
                        input.copyTo(out, bufferSize = 64 * 1024)
                    }
                } ?: run {
                    contentResolver.delete(insertedUri, null, null)
                    return@runCatching false
                }

                val finalizeValues = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                contentResolver.update(insertedUri, finalizeValues, null, null)
                true
            }.getOrDefault(false)

            if (ok) {
                backupFile.delete()
                restoredIds.add(entry.trashId)
                restoredCount++
            }
        }

        if (restoredIds.isNotEmpty()) {
            val remaining = loadTrashedEntries().filterNot { it.trashId in restoredIds }
            saveIndex(remaining)
        }
        restoredCount
    }

    /**
     * 彻底删除回收站中的指定条目，立即释放存储空间。
     */
    suspend fun permanentlyDeleteEntries(entries: List<TrashedPhotoEntry>): Long =
        withContext(Dispatchers.IO) {
            if (entries.isEmpty()) return@withContext 0L
            val deleteIds = entries.map { it.trashId }.toSet()
            var freedBytes = 0L
            for (entry in entries) {
                val file = File(trashDir, entry.backupFileName)
                val len = if (file.exists()) file.length() else entry.sizeBytes
                if (!file.exists() || file.delete()) {
                    freedBytes += len
                }
            }
            val remaining = loadTrashedEntries().filterNot { it.trashId in deleteIds }
            saveIndex(remaining)
            freedBytes
        }

    suspend fun loadTrashThumbnail(entry: TrashedPhotoEntry, maxSidePx: Int = 360): Bitmap? =
        withContext(Dispatchers.IO) {
            val file = File(trashDir, entry.backupFileName)
            if (!file.exists()) return@withContext null
            if (entry.isVideo) {
                val retriever = MediaMetadataRetriever()
                return@withContext try {
                    retriever.setDataSource(file.absolutePath)
                    retriever.getScaledFrameAtTime(
                        -1L,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        maxSidePx,
                        maxSidePx
                    ) ?: retriever.getFrameAtTime(-1L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                } catch (_: Throwable) {
                    null
                } finally {
                    runCatching { retriever.release() }
                }
            }
            runCatching {
                val source = ImageDecoder.createSource(file)
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    val longest = max(info.size.width, info.size.height)
                    if (longest > maxSidePx) {
                        val scale = maxSidePx.toFloat() / longest.toFloat()
                        decoder.setTargetSize(
                            (info.size.width * scale).toInt().coerceAtLeast(1),
                            (info.size.height * scale).toInt().coerceAtLeast(1)
                        )
                    }
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            }.getOrNull()
        }

    private fun saveIndex(entries: List<TrashedPhotoEntry>) {
        val arr = JSONArray()
        for (entry in entries) {
            arr.put(
                JSONObject().apply {
                    put("trashId", entry.trashId)
                    put("backupFileName", entry.backupFileName)
                    put("originalDisplayName", entry.originalDisplayName)
                    put("originalRelativePath", entry.originalRelativePath)
                    put("originalBucketName", entry.originalBucketName)
                    put("mimeType", entry.mimeType)
                    put("sizeBytes", entry.sizeBytes)
                    put("width", entry.width)
                    put("height", entry.height)
                    put("dateTakenMillis", entry.dateTakenMillis)
                    put("trashedAtMillis", entry.trashedAtMillis)
                    put("isVideo", entry.isVideo)
                    put("durationMillis", entry.durationMillis)
                }
            )
        }
        val tmp = File(trashDir, "trash_index.json.tmp")
        tmp.writeText(arr.toString(), Charsets.UTF_8)
        tmp.renameTo(indexFile)
    }

    private fun normalizeRelativePath(path: String): String {
        val clean = path.replace('\\', '/').trim('/')
        if (clean.isEmpty()) return "Pictures/Restored/"
        return if (clean.endsWith("/")) clean else "$clean/"
    }
}
