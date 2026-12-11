package com.photodedupe.app.ui

import android.app.Application
import android.content.IntentSender
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.photodedupe.app.data.AppTrashManager
import com.photodedupe.app.data.CachedScanSnapshot
import com.photodedupe.app.data.MediaStorePhotoRepository
import com.photodedupe.app.data.ScanResultCacheStore
import com.photodedupe.app.data.SuffixRenameTarget
import com.photodedupe.app.data.TrashedPhotoEntry
import com.photodedupe.app.engine.PhotoDedupeEngine
import com.photodedupe.app.engine.TrashAuditEngine
import com.photodedupe.app.engine.TrashAuditProgress
import com.photodedupe.app.engine.TrashAuditReport
import com.photodedupe.app.model.DuplicateGroup
import com.photodedupe.app.model.DuplicateMatchKind
import com.photodedupe.app.model.FolderClusterSection
import com.photodedupe.app.model.GroupSortOrder
import com.photodedupe.app.model.PhotoItem
import com.photodedupe.app.model.RetentionPipelineConfig
import com.photodedupe.app.model.ScanPhase
import com.photodedupe.app.model.ScanProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class PermissionAccessState {
    UNKNOWN,
    FULL_ACCESS,
    PARTIAL_ACCESS,
    DENIED
}

enum class CleanupPhase {
    IDLE,
    BACKING_UP,
    WAITING_SYSTEM_CONFIRM,
    FINALIZING
}

data class CleanupOperationState(
    val phase: CleanupPhase = CleanupPhase.IDLE,
    val completedFiles: Int = 0,
    val totalFiles: Int = 0,
    val copiedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val currentFileName: String = "",
    val isSystemTrashMode: Boolean = false,
    val needsManualResume: Boolean = false,
    val currentBatchIndex: Int = 1,
    val totalBatches: Int = 1
) {
    val isActive: Boolean
        get() = phase != CleanupPhase.IDLE

    val fraction: Float
        get() = when (phase) {
            CleanupPhase.IDLE -> 0f
            CleanupPhase.BACKING_UP -> when {
                totalBytes > 0L -> (copiedBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
                totalFiles > 0 -> (completedFiles.toFloat() / totalFiles.toFloat()).coerceIn(0f, 1f)
                else -> 0f
            }
            CleanupPhase.WAITING_SYSTEM_CONFIRM, CleanupPhase.FINALIZING -> 1f
        }
}

data class PreviewContext(
    val groupId: String,
    val initialPhotoId: Long
)

data class PhotoDedupeUiState(
    val permissionState: PermissionAccessState = PermissionAccessState.UNKNOWN,
    val scanProgress: ScanProgress = ScanProgress(),
    val includeCompressedDuplicates: Boolean = true,
    val includeVideos: Boolean = true,
    val lastScanTimestampMillis: Long? = null,
    val isRestoredFromCache: Boolean = false,
    val groups: List<DuplicateGroup> = emptyList(),
    val expandedClusterKeys: Set<String> = emptySet(),
    val clusterConfigs: Map<String, RetentionPipelineConfig> = emptyMap(),
    val globalConfig: RetentionPipelineConfig = RetentionPipelineConfig(),
    val selectedForDeletionIds: Set<Long> = emptySet(),
    val sortOrder: GroupSortOrder = GroupSortOrder.RECLAIMABLE_DESC,
    val moveToTrash: Boolean = true,
    val useSystemTrash: Boolean = false,
    val selectedGroupId: String? = null,
    val previewContext: PreviewContext? = null,
    val showDeleteConfirmDialog: Boolean = false,
    val showTrashBinDialog: Boolean = false,
    val trashEntries: List<TrashedPhotoEntry> = emptyList(),
    val isTrashOperationBusy: Boolean = false,
    val isTrashAuditing: Boolean = false,
    val trashAuditProgress: TrashAuditProgress = TrashAuditProgress(),
    val trashAuditReport: TrashAuditReport? = null,
    val cleanupOperation: CleanupOperationState = CleanupOperationState(),
    val pendingDeleteIntentSender: IntentSender? = null,
    val autoLaunchPendingDelete: Boolean = false,
    val pendingRenameIntentSender: IntentSender? = null,
    val autoLaunchPendingRename: Boolean = false,
    val bannerMessage: String? = null,
    val hasCompletedAtLeastOneScan: Boolean = false
) {
    val totalDuplicateExtraCount: Int
        get() = groups.sumOf { it.duplicateCount }

    val totalReclaimableBytes: Long
        get() = groups.sumOf { it.reclaimableBytes }

    val selectedDeletionItems: List<PhotoItem>
        get() = groups.flatMap { group ->
            group.items.filter { it.id in selectedForDeletionIds }
        }

    val selectedDeletionCount: Int
        get() = selectedDeletionItems.size

    val selectedDeletionBytes: Long
        get() = selectedDeletionItems.sumOf { it.sizeBytes }

    /**
     * 统计本次清理中，因对应分组开启了“自动去除保留照片后缀”开关而将被精简重命名的照片张数。
     */
    val pendingSuffixRenameCount: Int
        get() = computePendingSuffixRenameTargets().size

    fun computePendingSuffixRenameTargets(): List<SuffixRenameTarget> {
        val result = ArrayList<SuffixRenameTarget>()
        for (group in groups) {
            val config = clusterConfigs[group.folderClusterKey] ?: continue
            if (!config.stripSuffixOnKeptPhoto) continue
            val hasDeletionInGroup = group.items.any { it.id in selectedForDeletionIds }
            if (!hasDeletionInGroup) continue
            val keptItems = group.items.filterNot { it.id in selectedForDeletionIds }
            for (kept in keptItems) {
                if (kept.isCopySuffixedName && kept.strippedDisplayName != kept.displayName) {
                    result.add(SuffixRenameTarget(photo = kept, targetDisplayName = kept.strippedDisplayName))
                }
            }
        }
        return result
    }

    val activeDetailGroup: DuplicateGroup?
        get() = groups.firstOrNull { it.groupId == selectedGroupId } ?: groups.firstOrNull()

    /**
     * 按相册目录组合归类后的重复照片大组（按可释放空间降序排列）。
     */
    val folderClusters: List<FolderClusterSection>
        get() = groups
            .groupBy { it.folderClusterKey }
            .entries
            .map { (key, clusterGroups) ->
                val sample = clusterGroups.first()
                val mergedDisplayMap = buildMap {
                    clusterGroups.forEach { putAll(it.folderDisplayNames) }
                }
                FolderClusterSection(
                    clusterKey = key,
                    title = sample.folderClusterTitle,
                    distinctFolders = sample.distinctFolders,
                    folderDisplayNames = mergedDisplayMap,
                    groups = clusterGroups,
                    appliedConfig = clusterConfigs[key]
                )
            }
            .sortedByDescending { it.totalReclaimableBytes }
}

class PhotoDedupeViewModel(application: Application) : AndroidViewModel(application) {

    val repository = MediaStorePhotoRepository(application.applicationContext)
    val trashManager = AppTrashManager(application.applicationContext)
    private val cacheStore = ScanResultCacheStore(application.applicationContext)
    private val engine = PhotoDedupeEngine(repository.streamProvider)

    private val _uiState = MutableStateFlow(PhotoDedupeUiState())
    val uiState: StateFlow<PhotoDedupeUiState> = _uiState.asStateFlow()

    private var scanJob: Job? = null
    private var exifEnrichJob: Job? = null
    private var cacheSaveJob: Job? = null
    private var cleanupJob: Job? = null
    private var trashAuditJob: Job? = null
    private var hasValidatedRestoredCache = false
    private var pendingDeletionPhotoIds: Set<Long> = emptySet()
    private var pendingDeletionBytes: Long = 0L
    private var pendingUsedSystemTrash: Boolean = false
    private var pendingStagedTrashEntries: List<TrashedPhotoEntry> = emptyList()
    private var pendingSuffixRenameTargets: List<SuffixRenameTarget> = emptyList()
    private var remainingRenameBatches: ArrayDeque<List<SuffixRenameTarget>> = ArrayDeque()
    private var totalRenamedCountInRun: Int = 0

    // 大批量（> 1000 项）自动分批队列，绕开 Android MediaStore 单次 2000 URI 上限
    private var remainingCleanupBatches: ArrayDeque<List<PhotoItem>> = ArrayDeque()
    private var cleanupBatchNeedAppBackup: Boolean = false
    private var cleanupBatchUseSystemTrash: Boolean = false
    private var cleanupTotalBatches: Int = 1
    private var cleanupCurrentBatchIndex: Int = 1
    private var cleanupCompletedItemsTotal: Int = 0
    private var cleanupCompletedBytesTotal: Long = 0L

    init {
        viewModelScope.launch {
            trashManager.cleanupOrphanTempFiles()
        }
        refreshTrashEntries()
        restoreCachedScanSnapshot()
    }

    private fun restoreCachedScanSnapshot() {
        viewModelScope.launch {
            val cached = cacheStore.loadSnapshot() ?: return@launch
            if (scanJob?.isActive == true) return@launch

            val sortedGroups = sortGroups(cached.groups, cached.sortOrder)
            val clusterKeysBySize = sortedGroups
                .groupBy { it.folderClusterKey }
                .entries
                .sortedByDescending { entry -> entry.value.sumOf { it.reclaimableBytes } }
                .map { it.key }
            val defaultExpanded = if (clusterKeysBySize.size <= 3) {
                clusterKeysBySize.toSet()
            } else {
                clusterKeysBySize.take(1).toSet()
            }
            val validItemIds = sortedGroups.flatMap { g -> g.items.map { it.id } }.toSet()

            _uiState.update { state ->
                state.copy(
                    includeCompressedDuplicates = cached.includeCompressedDuplicates,
                    includeVideos = cached.includeVideos,
                    sortOrder = cached.sortOrder,
                    moveToTrash = cached.moveToTrash,
                    groups = sortedGroups,
                    expandedClusterKeys = defaultExpanded,
                    clusterConfigs = cached.clusterConfigs,
                    globalConfig = cached.globalConfig,
                    selectedForDeletionIds = cached.selectedForDeletionIds.intersect(validItemIds),
                    selectedGroupId = sortedGroups.firstOrNull()?.groupId,
                    lastScanTimestampMillis = cached.savedAtMillis,
                    isRestoredFromCache = true,
                    hasCompletedAtLeastOneScan = true,
                    scanProgress = ScanProgress(
                        phase = ScanPhase.COMPLETED,
                        totalPhotosInLibrary = cached.totalLibraryCount,
                        duplicateGroupCount = sortedGroups.size,
                        reclaimableBytes = sortedGroups.sumOf { it.reclaimableBytes }
                    )
                )
            }
            validateRestoredCacheIfPermitted()
        }
    }

    private fun validateRestoredCacheIfPermitted() {
        val currentState = _uiState.value
        if (hasValidatedRestoredCache || !currentState.isRestoredFromCache || currentState.groups.isEmpty()) return
        if (currentState.permissionState != PermissionAccessState.FULL_ACCESS &&
            currentState.permissionState != PermissionAccessState.PARTIAL_ACCESS
        ) {
            return
        }
        hasValidatedRestoredCache = true

        viewModelScope.launch {
            val existingIds = repository.queryExistingMediaIds(includeVideos = currentState.includeVideos)
            if (existingIds.isEmpty()) return@launch

            var changed = false
            _uiState.update { state ->
                val prunedGroups = state.groups.mapNotNull { group ->
                    val remaining = group.items.filter { it.id in existingIds }
                    if (remaining.size != group.items.size) changed = true
                    if (remaining.size <= 1) {
                        null
                    } else {
                        val activeCfg = state.clusterConfigs[group.folderClusterKey] ?: state.globalConfig
                        val decision = PhotoDedupeEngine.evaluateKeepDecision(
                            items = remaining,
                            config = activeCfg,
                            isCompressedGroup = group.matchKind == DuplicateMatchKind.COMPRESSED_SAME_FRAME
                        )
                        group.copy(
                            items = decision.orderedItems,
                            recommendedKeepId = decision.keepId,
                            keepReasonBadges = decision.reasonBadges
                        )
                    }
                }
                if (!changed) {
                    state
                } else {
                    val remainingIds = prunedGroups.flatMap { g -> g.items.map { it.id } }.toSet()
                    state.copy(
                        groups = prunedGroups,
                        selectedForDeletionIds = state.selectedForDeletionIds.intersect(remainingIds),
                        selectedGroupId = if (prunedGroups.any { it.groupId == state.selectedGroupId }) {
                            state.selectedGroupId
                        } else {
                            prunedGroups.firstOrNull()?.groupId
                        }
                    )
                }
            }
            if (changed) {
                persistCurrentSnapshot()
            }
        }
    }

    private fun persistCurrentSnapshot() {
        val state = _uiState.value
        if (!state.hasCompletedAtLeastOneScan) return
        val snapshot = CachedScanSnapshot(
            savedAtMillis = state.lastScanTimestampMillis ?: System.currentTimeMillis(),
            totalLibraryCount = state.scanProgress.totalPhotosInLibrary,
            includeCompressedDuplicates = state.includeCompressedDuplicates,
            includeVideos = state.includeVideos,
            sortOrder = state.sortOrder,
            moveToTrash = state.moveToTrash,
            groups = state.groups,
            clusterConfigs = state.clusterConfigs,
            globalConfig = state.globalConfig,
            selectedForDeletionIds = state.selectedForDeletionIds
        )
        cacheSaveJob?.cancel()
        cacheSaveJob = viewModelScope.launch {
            cacheStore.saveSnapshot(snapshot)
        }
    }

    fun refreshTrashEntries() {
        viewModelScope.launch {
            val entries = trashManager.loadTrashedEntries()
            _uiState.update { it.copy(trashEntries = entries) }
        }
    }

    fun openTrashBin() {
        refreshTrashEntries()
        _uiState.update { it.copy(showTrashBinDialog = true) }
    }

    fun closeTrashBin() {
        trashAuditJob?.cancel()
        trashAuditJob = null
        _uiState.update {
            it.copy(
                showTrashBinDialog = false,
                isTrashAuditing = false
            )
        }
    }

    /**
     * 执行回收站清空前 3 项安全校验（EXIF 完整度 / 地点信息 / 删大留小）。
     */
    fun runTrashSafetyAudit() {
        if (trashAuditJob?.isActive == true) return
        val entries = _uiState.value.trashEntries
        if (entries.isEmpty()) return

        trashAuditJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isTrashAuditing = true,
                    trashAuditProgress = TrashAuditProgress(checkedCount = 0, totalCount = entries.size),
                    trashAuditReport = null
                )
            }
            try {
                val cachedFps = cacheStore.loadFingerprints()
                val report = TrashAuditEngine.auditTrashEntries(
                    entries = entries,
                    trashManager = trashManager,
                    repository = repository,
                    cachedGalleryFingerprints = cachedFps,
                    onProgress = { progress ->
                        _uiState.update { it.copy(trashAuditProgress = progress) }
                    }
                )
                _uiState.update {
                    it.copy(
                        isTrashAuditing = false,
                        trashAuditReport = report
                    )
                }
            } catch (_: CancellationException) {
                _uiState.update { it.copy(isTrashAuditing = false) }
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isTrashAuditing = false,
                        bannerMessage = "校验失败：${t.localizedMessage ?: "未知错误"}"
                    )
                }
            }
        }
    }

    fun cancelTrashSafetyAudit() {
        trashAuditJob?.cancel()
        trashAuditJob = null
        _uiState.update { it.copy(isTrashAuditing = false) }
    }

    fun updatePermissionState(state: PermissionAccessState) {
        _uiState.update { it.copy(permissionState = state) }
        validateRestoredCacheIfPermitted()
    }

    fun setIncludeCompressedDuplicates(enabled: Boolean) {
        _uiState.update { it.copy(includeCompressedDuplicates = enabled) }
        persistCurrentSnapshot()
    }

    fun setIncludeVideos(enabled: Boolean) {
        _uiState.update { it.copy(includeVideos = enabled) }
        persistCurrentSnapshot()
    }

    fun startScan() {
        if (scanJob?.isActive == true) return
        val currentPermission = _uiState.value.permissionState
        if (currentPermission == PermissionAccessState.DENIED ||
            currentPermission == PermissionAccessState.UNKNOWN
        ) {
            _uiState.update { it.copy(bannerMessage = "请先授予访问手机照片的权限") }
            return
        }

        scanJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    scanProgress = ScanProgress(phase = ScanPhase.QUERYING_MEDIASTORE),
                    bannerMessage = null
                )
            }

            try {
                val includeVideos = _uiState.value.includeVideos
                val mediaItems = repository.queryAllMedia(includeVideos = includeVideos)
                val includeCompressed = _uiState.value.includeCompressedDuplicates
                val defaultCfg = _uiState.value.globalConfig
                val fingerprintCache = cacheStore.loadFingerprints().toMutableMap()
                val rawGroups = engine.findDuplicates(
                    photos = mediaItems,
                    defaultConfig = defaultCfg,
                    includeMetadataDiffAndCompressed = includeCompressed,
                    fingerprintCache = fingerprintCache,
                    onProgress = { progress ->
                        _uiState.update { it.copy(scanProgress = progress) }
                    }
                )
                // 仅保留当前设备仍存在的媒体指纹，防止增量缓存无限增长
                val liveIds = mediaItems.mapTo(HashSet(mediaItems.size)) { it.id }
                val prunedFingerprints = fingerprintCache.filterKeys { it in liveIds }
                cacheStore.saveFingerprints(prunedFingerprints)

                val initialSortedGroups = sortGroups(rawGroups, _uiState.value.sortOrder)
                val scanFinishedAt = System.currentTimeMillis()

                val clusterKeysBySize = initialSortedGroups
                    .groupBy { it.folderClusterKey }
                    .entries
                    .sortedByDescending { entry -> entry.value.sumOf { it.reclaimableBytes } }
                    .map { it.key }
                val defaultExpanded = if (clusterKeysBySize.size <= 3) {
                    clusterKeysBySize.toSet()
                } else {
                    clusterKeysBySize.take(1).toSet()
                }

                val videoGroupCount = initialSortedGroups.count { it.isVideoGroup }
                val mediaLabel = if (includeVideos) "照片与视频" else "照片"

                // 严格不默认勾选，由用户按各分组独立设定规则（或主动点全局套用）
                _uiState.update { state ->
                    state.copy(
                        groups = initialSortedGroups,
                        expandedClusterKeys = defaultExpanded,
                        clusterConfigs = emptyMap(),
                        selectedForDeletionIds = emptySet(),
                        selectedGroupId = initialSortedGroups.firstOrNull()?.groupId,
                        lastScanTimestampMillis = scanFinishedAt,
                        isRestoredFromCache = false,
                        hasCompletedAtLeastOneScan = true,
                        bannerMessage = if (initialSortedGroups.isEmpty()) {
                            "共检查 ${mediaItems.size} 个$mediaLabel，未发现重复内容"
                        } else if (videoGroupCount > 0) {
                            "发现 ${clusterKeysBySize.size} 个分组（共 ${initialSortedGroups.size} 组，含 $videoGroupCount 组视频）"
                        } else {
                            "发现 ${clusterKeysBySize.size} 个相册分组（共 ${initialSortedGroups.size} 组重复），请按需为各组设定保留规则"
                        }
                    )
                }
                persistCurrentSnapshot()

                // 后台异步补充照片 EXIF 与视频 GPS/原始拍摄时间，并持久化更新后的快照
                if (initialSortedGroups.isNotEmpty()) {
                    exifEnrichJob?.cancel()
                    exifEnrichJob = viewModelScope.launch {
                        val enriched = repository.enrichGroupsWithExif(initialSortedGroups) { clusterKey ->
                            _uiState.value.clusterConfigs[clusterKey] ?: _uiState.value.globalConfig
                        }
                        _uiState.update { current ->
                            val currentIdsByGroup = current.groups.associate { g ->
                                g.groupId to g.items.map { it.id }.toSet()
                            }
                            val newSelected = current.selectedForDeletionIds.toMutableSet()
                            val merged = enriched.mapNotNull { enrichedGroup ->
                                val remainingIds = currentIdsByGroup[enrichedGroup.groupId] ?: return@mapNotNull null
                                val filteredItems = enrichedGroup.items.filter { it.id in remainingIds }
                                if (filteredItems.size <= 1) {
                                    null
                                } else {
                                    val clusterCfg = current.clusterConfigs[enrichedGroup.folderClusterKey]
                                    val activeCfg = clusterCfg ?: current.globalConfig
                                    val decision = PhotoDedupeEngine.evaluateKeepDecision(
                                        items = filteredItems,
                                        config = activeCfg,
                                        isCompressedGroup = enrichedGroup.matchKind == DuplicateMatchKind.COMPRESSED_SAME_FRAME
                                    )
                                    if (clusterCfg != null) {
                                        filteredItems.forEach { item -> newSelected.remove(item.id) }
                                        filteredItems.forEach { item ->
                                            if (item.id != decision.keepId) newSelected.add(item.id)
                                        }
                                    }
                                    enrichedGroup.copy(
                                        items = decision.orderedItems,
                                        recommendedKeepId = decision.keepId,
                                        keepReasonBadges = decision.reasonBadges
                                    )
                                }
                            }
                            current.copy(
                                groups = sortGroups(merged, current.sortOrder),
                                selectedForDeletionIds = newSelected
                            )
                        }
                        persistCurrentSnapshot()
                    }
                }
            } catch (_: CancellationException) {
                _uiState.update {
                    it.copy(scanProgress = ScanProgress(phase = ScanPhase.CANCELLED))
                }
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        scanProgress = ScanProgress(phase = ScanPhase.IDLE),
                        bannerMessage = "扫描出错：${t.localizedMessage ?: "未知错误"}"
                    )
                }
            }
        }
    }

    fun cancelScan() {
        scanJob?.cancel()
        scanJob = null
        exifEnrichJob?.cancel()
        exifEnrichJob = null
    }

    fun changeSortOrder(sortOrder: GroupSortOrder) {
        _uiState.update { state ->
            state.copy(
                sortOrder = sortOrder,
                groups = sortGroups(state.groups, sortOrder)
            )
        }
        persistCurrentSnapshot()
    }

    fun setMoveToTrash(moveToTrash: Boolean) {
        _uiState.update { it.copy(moveToTrash = moveToTrash) }
        persistCurrentSnapshot()
    }

    fun setUseSystemTrash(useSystemTrash: Boolean) {
        _uiState.update { it.copy(useSystemTrash = useSystemTrash) }
    }

    fun selectGroupForDetail(groupId: String) {
        _uiState.update { it.copy(selectedGroupId = groupId) }
    }

    fun openPreview(groupId: String, photoId: Long) {
        _uiState.update {
            it.copy(previewContext = PreviewContext(groupId = groupId, initialPhotoId = photoId))
        }
    }

    fun closePreview() {
        _uiState.update { it.copy(previewContext = null) }
    }

    fun clearAllSelection() {
        _uiState.update {
            it.copy(
                selectedForDeletionIds = emptySet(),
                clusterConfigs = emptyMap(),
                bannerMessage = "已清空全部勾选"
            )
        }
        persistCurrentSnapshot()
    }

    fun toggleClusterExpanded(clusterKey: String) {
        _uiState.update { state ->
            val next = if (clusterKey in state.expandedClusterKeys) {
                state.expandedClusterKeys - clusterKey
            } else {
                state.expandedClusterKeys + clusterKey
            }
            state.copy(expandedClusterKeys = next)
        }
    }

    /**
     * 为单个“相册组合大组”独立应用 4 维优先级保留配置，仅影响该分组内的推荐项与勾选状态。
     */
    fun applyClusterConfig(clusterKey: String, config: RetentionPipelineConfig) {
        _uiState.update { state ->
            val targetGroups = state.groups.filter { it.folderClusterKey == clusterKey }
            if (targetGroups.isEmpty()) return@update state

            val targetAllIds = targetGroups.flatMap { g -> g.items.map { it.id } }.toSet()
            val newSelectedForCluster = HashSet<Long>()

            val updatedGroups = state.groups.map { group ->
                if (group.folderClusterKey != clusterKey) {
                    group
                } else {
                    val decision = PhotoDedupeEngine.evaluateKeepDecision(
                        items = group.items,
                        config = config,
                        isCompressedGroup = group.matchKind == DuplicateMatchKind.COMPRESSED_SAME_FRAME
                    )
                    decision.orderedItems.forEach { item ->
                        if (item.id != decision.keepId) {
                            newSelectedForCluster.add(item.id)
                        }
                    }
                    group.copy(
                        items = decision.orderedItems,
                        recommendedKeepId = decision.keepId,
                        keepReasonBadges = decision.reasonBadges
                    )
                }
            }

            val mergedSelection = (state.selectedForDeletionIds - targetAllIds) + newSelectedForCluster
            state.copy(
                groups = updatedGroups,
                selectedForDeletionIds = mergedSelection,
                clusterConfigs = state.clusterConfigs + (clusterKey to config),
                expandedClusterKeys = state.expandedClusterKeys + clusterKey,
                bannerMessage = "已为本组应用规则，勾选 ${newSelectedForCluster.size} 张待清理"
            )
        }
        persistCurrentSnapshot()
    }

    /**
     * 全局批量套用 4 维优先级配置：可选择“仅套用到尚未设定规则的分组”或“覆盖全部分组”。
     */
    fun applyGlobalConfig(
        config: RetentionPipelineConfig,
        onlyUnconfiguredClusters: Boolean
    ) {
        _uiState.update { state ->
            val allClusterKeys = state.groups.map { it.folderClusterKey }.distinct()
            val targetKeys = if (onlyUnconfiguredClusters) {
                allClusterKeys.filter { it !in state.clusterConfigs }.toSet()
            } else {
                allClusterKeys.toSet()
            }

            if (targetKeys.isEmpty()) {
                return@update state.copy(
                    globalConfig = config,
                    bannerMessage = "所有分组均已单独设定过规则，未做覆盖"
                )
            }

            val updatedConfigs = state.clusterConfigs.toMutableMap()
            targetKeys.forEach { key -> updatedConfigs[key] = config }

            val targetAllIds = state.groups
                .filter { it.folderClusterKey in targetKeys }
                .flatMap { g -> g.items.map { it.id } }
                .toSet()
            val newSelectedForTargets = HashSet<Long>()

            val updatedGroups = state.groups.map { group ->
                if (group.folderClusterKey !in targetKeys) {
                    group
                } else {
                    val decision = PhotoDedupeEngine.evaluateKeepDecision(
                        items = group.items,
                        config = config,
                        isCompressedGroup = group.matchKind == DuplicateMatchKind.COMPRESSED_SAME_FRAME
                    )
                    decision.orderedItems.forEach { item ->
                        if (item.id != decision.keepId) {
                            newSelectedForTargets.add(item.id)
                        }
                    }
                    group.copy(
                        items = decision.orderedItems,
                        recommendedKeepId = decision.keepId,
                        keepReasonBadges = decision.reasonBadges
                    )
                }
            }

            val mergedSelection = (state.selectedForDeletionIds - targetAllIds) + newSelectedForTargets
            state.copy(
                globalConfig = config,
                groups = updatedGroups,
                clusterConfigs = updatedConfigs,
                selectedForDeletionIds = mergedSelection,
                bannerMessage = "已为 ${targetKeys.size} 个分组套用全局规则，共勾选 ${newSelectedForTargets.size} 张待清理"
            )
        }
        persistCurrentSnapshot()
    }

    fun clearClusterSelection(clusterKey: String) {
        _uiState.update { state ->
            val targetIds = state.groups
                .filter { it.folderClusterKey == clusterKey }
                .flatMap { g -> g.items.map { it.id } }
                .toSet()
            state.copy(
                selectedForDeletionIds = state.selectedForDeletionIds - targetIds,
                clusterConfigs = state.clusterConfigs - clusterKey,
                bannerMessage = "已清空该分组勾选"
            )
        }
        persistCurrentSnapshot()
    }

    fun togglePhotoSelection(groupId: String, photoId: Long) {
        _uiState.update { state ->
            val group = state.groups.firstOrNull { it.groupId == groupId } ?: return@update state
            val current = state.selectedForDeletionIds
            if (photoId in current) {
                state.copy(selectedForDeletionIds = current - photoId)
            } else {
                val alreadySelectedInGroup = group.items.count { it.id in current }
                if (alreadySelectedInGroup + 1 >= group.items.size) {
                    state.copy(
                        bannerMessage = "每组至少保留 1 张照片；如需清理此张，请先取消勾选同组其他照片"
                    )
                } else {
                    state.copy(selectedForDeletionIds = current + photoId)
                }
            }
        }
        persistCurrentSnapshot()
    }

    /**
     * 一键指定本组“仅保留这一张”，其余同组副本全部加入待清理列表。
     */
    fun keepOnlyThisPhoto(groupId: String, keepPhotoId: Long) {
        _uiState.update { state ->
            val group = state.groups.firstOrNull { it.groupId == groupId } ?: return@update state
            val groupIds = group.items.map { it.id }.toSet()
            val updatedSelection = (state.selectedForDeletionIds - groupIds) + (groupIds - keepPhotoId)
            val updatedGroups = state.groups.map {
                if (it.groupId == groupId) {
                    it.copy(
                        recommendedKeepId = keepPhotoId,
                        keepReasonBadges = listOf("手动保留")
                    )
                } else {
                    it
                }
            }
            state.copy(
                groups = updatedGroups,
                selectedForDeletionIds = updatedSelection
            )
        }
        persistCurrentSnapshot()
    }

    fun requestDeleteConfirmation() {
        if (_uiState.value.selectedDeletionCount == 0) {
            _uiState.update { it.copy(bannerMessage = "请先为分组设定规则或手动勾选待清理照片") }
            return
        }
        _uiState.update { it.copy(showDeleteConfirmDialog = true) }
    }

    fun dismissDeleteConfirmation() {
        _uiState.update { it.copy(showDeleteConfirmDialog = false) }
    }

    fun prepareSystemDelete(useSystemTrashOverride: Boolean? = null) {
        if (cleanupJob?.isActive == true) return
        val state = _uiState.value
        val items = state.selectedDeletionItems
        if (items.isEmpty()) return

        val effectiveSystemTrash = state.moveToTrash && (useSystemTrashOverride ?: state.useSystemTrash)
        val needAppBackup = state.moveToTrash && !effectiveSystemTrash
        val totalBytes = items.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        val renameTargets = state.computePendingSuffixRenameTargets()

        // 备份超大文件前先校验剩余磁盘空间（按单批或总计校验）
        if (needAppBackup) {
            val available = trashManager.getAvailableStorageBytes()
            val safetyMargin = 200L * 1024L * 1024L
            if (available < totalBytes + safetyMargin) {
                _uiState.update {
                    it.copy(
                        showDeleteConfirmDialog = false,
                        bannerMessage = "剩余存储空间不足（需约 ${formatBytes(totalBytes)}，当前可用 ${formatBytes(available)}），请改用「系统相册回收站」秒级移入"
                    )
                }
                return
            }
        }

        val batches = items.chunked(MAX_MEDIASTORE_BATCH_SIZE)
        remainingCleanupBatches = ArrayDeque(batches)
        cleanupBatchNeedAppBackup = needAppBackup
        cleanupBatchUseSystemTrash = effectiveSystemTrash
        cleanupTotalBatches = batches.size
        cleanupCurrentBatchIndex = 0
        cleanupCompletedItemsTotal = 0
        cleanupCompletedBytesTotal = 0L

        remainingRenameBatches = ArrayDeque(renameTargets.chunked(MAX_MEDIASTORE_BATCH_SIZE))
        totalRenamedCountInRun = 0

        _uiState.update {
            it.copy(
                showDeleteConfirmDialog = false,
                useSystemTrash = useSystemTrashOverride ?: it.useSystemTrash
            )
        }

        launchNextCleanupBatch(isFirstBatch = true)
    }

    private fun launchNextCleanupBatch(isFirstBatch: Boolean) {
        val batchItems = remainingCleanupBatches.removeFirstOrNull()
        if (batchItems == null) {
            finishAllCleanupBatches()
            return
        }

        cleanupCurrentBatchIndex++
        val batchBytes = batchItems.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        val needAppBackup = cleanupBatchNeedAppBackup
        val effectiveSystemTrash = cleanupBatchUseSystemTrash

        _uiState.update {
            it.copy(
                isTrashOperationBusy = true,
                cleanupOperation = if (needAppBackup) {
                    CleanupOperationState(
                        phase = CleanupPhase.BACKING_UP,
                        completedFiles = 0,
                        totalFiles = batchItems.size,
                        copiedBytes = 0L,
                        totalBytes = batchBytes,
                        currentFileName = batchItems.first().displayName,
                        isSystemTrashMode = false,
                        needsManualResume = false,
                        currentBatchIndex = cleanupCurrentBatchIndex,
                        totalBatches = cleanupTotalBatches
                    )
                } else {
                    CleanupOperationState(
                        phase = CleanupPhase.WAITING_SYSTEM_CONFIRM,
                        completedFiles = batchItems.size,
                        totalFiles = batchItems.size,
                        copiedBytes = batchBytes,
                        totalBytes = batchBytes,
                        isSystemTrashMode = effectiveSystemTrash,
                        needsManualResume = false,
                        currentBatchIndex = cleanupCurrentBatchIndex,
                        totalBatches = cleanupTotalBatches
                    )
                }
            )
        }

        cleanupJob = viewModelScope.launch {
            try {
                // 首批等待确认弹窗退场动画，后续批次留短暂缓冲避免窗口闪烁
                delay(if (isFirstBatch) 160L else 120L)
                // 记录每张待删照片对应的同组保留照片 ID，便于回收站安全校验精确直连
                val currentStateSnapshot = _uiState.value
                val keptIdByDeletedId = HashMap<Long, Long>(batchItems.size)
                if (needAppBackup) {
                    val selectedSet = currentStateSnapshot.selectedForDeletionIds
                    for (group in currentStateSnapshot.groups) {
                        val kept = group.items.firstOrNull { it.id !in selectedSet }
                            ?: group.items.firstOrNull { it.id == group.recommendedKeepId }
                            ?: continue
                        for (item in group.items) {
                            if (item.id != kept.id) {
                                keptIdByDeletedId[item.id] = kept.id
                            }
                        }
                    }
                }

                val staged = if (needAppBackup) {
                    trashManager.stageBackupForItems(
                        items = batchItems,
                        keptIdByDeletedId = keptIdByDeletedId
                    ) { progress ->
                        _uiState.update { current ->
                            if (current.cleanupOperation.phase == CleanupPhase.BACKING_UP) {
                                current.copy(
                                    cleanupOperation = current.cleanupOperation.copy(
                                        completedFiles = progress.completedFiles,
                                        totalFiles = progress.totalFiles,
                                        copiedBytes = progress.copiedBytes,
                                        totalBytes = progress.totalBytes,
                                        currentFileName = progress.currentFileName
                                    )
                                )
                            } else {
                                current
                            }
                        }
                    }
                } else {
                    emptyList()
                }

                if (needAppBackup && staged.size != batchItems.size) {
                    trashManager.discardStagedEntries(staged)
                    remainingCleanupBatches.clear()
                    remainingRenameBatches.clear()
                    _uiState.update {
                        it.copy(
                            isTrashOperationBusy = false,
                            cleanupOperation = CleanupOperationState(),
                            bannerMessage = "部分文件备份到应用回收站失败，已中止删除以保护数据安全"
                        )
                    }
                    return@launch
                }

                pendingDeletionPhotoIds = batchItems.map { it.id }.toSet()
                pendingDeletionBytes = batchBytes
                pendingUsedSystemTrash = effectiveSystemTrash
                pendingStagedTrashEntries = staged

                val uris = batchItems.map { Uri.parse(it.contentUri) }
                val sender = if (effectiveSystemTrash) {
                    repository.createTrashIntentSender(uris)
                } else {
                    repository.createPermanentDeleteIntentSender(uris)
                }

                _uiState.update {
                    it.copy(
                        isTrashOperationBusy = false,
                        cleanupOperation = it.cleanupOperation.copy(
                            phase = CleanupPhase.WAITING_SYSTEM_CONFIRM,
                            completedFiles = batchItems.size,
                            copiedBytes = batchBytes,
                            needsManualResume = false
                        ),
                        pendingDeleteIntentSender = sender,
                        autoLaunchPendingDelete = true
                    )
                }
            } catch (_: CancellationException) {
                pendingStagedTrashEntries = emptyList()
                remainingCleanupBatches.clear()
                remainingRenameBatches.clear()
                _uiState.update {
                    it.copy(
                        isTrashOperationBusy = false,
                        cleanupOperation = CleanupOperationState(),
                        pendingDeleteIntentSender = null,
                        autoLaunchPendingDelete = false,
                        bannerMessage = if (cleanupCompletedItemsTotal > 0) {
                            "已移入前 $cleanupCompletedItemsTotal 项，剩余批次已取消"
                        } else {
                            "已取消移入回收站，原文件未做改动"
                        }
                    )
                }
            } catch (t: Throwable) {
                trashManager.discardStagedEntries(pendingStagedTrashEntries)
                pendingStagedTrashEntries = emptyList()
                remainingCleanupBatches.clear()
                remainingRenameBatches.clear()
                _uiState.update {
                    it.copy(
                        isTrashOperationBusy = false,
                        cleanupOperation = CleanupOperationState(),
                        pendingDeleteIntentSender = null,
                        autoLaunchPendingDelete = false,
                        bannerMessage = "准备清理失败：${t.localizedMessage ?: "未知错误"}"
                    )
                }
            }
        }
    }

    private fun finishAllCleanupBatches() {
        val totalItems = cleanupCompletedItemsTotal
        val totalBytes = cleanupCompletedBytesTotal
        val usedSystemTrash = cleanupBatchUseSystemTrash
        val usedAppTrash = cleanupBatchNeedAppBackup
        cleanupCompletedItemsTotal = 0
        cleanupCompletedBytesTotal = 0L

        val summary = when {
            usedSystemTrash ->
                "移入系统相册回收站成功：共 $totalItems 项（${formatBytes(totalBytes)}），30 天内可在系统相册恢复"
            usedAppTrash ->
                "移入应用回收站成功：共 $totalItems 项（${formatBytes(totalBytes)}），可随时在右上角恢复"
            else ->
                "已永久删除共 $totalItems 项，释放 ${formatBytes(totalBytes)}"
        }

        _uiState.update {
            it.copy(
                isTrashOperationBusy = false,
                cleanupOperation = CleanupOperationState(),
                bannerMessage = summary
            )
        }

        launchNextSuffixRenameBatch()
    }

    private fun launchNextSuffixRenameBatch() {
        val nextBatch = remainingRenameBatches.removeFirstOrNull()
        if (nextBatch == null) {
            if (totalRenamedCountInRun > 0) {
                val count = totalRenamedCountInRun
                totalRenamedCountInRun = 0
                _uiState.update {
                    it.copy(bannerMessage = "已同步将 $count 项保留文件精简命名（去除附件后缀）")
                }
            }
            return
        }
        pendingSuffixRenameTargets = nextBatch
        runCatching {
            val uris = nextBatch.map { Uri.parse(it.photo.contentUri) }
            val writeSender = repository.createWriteIntentSender(uris)
            _uiState.update {
                it.copy(
                    pendingRenameIntentSender = writeSender,
                    autoLaunchPendingRename = true
                )
            }
        }.onFailure {
            pendingSuffixRenameTargets = emptyList()
            remainingRenameBatches.clear()
        }
    }

    /**
     * 前台 Activity 成功拉起待确认的删除弹窗后调用，避免重复自动弹出，但保留 IntentSender 供异常时手动重试。
     */
    fun markPendingDeleteAutoLaunched() {
        _uiState.update { it.copy(autoLaunchPendingDelete = false) }
    }

    /**
     * 用户切回前台后可手动一键再次触发系统确认弹窗（无需重新拷贝 14GB 备份）。
     */
    fun retryLaunchPendingSystemDelete() {
        if (_uiState.value.pendingDeleteIntentSender != null) {
            _uiState.update {
                it.copy(
                    cleanupOperation = it.cleanupOperation.copy(needsManualResume = false),
                    autoLaunchPendingDelete = true
                )
            }
        }
    }

    /**
     * 取消正在进行的备份或等待确认流程，并立即清理临时备份文件。
     */
    fun cancelOngoingCleanup() {
        cleanupJob?.cancel()
        cleanupJob = null
        val stagedToDiscard = pendingStagedTrashEntries
        pendingDeletionPhotoIds = emptySet()
        pendingDeletionBytes = 0L
        pendingUsedSystemTrash = false
        pendingStagedTrashEntries = emptyList()
        pendingSuffixRenameTargets = emptyList()
        remainingCleanupBatches.clear()
        remainingRenameBatches.clear()

        if (stagedToDiscard.isNotEmpty()) {
            viewModelScope.launch {
                trashManager.discardStagedEntries(stagedToDiscard)
            }
        }
        val doneBeforeCancel = cleanupCompletedItemsTotal
        cleanupCompletedItemsTotal = 0
        cleanupCompletedBytesTotal = 0L
        _uiState.update {
            it.copy(
                isTrashOperationBusy = false,
                cleanupOperation = CleanupOperationState(),
                pendingDeleteIntentSender = null,
                autoLaunchPendingDelete = false,
                bannerMessage = if (doneBeforeCancel > 0) {
                    "已完成前 $doneBeforeCancel 项，后续批次已取消并清理临时备份"
                } else {
                    "已取消清理，临时备份已自动清理，原文件未受影响"
                }
            )
        }
    }

    fun onSystemDeleteResult(granted: Boolean) {
        if (!granted) {
            if (pendingStagedTrashEntries.isNotEmpty() && _uiState.value.pendingDeleteIntentSender != null) {
                _uiState.update {
                    it.copy(
                        isTrashOperationBusy = false,
                        autoLaunchPendingDelete = false,
                        cleanupOperation = it.cleanupOperation.copy(
                            phase = CleanupPhase.WAITING_SYSTEM_CONFIRM,
                            needsManualResume = true
                        ),
                        bannerMessage = "系统确认未完成，原文件尚未移出；可在底部点击“继续确认”或“取消”"
                    )
                }
                return
            }
            pendingDeletionPhotoIds = emptySet()
            pendingDeletionBytes = 0L
            pendingUsedSystemTrash = false
            pendingSuffixRenameTargets = emptyList()
            remainingCleanupBatches.clear()
            remainingRenameBatches.clear()
            val doneBeforeCancel = cleanupCompletedItemsTotal
            cleanupCompletedItemsTotal = 0
            cleanupCompletedBytesTotal = 0L
            _uiState.update {
                it.copy(
                    isTrashOperationBusy = false,
                    cleanupOperation = CleanupOperationState(),
                    pendingDeleteIntentSender = null,
                    autoLaunchPendingDelete = false,
                    bannerMessage = if (doneBeforeCancel > 0) {
                        "已完成前 $doneBeforeCancel 项，剩余批次已取消"
                    } else {
                        "已取消清理操作，未删除任何文件"
                    }
                )
            }
            return
        }

        val deletedIds = pendingDeletionPhotoIds
        val freedBytes = pendingDeletionBytes
        val stagedEntries = pendingStagedTrashEntries
        pendingDeletionPhotoIds = emptySet()
        pendingDeletionBytes = 0L
        pendingStagedTrashEntries = emptyList()

        // 用户点击系统“允许”后立即在底部栏展示内联 Loading（无额外弹窗），直到提交索引与列表刷新全部完成
        _uiState.update {
            it.copy(
                isTrashOperationBusy = true,
                pendingDeleteIntentSender = null,
                autoLaunchPendingDelete = false,
                cleanupOperation = it.cleanupOperation.copy(
                    phase = CleanupPhase.FINALIZING,
                    needsManualResume = false
                )
            )
        }

        viewModelScope.launch {
            val updatedTrash = if (stagedEntries.isNotEmpty()) {
                trashManager.commitStagedEntries(stagedEntries)
            } else {
                _uiState.value.trashEntries
            }

            val currentSnapshot = _uiState.value
            val updatedGroups = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                currentSnapshot.groups.mapNotNull { group ->
                    val remaining = group.items.filterNot { it.id in deletedIds }
                    if (remaining.size <= 1) {
                        null
                    } else {
                        val activeCfg = currentSnapshot.clusterConfigs[group.folderClusterKey] ?: currentSnapshot.globalConfig
                        val decision = PhotoDedupeEngine.evaluateKeepDecision(
                            items = remaining,
                            config = activeCfg,
                            isCompressedGroup = group.matchKind == DuplicateMatchKind.COMPRESSED_SAME_FRAME
                        )
                        group.copy(
                            items = decision.orderedItems,
                            recommendedKeepId = decision.keepId,
                            keepReasonBadges = decision.reasonBadges
                        )
                    }
                }
            }

            cleanupCompletedItemsTotal += deletedIds.size
            cleanupCompletedBytesTotal += freedBytes

            _uiState.update { state ->
                val updatedSelected = state.selectedForDeletionIds - deletedIds
                val activeId = if (updatedGroups.any { it.groupId == state.selectedGroupId }) {
                    state.selectedGroupId
                } else {
                    updatedGroups.firstOrNull()?.groupId
                }
                state.copy(
                    groups = updatedGroups,
                    selectedForDeletionIds = updatedSelected,
                    selectedGroupId = activeId,
                    previewContext = null,
                    trashEntries = updatedTrash
                )
            }
            persistCurrentSnapshot()

            // 若还有后续批次，自动无缝继续下一批；否则收尾提示并执行可选去后缀重命名
            if (remainingCleanupBatches.isNotEmpty()) {
                launchNextCleanupBatch(isFirstBatch = false)
            } else {
                finishAllCleanupBatches()
            }
        }
    }

    fun markPendingRenameAutoLaunched() {
        _uiState.update { it.copy(autoLaunchPendingRename = false) }
    }

    fun onSuffixRenameWriteResult(granted: Boolean) {
        val targets = pendingSuffixRenameTargets
        pendingSuffixRenameTargets = emptyList()
        _uiState.update {
            it.copy(
                pendingRenameIntentSender = null,
                autoLaunchPendingRename = false
            )
        }
        if (!granted || targets.isEmpty()) {
            remainingRenameBatches.clear()
            return
        }

        viewModelScope.launch {
            val renamedCount = repository.renamePhotosStripSuffix(targets)
            totalRenamedCountInRun += renamedCount
            launchNextSuffixRenameBatch()
        }
    }

    fun restoreTrashEntries(entries: List<TrashedPhotoEntry>) {
        if (entries.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isTrashOperationBusy = true) }
            val restored = trashManager.restoreEntries(entries)
            val remaining = trashManager.loadTrashedEntries()
            val restoredIds = entries.mapTo(HashSet()) { it.trashId }
            _uiState.update { state ->
                val updatedReport = state.trashAuditReport?.let { report ->
                    report.copy(findings = report.findings.filterNot { it.entry.trashId in restoredIds })
                }
                state.copy(
                    trashEntries = remaining,
                    trashAuditReport = updatedReport,
                    isTrashOperationBusy = false,
                    bannerMessage = if (restored > 0) {
                        "已无损恢复 $restored 项回原相册"
                    } else {
                        "恢复失败，请检查存储权限或剩余空间"
                    }
                )
            }
        }
    }

    fun permanentlyDeleteTrashEntries(entries: List<TrashedPhotoEntry>) {
        if (entries.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isTrashOperationBusy = true) }
            val freed = trashManager.permanentlyDeleteEntries(entries)
            val remaining = trashManager.loadTrashedEntries()
            val deletedIds = entries.mapTo(HashSet()) { it.trashId }
            _uiState.update { state ->
                val updatedReport = if (remaining.isEmpty()) {
                    null
                } else {
                    state.trashAuditReport?.let { report ->
                        report.copy(findings = report.findings.filterNot { it.entry.trashId in deletedIds })
                    }
                }
                state.copy(
                    trashEntries = remaining,
                    trashAuditReport = updatedReport,
                    isTrashOperationBusy = false,
                    bannerMessage = "已彻底清理 ${entries.size} 项回收站文件，释放 ${formatBytes(freed)}"
                )
            }
        }
    }

    fun clearBannerMessage() {
        _uiState.update { it.copy(bannerMessage = null) }
    }

    override fun onCleared() {
        super.onCleared()
        repository.clearThumbnailCache()
    }

    private fun sortGroups(
        groups: List<DuplicateGroup>,
        sortOrder: GroupSortOrder
    ): List<DuplicateGroup> {
        return when (sortOrder) {
            GroupSortOrder.RECLAIMABLE_DESC -> groups.sortedByDescending { it.reclaimableBytes }
            GroupSortOrder.COUNT_DESC -> groups.sortedWith(
                compareByDescending<DuplicateGroup> { it.items.size }
                    .thenByDescending { it.reclaimableBytes }
            )
            GroupSortOrder.FILE_SIZE_DESC -> groups.sortedByDescending { it.fileSizeBytes }
        }
    }

    companion object {
        // Android MediaStore 单次请求上限约 2000 URI，按 1000 项安全分批避免系统报错
        const val MAX_MEDIASTORE_BATCH_SIZE = 1000
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        bytes >= gb -> String.format("%.2f GB", bytes / gb)
        bytes >= mb -> String.format("%.1f MB", bytes / mb)
        bytes >= kb -> String.format("%.0f KB", bytes / kb)
        else -> "$bytes B"
    }
}
