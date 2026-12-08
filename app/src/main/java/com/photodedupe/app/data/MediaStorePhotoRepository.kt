package com.photodedupe.app.data

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.ExifInterface
import android.net.Uri
import android.os.CancellationSignal
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import com.photodedupe.app.engine.PhotoDedupeEngine
import com.photodedupe.app.engine.PhotoDedupeEngine.Companion.toHexString
import com.photodedupe.app.engine.PhotoStreamProvider
import com.photodedupe.app.model.DuplicateGroup
import com.photodedupe.app.model.KeepStrategy
import com.photodedupe.app.model.PhotoItem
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
import kotlin.math.max

/**
 * 封装 Android MediaStore 照片查询、缩略图/原图加载与系统安全删除请求。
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
    }

    /**
     * 查询设备内所有非回收站、非临时写入中的照片。
     */
    suspend fun queryAllPhotos(): List<PhotoItem> = withContext(Dispatchers.IO) {
        val result = ArrayList<PhotoItem>(1024)
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI

        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.WIDTH,
            MediaStore.MediaColumns.HEIGHT,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.MIME_TYPE
        )

        val selection = buildString {
            append("${MediaStore.MediaColumns.SIZE} > 0")
            append(" AND ${MediaStore.MediaColumns.IS_TRASHED} = 0")
            append(" AND ${MediaStore.MediaColumns.IS_PENDING} = 0")
        }

        val sortOrder = "${MediaStore.Images.Media.DATE_TAKEN} DESC, ${MediaStore.MediaColumns.DATE_MODIFIED} DESC"

        contentResolver.query(collection, projection, selection, null, sortOrder)?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val relPathCol = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
            val bucketCol = cursor.getColumnIndex(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            val widthCol = cursor.getColumnIndex(MediaStore.MediaColumns.WIDTH)
            val heightCol = cursor.getColumnIndex(MediaStore.MediaColumns.HEIGHT)
            val dateTakenCol = cursor.getColumnIndex(MediaStore.Images.Media.DATE_TAKEN)
            val dateModifiedCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
            val mimeCol = cursor.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)

            while (cursor.moveToNext()) {
                ensureActive()
                val id = cursor.getLong(idCol)
                val uri = ContentUris.withAppendedId(collection, id).toString()
                val name = cursor.getString(nameCol) ?: "image_$id"
                val relPath = if (relPathCol >= 0) cursor.getString(relPathCol) ?: "" else ""
                val bucket = if (bucketCol >= 0) cursor.getString(bucketCol) ?: "相册" else "相册"
                val size = cursor.getLong(sizeCol)
                val width = if (widthCol >= 0) cursor.getInt(widthCol) else 0
                val height = if (heightCol >= 0) cursor.getInt(heightCol) else 0
                val dateTaken = if (dateTakenCol >= 0) cursor.getLong(dateTakenCol) else 0L
                val dateModified = if (dateModifiedCol >= 0) cursor.getLong(dateModifiedCol) else 0L
                val mime = if (mimeCol >= 0) cursor.getString(mimeCol) ?: "image/*" else "image/*"

                result.add(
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
                        mimeType = mime
                    )
                )
            }
        }

        result
    }

    /**
     * 为命中的重复照片组并发补充 EXIF 地点与相机元数据，并重新计算推荐保留项。
     * 优先使用 FileDescriptor 随机定位读取 EXIF 头部，避免整文件流式读取导致卡顿。
     */
    suspend fun enrichGroupsWithExif(
        groups: List<DuplicateGroup>,
        keepStrategy: KeepStrategy
    ): List<DuplicateGroup> = withContext(Dispatchers.IO) {
        val semaphore = Semaphore(6)
        coroutineScope {
            groups.map { group ->
                async {
                    ensureActive()
                    val enrichedItems = group.items.map { item ->
                        semaphore.withPermit {
                            ensureActive()
                            readExifMetadata(item)
                        }
                    }
                    val sortedItems = PhotoDedupeEngine.sortGroupItems(enrichedItems)
                    val keepId = PhotoDedupeEngine.pickRecommendedKeepId(sortedItems, keepStrategy)
                    group.copy(
                        items = sortedItems,
                        recommendedKeepId = keepId
                    )
                }
            }.awaitAll()
        }
    }

    private fun readExifMetadata(item: PhotoItem): PhotoItem {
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
            val dateOriginal = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)?.trim().orEmpty()
            val cameraLabel = listOf(make, model)
                .filter { it.isNotEmpty() }
                .distinct()
                .joinToString(" ")
                .ifBlank { null }
            val hasCamera = cameraLabel != null || dateOriginal.isNotEmpty()

            item.copy(
                hasLocation = hasGps,
                latitude = if (hasGps) latLong[0].toDouble() else null,
                longitude = if (hasGps) latLong[1].toDouble() else null,
                hasCameraExif = hasCamera,
                cameraModel = cameraLabel
            )
        }.getOrDefault(item)
    }

    private fun openExifFast(uri: Uri): ExifInterface? {
        return runCatching {
            contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                ExifInterface(pfd.fileDescriptor)
            }
        }.getOrNull()
    }

    /**
     * 加载带内存缓存的缩略图（自动适配 EXIF 旋转）。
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
     * 安全降采样加载高清大图预览（防止 50MP/200MP 高像素照片引发 OOM）。
     */
    suspend fun loadPreviewBitmap(contentUri: String, maxDimensionPx: Int = 1920): Bitmap? =
        withContext(Dispatchers.IO) {
            runCatching {
                val source = ImageDecoder.createSource(contentResolver, Uri.parse(contentUri))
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

    /**
     * 创建系统“移入回收站”授权弹窗（Android 11+ / Android 16 推荐）。
     */
    fun createTrashIntentSender(uris: List<Uri>): IntentSender {
        return MediaStore.createTrashRequest(contentResolver, uris, true).intentSender
    }

    /**
     * 创建系统“永久删除”授权弹窗。
     */
    fun createPermanentDeleteIntentSender(uris: List<Uri>): IntentSender {
        return MediaStore.createDeleteRequest(contentResolver, uris).intentSender
    }

    fun clearThumbnailCache() {
        thumbnailCache.evictAll()
    }

    companion object {
        // 32 MiB 内存缩略图缓存
        private const val MAX_THUMBNAIL_CACHE_BYTES = 32 * 1024 * 1024
    }
}
