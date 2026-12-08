package com.photodedupe.app.ui

import android.app.Application
import android.content.IntentSender
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.photodedupe.app.data.AppTrashManager
import com.photodedupe.app.data.MediaStorePhotoRepository
import com.photodedupe.app.data.TrashedPhotoEntry
import com.photodedupe.app.engine.PhotoDedupeEngine
import com.photodedupe.app.model.ClusterRetentionRule
import com.photodedupe.app.model.DuplicateGroup
import com.photodedupe.app.model.FolderClusterSection
import com.photodedupe.app.model.GroupSortOrder
import com.photodedupe.app.model.KeepStrategy
import com.photodedupe.app.model.PhotoItem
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
    val groupSha256: String,
    val initialPhotoId: Long
)

data class PhotoDedupeUiState(
    val permissionState: PermissionAccessState = PermissionAccessState.UNKNOWN,
    val scanProgress: ScanProgress = ScanProgress(),
    val groups: List<DuplicateGroup> = emptyList(),
    val expandedClusterKeys: Set<String> = emptySet(),
    val clusterRuleLabels: Map<String, String> = emptyMap(),
    val selectedForDeletionIds: Set<Long> = emptySet(),
    val keepStrategy: KeepStrategy = KeepStrategy.CAMERA_FIRST,
    val sortOrder: GroupSortOrder = GroupSortOrder.RECLAIMABLE_DESC,
    val moveToTrash: Boolean = true,
    val selectedGroupSha256: String? = null,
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

    val activeDetailGroup: DuplicateGroup?
        get() = groups.firstOrNull { it.sha256 == selectedGroupSha256 } ?: groups.firstOrNull()

    /**
     * 按相册目录组合归类后的重复照片大组（按可释放空间降序排列）。
     */
    val folderClusters: List<FolderClusterSection>
        get() = groups
            .groupBy { it.folderClusterKey }
            .entries
            .map { (key, clusterGroups) ->
                val sample = clusterGroups.first()
                FolderClusterSection(
                    clusterKey = key,
                    title = sample.folderClusterTitle,
                    distinctFolders = sample.distinctFolders,
                    groups = clusterGroups,
                    appliedRuleLabel = clusterRuleLabels[key]
                )
            }
            .sortedByDescending { it.totalReclaimableBytes }
}

class PhotoDedupeViewModel(application: Application) : AndroidViewModel(application) {

    val repository = MediaStorePhotoRepository(application.applicationContext)
    val trashManager = AppTrashManager(application.applicationContext)
    private val engine = PhotoDedupeEngine(repository.streamProvider)

    private val _uiState = MutableStateFlow(PhotoDedupeUiState())
    val uiState: StateFlow<PhotoDedupeUiState> = _uiState.asStateFlow()

    private var scanJob: Job? = null
    private var exifEnrichJob: Job? = null
    private var pendingDeletionPhotoIds: Set<Long> = emptySet()
    private var pendingDeletionBytes: Long = 0L
    private var pendingStagedTrashEntries: List<TrashedPhotoEntry> = emptyList()

    init {
        refreshTrashEntries()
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
                val photos = repository.queryAllPhotos()
                val strategy = _uiState.value.keepStrategy
                val rawGroups = engine.findExactDuplicates(
                    photos = photos,
                    keepStrategy = strategy,
                    onProgress = { progress ->
                        _uiState.update { it.copy(scanProgress = progress) }
                    }
                )
                val initialSortedGroups = sortGroups(rawGroups, _uiState.value.sortOrder)

                // 立即展示重复照片列表，按相册目录组合分大组；默认展开第一个大组（若大组 <= 3 个则全部展开）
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

                _uiState.update { state ->
                    state.copy(
                        groups = initialSortedGroups,
                        expandedClusterKeys = defaultExpanded,
                        clusterRuleLabels = emptyMap(),
                        // 默认不自动勾选，方便用户先按大组选择保留方式或手动勾选测试
                        selectedForDeletionIds = emptySet(),
                        selectedGroupSha256 = initialSortedGroups.firstOrNull()?.sha256,
                        hasCompletedAtLeastOneScan = true,
                        bannerMessage = if (initialSortedGroups.isEmpty()) {
                            "太棒了！共检查 ${photos.size} 张照片，未发现完全相同的重复照片。"
                        } else {
                            "已按相册目录归类为 ${clusterKeysBySize.size} 个大组（共 ${initialSortedGroups.size} 组重复），可为每个大组单独选择保留方式"
                        }
                    )
                }

                // 后台异步补充地点与拍摄信息徽标，并刷新推荐保留项
                if (initialSortedGroups.isNotEmpty()) {
                    exifEnrichJob?.cancel()
                    exifEnrichJob = viewModelScope.launch {
                        val enriched = repository.enrichGroupsWithExif(initialSortedGroups, strategy)
                        _uiState.update { current ->
                            val currentIdsBySha = current.groups.associate { g ->
                                g.sha256 to g.items.map { it.id }.toSet()
                            }
                            val merged = enriched.mapNotNull { enrichedGroup ->
                                val remainingIds = currentIdsBySha[enrichedGroup.sha256] ?: return@mapNotNull null
                                val filteredItems = enrichedGroup.items.filter { it.id in remainingIds }
                                if (filteredItems.size <= 1) {
                                    null
                                } else {
                                    val keepId = PhotoDedupeEngine.pickRecommendedKeepId(
                                        filteredItems,
                                        current.keepStrategy
                                    )
                                    enrichedGroup.copy(
                                        items = filteredItems,
                                        recommendedKeepId = keepId
                                    )
                                }
                            }
                            current.copy(groups = sortGroups(merged, current.sortOrder))
                        }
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

    fun changeKeepStrategy(strategy: KeepStrategy) {
        _uiState.update { state ->
            val updatedGroups = state.groups.map { group ->
                val newKeepId = PhotoDedupeEngine.pickRecommendedKeepId(group.items, strategy)
                group.copy(recommendedKeepId = newKeepId)
            }
            state.copy(
                keepStrategy = strategy,
                groups = updatedGroups,
                bannerMessage = "已切换保留策略：${strategy.label}（点击“智能全选”可按新策略批量勾选）"
            )
        }
    }

    fun changeSortOrder(sortOrder: GroupSortOrder) {
        _uiState.update { state ->
            state.copy(
                sortOrder = sortOrder,
                groups = sortGroups(state.groups, sortOrder)
            )
        }
    }

    fun setMoveToTrash(moveToTrash: Boolean) {
        _uiState.update { it.copy(moveToTrash = moveToTrash) }
    }

    fun selectGroupForDetail(sha256: String) {
        _uiState.update { it.copy(selectedGroupSha256 = sha256) }
    }

    fun openPreview(groupSha256: String, photoId: Long) {
        _uiState.update {
            it.copy(previewContext = PreviewContext(groupSha256 = groupSha256, initialPhotoId = photoId))
        }
    }

    fun closePreview() {
        _uiState.update { it.copy(previewContext = null) }
    }

    fun applySmartSelection() {
        _uiState.update { state ->
            state.copy(
                selectedForDeletionIds = buildSmartSelection(state.groups),
                bannerMessage = "已按「${state.keepStrategy.label}」自动选中全部多余副本"
            )
        }
    }

    fun clearSelection() {
        _uiState.update {
            it.copy(
                selectedForDeletionIds = emptySet(),
                clusterRuleLabels = emptyMap()
            )
        }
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
     * 为指定“相册目录组合大组”应用自定义保留规则，仅影响该大组内的勾选状态。
     */
    fun applyClusterRetentionRule(
        clusterKey: String,
        rule: ClusterRetentionRule,
        alwaysPreferLocation: Boolean
    ) {
        _uiState.update { state ->
            val targetGroups = state.groups.filter { it.folderClusterKey == clusterKey }
            if (targetGroups.isEmpty()) return@update state

            val targetAllIds = targetGroups.flatMap { g -> g.items.map { it.id } }.toSet()
            val newSelectedForCluster = HashSet<Long>()

            val updatedGroups = state.groups.map { group ->
                if (group.folderClusterKey != clusterKey) {
                    group
                } else {
                    val keepId = PhotoDedupeEngine.pickKeepIdByClusterRule(
                        items = group.items,
                        rule = rule,
                        alwaysPreferLocation = alwaysPreferLocation
                    )
                    group.items.forEach { item ->
                        if (item.id != keepId) {
                            newSelectedForCluster.add(item.id)
                        }
                    }
                    group.copy(recommendedKeepId = keepId)
                }
            }

            val mergedSelection = (state.selectedForDeletionIds - targetAllIds) + newSelectedForCluster
            val ruleLabel = buildString {
                append(rule.displayLabel())
                if (alwaysPreferLocation) append(" · 地点优先")
            }

            state.copy(
                groups = updatedGroups,
                selectedForDeletionIds = mergedSelection,
                clusterRuleLabels = state.clusterRuleLabels + (clusterKey to ruleLabel),
                expandedClusterKeys = state.expandedClusterKeys + clusterKey,
                bannerMessage = "已为本大组应用「$ruleLabel」，勾选 ${newSelectedForCluster.size} 张待清理"
            )
        }
    }

    fun clearClusterSelection(clusterKey: String) {
        _uiState.update { state ->
            val targetIds = state.groups
                .filter { it.folderClusterKey == clusterKey }
                .flatMap { g -> g.items.map { it.id } }
                .toSet()
            state.copy(
                selectedForDeletionIds = state.selectedForDeletionIds - targetIds,
                clusterRuleLabels = state.clusterRuleLabels - clusterKey,
                bannerMessage = "已清空该大组的勾选（可手动自由勾选）"
            )
        }
    }

    fun togglePhotoSelection(groupSha256: String, photoId: Long) {
        _uiState.update { state ->
            val group = state.groups.firstOrNull { it.sha256 == groupSha256 } ?: return@update state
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
    }

    /**
     * 一键指定本组“仅保留这一张”，其余同组副本全部加入待清理列表。
     */
    fun keepOnlyThisPhoto(groupSha256: String, keepPhotoId: Long) {
        _uiState.update { state ->
            val group = state.groups.firstOrNull { it.sha256 == groupSha256 } ?: return@update state
            val groupIds = group.items.map { it.id }.toSet()
            val updatedSelection = (state.selectedForDeletionIds - groupIds) + (groupIds - keepPhotoId)
            val updatedGroups = state.groups.map {
                if (it.sha256 == groupSha256) it.copy(recommendedKeepId = keepPhotoId) else it
            }
            state.copy(
                groups = updatedGroups,
                selectedForDeletionIds = updatedSelection
            )
        }
    }

    fun requestDeleteConfirmation() {
        if (_uiState.value.selectedDeletionCount == 0) {
            _uiState.update { it.copy(bannerMessage = "请先勾选需要清理的重复照片") }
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

                val uris = items.map { Uri.parse(it.contentUri) }
                // 当启用“移入本应用回收站”时，原图已无损备份至隔离回收站，再请求系统移除原相册副本
                val sender = repository.createPermanentDeleteIntentSender(uris)
                _uiState.update { it.copy(isTrashOperationBusy = false) }
                onIntentSenderReady(sender)
            } catch (t: Throwable) {
                trashManager.discardStagedEntries(pendingStagedTrashEntries)
                pendingStagedTrashEntries = emptyList()
                _uiState.update {
                    it.copy(
                        isTrashOperationBusy = false,
                        bannerMessage = "准备清理失败：${t.localizedMessage ?: "未知错误"}"
                    )
                }
            }
        }
    }

    fun onSystemDeleteResult(granted: Boolean) {
        val deletedIds = pendingDeletionPhotoIds
        val freedBytes = pendingDeletionBytes
        val stagedEntries = pendingStagedTrashEntries
        pendingDeletionPhotoIds = emptySet()
        pendingDeletionBytes = 0L
        pendingStagedTrashEntries = emptyList()

        if (!granted) {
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
                            val keepId = if (remaining.any { it.id == group.recommendedKeepId }) {
                                group.recommendedKeepId
                            } else {
                                PhotoDedupeEngine.pickRecommendedKeepId(remaining, state.keepStrategy)
                            }
                            group.copy(items = remaining, recommendedKeepId = keepId)
                        }
                    }

                val updatedSelected = state.selectedForDeletionIds - deletedIds
                val activeSha = if (updatedGroups.any { it.sha256 == state.selectedGroupSha256 }) {
                    state.selectedGroupSha256
                } else {
                    updatedGroups.firstOrNull()?.sha256
                }
                val summary = if (stagedEntries.isNotEmpty()) {
                    "已移入本应用回收站 ${deletedIds.size} 张（${formatBytes(freedBytes)}），可随时在右上角回收站恢复或彻底清空"
                } else {
                    "已永久删除 ${deletedIds.size} 张重复照片，共释放 ${formatBytes(freedBytes)}"
                }
                state.copy(
                    groups = updatedGroups,
                    selectedForDeletionIds = updatedSelected,
                    selectedGroupSha256 = activeSha,
                    previewContext = null,
                    trashEntries = updatedTrash,
                    bannerMessage = summary
                )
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
                        "已无损恢复 $restored 张照片回原相册目录"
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
                    bannerMessage = "已彻底清理 ${entries.size} 张回收站照片，实际释放 ${formatBytes(freed)}"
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

    private fun buildSmartSelection(groups: List<DuplicateGroup>): Set<Long> {
        val selected = HashSet<Long>()
        for (group in groups) {
            for (item in group.items) {
                if (item.id != group.recommendedKeepId) {
                    selected.add(item.id)
                }
            }
        }
        return selected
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
