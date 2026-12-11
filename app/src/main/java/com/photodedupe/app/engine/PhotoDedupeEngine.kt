package com.photodedupe.app.engine

import com.photodedupe.app.data.CachedMediaFingerprint
import com.photodedupe.app.model.DuplicateGroup
import com.photodedupe.app.model.DuplicateMatchKind
import com.photodedupe.app.model.PhotoItem
import com.photodedupe.app.model.RetentionDimensionType
import com.photodedupe.app.model.RetentionPipelineConfig
import com.photodedupe.app.model.ScanPhase
import com.photodedupe.app.model.ScanProgress
import com.photodedupe.app.model.TimePreferenceMode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * 抽象文件读取与视觉采样接口，便于真实 MediaStore 与纯 JVM 单元测试共用。
 */
interface PhotoStreamProvider {
    fun openStream(item: PhotoItem): InputStream?

    /**
     * 读取大文件首尾边缘指纹以加速预筛；返回 null 时引擎将直接执行完整流式哈希。
     */
    fun readEdgeFingerprint(item: PhotoItem, edgeBytes: Int = DEFAULT_EDGE_BYTES): String? = null

    /**
     * 读取归一化 48x48 YCbCr 采样网格，用于 L2（跨 EXIF 同画质）与 L3（防连拍压缩同源图）查重。
     * 返回 null 时跳过视觉查重阶段。
     */
    fun loadFrameSample(item: PhotoItem): PhotoFrameSample? = null

    companion object {
        const val DEFAULT_EDGE_BYTES = 64 * 1024
    }
}

/**
 * 单组保留决策结果，包含胜出照片 ID、命中的可解释原因标签及按优先级排好的组内顺序。
 */
data class KeepDecision(
    val keepId: Long,
    val reasonBadges: List<String>,
    val orderedItems: List<PhotoItem>
)

/**
 * 三级查重引擎：
 * - L1：字节级完全相同（文件大小预筛 -> 首尾 64KB 采样 -> 全量 SHA-256）。
 * - L2/L3（可选开关）：256-bit 双梯度 LSH 召回 + 48x48 局部块防连拍校验，
 *   识别“元数据不同但画面相同”及“微信压缩图 vs 原图”，同时严格排除连拍照片。
 */
class PhotoDedupeEngine(
    private val streamProvider: PhotoStreamProvider,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val maxParallelHashes: Int = 4
) {

    suspend fun findDuplicates(
        photos: List<PhotoItem>,
        defaultConfig: RetentionPipelineConfig = RetentionPipelineConfig(),
        includeMetadataDiffAndCompressed: Boolean = true,
        fingerprintCache: MutableMap<Long, CachedMediaFingerprint>? = null,
        onProgress: suspend (ScanProgress) -> Unit = {}
    ): List<DuplicateGroup> = withContext(ioDispatcher) {
        val total = photos.size
        if (total <= 1) {
            onProgress(
                ScanProgress(
                    phase = ScanPhase.COMPLETED,
                    totalPhotosInLibrary = total
                )
            )
            return@withContext emptyList()
        }

        // ==================== L1：字节级完全相同（SHA-256） ====================
        onProgress(
            ScanProgress(
                phase = ScanPhase.GROUPING_BY_SIZE,
                totalPhotosInLibrary = total
            )
        )

        val sameSizeBuckets = photos
            .asSequence()
            .filter { it.sizeBytes > 0L }
            .groupBy { it.mediaType to it.sizeBytes }
            .values
            .filter { it.size > 1 }

        val allSizeCandidates = sameSizeBuckets.flatten()
        val semaphore = Semaphore(maxParallelHashes.coerceAtLeast(1))
        val exactGroupsByHash = LinkedHashMap<String, MutableList<PhotoItem>>()
        val matchedInL1Ids = HashSet<Long>()

        if (allSizeCandidates.isNotEmpty()) {
            val completedCount = AtomicInteger(0)
            val totalCandidates = allSizeCandidates.size

            onProgress(
                ScanProgress(
                    phase = ScanPhase.HASHING_CANDIDATES,
                    totalPhotosInLibrary = total,
                    candidateCount = totalCandidates,
                    hashedCount = 0
                )
            )

            val refinedBuckets = coroutineScope {
                sameSizeBuckets.map { bucket ->
                    async {
                        ensureActive()
                        val firstSize = bucket.first().sizeBytes
                        if (firstSize <= PhotoStreamProvider.DEFAULT_EDGE_BYTES * 2L) {
                            listOf(bucket)
                        } else {
                            val withEdge = bucket.map { item ->
                                semaphore.withPermit {
                                    ensureActive()
                                    val edge = runCatching {
                                        streamProvider.readEdgeFingerprint(item)
                                    }.getOrNull()
                                    item to edge
                                }
                            }
                            val fallbackItems = withEdge.filter { it.second == null }.map { it.first }
                            val groupedByEdge = withEdge
                                .filter { it.second != null }
                                .groupBy({ it.second!! }, { it.first })
                                .values
                                .filter { it.size > 1 }
                                .toMutableList()

                            val eliminatedCount = withEdge
                                .filter { it.second != null }
                                .groupBy { it.second!! }
                                .values
                                .filter { it.size == 1 }
                                .sumOf { it.size }
                            if (eliminatedCount > 0) {
                                val done = completedCount.addAndGet(eliminatedCount)
                                onProgress(
                                    ScanProgress(
                                        phase = ScanPhase.HASHING_CANDIDATES,
                                        totalPhotosInLibrary = total,
                                        candidateCount = totalCandidates,
                                        hashedCount = done.coerceAtMost(totalCandidates)
                                    )
                                )
                            }

                            if (fallbackItems.size > 1) {
                                groupedByEdge.add(fallbackItems)
                            } else if (fallbackItems.size == 1) {
                                completedCount.incrementAndGet()
                            }
                            groupedByEdge
                        }
                    }
                }.awaitAll().flatten()
            }

            val hashPairs = coroutineScope {
                refinedBuckets.flatten().map { item ->
                    async {
                        semaphore.withPermit {
                            ensureActive()
                            val cached = fingerprintCache?.let { cache ->
                                synchronized(cache) { cache[item.id] }
                            }
                            val sha256 = if (cached != null &&
                                cached.sizeBytes == item.sizeBytes &&
                                cached.dateModifiedSeconds == item.dateModifiedSeconds &&
                                !cached.sha256.isNullOrBlank()
                            ) {
                                cached.sha256
                            } else {
                                computeFullSha256(item)?.also { computed ->
                                    if (fingerprintCache != null) {
                                        synchronized(fingerprintCache) {
                                            val prev = fingerprintCache[item.id]
                                            fingerprintCache[item.id] = CachedMediaFingerprint(
                                                sizeBytes = item.sizeBytes,
                                                dateModifiedSeconds = item.dateModifiedSeconds,
                                                sha256 = computed,
                                                visualFingerprint = if (prev != null &&
                                                    prev.sizeBytes == item.sizeBytes &&
                                                    prev.dateModifiedSeconds == item.dateModifiedSeconds
                                                ) prev.visualFingerprint else null
                                            )
                                        }
                                    }
                                }
                            }
                            val done = completedCount.incrementAndGet()
                            if (done % 10 == 0 || done == totalCandidates) {
                                onProgress(
                                    ScanProgress(
                                        phase = ScanPhase.HASHING_CANDIDATES,
                                        totalPhotosInLibrary = total,
                                        candidateCount = totalCandidates,
                                        hashedCount = done.coerceAtMost(totalCandidates)
                                    )
                                )
                            }
                            sha256?.let { it to item }
                        }
                    }
                }.awaitAll().filterNotNull()
            }

            hashPairs.groupBy({ it.first }, { it.second })
                .filter { it.value.size > 1 }
                .forEach { (sha, items) ->
                    exactGroupsByHash[sha] = items.toMutableList()
                    items.forEach { matchedInL1Ids.add(it.id) }
                }
        }

        // ==================== L2/L3：跨 EXIF 同画质 & 防连拍压缩同源图 ====================
        // 为每个 L1 精确组选出 1 个代表 + 所有未命中 L1 的单张照片，共同参与视觉同源聚类
        val clusters = ArrayList<ClusterNode>()
        exactGroupsByHash.forEach { (sha, items) ->
            clusters.add(
                ClusterNode(
                    key = "sha:$sha",
                    representative = items.first(),
                    members = items,
                    isExactByteGroup = true
                )
            )
        }
        photos.forEach { item ->
            if (item.id !in matchedInL1Ids) {
                clusters.add(
                    ClusterNode(
                        key = "single:${item.id}",
                        representative = item,
                        members = mutableListOf(item),
                        isExactByteGroup = false
                    )
                )
            }
        }

        val finalRawGroups: List<Pair<String, List<PhotoItem>>> =
            if (!includeMetadataDiffAndCompressed || clusters.size <= 1) {
                exactGroupsByHash.entries.map { "sha:${it.key}" to it.value }
            } else {
                clusterVisuallySameFrames(
                    nodes = clusters,
                    totalLibraryPhotos = total,
                    semaphore = semaphore,
                    fingerprintCache = fingerprintCache,
                    onProgress = onProgress
                )
            }

        val groups = finalRawGroups
            .asSequence()
            .filter { it.second.size > 1 }
            .map { (groupId, groupItems) ->
                val matchKind = classifyMatchKind(groupId, groupItems, exactGroupsByHash)
                val decision = evaluateKeepDecision(
                    items = groupItems,
                    config = defaultConfig,
                    isCompressedGroup = matchKind == DuplicateMatchKind.COMPRESSED_SAME_FRAME
                )
                DuplicateGroup(
                    groupId = groupId,
                    matchKind = matchKind,
                    items = decision.orderedItems,
                    recommendedKeepId = decision.keepId,
                    keepReasonBadges = decision.reasonBadges
                )
            }
            .sortedByDescending { it.reclaimableBytes }
            .toList()

        val reclaimable = groups.sumOf { it.reclaimableBytes }
        onProgress(
            ScanProgress(
                phase = ScanPhase.COMPLETED,
                totalPhotosInLibrary = total,
                candidateCount = allSizeCandidates.size,
                hashedCount = allSizeCandidates.size,
                duplicateGroupCount = groups.size,
                reclaimableBytes = reclaimable
            )
        )
        groups
    }

    private suspend fun clusterVisuallySameFrames(
        nodes: List<ClusterNode>,
        totalLibraryPhotos: Int,
        semaphore: Semaphore,
        fingerprintCache: MutableMap<Long, CachedMediaFingerprint>?,
        onProgress: suspend (ScanProgress) -> Unit
    ): List<Pair<String, List<PhotoItem>>> = coroutineScope {
        val visualTotal = nodes.size
        val analyzedCount = AtomicInteger(0)

        onProgress(
            ScanProgress(
                phase = ScanPhase.ANALYZING_SIMILAR_FRAMES,
                totalPhotosInLibrary = totalLibraryPhotos,
                visualAnalyzedCount = 0,
                visualTotalCount = visualTotal
            )
        )

        // 第一步：并发提取轻量 256-bit 双梯度指纹（优先复用增量缓存，未修改文件 0 磁盘解码）
        val fingerprints = nodes.mapIndexed { index, node ->
            async {
                semaphore.withPermit {
                    ensureActive()
                    val rep = node.representative
                    val cached = fingerprintCache?.let { cache ->
                        synchronized(cache) { cache[rep.id] }
                    }
                    val fp = if (cached != null &&
                        cached.sizeBytes == rep.sizeBytes &&
                        cached.dateModifiedSeconds == rep.dateModifiedSeconds &&
                        cached.visualFingerprint != null
                    ) {
                        cached.visualFingerprint
                    } else {
                        val sample = runCatching {
                            streamProvider.loadFrameSample(rep)
                        }.getOrNull()
                        sample?.let { PerceptualFrameMatcher.computeFingerprint(it) }?.also { computed ->
                            if (fingerprintCache != null) {
                                synchronized(fingerprintCache) {
                                    val prev = fingerprintCache[rep.id]
                                    fingerprintCache[rep.id] = CachedMediaFingerprint(
                                        sizeBytes = rep.sizeBytes,
                                        dateModifiedSeconds = rep.dateModifiedSeconds,
                                        sha256 = if (prev != null &&
                                            prev.sizeBytes == rep.sizeBytes &&
                                            prev.dateModifiedSeconds == rep.dateModifiedSeconds
                                        ) prev.sha256 else null,
                                        visualFingerprint = computed
                                    )
                                }
                            }
                        }
                    }
                    val done = analyzedCount.incrementAndGet()
                    if (done % 25 == 0 || done == visualTotal) {
                        onProgress(
                            ScanProgress(
                                phase = ScanPhase.ANALYZING_SIMILAR_FRAMES,
                                totalPhotosInLibrary = totalLibraryPhotos,
                                visualAnalyzedCount = done,
                                visualTotalCount = visualTotal
                            )
                        )
                    }
                    index to fp
                }
            }
        }.awaitAll().toMap()

        // 第二步：16 段 LSH 分桶召回候选对（避免 O(N^2)）
        val buckets = HashMap<Int, MutableList<Int>>()
        fingerprints.forEach { (idx, fp) ->
            if (fp != null) {
                val keys = fp.bandKeys()
                for (k in keys) {
                    buckets.getOrPut(k) { ArrayList(4) }.add(idx)
                }
            }
        }

        val candidatePairs = HashSet<Long>()
        buckets.values.forEach { indices ->
            if (indices.size in 2..MAX_BUCKET_FANOUT) {
                for (i in 0 until indices.size) {
                    val aIdx = indices[i]
                    val fpA = fingerprints[aIdx] ?: continue
                    val itemA = nodes[aIdx].representative
                    for (j in i + 1 until indices.size) {
                        val bIdx = indices[j]
                        val fpB = fingerprints[bIdx] ?: continue
                        // 快速色彩均值粗过滤 + 汉明距离 + 宽高比门控
                        if (abs(fpA.meanY - fpB.meanY) > 14 ||
                            abs(fpA.meanCb - fpB.meanCb) > 12 ||
                            abs(fpA.meanCr - fpB.meanCr) > 12
                        ) {
                            continue
                        }
                        if (fpA.hammingDistance(fpB) > PerceptualFrameMatcher.MAX_HAMMING_DISTANCE) {
                            continue
                        }
                        val itemB = nodes[bIdx].representative
                        if (!PerceptualFrameMatcher.isMediaAndDurationCompatible(itemA, itemB)) {
                            continue
                        }
                        if (!PerceptualFrameMatcher.isAspectRatioCompatible(itemA, itemB)) {
                            continue
                        }
                        if (PerceptualFrameMatcher.isLikelyCameraBurstPair(itemA, itemB)) {
                            continue
                        }
                        val lo = minOf(aIdx, bIdx).toLong()
                        val hi = maxOf(aIdx, bIdx).toLong()
                        candidatePairs.add((lo shl 32) or hi)
                    }
                }
            }
        }

        // 第三步：对通过 LSH 的候选对做 48x48 局部块防连拍精筛 + 并查集合并
        val dsu = DisjointSet(nodes.size)
        if (candidatePairs.isNotEmpty()) {
            val sampleCache = object : LinkedHashMap<Int, PhotoFrameSample>(256, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, PhotoFrameSample>?): Boolean {
                    return size > 512
                }
            }
            fun getSample(idx: Int): PhotoFrameSample? {
                sampleCache[idx]?.let { return it }
                val loaded = runCatching {
                    streamProvider.loadFrameSample(nodes[idx].representative)
                }.getOrNull() ?: return null
                sampleCache[idx] = loaded
                return loaded
            }

            for (pairKey in candidatePairs) {
                ensureActive()
                val aIdx = (pairKey ushr 32).toInt()
                val bIdx = (pairKey and 0xFFFF_FFFFL).toInt()
                if (dsu.find(aIdx) == dsu.find(bIdx)) continue

                val sampleA = getSample(aIdx) ?: continue
                val sampleB = getSample(bIdx) ?: continue
                val metrics = PerceptualFrameMatcher.compareSamples(sampleA, sampleB)
                if (PerceptualFrameMatcher.isSameFrameMatch(metrics)) {
                    dsu.union(aIdx, bIdx)
                }
            }
        }

        val mergedByRoot = LinkedHashMap<Int, MutableList<ClusterNode>>()
        for (i in nodes.indices) {
            val root = dsu.find(i)
            mergedByRoot.getOrPut(root) { ArrayList() }.add(nodes[i])
        }

        val output = ArrayList<Pair<String, List<PhotoItem>>>()
        mergedByRoot.values.forEach { clusterNodes ->
            val allMembers = clusterNodes.flatMap { it.members }
            if (allMembers.size > 1) {
                val groupId = if (clusterNodes.size == 1 && clusterNodes.first().isExactByteGroup) {
                    clusterNodes.first().key
                } else {
                    val minId = allMembers.minOf { it.id }
                    "frame:$minId:${allMembers.size}"
                }
                output.add(groupId to allMembers)
            }
        }
        output
    }

    private fun classifyMatchKind(
        groupId: String,
        items: List<PhotoItem>,
        exactGroupsByHash: Map<String, MutableList<PhotoItem>>
    ): DuplicateMatchKind {
        if (groupId.startsWith("sha:") && exactGroupsByHash.containsKey(groupId.removePrefix("sha:"))) {
            return DuplicateMatchKind.EXACT_FILE
        }
        val maxPx = items.maxOfOrNull { it.pixelCount } ?: 0L
        val minPx = items.minOfOrNull { it.pixelCount } ?: 0L
        val sameResolution = maxPx == minPx
        val maxSize = items.maxOfOrNull { it.sizeBytes } ?: 0L
        val minSize = items.minOfOrNull { it.sizeBytes } ?: 0L
        val similarSize = maxSize > 0L && (maxSize - minSize).toDouble() / maxSize.toDouble() <= 0.12
        return if (sameResolution && similarSize) {
            DuplicateMatchKind.SAME_PIXELS_DIFF_META
        } else {
            DuplicateMatchKind.COMPRESSED_SAME_FRAME
        }
    }

    private fun computeFullSha256(item: PhotoItem): String? {
        return runCatching {
            val stream = streamProvider.openStream(item) ?: return null
            stream.use { input ->
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(STREAM_BUFFER_BYTES)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                }
                digest.digest().toHexString()
            }
        }.getOrNull()
    }

    private class ClusterNode(
        val key: String,
        val representative: PhotoItem,
        val members: MutableList<PhotoItem>,
        val isExactByteGroup: Boolean
    )

    private class DisjointSet(size: Int) {
        private val parent = IntArray(size) { it }
        fun find(x: Int): Int {
            var cur = x
            while (parent[cur] != cur) {
                parent[cur] = parent[parent[cur]]
                cur = parent[cur]
            }
            return cur
        }
        fun union(a: Int, b: Int) {
            val ra = find(a)
            val rb = find(b)
            if (ra != rb) parent[rb] = ra
        }
    }

    companion object {
        private const val STREAM_BUFFER_BYTES = 64 * 1024
        private const val MAX_BUCKET_FANOUT = 64
        private const val FILENAME_TIME_MATCH_WINDOW_MILLIS = 36L * 60 * 60 * 1000L

        /**
         * 严格遵循用户排定的 4 维优先级顺序进行裁决：
         * 高顺位规则一旦决出唯一胜出者即锁定保留，后续低顺位规则绝不越权覆盖；
         * 仅在高顺位打平时才流转至下一顺位继续裁决。
         */
        fun evaluateKeepDecision(
            items: List<PhotoItem>,
            config: RetentionPipelineConfig,
            isCompressedGroup: Boolean = false,
            nowMillis: Long = System.currentTimeMillis()
        ): KeepDecision {
            require(items.isNotEmpty()) { "Duplicate group must not be empty" }

            var candidates = items.toList()
            val reasons = ArrayList<String>()

            // 压缩同源图画质保护（可选，默认开启）：防止误删高清原图只留压缩缩略图
            if (isCompressedGroup && config.protectHighResolutionOriginal && candidates.size > 1) {
                val maxPx = candidates.maxOf { it.pixelCount }
                if (maxPx > 0L) {
                    val highResThreshold = (maxPx * 0.85).toLong()
                    val highResOnly = candidates.filter { it.pixelCount >= highResThreshold }
                    if (highResOnly.isNotEmpty() && highResOnly.size < candidates.size) {
                        candidates = highResOnly
                        reasons.add("高清原图")
                    }
                }
            }

            // 按用户设定的顺序逐级裁决
            for (rule in config.rules) {
                if (candidates.size <= 1) break
                if (!rule.enabled) continue

                val narrowed = when (rule.type) {
                    RetentionDimensionType.LOCATION -> {
                        val withLoc = candidates.filter { it.hasLocation }
                        if (withLoc.isNotEmpty() && withLoc.size < candidates.size) {
                            reasons.add("有地点")
                            withLoc
                        } else {
                            candidates
                        }
                    }

                    RetentionDimensionType.EXIF_RICHNESS -> {
                        narrowByExifRichness(candidates)?.let { (subset, badge) ->
                            reasons.add(badge)
                            subset
                        } ?: candidates
                    }

                    RetentionDimensionType.ALBUM -> {
                        narrowByAlbum(candidates, config)?.let { (subset, badge) ->
                            reasons.add(badge)
                            subset
                        } ?: candidates
                    }

                    RetentionDimensionType.NAMING -> {
                        narrowByNaming(candidates)?.let { (subset, badge) ->
                            reasons.add(badge)
                            subset
                        } ?: candidates
                    }

                    RetentionDimensionType.TIMESTAMP -> {
                        narrowByTimestamp(candidates, config.timeMode, nowMillis)?.let { (subset, badge) ->
                            reasons.add(badge)
                            subset
                        } ?: candidates
                    }
                }
                candidates = narrowed
            }

            // 全部维度打平时的确定性兜底：分辨率 > 同分辨率仅格式差异时 HEIF 优于 JPEG > 体积 > 最早入库 ID
            if (candidates.size > 1) {
                narrowByHeifOverJpegSameResolution(candidates)?.let { heifOnly ->
                    candidates = heifOnly
                    reasons.add("HEIF格式优先")
                }
            }

            val winner = candidates.minWith(
                compareByDescending<PhotoItem> { it.pixelCount }
                    .thenByDescending { it.isHeifFormat }
                    .thenByDescending { it.sizeBytes }
                    .thenBy { it.id }
            )

            val comparator = buildPriorityComparator(config, isCompressedGroup, nowMillis)
            val ordered = items.sortedWith(comparator).let { sorted ->
                // 确保胜出项永远排在首位
                val winnerItem = sorted.firstOrNull { it.id == winner.id }
                if (winnerItem != null && sorted.first().id != winner.id) {
                    listOf(winnerItem) + sorted.filterNot { it.id == winner.id }
                } else {
                    sorted
                }
            }

            return KeepDecision(
                keepId = winner.id,
                reasonBadges = reasons.distinct().take(3),
                orderedItems = ordered
            )
        }

        private fun narrowByExifRichness(candidates: List<PhotoItem>): Pair<List<PhotoItem>, String>? {
            val maxExifCount = candidates.maxOf { it.exifTagCount }
            if (maxExifCount > 0) {
                val richest = candidates.filter { it.exifTagCount == maxExifCount }
                if (richest.size < candidates.size) {
                    val sampleModel = richest.firstNotNullOfOrNull { it.cameraModel }
                    val badge = if (!sampleModel.isNullOrBlank()) {
                        "EXIF完整·$sampleModel"
                    } else {
                        "EXIF最全(${maxExifCount}项)"
                    }
                    return richest to badge
                }
            } else {
                val withCamera = candidates.filter { it.hasCameraExif }
                if (withCamera.isNotEmpty() && withCamera.size < candidates.size) {
                    return withCamera to "含相机信息"
                }
            }

            // 同等 EXIF 完整度且分辨率一致时，优先保留 HEIF（.heic/.heif/.hevc）而非体积更大的 JPEG
            narrowByHeifOverJpegSameResolution(candidates)?.let { heifOnly ->
                return heifOnly to "HEIF格式优先"
            }

            // 同等 EXIF 完整度下，优先保留文件体积更大的原图（更少二次压缩）
            val maxBytes = candidates.maxOf { it.sizeBytes }
            val largest = candidates.filter { it.sizeBytes == maxBytes }
            if (largest.size < candidates.size) {
                return largest to "体积最大"
            }
            return null
        }

        /**
         * 当候选照片分辨率基本一致且同时存在 HEIF 与 JPEG 时，优先保留 HEIF。
         */
        private fun narrowByHeifOverJpegSameResolution(candidates: List<PhotoItem>): List<PhotoItem>? {
            if (candidates.size <= 1) return null
            val hasHeif = candidates.any { it.isHeifFormat }
            val hasJpeg = candidates.any { it.isJpegFormat }
            if (!hasHeif || !hasJpeg) return null

            val maxPx = candidates.maxOf { it.pixelCount }
            val heifSameRes = candidates.filter { item ->
                item.isHeifFormat && (maxPx <= 0L || item.pixelCount >= (maxPx * 0.96).toLong())
            }
            return if (heifSameRes.isNotEmpty() && heifSameRes.size < candidates.size) {
                heifSameRes
            } else {
                null
            }
        }

        private fun narrowByAlbum(
            candidates: List<PhotoItem>,
            config: RetentionPipelineConfig
        ): Pair<List<PhotoItem>, String>? {
            if (config.preferredAlbums.isNotEmpty()) {
                val scored = candidates.map { item ->
                    val idx = config.preferredAlbums.indexOfFirst {
                        it.equals(item.normalizedFolder, ignoreCase = true)
                    }
                    item to if (idx >= 0) idx else Int.MAX_VALUE
                }
                val bestRank = scored.minOf { it.second }
                val best = scored.filter { it.second == bestRank }.map { it.first }
                if (best.size < candidates.size && bestRank != Int.MAX_VALUE) {
                    return best to "优先相册"
                }
                return null
            }

            if (config.preferCuratedAlbumByDefault) {
                val bestTier = candidates.maxOf { it.albumTier.rank }
                val best = candidates.filter { it.albumTier.rank == bestTier }
                if (best.size < candidates.size) {
                    val label = if (bestTier == AlbumTier.CURATED_CUSTOM.rank) "整理相册" else "相机原图"
                    return best to label
                }
            }
            return null
        }

        private fun narrowByNaming(candidates: List<PhotoItem>): Pair<List<PhotoItem>, String>? {
            val bestTierRank = candidates.maxOf { it.namingTier.rank }
            val tierBest = candidates.filter { it.namingTier.rank == bestTierRank }
            if (tierBest.size < candidates.size) {
                val badge = if (bestTierRank >= com.photodedupe.app.model.NamingTier.USER_RENAMED_SUFFIXED.rank) {
                    "手动命名"
                } else {
                    "精简原名"
                }
                return tierBest to badge
            }

            // 同命名等级打平时，更精简（名称更短）的优先
            val minLen = candidates.minOf { it.displayName.length }
            val shortest = candidates.filter { it.displayName.length == minLen }
            if (shortest.size < candidates.size) {
                return shortest to "名称更精简"
            }
            return null
        }

        private fun narrowByTimestamp(
            candidates: List<PhotoItem>,
            mode: TimePreferenceMode,
            nowMillis: Long
        ): Pair<List<PhotoItem>, String>? {
            var cur = candidates

            fun filterByBoolean(predicate: (PhotoItem) -> Boolean): List<PhotoItem> {
                val matched = cur.filter(predicate)
                return if (matched.isNotEmpty() && matched.size < cur.size) matched else cur
            }

            when (mode) {
                TimePreferenceMode.EXIF_ORIGINAL_FIRST -> {
                    cur = filterByBoolean { it.hasValidExifTimestamp }
                    if (cur.size > 1) {
                        cur = filterByBoolean { isConsistentWithFilenameDate(it, nowMillis) }
                    }
                    if (cur.size > 1) {
                        cur = filterByBoolean {
                            PhotoNameAndTimeAnalyzer.isPlausiblePhotoTimestamp(it.effectiveTimestampMillis, nowMillis)
                        }
                    }
                    if (cur.size > 1) {
                        val minT = cur.minOf { it.effectiveTimestampMillis }
                        val earliest = cur.filter { abs(it.effectiveTimestampMillis - minT) <= 2_000L }
                        if (earliest.size < cur.size) cur = earliest
                    }
                }

                TimePreferenceMode.FILENAME_MATCH_FIRST -> {
                    cur = filterByBoolean { isConsistentWithFilenameDate(it, nowMillis) }
                    if (cur.size > 1) {
                        cur = filterByBoolean { it.hasValidExifTimestamp }
                    }
                    if (cur.size > 1) {
                        cur = filterByBoolean {
                            PhotoNameAndTimeAnalyzer.isPlausiblePhotoTimestamp(it.effectiveTimestampMillis, nowMillis)
                        }
                    }
                    if (cur.size > 1) {
                        val minT = cur.minOf { it.effectiveTimestampMillis }
                        val earliest = cur.filter { abs(it.effectiveTimestampMillis - minT) <= 2_000L }
                        if (earliest.size < cur.size) cur = earliest
                    }
                }

                TimePreferenceMode.EARLIEST -> {
                    cur = filterByBoolean {
                        PhotoNameAndTimeAnalyzer.isPlausiblePhotoTimestamp(it.effectiveTimestampMillis, nowMillis)
                    }
                    if (cur.size > 1) {
                        val minT = cur.minOf { it.effectiveTimestampMillis }
                        val earliest = cur.filter { abs(it.effectiveTimestampMillis - minT) <= 2_000L }
                        if (earliest.size < cur.size) cur = earliest
                    }
                }

                TimePreferenceMode.LATEST -> {
                    cur = filterByBoolean {
                        PhotoNameAndTimeAnalyzer.isPlausiblePhotoTimestamp(it.effectiveTimestampMillis, nowMillis)
                    }
                    if (cur.size > 1) {
                        val maxT = cur.maxOf { it.effectiveTimestampMillis }
                        val latest = cur.filter { abs(maxT - it.effectiveTimestampMillis) <= 2_000L }
                        if (latest.size < cur.size) cur = latest
                    }
                }
            }

            return if (cur.size < candidates.size) {
                cur to mode.shortLabel
            } else {
                null
            }
        }

        private fun isConsistentWithFilenameDate(item: PhotoItem, nowMillis: Long): Boolean {
            val nameTs = item.filenameTimestampMillis ?: return false
            val metaTs = item.effectiveTimestampMillis
            if (!PhotoNameAndTimeAnalyzer.isPlausiblePhotoTimestamp(metaTs, nowMillis)) return false
            return abs(metaTs - nameTs) <= FILENAME_TIME_MATCH_WINDOW_MILLIS
        }

        private fun buildPriorityComparator(
            config: RetentionPipelineConfig,
            isCompressedGroup: Boolean,
            nowMillis: Long
        ): Comparator<PhotoItem> {
            var comp = Comparator<PhotoItem> { _, _ -> 0 }

            if (isCompressedGroup && config.protectHighResolutionOriginal) {
                comp = comp.thenByDescending { it.pixelCount }
            }

            for (rule in config.rules) {
                if (!rule.enabled) continue
                comp = when (rule.type) {
                    RetentionDimensionType.LOCATION ->
                        comp.thenByDescending { it.hasLocation }

                    RetentionDimensionType.EXIF_RICHNESS ->
                        comp.thenByDescending { it.exifTagCount }
                            .thenByDescending { it.hasCameraExif }
                            .thenByDescending { it.isHeifFormat }
                            .thenByDescending { it.sizeBytes }

                    RetentionDimensionType.ALBUM -> {
                        if (config.preferredAlbums.isNotEmpty()) {
                            comp.thenBy { item ->
                                val idx = config.preferredAlbums.indexOfFirst {
                                    it.equals(item.normalizedFolder, ignoreCase = true)
                                }
                                if (idx >= 0) idx else Int.MAX_VALUE
                            }
                        } else if (config.preferCuratedAlbumByDefault) {
                            comp.thenByDescending { it.albumTier.rank }
                        } else {
                            comp
                        }
                    }

                    RetentionDimensionType.NAMING ->
                        comp.thenByDescending { it.namingTier.rank }
                            .thenBy { it.displayName.length }

                    RetentionDimensionType.TIMESTAMP -> when (config.timeMode) {
                        TimePreferenceMode.EXIF_ORIGINAL_FIRST ->
                            comp.thenByDescending { it.hasValidExifTimestamp }
                                .thenByDescending { isConsistentWithFilenameDate(it, nowMillis) }
                                .thenByDescending {
                                    PhotoNameAndTimeAnalyzer.isPlausiblePhotoTimestamp(it.effectiveTimestampMillis, nowMillis)
                                }
                                .thenBy { it.effectiveTimestampMillis }

                        TimePreferenceMode.FILENAME_MATCH_FIRST ->
                            comp.thenByDescending { isConsistentWithFilenameDate(it, nowMillis) }
                                .thenByDescending { it.hasValidExifTimestamp }
                                .thenByDescending {
                                    PhotoNameAndTimeAnalyzer.isPlausiblePhotoTimestamp(it.effectiveTimestampMillis, nowMillis)
                                }
                                .thenBy { it.effectiveTimestampMillis }

                        TimePreferenceMode.EARLIEST ->
                            comp.thenByDescending {
                                PhotoNameAndTimeAnalyzer.isPlausiblePhotoTimestamp(it.effectiveTimestampMillis, nowMillis)
                            }
                                .thenBy { it.effectiveTimestampMillis }

                        TimePreferenceMode.LATEST ->
                            comp.thenByDescending {
                                PhotoNameAndTimeAnalyzer.isPlausiblePhotoTimestamp(it.effectiveTimestampMillis, nowMillis)
                            }
                                .thenByDescending { it.effectiveTimestampMillis }
                    }
                }
            }

            return comp
                .thenByDescending { it.pixelCount }
                .thenByDescending { it.isHeifFormat }
                .thenByDescending { it.sizeBytes }
                .thenBy { it.id }
        }

        fun ByteArray.toHexString(): String {
            val hexChars = "0123456789abcdef"
            val result = StringBuilder(size * 2)
            for (b in this) {
                val value = b.toInt() and 0xFF
                result.append(hexChars[value ushr 4])
                result.append(hexChars[value and 0x0F])
            }
            return result.toString()
        }
    }
}
