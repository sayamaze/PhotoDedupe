package com.photodedupe.app.model

/**
 * 手机图库中的单张照片元数据。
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
    val hasLocation: Boolean = false,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val hasCameraExif: Boolean = false,
    val cameraModel: String? = null
) {
    /**
     * 优先使用拍摄时间，缺失时回退到文件修改时间（毫秒）。
     */
    val effectiveTimestampMillis: Long
        get() = if (dateTakenMillis > 0L) dateTakenMillis else dateModifiedSeconds * 1000L

    /**
     * 归一化后的相册目录路径（如 DCIM/Camera、Pictures/WeiXin）。
     */
    val normalizedFolder: String
        get() = relativePath.replace('\\', '/').trim('/').ifBlank {
            bucketName.ifBlank { "相册" }
        }

    /**
     * 是否位于相机默认原图目录。
     */
    val isCameraFolder: Boolean
        get() {
            val normalized = normalizedFolder
            return normalized.equals("DCIM/Camera", ignoreCase = true) ||
                normalized.startsWith("DCIM/Camera/", ignoreCase = true)
        }

    val resolutionText: String
        get() = if (width > 0 && height > 0) "${width} × ${height}" else "未知分辨率"

    /**
     * 判断文件名是否为带序号/副本后缀的附件名（如 photo (1).jpg、IMG_xxx_1.jpg、photo-副本.jpg）。
     * 正常日期时间命名（如 IMG_20261124_162623.jpg 的 6 位时分秒）不会被误判。
     */
    val isCopySuffixedName: Boolean
        get() {
            val baseName = displayName.substringBeforeLast('.').trim()
            if (baseName.isEmpty()) return false
            return PAREN_NUMBER_SUFFIX.containsMatchIn(baseName) ||
                COPY_WORD_SUFFIX.containsMatchIn(baseName) ||
                (baseName.length >= 6 && SHORT_INDEX_SUFFIX.containsMatchIn(baseName))
        }

    companion object {
        private val PAREN_NUMBER_SUFFIX = Regex("""\s*[(（]\d{1,3}[)）]$""")
        private val COPY_WORD_SUFFIX = Regex("""(?i)(?:[\s_\-]+(?:copy|副本)\s*\d*)$""")
        private val SHORT_INDEX_SUFFIX = Regex("""[_\-]\d{1,2}$""")
    }
}

/**
 * 内容 100% 相同（SHA-256 完全一致）的一组重复照片。
 */
data class DuplicateGroup(
    val sha256: String,
    val fileSizeBytes: Long,
    val items: List<PhotoItem>,
    val recommendedKeepId: Long
) {
    val duplicateCount: Int
        get() = (items.size - 1).coerceAtLeast(0)

    val reclaimableBytes: Long
        get() = fileSizeBytes * duplicateCount

    val totalBytes: Long
        get() = fileSizeBytes * items.size

    val shortHash: String
        get() = sha256.take(12).uppercase()

    /**
     * 本组重复照片涉及的去重后相册目录列表（按字母排序，便于归类）。
     */
    val distinctFolders: List<String>
        get() = items.map { it.normalizedFolder }.distinct().sorted()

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

    val folderClusterTitle: String
        get() {
            val folders = distinctFolders
            return if (folders.size <= 1) {
                "同相册重复 · ${folders.firstOrNull() ?: "相册"}"
            } else {
                folders.joinToString("  ↔  ")
            }
        }
}

/**
 * 针对单个“目录组合大组”的自定义保留规则。
 */
sealed class ClusterRetentionRule {
    data class PreferFolder(val folderPath: String) : ClusterRetentionRule()
    data object SmartDefault : ClusterRetentionRule()
    data object OriginalFilename : ClusterRetentionRule()
    data object Earliest : ClusterRetentionRule()
    data object Latest : ClusterRetentionRule()

    fun displayLabel(): String = when (this) {
        is PreferFolder -> "保留「$folderPath」"
        SmartDefault -> "智能优先（地点 > 整理相册 > 原名）"
        OriginalFilename -> "保留原文件名（清理带序号副本）"
        Earliest -> "保留最早拍摄/保存"
        Latest -> "保留最新保存"
    }
}

/**
 * 按相册目录组合归类后的重复照片大组。
 */
data class FolderClusterSection(
    val clusterKey: String,
    val title: String,
    val distinctFolders: List<String>,
    val groups: List<DuplicateGroup>,
    val appliedRuleLabel: String? = null
) {
    val isCrossFolder: Boolean
        get() = distinctFolders.size > 1

    val totalExtraDuplicateCount: Int
        get() = groups.sumOf { it.duplicateCount }

    val totalReclaimableBytes: Long
        get() = groups.sumOf { it.reclaimableBytes }
}

/**
 * 自动保留策略：每组始终至少保留 1 张。
 */
enum class KeepStrategy(val label: String, val description: String) {
    CAMERA_FIRST(
        label = "智能优先（地点 > 整理相册 > 原名）",
        description = "绝对优先保留含地点信息照片；其次保留非相机（Camera）的已整理相册；再优先保留无数字序号后缀的原文件名"
    ),
    EARLIEST(
        label = "地点优先 + 最早拍摄/保存",
        description = "绝对优先保留含地点信息照片，其次保留时间最早的一张"
    ),
    LATEST(
        label = "地点优先 + 最新保存",
        description = "绝对优先保留含地点信息照片，其次保留最新修改或保存的一张"
    )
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
    COMPLETED,
    CANCELLED
}

data class ScanProgress(
    val phase: ScanPhase = ScanPhase.IDLE,
    val totalPhotosInLibrary: Int = 0,
    val candidateCount: Int = 0,
    val hashedCount: Int = 0,
    val duplicateGroupCount: Int = 0,
    val reclaimableBytes: Long = 0L
) {
    val isScanning: Boolean
        get() = phase == ScanPhase.QUERYING_MEDIASTORE ||
            phase == ScanPhase.GROUPING_BY_SIZE ||
            phase == ScanPhase.HASHING_CANDIDATES

    val fraction: Float
        get() = when (phase) {
            ScanPhase.IDLE -> 0f
            ScanPhase.QUERYING_MEDIASTORE -> 0.05f
            ScanPhase.GROUPING_BY_SIZE -> 0.12f
            ScanPhase.HASHING_CANDIDATES -> {
                if (candidateCount <= 0) 0.15f
                else 0.15f + 0.85f * (hashedCount.toFloat() / candidateCount.toFloat()).coerceIn(0f, 1f)
            }
            ScanPhase.COMPLETED -> 1f
            ScanPhase.CANCELLED -> 0f
        }
}
