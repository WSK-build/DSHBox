package com.dshbox.app.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.dshbox.app.R
import com.dshbox.app.ui.theme.AppKeepAliveState
import com.dshbox.app.common.R as CommonR

/**
 * 「权限与保活」二级页。
 *
 * 结构与取舍：单卡五行（3 个权限行 + 2 个保活开关），每行 = 标题 + 状态值，
 * 点击即动作，无说明副文、无大色块按钮——
 * - 允许后台运行（系统电池优化）：状态行实时反映系统授予情况（[PowerManager]
 *   查询，进入页面与从系统页返回时各查一次，不在应用内伪造状态）。未允许时
 *   点击直达系统豁免请求页；已允许时点击打开电池优化列表页，用户可在那里
 *   取消豁免——两种情况都是真实可执行的动作。
 * - 允许后台高耗电 / 允许自启动：统一走 [SystemPageIntents] 解析系统页——
 *   候选入口按设备品牌排序逐一尝试，全部失败退到本应用的应用详情页。
 * - 两项保活开关（前台亮屏 / 熄屏运行）：全部默认关、互不联动，
 *   各自单选开/关并写入 [AppKeepAliveState] 对应项。本页只做状态存储，
 *   不直接触发任何保活执行件——执行件由各自读取方按现值装配，保证开关
 *   纯插拔。
 *
 * 覆盖式挂载（与在线导入 / DSH 在线更新子页同一模式），返回接管由
 * [backEnabled] 门控。自带全部行级组件，本文件可整体移除而不影响其余子页。
 */
@Composable
fun KeepAliveSettingsScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** 宿主页签失活时关闭返回接管，避免不可见子页吞掉其它页签的返回键。 */
    backEnabled: Boolean = true,
) {
    val context = LocalContext.current

    // 豁免状态由系统设置页授予，应用侧收不到变化通知——进入页面时查一次，
    // 并在每次 ON_RESUME（从系统豁免页返回）时重查，状态行始终反映现值。
    var batteryExempted by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { batteryExempted = isBatteryExempted(context) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                batteryExempted = isBatteryExempted(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 两个开关各自的对话框开关状态（互不联动）。
    var showScreenOnDialog by remember { mutableStateOf(false) }
    var showWakeLockDialog by remember { mutableStateOf(false) }

    BackHandler(enabled = backEnabled, onBack = onBack)

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        // 标题栏：与设置主页及各子页同一画法（IconButton + ic_arrow_left）。
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = ImageVector.vectorResource(CommonR.drawable.ic_arrow_left),
                    contentDescription = stringResource(R.string.diagnostics_back),
                )
            }
            Text(
                text = stringResource(R.string.settings_section_keep_alive),
                style = MaterialTheme.typography.titleLarge,
            )
        }

        // 单卡五行：三个权限行 → 两项保活开关（桌面悬浮球已移到通用设置）。
        SettingsSection {
            // 允许后台运行：已允许时点开电池优化列表（可当场撤销豁免）；未允许时
            // 直接发系统豁免请求。两种情况都有下一步动作，不存在"点了没反应"。
            SettingsRow(
                title = stringResource(R.string.settings_battery_opt_title),
                value = stringResource(
                    if (batteryExempted) R.string.settings_battery_opt_allowed
                    else R.string.settings_battery_opt_not_allowed,
                ),
                onClick = {
                    if (batteryExempted) openBatteryOptimizationList(context)
                    else requestBatteryExemption(context)
                },
            )
            SettingsDivider()
            // 允许后台高耗电：走统一解析器按候选逐个试，全部失败退应用详情页。
            SettingsRow(
                title = stringResource(R.string.settings_bg_hogs_title),
                value = stringResource(R.string.settings_open_system),
                onClick = { openSystemPage(context, SystemPage.BACKGROUND) },
            )
            SettingsDivider()
            // 允许自启动：使用同一解析器与同一回退规则。
            SettingsRow(
                title = stringResource(R.string.settings_autostart_title),
                value = stringResource(R.string.settings_open_system),
                onClick = { openSystemPage(context, SystemPage.AUTOSTART) },
            )
            SettingsDivider()
            // 两项保活开关：点击弹开/关单选对话框，确认后仅写各自的持久化状态。
            SettingsRow(
                title = stringResource(R.string.settings_keep_screen_on),
                value = ToggleValueText(AppKeepAliveState.keepScreenOn),
                onClick = { showScreenOnDialog = true },
            )
            SettingsDivider()
            SettingsRow(
                title = stringResource(R.string.settings_keep_wakelock),
                value = ToggleValueText(AppKeepAliveState.wakeLockWhileDshRunning),
                onClick = { showWakeLockDialog = true },
            )
        }
    }

    if (showScreenOnDialog) {
        ToggleChoiceDialog(
            title = stringResource(R.string.settings_keep_screen_on),
            isOn = AppKeepAliveState.keepScreenOn,
            onSelect = { value ->
                AppKeepAliveState.setKeepScreenOn(context, value)
                showScreenOnDialog = false
            },
            onDismiss = { showScreenOnDialog = false },
        )
    }

    if (showWakeLockDialog) {
        ToggleChoiceDialog(
            title = stringResource(R.string.settings_keep_wakelock),
            isOn = AppKeepAliveState.wakeLockWhileDshRunning,
            onSelect = { value ->
                AppKeepAliveState.setWakeLockWhileDshRunning(context, value)
                showWakeLockDialog = false
            },
            onDismiss = { showWakeLockDialog = false },
        )
    }
}

/** 开关行的当前值文案：统一映射 settings_toggle_on / settings_toggle_off。 */
@Composable
private fun ToggleValueText(isOn: Boolean): String =
    stringResource(if (isOn) R.string.settings_toggle_on else R.string.settings_toggle_off)

/**
 * 保活开关单选对话框（开启 / 关闭两档，与「通用」二级页 DSH 状态栏行同一
 * 交互）：选项行点击即回调写入偏好，由调用方负责关闭弹窗。
 */
@Composable
private fun ToggleChoiceDialog(
    title: String,
    isOn: Boolean,
    onSelect: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                AlertDialogRadioOption(
                    label = stringResource(R.string.settings_toggle_on),
                    selected = isOn,
                    onSelect = { onSelect(true) },
                )
                AlertDialogRadioOption(
                    label = stringResource(R.string.settings_toggle_off),
                    selected = !isOn,
                    onSelect = { onSelect(false) },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.home_stop_cancel))
            }
        },
    )
}

/**
 * 单选对话框的选项行（与语言选择器同一交互风格）：行首单选点 + 单行
 * 文案，点击即选定并关闭弹窗（由调用方回调写入偏好）。
 */
@Composable
private fun AlertDialogRadioOption(
    label: String,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(modifier = Modifier.width(12.dp))
        Text(text = label, style = MaterialTheme.typography.bodyLarge)
    }
}

/**
 * 卡片内相邻行之间的分隔线。
 *
 * 多行卡片只靠行间留白区分时，扫读容易把两行看成一整块；补一条细线后
 * 每行的归属明确。颜色用 outlineVariant（与卡片描边同源），不加粗、
 * 不缩进：线比边框更该退到后面。
 */
@Composable
private fun SettingsDivider() {
    HorizontalDivider(
        thickness = 1.dp,
        color = MaterialTheme.colorScheme.outlineVariant,
    )
}

@Composable
private fun SettingsSection(
    title: String? = null,
    content: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // 标题可缺省：页标题已说明分区归属时再加分区标题只是重复；
        // 缺省后卡片仍与主页分区共用同一套圆角描边样式。
        if (title != null) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            ) {
                content()
            }
        }
    }
}

@Composable
private fun SettingsRow(
    title: String,
    value: String,
    onClick: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
            // 长翻译下标题限单行防挤压右侧 value。
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            softWrap = false,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            softWrap = false,
        )
    }
}

/** 查询系统电池优化豁免现值（PowerManager 即时查询，不做缓存）。 */
private fun isBatteryExempted(context: Context): Boolean {
    val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        ?: return false
    return powerManager.isIgnoringBatteryOptimizations(context.packageName)
}

/**
 * 电池优化白名单列表页：已豁免时，在该页面将本应用重新纳入优化（取消豁免）。
 * 请求页只能授予、无法撤销，因此“关闭”操作必须进入列表页。
 */
private fun openBatteryOptimizationList(context: Context) {
    if (!tryStartActivity(context, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))) {
        Toast.makeText(context, R.string.settings_open_failed, Toast.LENGTH_SHORT).show()
    }
}

/**
 * 直达本应用的电池优化豁免请求页；系统没有该页面时退回电池优化列表页。
 *
 * 两条都打不开（极罕见）时 toast 一句，不静默吞掉——否则又是一次"点了没反应"。
 */
private fun requestBatteryExemption(context: Context) {
    val direct = Intent(
        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        Uri.parse("package:${context.packageName}"),
    )
    if (tryStartActivity(context, direct)) return
    if (tryStartActivity(context, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))) return
    Toast.makeText(context, R.string.settings_open_failed, Toast.LENGTH_SHORT).show()
}

/**
 * 打开统一解析的系统页（候选入口按设备品牌排序逐一尝试，全部失败退应用
 * 详情页）；仍打不开才提示一句，不静默吞掉。
 */
private fun openSystemPage(context: Context, page: SystemPage) {
    if (!SystemPageIntents.open(context, page)) {
        Toast.makeText(context, R.string.settings_open_failed, Toast.LENGTH_SHORT).show()
    }
}

/** 尝试打开系统页面；无可处理方或系统拒绝时返回 false，由调用方决定下一步。 */
private fun tryStartActivity(context: Context, intent: Intent): Boolean = runCatching {
    context.startActivity(intent)
    true
}.getOrDefault(false)
