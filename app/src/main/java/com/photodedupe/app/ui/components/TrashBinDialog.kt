package com.photodedupe.app.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Photo
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.photodedupe.app.data.AppTrashManager
import com.photodedupe.app.data.MediaStorePhotoRepository
import com.photodedupe.app.data.TrashedPhotoEntry
import com.photodedupe.app.engine.PhotoNameAndTimeAnalyzer
import com.photodedupe.app.engine.TrashAuditFinding
import com.photodedupe.app.engine.TrashAuditProgress
import com.photodedupe.app.engine.TrashAuditReport
import com.photodedupe.app.engine.TrashRiskType
import com.photodedupe.app.ui.formatBytes

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrashBinDialog(
    entries: List<TrashedPhotoEntry>,
    trashManager: AppTrashManager,
    repository: MediaStorePhotoRepository,
    isBusy: Boolean,
    isAuditing: Boolean,
    auditProgress: TrashAuditProgress,
    auditReport: TrashAuditReport?,
    onRunSafetyAudit: () -> Unit,
    onCancelSafetyAudit: () -> Unit,
    onRestoreSingle: (TrashedPhotoEntry) -> Unit,
    onDeleteSingle: (TrashedPhotoEntry) -> Unit,
    onRestoreBatch: (List<TrashedPhotoEntry>) -> Unit,
    onRestoreAll: () -> Unit,
    onEmptyAll: () -> Unit,
    onDismiss: () -> Unit
) {
    var showEmptyConfirm by remember { mutableStateOf(false) }
    var selectedRiskFilter by remember { mutableStateOf<TrashRiskType?>(null) }
    val totalBytes = remember(entries) { entries.sumOf { it.sizeBytes } }

    val filteredFindings = remember(auditReport, selectedRiskFilter) {
        val all = auditReport?.findings.orEmpty()
        if (selectedRiskFilter == null) all else all.filter { selectedRiskFilter in it.risks }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                text = "回收站（${entries.size}）",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = if (entries.isEmpty()) {
                                    "回收站为空"
                                } else {
                                    "共占用 ${formatBytes(totalBytes)} · 可无损恢复回原相册"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "关闭回收站"
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background
                    )
                )
            },
            bottomBar = {
                if (entries.isNotEmpty()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        shadowElevation = 8.dp
                    ) {
                        Column {
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.outlineVariant
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .navigationBarsPadding()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                FilledTonalButton(
                                    onClick = onRestoreAll,
                                    enabled = !isBusy && !isAuditing,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(46.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.RestoreFromTrash,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("全部恢复")
                                }
                                Button(
                                    onClick = { showEmptyConfirm = true },
                                    enabled = !isBusy && !isAuditing,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(46.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.error
                                    )
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.DeleteForever,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("清空回收站")
                                }
                            }
                        }
                    }
                }
            }
        ) { innerPadding ->
            if (entries.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Outlined.RestoreFromTrash,
                            contentDescription = null,
                            modifier = Modifier.size(52.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "回收站暂无照片",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "清理的重复照片会先无损暂存于此，确认无误后再彻底清空释放空间。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // 顶部显式「清空前安全校验」一级入口卡片
                    item(key = "trash_safety_audit_card") {
                        TrashSafetyAuditCard(
                            totalEntries = entries.size,
                            isAuditing = isAuditing,
                            isBusy = isBusy,
                            progress = auditProgress,
                            report = auditReport,
                            selectedFilter = selectedRiskFilter,
                            onSelectFilter = { selectedRiskFilter = it },
                            onRunAudit = onRunSafetyAudit,
                            onCancelAudit = onCancelSafetyAudit,
                            onRestoreAllRisks = {
                                val riskEntries = auditReport?.findings?.map { it.entry }.orEmpty()
                                if (riskEntries.isNotEmpty()) {
                                    onRestoreBatch(riskEntries)
                                }
                            }
                        )
                    }

                    // 若校验发现风险，优先展示逐项左右对比列表
                    if (auditReport != null && filteredFindings.isNotEmpty()) {
                        item(key = "audit_findings_header") {
                            Text(
                                text = "疑似误删风险对比（${filteredFindings.size} 项）",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(top = 4.dp, start = 4.dp)
                            )
                        }
                        items(
                            items = filteredFindings,
                            key = { "risk_${it.entry.trashId}" }
                        ) { finding ->
                            TrashAuditFindingCard(
                                finding = finding,
                                trashManager = trashManager,
                                repository = repository,
                                isBusy = isBusy,
                                onRestore = { onRestoreSingle(finding.entry) }
                            )
                        }
                        item(key = "all_trash_header") {
                            Text(
                                text = "全部回收站文件（${entries.size}）",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 8.dp, start = 4.dp)
                            )
                        }
                    }

                    items(items = entries, key = { it.trashId }) { entry ->
                        TrashPhotoItemCard(
                            entry = entry,
                            trashManager = trashManager,
                            isBusy = isBusy,
                            onRestore = { onRestoreSingle(entry) },
                            onDeleteForever = { onDeleteSingle(entry) }
                        )
                    }
                }
            }
        }
    }

    if (showEmptyConfirm) {
        val riskCount = auditReport?.findings?.size ?: 0
        AlertDialog(
            onDismissRequest = { showEmptyConfirm = false },
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(22.dp),
            icon = {
                Icon(
                    imageVector = Icons.Outlined.DeleteForever,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = { Text("确认彻底清空回收站？", fontWeight = FontWeight.Bold) },
            text = {
                val riskWarning = if (riskCount > 0) {
                    "\n\n注意：当前安全校验仍有 $riskCount 项疑似误删风险尚未恢复，建议先核对后再清空。"
                } else {
                    ""
                }
                Text("将永久删除回收站中的 ${entries.size} 项文件，立即释放 ${formatBytes(totalBytes)} 存储空间，此操作不可恢复。$riskWarning")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showEmptyConfirm = false
                        onEmptyAll()
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error
                    )
                ) {
                    Text("彻底清空")
                }
            },
            dismissButton = {
                TextButton(onClick = { showEmptyConfirm = false }) {
                    Text("取消")
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrashSafetyAuditCard(
    totalEntries: Int,
    isAuditing: Boolean,
    isBusy: Boolean,
    progress: TrashAuditProgress,
    report: TrashAuditReport?,
    selectedFilter: TrashRiskType?,
    onSelectFilter: (TrashRiskType?) -> Unit,
    onRunAudit: () -> Unit,
    onCancelAudit: () -> Unit,
    onRestoreAllRisks: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            when {
                isAuditing -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "正在执行安全校验…",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        TextButton(onClick = onCancelAudit) {
                            Text("取消")
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { progress.fraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(CircleShape)
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "正在比对回收站与相册保留项的 EXIF、地点与体积（${progress.checkedCount}/${progress.totalCount}）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                report == null -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.VerifiedUser,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(26.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "清空前安全校验",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "一键排查 EXIF 缺失、地点丢失、删大留小三类误删风险",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(
                            onClick = onRunAudit,
                            enabled = !isBusy && totalEntries > 0,
                            shape = RoundedCornerShape(14.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                        ) {
                            Text("开始校验", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                !report.hasAnyRisk -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(26.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "安全校验通过 · 未发现误删风险",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.secondary
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "已核对 ${report.matchedCounterpartCount}/${report.totalAuditedCount} 项：EXIF、地点与存储体积均无降级，可放心清空",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        TextButton(onClick = onRunAudit, enabled = !isBusy) {
                            Text("重检")
                        }
                    }
                }

                else -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "发现 ${report.findings.size} 项疑似误删风险",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.error
                            )
                            Text(
                                text = "已核对 ${report.matchedCounterpartCount}/${report.totalAuditedCount} 项，建议先核对并恢复误删原图",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        TextButton(onClick = onRunAudit, enabled = !isBusy) {
                            Text("重检")
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    // 3 项风险分类筛选胶囊
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AuditFilterPill(
                            label = "全部 (${report.findings.size})",
                            selected = selectedFilter == null,
                            onClick = { onSelectFilter(null) }
                        )
                        AuditFilterPill(
                            label = "EXIF缺失 (${report.exifRiskCount})",
                            selected = selectedFilter == TrashRiskType.EXIF_DEGRADED,
                            onClick = { onSelectFilter(TrashRiskType.EXIF_DEGRADED) }
                        )
                        AuditFilterPill(
                            label = "丢地点 (${report.locationRiskCount})",
                            selected = selectedFilter == TrashRiskType.LOCATION_LOST,
                            onClick = { onSelectFilter(TrashRiskType.LOCATION_LOST) }
                        )
                        AuditFilterPill(
                            label = "删大留小 (${report.largerDeletedRiskCount})",
                            selected = selectedFilter == TrashRiskType.LARGER_FILE_DELETED,
                            onClick = { onSelectFilter(TrashRiskType.LARGER_FILE_DELETED) }
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    Button(
                        onClick = onRestoreAllRisks,
                        enabled = !isBusy,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.RestoreFromTrash,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "一键恢复全部 ${report.findings.size} 项风险文件",
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AuditFilterPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.background
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) Color.White else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrashAuditFindingCard(
    finding: TrashAuditFinding,
    trashManager: AppTrashManager,
    repository: MediaStorePhotoRepository,
    isBusy: Boolean,
    onRestore: () -> Unit
) {
    val trashedThumb by produceState<ImageBitmap?>(initialValue = null, key1 = finding.entry.trashId) {
        value = trashManager.loadTrashThumbnail(finding.entry, maxSidePx = 220)?.asImageBitmap()
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            // 顶部风险标签行
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                finding.risks.forEach { risk ->
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.errorContainer
                    ) {
                        Text(
                            text = risk.label,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 左右双栏对比：左=回收站（已删），右=相册（已保留）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // 左侧：回收站（被删原图）
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.background)
                        .padding(8.dp)
                ) {
                    Text(
                        text = "回收站（已删）",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.error
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(92.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center
                    ) {
                        val bmp = trashedThumb
                        if (bmp != null) {
                            Image(
                                bitmap = bmp,
                                contentDescription = finding.entry.originalDisplayName,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Outlined.Photo,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = finding.entry.originalDisplayName,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "大小：${formatBytes(finding.entry.sizeBytes)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (TrashRiskType.LARGER_FILE_DELETED in finding.risks) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        fontWeight = if (TrashRiskType.LARGER_FILE_DELETED in finding.risks) {
                            FontWeight.Bold
                        } else {
                            FontWeight.Normal
                        }
                    )
                    val trashedExifText = buildString {
                        if (!finding.trashedMeta.cameraModel.isNullOrBlank()) {
                            append("${finding.trashedMeta.cameraModel} · ")
                        }
                        append("EXIF ${finding.trashedMeta.exifTagCount}项")
                    }
                    Text(
                        text = trashedExifText,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (TrashRiskType.EXIF_DEGRADED in finding.risks) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (finding.trashedMeta.hasLocation) "地点：有" else "地点：无",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (TrashRiskType.LOCATION_LOST in finding.risks) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }

                // 右侧：相册（已保留）
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.background)
                        .padding(8.dp)
                ) {
                    Text(
                        text = "相册中（已保留）",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.secondary
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    PhotoThumbnailImage(
                        repository = repository,
                        contentUri = finding.keptPhoto.contentUri,
                        contentDescription = finding.keptPhoto.displayName,
                        sizePx = 220,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(92.dp)
                            .clip(RoundedCornerShape(8.dp))
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = finding.keptPhoto.displayName,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "大小：${formatBytes(finding.keptPhoto.sizeBytes)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    val keptExifText = buildString {
                        if (!finding.keptPhoto.cameraModel.isNullOrBlank()) {
                            append("${finding.keptPhoto.cameraModel} · ")
                        }
                        append("EXIF ${finding.keptPhoto.exifTagCount}项")
                    }
                    Text(
                        text = keptExifText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (finding.keptPhoto.hasLocation) "地点：有" else "地点：无",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            FilledTonalButton(
                onClick = onRestore,
                enabled = !isBusy,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 8.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.RestoreFromTrash,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("恢复回收站这张回原相册", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun TrashPhotoItemCard(
    entry: TrashedPhotoEntry,
    trashManager: AppTrashManager,
    isBusy: Boolean,
    onRestore: () -> Unit,
    onDeleteForever: () -> Unit
) {
    val thumb by produceState<ImageBitmap?>(initialValue = null, key1 = entry.trashId) {
        value = trashManager.loadTrashThumbnail(entry, maxSidePx = 280)?.asImageBitmap()
    }
    val simplifiedFolder = remember(entry.originalRelativePath, entry.originalBucketName) {
        PhotoNameAndTimeAnalyzer.simplifyAlbumName(entry.originalRelativePath, entry.originalBucketName)
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                val bmp = thumb
                if (bmp != null) {
                    Image(
                        bitmap = bmp,
                        contentDescription = entry.originalDisplayName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        imageVector = Icons.Outlined.Photo,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.originalDisplayName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "$simplifiedFolder · ${formatBytes(entry.sizeBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "移入时间 ${formatDateTime(entry.trashedAtMillis)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = onRestore,
                        enabled = !isBusy,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Text("恢复原相册", style = MaterialTheme.typography.labelMedium)
                    }
                    TextButton(
                        onClick = onDeleteForever,
                        enabled = !isBusy,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "彻底删除",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
            }
        }
    }
}
