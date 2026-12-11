package com.photodedupe.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.ClearAll
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.photodedupe.app.data.AppTrashManager
import com.photodedupe.app.data.MediaStorePhotoRepository
import com.photodedupe.app.data.TrashedPhotoEntry
import com.photodedupe.app.model.DuplicateGroup
import com.photodedupe.app.model.DuplicateMatchKind
import com.photodedupe.app.model.FolderClusterSection
import com.photodedupe.app.model.GroupSortOrder
import com.photodedupe.app.model.NamingTier
import com.photodedupe.app.model.PhotoItem
import com.photodedupe.app.model.RetentionPipelineConfig
import com.photodedupe.app.model.ScanPhase
import com.photodedupe.app.model.ScanProgress
import com.photodedupe.app.ui.components.PhotoPreviewDialog
import com.photodedupe.app.ui.components.PhotoThumbnailImage
import com.photodedupe.app.ui.components.RetentionRuleBottomSheet
import com.photodedupe.app.ui.components.TrashBinDialog
import com.photodedupe.app.ui.components.formatDateTime

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhotoDedupeApp(
    state: PhotoDedupeUiState,
    repository: MediaStorePhotoRepository,
    trashManager: AppTrashManager,
    onRequestPermission: () -> Unit,
    onOpenSystemSettings: () -> Unit,
    onStartScan: () -> Unit,
    onCancelScan: () -> Unit,
    onToggleCompressedDuplicates: (Boolean) -> Unit,
    onToggleIncludeVideos: (Boolean) -> Unit,
    onClearAllSelection: () -> Unit,
    onTogglePhotoSelection: (String, Long) -> Unit,
    onKeepOnlyThis: (String, Long) -> Unit,
    onSelectGroup: (String) -> Unit,
    onOpenPreview: (String, Long) -> Unit,
    onClosePreview: () -> Unit,
    onOpenTrashBin: () -> Unit,
    onCloseTrashBin: () -> Unit,
    onRunTrashSafetyAudit: () -> Unit,
    onCancelTrashSafetyAudit: () -> Unit,
    onRestoreTrashEntries: (List<TrashedPhotoEntry>) -> Unit,
    onDeleteTrashEntries: (List<TrashedPhotoEntry>) -> Unit,
    onToggleClusterExpanded: (String) -> Unit,
    onApplyClusterConfig: (String, RetentionPipelineConfig) -> Unit,
    onApplyGlobalConfig: (RetentionPipelineConfig, Boolean) -> Unit,
    onClearClusterSelection: (String) -> Unit,
    onChangeSortOrder: (GroupSortOrder) -> Unit,
    onToggleMoveToTrash: (Boolean) -> Unit,
    onToggleUseSystemTrash: (Boolean) -> Unit,
    onRequestDelete: () -> Unit,
    onConfirmDelete: (Boolean) -> Unit,
    onRetryPendingDelete: () -> Unit,
    onCancelOngoingCleanup: () -> Unit,
    onDismissDeleteConfirm: () -> Unit,
    onClearBannerMessage: () -> Unit
) {
    val snackbarHostState = remember { SnackbarHostState() }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showGlobalRuleSheet by remember { mutableStateOf(false) }
    var activeClusterForRuleSheet by remember { mutableStateOf<FolderClusterSection?>(null) }
    val folderClusters = remember(state.groups, state.clusterConfigs) { state.folderClusters }

    LaunchedEffect(state.bannerMessage) {
        val message = state.bannerMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        onClearBannerMessage()
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "重复照片",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                },
                actions = {
                    val trashBadgeText = when {
                        state.trashEntries.isEmpty() -> null
                        state.trashEntries.size > 9999 -> "9999+"
                        else -> "${state.trashEntries.size}"
                    }
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 52.dp, minHeight = 48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(onClick = onOpenTrashBin)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.RestoreFromTrash,
                                contentDescription = "回收站",
                                tint = MaterialTheme.colorScheme.onBackground,
                                modifier = Modifier.size(24.dp)
                            )
                            if (trashBadgeText != null) {
                                Surface(
                                    modifier = Modifier.defaultMinSize(minWidth = 18.dp, minHeight = 18.dp),
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.error
                                ) {
                                    Box(
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = trashBadgeText,
                                            color = Color.White,
                                            fontSize = 10.sp,
                                            lineHeight = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (!state.scanProgress.isScanning &&
                        (state.permissionState == PermissionAccessState.FULL_ACCESS ||
                            state.permissionState == PermissionAccessState.PARTIAL_ACCESS)
                    ) {
                        IconButton(onClick = onStartScan) {
                            Icon(
                                imageVector = Icons.Outlined.Refresh,
                                contentDescription = "重新扫描",
                                tint = MaterialTheme.colorScheme.onBackground
                            )
                        }
                    }
                    IconButton(onClick = { showSettingsDialog = true }) {
                        Icon(
                            imageVector = Icons.Outlined.Settings,
                            contentDescription = "设置",
                            tint = MaterialTheme.colorScheme.onBackground
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        bottomBar = {
            if ((state.selectedDeletionCount > 0 || state.cleanupOperation.isActive) && !state.scanProgress.isScanning) {
                CleanupBottomBar(
                    selectedCount = state.selectedDeletionCount,
                    selectedBytes = state.selectedDeletionBytes,
                    pendingRenameCount = state.pendingSuffixRenameCount,
                    moveToTrash = state.moveToTrash,
                    isBusy = state.isTrashOperationBusy,
                    cleanupOperation = state.cleanupOperation,
                    onCleanupClick = onRequestDelete,
                    onRetrySystemConfirm = onRetryPendingDelete,
                    onCancelCleanup = onCancelOngoingCleanup
                )
            }
        }
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            val isTabletLayout = maxWidth >= 720.dp

            if (state.permissionState == PermissionAccessState.DENIED ||
                state.permissionState == PermissionAccessState.UNKNOWN
            ) {
                PermissionRequiredScreen(
                    onRequestPermission = onRequestPermission,
                    onOpenSystemSettings = onOpenSystemSettings,
                    modifier = Modifier.fillMaxSize()
                )
            } else if (isTabletLayout) {
                TabletTwoPaneContent(
                    state = state,
                    clusters = folderClusters,
                    repository = repository,
                    onRequestPermission = onRequestPermission,
                    onOpenSystemSettings = onOpenSystemSettings,
                    onStartScan = onStartScan,
                    onCancelScan = onCancelScan,
                    onToggleCompressedDuplicates = onToggleCompressedDuplicates,
                    onToggleIncludeVideos = onToggleIncludeVideos,
                    onOpenGlobalRuleSheet = { showGlobalRuleSheet = true },
                    onClearAllSelection = onClearAllSelection,
                    onToggleClusterExpanded = onToggleClusterExpanded,
                    onOpenClusterRuleSheet = { activeClusterForRuleSheet = it },
                    onClearClusterSelection = onClearClusterSelection,
                    onSelectGroup = onSelectGroup,
                    onTogglePhotoSelection = onTogglePhotoSelection,
                    onKeepOnlyThis = onKeepOnlyThis,
                    onOpenPreview = onOpenPreview
                )
            } else {
                PhoneSinglePaneContent(
                    state = state,
                    clusters = folderClusters,
                    repository = repository,
                    onRequestPermission = onRequestPermission,
                    onOpenSystemSettings = onOpenSystemSettings,
                    onStartScan = onStartScan,
                    onCancelScan = onCancelScan,
                    onToggleCompressedDuplicates = onToggleCompressedDuplicates,
                    onToggleIncludeVideos = onToggleIncludeVideos,
                    onOpenGlobalRuleSheet = { showGlobalRuleSheet = true },
                    onClearAllSelection = onClearAllSelection,
                    onToggleClusterExpanded = onToggleClusterExpanded,
                    onOpenClusterRuleSheet = { activeClusterForRuleSheet = it },
                    onClearClusterSelection = onClearClusterSelection,
                    onTogglePhotoSelection = onTogglePhotoSelection,
                    onKeepOnlyThis = onKeepOnlyThis,
                    onOpenPreview = onOpenPreview
                )
            }
        }
    }

    // 全屏同组照片对比预览
    val previewCtx = state.previewContext
    if (previewCtx != null) {
        val group = state.groups.firstOrNull { it.groupId == previewCtx.groupId }
        if (group != null) {
            PhotoPreviewDialog(
                group = group,
                initialPhotoId = previewCtx.initialPhotoId,
                selectedForDeletionIds = state.selectedForDeletionIds,
                repository = repository,
                onToggleSelection = { photoId -> onTogglePhotoSelection(group.groupId, photoId) },
                onKeepOnlyThis = { photoId -> onKeepOnlyThis(group.groupId, photoId) },
                onDismiss = onClosePreview
            )
        }
    }

    // 单个分组独立的 4 维可调序规则面板（Apple Bottom Sheet）
    val sheetCluster = activeClusterForRuleSheet
    if (sheetCluster != null) {
        val initialCfg = sheetCluster.appliedConfig ?: state.globalConfig.copy(preferredAlbums = emptyList())
        RetentionRuleBottomSheet(
            title = "设定本组保留规则",
            subtitle = "${sheetCluster.title} · 共 ${sheetCluster.groups.size} 组",
            initialConfig = initialCfg,
            cluster = sheetCluster,
            showQualityProtectionOption = sheetCluster.hasCompressedGroups || state.includeCompressedDuplicates,
            onApplySingleCluster = { config ->
                onApplyClusterConfig(sheetCluster.clusterKey, config)
                activeClusterForRuleSheet = null
            },
            onClearSingleCluster = {
                onClearClusterSelection(sheetCluster.clusterKey)
                activeClusterForRuleSheet = null
            },
            onDismiss = { activeClusterForRuleSheet = null }
        )
    }

    // 全局规则批量套用面板
    if (showGlobalRuleSheet) {
        RetentionRuleBottomSheet(
            title = "全局保留规则",
            subtitle = "可一次性套用到尚未设定规则的分组，或覆盖全部分组",
            initialConfig = state.globalConfig,
            cluster = null,
            showQualityProtectionOption = state.includeCompressedDuplicates,
            onApplyGlobal = { config, onlyUnconfigured ->
                onApplyGlobalConfig(config, onlyUnconfigured)
                showGlobalRuleSheet = false
            },
            onDismiss = { showGlobalRuleSheet = false }
        )
    }

    // 应用内置回收站
    if (state.showTrashBinDialog) {
        TrashBinDialog(
            entries = state.trashEntries,
            trashManager = trashManager,
            repository = repository,
            isBusy = state.isTrashOperationBusy,
            isAuditing = state.isTrashAuditing,
            auditProgress = state.trashAuditProgress,
            auditReport = state.trashAuditReport,
            onRunSafetyAudit = onRunTrashSafetyAudit,
            onCancelSafetyAudit = onCancelTrashSafetyAudit,
            onRestoreSingle = { entry -> onRestoreTrashEntries(listOf(entry)) },
            onDeleteSingle = { entry -> onDeleteTrashEntries(listOf(entry)) },
            onRestoreBatch = onRestoreTrashEntries,
            onRestoreAll = { onRestoreTrashEntries(state.trashEntries) },
            onEmptyAll = { onDeleteTrashEntries(state.trashEntries) },
            onDismiss = onCloseTrashBin
        )
    }

    // 清理确认弹窗
    if (state.showDeleteConfirmDialog) {
        DeleteConfirmDialog(
            count = state.selectedDeletionCount,
            bytes = state.selectedDeletionBytes,
            pendingRenameCount = state.pendingSuffixRenameCount,
            moveToTrash = state.moveToTrash,
            defaultUseSystemTrash = state.useSystemTrash,
            onConfirm = onConfirmDelete,
            onDismiss = onDismissDeleteConfirm
        )
    }

    // 通用设置弹窗（排序与回收站安全开关）
    if (showSettingsDialog) {
        GeneralSettingsDialog(
            sortOrder = state.sortOrder,
            moveToTrash = state.moveToTrash,
            includeCompressed = state.includeCompressedDuplicates,
            includeVideos = state.includeVideos,
            onSelectSortOrder = onChangeSortOrder,
            onToggleMoveToTrash = onToggleMoveToTrash,
            onToggleIncludeCompressed = onToggleCompressedDuplicates,
            onToggleIncludeVideos = onToggleIncludeVideos,
            onDismiss = { showSettingsDialog = false }
        )
    }
}

@Composable
private fun PhoneSinglePaneContent(
    state: PhotoDedupeUiState,
    clusters: List<FolderClusterSection>,
    repository: MediaStorePhotoRepository,
    onRequestPermission: () -> Unit,
    onOpenSystemSettings: () -> Unit,
    onStartScan: () -> Unit,
    onCancelScan: () -> Unit,
    onToggleCompressedDuplicates: (Boolean) -> Unit,
    onToggleIncludeVideos: (Boolean) -> Unit,
    onOpenGlobalRuleSheet: () -> Unit,
    onClearAllSelection: () -> Unit,
    onToggleClusterExpanded: (String) -> Unit,
    onOpenClusterRuleSheet: (FolderClusterSection) -> Unit,
    onClearClusterSelection: (String) -> Unit,
    onTogglePhotoSelection: (String, Long) -> Unit,
    onKeepOnlyThis: (String, Long) -> Unit,
    onOpenPreview: (String, Long) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (state.permissionState == PermissionAccessState.PARTIAL_ACCESS) {
            item(key = "partial_banner") {
                PartialPermissionCard(
                    onGrantMore = onRequestPermission,
                    onOpenSettings = onOpenSystemSettings
                )
            }
        }

        item(key = "header_card") {
            ScanSummaryCard(
                state = state,
                clusterCount = clusters.size,
                onStartScan = onStartScan,
                onCancelScan = onCancelScan,
                onToggleCompressedDuplicates = onToggleCompressedDuplicates,
                onToggleIncludeVideos = onToggleIncludeVideos,
                onOpenGlobalRuleSheet = onOpenGlobalRuleSheet,
                onClearAllSelection = onClearAllSelection
            )
        }

        if (!state.scanProgress.isScanning && state.groups.isEmpty() && state.hasCompletedAtLeastOneScan) {
            item(key = "empty_result") {
                NoDuplicatesCard(totalScanned = state.scanProgress.totalPhotosInLibrary)
            }
        }

        clusters.forEach { cluster ->
            val isExpanded = cluster.clusterKey in state.expandedClusterKeys
            val selectedInCluster = cluster.groups.sumOf { g ->
                g.items.count { it.id in state.selectedForDeletionIds }
            }
            val stripSuffixEnabled = cluster.appliedConfig?.stripSuffixOnKeptPhoto == true

            item(key = "cluster_header_${cluster.clusterKey}") {
                FolderClusterHeaderCard(
                    cluster = cluster,
                    isExpanded = isExpanded,
                    selectedInCluster = selectedInCluster,
                    onToggleExpand = { onToggleClusterExpanded(cluster.clusterKey) },
                    onConfigureRule = { onOpenClusterRuleSheet(cluster) },
                    onClearClusterSelection = { onClearClusterSelection(cluster.clusterKey) }
                )
            }
            if (isExpanded) {
                items(
                    items = cluster.groups,
                    key = { "${cluster.clusterKey}_${it.groupId}" }
                ) { group ->
                    PhoneDuplicateGroupCard(
                        group = group,
                        selectedIds = state.selectedForDeletionIds,
                        stripSuffixEnabled = stripSuffixEnabled,
                        repository = repository,
                        onTogglePhoto = { photoId -> onTogglePhotoSelection(group.groupId, photoId) },
                        onKeepOnlyThis = { photoId -> onKeepOnlyThis(group.groupId, photoId) },
                        onPreviewPhoto = { photoId -> onOpenPreview(group.groupId, photoId) }
                    )
                }
            }
        }

        item(key = "bottom_spacer") {
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun TabletTwoPaneContent(
    state: PhotoDedupeUiState,
    clusters: List<FolderClusterSection>,
    repository: MediaStorePhotoRepository,
    onRequestPermission: () -> Unit,
    onOpenSystemSettings: () -> Unit,
    onStartScan: () -> Unit,
    onCancelScan: () -> Unit,
    onToggleCompressedDuplicates: (Boolean) -> Unit,
    onToggleIncludeVideos: (Boolean) -> Unit,
    onOpenGlobalRuleSheet: () -> Unit,
    onClearAllSelection: () -> Unit,
    onToggleClusterExpanded: (String) -> Unit,
    onOpenClusterRuleSheet: (FolderClusterSection) -> Unit,
    onClearClusterSelection: (String) -> Unit,
    onSelectGroup: (String) -> Unit,
    onTogglePhotoSelection: (String, Long) -> Unit,
    onKeepOnlyThis: (String, Long) -> Unit,
    onOpenPreview: (String, Long) -> Unit
) {
    Row(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .weight(0.42f)
                .fillMaxHeight(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (state.permissionState == PermissionAccessState.PARTIAL_ACCESS) {
                item(key = "partial_banner") {
                    PartialPermissionCard(
                        onGrantMore = onRequestPermission,
                        onOpenSettings = onOpenSystemSettings
                    )
                }
            }

            item(key = "header_card") {
                ScanSummaryCard(
                    state = state,
                    clusterCount = clusters.size,
                    onStartScan = onStartScan,
                    onCancelScan = onCancelScan,
                    onToggleCompressedDuplicates = onToggleCompressedDuplicates,
                    onToggleIncludeVideos = onToggleIncludeVideos,
                    onOpenGlobalRuleSheet = onOpenGlobalRuleSheet,
                    onClearAllSelection = onClearAllSelection
                )
            }

            if (!state.scanProgress.isScanning && state.groups.isEmpty() && state.hasCompletedAtLeastOneScan) {
                item(key = "empty_result") {
                    NoDuplicatesCard(totalScanned = state.scanProgress.totalPhotosInLibrary)
                }
            }

            clusters.forEach { cluster ->
                val isExpanded = cluster.clusterKey in state.expandedClusterKeys
                val selectedInCluster = cluster.groups.sumOf { g ->
                    g.items.count { it.id in state.selectedForDeletionIds }
                }
                item(key = "tablet_cluster_${cluster.clusterKey}") {
                    FolderClusterHeaderCard(
                        cluster = cluster,
                        isExpanded = isExpanded,
                        selectedInCluster = selectedInCluster,
                        onToggleExpand = { onToggleClusterExpanded(cluster.clusterKey) },
                        onConfigureRule = { onOpenClusterRuleSheet(cluster) },
                        onClearClusterSelection = { onClearClusterSelection(cluster.clusterKey) }
                    )
                }
                if (isExpanded) {
                    items(
                        items = cluster.groups,
                        key = { "tablet_${cluster.clusterKey}_${it.groupId}" }
                    ) { group ->
                        val isSelectedGroup = group.groupId == state.activeDetailGroup?.groupId
                        val selectedCountInGroup = group.items.count { it.id in state.selectedForDeletionIds }
                        TabletGroupListItem(
                            group = group,
                            isActive = isSelectedGroup,
                            selectedForDeleteCount = selectedCountInGroup,
                            repository = repository,
                            onClick = { onSelectGroup(group.groupId) }
                        )
                    }
                }
            }
        }

        VerticalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)

        val detailGroup = state.activeDetailGroup
        Box(
            modifier = Modifier
                .weight(0.58f)
                .fillMaxHeight()
                .padding(16.dp)
        ) {
            if (detailGroup == null) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Outlined.PhotoLibrary,
                            contentDescription = null,
                            modifier = Modifier.size(52.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = if (state.scanProgress.isScanning) {
                                "正在分析重复照片…"
                            } else {
                                "点击“开始扫描”后，在此对比各组照片细节"
                            },
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                val stripSuffixEnabled = state.clusterConfigs[detailGroup.folderClusterKey]
                    ?.stripSuffixOnKeptPhoto == true
                TabletGroupDetailPane(
                    group = detailGroup,
                    selectedIds = state.selectedForDeletionIds,
                    stripSuffixEnabled = stripSuffixEnabled,
                    repository = repository,
                    onTogglePhoto = { photoId -> onTogglePhotoSelection(detailGroup.groupId, photoId) },
                    onKeepOnlyThis = { photoId -> onKeepOnlyThis(detailGroup.groupId, photoId) },
                    onPreviewPhoto = { photoId -> onOpenPreview(detailGroup.groupId, photoId) }
                )
            }
        }
    }
}

@Composable
private fun PermissionRequiredScreen(
    onRequestPermission: () -> Unit,
    onOpenSystemSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.95f),
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier.padding(28.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(68.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.PhotoLibrary,
                            contentDescription = null,
                            modifier = Modifier.size(32.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                Spacer(modifier = Modifier.height(18.dp))
                Text(
                    text = "允许访问照片",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "完全在设备本地离线扫描重复照片，支持识别同画质与压缩副本，绝不上传任何图片。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(22.dp))
                Button(
                    onClick = onRequestPermission,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text("授予照片权限", fontWeight = FontWeight.SemiBold)
                }
                Spacer(modifier = Modifier.height(8.dp))
                TextButton(
                    onClick = onOpenSystemSettings,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("前往系统设置")
                }
            }
        }
    }
}

@Composable
private fun PartialPermissionCard(
    onGrantMore: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Outlined.WarningAmber,
                    contentDescription = null,
                    tint = Color(0xFFFF9500),
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "当前仅授予“部分照片”访问权限",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "建议改为“全部允许”，以便扫描整个相册中的重复照片。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    onClick = onGrantMore,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                ) {
                    Text("补充授权")
                }
                TextButton(onClick = onOpenSettings) {
                    Text("打开设置")
                }
            }
        }
    }
}

@Composable
private fun ScanSummaryCard(
    state: PhotoDedupeUiState,
    clusterCount: Int,
    onStartScan: () -> Unit,
    onCancelScan: () -> Unit,
    onToggleCompressedDuplicates: (Boolean) -> Unit,
    onToggleIncludeVideos: (Boolean) -> Unit,
    onOpenGlobalRuleSheet: () -> Unit,
    onClearAllSelection: () -> Unit
) {
    val progress = state.scanProgress
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            if (progress.isScanning) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = scanPhaseTitle(progress),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    TextButton(onClick = onCancelScan) {
                        Text("取消")
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                if (progress.phase == ScanPhase.QUERYING_MEDIASTORE) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(CircleShape)
                    )
                } else {
                    LinearProgressIndicator(
                        progress = { progress.fraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(CircleShape)
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = buildScanDetailText(progress),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (state.groups.isNotEmpty()) {
                                "$clusterCount 个相册分组 · ${state.groups.size} 组重复"
                            } else if (state.hasCompletedAtLeastOneScan) {
                                "相册很干净"
                            } else {
                                "扫描重复照片"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = if (state.groups.isNotEmpty()) {
                                "${state.totalDuplicateExtraCount} 个多余副本 · 最多可释放 ${formatBytes(state.totalReclaimableBytes)}"
                            } else {
                                "本地离线扫描，按分组自由定制保留顺序"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        val lastScan = state.lastScanTimestampMillis
                        if (lastScan != null && lastScan > 0L) {
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "上次扫描：${formatDateTime(lastScan)}${if (state.isRestoredFromCache) "（已从缓存恢复）" else ""}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Button(
                        onClick = onStartScan,
                        shape = RoundedCornerShape(20.dp),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = if (state.hasCompletedAtLeastOneScan) "重新扫描" else "开始扫描",
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(modifier = Modifier.height(10.dp))

                // 压缩同源图（防连拍）开关
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "包含压缩图与元数据差异图",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "识别微信等压缩副本及地点/时间不同的同源原图，自动排除连拍",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Switch(
                        checked = state.includeCompressedDuplicates,
                        onCheckedChange = onToggleCompressedDuplicates
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))
                HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(modifier = Modifier.height(8.dp))

                // 重复视频查重开关
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "包含重复视频",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "同时扫描相册中的完全相同与压缩重复视频",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Switch(
                        checked = state.includeVideos,
                        onCheckedChange = onToggleIncludeVideos
                    )
                }

                if (state.groups.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        FilledTonalButton(
                            onClick = onOpenGlobalRuleSheet,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.primary
                            )
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Tune,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "全局规则套用",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        if (state.selectedDeletionCount > 0) {
                            OutlinedButton(
                                onClick = onClearAllSelection,
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.ClearAll,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("清空勾选", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FolderClusterHeaderCard(
    cluster: FolderClusterSection,
    isExpanded: Boolean,
    selectedInCluster: Int,
    onToggleExpand: () -> Unit,
    onConfigureRule: () -> Unit,
    onClearClusterSelection: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpand),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = cluster.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = buildString {
                            append("${cluster.groups.size} 组 · 可省 ${formatBytes(cluster.totalReclaimableBytes)}")
                            if (selectedInCluster > 0) {
                                append(" · 已选 $selectedInCluster 张")
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (selectedInCluster > 0) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Icon(
                    imageVector = if (isExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = if (isExpanded) "收起" else "展开",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            val appliedSummary = cluster.appliedRuleSummary
            if (!appliedSummary.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Text(
                        text = appliedSummary,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilledTonalButton(
                    onClick = onConfigureRule,
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        contentColor = MaterialTheme.colorScheme.primary
                    )
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Tune,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (appliedSummary == null) "设定本组保留规则" else "调整本组规则",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                if (selectedInCluster > 0) {
                    TextButton(
                        onClick = onClearClusterSelection,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "清空本组",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NoDuplicatesCard(totalScanned: Int) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = Icons.Filled.CheckCircle,
                contentDescription = null,
                modifier = Modifier.size(48.dp),
                tint = MaterialTheme.colorScheme.secondary
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "未发现重复照片",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "已检查 $totalScanned 张照片，你的相册非常整洁。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun PhoneDuplicateGroupCard(
    group: DuplicateGroup,
    selectedIds: Set<Long>,
    stripSuffixEnabled: Boolean,
    repository: MediaStorePhotoRepository,
    onTogglePhoto: (Long) -> Unit,
    onKeepOnlyThis: (Long) -> Unit,
    onPreviewPhoto: (Long) -> Unit
) {
    val selectedInGroup = group.items.count { it.id in selectedIds }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = if (group.isVideoGroup) {
                            "${group.items.size} 个视频 · ${group.matchKind.label}"
                        } else {
                            "${group.items.size} 张 · ${group.matchKind.label}"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (selectedInGroup > 0) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.errorContainer
                        ) {
                            Text(
                                text = "已选 $selectedInGroup",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                Text(
                    text = "可省 ${formatBytes(group.reclaimableBytes)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (group.keepReasonBadges.isNotEmpty()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "推荐依据：${group.keepReasonBadges.joinToString(" · ")}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(
                    items = group.items,
                    key = { it.id }
                ) { photo ->
                    val isMarked = photo.id in selectedIds
                    PhotoDuplicateTile(
                        photo = photo,
                        group = group,
                        isMarkedForDelete = isMarked,
                        isRecommendedKeep = photo.id == group.recommendedKeepId && !isMarked,
                        willStripSuffix = stripSuffixEnabled && !isMarked && selectedInGroup > 0 && photo.isCopySuffixedName,
                        repository = repository,
                        modifier = Modifier.width(152.dp),
                        onToggle = { onTogglePhoto(photo.id) },
                        onKeepOnlyThis = { onKeepOnlyThis(photo.id) },
                        onPreview = { onPreviewPhoto(photo.id) }
                    )
                }
            }
        }
    }
}

@Composable
private fun TabletGroupListItem(
    group: DuplicateGroup,
    isActive: Boolean,
    selectedForDeleteCount: Int,
    repository: MediaStorePhotoRepository,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = if (isActive) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surface
        }
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PhotoThumbnailImage(
                repository = repository,
                contentUri = group.items.first().contentUri,
                contentDescription = group.items.first().displayName,
                sizePx = 220,
                modifier = Modifier
                    .size(58.dp)
                    .clip(RoundedCornerShape(10.dp))
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (group.isVideoGroup) {
                        "${group.items.size} 个视频 · ${group.matchKind.label}"
                    } else {
                        "${group.items.size} 张 · ${group.matchKind.label}"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "可省 ${formatBytes(group.reclaimableBytes)} · ${group.items.first().resolutionText}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (selectedForDeleteCount > 0) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "待清理 $selectedForDeleteCount 张",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}

@Composable
private fun TabletGroupDetailPane(
    group: DuplicateGroup,
    selectedIds: Set<Long>,
    stripSuffixEnabled: Boolean,
    repository: MediaStorePhotoRepository,
    onTogglePhoto: (Long) -> Unit,
    onKeepOnlyThis: (Long) -> Unit,
    onPreviewPhoto: (Long) -> Unit
) {
    val selectedInGroup = group.items.count { it.id in selectedIds }
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "组内对比（共 ${group.items.size} 张 · ${group.matchKind.label}）",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                if (group.keepReasonBadges.isNotEmpty()) {
                    Text(
                        text = "推荐依据：${group.keepReasonBadges.joinToString(" · ")}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
            Text(
                text = "可省 ${formatBytes(group.reclaimableBytes)}",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 196.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            items(
                items = group.items,
                key = { it.id }
            ) { photo ->
                val isMarked = photo.id in selectedIds
                PhotoDuplicateTile(
                    photo = photo,
                    group = group,
                    isMarkedForDelete = isMarked,
                    isRecommendedKeep = photo.id == group.recommendedKeepId && !isMarked,
                    willStripSuffix = stripSuffixEnabled && !isMarked && selectedInGroup > 0 && photo.isCopySuffixedName,
                    repository = repository,
                    modifier = Modifier.fillMaxWidth(),
                    onToggle = { onTogglePhoto(photo.id) },
                    onKeepOnlyThis = { onKeepOnlyThis(photo.id) },
                    onPreview = { onPreviewPhoto(photo.id) }
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PhotoDuplicateTile(
    photo: PhotoItem,
    group: DuplicateGroup,
    isMarkedForDelete: Boolean,
    isRecommendedKeep: Boolean,
    willStripSuffix: Boolean,
    repository: MediaStorePhotoRepository,
    modifier: Modifier = Modifier,
    onToggle: () -> Unit,
    onKeepOnlyThis: () -> Unit,
    onPreview: () -> Unit
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.background)
    ) {
        // 无粗边框的圆润照片区（点击看大图）
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onPreview)
        ) {
            PhotoThumbnailImage(
                repository = repository,
                contentUri = photo.contentUri,
                contentDescription = photo.displayName,
                sizePx = 420,
                modifier = Modifier.fillMaxSize()
            )

            // 选中待清理时叠加柔和暗层，对比一目了然
            if (isMarkedForDelete) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.25f))
                )
            }

            // 左上角：极简磨砂“保留”胶囊
            if (isRecommendedKeep) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.92f)
                ) {
                    Text(
                        text = "保留",
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            // 右上角：iOS Photos 风格圆形勾选按钮
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(26.dp)
                    .clip(CircleShape)
                    .background(
                        if (isMarkedForDelete) MaterialTheme.colorScheme.error
                        else Color.Black.copy(alpha = 0.35f)
                    )
                    .clickable(onClick = onToggle),
                contentAlignment = Alignment.Center
            ) {
                if (isMarkedForDelete) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = "已选待清理",
                        tint = Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(16.dp)
                            .clip(CircleShape)
                            .background(Color.Transparent)
                    )
                }
            }

            // 右下角：Apple Photos 风格视频时长胶囊
            if (photo.isVideo) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = Color.Black.copy(alpha = 0.62f)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PlayArrow,
                            contentDescription = "视频",
                            tint = Color.White,
                            modifier = Modifier.size(12.dp)
                        )
                        Spacer(modifier = Modifier.width(2.dp))
                        Text(
                            text = photo.durationText.ifBlank { "视频" },
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }

        // 下方精简两行信息 + 差异感知微标签
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(horizontal = 8.dp, vertical = 8.dp)
        ) {
            Text(
                text = photo.displayName,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "${photo.simplifiedAlbumName} · ${formatBytes(photo.sizeBytes)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            // 仅在存在差异或高价值特征时展示微标签，保持画面清爽
            val diffTags = buildList {
                if (photo.hasLocation && (group.hasLocationVariance || isRecommendedKeep)) {
                    add("地点" to Color(0xFF007AFF))
                }
                if (group.hasExifVariance && photo.exifTagCount > 0) {
                    val label = if (!photo.cameraModel.isNullOrBlank()) {
                        "${photo.cameraModel} · EXIF ${photo.exifTagCount}项"
                    } else {
                        "EXIF ${photo.exifTagCount}项"
                    }
                    add(label to Color(0xFF007AFF))
                }
                if (group.hasFormatVariance) {
                    photo.formatShortLabel?.let { fmt ->
                        val tint = if (photo.isHeifFormat) Color(0xFF34C759) else Color(0xFF8E8E93)
                        add(fmt to tint)
                    }
                }
                if (group.hasResolutionVariance) {
                    if (group.isHighestQualityInGroup(photo)) {
                        add("高清原图" to Color(0xFF34C759))
                    } else {
                        add("压缩图" to Color(0xFFFF9500))
                    }
                }
                if (photo.namingTier == NamingTier.USER_RENAMED_CLEAN ||
                    photo.namingTier == NamingTier.USER_RENAMED_SUFFIXED
                ) {
                    add("手动命名" to Color(0xFF5856D6))
                }
            }

            if (diffTags.isNotEmpty()) {
                Spacer(modifier = Modifier.height(5.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    diffTags.forEach { (label, tint) ->
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = tint.copy(alpha = 0.12f)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (label == "地点") {
                                    Icon(
                                        imageVector = Icons.Filled.LocationOn,
                                        contentDescription = null,
                                        tint = tint,
                                        modifier = Modifier.size(10.dp)
                                    )
                                    Spacer(modifier = Modifier.width(2.dp))
                                }
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = tint,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }
                }
            }

            if (group.hasTimeVariance) {
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = formatDateTime(photo.effectiveTimestampMillis),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }

            if (willStripSuffix) {
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = "→ 精简为 ${photo.strippedDisplayName}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (isMarkedForDelete) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "设为仅留此张",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clickable(onClick = onKeepOnlyThis)
                )
            }
        }
    }
}

@Composable
private fun CleanupBottomBar(
    selectedCount: Int,
    selectedBytes: Long,
    pendingRenameCount: Int,
    moveToTrash: Boolean,
    isBusy: Boolean,
    cleanupOperation: CleanupOperationState,
    onCleanupClick: () -> Unit,
    onRetrySystemConfirm: () -> Unit,
    onCancelCleanup: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
        shadowElevation = 10.dp
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)

            when {
                cleanupOperation.phase == CleanupPhase.BACKING_UP -> {
                    val percent = (cleanupOperation.fraction * 100f).toInt().coerceIn(0, 100)
                    val batchPrefix = if (cleanupOperation.totalBatches > 1) {
                        "第 ${cleanupOperation.currentBatchIndex}/${cleanupOperation.totalBatches} 批 · "
                    } else {
                        ""
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${batchPrefix}正在备份到回收站 · $percent%",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = "${formatBytes(cleanupOperation.copiedBytes)} / ${formatBytes(cleanupOperation.totalBytes)} · ${cleanupOperation.completedFiles}/${cleanupOperation.totalFiles} 项",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            TextButton(onClick = onCancelCleanup) {
                                Text("取消", color = MaterialTheme.colorScheme.error)
                            }
                        }
                        LinearProgressIndicator(
                            progress = { cleanupOperation.fraction },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(CircleShape)
                        )
                        if (cleanupOperation.currentFileName.isNotBlank()) {
                            Text(
                                text = "当前：${cleanupOperation.currentFileName}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                cleanupOperation.phase == CleanupPhase.WAITING_SYSTEM_CONFIRM && cleanupOperation.needsManualResume -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "备份已完成，等待系统确认",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "${cleanupOperation.totalFiles} 项（${formatBytes(cleanupOperation.totalBytes)}）已就绪，点击右侧继续移入",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        TextButton(onClick = onCancelCleanup) {
                            Text("取消", color = MaterialTheme.colorScheme.error)
                        }
                        Button(
                            onClick = onRetrySystemConfirm,
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Text("继续确认", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                cleanupOperation.phase == CleanupPhase.FINALIZING ||
                    (cleanupOperation.phase == CleanupPhase.WAITING_SYSTEM_CONFIRM && !cleanupOperation.needsManualResume) -> {
                    val batchPrefix = if (cleanupOperation.totalBatches > 1) {
                        "第 ${cleanupOperation.currentBatchIndex}/${cleanupOperation.totalBatches} 批 · "
                    } else {
                        ""
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = if (cleanupOperation.phase == CleanupPhase.FINALIZING) {
                                "${batchPrefix}正在完成移入并更新列表…"
                            } else {
                                "${batchPrefix}正在处理中，请在系统弹窗确认…"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(CircleShape)
                        )
                        Text(
                            text = "${cleanupOperation.totalFiles} 项 · ${formatBytes(cleanupOperation.totalBytes)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                else -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "已选 $selectedCount 项 · 释放 ${formatBytes(selectedBytes)}",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = buildString {
                                    append(if (moveToTrash) "移入回收站（安全可恢复）" else "直接永久删除，不可恢复")
                                    if (pendingRenameCount > 0) {
                                        append(" · 精简 $pendingRenameCount 项后缀")
                                    }
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (moveToTrash) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.error
                                }
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Button(
                            onClick = onCleanupClick,
                            enabled = selectedCount > 0 && !isBusy,
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (moveToTrash) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.error
                                }
                            )
                        ) {
                            Icon(
                                imageVector = if (moveToTrash) {
                                    Icons.Outlined.RestoreFromTrash
                                } else {
                                    Icons.Outlined.DeleteForever
                                },
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (isBusy) "准备中…" else if (moveToTrash) "移入回收站" else "永久删除",
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DeleteConfirmDialog(
    count: Int,
    bytes: Long,
    pendingRenameCount: Int,
    moveToTrash: Boolean,
    defaultUseSystemTrash: Boolean,
    onConfirm: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var selectedSystemTrash by remember(count, bytes, defaultUseSystemTrash) {
        mutableStateOf(defaultUseSystemTrash)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(22.dp),
        icon = {
            Icon(
                imageVector = if (moveToTrash) {
                    Icons.Outlined.DeleteOutline
                } else {
                    Icons.Outlined.DeleteForever
                },
                contentDescription = null,
                tint = if (moveToTrash) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
            )
        },
        title = {
            Text(
                text = if (moveToTrash) "选择回收站方式" else "确认永久删除？",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            val batchCount = (count + PhotoDedupeViewModel.MAX_MEDIASTORE_BATCH_SIZE - 1) /
                PhotoDedupeViewModel.MAX_MEDIASTORE_BATCH_SIZE
            val batchNote = if (batchCount > 1) {
                "所选数量超过系统单次处理上限，将自动分 $batchCount 批安全移入（每批最多 ${PhotoDedupeViewModel.MAX_MEDIASTORE_BATCH_SIZE} 项），每批确认一次即可。"
            } else {
                ""
            }
            val renameNote = if (pendingRenameCount > 0) {
                "清理完成后，还将自动去除 $pendingRenameCount 项保留文件的冗余后缀。"
            } else {
                ""
            }
            if (moveToTrash) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "即将移入 $count 项（共 ${formatBytes(bytes)}）重复文件。",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    if (batchNote.isNotEmpty()) {
                        Text(
                            text = batchNote,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { selectedSystemTrash = true },
                        shape = RoundedCornerShape(14.dp),
                        color = if (selectedSystemTrash) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.background
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = selectedSystemTrash,
                                onClick = { selectedSystemTrash = true }
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Column {
                                Text(
                                    text = "系统相册回收站（秒级完成 · 大文件推荐）",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "直接移入系统相册「最近删除」（30天可恢复），免拷贝、不占额外空间",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { selectedSystemTrash = false },
                        shape = RoundedCornerShape(14.dp),
                        color = if (!selectedSystemTrash) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.background
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = !selectedSystemTrash,
                                onClick = { selectedSystemTrash = false }
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Column {
                                Text(
                                    text = "应用内置回收站（独立备份）",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "先无损拷贝至本应用回收站再删原文件，支持随时在右上角恢复",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    if (renameNote.isNotEmpty()) {
                        Text(
                            text = renameNote,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            } else {
                Text(
                    "即将永久删除 $count 项重复文件（${formatBytes(bytes)}），删除后无法恢复。$renameNote"
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(selectedSystemTrash) },
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (moveToTrash) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error
                    }
                )
            ) {
                Text("继续")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        }
    )
}

@Composable
private fun GeneralSettingsDialog(
    sortOrder: GroupSortOrder,
    moveToTrash: Boolean,
    includeCompressed: Boolean,
    includeVideos: Boolean,
    onSelectSortOrder: (GroupSortOrder) -> Unit,
    onToggleMoveToTrash: (Boolean) -> Unit,
    onToggleIncludeCompressed: (Boolean) -> Unit,
    onToggleIncludeVideos: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(22.dp),
        title = { Text("扫描与清理设置", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "分组排序",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                GroupSortOrder.entries.forEach { order ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onSelectSortOrder(order) }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = order == sortOrder,
                            onClick = { onSelectSortOrder(order) }
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(order.label, style = MaterialTheme.typography.bodyMedium)
                    }
                }

                HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("扫描包含压缩与跨元数据副本", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "下次扫描时生效，自动排除连拍",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = includeCompressed,
                        onCheckedChange = onToggleIncludeCompressed
                    )
                }

                HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("包含重复视频", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "扫描相册中的重复视频文件与压缩视频副本",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = includeVideos,
                        onCheckedChange = onToggleIncludeVideos
                    )
                }

                HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Shield,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Text("移入应用回收站（推荐）", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = "先无损备份再删原副本，防止误删",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Switch(
                        checked = moveToTrash,
                        onCheckedChange = onToggleMoveToTrash
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss, shape = RoundedCornerShape(12.dp)) {
                Text("完成")
            }
        }
    )
}

private fun scanPhaseTitle(progress: ScanProgress): String = when (progress.phase) {
    ScanPhase.QUERYING_MEDIASTORE -> "正在读取相册照片…"
    ScanPhase.GROUPING_BY_SIZE -> "正在快速初筛重复文件…"
    ScanPhase.HASHING_CANDIDATES -> "正在精确比对文件内容…"
    ScanPhase.ANALYZING_SIMILAR_FRAMES -> "正在识别压缩图与防连拍校验…"
    else -> "正在处理…"
}

private fun buildScanDetailText(progress: ScanProgress): String {
    return when (progress.phase) {
        ScanPhase.QUERYING_MEDIASTORE -> "正在读取设备图库照片信息"
        ScanPhase.GROUPING_BY_SIZE -> "已读取 ${progress.totalPhotosInLibrary} 张照片"
        ScanPhase.HASHING_CANDIDATES ->
            "共 ${progress.totalPhotosInLibrary} 张 · 正在校验 ${progress.hashedCount}/${progress.candidateCount} 张候选图"
        ScanPhase.ANALYZING_SIMILAR_FRAMES ->
            "正在提取防连拍同源帧特征（${progress.visualAnalyzedCount}/${progress.visualTotalCount}）"
        else -> ""
    }
}
