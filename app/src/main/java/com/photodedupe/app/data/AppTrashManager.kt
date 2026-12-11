package com.photodedupe.app.data

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.StatFs
import android.os.SystemClock
import android.provider.MediaStore
import com.photodedupe.app.engine.PerceptualFrameMatcher
import com.photodedupe.app.engine.PhotoFrameSample
import com.photodedupe.app.engine.PhotoNameAndTimeAnalyzer
import com.photodedupe.app.model.PhotoItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID
import kotlin.math.max

data class TrashBackupProgress(
    val completedFiles: Int,
    val totalFiles: Int,
    val copiedBytes: Long,
    val totalBytes: Long,
    val currentFileName: String
) {
    val fraction: Float
        get() = when {
            totalBytes > 0L -> (copiedBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
            totalFiles > 0 -> (completedFiles.toFloat() / totalFiles.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }
}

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
    val durationMillis: Long = 0L,
    val counterpartKeptId: Long? = null
) {
    val displayFolder: String
        get() = originalRelativePath.trim('/').ifBlank { originalBucketName.ifBlank { "Pictures" } }
}

data class TrashBackupMetadata(
    val hasLocation: Boolean = false,
    val hasCameraExif: Boolean = false,
    val cameraModel: String? = null,
    val exifTagCount: Int = 0,
    val exifDateTimeMillis: Long? = null
)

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
                        durationMillis = obj.optLong("durationMillis", 0L),
                        counterpartKeptId = if (obj.has("counterpartKeptId")) obj.optLong("counterpartKeptId") else null
                    )
                )
            }
        }
        list.sortedByDescending { it.trashedAtMillis }
    }

    /**
     * 查询应用回收站所在分区的可用存储空间（字节），用于在备份超大文件（如十余 GB）前做空间预检。
     */
    fun getAvailableStorageBytes(): Long {
        return runCatching {
            StatFs(trashDir.absolutePath).availableBytes
        }.getOrDefault(Long.MAX_VALUE)
    }

    /**
     * 清理未提交到回收站索引的残留临时 .img 备份文件（例如中途被系统杀进程或异常中断遗留的大文件）。
     */
    suspend fun cleanupOrphanTempFiles(): Int = withContext(Dispatchers.IO) {
        val committedNames = loadTrashedEntries().mapTo(HashSet()) { it.backupFileName }
        var removed = 0
        trashDir.listFiles()?.forEach { file ->
            if (file.isFile && file.name.endsWith(".img") && file.name !in committedNames) {
                if (file.delete()) removed++
            }
        }
        removed
    }

    /**
     * 第一阶段：将待清理照片/视频无损备份到隔离回收站目录，实时汇报字节级与文件数进度，支持随时取消并自动回滚清理。
     */
    suspend fun stageBackupForItems(
        items: List<PhotoItem>,
        keptIdByDeletedId: Map<Long, Long> = emptyMap(),
        onProgress: (TrashBackupProgress) -> Unit = {}
    ): List<TrashedPhotoEntry> =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val staged = mutableListOf<TrashedPhotoEntry>()
            val totalFiles = items.size
            val totalBytes = items.sumOf { it.sizeBytes.coerceAtLeast(0L) }
            var copiedBytes = 0L
            var completedFiles = 0
            var lastEmitMs = 0L
            val buffer = ByteArray(128 * 1024)

            if (items.isNotEmpty()) {
                onProgress(
                    TrashBackupProgress(
                        completedFiles = 0,
                        totalFiles = totalFiles,
                        copiedBytes = 0L,
                        totalBytes = totalBytes,
                        currentFileName = items.first().displayName
                    )
                )
            }

            try {
                for (item in items) {
                    ensureActive()
                    val trashId = UUID.randomUUID().toString()
                    val backupName = "$trashId.img"
                    val destFile = File(trashDir, backupName)
                    val baseUri = Uri.parse(item.contentUri)
                    val originalUri = runCatching { MediaStore.setRequireOriginal(baseUri) }.getOrDefault(baseUri)

                    val copied = try {
                        val input = runCatching { contentResolver.openInputStream(originalUri) }.getOrNull()
                            ?: contentResolver.openInputStream(baseUri)
                        if (input == null) {
                            false
                        } else {
                            input.use { src ->
                                FileOutputStream(destFile).use { dst ->
                                    while (true) {
                                        ensureActive()
                                        val read = src.read(buffer)
                                        if (read <= 0) break
                                        dst.write(buffer, 0, read)
                                        copiedBytes += read
                                        val nowMs = SystemClock.elapsedRealtime()
                                        if (nowMs - lastEmitMs >= 100L) {
                                            lastEmitMs = nowMs
                                            onProgress(
                                                TrashBackupProgress(
                                                    completedFiles = completedFiles,
                                                    totalFiles = totalFiles,
                                                    copiedBytes = copiedBytes.coerceAtMost(totalBytes),
                                                    totalBytes = totalBytes,
                                                    currentFileName = item.displayName
                                                )
                                            )
                                        }
                                    }
                                }
                            }
                            destFile.exists() && destFile.length() > 0L
                        }
                    } catch (ce: CancellationException) {
                        destFile.delete()
                        throw ce
                    } catch (_: Throwable) {
                        destFile.delete()
                        false
                    }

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
                                durationMillis = item.durationMillis,
                                counterpartKeptId = keptIdByDeletedId[item.id]
                            )
                        )
                        completedFiles++
                        lastEmitMs = SystemClock.elapsedRealtime()
                        onProgress(
                            TrashBackupProgress(
                                completedFiles = completedFiles,
                                totalFiles = totalFiles,
                                copiedBytes = copiedBytes.coerceAtMost(totalBytes),
                                totalBytes = totalBytes,
                                currentFileName = item.displayName
                            )
                        )
                    } else {
                        destFile.delete()
                    }
                }
                staged
            } catch (ce: CancellationException) {
                // 用户取消时立即清理已产生的临时备份，不留垃圾文件
                staged.forEach { entry -> runCatching { File(trashDir, entry.backupFileName).delete() } }
                throw ce
            }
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

    /**
     * 直接读取回收站无损备份文件的 EXIF 拍摄参数与 GPS 地点信息（兼容历史存量回收站文件）。
     */
    fun readBackupMetadata(entry: TrashedPhotoEntry): TrashBackupMetadata {
        val file = File(trashDir, entry.backupFileName)
        if (!file.exists()) return TrashBackupMetadata()
        if (entry.isVideo) {
            val retriever = MediaMetadataRetriever()
            return try {
                retriever.setDataSource(file.absolutePath)
                val locRaw = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION)
                val parsedLoc = MediaStorePhotoRepository.parseIso6709Location(locRaw)
                val hasGps = parsedLoc != null && !(parsedLoc.first == 0.0 && parsedLoc.second == 0.0)
                val dateRaw = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)
                val parsedDate = MediaStorePhotoRepository.parseVideoMetadataDate(dateRaw)
                val bitrate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)
                val frameRate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
                val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                var metaCount = 0
                if (hasGps) metaCount += 2
                if (parsedDate != null) metaCount += 2
                if (!bitrate.isNullOrBlank()) metaCount++
                if (!frameRate.isNullOrBlank()) metaCount++
                if (!rotation.isNullOrBlank()) metaCount++
                TrashBackupMetadata(
                    hasLocation = hasGps,
                    hasCameraExif = parsedDate != null,
                    cameraModel = null,
                    exifTagCount = metaCount,
                    exifDateTimeMillis = parsedDate
                )
            } catch (_: Throwable) {
                TrashBackupMetadata()
            } finally {
                runCatching { retriever.release() }
            }
        }

        return runCatching {
            val exif = ExifInterface(file.absolutePath)
            val latLong = FloatArray(2)
            @Suppress("DEPRECATION")
            val hasGps = exif.getLatLong(latLong) && !(latLong[0] == 0f && latLong[1] == 0f)
            val make = exif.getAttribute(ExifInterface.TAG_MAKE)?.trim().orEmpty()
            val model = exif.getAttribute(ExifInterface.TAG_MODEL)?.trim().orEmpty()
            val dateOriginal = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)?.trim()
                ?: exif.getAttribute(ExifInterface.TAG_DATETIME_DIGITIZED)?.trim()
            val subSecOriginal = exif.getAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL)?.trim()
                ?: exif.getAttribute(ExifInterface.TAG_SUBSEC_TIME_DIGITIZED)?.trim()
            val parsedExifMillis = PhotoNameAndTimeAnalyzer.parseExifDateTimeMillis(dateOriginal, subSecOriginal)
            val cameraLabel = listOf(make, model).filter { it.isNotEmpty() }.distinct().joinToString(" ").ifBlank { null }
            val hasCamera = cameraLabel != null || !dateOriginal.isNullOrEmpty()

            val lensModel = exif.getAttribute("LensModel")?.trim().orEmpty()
            val aperture = exif.getAttribute(ExifInterface.TAG_F_NUMBER)?.trim()
                ?: exif.getAttribute(ExifInterface.TAG_APERTURE_VALUE)?.trim()
            val exposureTime = exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME)?.trim()
            val iso = exif.getAttribute("PhotographicSensitivity")?.trim()
                ?: @Suppress("DEPRECATION") exif.getAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS)?.trim()
            val focalLength = exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH)?.trim()
            val exposureBias = exif.getAttribute(ExifInterface.TAG_EXPOSURE_BIAS_VALUE)?.trim()
            val flash = exif.getAttribute(ExifInterface.TAG_FLASH)?.trim()
            val whiteBalance = exif.getAttribute(ExifInterface.TAG_WHITE_BALANCE)?.trim()
            val colorSpace = exif.getAttribute(ExifInterface.TAG_COLOR_SPACE)?.trim()

            var exifCount = 0
            if (make.isNotEmpty()) exifCount++
            if (model.isNotEmpty()) exifCount++
            if (lensModel.isNotEmpty()) exifCount++
            if (!dateOriginal.isNullOrEmpty()) exifCount++
            if (!aperture.isNullOrEmpty()) exifCount++
            if (!exposureTime.isNullOrEmpty()) exifCount++
            if (!iso.isNullOrEmpty()) exifCount++
            if (!focalLength.isNullOrEmpty()) exifCount++
            if (!exposureBias.isNullOrEmpty()) exifCount++
            if (!flash.isNullOrEmpty()) exifCount++
            if (!whiteBalance.isNullOrEmpty()) exifCount++
            if (!colorSpace.isNullOrEmpty()) exifCount++
            if (hasGps) exifCount++

            TrashBackupMetadata(
                hasLocation = hasGps,
                hasCameraExif = hasCamera,
                cameraModel = cameraLabel,
                exifTagCount = exifCount,
                exifDateTimeMillis = parsedExifMillis
            )
        }.getOrDefault(TrashBackupMetadata())
    }

    /**
     * 从回收站备份文件解码 48x48 YCbCr 采样网格，用于在无 counterpartKeptId 时精准回溯相册中保留的同源副本。
     */
    fun decodeBackupFrameSample48(entry: TrashedPhotoEntry): PhotoFrameSample? {
        val file = File(trashDir, entry.backupFileName)
        if (!file.exists()) return null
        val rawBitmap = if (entry.isVideo) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(file.absolutePath)
                retriever.getScaledFrameAtTime(-1L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 96, 96)
                    ?: retriever.getFrameAtTime(-1L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { retriever.release() }
            }
        } else {
            runCatching {
                val source = ImageDecoder.createSource(file)
                ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
                    decoder.setTargetSize(48, 48)
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            }.getOrNull()
        } ?: return null

        var scaled: Bitmap? = null
        var softwareBmp: Bitmap? = null
        return try {
            val target = if (rawBitmap.width == 48 && rawBitmap.height == 48) {
                rawBitmap
            } else {
                Bitmap.createScaledBitmap(rawBitmap, 48, 48, true).also { scaled = it }
            }
            val readable = if (target.config == Bitmap.Config.ARGB_8888) {
                target
            } else {
                target.copy(Bitmap.Config.ARGB_8888, false).also { softwareBmp = it }
            }
            val pixels = IntArray(48 * 48)
            readable.getPixels(pixels, 0, 48, 0, 0, 48, 48)
            PerceptualFrameMatcher.fromArgbPixels(pixels)
        } catch (_: Throwable) {
            null
        } finally {
            softwareBmp?.recycle()
            scaled?.recycle()
            rawBitmap.recycle()
        }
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
                    if (entry.counterpartKeptId != null) {
                        put("counterpartKeptId", entry.counterpartKeptId)
                    }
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
