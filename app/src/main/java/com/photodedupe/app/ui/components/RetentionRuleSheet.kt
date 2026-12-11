package com.photodedupe.app.ui.components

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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.HighQuality
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.photodedupe.app.model.FolderClusterSection
import com.photodedupe.app.model.RetentionDimensionRule
import com.photodedupe.app.model.RetentionDimensionType
import com.photodedupe.app.model.RetentionPipelineConfig
import com.photodedupe.app.model.TimePreferenceMode

/**
 * Apple HIG 风格底部半屏规则配置面板：
 * 支持单分组独立配置与全局批量套用两种模式，提供 4 维规则的上下调序、独立开关及细项设定。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RetentionRuleBottomSheet(
    title: String,
    subtitle: String,
    initialConfig: RetentionPipelineConfig,
    cluster: FolderClusterSection?,
    showQualityProtectionOption: Boolean,
    onApplySingleCluster: ((RetentionPipelineConfig) -> Unit)? = null,
    onClearSingleCluster: (() -> Unit)? = null,
    onApplyGlobal: ((RetentionPipelineConfig, Boolean) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var config by remember(cluster?.clusterKey, initialConfig) { mutableStateOf(initialConfig) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.background,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp)
        ) {
            // 顶部标题区 + 一键恢复默认
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = {
                        config = RetentionPipelineConfig(preferredAlbums = config.preferredAlbums)
                    }
                ) {
                    Text("恢复默认", style = MaterialTheme.typography.labelLarge)
                }
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(14.dp))

            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // 优先级说明微提示
                Text(
                    text = "按从上到下的顺序严格生效（上方高优条件决出唯一胜出者后不再被下方覆盖）",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // iOS Inset Grouped 4 维可调序卡片列表
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        config.rules.forEachIndexed { index, rule ->
                            DimensionRuleRow(
                                rank = index + 1,
                                total = config.rules.size,
                                rule = rule,
                                config = config,
                                cluster = cluster,
                                onMoveUp = { config = config.moveRuleUp(rule.type) },
                                onMoveDown = { config = config.moveRuleDown(rule.type) },
                                onToggleEnabled = { enabled ->
                                    config = config.toggleRuleEnabled(rule.type, enabled)
                                },
                                onUpdateConfig = { config = it }
                            )
                            if (index < config.rules.lastIndex) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(start = 52.dp),
                                    thickness = 0.5.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant
                                )
                            }
                        }
                    }
                }

                // 若存在压缩图分组（或全局模式开启了压缩查重），提供高清原图保护开关
                if (showQualityProtectionOption) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surface
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.HighQuality,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "高清原图画质保护",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "同组含压缩图时优先保留高分辨率原图，防止误删原图",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Switch(
                                checked = config.protectHighResolutionOriginal,
                                onCheckedChange = {
                                    config = config.copy(protectHighResolutionOriginal = it)
                                }
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // 底部提交按钮区
            if (cluster != null && onApplySingleCluster != null) {
                Button(
                    onClick = { onApplySingleCluster(config) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(
                        text = "应用到本组",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                if (onClearSingleCluster != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    TextButton(
                        onClick = onClearSingleCluster,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "清空本组勾选（改为手动自选）",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else if (onApplyGlobal != null) {
                Button(
                    onClick = { onApplyGlobal(config, true) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(
                        text = "套用到所有未设定规则的分组",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { onApplyGlobal(config, false) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.primary
                    )
                ) {
                    Text(
                        text = "覆盖套用到全部分组",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DimensionRuleRow(
    rank: Int,
    total: Int,
    rule: RetentionDimensionRule,
    config: RetentionPipelineConfig,
    cluster: FolderClusterSection?,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onUpdateConfig: (RetentionPipelineConfig) -> Unit
) {
    val icon: ImageVector = when (rule.type) {
        RetentionDimensionType.LOCATION -> Icons.Outlined.LocationOn
        RetentionDimensionType.EXIF_RICHNESS -> Icons.Outlined.CameraAlt
        RetentionDimensionType.ALBUM -> Icons.Outlined.Folder
        RetentionDimensionType.NAMING -> Icons.Outlined.DriveFileRenameOutline
        RetentionDimensionType.TIMESTAMP -> Icons.Outlined.Schedule
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 顺位数字圆标
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .clip(CircleShape)
                    .background(
                        if (rule.enabled) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceVariant
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "$rank",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (rule.enabled) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.width(10.dp))

            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (rule.enabled) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.size(20.dp)
            )

            Spacer(modifier = Modifier.width(8.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = rule.type.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (rule.enabled) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = rule.type.description,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2
                )
            }

            // 上下调序按钮
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onMoveUp,
                    enabled = rank > 1,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.ArrowUpward,
                        contentDescription = "上移优先级",
                        modifier = Modifier.size(16.dp),
                        tint = if (rank > 1) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f)
                    )
                }
                IconButton(
                    onClick = onMoveDown,
                    enabled = rank < total,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.ArrowDownward,
                        contentDescription = "下移优先级",
                        modifier = Modifier.size(16.dp),
                        tint = if (rank < total) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f)
                    )
                }
                Spacer(modifier = Modifier.width(2.dp))
                Switch(
                    checked = rule.enabled,
                    onCheckedChange = onToggleEnabled
                )
            }
        }

        // 各维度展开的子配置区（仅在该维度开启时显示，清爽不冗余）
        if (rule.enabled) {
            when (rule.type) {
                RetentionDimensionType.ALBUM -> {
                    Spacer(modifier = Modifier.height(10.dp))
                    if (cluster != null && cluster.isCrossFolder) {
                        Text(
                            text = "点选本组优先保留的相册（可多选，按点击先后排序）",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 36.dp, bottom = 6.dp)
                        )
                        FlowRow(
                            modifier = Modifier.padding(start = 36.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            cluster.distinctFolders.forEach { folderPath ->
                                val orderIndex = config.preferredAlbums.indexOfFirst {
                                    it.equals(folderPath, ignoreCase = true)
                                }
                                val isSelected = orderIndex >= 0
                                val displayName = cluster.folderDisplayNames[folderPath]
                                    ?: folderPath.substringAfterLast('/')
                                SelectableApplePill(
                                    label = if (isSelected && config.preferredAlbums.size > 1) {
                                        "${orderIndex + 1}. $displayName"
                                    } else {
                                        displayName
                                    },
                                    selected = isSelected,
                                    onClick = { onUpdateConfig(config.togglePreferredAlbum(folderPath)) }
                                )
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 36.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "默认优先保留自定义整理相册（高于相机/微信/下载）",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            Switch(
                                checked = config.preferCuratedAlbumByDefault,
                                onCheckedChange = {
                                    onUpdateConfig(config.copy(preferCuratedAlbumByDefault = it))
                                }
                            )
                        }
                    }
                }

                RetentionDimensionType.NAMING -> {
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.background)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "保留后自动去除附件后缀",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "如保留的照片仍带 (1) 或 _副本，清理时自动精简文件名",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Switch(
                            checked = config.stripSuffixOnKeptPhoto,
                            onCheckedChange = {
                                onUpdateConfig(config.copy(stripSuffixOnKeptPhoto = it))
                            }
                        )
                    }
                }

                RetentionDimensionType.TIMESTAMP -> {
                    Spacer(modifier = Modifier.height(10.dp))
                    FlowRow(
                        modifier = Modifier.padding(start = 36.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TimePreferenceMode.entries.forEach { mode ->
                            SelectableApplePill(
                                label = mode.label,
                                selected = config.timeMode == mode,
                                onClick = { onUpdateConfig(config.copy(timeMode = mode)) }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = config.timeMode.subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 36.dp)
                    )
                }

                RetentionDimensionType.LOCATION, RetentionDimensionType.EXIF_RICHNESS -> Unit
            }
        }
    }
}

@Composable
private fun SelectableApplePill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(20.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.background
        }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (selected) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
