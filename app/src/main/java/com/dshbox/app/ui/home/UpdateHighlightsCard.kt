package com.dshbox.app.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dshbox.app.BuildConfig
import com.dshbox.app.R
import com.dshbox.app.ui.IssueFeedbackDialog

/**
 * 首页「版本更新要点」卡：仅在「开关开启 && 本版本未展示过」时进入组合。
 *
 * 展示判定由 [AppUpdateHighlightsState] 承载（SharedPreferences 持久化）：
 * `enabled && lastShownVersionCode < BuildConfig.VERSION_CODE` 才展示——新
 * 安装（lastShown 缺省 0）也展示一次；点「关闭」写回当前 versionCode，
 * 本版本不再出现，下个版本重新展示一次。
 *
 * 要点按新增、修复、优化分段展示，文案由版本资源提供；尾部保留
 * 问题反馈入口（先弹设置页同款引导窗 [IssueFeedbackDialog]，确认后才跳转）。
 * 视觉与首页其它卡一致：`shapes.large` 圆角 + outlineVariant 描边 + 20dp 内边距。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UpdateHighlightsCard(onDismiss: () -> Unit) {
    var showIssueDialog by remember { mutableStateOf(false) }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.home_update_highlights_title, BuildConfig.VERSION_NAME),
                style = MaterialTheme.typography.titleMedium,
            )
            HighlightRow(textRes = R.string.home_update_highlights_added)
            HighlightRow(textRes = R.string.home_update_highlights_fixed)
            HighlightRow(textRes = R.string.home_update_highlights_improved)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                // 问题反馈：先弹与设置页同款的引导窗，确认后再跳转
                TextButton(onClick = { showIssueDialog = true }) {
                    Text(
                        text = stringResource(R.string.home_update_highlights_feedback),
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                TextButton(onClick = onDismiss) {
                    Text(
                        text = stringResource(R.string.home_update_highlights_close),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
    if (showIssueDialog) {
        IssueFeedbackDialog(onDismiss = { showIssueDialog = false })
    }
}

/** 要点整段：文案自带段标与编号，允许完整换行展示。 */
@Composable
private fun HighlightRow(textRes: Int) {
    Text(
        text = stringResource(textRes),
        style = MaterialTheme.typography.bodyMedium,
    )
}
