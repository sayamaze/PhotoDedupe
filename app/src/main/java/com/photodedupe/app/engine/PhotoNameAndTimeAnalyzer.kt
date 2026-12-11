package com.photodedupe.app.engine

import com.photodedupe.app.model.NamingTier
import java.util.Calendar
import java.util.Locale

enum class AlbumTier(val rank: Int) {
    CURATED_CUSTOM(2),
    CAMERA_ORIGINAL(1),
    TEMP_OR_SOCIAL(0)
}

/**
 * 负责精简相册名、识别用户手动重命名（如“时间+中文地点/事件”）、
 * 剥离附件/副本后缀，以及解析 EXIF/文件名多源拍摄时间。
 */
object PhotoNameAndTimeAnalyzer {

    // 1995-01-01 00:00:00 UTC：用于过滤 1970/1980 等被系统损坏的异常时间戳
    private const val MIN_PLAUSIBLE_TIMESTAMP_MILLIS = 788_918_400_000L
    private const val TWO_DAYS_MILLIS = 2L * 24 * 60 * 60 * 1000L

    private val PAREN_NUMBER_SUFFIX = Regex("""\s*[(（]\d{1,3}[)）]$""")
    private val BRACKET_NUMBER_SUFFIX = Regex("""\s*\[\d{1,3}]$""")
    private val COPY_WORD_SUFFIX = Regex("""(?i)(?:[\s_\-·]+(?:copy|副本|拷贝)\s*(?:[(（]?\d{0,3}[)）]?)?)$""")
    private val TILDE_INDEX_SUFFIX = Regex("""~\d{1,3}$""")
    private val SHORT_INDEX_SUFFIX = Regex("""[_\-]\d{1,2}$""")
    private val TRAILING_DATE_PATTERN = Regex("""(?:19|20)\d{2}[_\-.]\d{1,2}[_\-.]\d{1,2}$""")

    private val MACHINE_CAMERA_PREFIX = Regex(
        """^(?:IMG|VID|DSC|DSCN|DSCF|PXL|MVIMG|PANO|BURST|PIC|PHOTO|IMAGE|CAM|RAW|DNG|HDR|NIGHT|PORTRAIT|DCIM|C360|B612|MTXX|MEITU|SNOW|ULIKE|SODA|XINGTU)[_\-\s]?\d.*$""",
        RegexOption.IGNORE_CASE
    )
    private val MACHINE_SCREENSHOT_PREFIX = Regex(
        """^(?:Screenshot|Screenrecorder|Screen_recording|Screenshots|截图|截屏|录屏|屏幕截图)[_\-\s\d\-.a-zA-Z]*$""",
        RegexOption.IGNORE_CASE
    )
    private val MACHINE_CHINESE_APP_PREFIX = Regex(
        """^(?:微信图片|微信编辑|企业微信|微信视频|QQ图片|TIM图片|钉钉图片|小红书|知乎|微博图片|抖音|快手|淘宝|京东|美图秀秀|醒图|轻颜|黄油相机)[_\-\s]?(?:[\d_\-.a-zA-Z]*)$"""
    )
    private val MACHINE_EXPORT_PREFIX = Regex(
        """^(?:mmexport|wx_camera|micromsg|cache|temp|tmp|download|received|retouch|beauty|edited|export)[_\-.]?[\w\-]*$""",
        RegexOption.IGNORE_CASE
    )
    private val PURE_DIGITS_AND_SEPARATORS = Regex("""^[\d_\-.\s:]+$""")
    private val HEX_OR_UUID = Regex("""^[0-9a-fA-F_\-]{16,}$""")
    private val HAS_CJK = Regex("""[\u4e00-\u9fff]""")
    private val HAS_CUSTOM_LATIN_WORD = Regex("""[A-Za-z]{3,}""")

    private val DATE_TIME_REGEX = Regex(
        """(?<!\d)(19\d{2}|20\d{2})[-_.]?(\d{2})[-_.]?(\d{2})[_\-\sT](\d{2})[:._\-]?(\d{2})[:._\-]?(\d{2})(?!\d)"""
    )
    private val CJK_DATE_REGEX = Regex(
        """(19\d{2}|20\d{2})年(\d{1,2})月(\d{1,2})[日号]?"""
    )
    private val DATE_ONLY_REGEX = Regex(
        """(?<!\d)(19\d{2}|20\d{2})[-_.]?(\d{2})[-_.]?(\d{2})(?!\d)"""
    )
    private val EPOCH_MILLIS_REGEX = Regex("""(?<!\d)(1\d{12})(?!\d)""")
    private val EXIF_DATE_REGEX = Regex(
        """(\d{4})[:\-](\d{2})[:\-](\d{2})\s+(\d{2}):(\d{2}):(\d{2})"""
    )

    private val TEMP_FOLDER_KEYWORDS = setOf(
        "weixin", "wechat", "screenshots", "screenshot", "download", "downloads",
        "qq", "qq_images", "weibo", "cache", "temp", "tmp", "telegram", "dingtalk",
        "screenrecorder", "thumbnails"
    )

    /**
     * 将冗长的存储路径（如 DCIM/Camera、Pictures/WeiXin）精简为清爽可读的相册名。
     */
    fun simplifyAlbumName(relativePath: String, bucketName: String): String {
        val normalized = relativePath.replace('\\', '/').trim('/')
        val lower = normalized.lowercase(Locale.ROOT)
        val leaf = normalized.substringAfterLast('/', "").ifBlank { bucketName.trim() }
        val leafLower = leaf.lowercase(Locale.ROOT)

        return when {
            lower == "dcim/camera" || lower.startsWith("dcim/camera/") -> "相机"
            leafLower == "weixin" || leafLower == "wechat" || lower.contains("/weixin") -> "微信"
            leafLower == "screenshots" || leafLower == "screenshot" -> "截图"
            leafLower == "download" || leafLower == "downloads" -> "下载"
            leafLower == "qq" || leafLower == "qq_images" || lower.contains("/qq_images") -> "QQ"
            leafLower == "screenrecorder" -> "录屏"
            leafLower == "weibo" -> "微博"
            leafLower == "red" || leaf == "小红书" -> "小红书"
            leafLower == "restored" -> "已恢复"
            leaf.isNotBlank() -> leaf
            else -> "相册"
        }
    }

    /**
     * 归一化相册路径键（区分不同相册目录）。
     */
    fun normalizeFolderPath(relativePath: String, bucketName: String): String {
        return relativePath.replace('\\', '/').trim('/').ifBlank {
            bucketName.trim().ifBlank { "相册" }
        }
    }

    /**
     * 全局默认相册层级：自定义整理相册 > 相机原图 > 社交/下载/截图临时目录。
     */
    fun classifyAlbumTier(relativePath: String, bucketName: String): AlbumTier {
        val normalized = normalizeFolderPath(relativePath, bucketName)
        val lower = normalized.lowercase(Locale.ROOT)
        if (lower == "dcim/camera" || lower.startsWith("dcim/camera/")) {
            return AlbumTier.CAMERA_ORIGINAL
        }
        val leafLower = normalized.substringAfterLast('/').lowercase(Locale.ROOT)
        if (leafLower in TEMP_FOLDER_KEYWORDS ||
            lower.contains("/weixin") ||
            lower.contains("/wechat") ||
            lower.contains("/screenshots")
        ) {
            return AlbumTier.TEMP_OR_SOCIAL
        }
        return AlbumTier.CURATED_CUSTOM
    }

    /**
     * 剥离文件名中的附件/重复下载产生的冗余后缀（如 (1)、（2）、- 副本、_copy、~2、_1）。
     * 会保护标准日期格式（如 2025-05-01.jpg），避免误删日期中的日字段。
     */
    fun stripCopySuffix(displayName: String): String {
        val trimmed = displayName.trim()
        if (trimmed.isEmpty()) return displayName

        val dotIndex = trimmed.lastIndexOf('.')
        val hasValidExt = dotIndex > 0 && (trimmed.length - dotIndex - 1) in 1..6
        val ext = if (hasValidExt) trimmed.substring(dotIndex) else ""
        var stem = if (hasValidExt) trimmed.substring(0, dotIndex).trimEnd() else trimmed

        repeat(4) {
            val before = stem
            stem = when {
                PAREN_NUMBER_SUFFIX.containsMatchIn(stem) ->
                    PAREN_NUMBER_SUFFIX.replace(stem, "").trimEnd()

                BRACKET_NUMBER_SUFFIX.containsMatchIn(stem) ->
                    BRACKET_NUMBER_SUFFIX.replace(stem, "").trimEnd()

                COPY_WORD_SUFFIX.containsMatchIn(stem) ->
                    COPY_WORD_SUFFIX.replace(stem, "").trimEnd()

                TILDE_INDEX_SUFFIX.containsMatchIn(stem) ->
                    TILDE_INDEX_SUFFIX.replace(stem, "").trimEnd()

                SHORT_INDEX_SUFFIX.containsMatchIn(stem) &&
                    !TRAILING_DATE_PATTERN.containsMatchIn(stem) -> {
                    val candidate = SHORT_INDEX_SUFFIX.replace(stem, "").trimEnd()
                    if (candidate.length >= 5) candidate else stem
                }

                else -> stem
            }
            if (stem == before || stem.isEmpty()) return@repeat
        }

        if (stem.isBlank()) return trimmed
        return stem + ext
    }

    fun hasCopySuffix(displayName: String): Boolean {
        return stripCopySuffix(displayName) != displayName.trim()
    }

    /**
     * 对文件名进行四级保留权重分类：
     * 手动重命名（精简） > 手动重命名（带后缀） > 系统精简原名 > 带附件后缀的系统名。
     */
    fun classifyFilename(displayName: String): NamingTier {
        val hasSuffix = hasCopySuffix(displayName)
        val cleaned = stripCopySuffix(displayName)
        val dotIndex = cleaned.lastIndexOf('.')
        val cleanStem = if (dotIndex > 0 && (cleaned.length - dotIndex - 1) in 1..6) {
            cleaned.substring(0, dotIndex).trim()
        } else {
            cleaned.trim()
        }

        val isManual = isUserSemanticName(cleanStem)
        return when {
            isManual && !hasSuffix -> NamingTier.USER_RENAMED_CLEAN
            isManual && hasSuffix -> NamingTier.USER_RENAMED_SUFFIXED
            !isManual && !hasSuffix -> NamingTier.CLEAN_ORIGINAL
            else -> NamingTier.SUFFIXED_COPY
        }
    }

    /**
     * 判断去后缀后的文件名主干是否属于用户手动重命名
     * （特别适配“时间 + 中文地点/事件”，如 20250501三亚旅行、2024-10-02 西湖聚餐）。
     */
    fun isUserSemanticName(cleanStem: String): Boolean {
        if (cleanStem.isBlank()) return false
        if (MACHINE_CAMERA_PREFIX.matches(cleanStem)) return false
        if (MACHINE_SCREENSHOT_PREFIX.matches(cleanStem)) return false
        if (MACHINE_CHINESE_APP_PREFIX.matches(cleanStem)) return false
        if (MACHINE_EXPORT_PREFIX.matches(cleanStem)) return false
        if (PURE_DIGITS_AND_SEPARATORS.matches(cleanStem)) return false
        if (HEX_OR_UUID.matches(cleanStem)) return false

        // 包含中文且不属于系统/App自动前缀，优先判定为用户手动语义命名
        if (HAS_CJK.containsMatchIn(cleanStem)) return true

        // 自定义英文事件名（如 Tokyo_Trip_2025）
        return HAS_CUSTOM_LATIN_WORD.containsMatchIn(cleanStem)
    }

    /**
     * 从文件名中提取内嵌日期时间（毫秒），支持：
     * - 相机格式：IMG_20250501_143022.jpg
     * - 用户手动改名：20250501三亚旅行.jpg、2024-10-02 西湖.jpg、2025年5月1日聚餐.jpg
     * - 微信导出时间戳：mmexport1714545022000.jpg
     */
    fun extractFilenameTimestampMillis(
        displayName: String,
        nowMillis: Long = System.currentTimeMillis()
    ): Long? {
        val cleaned = stripCopySuffix(displayName)
        val stem = cleaned.substringBeforeLast('.')

        DATE_TIME_REGEX.find(stem)?.let { match ->
            val year = match.groupValues[1].toInt()
            val month = match.groupValues[2].toInt()
            val day = match.groupValues[3].toInt()
            val hour = match.groupValues[4].toInt()
            val minute = match.groupValues[5].toInt()
            val second = match.groupValues[6].toInt()
            buildCalendarMillis(year, month, day, hour, minute, second)?.let { ms ->
                if (isPlausiblePhotoTimestamp(ms, nowMillis)) return ms
            }
        }

        CJK_DATE_REGEX.find(stem)?.let { match ->
            val year = match.groupValues[1].toInt()
            val month = match.groupValues[2].toInt()
            val day = match.groupValues[3].toInt()
            buildCalendarMillis(year, month, day, 12, 0, 0)?.let { ms ->
                if (isPlausiblePhotoTimestamp(ms, nowMillis)) return ms
            }
        }

        DATE_ONLY_REGEX.find(stem)?.let { match ->
            val year = match.groupValues[1].toInt()
            val month = match.groupValues[2].toInt()
            val day = match.groupValues[3].toInt()
            buildCalendarMillis(year, month, day, 12, 0, 0)?.let { ms ->
                if (isPlausiblePhotoTimestamp(ms, nowMillis)) return ms
            }
        }

        EPOCH_MILLIS_REGEX.find(stem)?.let { match ->
            val ms = match.groupValues[1].toLongOrNull()
            if (ms != null && isPlausiblePhotoTimestamp(ms, nowMillis)) {
                return ms
            }
        }

        return null
    }

    /**
     * 解析 EXIF DateTimeOriginal（及可选亚秒 SubSecTimeOriginal）为毫秒时间戳。
     */
    fun parseExifDateTimeMillis(
        exifDateTime: String?,
        subSec: String? = null,
        nowMillis: Long = System.currentTimeMillis()
    ): Long? {
        if (exifDateTime.isNullOrBlank()) return null
        val match = EXIF_DATE_REGEX.find(exifDateTime.trim()) ?: return null
        val year = match.groupValues[1].toInt()
        val month = match.groupValues[2].toInt()
        val day = match.groupValues[3].toInt()
        val hour = match.groupValues[4].toInt()
        val minute = match.groupValues[5].toInt()
        val second = match.groupValues[6].toInt()

        val baseMillis = buildCalendarMillis(year, month, day, hour, minute, second) ?: return null
        val subMillis = subSec?.trim()?.filter { it.isDigit() }?.take(3)?.padEnd(3, '0')?.toLongOrNull() ?: 0L
        val total = baseMillis + subMillis
        return if (isPlausiblePhotoTimestamp(total, nowMillis)) total else null
    }

    fun isPlausiblePhotoTimestamp(
        millis: Long,
        nowMillis: Long = System.currentTimeMillis()
    ): Boolean {
        return millis in MIN_PLAUSIBLE_TIMESTAMP_MILLIS..(nowMillis + TWO_DAYS_MILLIS)
    }

    private fun buildCalendarMillis(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        second: Int
    ): Long? {
        if (year !in 1995..2100 || month !in 1..12 || day !in 1..31) return null
        if (hour !in 0..23 || minute !in 0..59 || second !in 0..59) return null
        return runCatching {
            Calendar.getInstance().apply {
                isLenient = false
                set(Calendar.YEAR, year)
                set(Calendar.MONTH, month - 1)
                set(Calendar.DAY_OF_MONTH, day)
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, minute)
                set(Calendar.SECOND, second)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
        }.getOrNull()
    }
}
