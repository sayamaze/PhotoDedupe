package com.photodedupe.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.ClearAll
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import com.photodedupe.app.data.AppTrashManager
import com.photodedupe.app.data.MediaStorePhotoRepository
import com.photodedupe.app.data.TrashedPhotoEntry
import com.photodedupe.app.model.ClusterRetentionRule
import com.photodedupe.app.model.DuplicateGroup
import com.photodedupe.app.model.FolderClusterSection
import com.photodedupe.app.model.GroupSortOrder
import com.photodedupe.app.model.KeepStrategy
import com.photodedupe.app.model.PhotoItem
import com.photodedupe.app.model.ScanPhase
import com.photodedupe.app.model.ScanProgress
import com.photodedupe.app.ui.components.PhotoPreviewDialog
import com.photodedupe.app.ui.components.PhotoThumbnailImage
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
    onApplySmartSelection: () -> Unit,
    onClearSelection: () -> Unit,
    onTogglePhotoSelection: (String, Long) -> Unit,
    onKeepOnlyThis: (String, Long) -> Unit,
    onSelectGroup: (String) -> Unit,
    onOpenPreview: (String, Long) -> Unit,
    onClosePreview: () -> Unit,
    onOpenTrashBin: () -> Unit,
    onCloseTrashBin: () -> Unit,
    onRestoreTrashEntries: (List<TrashedPhotoEntry>) -> Unit,
    onDeleteTrashEntries: (List<TrashedPhotoEntry>) -> Unit,
    onToggleClusterExpanded: (String) -> Unit,
    onApplyClusterRule: (String, ClusterRetentionRule, Boolean) -> Unit,
    onClearClusterSelection: (String) -> Unit,
    onChangeKeepStrategy: (KeepStrategy) -> Unit,
    onChangeSortOrder: (GroupSortOrder) -> Unit,
    onToggleMoveToTrash: (Boolean) -> Unit,
    onRequestDelete: () -> Unit,
    onConfirmDelete: () -> Unit,
    onDismissDeleteConfirm: () -> Unit,
    onClearBannerMessage: () -> Unit
) {
    val snackbarHostState = remember { SnackbarHostState() }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var activeClusterForRulePicker by remember { mutableStateOf<FolderClusterSection?>(null) }
    val folderClusters = remember(state.groups, state.clusterRuleLabels) { state.folderClusters }

    LaunchedEffect(state.bannerMessage) {
        val message = state.bannerMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        onClearBannerMessage()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "重复照片清理",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "基于 SHA-256 精确查重 · 100% 本地安全",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onOpenTrashBin) {
                        BadgedBox(
                            badge = {
                                if (state.trashEntries.isNotEmpty()) {
                                    Badge {
                                        Text(
                                            text = if (state.trashEntries.size > 99) "99+" else "${state.trashEntries.size}"
                                        )
                                    }
                                }
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.RestoreFromTrash,
                                contentDescription = "应用回收站"
                            )
                        }
                    }
                    if (!state.scanProgress.isScanning &&
                        (state.permissionState == PermissionAccessState.FULL_ACCESS ||
                            state.permissionState == PermissionAccessState.PARTIAL_ACCESS)
                    ) {
                        IconButton(onClick = onStartScan) {
                            Icon(
                                imageVector = Icons.Outlined.Refresh,
                                contentDescription = "重新扫描"
                            )
                        }
                    }
                    IconButton(onClick = { showSettingsDialog = true }) {
                        Icon(
                            imageVector = Icons.Outlined.Tune,
                            contentDescription = "清理策略与设置"
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        bottomBar = {
            if (state.groups.isNotEmpty() && !state.scanProgress.isScanning) {
                CleanupBottomBar(
                    selectedCount = state.selectedDeletionCount,
                    selectedBytes = state.selectedDeletionBytes,
                    moveToTrash = state.moveToTrash,
                    isBusy = state.isTrashOperationBusy,
                    onCleanupClick = onRequestDelete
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
                    onApplySmartSelection = onApplySmartSelection,
                    onClearSelection = onClearSelection,
                    onToggleClusterExpanded = onToggleClusterExpanded,
                    onOpenClusterRulePicker = { activeClusterForRulePicker = it },
                    onClearClusterSelection = onClearClusterSelection,
                    onSelectGroup = onSelectGroup,
                    onTogglePhotoSelection = onTogglePhotoSelection,
                    onKeepOnlyThis = onKeepOnlyThis,
                    onOpenPreview = onOpenPreview,
                    onOpenSettings = { showSettingsDialog = true }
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
                    onApplySmartSelection = onApplySmartSelection,
                    onClearSelection = onClearSelection,
                    onToggleClusterExpanded = onToggleClusterExpanded,
                    onOpenClusterRulePicker = { activeClusterForRulePicker = it },
                    onClearClusterSelection = onClearClusterSelection,
                    onTogglePhotoSelection = onTogglePhotoSelection,
                    onKeepOnlyThis = onKeepOnlyThis,
                    onOpenPreview = onOpenPreview,
                    onOpenSettings = { showSettingsDialog = true }
                )
            }
        }
    }

    // 全屏同组照片对比预览
    val previewCtx = state.previewContext
    if (previewCtx != null) {
        val group = state.groups.firstOrNull { it.sha256 == previewCtx.groupSha256 }
        if (group != null) {
            PhotoPreviewDialog(
                group = group,
                initialPhotoId = previewCtx.initialPhotoId,
                selectedForDeletionIds = state.selectedForDeletionIds,
                repository = repository,
                onToggleSelection = { photoId -> onTogglePhotoSelection(group.sha256, photoId) },
                onKeepOnlyThis = { photoId -> onKeepOnlyThis(group.sha256, photoId) },
                onDismiss = onClosePreview
            )
        }
    }

    // 单大组自定义保留规则弹窗
    val rulePickerCluster = activeClusterForRulePicker
    if (rulePickerCluster != null) {
        ClusterRetentionPickerDialog(
            cluster = rulePickerCluster,
            onApplyRule = { rule, alwaysPreferLocation ->
                onApplyClusterRule(rulePickerCluster.clusterKey, rule, alwaysPreferLocation)
                activeClusterForRulePicker = null
            },
            onClearClusterSelection = {
                onClearClusterSelection(rulePickerCluster.clusterKey)
                activeClusterForRulePicker = null
            },
            onDismiss = { activeClusterForRulePicker = null }
        )
    }

    // 应用内置回收站弹窗
    if (state.showTrashBinDialog) {
        TrashBinDialog(
            entries = state.trashEntries,
            trashManager = trashManager,
            isBusy = state.isTrashOperationBusy,
            onRestoreSingle = { entry -> onRestoreTrashEntries(listOf(entry)) },
            onDeleteSingle = { entry -> onDeleteTrashEntries(listOf(entry)) },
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
            moveToTrash = state.moveToTrash,
            onConfirm = onConfirmDelete,
            onDismiss = onDismissDeleteConfirm
        )
    }

    // 策略与设置弹窗
    if (showSettingsDialog) {
        StrategySettingsDialog(
            keepStrategy = state.keepStrategy,
            sortOrder = state.sortOrder,
            moveToTrash = state.moveToTrash,
            onSelectKeepStrategy = onChangeKeepStrategy,
            onSelectSortOrder = onChangeSortOrder,
            onToggleMoveToTrash = onToggleMoveToTrash,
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
    onApplySmartSelection: () -> Unit,
    onClearSelection: () -> Unit,
    onToggleClusterExpanded: (String) -> Unit,
    onOpenClusterRulePicker: (FolderClusterSection) -> Unit,
    onClearClusterSelection: (String) -> Unit,
    onTogglePhotoSelection: (String, Long) -> Unit,
    onKeepOnlyThis: (String, Long) -> Unit,
    onOpenPreview: (String, Long) -> Unit,
    onOpenSettings: () -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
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
            ScanStatusCard(
                state = state,
                clusterCount = clusters.size,
                onStartScan = onStartScan,
                onCancelScan = onCancelScan,
                onApplySmartSelection = onApplySmartSelection,
                onClearSelection = onClearSelection,
                onOpenSettings = onOpenSettings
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
            item(key = "cluster_header_${cluster.clusterKey}") {
                FolderClusterHeaderCard(
                    cluster = cluster,
                    isExpanded = isExpanded,
                    selectedInCluster = selectedInCluster,
                    onToggleExpand = { onToggleClusterExpanded(cluster.clusterKey) },
                    onChooseRetentionRule = { onOpenClusterRulePicker(cluster) },
                    onClearClusterSelection = { onClearClusterSelection(cluster.clusterKey) }
                )
            }
            if (isExpanded) {
                items(
                    items = cluster.groups,
                    key = { "${cluster.clusterKey}_${it.sha256}" }
                ) { group ->
                    PhoneDuplicateGroupCard(
                        group = group,
                        selectedIds = state.selectedForDeletionIds,
                        repository = repository,
                        onTogglePhoto = { photoId -> onTogglePhotoSelection(group.sha256, photoId) },
                        onKeepOnlyThis = { photoId -> onKeepOnlyThis(group.sha256, photoId) },
                        onPreviewPhoto = { photoId -> onOpenPreview(group.sha256, photoId) }
                    )
                }
            }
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
    onApplySmartSelection: () -> Unit,
    onClearSelection: () -> Unit,
    onToggleClusterExpanded: (String) -> Unit,
    onOpenClusterRulePicker: (FolderClusterSection) -> Unit,
    onClearClusterSelection: (String) -> Unit,
    onSelectGroup: (String) -> Unit,
    onTogglePhotoSelection: (String, Long) -> Unit,
    onKeepOnlyThis: (String, Long) -> Unit,
    onOpenPreview: (String, Long) -> Unit,
    onOpenSettings: () -> Unit
) {
    Row(modifier = Modifier.fillMaxSize()) {
        // 左侧栏：扫描控制与按相册目录归类的重复组列表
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
                ScanStatusCard(
                    state = state,
                    clusterCount = clusters.size,
                    onStartScan = onStartScan,
                    onCancelScan = onCancelScan,
                    onApplySmartSelection = onApplySmartSelection,
                    onClearSelection = onClearSelection,
                    onOpenSettings = onOpenSettings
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
                        onChooseRetentionRule = { onOpenClusterRulePicker(cluster) },
                        onClearClusterSelection = { onClearClusterSelection(cluster.clusterKey) }
                    )
                }
                if (isExpanded) {
                    items(
                        items = cluster.groups,
                        key = { "tablet_${cluster.clusterKey}_${it.sha256}" }
                    ) { group ->
                        val isSelectedGroup = group.sha256 == state.activeDetailGroup?.sha256
                        val selectedCountInGroup = group.items.count { it.id in state.selectedForDeletionIds }
                        TabletGroupListItem(
                            group = group,
                            isActive = isSelectedGroup,
                            selectedForDeleteCount = selectedCountInGroup,
                            repository = repository,
                            onClick = { onSelectGroup(group.sha256) }
                        )
                    }
                }
            }
        }

        VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        // 右侧栏：当前选中重复组的大图网格对比区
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
                            modifier = Modifier.size(56.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = if (state.scanProgress.isScanning) {
                                "正在扫描手机与平板中的重复照片…"
                            } else {
                                "点击左侧“开始扫描”，即可在此处对比各组重复照片详情"
                            },
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                TabletGroupDetailPane(
                    group = detailGroup,
                    selectedIds = state.selectedForDeletionIds,
                    repository = repository,
                    onTogglePhoto = { photoId -> onTogglePhotoSelection(detailGroup.sha256, photoId) },
                    onKeepOnlyThis = { photoId -> onKeepOnlyThis(detailGroup.sha256, photoId) },
                    onPreviewPhoto = { photoId -> onOpenPreview(detailGroup.sha256, photoId) }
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
        Card(
            modifier = Modifier.fillMaxWidth(0.95f),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
            )
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(72.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.PhotoLibrary,
                            contentDescription = null,
                            modifier = Modifier.size(36.dp),
                            tint = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = "需要访问手机中的照片",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "本应用完全离线运行，仅在设备本地计算文件 SHA-256 哈希，找出 100% 完全相同的重复照片，绝不会上传任何图片或数据。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(20.dp))
                Button(
                    onClick = onRequestPermission,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("授予照片访问权限")
                }
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = onOpenSystemSettings,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("前往系统设置手动开启")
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
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer
        )
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Outlined.WarningAmber,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onTertiaryContainer
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "当前仅授予“部分照片”权限",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "系统限制下只能扫描你勾选的照片。建议在权限弹窗中选择“全部允许”，或到系统设置中改为“始终允许全部”。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer
            )
            Spacer(modifier = Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = onGrantMore) {
                    Text("补充授权照片")
                }
                TextButton(onClick = onOpenSettings) {
                    Text("打开权限设置")
                }
            }
        }
    }
}

@Composable
private fun ScanStatusCard(
    state: PhotoDedupeUiState,
    clusterCount: Int,
    onStartScan: () -> Unit,
    onCancelScan: () -> Unit,
    onApplySmartSelection: () -> Unit,
    onClearSelection: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val progress = state.scanProgress
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.48f)
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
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
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(
                        progress = { progress.fraction },
                        modifier = Modifier.fillMaxWidth()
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
                                "已按相册分为 $clusterCount 个大组 · 共 ${state.groups.size} 组重复"
                            } else if (state.hasCompletedAtLeastOneScan) {
                                "扫描完成 · 未发现重复照片"
                            } else {
                                "准备就绪"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = if (state.groups.isNotEmpty()) {
                                "共 ${state.totalDuplicateExtraCount} 张多余副本 · 最多可释放 ${formatBytes(state.totalReclaimableBytes)}"
                            } else {
                                "点击右侧按钮扫描全机照片（支持 JPEG / PNG / HEIC / RAW 等）"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Button(onClick = onStartScan) {
                        Icon(
                            imageVector = Icons.Outlined.PlayArrow,
                            contentDescription = null
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(if (state.hasCompletedAtLeastOneScan) "重新扫描" else "开始扫描")
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AssistChip(
                        onClick = onOpenSettings,
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.Settings,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        label = {
                            Text(
                                text = state.keepStrategy.label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    )
                    if (state.groups.isNotEmpty()) {
                        AssistChip(
                            onClick = onApplySmartSelection,
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Outlined.AutoFixHigh,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            label = { Text("智能全选") }
                        )
                        if (state.selectedDeletionCount > 0) {
                            AssistChip(
                                onClick = onClearSelection,
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Outlined.ClearAll,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                label = { Text("清空") }
                            )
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
    onChooseRetentionRule: () -> Unit,
    onClearClusterSelection: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpand),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Outlined.Folder,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = cluster.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "${cluster.groups.size} 组重复（${cluster.totalExtraDuplicateCount} 张多余）· 可释放 ${formatBytes(cluster.totalReclaimableBytes)} · 已选 $selectedInCluster 张",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    imageVector = if (isExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = if (isExpanded) "收起分组" else "展开分组",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (!cluster.appliedRuleLabel.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Text(
                        text = "当前保留方式：${cluster.appliedRuleLabel}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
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
                    onClick = onChooseRetentionRule,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Tune,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("选择本组保留方式", style = MaterialTheme.typography.labelMedium)
                }
                if (selectedInCluster > 0) {
                    TextButton(
                        onClick = onClearClusterSelection,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text("清空本组勾选", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun ClusterRetentionPickerDialog(
    cluster: FolderClusterSection,
    onApplyRule: (ClusterRetentionRule, Boolean) -> Unit,
    onClearClusterSelection: () -> Unit,
    onDismiss: () -> Unit
) {
    var alwaysPreferLocation by remember(cluster.clusterKey) { mutableStateOf(true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text("选择本大组保留方式", style = MaterialTheme.typography.titleLarge)
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "${cluster.title}（共 ${cluster.groups.size} 组）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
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
                            imageVector = Icons.Filled.LocationOn,
                            contentDescription = null,
                            tint = Color(0xFF0288D1),
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Column {
                            Text("绝对优先保留含地点照片", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                text = "关闭后可严格按下方所选目录或规则保留",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Switch(
                        checked = alwaysPreferLocation,
                        onCheckedChange = { alwaysPreferLocation = it }
                    )
                }

                HorizontalDivider()

                if (cluster.isCrossFolder) {
                    Text(
                        text = "按指定相册目录保留（清理其他目录副本）",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    cluster.distinctFolders.forEach { folder ->
                        OutlinedButton(
                            onClick = {
                                onApplyRule(
                                    ClusterRetentionRule.PreferFolder(folder),
                                    alwaysPreferLocation
                                )
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Folder,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "保留「$folder」",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    HorizontalDivider()
                }

                Text(
                    text = "按规则自动选择",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )

                val generalRules = listOf(
                    ClusterRetentionRule.SmartDefault,
                    ClusterRetentionRule.OriginalFilename,
                    ClusterRetentionRule.Earliest,
                    ClusterRetentionRule.Latest
                )
                generalRules.forEach { rule ->
                    FilledTonalButton(
                        onClick = { onApplyRule(rule, alwaysPreferLocation) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(rule.displayLabel())
                    }
                }

                HorizontalDivider()

                TextButton(
                    onClick = onClearClusterSelection,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("清空本大组勾选（改为手动自选）")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭")
            }
        }
    )
}

@Composable
private fun NoDuplicatesCard(totalScanned: Int) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = Icons.Filled.CheckCircle,
                contentDescription = null,
                modifier = Modifier.size(48.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "相册非常干净！",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "已检查 $totalScanned 张照片，没有发现文件字节完全相同的副本。",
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
    repository: MediaStorePhotoRepository,
    onTogglePhoto: (Long) -> Unit,
    onKeepOnlyThis: (Long) -> Unit,
    onPreviewPhoto: (Long) -> Unit
) {
    val selectedInGroup = group.items.count { it.id in selectedIds }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${group.items.size} 张完全相同 · 单张 ${formatBytes(group.fileSizeBytes)}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "SHA-256 ${group.shortHash}… · 已选清理 $selectedInGroup 张",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Text(
                        text = "可省 ${formatBytes(group.reclaimableBytes)}",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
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
                        isMarkedForDelete = isMarked,
                        isRecommendedKeep = photo.id == group.recommendedKeepId && !isMarked,
                        repository = repository,
                        modifier = Modifier.width(142.dp),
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
    val containerColor = if (isActive) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
    } else {
        MaterialTheme.colorScheme.surface
    }
    val borderColor = if (isActive) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        border = BorderStroke(if (isActive) 1.5.dp else 1.dp, borderColor)
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PhotoThumbnailImage(
                repository = repository,
                contentUri = group.items.first().contentUri,
                contentDescription = group.items.first().displayName,
                sizePx = 240,
                modifier = Modifier
                    .size(64.dp)
                    .clip(RoundedCornerShape(10.dp))
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${group.items.size} 张重复 · 可释放 ${formatBytes(group.reclaimableBytes)}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "单张 ${formatBytes(group.fileSizeBytes)} · ${group.items.first().resolutionText}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "已勾选清理 $selectedForDeleteCount / ${group.items.size} 张",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (selectedForDeleteCount > 0) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
        }
    }
}

@Composable
private fun TabletGroupDetailPane(
    group: DuplicateGroup,
    selectedIds: Set<Long>,
    repository: MediaStorePhotoRepository,
    onTogglePhoto: (Long) -> Unit,
    onKeepOnlyThis: (Long) -> Unit,
    onPreviewPhoto: (Long) -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "组内照片对比（共 ${group.items.size} 张）",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "SHA-256: ${group.sha256.take(24)}… · 单张大小 ${formatBytes(group.fileSizeBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.secondaryContainer
            ) {
                Text(
                    text = "可释放 ${formatBytes(group.reclaimableBytes)}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Spacer(modifier = Modifier.height(12.dp))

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
                    isMarkedForDelete = isMarked,
                    isRecommendedKeep = photo.id == group.recommendedKeepId && !isMarked,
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

@Composable
private fun PhotoDuplicateTile(
    photo: PhotoItem,
    isMarkedForDelete: Boolean,
    isRecommendedKeep: Boolean,
    repository: MediaStorePhotoRepository,
    modifier: Modifier = Modifier,
    onToggle: () -> Unit,
    onKeepOnlyThis: () -> Unit,
    onPreview: () -> Unit
) {
    val borderColor = when {
        isMarkedForDelete -> MaterialTheme.colorScheme.error
        isRecommendedKeep -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.outlineVariant
    }

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .border(width = if (isMarkedForDelete || isRecommendedKeep) 2.dp else 1.dp, color = borderColor, shape = RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clickable(onClick = onPreview)
        ) {
            PhotoThumbnailImage(
                repository = repository,
                contentUri = photo.contentUri,
                contentDescription = photo.displayName,
                sizePx = 420,
                modifier = Modifier.fillMaxSize()
            )

            // 文件夹标签
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(6.dp),
                shape = RoundedCornerShape(6.dp),
                color = Color.Black.copy(alpha = 0.65f)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Folder,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(12.dp)
                    )
                    Spacer(modifier = Modifier.width(3.dp))
                    Text(
                        text = shortFolderLabel(photo),
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // 放大提示角标
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(6.dp),
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.5f)
            ) {
                Icon(
                    imageVector = Icons.Outlined.ZoomIn,
                    contentDescription = "查看大图",
                    tint = Color.White,
                    modifier = Modifier
                        .padding(4.dp)
                        .size(16.dp)
                )
            }

            // 勾选框
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.45f))
                    .clickable(onClick = onToggle)
                    .padding(4.dp)
            ) {
                Icon(
                    imageVector = if (isMarkedForDelete) {
                        Icons.Filled.CheckCircle
                    } else {
                        Icons.Outlined.RadioButtonUnchecked
                    },
                    contentDescription = if (isMarkedForDelete) "已标记清理" else "保留此照片",
                    tint = if (isMarkedForDelete) MaterialTheme.colorScheme.error else Color.White,
                    modifier = Modifier.size(22.dp)
                )
            }

            // 左上角徽标列：建议保留 + 地点信息
            Column(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (isRecommendedKeep) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.primary
                    ) {
                        Text(
                            text = "建议保留",
                            color = MaterialTheme.colorScheme.onPrimary,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                if (photo.hasLocation) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = Color(0xE60277BD)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Filled.LocationOn,
                                contentDescription = "包含地点信息",
                                tint = Color.White,
                                modifier = Modifier.size(12.dp)
                            )
                            Spacer(modifier = Modifier.width(2.dp))
                            Text(
                                text = "有地点",
                                color = Color.White,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(horizontal = 8.dp, vertical = 6.dp)
        ) {
            Text(
                text = photo.displayName,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = formatDateTime(photo.effectiveTimestampMillis),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
            if (isMarkedForDelete) {
                Spacer(modifier = Modifier.height(2.dp))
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
    moveToTrash: Boolean,
    isBusy: Boolean,
    onCleanupClick: () -> Unit
) {
    Surface(
        tonalElevation = 8.dp,
        shadowElevation = 8.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (selectedCount > 0) {
                        "已选 $selectedCount 张 · 释放 ${formatBytes(selectedBytes)}"
                    } else {
                        "未选择待清理照片"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = if (moveToTrash) "将移入本应用回收站（随时可恢复原相册）" else "注意：将直接永久删除，不可恢复",
                    style = MaterialTheme.typography.bodySmall,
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
                    contentDescription = null
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (isBusy) "备份中…" else if (moveToTrash) "移入回收站" else "永久删除")
            }
        }
    }
}

@Composable
private fun DeleteConfirmDialog(
    count: Int,
    bytes: Long,
    moveToTrash: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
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
            Text(if (moveToTrash) "确认移入本应用回收站？" else "确认永久删除这些照片？")
        },
        text = {
            Text(
                if (moveToTrash) {
                    "将先把 $count 张重复照片（共 ${formatBytes(bytes)}）无损备份到本应用回收站，再由系统移除原相册副本。后续可随时在右上角「回收站」一键恢复回原相册，或彻底清空释放空间。"
                } else {
                    "即将永久删除 $count 张重复照片（共 ${formatBytes(bytes)}），删除后无法恢复，请确认已保留需要的照片。"
                }
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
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
private fun StrategySettingsDialog(
    keepStrategy: KeepStrategy,
    sortOrder: GroupSortOrder,
    moveToTrash: Boolean,
    onSelectKeepStrategy: (KeepStrategy) -> Unit,
    onSelectSortOrder: (GroupSortOrder) -> Unit,
    onToggleMoveToTrash: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("清理策略与安全设置") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "自动保留策略",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                KeepStrategy.entries.forEach { strategy ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onSelectKeepStrategy(strategy) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = strategy == keepStrategy,
                            onClick = { onSelectKeepStrategy(strategy) }
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Column {
                            Text(strategy.label, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = strategy.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                Text(
                    text = "分组排序方式",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                GroupSortOrder.entries.forEach { order ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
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

                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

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
                            Text("移入本应用回收站（推荐）", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = "先无损备份再删原副本，可在右上角回收站恢复或彻底清空",
                                style = MaterialTheme.typography.bodySmall,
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
            Button(onClick = onDismiss) {
                Text("完成")
            }
        }
    )
}

private fun scanPhaseTitle(progress: ScanProgress): String = when (progress.phase) {
    ScanPhase.QUERYING_MEDIASTORE -> "正在读取相册照片列表…"
    ScanPhase.GROUPING_BY_SIZE -> "正在按文件大小快速筛选…"
    ScanPhase.HASHING_CANDIDATES -> "正在校验文件 SHA-256 哈希…"
    else -> "正在处理…"
}

private fun buildScanDetailText(progress: ScanProgress): String {
    return when (progress.phase) {
        ScanPhase.QUERYING_MEDIASTORE -> "正在向系统图库查询非回收站照片"
        ScanPhase.GROUPING_BY_SIZE -> "已读取 ${progress.totalPhotosInLibrary} 张照片，正在比对字节大小"
        ScanPhase.HASHING_CANDIDATES ->
            "共 ${progress.totalPhotosInLibrary} 张照片 · 仅需校验 ${progress.candidateCount} 张同体积候选图（已完成 ${progress.hashedCount}/${progress.candidateCount}）"
        else -> ""
    }
}

private fun shortFolderLabel(photo: PhotoItem): String {
    if (photo.isCameraFolder) return "相机原图"
    val clean = photo.relativePath.trim('/').substringAfterLast('/', "")
    return clean.ifBlank { photo.bucketName.ifBlank { "相册" } }
}
