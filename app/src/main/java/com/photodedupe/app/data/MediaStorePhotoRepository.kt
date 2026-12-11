package com.photodedupe.app.data

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.CancellationSignal
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import com.photodedupe.app.engine.PerceptualFrameMatcher
import com.photodedupe.app.engine.PhotoDedupeEngine
import com.photodedupe.app.engine.PhotoDedupeEngine.Companion.toHexString
import com.photodedupe.app.engine.PhotoFrameSample
import com.photodedupe.app.engine.PhotoNameAndTimeAnalyzer
import com.photodedupe.app.engine.PhotoStreamProvider
import com.photodedupe.app.model.DuplicateGroup
import com.photodedupe.app.model.DuplicateMatchKind
import com.photodedupe.app.model.MediaType
import com.photodedupe.app.model.PhotoItem
import com.photodedupe.app.model.RetentionPipelineConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.math.max

data class SuffixRenameTarget(
    val photo: PhotoItem,
    val targetDisplayName: String
)

/**
 * 封装 Android MediaStore 照片与视频查询、48x48 视觉采样、EXIF / 视频元数据地点与原始时间解析、
 * 缩略图/高清预览帧加载、系统安全删除授权与保留项去后缀重命名。
 */
class MediaStorePhotoRepository(private val context: Context) {

    private val contentResolver: ContentResolver = context.contentResolver

    private val thumbnailCache = object : LruCache<String, Bitmap>(MAX_THUMBNAIL_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    val streamProvider: PhotoStreamProvider = object : PhotoStreamProvider {
        override fun openStream(item: PhotoItem): InputStream? {
            return contentResolver.openInputStream(Uri.parse(item.contentUri))
        }

        override fun readEdgeFingerprint(item: PhotoItem, edgeBytes: Int): String? {
            if (item.sizeBytes <= edgeBytes * 2L) return null
            return runCatching {
                contentResolver.openFileDescriptor(Uri.parse(item.contentUri), "r")?.use { pfd ->
                    FileInputStream(pfd.fileDescriptor).use { fis ->
                        val channel = fis.channel
                        val digest = MessageDigest.getInstance("SHA-256")
                        val headBuffer = ByteBuffer.allocate(edgeBytes)
                        while (headBuffer.hasRemaining()) {
                            if (channel.read(headBuffer) <= 0) break
                        }
                        headBuffer.flip()
                        digest.update(headBuffer)

                        val tailStart = (channel.size() - edgeBytes).coerceAtLeast(0L)
                        channel.position(tailStart)
                        val tailBuffer = ByteBuffer.allocate(edgeBytes)
                        while (tailBuffer.hasRemaining()) {
                            if (channel.read(tailBuffer) <= 0) break
                        }
                        tailBuffer.flip()
                        digest.update(tailBuffer)

                        digest.digest().toHexString()
                    }
                }
            }.getOrNull()
        }

        override fun loadFrameSample(item: PhotoItem): PhotoFrameSample? {
            return decodeFrameSample48(item.contentUri, item.isVideo)
        }
    }

    /**
     * 查询设备内所有非回收站、非临时写入中的照片（及可选视频）。
     */
    suspend fun queryAllMedia(includeVideos: Boolean): List<PhotoItem> = withContext(Dispatchers.IO) {
        val result = ArrayList<PhotoItem>(1536)
        queryMediaCollection(
            collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            mediaType = MediaType.PHOTO,
            out = result
        )
        if (includeVideos) {
            runCatching {
                queryMediaCollection(
                    collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    mediaType = MediaType.VIDEO,
                    out = result
                )
            }
        }
        result
    }

    /**
     * 轻量级查询当前设备仍存在的媒体 ID 集合，用于冷启动恢复缓存时静默剔除已被外部删除的文件。
     */
    suspend fun queryExistingMediaIds(includeVideos: Boolean): Set<Long> = withContext(Dispatchers.IO) {
        val ids = HashSet<Long>(2048)
        val projection = arrayOf(MediaStore.MediaColumns._ID)
        val selection = "${MediaStore.MediaColumns.IS_TRASHED} = 0 AND ${MediaStore.MediaColumns.IS_PENDING} = 0"

        fun collect(collection: Uri) {
            runCatching {
                contentResolver.query(collection, projection, selection, null, null)?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                    while (cursor.moveToNext()) {
                        ids.add(cursor.getLong(idCol))
                    }
                }
            }
        }

        collect(MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
        if (includeVideos) {
            collect(MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
        }
        ids
    }

    private suspend fun queryMediaCollection(
        collection: Uri,
        mediaType: MediaType,
        out: MutableList<PhotoItem>
    ) {
        val isVideo = mediaType == MediaType.VIDEO
        val projection = if (isVideo) {
            arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.WIDTH,
                MediaStore.MediaColumns.HEIGHT,
                MediaStore.MediaColumns.DATE_TAKEN,
                MediaStore.MediaColumns.DATE_MODIFIED,
                MediaStore.MediaColumns.MIME_TYPE,
                MediaStore.Video.Media.DURATION
            )
        } else {
            arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.WIDTH,
                MediaStore.MediaColumns.HEIGHT,
                MediaStore.MediaColumns.DATE_TAKEN,
                MediaStore.MediaColumns.DATE_MODIFIED,
                MediaStore.MediaColumns.MIME_TYPE
            )
        }

        val selection = buildString {
            append("${MediaStore.MediaColumns.SIZE} > 0")
            append(" AND ${MediaStore.MediaColumns.IS_TRASHED} = 0")
            append(" AND ${MediaStore.MediaColumns.IS_PENDING} = 0")
        }

        val sortOrder = "${MediaStore.MediaColumns.DATE_TAKEN} DESC, ${MediaStore.MediaColumns.DATE_MODIFIED} DESC"

        contentResolver.query(collection, projection, selection, null, sortOrder)?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val relPathCol = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
            val bucketCol = cursor.getColumnIndex(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            val widthCol = cursor.getColumnIndex(MediaStore.MediaColumns.WIDTH)
            val heightCol = cursor.getColumnIndex(MediaStore.MediaColumns.HEIGHT)
            val dateTakenCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_TAKEN)
            val dateModifiedCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
            val mimeCol = cursor.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
            val durationCol = if (isVideo) cursor.getColumnIndex(MediaStore.Video.Media.DURATION) else -1

            while (cursor.moveToNext()) {
                coroutineScope { ensureActive() }
                val id = cursor.getLong(idCol)
                val uri = ContentUris.withAppendedId(collection, id).toString()
                val name = cursor.getString(nameCol) ?: if (isVideo) "video_$id" else "image_$id"
                val relPath = if (relPathCol >= 0) cursor.getString(relPathCol) ?: "" else ""
                val bucket = if (bucketCol >= 0) cursor.getString(bucketCol) ?: "相册" else "相册"
                val size = cursor.getLong(sizeCol)
                val width = if (widthCol >= 0) cursor.getInt(widthCol) else 0
                val height = if (heightCol >= 0) cursor.getInt(heightCol) else 0
                val dateTaken = if (dateTakenCol >= 0) cursor.getLong(dateTakenCol) else 0L
                val dateModified = if (dateModifiedCol >= 0) cursor.getLong(dateModifiedCol) else 0L
                val mime = if (mimeCol >= 0) {
                    cursor.getString(mimeCol) ?: if (isVideo) "video/*" else "image/*"
                } else {
                    if (isVideo) "video/*" else "image/*"
                }
                val duration = if (durationCol >= 0) cursor.getLong(durationCol) else 0L

                out.add(
                    PhotoItem(
                        id = id,
                        contentUri = uri,
                        displayName = name,
                        relativePath = relPath,
                        bucketName = bucket,
                        sizeBytes = size,
                        width = width,
                        height = height,
                        dateTakenMillis = dateTaken,
                        dateModifiedSeconds = dateModified,
                        mimeType = mime,
                        mediaType = mediaType,
                        durationMillis = duration
                    )
                )
            }
        }
    }

    /**
     * 为命中的重复组并发补充照片 EXIF 与视频容器的地点、设备与原始拍摄时间，并重新评估推荐保留项。
     */
    suspend fun enrichGroupsWithExif(
        groups: List<DuplicateGroup>,
        configForCluster: (String) -> RetentionPipelineConfig
    ): List<DuplicateGroup> = withContext(Dispatchers.IO) {
        val semaphore = Semaphore(6)
        coroutineScope {
            groups.map { group ->
                async {
                    ensureActive()
                    val enrichedItems = group.items.map { item ->
                        semaphore.withPermit {
                            ensureActive()
                            if (item.isVideo) readVideoMetadata(item) else readImageExifMetadata(item)
                        }
                    }
                    val config = configForCluster(group.folderClusterKey)
                    val decision = PhotoDedupeEngine.evaluateKeepDecision(
                        items = enrichedItems,
                        config = config,
                        isCompressedGroup = group.matchKind == DuplicateMatchKind.COMPRESSED_SAME_FRAME
                    )
                    group.copy(
                        items = decision.orderedItems,
                        recommendedKeepId = decision.keepId,
                        keepReasonBadges = decision.reasonBadges
                    )
                }
            }.awaitAll()
        }
    }

    /**
     * 为单张照片或视频补充真实 EXIF / 容器元数据（用于回收站校验比对相册保留副本）。
     */
    suspend fun enrichSingleItemMetadata(item: PhotoItem): PhotoItem = withContext(Dispatchers.IO) {
        if (item.isVideo) readVideoMetadata(item) else readImageExifMetadata(item)
    }

    private fun readImageExifMetadata(item: PhotoItem): PhotoItem {
        val baseUri = Uri.parse(item.contentUri)
        val originalUri = runCatching { MediaStore.setRequireOriginal(baseUri) }.getOrDefault(baseUri)
        val exif = openExifFast(originalUri) ?: openExifFast(baseUri) ?: return item

        return runCatching {
            val latLong = FloatArray(2)
            @Suppress("DEPRECATION")
            val hasGps = exif.getLatLong(latLong) &&
                !(latLong[0] == 0f && latLong[1] == 0f)

            val make = exif.getAttribute(ExifInterface.TAG_MAKE)?.trim().orEmpty()
            val model = exif.getAttribute(ExifInterface.TAG_MODEL)?.trim().orEmpty()
            val dateOriginal = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)?.trim()
                ?: exif.getAttribute(ExifInterface.TAG_DATETIME_DIGITIZED)?.trim()
            val subSecOriginal = exif.getAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL)?.trim()
                ?: exif.getAttribute(ExifInterface.TAG_SUBSEC_TIME_DIGITIZED)?.trim()

            val parsedExifMillis = PhotoNameAndTimeAnalyzer.parseExifDateTimeMillis(
                exifDateTime = dateOriginal,
                subSec = subSecOriginal
            )

            val cameraLabel = listOf(make, model)
                .filter { it.isNotEmpty() }
                .distinct()
                .joinToString(" ")
                .ifBlank { null }
            val hasCamera = cameraLabel != null || !dateOriginal.isNullOrEmpty()

            // 统计 13 项有价值的 EXIF 拍摄信息数量，优先识别相机原图（如 Canon/Sony/vivo）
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

            item.copy(
                hasLocation = hasGps,
                latitude = if (hasGps) latLong[0].toDouble() else null,
                longitude = if (hasGps) latLong[1].toDouble() else null,
                hasCameraExif = hasCamera,
                cameraModel = cameraLabel,
                exifDateTimeMillis = parsedExifMillis,
                exifTagCount = exifCount
            )
        }.getOrDefault(item)
    }

    /**
     * 读取视频容器（MP4/MOV）中的 ISO 6709 GPS 地点坐标、原始拍摄时间与时长。
     */
    private fun readVideoMetadata(item: PhotoItem): PhotoItem {
        val baseUri = Uri.parse(item.contentUri)
        val originalUri = runCatching { MediaStore.setRequireOriginal(baseUri) }.getOrDefault(baseUri)
        val retriever = MediaMetadataRetriever()
        return try {
            val opened = runCatching {
                retriever.setDataSource(context, originalUri)
                true
            }.getOrElse {
                runCatching {
                    retriever.setDataSource(context, baseUri)
                    true
                }.getOrDefault(false)
            }
            if (!opened) return item

            val locRaw = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION)
            val parsedLoc = parseIso6709Location(locRaw)
            val hasGps = parsedLoc != null && !(parsedLoc.first == 0.0 && parsedLoc.second == 0.0)

            val dateRaw = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)
            val parsedDate = parseVideoMetadataDate(dateRaw)

            val durRaw = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            val finalDuration = if (item.durationMillis > 0L) item.durationMillis else (durRaw ?: 0L)
            val bitrate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)
            val frameRate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)

            var metaCount = 0
            if (hasGps) metaCount += 2
            if (parsedDate != null) metaCount += 2
            if (!bitrate.isNullOrBlank()) metaCount++
            if (!frameRate.isNullOrBlank()) metaCount++
            if (!rotation.isNullOrBlank()) metaCount++

            item.copy(
                durationMillis = finalDuration,
                hasLocation = hasGps,
                latitude = if (hasGps) parsedLoc?.first else null,
                longitude = if (hasGps) parsedLoc?.second else null,
                exifDateTimeMillis = parsedDate,
                exifTagCount = metaCount
            )
        } catch (_: Throwable) {
            item
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun openExifFast(uri: Uri): ExifInterface? {
        return runCatching {
            contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                ExifInterface(pfd.fileDescriptor)
            }
        }.getOrNull()
    }

    /**
     * 解码归一化 48x48 YCbCr 采样网格（照片与视频关键帧均通过系统缩略图加速解码）。
     */
    private fun decodeFrameSample48(contentUri: String, isVideo: Boolean): PhotoFrameSample? {
        val uri = Uri.parse(contentUri)
        val rawBitmap = runCatching {
            contentResolver.loadThumbnail(uri, Size(96, 96), null)
        }.getOrNull() ?: if (isVideo) {
            extractVideoFrame(uri, maxDimensionPx = 96)
        } else {
            runCatching {
                val source = ImageDecoder.createSource(contentResolver, uri)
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

    private fun extractVideoFrame(uri: Uri, maxDimensionPx: Int): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            retriever.getScaledFrameAtTime(
                -1L,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                maxDimensionPx,
                maxDimensionPx
            ) ?: retriever.getFrameAtTime(-1L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * 加载带内存缓存的缩略图（照片与视频均适用，自动适配旋转方向）。
     */
    suspend fun loadThumbnail(contentUri: String, sizePx: Int = 360): Bitmap? =
        withContext(Dispatchers.IO) {
            val key = "$contentUri#$sizePx"
            thumbnailCache.get(key)?.let { return@withContext it }

            val signal = CancellationSignal()
            runCatching {
                val bitmap = contentResolver.loadThumbnail(
                    Uri.parse(contentUri),
                    Size(sizePx, sizePx),
                    signal
                )
                thumbnailCache.put(key, bitmap)
                bitmap
            }.getOrNull()
        }

    /**
     * 安全降采样加载高清大图预览（视频提取高清关键帧）。
     */
    suspend fun loadPreviewBitmap(
        contentUri: String,
        isVideo: Boolean = false,
        maxDimensionPx: Int = 1920
    ): Bitmap? = withContext(Dispatchers.IO) {
        val uri = Uri.parse(contentUri)
        if (isVideo) {
            return@withContext extractVideoFrame(uri, maxDimensionPx)
        }
        runCatching {
            val source = ImageDecoder.createSource(contentResolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                val longest = max(info.size.width, info.size.height)
                if (longest > maxDimensionPx) {
                    val scale = maxDimensionPx.toFloat() / longest.toFloat()
                    val targetW = (info.size.width * scale).toInt().coerceAtLeast(1)
                    val targetH = (info.size.height * scale).toInt().coerceAtLeast(1)
                    decoder.setTargetSize(targetW, targetH)
                }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }.getOrNull()
    }

    fun createTrashIntentSender(uris: List<Uri>): IntentSender {
        return MediaStore.createTrashRequest(contentResolver, uris, true).intentSender
    }

    fun createPermanentDeleteIntentSender(uris: List<Uri>): IntentSender {
        return MediaStore.createDeleteRequest(contentResolver, uris).intentSender
    }

    fun createWriteIntentSender(uris: List<Uri>): IntentSender {
        return MediaStore.createWriteRequest(contentResolver, uris).intentSender
    }

    /**
     * 将保留照片/视频的附件后缀安全重命名为精简原名；若同目录已存在同名文件则安全跳过。
     */
    suspend fun renamePhotosStripSuffix(targets: List<SuffixRenameTarget>): Int =
        withContext(Dispatchers.IO) {
            var renamedCount = 0
            for (target in targets) {
                val photo = target.photo
                val newName = target.targetDisplayName.trim()
                if (newName.isBlank() || newName == photo.displayName) continue
                if (hasFilenameCollisionInFolder(photo.relativePath, newName, excludeId = photo.id, isVideo = photo.isVideo)) {
                    continue
                }
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, newName)
                }
                val updated = runCatching {
                    contentResolver.update(Uri.parse(photo.contentUri), values, null, null)
                }.getOrDefault(0)
                if (updated > 0) {
                    renamedCount++
                }
            }
            renamedCount
        }

    private fun hasFilenameCollisionInFolder(
        relativePath: String,
        targetName: String,
        excludeId: Long,
        isVideo: Boolean
    ): Boolean {
        val collection = if (isVideo) {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }
        val projection = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME)
        val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.IS_TRASHED} = 0"
        val args = arrayOf(relativePath)
        return runCatching {
            contentResolver.query(collection, projection, selection, args, null)?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    if (id == excludeId) continue
                    val existing = cursor.getString(nameCol) ?: continue
                    if (existing.equals(targetName, ignoreCase = true)) {
                        return@use true
                    }
                }
                false
            } ?: false
        }.getOrDefault(true)
    }

    fun clearThumbnailCache() {
        thumbnailCache.evictAll()
    }

    companion object {
        private const val MAX_THUMBNAIL_CACHE_BYTES = 32 * 1024 * 1024
        private val ISO6709_REGEX = Regex("""([+-]\d+(?:\.\d+)?)([+-]\d+(?:\.\d+)?)""")

        fun parseIso6709Location(raw: String?): Pair<Double, Double>? {
            if (raw.isNullOrBlank()) return null
            val match = ISO6709_REGEX.find(raw.trim()) ?: return null
            val lat = match.groupValues[1].toDoubleOrNull() ?: return null
            val lon = match.groupValues[2].toDoubleOrNull() ?: return null
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
            return lat to lon
        }

        fun parseVideoMetadataDate(raw: String?): Long? {
            if (raw.isNullOrBlank()) return null
            val trimmed = raw.trim()
            val patterns = listOf(
                "yyyyMMdd'T'HHmmss.SSS'Z'",
                "yyyyMMdd'T'HHmmss'Z'",
                "yyyy-MM-dd'T'HH:mm:ss'Z'",
                "yyyy-MM-dd HH:mm:ss"
            )
            for (pattern in patterns) {
                val parsed = runCatching {
                    SimpleDateFormat(pattern, Locale.US).apply {
                        timeZone = TimeZone.getTimeZone("UTC")
                    }.parse(trimmed)?.time
                }.getOrNull()
                if (parsed != null && PhotoNameAndTimeAnalyzer.isPlausiblePhotoTimestamp(parsed)) {
                    return parsed
                }
            }
            return null
        }
    }
}
