package com.photodedupe.app.model

import com.photodedupe.app.engine.AlbumTier
import com.photodedupe.app.engine.PhotoNameAndTimeAnalyzer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 媒体类型：照片或视频。
 */
enum class MediaType(val label: String) {
    PHOTO("照片"),
    VIDEO("视频")
}

/**
 * 手机图库中的单张照片或视频元数据。
 */
data class PhotoItem(
    val id: Long,
    val contentUri: String,
    val displayName: String,
    val relativePath: String,
    val bucketName: String,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val dateTakenMillis: Long,
    val dateModifiedSeconds: Long,
    val mimeType: String,
    val mediaType: MediaType = MediaType.PHOTO,
    val durationMillis: Long = 0L,
    val hasLocation: Boolean = false,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val hasCameraExif: Boolean = false,
    val cameraModel: String? = null,
    val exifDateTimeMillis: Long? = null,
    val exifTagCount: Int = 0
) {
    val isVideo: Boolean
        get() = mediaType == MediaType.VIDEO

    val fileExtensionLower: String
        get() = displayName.substringAfterLast('.', "").lowercase()

    val isHeifFormat: Boolean
        get() = !isVideo && (
            fileExtensionLower in HEIF_EXTENSIONS ||
                mimeType.contains("heic", ignoreCase = true) ||
                mimeType.contains("heif", ignoreCase = true) ||
                mimeType.contains("hevc", ignoreCase = true)
            )

    val isJpegFormat: Boolean
        get() = !isVideo && (
            fileExtensionLower in JPEG_EXTENSIONS ||
                mimeType.contains("jpeg", ignoreCase = true) ||
                mimeType.contains("jpg", ignoreCase = true)
            )

    val formatShortLabel: String?
        get() = when {
            isHeifFormat -> "HEIF"
            isJpegFormat -> "JPEG"
            else -> null
        }

    val durationText: String
        get() {
            if (!isVideo || durationMillis <= 0L) return ""
            val totalSeconds = (durationMillis / 1000L).coerceAtLeast(1L)
            val hours = totalSeconds / 3600L
            val minutes = (totalSeconds % 3600L) / 60L
            val seconds = totalSeconds % 60L
            return if (hours > 0L) {
                String.format("%d:%02d:%02d", hours, minutes, seconds)
            } else {
                String.format("%02d:%02d", minutes, seconds)
            }
        }
    /**
     * 优先使用 EXIF 原始拍摄时间，其次 MediaStore 拍摄时间，最后回退到文件修改时间（毫秒）。
     */
    val effectiveTimestampMillis: Long
        get() = when {
            exifDateTimeMillis != null && exifDateTimeMillis > 0L -> exifDateTimeMillis
            dateTakenMillis > 0L -> dateTakenMillis
            else -> dateModifiedSeconds * 1000L
        }

    val hasValidExifTimestamp: Boolean
        get() = exifDateTimeMillis != null && PhotoNameAndTimeAnalyzer.isPlausiblePhotoTimestamp(exifDateTimeMillis)

    val filenameTimestampMillis: Long?
        get() = PhotoNameAndTimeAnalyzer.extractFilenameTimestampMillis(displayName)

    /**
     * 归一化后的相册目录路径键（如 DCIM/Camera、Pictures/WeiXin）。
     */
    val normalizedFolder: String
        get() = PhotoNameAndTimeAnalyzer.normalizeFolderPath(relativePath, bucketName)

    /**
     * 精简友好的相册展示名（如“相机”“微信”“三亚旅行”）。
     */
    val simplifiedAlbumName: String
        get() = PhotoNameAndTimeAnalyzer.simplifyAlbumName(relativePath, bucketName)

    val albumTier: AlbumTier
        get() = PhotoNameAndTimeAnalyzer.classifyAlbumTier(relativePath, bucketName)

    val isCameraFolder: Boolean
        get() = albumTier == AlbumTier.CAMERA_ORIGINAL

    val pixelCount: Long
        get() = width.toLong() * height.toLong()

    val resolutionText: String
        get() = if (width > 0 && height > 0) "${width} × ${height}" else "未知分辨率"

    val namingTier: NamingTier
        get() = PhotoNameAndTimeAnalyzer.classifyFilename(displayName)

    val isCopySuffixedName: Boolean
        get() = PhotoNameAndTimeAnalyzer.hasCopySuffix(displayName)

    val strippedDisplayName: String
        get() = PhotoNameAndTimeAnalyzer.stripCopySuffix(displayName)

    companion object {
        private val HEIF_EXTENSIONS = setOf("heic", "heif", "hif", "hevc")
        private val JPEG_EXTENSIONS = setOf("jpg", "jpeg")
    }
}

/**
 * 照片文件名的四级保留权重。
 */
enum class NamingTier(val rank: Int, val badgeLabel: String?) {
    USER_RENAMED_CLEAN(4, "手动命名"),
    USER_RENAMED_SUFFIXED(3, "手动命名·带后缀"),
    CLEAN_ORIGINAL(2, null),
    SUFFIXED_COPY(1, "附件后缀")
}

/**
 * 重复照片组的匹配来源类型。
 */
enum class DuplicateMatchKind(val label: String) {
    EXACT_FILE("完全相同"),
    SAME_PIXELS_DIFF_META("同画质·元数据不同"),
    COMPRESSED_SAME_FRAME("原图与压缩图")
}

/**
 * 重复照片组（可能来自字节完全相同、同画质元数据不同，或防连拍压缩同源图）。
 */
data class DuplicateGroup(
    val groupId: String,
    val matchKind: DuplicateMatchKind = DuplicateMatchKind.EXACT_FILE,
    val items: List<PhotoItem>,
    val recommendedKeepId: Long,
    val keepReasonBadges: List<String> = emptyList()
) {
    val isVideoGroup: Boolean
        get() = items.any { it.isVideo }

    /** 兼容旧调用的标识别名。 */
    val sha256: String
        get() = groupId

    val fileSizeBytes: Long
        get() = items.maxOfOrNull { it.sizeBytes } ?: 0L

    val duplicateCount: Int
        get() = (items.size - 1).coerceAtLeast(0)

    val totalBytes: Long
        get() = items.sumOf { it.sizeBytes }

    val reclaimableBytes: Long
        get() {
            val keptSize = items.firstOrNull { it.id == recommendedKeepId }?.sizeBytes
                ?: items.maxOfOrNull { it.sizeBytes }
                ?: 0L
            return (totalBytes - keptSize).coerceAtLeast(0L)
        }

    val shortHash: String
        get() = groupId.substringAfter(':').take(12).uppercase()

    /**
     * 本组重复照片涉及的去重后相册目录路径列表。
     */
    val distinctFolders: List<String>
        get() = items.map { it.normalizedFolder }.distinct().sorted()

    /**
     * 本组各相册路径对应的精简名称映射。
     */
    val folderDisplayNames: Map<String, String>
        get() = items.associate { it.normalizedFolder to it.simplifiedAlbumName }

    /**
     * 按目录组合生成的稳定大组键：区分“同相册内重复”与“跨相册重复”。
     */
    val folderClusterKey: String
        get() {
            val folders = distinctFolders
            return if (folders.size <= 1) {
                "SAME::${folders.firstOrNull().orEmpty()}"
            } else {
                "CROSS::${folders.joinToString("|")}"
            }
        }

    /**
     * 精简清爽的相册组合标题（如“相机 ↔ 三亚旅行”或“下载 · 同相册内”）。
     */
    val folderClusterTitle: String
        get() {
            val folders = distinctFolders
            val names = folderDisplayNames
            return if (folders.size <= 1) {
                val single = folders.firstOrNull()?.let { names[it] ?: it } ?: "相册"
                "$single · 同相册内重复"
            } else {
                folders.joinToString("  ↔  ") { path -> names[path] ?: path }
            }
        }

    val hasLocationVariance: Boolean
        get() = items.any { it.hasLocation } && items.any { !it.hasLocation }

    val hasExifVariance: Boolean
        get() {
            if (items.size <= 1) return false
            val maxExif = items.maxOf { it.exifTagCount }
            val minExif = items.minOf { it.exifTagCount }
            return maxExif > 0 && maxExif > minExif
        }

    val hasFormatVariance: Boolean
        get() = items.any { it.isHeifFormat } && items.any { it.isJpegFormat }

    val hasResolutionVariance: Boolean
        get() {
            val maxPx = items.maxOfOrNull { it.pixelCount } ?: 0L
            val minPx = items.minOfOrNull { it.pixelCount } ?: 0L
            if (maxPx > 0L && minPx > 0L && maxPx > minPx * 1.05) return true
            val maxSz = items.maxOfOrNull { it.sizeBytes } ?: 0L
            val minSz = items.minOfOrNull { it.sizeBytes } ?: 0L
            return maxSz > 0L && minSz > 0L && (maxSz - minSz).toDouble() / maxSz.toDouble() > 0.15
        }

    val hasTimeVariance: Boolean
        get() {
            if (items.size <= 1) return false
            val hasExifDiff = items.any { it.hasValidExifTimestamp } && items.any { !it.hasValidExifTimestamp }
            if (hasExifDiff) return true
            val times = items.map { it.effectiveTimestampMillis }.filter { it > 0L }
            if (times.size <= 1) return false
            val maxT = times.max()
            val minT = times.min()
            return abs(maxT - minT) > 60_000L
        }

    fun isHighestQualityInGroup(photo: PhotoItem): Boolean {
        val maxPx = items.maxOfOrNull { it.pixelCount } ?: 0L
        if (maxPx <= 0L) return true
        return photo.pixelCount >= (maxPx * 0.96).toLong()
    }
}

/**
 * 四个核心保留维度。
 */
enum class RetentionDimensionType(
    val title: String,
    val shortTitle: String,
    val description: String
) {
    LOCATION(
        title = "地点信息",
        shortTitle = "地点",
        description = "优先保留包含 GPS 拍摄地点的照片"
    ),
    EXIF_RICHNESS(
        title = "EXIF 拍摄信息",
        shortTitle = "EXIF信息",
        description = "优先保留相机机型与 EXIF 参数最完整、存储体积更大的原图"
    ),
    ALBUM(
        title = "相册位置",
        shortTitle = "相册",
        description = "按本组指定的优先相册位置保留"
    ),
    TIMESTAMP(
        title = "时间信息",
        shortTitle = "时间",
        description = "原始拍摄时间优先，可切换口径应对系统改错时间"
    ),
    NAMING(
        title = "照片命名",
        shortTitle = "命名",
        description = "优先保留手动改名与精简原名，淘汰附件后缀"
    )
}

/**
 * 照片时间比较口径（可由用户按分组或全局自由切换）。
 */
enum class TimePreferenceMode(
    val label: String,
    val shortLabel: String,
    val subtitle: String
) {
    EXIF_ORIGINAL_FIRST(
        label = "原始拍摄时间优先",
        shortLabel = "原始时间",
        subtitle = "优先保留含 EXIF 原始拍摄时间的照片，同有时取更早"
    ),
    FILENAME_MATCH_FIRST(
        label = "与文件名日期吻合优先",
        shortLabel = "吻合名日期",
        subtitle = "防止换机或同步把拍摄时间错改成近期日期"
    ),
    EARLIEST(
        label = "最早有效时间优先",
        shortLabel = "最早时间",
        subtitle = "保留有效时间最早的一张（自动避开 1970 异常时间）"
    ),
    LATEST(
        label = "最新有效时间优先",
        shortLabel = "最新时间",
        subtitle = "适用于旧副本时间被系统错误重置过早的场景"
    )
}

data class RetentionDimensionRule(
    val type: RetentionDimensionType,
    val enabled: Boolean = true
)

/**
 * 可独立应用于“单个相册组合大组”或“全局批量套用”的 4 维严格优先级保留配置。
 */
data class RetentionPipelineConfig(
    val rules: List<RetentionDimensionRule> = defaultRules(),
    val preferredAlbums: List<String> = emptyList(),
    val preferCuratedAlbumByDefault: Boolean = true,
    val stripSuffixOnKeptPhoto: Boolean = true,
    val timeMode: TimePreferenceMode = TimePreferenceMode.FILENAME_MATCH_FIRST,
    val protectHighResolutionOriginal: Boolean = true
) {
    fun moveRuleUp(type: RetentionDimensionType): RetentionPipelineConfig {
        val idx = rules.indexOfFirst { it.type == type }
        if (idx <= 0) return this
        val mutable = rules.toMutableList()
        val item = mutable.removeAt(idx)
        mutable.add(idx - 1, item)
        return copy(rules = mutable)
    }

    fun moveRuleDown(type: RetentionDimensionType): RetentionPipelineConfig {
        val idx = rules.indexOfFirst { it.type == type }
        if (idx < 0 || idx >= rules.lastIndex) return this
        val mutable = rules.toMutableList()
        val item = mutable.removeAt(idx)
        mutable.add(idx + 1, item)
        return copy(rules = mutable)
    }

    fun toggleRuleEnabled(type: RetentionDimensionType, enabled: Boolean): RetentionPipelineConfig {
        return copy(
            rules = rules.map { if (it.type == type) it.copy(enabled = enabled) else it }
        )
    }

    fun togglePreferredAlbum(folderPath: String): RetentionPipelineConfig {
        val updated = if (preferredAlbums.any { it.equals(folderPath, ignoreCase = true) }) {
            preferredAlbums.filterNot { it.equals(folderPath, ignoreCase = true) }
        } else {
            preferredAlbums + folderPath
        }
        return copy(preferredAlbums = updated)
    }

    fun summaryText(folderDisplayMap: Map<String, String> = emptyMap()): String {
        val enabledParts = rules.filter { it.enabled }.map { rule ->
            when (rule.type) {
                RetentionDimensionType.LOCATION -> "地点"
                RetentionDimensionType.EXIF_RICHNESS -> "EXIF信息"
                RetentionDimensionType.ALBUM -> {
                    if (preferredAlbums.isNotEmpty()) {
                        val firstLabel = preferredAlbums.first().let { folderDisplayMap[it] ?: it.substringAfterLast('/') }
                        if (preferredAlbums.size == 1) "相册($firstLabel)"
                        else "相册($firstLabel 等${preferredAlbums.size}个)"
                    } else {
                        "相册"
                    }
                }
                RetentionDimensionType.NAMING -> if (stripSuffixOnKeptPhoto) "命名(去后缀)" else "命名"
                RetentionDimensionType.TIMESTAMP -> timeMode.shortLabel
            }
        }
        if (enabledParts.isEmpty()) return "默认保留"
        return enabledParts.joinToString(" › ")
    }

    companion object {
        fun defaultRules(): List<RetentionDimensionRule> = listOf(
            RetentionDimensionRule(RetentionDimensionType.LOCATION, enabled = true),
            RetentionDimensionRule(RetentionDimensionType.EXIF_RICHNESS, enabled = true),
            RetentionDimensionRule(RetentionDimensionType.ALBUM, enabled = true),
            RetentionDimensionRule(RetentionDimensionType.TIMESTAMP, enabled = true),
            RetentionDimensionRule(RetentionDimensionType.NAMING, enabled = true)
        )
    }
}

/**
 * 按相册目录组合归类后的重复照片大组。
 */
data class FolderClusterSection(
    val clusterKey: String,
    val title: String,
    val distinctFolders: List<String>,
    val folderDisplayNames: Map<String, String>,
    val groups: List<DuplicateGroup>,
    val appliedConfig: RetentionPipelineConfig? = null
) {
    val isCrossFolder: Boolean
        get() = distinctFolders.size > 1

    val hasCompressedGroups: Boolean
        get() = groups.any { it.matchKind == DuplicateMatchKind.COMPRESSED_SAME_FRAME }

    val totalExtraDuplicateCount: Int
        get() = groups.sumOf { it.duplicateCount }

    val totalReclaimableBytes: Long
        get() = groups.sumOf { it.reclaimableBytes }

    val appliedRuleSummary: String?
        get() = appliedConfig?.summaryText(folderDisplayNames)
}

enum class GroupSortOrder(val label: String) {
    RECLAIMABLE_DESC("按可释放空间降序"),
    COUNT_DESC("按重复张数降序"),
    FILE_SIZE_DESC("按单张体积降序")
}

enum class ScanPhase {
    IDLE,
    QUERYING_MEDIASTORE,
    GROUPING_BY_SIZE,
    HASHING_CANDIDATES,
    ANALYZING_SIMILAR_FRAMES,
    COMPLETED,
    CANCELLED
}

data class ScanProgress(
    val phase: ScanPhase = ScanPhase.IDLE,
    val totalPhotosInLibrary: Int = 0,
    val candidateCount: Int = 0,
    val hashedCount: Int = 0,
    val visualAnalyzedCount: Int = 0,
    val visualTotalCount: Int = 0,
    val duplicateGroupCount: Int = 0,
    val reclaimableBytes: Long = 0L
) {
    val isScanning: Boolean
        get() = phase == ScanPhase.QUERYING_MEDIASTORE ||
            phase == ScanPhase.GROUPING_BY_SIZE ||
            phase == ScanPhase.HASHING_CANDIDATES ||
            phase == ScanPhase.ANALYZING_SIMILAR_FRAMES

    val fraction: Float
        get() = when (phase) {
            ScanPhase.IDLE -> 0f
            ScanPhase.QUERYING_MEDIASTORE -> 0.05f
            ScanPhase.GROUPING_BY_SIZE -> 0.12f
            ScanPhase.HASHING_CANDIDATES -> {
                if (candidateCount <= 0) 0.35f
                else 0.12f + 0.38f * (hashedCount.toFloat() / candidateCount.toFloat()).coerceIn(0f, 1f)
            }
            ScanPhase.ANALYZING_SIMILAR_FRAMES -> {
                if (visualTotalCount <= 0) 0.75f
                else 0.50f + 0.48f * (visualAnalyzedCount.toFloat() / visualTotalCount.toFloat()).coerceIn(0f, 1f)
            }
            ScanPhase.COMPLETED -> 1f
            ScanPhase.CANCELLED -> 0f
        }
}
