package com.dshbox.app.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
// 改为 Tabler 描边图标后不再使用：import androidx.compose.material.icons.Icons
// 改为 Tabler 描边图标后不再使用：import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dshbox.app.R
import com.dshbox.app.DshApp
import com.dshbox.app.common.AppResult
import com.dshbox.app.common.DshNpmSource
import com.dshbox.app.common.DshSources
import com.dshbox.app.common.Versions
import com.dshbox.app.instance.InstanceOpState
import com.dshbox.app.runtime.DshOnlineInstallState
import com.dshbox.app.runtime.DshSourceProbe
import com.dshbox.app.sandbox.SandboxState
import com.dshbox.app.service.SandboxService
import com.dshbox.app.ui.asString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import com.dshbox.app.common.R as CommonR

/**
 * 更新 DSH（在线）新界面。
 *
 * 进入即并行探测所有 npm 源（DshSources.ALL），逐个展示：源名称 / 元数据地址 /
 * dist-tags.latest 版本号 / 网络延迟 / 可达状态；比当前安装版本新的源会高亮。
 * 点击可达的源 → 版本选择弹窗（全部已发布版本，latest 预选，可改选）→ 确认安装。
 * 安装在 guest Debian 内用 npm 从所选源拉取 @deepseek-ai/dsh 及完整依赖树
 * （与官方构建脚本 install_dsh.sh 相同方式），阶段 + npm 日志实时滚动展示，
 * 支持取消。完成后旧层自动备份到 previous/dsh，DSH 自动重启。
 */
@Composable
fun DshUpdateScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** 宿主页签失活时关闭返回接管，避免不可见子页吞掉其它页签的返回键。 */
    backEnabled: Boolean = true,
) {
    val context = LocalContext.current
    val container = (context.applicationContext as DshApp).container
    val sandboxManager = container.sandboxManager
    val runtimeUpdateManager = container.runtimeUpdateManager
    val scope = rememberCoroutineScope()

    BackHandler(enabled = backEnabled, onBack = onBack)

    val dshVersion by sandboxManager.dshVersion.collectAsState()
    val sandboxState by sandboxManager.sandboxState.collectAsState()
    val installState by runtimeUpdateManager.installState.collectAsState()
    val instanceOp by InstanceOpState.state.collectAsState()
    val resetBusy = installState.running || instanceOp.running

    val probes = remember { mutableStateMapOf<String, DshSourceProbe>() }
    var probing by remember { mutableStateOf(false) }
    var versionDialogSource by remember { mutableStateOf<DshNpmSource?>(null) }
    var versionDialogSelection by remember { mutableStateOf<String?>(null) }
    var resetConfirmBackup by remember { mutableStateOf(false) }
    var resetConfirmDelete by remember { mutableStateOf(false) }
    var showBackupManager by remember { mutableStateOf(false) }

    // Node 层状态：null = 检测中。DSH 依赖 node（npm 在 guest 里跑），node 层
    // 缺失时源行不可点 —— 但**检测中时也先禁点**，避免用户抢在检测完成前点进去
    // 绕过前置。层在位但版本读不出按 UNKNOWN 处理，不阻塞。
    var nodeLayerInstalled by remember { mutableStateOf<Boolean?>(null) }
    var nodeVersion by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        val (installed, version) = withContext(Dispatchers.IO) {
            runCatching { sandboxManager.isNodeLayerInstalled() }.getOrDefault(false) to
                runCatching { sandboxManager.installedNodeVersion() }.getOrNull()
        }
        nodeLayerInstalled = installed
        nodeVersion = version
    }
    /**
     * 待确认的安装（降级 / 不兼容可能同时命中 → 合并成**一次**确认）。
     */
    data class PendingInstall(
        val source: DshNpmSource,
        val version: String,
        val downgrade: Boolean,
        val incompatible: Boolean,
    )

    var pendingInstall by remember { mutableStateOf<PendingInstall?>(null) }

    fun startProbe() {
        if (probing || installState.running) return
        probing = true
        probes.clear()
        scope.launch {
            runtimeUpdateManager.probeSources { probe -> probes[probe.source.url] = probe }
            probing = false
        }
    }

    // 进入界面自动探测一次。
    LaunchedEffect(Unit) { startProbe() }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // 左上角显式返回键（仅有系统 BackHandler 时无可见入口）。
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = ImageVector.vectorResource(CommonR.drawable.ic_arrow_left),
                    contentDescription = stringResource(R.string.dsh_update_back),
                )
            }
            Text(
                text = stringResource(R.string.dsh_update_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = {
                runtimeUpdateManager.clearInstallResult()
                startProbe()
            }) {
                Text(stringResource(R.string.dsh_update_reprobe))
            }
        }
        Text(
            text = stringResource(R.string.dsh_update_intro),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.dsh_update_installed),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = dshVersion?.takeIf { it.isNotBlank() }
                        ?: stringResource(R.string.settings_dsh_not_installed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        // node 层缺失 → 硬前置：DSH 装在 node 上（npm 在 guest 里跑），没 node
        // 装了也起不来。一句紧凑错误卡 + 源行禁点。
        if (nodeLayerInstalled == false) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.errorContainer,
            ) {
                Text(
                    text = stringResource(R.string.dsh_update_need_node),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }
        if (sandboxState != SandboxState.RUNNING) {
            Text(
                text = stringResource(R.string.dsh_update_sandbox_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (installState.running || installState.result != null) {
            InstallProgressView(
                state = installState,
                onBackToList = { runtimeUpdateManager.clearInstallResult() },
                onCancel = { runtimeUpdateManager.cancelDshInstall() },
                onDone = onBack,
            )
        } else {
            // 源探测结果列表。
            Text(
                text = stringResource(R.string.dsh_update_sources_title),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // 源探测结果排序展示：有版本列表的可达源按延迟升序在前，不可达殿后
            // （不标注地区，全部源一视同仁）。
            val sortedSources = DshSources.ALL
                .sortedWith(
                    compareByDescending<DshNpmSource> { s ->
                        probes[s.url]?.let { it.reachable && it.versions.isNotEmpty() } == true
                    }.thenByDescending { probes[it.url]?.reachable == true }
                        .thenBy { probes[it.url]?.latencyMs ?: Long.MAX_VALUE },
                )
            for (source in sortedSources) {
                val probe = probes[source.url]
                SourceRow(
                    source = source,
                    probe = probe,
                    installedVersion = dshVersion?.takeIf { it.isNotBlank() },
                    // node 前置：层缺失或**检测中**都先禁点，避免绕过。
                    enabled = !probing && nodeLayerInstalled == true,
                    onClick = {
                        val newest = newestVersion(probe)
                        if (probe?.reachable == true && newest != null) {
                            versionDialogSource = source
                            // 预选"已发布的最新版"（版本列表按版本号降序，rc.2 > rc.1）；
                            // 不用 dist-tags.latest——它可能滞后于实际最新发布（如 rc.2 未打 latest 标签）。
                            versionDialogSelection = newest
                        }
                    },
                )
            }
            if (probing) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.height(18.dp).width(18.dp), strokeWidth = 2.dp)
                    Text(
                        text = stringResource(R.string.dsh_update_probing),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // 重置危险区：仅删主实例数据（user-data/.dsh），不碰项目文件与运行层版本。
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.dsh_reset_section_title),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.error,
        )
        Text(
            text = stringResource(R.string.dsh_reset_section_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = stringResource(R.string.dsh_reset_switch_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(
            onClick = { resetConfirmBackup = true },
            enabled = !resetBusy,
            shape = MaterialTheme.shapes.medium,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            modifier = Modifier.widthIn(max = 400.dp),
        ) {
            Text(
                text = stringResource(R.string.dsh_reset_backup_button),
                style = MaterialTheme.typography.labelLarge,
            )
        }
        OutlinedButton(
            onClick = { resetConfirmDelete = true },
            enabled = !resetBusy,
            shape = MaterialTheme.shapes.medium,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            modifier = Modifier.widthIn(max = 400.dp),
        ) {
            Text(
                text = stringResource(R.string.dsh_reset_delete_button),
                style = MaterialTheme.typography.labelLarge,
            )
        }
        OutlinedButton(
            onClick = { showBackupManager = true },
            enabled = !resetBusy,
            shape = MaterialTheme.shapes.medium,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            modifier = Modifier.widthIn(max = 400.dp),
        ) {
            Text(
                text = stringResource(R.string.backup_open_action),
                style = MaterialTheme.typography.labelLarge,
            )
        }
        if (instanceOp.running && instanceOp.kind == InstanceOpState.Kind.RESET_MAIN) {
            Text(
                text = stringResource(R.string.instance_op_running),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (instanceOp.kind == InstanceOpState.Kind.RESET_MAIN && instanceOp.error != null) {
            Text(
                text = stringResource(R.string.instance_op_failed) + ": " + instanceOp.error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        } else if (instanceOp.kind == InstanceOpState.Kind.RESET_MAIN && instanceOp.lastSuccess == true) {
            Text(
                text = stringResource(R.string.instance_op_success),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }

    // 重置确认弹窗（备份后重置 / 直接删除）。
    if (resetConfirmBackup) {
        AlertDialog(
            onDismissRequest = { resetConfirmBackup = false },
            title = { Text(stringResource(R.string.dsh_reset_confirm_title)) },
            text = { Text(stringResource(R.string.dsh_reset_backup_confirm_message)) },
            confirmButton = {
                TextButton(onClick = {
                    resetConfirmBackup = false
                    SandboxService.resetMain(context, backup = true)
                }) { Text(stringResource(R.string.instance_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { resetConfirmBackup = false }) {
                    Text(stringResource(R.string.instance_cancel))
                }
            },
        )
    }
    if (resetConfirmDelete) {
        AlertDialog(
            onDismissRequest = { resetConfirmDelete = false },
            title = { Text(stringResource(R.string.dsh_reset_confirm_title)) },
            text = { Text(stringResource(R.string.dsh_reset_delete_confirm_message)) },
            confirmButton = {
                TextButton(onClick = {
                    resetConfirmDelete = false
                    SandboxService.resetMain(context, backup = false)
                }) { Text(stringResource(R.string.instance_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { resetConfirmDelete = false }) {
                    Text(stringResource(R.string.instance_cancel))
                }
            },
        )
    }

    if (showBackupManager) {
        BackupManagerDialog(onDismiss = { showBackupManager = false })
    }

    // 版本选择弹窗。
    val dialogSource = versionDialogSource
    if (dialogSource != null) {
        val probe = probes[dialogSource.url]
        AlertDialog(
            onDismissRequest = { versionDialogSource = null },
            // dialogSource.name 为 UiText，需先解析为当前语言字符串。
            title = { Text(stringResource(R.string.dsh_update_pick_version_title, dialogSource.name.asString())) },
            text = {
                if (probe == null || probe.versions.isEmpty()) {
                    Text(stringResource(R.string.dsh_update_no_versions))
                } else {
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        probe.versions.forEach { version ->
                            val verdict = DshNodeCompat.dshNodeVerdict(probe, version, nodeVersion)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { versionDialogSelection = version }
                                    .padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(
                                    selected = versionDialogSelection == version,
                                    onClick = { versionDialogSelection = version },
                                )
                                Text(
                                    text = version + versionBadgeSuffix(version, dshVersion),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                // 不兼容短标签：只认明确的 NOT_SATISFIED；UNKNOWN
                                // 不显示、不置灰、不锁死。列表保持中性色，错误色只
                                // 留给点“安装”后的那一次确认。
                                if (DshNodeCompat.isIncompatible(verdict)) {
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = stringResource(R.string.dsh_update_incompatible),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                val selection = versionDialogSelection
                TextButton(
                    enabled = selection != null && probe?.reachable == true,
                    onClick = {
                        if (selection != null) {
                            val installed = dshVersion?.takeIf { it.isNotBlank() }
                            val isDowngrade = installed != null &&
                                Versions.compare(installed, selection) >= 0
                            val isIncompatible = DshNodeCompat.isIncompatible(
                                DshNodeCompat.dshNodeVerdict(probe, selection, nodeVersion),
                            )
                            versionDialogSource = null
                            // 降级与不兼容合并成**一次**确认，不连续弹两个。
                            when (DshNodeCompat.dshInstallConfirm(isDowngrade, isIncompatible)) {
                                DshNodeCompat.Confirm.NONE -> runtimeUpdateManager.startDshInstall(
                                    dialogSource, selection, allowDowngrade = false,
                                )
                                else -> pendingInstall = PendingInstall(
                                    source = dialogSource,
                                    version = selection,
                                    downgrade = isDowngrade,
                                    incompatible = isIncompatible,
                                )
                            }
                        }
                    },
                ) {
                    Text(stringResource(R.string.dsh_update_install_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { versionDialogSource = null }) {
                    Text(stringResource(R.string.settings_cancel_action))
                }
            },
        )
    }

    // 安装确认（降级 / node 不兼容，可能同时命中 → **一次**弹窗）。
    val pending = pendingInstall
    if (pending != null) {
        val reason = DshNodeCompat.dshInstallConfirm(pending.downgrade, pending.incompatible)
        AlertDialog(
            onDismissRequest = { pendingInstall = null },
            title = {
                Text(
                    stringResource(
                        if (reason == DshNodeCompat.Confirm.DOWNGRADE) {
                            R.string.dsh_update_downgrade_title
                        } else {
                            R.string.dsh_update_incompatible_title
                        },
                    ),
                )
            },
            text = {
                // 各分支**分别**调用 stringResource：占位符个数不同
                // （降级文案有 %1$s 版本 + %2$s 源名两个，不兼容文案没有占位符）。
                // 统一传一个参数会在 Android 上抛 MissingFormatArgumentException。
                Text(
                    when (reason) {
                        DshNodeCompat.Confirm.DOWNGRADE -> stringResource(
                            R.string.dsh_update_downgrade_msg,
                            pending.version,
                            pending.source.name.asString(),
                        )
                        DshNodeCompat.Confirm.INCOMPATIBLE ->
                            stringResource(R.string.dsh_update_incompatible_msg)
                        DshNodeCompat.Confirm.DOWNGRADE_AND_INCOMPATIBLE ->
                            stringResource(R.string.dsh_update_downgrade_incompatible_msg)
                        DshNodeCompat.Confirm.NONE ->
                            stringResource(R.string.dsh_update_incompatible_msg)
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    runtimeUpdateManager.startDshInstall(
                        pending.source,
                        pending.version,
                        // 降级必须显式放行；不兼容不改变 allowDowngrade。
                        allowDowngrade = pending.downgrade,
                    )
                    pendingInstall = null
                }) {
                    Text(
                        stringResource(
                            if (reason == DshNodeCompat.Confirm.DOWNGRADE) {
                                R.string.dsh_update_downgrade_action
                            } else {
                                R.string.dsh_update_incompatible_action
                            },
                        ),
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingInstall = null }) {
                    Text(stringResource(R.string.settings_cancel_action))
                }
            },
        )
    }
}

/** 版本号后的标记：latest / 比当前新 / 与当前一致 / 比当前旧（起资源化）。 */
@Composable
private fun versionBadgeSuffix(version: String, installed: String?): String = when {
    installed == null -> ""
    Versions.compare(installed, version) < 0 -> stringResource(R.string.dsh_update_version_newer)
    Versions.compare(installed, version) == 0 -> stringResource(R.string.dsh_update_version_current)
    else -> stringResource(R.string.dsh_update_version_older)
}

/**
 * 源的"最新版"= 已发布版本列表中的最大版本号（probe.versions 已按版本降序）。
 * 退回 dist-tags.latest 仅当版本列表为空——避免 npm latest 标签滞后导致的显示/预选错位。
 */
private fun newestVersion(probe: DshSourceProbe?): String? =
    probe?.versions?.firstOrNull() ?: probe?.latestVersion

@Composable
private fun SourceRow(
    source: DshNpmSource,
    probe: DshSourceProbe?,
    installedVersion: String?,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val newest = newestVersion(probe)
    val hasNewer = newest != null && installedVersion != null &&
        Versions.compare(installedVersion, newest) < 0
    val accent = when {
        probe == null -> MaterialTheme.colorScheme.onSurfaceVariant
        !probe.reachable -> MaterialTheme.colorScheme.error
        hasNewer -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (probe?.reachable == true && enabled) Modifier.clickable(onClick = onClick) else Modifier),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            if (hasNewer) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = source.name.asString(),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (hasNewer) FontWeight.SemiBold else FontWeight.Normal,
                )
                Text(
                    text = source.note.asString(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = probe?.let {
                        if (it.reachable) {
                            stringResource(R.string.dsh_update_latest_version, newestVersion(it) ?: "—")
                        } else {
                            stringResource(R.string.dsh_update_unreachable, it.error?.asString().orEmpty())
                        }
                    } ?: stringResource(R.string.dsh_update_waiting),
                    style = MaterialTheme.typography.bodyMedium,
                    color = accent,
                )
            }
            Text(
                text = probe?.let {
                    if (it.reachable) stringResource(R.string.dsh_update_latency, it.latencyMs) else "—"
                } ?: "…",
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = FontFamily.Monospace,
                color = accent,
            )
        }
    }
}

@Composable
private fun InstallProgressView(
    state: DshOnlineInstallState,
    onBackToList: () -> Unit,
    onCancel: () -> Unit,
    onDone: () -> Unit,
) {
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    // 去掉内层 verticalScroll —— 本视图直接位于更新页根
    // Column(verticalScroll) 之内，嵌套滚动组件会被以无限最大高度约束测量，
    // 首次组合即抛 IllegalStateException（整个 app 会闪退，
    // 日志可见 FATAL EXCEPTION: main）。外层页面 Column 已可滚，日志区由固定
    // 260dp 的 LazyColumn 自行滚动，此层无需再滚。
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when {
            state.running -> {
                // 下载阶段展示「已用时」与保底提示（安装始终在后台
                // scope 运行，离开本页不影响；本提示行不遮挡任何操作）。
                var now by remember { mutableStateOf(System.currentTimeMillis()) }
                LaunchedEffect(state.startedAtMs) {
                    while (true) {
                        now = System.currentTimeMillis()
                        delay(1000)
                    }
                }
                val elapsedSec = ((now - state.startedAtMs) / 1000).coerceAtLeast(0)
                // 时长单位词资源化（%1$d h / 小时），按当前语言组句。
                val elapsedText = buildString {
                    if (elapsedSec >= 3600) {
                        append(stringResource(R.string.duration_hours, (elapsedSec / 3600).toInt()))
                        append(" ")
                    }
                    if (elapsedSec >= 60) {
                        append(stringResource(R.string.duration_minutes, ((elapsedSec % 3600) / 60).toInt()))
                        append(" ")
                    }
                    append(stringResource(R.string.duration_seconds, (elapsedSec % 60).toInt()))
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(modifier = Modifier.height(20.dp).width(20.dp), strokeWidth = 2.dp)
                    Text(text = state.stage.asString(), style = MaterialTheme.typography.bodyLarge)
                }
                Text(
                    text = stringResource(R.string.dsh_update_elapsed, elapsedText),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(R.string.dsh_update_install_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            state.result is AppResult.Success -> {
                Text(
                    text = stringResource(
                        R.string.dsh_update_done_success,
                        state.result.value.version ?: "—",
                    ),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            state.result is AppResult.Failure -> {
                Text(
                    text = stringResource(
                        R.string.dsh_update_done_failed,
                        // 领域层错误优先展示可本地化 userMessage。
                        state.result.error.userMessage?.asString() ?: state.result.error.message,
                    ),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.error,
                )
                if (state.cancelled) {
                    Text(
                        text = stringResource(R.string.dsh_update_cancelled_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceVariant,
        ) {
            androidx.compose.foundation.lazy.LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(260.dp)
                    .padding(12.dp),
            ) {
                items(state.logs.size) { index ->
                    Text(
                        text = state.logs[index],
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(vertical = 1.dp),
                    )
                }
            }
        }
        LaunchedEffect(state.logs.size) {
            if (state.logs.isNotEmpty()) listState.scrollToItem(state.logs.size - 1)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            if (state.running) {
                OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.dsh_update_cancel_install))
                }
            } else {
                OutlinedButton(onClick = onBackToList, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.dsh_update_back_to_sources))
                }
                Button(onClick = onDone, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.dsh_update_done_close))
                }
            }
        }
    }
}
