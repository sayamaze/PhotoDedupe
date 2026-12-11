package com.photodedupe.app.engine

import com.photodedupe.app.data.AppTrashManager
import com.photodedupe.app.data.CachedMediaFingerprint
import com.photodedupe.app.data.MediaStorePhotoRepository
import com.photodedupe.app.data.TrashBackupMetadata
import com.photodedupe.app.data.TrashedPhotoEntry
import com.photodedupe.app.model.MediaType
import com.photodedupe.app.model.PhotoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

enum class TrashRiskType(val label: String, val shortLabel: String) {
    EXIF_DEGRADED("EXIF 完整度降低", "EXIF缺失"),
    LOCATION_LOST("地点信息丢失", "丢地点"),
    LARGER_FILE_DELETED("删大留小", "删大留小")
}

data class TrashAuditFinding(
    val entry: TrashedPhotoEntry,
    val trashedMeta: TrashBackupMetadata,
    val keptPhoto: PhotoItem,
    val risks: Set<TrashRiskType>
) {
    val sizeDiffBytes: Long
        get() = (entry.sizeBytes - keptPhoto.sizeBytes).coerceAtLeast(0L)
}

data class TrashAuditProgress(
    val checkedCount: Int = 0,
    val totalCount: Int = 0
) {
    val fraction: Float
        get() = if (totalCount <= 0) 0f else (checkedCount.toFloat() / totalCount.toFloat()).coerceIn(0f, 1f)
}

data class TrashAuditReport(
    val totalAuditedCount: Int,
    val matchedCounterpartCount: Int,
    val unmatchedCount: Int,
    val findings: List<TrashAuditFinding>
) {
    val exifRiskCount: Int
        get() = findings.count { TrashRiskType.EXIF_DEGRADED in it.risks }

    val locationRiskCount: Int
        get() = findings.count { TrashRiskType.LOCATION_LOST in it.risks }

    val largerDeletedRiskCount: Int
        get() = findings.count { TrashRiskType.LARGER_FILE_DELETED in it.risks }

    val hasAnyRisk: Boolean
        get() = findings.isNotEmpty()
}

/**
 * 回收站清空前安全校验引擎：
 * 1. 读取回收站无损备份文件的真实 EXIF/GPS/体积（兼容已存在回收站的历史存量文件）。
 * 2. 回溯定位当前相册中保留下来的同源副本（支持直连 ID、去后缀文件名匹配与 256-bit 视觉指纹回溯）。
 * 3. 从 EXIF 完整度、地点信息、文件存储大小三个维度输出逐项对比风险报告。
 */
object TrashAuditEngine {

    private const val MIN_SIZE_DIFF_BYTES = 50L * 1024L
    private const val MIN_SIZE_RATIO = 1.05

    fun evaluatePairRisks(
        trashedSizeBytes: Long,
        trashedMeta: TrashBackupMetadata,
        keptPhoto: PhotoItem,
        trashedDisplayName: String = "",
        trashedMimeType: String = "",
        trashedWidth: Int = 0,
        trashedHeight: Int = 0
    ): Set<TrashRiskType> {
        val risks = LinkedHashSet<TrashRiskType>()

        // 1. EXIF 完整度校验：回收站中具备更完整 EXIF（或含相机机型如 Canon），而保留项缺失或项数更少
        val exifDegraded = (trashedMeta.exifTagCount > keptPhoto.exifTagCount && trashedMeta.exifTagCount >= 3) ||
            (trashedMeta.hasCameraExif && !keptPhoto.hasCameraExif)
        if (exifDegraded) {
            risks.add(TrashRiskType.EXIF_DEGRADED)
        }

        // 2. 地点信息校验：回收站中有 GPS 地点，而保留项无地点
        if (trashedMeta.hasLocation && !keptPhoto.hasLocation) {
            risks.add(TrashRiskType.LOCATION_LOST)
        }

        // 3. 删大留小校验：若仅是同分辨率下「保留 HEIF、删除 JPEG」，属于更优格式保留，不误报为删大留小
        val trashedExt = trashedDisplayName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val trashedIsJpeg = trashedExt == "jpg" || trashedExt == "jpeg" ||
            trashedMimeType.contains("jpeg", ignoreCase = true)
        val trashedPx = trashedWidth.toLong() * trashedHeight.toLong()
        val sameResolution = trashedPx > 0L && keptPhoto.pixelCount > 0L &&
            minOf(trashedPx, keptPhoto.pixelCount).toDouble() / max(trashedPx, keptPhoto.pixelCount).toDouble() >= 0.96
        val intentionalHeifOverJpeg = keptPhoto.isHeifFormat && trashedIsJpeg && sameResolution

        val sizeDiff = trashedSizeBytes - keptPhoto.sizeBytes
        if (!intentionalHeifOverJpeg &&
            sizeDiff >= MIN_SIZE_DIFF_BYTES &&
            keptPhoto.sizeBytes > 0L &&
            trashedSizeBytes.toDouble() >= keptPhoto.sizeBytes.toDouble() * MIN_SIZE_RATIO
        ) {
            risks.add(TrashRiskType.LARGER_FILE_DELETED)
        }

        return risks
    }

    suspend fun auditTrashEntries(
        entries: List<TrashedPhotoEntry>,
        trashManager: AppTrashManager,
        repository: MediaStorePhotoRepository,
        cachedGalleryFingerprints: Map<Long, CachedMediaFingerprint>,
        onProgress: (TrashAuditProgress) -> Unit = {}
    ): TrashAuditReport = withContext(Dispatchers.IO) {
        if (entries.isEmpty()) {
            return@withContext TrashAuditReport(
                totalAuditedCount = 0,
                matchedCounterpartCount = 0,
                unmatchedCount = 0,
                findings = emptyList()
            )
        }

        val total = entries.size
        onProgress(TrashAuditProgress(checkedCount = 0, totalCount = total))

        val galleryMedia = repository.queryAllMedia(includeVideos = true)
        val galleryById = galleryMedia.associateBy { it.id }

        // 按去后缀文件名建立快速索引（解决存量回收站文件 90%+ 场景的毫秒级匹配）
        val galleryByCleanStem = HashMap<String, MutableList<PhotoItem>>(galleryMedia.size)
        for (item in galleryMedia) {
            val stem = cleanStemKey(item.displayName)
            if (stem.isNotEmpty()) {
                galleryByCleanStem.getOrPut(stem) { ArrayList(2) }.add(item)
            }
        }

        // 利用已持久化的增量视觉指纹缓存构建 LSH 桶（解决不同文件名/压缩图的存量回溯）
        val lshBuckets = HashMap<Int, MutableList<Pair<PhotoItem, VisualFingerprint>>>()
        for (item in galleryMedia) {
            val cached = cachedGalleryFingerprints[item.id] ?: continue
            val fp = cached.visualFingerprint ?: continue
            if (cached.sizeBytes != item.sizeBytes || cached.dateModifiedSeconds != item.dateModifiedSeconds) continue
            for (bandKey in fp.bandKeys()) {
                lshBuckets.getOrPut(bandKey) { ArrayList(4) }.add(item to fp)
            }
        }

        val enrichedKeptCache = HashMap<Long, PhotoItem>()
        val findings = ArrayList<TrashAuditFinding>()
        var matchedCount = 0
        var unmatchedCount = 0

        entries.forEachIndexed { idx, entry ->
            ensureActive()
            val trashedMeta = trashManager.readBackupMetadata(entry)
            val keptCandidate = findSurvivingCounterpart(
                entry = entry,
                galleryById = galleryById,
                galleryByCleanStem = galleryByCleanStem,
                lshBuckets = lshBuckets,
                trashManager = trashManager,
                repository = repository
            )

            if (keptCandidate == null) {
                unmatchedCount++
            } else {
                matchedCount++
                val enrichedKept = enrichedKeptCache[keptCandidate.id] ?: repository
                    .enrichSingleItemMetadata(keptCandidate)
                    .also { enrichedKeptCache[keptCandidate.id] = it }

                val risks = evaluatePairRisks(
                    trashedSizeBytes = entry.sizeBytes,
                    trashedMeta = trashedMeta,
                    keptPhoto = enrichedKept,
                    trashedDisplayName = entry.originalDisplayName,
                    trashedMimeType = entry.mimeType,
                    trashedWidth = entry.width,
                    trashedHeight = entry.height
                )
                if (risks.isNotEmpty()) {
                    findings.add(
                        TrashAuditFinding(
                            entry = entry,
                            trashedMeta = trashedMeta,
                            keptPhoto = enrichedKept,
                            risks = risks
                        )
                    )
                }
            }

            if ((idx + 1) % 5 == 0 || idx + 1 == total) {
                onProgress(TrashAuditProgress(checkedCount = idx + 1, totalCount = total))
            }
        }

        // 风险最多的条目排在最前面，方便用户优先处理
        val sortedFindings = findings.sortedWith(
            compareByDescending<TrashAuditFinding> { it.risks.size }
                .thenByDescending { it.sizeDiffBytes }
                .thenByDescending { it.trashedMeta.exifTagCount }
        )

        TrashAuditReport(
            totalAuditedCount = total,
            matchedCounterpartCount = matchedCount,
            unmatchedCount = unmatchedCount,
            findings = sortedFindings
        )
    }

    private fun findSurvivingCounterpart(
        entry: TrashedPhotoEntry,
        galleryById: Map<Long, PhotoItem>,
        galleryByCleanStem: Map<String, List<PhotoItem>>,
        lshBuckets: Map<Int, List<Pair<PhotoItem, VisualFingerprint>>>,
        trashManager: AppTrashManager,
        repository: MediaStorePhotoRepository
    ): PhotoItem? {
        // 1. 优先使用移入回收站时记录的精确 counterpartKeptId
        entry.counterpartKeptId?.let { keptId ->
            galleryById[keptId]?.let { return it }
        }

        val expectedMediaType = if (entry.isVideo) MediaType.VIDEO else MediaType.PHOTO

        // 2. 按去后缀文件名快速回溯同源幸存文件（兼容存量回收站记录）
        val stemKey = cleanStemKey(entry.originalDisplayName)
        val stemMatches = galleryByCleanStem[stemKey]
            ?.filter { it.mediaType == expectedMediaType && isEntryCompatible(entry, it) }
            .orEmpty()
        if (stemMatches.size == 1) {
            return stemMatches.first()
        } else if (stemMatches.size > 1) {
            // 优先取同体积或时间最接近的
            return stemMatches.minByOrNull { abs(it.sizeBytes - entry.sizeBytes) }
        }

        // 3. 利用 256-bit 视觉指纹 LSH 桶 + 48x48 精筛回溯（兼容微信重命名与压缩副本）
        if (lshBuckets.isEmpty()) return null
        val trashSample = trashManager.decodeBackupFrameSample48(entry) ?: return null
        val trashFp = PerceptualFrameMatcher.computeFingerprint(trashSample)

        val seenCandidateIds = HashSet<Long>()
        val shortlist = ArrayList<Pair<PhotoItem, Int>>()
        for (bandKey in trashFp.bandKeys()) {
            val bucket = lshBuckets[bandKey] ?: continue
            if (bucket.size > 64) continue
            for ((item, itemFp) in bucket) {
                if (item.mediaType != expectedMediaType) continue
                if (!seenCandidateIds.add(item.id)) continue
                if (!isEntryCompatible(entry, item)) continue
                val dist = trashFp.hammingDistance(itemFp)
                if (dist <= PerceptualFrameMatcher.MAX_HAMMING_DISTANCE) {
                    shortlist.add(item to dist)
                }
            }
        }

        shortlist.sortBy { it.second }
        for ((candidate, _) in shortlist.take(6)) {
            val candidateSample = repository.streamProvider.loadFrameSample(candidate) ?: continue
            val metrics = PerceptualFrameMatcher.compareSamples(trashSample, candidateSample)
            if (PerceptualFrameMatcher.isSameFrameMatch(metrics)) {
                return candidate
            }
        }
        return null
    }

    private fun isEntryCompatible(entry: TrashedPhotoEntry, candidate: PhotoItem): Boolean {
        if (entry.width > 0 && entry.height > 0 && candidate.width > 0 && candidate.height > 0) {
            val arA = entry.width.toDouble() / entry.height.toDouble()
            val arB = candidate.width.toDouble() / candidate.height.toDouble()
            if (abs(arA - arB) / max(arA, arB) > 0.02) return false
        }
        if (entry.isVideo && entry.durationMillis > 0L && candidate.durationMillis > 0L) {
            val minDur = minOf(entry.durationMillis, candidate.durationMillis)
            val tol = max(1_500L, (minDur * 0.02).toLong())
            if (abs(entry.durationMillis - candidate.durationMillis) > tol) return false
        }
        return true
    }

    private fun cleanStemKey(displayName: String): String {
        val stripped = PhotoNameAndTimeAnalyzer.stripCopySuffix(displayName)
        return stripped.substringBeforeLast('.').trim().lowercase(Locale.ROOT)
    }
}
