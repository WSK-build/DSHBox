package com.dshbox.app.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.core.os.LocaleListCompat
import com.dshbox.app.BuildConfig
import com.dshbox.app.R
import com.dshbox.app.signals.AppSignalPrefs
import com.dshbox.app.ui.home.AppUpdateHighlightsState
import com.dshbox.app.ui.theme.AppAutoStartState
import com.dshbox.app.ui.theme.AppDshBehaviorState
import com.dshbox.app.ui.theme.AppKeepAliveState
import com.dshbox.app.ui.theme.AppLanguage
import com.dshbox.app.ui.theme.AppLocaleState
import com.dshbox.app.ui.theme.AppThemeState
import com.dshbox.app.ui.theme.ThemeMode
import com.dshbox.app.common.R as CommonR

/**
 * 「通用」二级页：设置主页该区收敛为一行入口后，主题按钮组 / 语言 / 本机
 * DSH 状态栏 / 回车键 / 更新要点五项整体迁入本页，内容与交互（各单选
 * 对话框）保持不变。
 *
 * 覆盖式挂载（与在线导入 / DSH 在线更新子页同一模式）：宿主 SettingsScreen
 * 置位挂载状态后本页整体替换主页呈现，返回键接管由 [backEnabled] 门控。
 *
 * 取舍：自带全部行级组件（分区卡 / 单选行 / 单选选项 / 主题按钮），不回引
 * 设置主页的私有组件——本文件可整体移除而不影响其余子页。
 */
@Composable
fun GeneralSettingsScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** 宿主页签失活时关闭返回接管，避免不可见子页吞掉其它页签的返回键。 */
    backEnabled: Boolean = true,
) {
    val context = LocalContext.current
    // 语言选择器单选对话框。
    var showLanguageDialog by remember { mutableStateOf(false) }
    // 本机 DSH 状态栏单选对话框（开启 / 关闭两档，与语言同一风格）。
    var showStatusBarDialog by remember { mutableStateOf(false) }
    // DSH 回车键单选对话框（换行 / 发送消息，与语言同一风格）。
    var showEnterKeyDialog by remember { mutableStateOf(false) }
    // 首页「版本更新要点」卡开关单选对话框（开启 / 关闭，与语言同一风格）。
    var showUpdateHighlightsDialog by remember { mutableStateOf(false) }
    // 「应用自启沙箱和 DSH」开关单选对话框（开启 / 关闭，与语言同一风格）。
    var showAppAutoStartDialog by remember { mutableStateOf(false) }
    // 「桌面悬浮球」开关单选对话框（开启 / 关闭，已从权限页移入）。
    var showFloatingBallDialog by remember { mutableStateOf(false) }
    // 「对话结束通知」开关单选对话框（开启 / 关闭，与语言同一风格）。
    var showSignalNotifyDialog by remember { mutableStateOf(false) }
    // 「任务完成震动」开关单选对话框（开启 / 关闭，与语言同一风格）。
    var showSignalVibrateDialog by remember { mutableStateOf(false) }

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
                text = stringResource(R.string.settings_section_general),
                style = MaterialTheme.typography.titleLarge,
            )
        }

        // 五项原样迁入：主题按钮组 → 语言 → DSH 状态栏 → 回车键 → 更新要点，
        // 均为点击弹单选对话框、选择即写偏好。
        SettingsSection {
            Text(
                text = stringResource(R.string.settings_appearance),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(bottom = 8.dp),
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                ThemeModeButton(
                    label = stringResource(R.string.settings_appearance_follow_system),
                    selected = AppThemeState.mode == ThemeMode.SYSTEM,
                    onClick = { AppThemeState.setMode(context, ThemeMode.SYSTEM) },
                    modifier = Modifier.weight(1f),
                )
                ThemeModeButton(
                    label = stringResource(R.string.settings_appearance_light),
                    selected = AppThemeState.mode == ThemeMode.LIGHT,
                    onClick = { AppThemeState.setMode(context, ThemeMode.LIGHT) },
                    modifier = Modifier.weight(1f),
                )
                ThemeModeButton(
                    label = stringResource(R.string.settings_appearance_dark),
                    selected = AppThemeState.mode == ThemeMode.DARK,
                    onClick = { AppThemeState.setMode(context, ThemeMode.DARK) },
                    modifier = Modifier.weight(1f),
                )
            }

            // 语言选择器（联合国六语 + 跟随系统，默认跟随系统）。
            // 用分隔线把「主题」按钮组与「语言」行切开，而不是只靠 16dp 留白——
            // 三个按钮与下面一行在竖向上都是等宽块，光靠留白会被读成同一组。
            // 按钮组自身没有行内边距，上下各补 10dp 才不会贴着线。
            Spacer(modifier = Modifier.height(10.dp))
            SettingsDivider()
            val currentLanguageLabel = when (val lang = AppLocaleState.current) {
                AppLanguage.SYSTEM -> stringResource(R.string.settings_appearance_follow_system)
                else -> lang.nativeName
            }
            SettingsRow(
                title = stringResource(R.string.settings_language),
                value = currentLanguageLabel,
                onClick = { showLanguageDialog = true },
            )
            // 本机 DSH 页面系统状态栏（默认「关闭」= 全屏沉浸，保持既有行为）：
            // 与语言/回车键同款单选对话框（开启 / 关闭），标题本身说明作用域
            // 仅本机 DSH 页面、不影响远程页面，不再另设副标题。
            SettingsDivider()
            SettingsRow(
                title = stringResource(R.string.settings_dsh_status_bar_short),
                value = stringResource(
                    if (AppDshBehaviorState.localStatusBarVisible) {
                        R.string.settings_dsh_status_bar_on
                    } else {
                        R.string.settings_dsh_status_bar_off
                    },
                ),
                onClick = { showStatusBarDialog = true },
            )
            // DSH 回车键二档（换行 / 发送消息，默认换行）：与语言行同一
            // 单选对话框交互；写入偏好后重启生效（渲染器注入配置按现值装配）。
            SettingsDivider()
            SettingsRow(
                title = stringResource(R.string.settings_dsh_enter_key),
                value = stringResource(
                    if (AppDshBehaviorState.enterKeyNewline) {
                        R.string.settings_dsh_enter_key_newline
                    } else {
                        R.string.settings_dsh_enter_key_send
                    },
                ),
                onClick = { showEnterKeyDialog = true },
            )
            // 首页「版本更新要点」卡开关（默认开启）：沿用状态栏/回车键同款
            // 单选对话框；关闭后首页不再展示该卡，重新开启从下个版本起展示。
            SettingsDivider()
            SettingsRow(
                title = stringResource(R.string.settings_update_highlights),
                value = stringResource(
                    if (AppUpdateHighlightsState.enabled) {
                        R.string.settings_update_highlights_on
                    } else {
                        R.string.settings_update_highlights_off
                    },
                ),
                onClick = { showUpdateHighlightsDialog = true },
            )
            // 应用自启沙箱和 DSH（默认关）：开启后打开应用或设备开机时
            // 自动拉起沙箱与 DSH；与上面四行同一单选对话框交互（开启 / 关闭）。
            SettingsDivider()
            SettingsRow(
                title = stringResource(R.string.settings_app_autostart),
                value = stringResource(
                    if (AppAutoStartState.autoStart) {
                        R.string.settings_toggle_on
                    } else {
                        R.string.settings_toggle_off
                    },
                ),
                onClick = { showAppAutoStartDialog = true },
            )
            // 桌面悬浮球（原「悬浮球保活」，移到通用设置）：开关只做持久化，
            // 装配/摘球由 KeepAliveBallController 读取现值执行。
            SettingsDivider()
            SettingsRow(
                title = stringResource(R.string.settings_keep_floating_ball),
                value = stringResource(
                    if (AppKeepAliveState.floatingBall) {
                        R.string.settings_toggle_on
                    } else {
                        R.string.settings_toggle_off
                    },
                ),
                onClick = { showFloatingBallDialog = true },
            )
            // 会话信号两行（均默认关）：事件源是 DSH 的远程会话流（Remote follow）。
            // 通知（对话结束 + ongoing 进行中预览）与震动各自独立查开关，
            // 关着时不产生任何通知/震动。
            SettingsDivider()
            SettingsRow(
                title = stringResource(R.string.signal_notify_toggle),
                value = stringResource(
                    if (AppSignalPrefs.conversationNotify) {
                        R.string.settings_toggle_on
                    } else {
                        R.string.settings_toggle_off
                    },
                ),
                onClick = { showSignalNotifyDialog = true },
            )
            SettingsDivider()
            SettingsRow(
                title = stringResource(R.string.signal_vibrate_toggle),
                value = stringResource(
                    if (AppSignalPrefs.taskVibrate) {
                        R.string.settings_toggle_on
                    } else {
                        R.string.settings_toggle_off
                    },
                ),
                onClick = { showSignalVibrateDialog = true },
            )
        }
    }

    // 语言单选对话框。语言项显示各语言「自称」（不随界面语言翻译）；
    // 跟随系统项附注当前系统语言，帮助用户确认系统语言归属。选择即生效
    // （AppCompatDelegate 重建前台 Activity），无需重启。
    if (showLanguageDialog) {
        val systemLocaleName = remember {
            LocaleListCompat.getDefault().get(0)?.displayName.orEmpty()
        }
        AlertDialog(
            onDismissRequest = { showLanguageDialog = false },
            title = { Text(stringResource(R.string.settings_language)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                ) {
                    AppLanguage.entries.forEach { lang ->
                        val selected = AppLocaleState.current == lang
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    AppLocaleState.set(context, lang)
                                    showLanguageDialog = false
                                }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = selected, onClick = null)
                            Spacer(modifier = Modifier.width(12.dp))
                            Column {
                                if (lang == AppLanguage.SYSTEM) {
                                    Text(
                                        text = stringResource(R.string.settings_appearance_follow_system),
                                        style = MaterialTheme.typography.bodyLarge,
                                    )
                                    if (systemLocaleName.isNotEmpty()) {
                                        Text(
                                            text = stringResource(
                                                R.string.settings_language_system_locale,
                                                systemLocaleName,
                                            ),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                } else {
                                    Text(
                                        text = lang.nativeName,
                                        style = MaterialTheme.typography.bodyLarge,
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showLanguageDialog = false }) {
                    Text(stringResource(R.string.home_stop_cancel))
                }
            },
        )
    }

    // 本机 DSH 页面系统状态栏单选对话框（开启 / 关闭，默认关闭 = 全屏）：
    // 选择即写偏好即时生效（主框架沉浸判定在重组时读现值）。
    if (showStatusBarDialog) {
        AlertDialog(
            onDismissRequest = { showStatusBarDialog = false },
            title = { Text(stringResource(R.string.settings_dsh_status_bar)) },
            text = {
                Column {
                    AlertDialogRadioOption(
                        label = stringResource(R.string.settings_dsh_status_bar_on),
                        selected = AppDshBehaviorState.localStatusBarVisible,
                        onSelect = {
                            AppDshBehaviorState.setLocalStatusBarVisible(context, true)
                            showStatusBarDialog = false
                        },
                    )
                    AlertDialogRadioOption(
                        label = stringResource(R.string.settings_dsh_status_bar_off),
                        selected = !AppDshBehaviorState.localStatusBarVisible,
                        onSelect = {
                            AppDshBehaviorState.setLocalStatusBarVisible(context, false)
                            showStatusBarDialog = false
                        },
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showStatusBarDialog = false }) {
                    Text(stringResource(R.string.home_stop_cancel))
                }
            },
        )
    }

    // DSH 回车键单选对话框：换行 / 发送消息两档。默认「换行」（裸 Enter
    // 映射换行）；选择即写偏好即时生效——已建立的页面经渲染器推送翻转
    // 可变全局，页面重载/新会话按注入配置初值生效。
    if (showEnterKeyDialog) {
        AlertDialog(
            onDismissRequest = { showEnterKeyDialog = false },
            title = { Text(stringResource(R.string.settings_dsh_enter_key)) },
            text = {
                Column {
                    AlertDialogRadioOption(
                        label = stringResource(R.string.settings_dsh_enter_key_newline),
                        selected = AppDshBehaviorState.enterKeyNewline,
                        onSelect = {
                            AppDshBehaviorState.setEnterKeyNewline(context, true)
                            showEnterKeyDialog = false
                        },
                    )
                    AlertDialogRadioOption(
                        label = stringResource(R.string.settings_dsh_enter_key_send),
                        selected = !AppDshBehaviorState.enterKeyNewline,
                        onSelect = {
                            AppDshBehaviorState.setEnterKeyNewline(context, false)
                            showEnterKeyDialog = false
                        },
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showEnterKeyDialog = false }) {
                    Text(stringResource(R.string.home_stop_cancel))
                }
            },
        )
    }

    // 首页「版本更新要点」卡开关单选对话框（开启 / 关闭，默认开启）：
    // 开启档的副文案简述展示时机——每个版本更新后展示一次，点关闭即不再出。
    if (showUpdateHighlightsDialog) {
        AlertDialog(
            onDismissRequest = { showUpdateHighlightsDialog = false },
            title = { Text(stringResource(R.string.settings_update_highlights)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(R.string.settings_update_highlights_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    AlertDialogRadioOption(
                        label = stringResource(R.string.settings_update_highlights_on),
                        selected = AppUpdateHighlightsState.enabled,
                        onSelect = {
                            // 重新开启按「下个版本起展示」口径：把当前版本记为
                            // 已展示，避免用户刚打开开关就被本版本卡片再弹一次
                            AppUpdateHighlightsState.setEnabled(context, true)
                            AppUpdateHighlightsState.markShownForCurrentVersion(
                                context,
                                BuildConfig.VERSION_CODE.toLong(),
                            )
                            showUpdateHighlightsDialog = false
                        },
                    )
                    AlertDialogRadioOption(
                        label = stringResource(R.string.settings_update_highlights_off),
                        selected = !AppUpdateHighlightsState.enabled,
                        onSelect = {
                            AppUpdateHighlightsState.setEnabled(context, false)
                            showUpdateHighlightsDialog = false
                        },
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showUpdateHighlightsDialog = false }) {
                    Text(stringResource(R.string.home_stop_cancel))
                }
            },
        )
    }

    // 「应用自启沙箱和 DSH」单选对话框（开启 / 关闭，默认关）：选择即写
    // 偏好即时生效——进程下次启动（initializeBrowserTools）按现值决定
    // 是否自动拉起沙箱与 DSH。
    if (showAppAutoStartDialog) {
        AlertDialog(
            onDismissRequest = { showAppAutoStartDialog = false },
            title = { Text(stringResource(R.string.settings_app_autostart)) },
            text = {
                Column {
                    AlertDialogRadioOption(
                        label = stringResource(R.string.settings_toggle_on),
                        selected = AppAutoStartState.autoStart,
                        onSelect = {
                            AppAutoStartState.setAutoStart(context, true)
                            showAppAutoStartDialog = false
                        },
                    )
                    AlertDialogRadioOption(
                        label = stringResource(R.string.settings_toggle_off),
                        selected = !AppAutoStartState.autoStart,
                        onSelect = {
                            AppAutoStartState.setAutoStart(context, false)
                            showAppAutoStartDialog = false
                        },
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showAppAutoStartDialog = false }) {
                    Text(stringResource(R.string.home_stop_cancel))
                }
            },
        )
    }

    // 「桌面悬浮球」单选对话框（开启 / 关闭，默认关）：选择即写偏好，
    // 控制器采集协程下一拍按现值挂球/摘球。
    if (showFloatingBallDialog) {
        AlertDialog(
            onDismissRequest = { showFloatingBallDialog = false },
            title = { Text(stringResource(R.string.settings_keep_floating_ball)) },
            text = {
                Column {
                    AlertDialogRadioOption(
                        label = stringResource(R.string.settings_toggle_on),
                        selected = AppKeepAliveState.floatingBall,
                        onSelect = {
                            AppKeepAliveState.setFloatingBall(context, true)
                            showFloatingBallDialog = false
                        },
                    )
                    AlertDialogRadioOption(
                        label = stringResource(R.string.settings_toggle_off),
                        selected = !AppKeepAliveState.floatingBall,
                        onSelect = {
                            AppKeepAliveState.setFloatingBall(context, false)
                            showFloatingBallDialog = false
                        },
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showFloatingBallDialog = false }) {
                    Text(stringResource(R.string.home_stop_cancel))
                }
            },
        )
    }

    // 「对话结束通知」单选对话框（开启 / 关闭，默认关）：选择即写偏好即时
    // 生效——通知消费者分发事件时读现值判定，无需重启。
    if (showSignalNotifyDialog) {
        AlertDialog(
            onDismissRequest = { showSignalNotifyDialog = false },
            title = { Text(stringResource(R.string.signal_notify_toggle)) },
            text = {
                Column {
                    AlertDialogRadioOption(
                        label = stringResource(R.string.settings_toggle_on),
                        selected = AppSignalPrefs.conversationNotify,
                        onSelect = {
                            AppSignalPrefs.setConversationNotify(context, true)
                            showSignalNotifyDialog = false
                        },
                    )
                    AlertDialogRadioOption(
                        label = stringResource(R.string.settings_toggle_off),
                        selected = !AppSignalPrefs.conversationNotify,
                        onSelect = {
                            AppSignalPrefs.setConversationNotify(context, false)
                            showSignalNotifyDialog = false
                        },
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showSignalNotifyDialog = false }) {
                    Text(stringResource(R.string.home_stop_cancel))
                }
            },
        )
    }

    // 「任务完成震动」单选对话框（开启 / 关闭，默认关）：选择即写偏好即时
    // 生效——与对话结束通知各自独立（只开震动则在完成时仅震动不出通知）。
    if (showSignalVibrateDialog) {
        AlertDialog(
            onDismissRequest = { showSignalVibrateDialog = false },
            title = { Text(stringResource(R.string.signal_vibrate_toggle)) },
            text = {
                Column {
                    AlertDialogRadioOption(
                        label = stringResource(R.string.settings_toggle_on),
                        selected = AppSignalPrefs.taskVibrate,
                        onSelect = {
                            AppSignalPrefs.setTaskVibrate(context, true)
                            showSignalVibrateDialog = false
                        },
                    )
                    AlertDialogRadioOption(
                        label = stringResource(R.string.settings_toggle_off),
                        selected = !AppSignalPrefs.taskVibrate,
                        onSelect = {
                            AppSignalPrefs.setTaskVibrate(context, false)
                            showSignalVibrateDialog = false
                        },
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showSignalVibrateDialog = false }) {
                    Text(stringResource(R.string.home_stop_cancel))
                }
            },
        )
    }
}

@Composable
private fun ThemeModeButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (selected) {
        Button(
            shape = MaterialTheme.shapes.medium,
            onClick = onClick,
            modifier = modifier.height(44.dp),
        ) {
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, softWrap = false)
        }
    } else {
        OutlinedButton(
            shape = MaterialTheme.shapes.medium,
            onClick = onClick,
            modifier = modifier.height(44.dp),
        ) {
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, softWrap = false)
        }
    }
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
