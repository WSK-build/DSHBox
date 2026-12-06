package com.dshbox.app.ui.onboarding

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dshbox.app.R
import com.dshbox.app.common.R as CommonR

/**
 * 源行的统一数据模型。
 *
 * Debian / Node（在线导入的镜像源）与 DSH（npm 源）的探测结果结构不同，但**展示**
 * 必须是同一套：折叠头一行（标题 + 已选源/延迟 + 箭头），展开后逐行列出源行。
 * 两个流程各自把探测结果适配成本模型，UI 只此一份——不复制第二套源列表。
 */
internal data class OnboardingSourceItem(
    /** 源标识（Debian/Node 是镜像 URL，DSH 是 npm registry URL）。 */
    val url: String,
    /** 源显示名。 */
    val name: String,
    /** 网络可达。 */
    val reachable: Boolean,
    /** 可用于安装（含所需内容 / 含 RC 版本）。可达但不可用时不参与选择。 */
    val available: Boolean,
    /** 探测耗时（毫秒）。 */
    val latencyMs: Long,
    /** 右侧状态分类：渲染文案由统一组件按分类给出。 */
    val status: OnboardingSourceStatus,
)

/**
 * 源行右侧状态的分类。
 *
 * 与设置页的在线导入源列表同一口径：探测中 / 可用（延迟）/ 可达但缺少所需内容 /
 * 不可达。DSH 特有的「有无 RC」落在 [OnboardingSourceItem.available] 上——它决定
 * **能否选**（没有 RC 的源不可用于安装），而不是行的可读性；整页「无可用 RC」的
 * 终态由 DSH 页自己的错误卡承载。
 */
internal enum class OnboardingSourceStatus { PROBING, LATENCY, NO_TARGET, UNREACHABLE }

/**
 * 源列表排序：「可用于安装 → 可达 → 延迟升序 → 其余」。
 *
 * 纯函数，便于 JVM 单测钉住顺序（Debian/Node/DSH 共用同一排序口径）。
 */
internal fun orderSourceItems(items: List<OnboardingSourceItem>): List<OnboardingSourceItem> =
    items.sortedWith(
        compareByDescending<OnboardingSourceItem> { it.available }
            .thenByDescending { it.reachable }
            .thenBy { it.latencyMs },
    )

/**
 * 「选择下载源」折叠区：折叠态一行（标题 + 已选源与延迟 + 箭头），展开态列出全部源，
 * 「含所需内容 → 延迟升序 → 其余」排序，最优源带徽标，不可达置灰不可点。
 *
 * Debian / Node / DSH 三处共用本组件——版式、延迟文案、不可达配色与选中样式
 * 完全一致。差异只在**适配层**：各流程把自己的探测结果转成
 * [OnboardingSourceItem]（含各自动的「可用」判定）。
 *
 * [locked] 为真（本层安装进行中）时全部源行禁用：安装由在途任务按已选源推进，
 * 换源会因早退而不生效，故此处一律锁死并在折叠头 meta 标注。
 */
@Composable
internal fun OnboardingSourceSection(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    probing: Boolean,
    locked: Boolean,
    sourceCount: Int,
    selectedUrl: String?,
    items: List<OnboardingSourceItem>,
    onSelect: (String) -> Unit,
) {
    val expandLabel = stringResource(R.string.onboarding_sources_expand)
    val collapseLabel = stringResource(R.string.onboarding_sources_collapse)
    val lockedLabel = stringResource(R.string.onboarding_source_locked)
    val ordered = orderSourceItems(items)
    val bestUrl = ordered.firstOrNull { it.available }?.url
    val selectedItem = ordered.firstOrNull { it.url == selectedUrl }
    val metaText = when {
        probing && selectedUrl == null -> stringResource(R.string.onboarding_sources_probing, sourceCount)
        selectedItem == null -> stringResource(R.string.onboarding_sources_none)
        selectedItem.available -> stringResource(
            R.string.onboarding_source_selected,
            selectedItem.name,
            selectedItem.latencyMs,
        )
        else -> stringResource(R.string.onboarding_sources_none)
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .semantics { stateDescription = if (expanded) collapseLabel else expandLabel }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    // 标题占用剩余宽度；只有它参与 weight，meta 才能始终贴住箭头前缘。
                    // 旧写法给标题与 meta 各 weight(1f)，meta 只会右对齐到自己的半宽，
                    // 视觉上停在行中间。
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    // 安装中在已选源文案后缀锁定语，说明此时不可更换（源行同时禁用）。
                    text = if (locked) "$metaText$lockedLabel" else metaText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    // meta 不参与 weight：按内容取宽并贴右；过长时单行省略。
                    modifier = Modifier.widthIn(max = 200.dp),
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(
                    imageVector = ImageVector.vectorResource(CommonR.drawable.ic_chevron_right),
                    contentDescription = if (expanded) collapseLabel else expandLabel,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(start = 8.dp)
                        .rotate(if (expanded) 90f else 0f),
                )
            }
            if (expanded) {
                for (item in ordered) {
                    OnboardingSourceRow(
                        name = item.name,
                        status = item.status,
                        latencyMs = item.latencyMs,
                        best = item.url == bestUrl,
                        selected = item.url == selectedUrl,
                        enabled = !locked && item.available,
                        onSelect = { onSelect(item.url) },
                    )
                }
            }
        }
    }
}

/**
 * 源行：不可达行置灰显示「不可达」；可用行点选即以该源重开安装。
 * [enabled] 为假（本层安装中，或该源不满足安装条件）时整行禁用并置灰：
 * 点选不会生效，故不给出可点反馈。
 */
@Composable
private fun OnboardingSourceRow(
    name: String,
    status: OnboardingSourceStatus,
    latencyMs: Long,
    best: Boolean,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
) {
    val unreachable = status == OnboardingSourceStatus.UNREACHABLE
    val selectable = enabled && !unreachable
    val accent = when {
        unreachable -> MaterialTheme.colorScheme.error
        status == OnboardingSourceStatus.NO_TARGET -> MaterialTheme.colorScheme.onSurfaceVariant
        selected -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (selectable) Modifier.clickable(onClick = onSelect) else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(18.dp)
                .border(
                    width = 2.dp,
                    color = if (selected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.outlineVariant,
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .background(MaterialTheme.colorScheme.primary, CircleShape),
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = name,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier
                .weight(1f)
                .alpha(if (selectable) 1f else 0.5f),
        )
        if (best) {
            Text(
                text = stringResource(R.string.onboarding_source_best),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier
                    .background(
                        MaterialTheme.colorScheme.secondaryContainer,
                        MaterialTheme.shapes.small,
                    )
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
        }
        Text(
            text = when (status) {
                OnboardingSourceStatus.PROBING -> stringResource(R.string.online_source_probing)
                OnboardingSourceStatus.LATENCY -> stringResource(R.string.onboarding_source_latency, latencyMs)
                OnboardingSourceStatus.NO_TARGET -> stringResource(R.string.online_source_no_target)
                OnboardingSourceStatus.UNREACHABLE -> stringResource(R.string.onboarding_source_unreachable)
            },
            style = MaterialTheme.typography.bodySmall,
            color = accent,
        )
    }
}
