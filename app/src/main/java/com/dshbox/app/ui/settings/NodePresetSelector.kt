package com.dshbox.app.ui.settings

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dshbox.app.R
import com.dshbox.app.common.DshNodeCompatibility
import com.dshbox.app.common.NodePreset
import com.dshbox.app.common.NodePresetTag
import com.dshbox.app.common.NodePresets
import com.dshbox.app.common.NodeRangeVerdict
import com.dshbox.app.common.R as CommonR

/**
 * 「确认切换 Node 版本」的原因。
 *
 * 旧版与不兼容**可能同时命中**——此时只弹**一次**合并确认，不连续弹两个。
 */
internal enum class NodeSwitchConfirm {
    /** 无需确认（直接切换）。 */
    NONE,

    /** 仅命中旧版回退。 */
    LEGACY,

    /** 仅命中 DSH 不兼容。 */
    INCOMPATIBLE,

    /** 同时命中旧版与不兼容（合并为一次确认）。 */
    LEGACY_AND_INCOMPATIBLE,
}

/**
 * 判定切换到某预设是否需要确认，以及确认的原因。
 *
 * 纯函数，便于 JVM 单测覆盖四种组合。
 *
 * @param preset 目标预设。
 * @param verdict 该预设版本与当前 DSH 声明的 `engines.node` 的兼容判定。
 */
internal fun nodeSwitchConfirm(
    preset: NodePreset,
    verdict: NodeRangeVerdict,
): NodeSwitchConfirm {
    val legacy = preset.tag == NodePresetTag.LEGACY
    // UNKNOWN（DSH 没声明 / 声明解析不了）**不**算不兼容：不知道不等于不兼容，
    // 更不能因此锁死用户。
    val incompatible = isIncompatible(verdict)
    return when {
        legacy && incompatible -> NodeSwitchConfirm.LEGACY_AND_INCOMPATIBLE
        legacy -> NodeSwitchConfirm.LEGACY
        incompatible -> NodeSwitchConfirm.INCOMPATIBLE
        else -> NodeSwitchConfirm.NONE
    }
}

/**
 * 是否显示「不兼容」标记。
 *
 * 只认明确的 [NodeRangeVerdict.NOT_SATISFIED]；UNKNOWN（DSH 没声明 engines.node
 * 或声明解析不了）**不**标记 —— 不知道不等于不兼容，更不能锁死用户。
 */
internal fun isIncompatible(verdict: NodeRangeVerdict): Boolean =
    verdict == NodeRangeVerdict.NOT_SATISFIED

/**
 * header 右侧显示的「当前安装版本」文案。
 *
 * 三态（纯函数，便于单测）：
 * - 层已安装且能读出版本 → 该版本号；
 * - 层未安装 → null（界面显示「未安装」，**不**拿默认预设冒充）；
 * - 层已安装但版本读不出 → null（界面显示「未知」）。
 *
 * 「当前」只反映**实际安装**的版本，与「已选中的目标版本」是两回事 ——
 * 两者不得互相冒充。
 */
internal fun nodeInstalledVersionLabel(
    nodeLayerInstalled: Boolean,
    installedVersion: String?,
): String? = when {
    nodeLayerInstalled -> installedVersion?.takeIf { it.isNotBlank() }
    else -> null
}

/**
 * Node 版本选择器（在线导入 node 页顶部）。
 *
 * 结构（默认收起，点 header 展开）：
 * ```
 * Node.js  24.23.0                            ›     ← header：标题 + 当前版本 + 箭头
 * ─────────────────────────────────────────────────
 * ○ 26.14.0   推荐
 * ● 24.23.0   兼容   当前
 * ○ 24.19.0   旧版   不兼容
 * ```
 *
 * 配色纪律：
 * - **单主色 + 中性灰**，列表内不再使用错误色；
 * - 所有标签（推荐/兼容/旧版/当前/不兼容）统一 `onSurfaceVariant`，不按档位变色；
 * - 选中圆点用 `primary`，未选中用 `outlineVariant`；
 * - 真正需要警示时只在安装确认弹窗里用 `error`，列表本身保持克制。
 *
 * 行为：
 * - 版本行**只负责选择目标版本**，不立即安装 —— 安装由宿主页的「获取并安装」触发；
 * - 「当前」只按**实际安装版本**判断；
 * - 旧版/不兼容行**仍可点**，不置灰、不锁死（不兼容只是提示，不是禁止）。
 */
@Composable
internal fun NodePresetSelector(
    /** 已选中的目标版本。 */
    selectedVersion: String,
    /** node 层是否已安装。 */
    nodeLayerInstalled: Boolean,
    /** 已安装 node 的实际版本；读不出时为 null。 */
    installedNodeVersion: String?,
    /** 当前 DSH 声明的 `engines.node`；null = 不知道。 */
    dshEnginesNode: String?,
    /** 安装进行中：禁用版本行点击。 */
    installing: Boolean,
    /** 选中目标版本（宿主据此重新探测源）。 */
    onSelectVersion: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    // 默认收起：只显示「Node.js + 当前版本 + 箭头」；点整行展开三行预设。
    // 单层卡片：header +（展开时）分隔线 + 三行。**不再嵌套第二层卡片/彩色背景**。
    var expanded by rememberSaveable { mutableStateOf(false) }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.settings_node_title),
                    style = MaterialTheme.typography.bodyLarge,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = nodeInstalledVersionLabel(nodeLayerInstalled, installedNodeVersion)
                        ?: stringResource(
                            if (nodeLayerInstalled) {
                                R.string.settings_node_version_unknown
                            } else {
                                R.string.online_layer_not_installed
                            },
                        ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.weight(1f))
                Icon(
                    imageVector = ImageVector.vectorResource(CommonR.drawable.ic_chevron_right),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .size(16.dp)
                        .rotate(if (expanded) 90f else 0f),
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column {
                    HorizontalDivider(
                        thickness = 1.dp,
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )
                    for ((index, preset) in NodePresets.ALL.withIndex()) {
                        if (index > 0) {
                            HorizontalDivider(
                                thickness = 1.dp,
                                color = MaterialTheme.colorScheme.outlineVariant,
                            )
                        }
                        val verdict = DshNodeCompatibility.check(preset.version, dshEnginesNode)
                        NodePresetRow(
                            preset = preset,
                            selected = preset.version == selectedVersion,
                            isCurrent = installedNodeVersion != null &&
                                installedNodeVersion == preset.version,
                            incompatible = isIncompatible(verdict),
                            enabled = !installing,
                            onClick = { onSelectVersion(preset.version) },
                        )
                    }
                }
            }
        }
    }
}

/**
 * 一行预设：圆点 + 版本号 + 档位标签 + 「当前」+「不兼容」。
 *
 * 圆点自绘（18dp 圆环 + 10dp 实心点）——Material 的 RadioButton 有 48dp 最小
 * 触达尺寸，会把三行撑高，破坏「一行一个信息层级」的紧凑感。行整体可点，
 * 不兼容/旧版**不置灰**。
 */
@Composable
private fun NodePresetRow(
    preset: NodePreset,
    selected: Boolean,
    isCurrent: Boolean,
    incompatible: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(18.dp)
                .border(
                    width = 2.dp,
                    color = if (selected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.outlineVariant
                    },
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .background(MaterialTheme.colorScheme.primary, CircleShape),
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        // 版本号用固定宽度：版本串很短（x.y.z），固定宽度让三行的版本列对齐、
        // 档位标签从同一列起，扫读更容易。
        Text(
            text = preset.version,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.width(64.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        NodeTagChip(preset.tag)
        Spacer(modifier = Modifier.weight(1f))
        if (isCurrent) {
            NodeMarkChip(
                text = stringResource(R.string.node_tag_current),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.width(8.dp))
        }
        if (incompatible) {
            NodeMarkChip(
                text = stringResource(R.string.node_tag_incompatible),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 档位标签（推荐 / 兼容 / 旧版）——**全部中性色**。
 *
 * 不按档位变色：一行里出现多种颜色会削弱层级，扫读时也难分辨哪一项才是重点。
 * 档位差异靠文字本身表达；需要警示的内容放在安装确认弹窗里。
 */
@Composable
private fun NodeTagChip(tag: NodePresetTag) {
    val labelRes = when (tag) {
        NodePresetTag.RECOMMENDED -> R.string.node_tag_recommended
        NodePresetTag.COMPATIBLE -> R.string.node_tag_compatible
        NodePresetTag.LEGACY -> R.string.node_tag_legacy
    }
    Text(
        text = stringResource(labelRes),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
    )
}

/** 行尾标记（当前 / 不兼容）。 */
@Composable
private fun NodeMarkChip(text: String, color: Color) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = color,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
    )
}
