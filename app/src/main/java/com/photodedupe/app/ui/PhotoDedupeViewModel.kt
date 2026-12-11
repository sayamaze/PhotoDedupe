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
    val selectedGroupId: String? = null,
    val previewContext: PreviewContext? = null,
    val showDeleteConfirmDialog: Boolean = false,
    val showTrashBinDialog: Boolean = false,
    val trashEntries: List<TrashedPhotoEntry> = emptyList(),
    val isTrashOperationBusy: Boolean = false,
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
    private var hasValidatedRestoredCache = false
    private var pendingDeletionPhotoIds: Set<Long> = emptySet()
    private var pendingDeletionBytes: Long = 0L
    private var pendingStagedTrashEntries: List<TrashedPhotoEntry> = emptyList()
    private var pendingSuffixRenameTargets: List<SuffixRenameTarget> = emptyList()

    init {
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
        _uiState.update { it.copy(showTrashBinDialog = false) }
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

    fun prepareSystemDelete(onIntentSenderReady: (IntentSender) -> Unit) {
        val state = _uiState.value
        val items = state.selectedDeletionItems
        if (items.isEmpty()) return

        val renameTargets = state.computePendingSuffixRenameTargets()

        _uiState.update {
            it.copy(
                showDeleteConfirmDialog = false,
                isTrashOperationBusy = true
            )
        }

        viewModelScope.launch {
            try {
                val staged = if (state.moveToTrash) {
                    trashManager.stageBackupForItems(items)
                } else {
                    emptyList()
                }
                if (state.moveToTrash && staged.size != items.size) {
                    trashManager.discardStagedEntries(staged)
                    _uiState.update {
                        it.copy(
                            isTrashOperationBusy = false,
                            bannerMessage = "部分照片备份到应用回收站失败，已中止删除以保护数据安全"
                        )
                    }
                    return@launch
                }

                pendingDeletionPhotoIds = items.map { it.id }.toSet()
                pendingDeletionBytes = items.sumOf { it.sizeBytes }
                pendingStagedTrashEntries = staged
                pendingSuffixRenameTargets = renameTargets

                val uris = items.map { Uri.parse(it.contentUri) }
                val sender = repository.createPermanentDeleteIntentSender(uris)
                _uiState.update { it.copy(isTrashOperationBusy = false) }
                onIntentSenderReady(sender)
            } catch (t: Throwable) {
                trashManager.discardStagedEntries(pendingStagedTrashEntries)
                pendingStagedTrashEntries = emptyList()
                pendingSuffixRenameTargets = emptyList()
                _uiState.update {
                    it.copy(
                        isTrashOperationBusy = false,
                        bannerMessage = "准备清理失败：${t.localizedMessage ?: "未知错误"}"
                    )
                }
            }
        }
    }

    fun onSystemDeleteResult(
        granted: Boolean,
        onRenameWriteRequestReady: (IntentSender) -> Unit = {}
    ) {
        val deletedIds = pendingDeletionPhotoIds
        val freedBytes = pendingDeletionBytes
        val stagedEntries = pendingStagedTrashEntries
        val renameTargets = pendingSuffixRenameTargets
        pendingDeletionPhotoIds = emptySet()
        pendingDeletionBytes = 0L
        pendingStagedTrashEntries = emptyList()

        if (!granted) {
            pendingSuffixRenameTargets = emptyList()
            viewModelScope.launch {
                trashManager.discardStagedEntries(stagedEntries)
            }
            _uiState.update { it.copy(bannerMessage = "已取消清理操作，未删除任何照片") }
            return
        }

        viewModelScope.launch {
            val updatedTrash = if (stagedEntries.isNotEmpty()) {
                trashManager.commitStagedEntries(stagedEntries)
            } else {
                _uiState.value.trashEntries
            }

            _uiState.update { state ->
                val updatedGroups = state.groups
                    .mapNotNull { group ->
                        val remaining = group.items.filterNot { it.id in deletedIds }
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

                val updatedSelected = state.selectedForDeletionIds - deletedIds
                val activeId = if (updatedGroups.any { it.groupId == state.selectedGroupId }) {
                    state.selectedGroupId
                } else {
                    updatedGroups.firstOrNull()?.groupId
                }
                val summary = if (stagedEntries.isNotEmpty()) {
                    "已移入回收站 ${deletedIds.size} 张（${formatBytes(freedBytes)}），可随时恢复"
                } else {
                    "已永久删除 ${deletedIds.size} 张，释放 ${formatBytes(freedBytes)}"
                }
                state.copy(
                    groups = updatedGroups,
                    selectedForDeletionIds = updatedSelected,
                    selectedGroupId = activeId,
                    previewContext = null,
                    trashEntries = updatedTrash,
                    bannerMessage = summary
                )
            }
            persistCurrentSnapshot()

            // 若开启了“自动去除保留照片后缀”，在清理成功后申请系统写权限完成精简重命名
            if (renameTargets.isNotEmpty()) {
                runCatching {
                    val uris = renameTargets.map { Uri.parse(it.photo.contentUri) }
                    val writeSender = repository.createWriteIntentSender(uris)
                    onRenameWriteRequestReady(writeSender)
                }.onFailure {
                    pendingSuffixRenameTargets = emptyList()
                }
            }
        }
    }

    fun onSuffixRenameWriteResult(granted: Boolean) {
        val targets = pendingSuffixRenameTargets
        pendingSuffixRenameTargets = emptyList()
        if (!granted || targets.isEmpty()) return

        viewModelScope.launch {
            val renamedCount = repository.renamePhotosStripSuffix(targets)
            if (renamedCount > 0) {
                _uiState.update {
                    it.copy(bannerMessage = "已同步将 $renamedCount 张保留照片精简命名（去除附件后缀）")
                }
            }
        }
    }

    fun restoreTrashEntries(entries: List<TrashedPhotoEntry>) {
        if (entries.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isTrashOperationBusy = true) }
            val restored = trashManager.restoreEntries(entries)
            val remaining = trashManager.loadTrashedEntries()
            _uiState.update {
                it.copy(
                    trashEntries = remaining,
                    isTrashOperationBusy = false,
                    bannerMessage = if (restored > 0) {
                        "已无损恢复 $restored 张照片回原相册"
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
            _uiState.update {
                it.copy(
                    trashEntries = remaining,
                    isTrashOperationBusy = false,
                    bannerMessage = "已彻底清理 ${entries.size} 张回收站照片，释放 ${formatBytes(freed)}"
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
