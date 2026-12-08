package com.photodedupe.app.engine

import com.photodedupe.app.model.ClusterRetentionRule
import com.photodedupe.app.model.DuplicateGroup
import com.photodedupe.app.model.KeepStrategy
import com.photodedupe.app.model.PhotoItem
import com.photodedupe.app.model.ScanPhase
import com.photodedupe.app.model.ScanProgress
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

/**
 * 抽象文件读取接口，便于真实 MediaStore 与纯 JVM 单元测试共用。
 */
interface PhotoStreamProvider {
    fun openStream(item: PhotoItem): InputStream?

    /**
     * 读取大文件首尾边缘指纹以加速预筛；返回 null 时引擎将直接执行完整流式哈希。
     */
    fun readEdgeFingerprint(item: PhotoItem, edgeBytes: Int = DEFAULT_EDGE_BYTES): String? = null

    companion object {
        const val DEFAULT_EDGE_BYTES = 64 * 1024
    }
}

/**
 * 基于精确字节内容（文件大小预筛 -> 首尾采样预筛 -> 全量 SHA-256）的重复照片查重引擎。
 */
class PhotoDedupeEngine(
    private val streamProvider: PhotoStreamProvider,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val maxParallelHashes: Int = 4
) {

    suspend fun findExactDuplicates(
        photos: List<PhotoItem>,
        keepStrategy: KeepStrategy,
        onProgress: suspend (ScanProgress) -> Unit = {}
    ): List<DuplicateGroup> = withContext(ioDispatcher) {
        val total = photos.size
        onProgress(
            ScanProgress(
                phase = ScanPhase.GROUPING_BY_SIZE,
                totalPhotosInLibrary = total
            )
        )

        // 第一步：仅保留 size > 0 且同一体积至少出现 2 次的照片
        val sameSizeBuckets = photos
            .asSequence()
            .filter { it.sizeBytes > 0L }
            .groupBy { it.sizeBytes }
            .values
            .filter { it.size > 1 }

        val allSizeCandidates = sameSizeBuckets.flatten()
        if (allSizeCandidates.isEmpty()) {
            onProgress(
                ScanProgress(
                    phase = ScanPhase.COMPLETED,
                    totalPhotosInLibrary = total,
                    candidateCount = 0,
                    hashedCount = 0,
                    duplicateGroupCount = 0,
                    reclaimableBytes = 0L
                )
            )
            return@withContext emptyList()
        }

        val semaphore = Semaphore(maxParallelHashes.coerceAtLeast(1))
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

        // 第二步：对大文件先做首尾 64KB 快速指纹，缩小真正需要全量读取的集合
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

                        // 对被首尾采样直接淘汰的唯一项提前记入进度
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

        // 第三步：对所有剩余候选者逐字节流式计算完整 SHA-256
        val hashPairs = coroutineScope {
            refinedBuckets.flatten().map { item ->
                async {
                    semaphore.withPermit {
                        ensureActive()
                        val sha256 = computeFullSha256(item)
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

        val groups = hashPairs
            .groupBy({ it.first }, { it.second })
            .entries
            .asSequence()
            .filter { it.value.size > 1 }
            .map { (sha256, groupItems) ->
                val sortedItems = sortGroupItems(groupItems)
                val keepId = pickRecommendedKeepId(sortedItems, keepStrategy)
                DuplicateGroup(
                    sha256 = sha256,
                    fileSizeBytes = sortedItems.first().sizeBytes,
                    items = sortedItems,
                    recommendedKeepId = keepId
                )
            }
            .sortedByDescending { it.reclaimableBytes }
            .toList()

        val reclaimable = groups.sumOf { it.reclaimableBytes }
        onProgress(
            ScanProgress(
                phase = ScanPhase.COMPLETED,
                totalPhotosInLibrary = total,
                candidateCount = totalCandidates,
                hashedCount = totalCandidates,
                duplicateGroupCount = groups.size,
                reclaimableBytes = reclaimable
            )
        )
        groups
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

    companion object {
        private const val STREAM_BUFFER_BYTES = 64 * 1024

        fun sortGroupItems(items: List<PhotoItem>): List<PhotoItem> {
            return items.sortedWith(
                compareByDescending<PhotoItem> { it.hasLocation }
                    .thenBy { it.isCameraFolder } // false(非相机整理相册) 排在 true(DCIM/Camera) 前面
                    .thenBy { it.isCopySuffixedName } // false(原名) 排在 true(带序号副本名) 前面
                    .thenBy { it.displayName.length }
                    .thenBy { it.effectiveTimestampMillis }
                    .thenBy { it.id }
            )
        }

        fun pickRecommendedKeepId(items: List<PhotoItem>, strategy: KeepStrategy): Long {
            require(items.isNotEmpty()) { "Duplicate group must not be empty" }
            val chosen = when (strategy) {
                KeepStrategy.CAMERA_FIRST -> items.minWith(
                    compareByDescending<PhotoItem> { it.hasLocation }
                        .thenBy { it.isCameraFolder } // 优先非 Camera 目录（已整理相册）
                        .thenBy { it.isCopySuffixedName } // 优先无数字序号后缀的原名
                        .thenBy { it.displayName.length }
                        .thenBy { it.effectiveTimestampMillis }
                        .thenBy { it.id }
                )
                KeepStrategy.EARLIEST -> items.minWith(
                    compareByDescending<PhotoItem> { it.hasLocation }
                        .thenBy { it.effectiveTimestampMillis }
                        .thenBy { it.isCameraFolder }
                        .thenBy { it.isCopySuffixedName }
                        .thenBy { it.id }
                )
                KeepStrategy.LATEST -> items.minWith(
                    compareByDescending<PhotoItem> { it.hasLocation }
                        .thenByDescending { it.effectiveTimestampMillis }
                        .thenBy { it.isCameraFolder }
                        .thenBy { it.isCopySuffixedName }
                        .thenByDescending { it.id }
                )
            }
            return chosen.id
        }

        /**
         * 按指定大组的自定义规则选择应保留的照片 ID。
         * @param alwaysPreferLocation 是否将“包含地点信息”作为绝对第一优先级
         */
        fun pickKeepIdByClusterRule(
            items: List<PhotoItem>,
            rule: ClusterRetentionRule,
            alwaysPreferLocation: Boolean = true
        ): Long {
            require(items.isNotEmpty()) { "Duplicate group must not be empty" }
            val locationComparator = if (alwaysPreferLocation) {
                compareByDescending<PhotoItem> { it.hasLocation }
            } else {
                Comparator<PhotoItem> { _, _ -> 0 }
            }

            val fullComparator = when (rule) {
                is ClusterRetentionRule.PreferFolder -> locationComparator
                    .thenByDescending { it.normalizedFolder.equals(rule.folderPath, ignoreCase = true) }
                    .thenBy { it.isCopySuffixedName }
                    .thenBy { it.displayName.length }
                    .thenBy { it.effectiveTimestampMillis }
                    .thenBy { it.id }

                ClusterRetentionRule.SmartDefault -> locationComparator
                    .thenBy { it.isCameraFolder }
                    .thenBy { it.isCopySuffixedName }
                    .thenBy { it.displayName.length }
                    .thenBy { it.effectiveTimestampMillis }
                    .thenBy { it.id }

                ClusterRetentionRule.OriginalFilename -> locationComparator
                    .thenBy { it.isCopySuffixedName }
                    .thenBy { it.displayName.length }
                    .thenBy { it.isCameraFolder }
                    .thenBy { it.effectiveTimestampMillis }
                    .thenBy { it.id }

                ClusterRetentionRule.Earliest -> locationComparator
                    .thenBy { it.effectiveTimestampMillis }
                    .thenBy { it.isCopySuffixedName }
                    .thenBy { it.id }

                ClusterRetentionRule.Latest -> locationComparator
                    .thenByDescending { it.effectiveTimestampMillis }
                    .thenBy { it.isCopySuffixedName }
                    .thenByDescending { it.id }
            }

            return items.minWith(fullComparator).id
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
