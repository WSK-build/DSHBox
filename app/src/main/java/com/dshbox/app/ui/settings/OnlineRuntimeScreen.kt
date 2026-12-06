package com.dshbox.app.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
// 改为 Tabler 描边图标后不再使用：import androidx.compose.material.icons.Icons
// 改为 Tabler 描边图标后不再使用：import androidx.compose.material.icons.automirrored.filled.ArrowBack
// 改为 Tabler 描边图标后不再使用：import androidx.compose.material.icons.automirrored.filled.ArrowForward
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dshbox.app.DshApp
import java.io.File
import com.dshbox.app.R
import com.dshbox.app.common.AppResult
import com.dshbox.app.common.DebianArchiveSource
import com.dshbox.app.common.DebianSources
import com.dshbox.app.common.DshNodeCompatibility
import com.dshbox.app.common.NodeDistSource
import com.dshbox.app.common.NodePresets
import com.dshbox.app.common.NodeSources
import com.dshbox.app.runtime.OnlineImportState
import com.dshbox.app.runtime.OnlineSourceProbe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import com.dshbox.app.common.R as CommonR

/**
 * 「在线导入运行环境包」模块：入口页 + 两个独立子页。
 *
 * - 入口页（[OnlineImportHubScreen]）：两个子项——「在线导入 Linux（精简 Debian）层」
 *   与「在线导入 node 层」，点击分别进入对应界面。
 * - Debian 页（[OnlineDebianImportScreen]）：并行探测全部镜像源（探测含"是否提供
 *   所需内容"判定），按 **hasTarget → 延迟升序 → 其余** 自动排序供用户选择；顶部
 *   常驻「精简版 Debian」说明区（决策 D6）。
 * - node 页（[OnlineNodeImportScreen]）：同款探测与排序；要求 Linux 层已导入。
 *
 * 探测结果不标注地区：全部源一视同仁，可用性与延迟就是唯一排序依据。
 */

/** 源排序：有目标内容的可达源按延迟升序在前，其余可达源按延迟随后，不可达殿后。 */
private fun sortProbes(
    sources: List<Pair<String, OnlineSourceProbe?>>,
): List<String> = sources
    .sortedWith(
        compareByDescending<Pair<String, OnlineSourceProbe?>> {
            it.second?.let { p -> p.reachable && p.hasTarget } == true
        }.thenByDescending { it.second?.reachable == true }
            .thenBy { it.second?.latencyMs ?: Long.MAX_VALUE },
    )
    .map { it.first }

@Composable
fun OnlineImportHubScreen(
    onBack: () -> Unit,
    onOpenDebian: () -> Unit,
    onOpenNode: () -> Unit,
    modifier: Modifier = Modifier,
    /** 宿主页签失活时关闭返回接管，避免不可见子页吞掉其它页签的返回键。 */
    backEnabled: Boolean = true,
) {
    BackHandler(enabled = backEnabled, onBack = onBack)
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(ImageVector.vectorResource(CommonR.drawable.ic_arrow_left), contentDescription = stringResource(R.string.dsh_update_back))
            }
            Text(
                text = stringResource(R.string.online_import_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
        }
        Text(
            text = stringResource(R.string.online_import_intro),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        HubEntryCard(
            title = stringResource(R.string.online_hub_debian),
            desc = stringResource(R.string.online_hub_debian_desc),
            onClick = onOpenDebian,
        )
        HubEntryCard(
            title = stringResource(R.string.online_hub_node),
            desc = stringResource(R.string.online_hub_node_desc),
            onClick = onOpenNode,
        )
    }
}

@Composable
private fun HubEntryCard(title: String, desc: String, onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = desc,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                imageVector = ImageVector.vectorResource(CommonR.drawable.ic_arrow_right),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun OnlineDebianImportScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** 宿主页签失活时关闭返回接管，避免不可见子页吞掉其它页签的返回键。 */
    backEnabled: Boolean = true,
) {
    val context = LocalContext.current
    val container = (context.applicationContext as DshApp).container
    val manager = container.onlineRuntimeImportManager
    OnlineLayerImportScreen(
        onBack = onBack,
        backEnabled = backEnabled,
        title = stringResource(R.string.online_hub_debian),
        intro = stringResource(R.string.online_import_explain),
        state = manager.debianState.collectAsState().value,
        onProbe = { cb -> manager.probeDebianSources(cb) },
        sources = DebianSources.ALL,
        urlOf = { it.url },
        nameOf = { it.name.asString(context) },
        noteOf = { it.note.asString(context) },
        onClearResult = manager::clearDebianResult,
        onCancel = manager::cancelDebianImport,
        onStart = { ordered -> manager.startDebianImport(ordered) },
        checkInstalled = manager::isDebianLayerInstalled,
        reinstallMessage = stringResource(R.string.online_reinstall_debian_msg),
        modifier = modifier,
    )
}

@Composable
fun OnlineNodeImportScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** 宿主页签失活时关闭返回接管，避免不可见子页吞掉其它页签的返回键。 */
    backEnabled: Boolean = true,
    /** 引导用户去在线更新 Linux（精简 Debian）层。 */
    onOpenDebianUpdate: () -> Unit = {},
) {
    val context = LocalContext.current
    val container = (context.applicationContext as DshApp).container
    val manager = container.onlineRuntimeImportManager
    val sandboxManager = container.sandboxManager
    // 前置防护：Linux 层未导入时本页禁用启动（并常驻提示）——用户无需先点一次才知道。
    // remember：这是文件系统查询，别在每次重组时重查（本页其余查询已统一走 IO）。
    val debianMissing = remember { !manager.isDebianLayerInstalled() }
    val baseRootfs = remember(container) {
        File(container.sandboxConfig.runtimeDir, "runtime-current/base")
    }
    var showBaseUpdateDialog by remember { mutableStateOf(false) }

    // 目标版本：默认预设（26.14.0）。用户可在页面顶部切换 —— 切换后**重新探测**
    // 源（probeKey 变化），与已放弃的目标相关的探测结果必须丢弃（探测代次隔离）。
    var targetVersion by rememberSaveable { mutableStateOf(NodePresets.DEFAULT.version) }

    // 当前安装状态与 DSH 声明的 engines.node（IO 读取，用于「当前」标记与
    // 「不兼容」判定）。
    //
    // 依赖 nodeState 的运行/结果变化：安装成功后层内 marker 变了，header 与
    // 「当前」标记必须立即跟着更新（只读一次会停在安装前的状态）。
    val nodeState = manager.nodeState.collectAsState().value
    var nodeLayerInstalled by remember { mutableStateOf(false) }
    var installedNodeVersion by remember { mutableStateOf<String?>(null) }
    var dshEnginesNode by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(nodeState.running, nodeState.result) {
        val (installed, version, engines) = withContext(Dispatchers.IO) {
            Triple(
                runCatching { sandboxManager.isNodeLayerInstalled() }.getOrDefault(false),
                runCatching { sandboxManager.installedNodeVersion() }.getOrNull(),
                runCatching { sandboxManager.installedDshEnginesNode() }.getOrNull(),
            )
        }
        nodeLayerInstalled = installed
        installedNodeVersion = version
        dshEnginesNode = engines
    }

    // 旧版 / 不兼容的合并警告：只在点「获取并安装」时随安装确认**一次**弹出，
    // 不在选择版本行时弹。
    val selectedPreset = NodePresets.ALL.firstOrNull { it.version == targetVersion }
    val selectedVerdict = DshNodeCompatibility.check(targetVersion, dshEnginesNode)
    val confirmWarning = selectedPreset?.let { preset ->
        when (nodeSwitchConfirm(preset, selectedVerdict)) {
            NodeSwitchConfirm.NONE -> null
            NodeSwitchConfirm.LEGACY -> stringResource(R.string.node_confirm_legacy_msg)
            NodeSwitchConfirm.INCOMPATIBLE -> stringResource(R.string.node_confirm_incompatible_msg)
            NodeSwitchConfirm.LEGACY_AND_INCOMPATIBLE ->
                stringResource(R.string.node_confirm_legacy_incompatible_msg)
        }
    }

    OnlineLayerImportScreen(
        onBack = onBack,
        backEnabled = backEnabled,
        title = stringResource(R.string.online_hub_node),
        intro = stringResource(R.string.online_node_intro),
        state = nodeState,
        onProbe = { cb -> manager.probeNodeSources(targetVersion, cb) },
        sources = NodeSources.ALL,
        urlOf = { it.url },
        nameOf = { it.name.asString(context) },
        noteOf = { it.note.asString(context) },
        onClearResult = manager::clearNodeResult,
        onCancel = manager::cancelNodeImport,
        onStart = { ordered -> manager.startNodeImport(ordered, targetVersion) },
        // 切版本 → 重探（probeKey 变化）。同时清掉上一次目标的结果，避免它的
        // 成功/失败残留在新目标上。
        probeKey = targetVersion,
        headerContent = {
            NodePresetSelector(
                selectedVersion = targetVersion,
                nodeLayerInstalled = nodeLayerInstalled,
                installedNodeVersion = installedNodeVersion,
                dshEnginesNode = dshEnginesNode,
                installing = nodeState.running,
                onSelectVersion = { version ->
                    if (version == targetVersion) return@NodePresetSelector
                    targetVersion = version
                    manager.clearNodeResult()
                },
            )
        },
        confirmExtraWarning = confirmWarning,
        // Node 26 需要 libatomic.so.1；旧 base 没有时先引导更新 Debian 层，
        // 不进入下载/安装，也不弹第二次确认。
        onBeforeInstallRequest = {
            val missing = NodeBaseRequirements.missingLibraries(baseRootfs, targetVersion)
            if (missing.isEmpty()) {
                true
            } else {
                showBaseUpdateDialog = true
                false
            }
        },
        // 版本卡已经显示当前状态，不再重复「安装状态」行。
        showInstallStatusRow = false,
        checkInstalled = manager::isNodeLayerInstalled,
        reinstallMessage = stringResource(R.string.online_reinstall_node_msg),
        blockedReason = if (debianMissing) stringResource(R.string.online_err_need_debian) else null,
        modifier = modifier,
    )

    if (showBaseUpdateDialog) {
        AlertDialog(
            onDismissRequest = { showBaseUpdateDialog = false },
            title = { Text(stringResource(R.string.node_base_update_title)) },
            text = { Text(stringResource(R.string.node_base_update_msg, targetVersion)) },
            confirmButton = {
                TextButton(onClick = {
                    showBaseUpdateDialog = false
                    onOpenDebianUpdate()
                }) {
                    Text(stringResource(R.string.node_base_update_go))
                }
            },
            dismissButton = {
                TextButton(onClick = { showBaseUpdateDialog = false }) {
                    Text(stringResource(R.string.node_base_update_later))
                }
            },
        )
    }
}

/** Debian / node 两页共享的探测-选择-导入骨架。 */
@Composable
private fun <S> OnlineLayerImportScreen(
    onBack: () -> Unit,
    title: String,
    intro: String,
    state: OnlineImportState,
    onProbe: suspend ((S, OnlineSourceProbe) -> Unit) -> Unit,
    sources: List<S>,
    urlOf: (S) -> String,
    nameOf: (S) -> String,
    noteOf: (S) -> String,
    onClearResult: () -> Unit,
    onCancel: () -> Unit,
    onStart: (List<S>) -> Unit,
    /** 检测该层当前是否已安装（「安装状态」检测口）。注入以便两页复用同一套骨架。 */
    checkInstalled: suspend () -> Boolean,
    /**
     * 已安装用户点「获取并安装」时的二次确认正文（由调用方按层给：Debian 层 / node 层）。
     *
     * 已安装与未安装走**不同**弹窗：未安装时的通用确认讲的是"会停沙箱、请保持联网"；
     * 而真正装过一次的用户需要知道的是**这次会替换掉现有那一层**——这正是原版
     * 离线导入运行环境包弹窗承担的角色，故两者样式/模板一致，只是正文按层给。
     */
    reinstallMessage: String,
    /** 非空时展示前置条件警示并禁用启动（如 node 页在 Linux 层未导入时）。 */
    blockedReason: String? = null,
    /**
     * 页面顶部的额外内容（node 页的版本选择器）。
     *
     * 渲染位置：intro 说明之下、动作按钮之上。
     */
    headerContent: @Composable () -> Unit = {},
    /**
     * 探测代次键：变化即重新探测一轮（如切换目标版本）。
     *
     * 旧一轮的探测结果必须丢弃 —— 探测代次隔离见 [probeGeneration]。
     */
    probeKey: Any? = Unit,
    /**
     * 安装确认弹窗里追加的一句警告（error 色）。
     *
     * 只在点「获取并安装」时随安装确认**一次**弹出，不在选择版本时弹。
     */
    confirmExtraWarning: String? = null,
    /**
     * 点「获取并安装」时的前置检查。
     *
     * 返回 false 表示调用方已自行弹出引导（如缺 base 系统库），不再进入
     * 通用安装确认，也不开始下载。
     */
    onBeforeInstallRequest: (() -> Boolean)? = null,
    /**
     * 是否显示「安装状态」检测行。
     *
     * node 页的版本选择器已显示当前状态（当前版本 / 未安装 / 未知），
     * 再显示一遍是重复信息 —— 故关掉。
     */
    showInstallStatusRow: Boolean = true,
    modifier: Modifier = Modifier,
    /** 宿主页签失活时关闭返回接管，避免不可见子页吞掉其它页签的返回键。 */
    backEnabled: Boolean = true,
) {
    val scope = rememberCoroutineScope()
    // 上下文：解析 UiText.Res 的本地化文案用（成员函数 asString(context)）。
    val context = LocalContext.current

    val probes = remember { mutableStateMapOf<String, OnlineSourceProbe>() }
    var probing by remember { mutableStateOf(false) }
    var selectedUrl by remember { mutableStateOf<String?>(null) }
    // 用户手选标记：一旦手选，自动预选不再覆盖（探测仍在后台刷新列表）。
    var manualSelected by remember { mutableStateOf(false) }
    var confirmStart by remember { mutableStateOf(false) }
    /**
     * 探测代次：每次发起新探测自增。
     *
     * 仅取消 Job 不够 —— 已放弃的那一轮可能还有**在途的 onEach 回调**会把结果
     * 写进新列表。回调先比对代次，不匹配就直接丢弃。
     */
    var probeGeneration by remember { mutableIntStateOf(0) }

    // 安装状态检测口：null = 尚未检完。进入页面查一次；导入开始/结束、用户点行重检时再查。
    // 查询走 IO 线程——isDirectory/isFile 在主线程上做无意义地掉帧。
    var installed by remember { mutableStateOf<Boolean?>(null) }
    var checkTick by remember { mutableStateOf(0) }
    LaunchedEffect(state.running, state.result, checkTick) {
        installed = withContext(Dispatchers.IO) {
            runCatching { checkInstalled() }.getOrDefault(false)
        }
    }
    // 弹窗语义在**点击那一刻定死**：`installed` 是异步查出来的状态，若在弹窗打开后由
    // "检测中(null)" 变成"已安装(true)"，组合期读取会让用户正在读的对话框**自己换文案**。
    var confirmReinstall by remember { mutableStateOf(false) }
    // 点击安装那一刻冻结选中源：探测仍在刷新 selectedUrl，确认弹窗须用冻结值，
    // 避免「确认的源 ≠ 实际安装的源」。
    var confirmUrl by remember { mutableStateOf<String?>(null) }

    // 该次导入是否刚刚成功。成功后**停在页面上**（不自动返回），把检测口那一行改成
    // "已安装 · 刚刚更新"，让用户确认后再点返回 —— 若成功后直接 onBack()，
    // 用户看不到任何"完成"的痕迹，还会以为被弹回了原页面。
    var justUpdated by remember { mutableStateOf(false) }

    /**
     * 离开本页：**先清结果与成功态再返回**。
     *
     * 残留的 Success 会让下次进入本页时检测口谎报"刚刚更新"，所以离开是唯一且必要的清理点
     * （返回改由用户触发后，清理随之挪到这里）。
     * 声明为 lambda 而非局部函数：BackHandler/返回键在它之前就要引用。
     */
    val leave: () -> Unit = {
        onClearResult()
        justUpdated = false
        onBack()
    }

    // 返回（手势/返回键）一律走 leave()：先清结果与"刚刚更新"标记再退出。
    BackHandler(enabled = backEnabled, onBack = { leave() })

    /**
     * 发起一轮探测。
     *
     * **代次隔离**：每次发起自增 [probeGeneration]，回调先比对代次 —— 不匹配的
     * 回调直接丢弃。已放弃的那一轮即使还有在途回调，也不会把结果写进新列表。
     * 仅取消 Job 不够：回调可能已经进了主线程队列。
     *
     * 注意**不**用 `probing` 早退：切版本时被放弃的那一轮往往还没结束，用 probing
     * 早退会让新一轮根本起不来（用户切了版本却拿不到新列表）。
     */
    fun startProbe() {
        if (state.running) return
        val generation = ++probeGeneration
        probing = true
        probes.clear()
        selectedUrl = null
        manualSelected = false
        scope.launch {
            try {
                onProbe { source, probe ->
                    if (generation != probeGeneration) return@onProbe
                    probes[urlOf(source)] = probe
                    // 预选：延迟最低且含所需内容的可达源；用户手选后不再覆盖。
                    val cur = selectedUrl?.let(probes::get)
                    if (!manualSelected && probe.reachable && probe.hasTarget &&
                        (cur == null || !cur.hasTarget || probe.latencyMs < cur.latencyMs)
                    ) {
                        selectedUrl = urlOf(source)
                    }
                }
            } finally {
                if (generation == probeGeneration) probing = false
            }
        }
    }

    // 探测只随 probeKey（目标版本）启停；state.running **不进 key** —— 否则开装
    // 一开始就把探测取消，剩余源永远停在「探测中」。
    LaunchedEffect(probeKey) { startProbe() }

    // 成功：**停在本页**并打上"刚刚更新"标记（见 justUpdated 的说明）。
    // 不再自动 onBack()；结果也保留在 state 里，直到用户离开时由 [leave] 清理。
    //
    // 为什么保留结果不清：检测口的 LaunchedEffect 以 state.result 为 key，结果一到就会
    // 重新探测该层现状 → 那一行随即变成"已安装 · 刚刚更新" ✓ 这就是用户要的成功反馈。
    LaunchedEffect(state.result) {
        if (state.result is AppResult.Success) justUpdated = true
    }



    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { leave() }) {
                Icon(ImageVector.vectorResource(CommonR.drawable.ic_arrow_left), contentDescription = stringResource(R.string.dsh_update_back))
            }
            Text(text = title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            TextButton(onClick = { onClearResult(); justUpdated = false; startProbe() }, enabled = !state.running) {
                Text(stringResource(R.string.online_import_reprobe))
            }
        }
        // 常驻说明区。
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.secondaryContainer,
        ) {
            Text(
                text = intro,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.padding(16.dp),
            )
        }

        if (state.running || (state.result != null && state.result !is AppResult.Success)) {
            OnlineImportProgressView(state = state, onCancel = onCancel, onBackToList = onClearResult)
        } else {
            // 页面顶部的额外内容（node 页的版本选择器）。
            headerContent()
            // 前置条件未满足（如 node 页在 Linux 层未导入时）：常驻警示 + 禁用启动。
            blockedReason?.let {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.errorContainer,
                ) {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            // 启动按钮置于镜像源列表上方（先看动作，再挑源）。
            Button(
                modifier = Modifier.fillMaxWidth(),
                enabled = selectedUrl != null && blockedReason == null,
                onClick = {
                    // 前置检查不通过时由调用方弹引导（如缺 base 系统库），
                    // 不进入通用确认、不开始下载。
                    if (onBeforeInstallRequest?.invoke() == false) return@Button
                    // 语义在点击时定死（见 confirmReinstall 注释）。
                    confirmReinstall = installed == true
                    confirmUrl = selectedUrl
                    confirmStart = true
                },
            ) {
                Text(stringResource(R.string.online_import_start))
            }
            // 检测口：紧贴「获取并安装」下方。原版界面在已安装状态下与首次安装长得一模一样，
            // 该层现状直接摆在按钮下方：否则用户按下去时无从知道这是一次"重装覆盖"。
            // node 页的版本选择器已显示当前状态，故不重复这一行。
            if (showInstallStatusRow) {
                OnlineInstallStatusRow(
                    installed = installed,
                    justUpdated = justUpdated,
                    onRefresh = { checkTick++ },
                )
            }
            // 「装是装好了，但连带动作失败」的告警：独立于导入成败，result 为 Success
            // 时也要显示。一句短文本，不堆说明；不禁用任何既有按钮。
            // 用成员函数 asString(context)（本文件已有 context）——不引 Compose
            // 扩展，避免与同名成员函数产生解析歧义。
            val warning = state.warning
            if (warning != null) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Text(
                        text = warning.asString(context),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }
            // 排序展示：有目标内容的可达源按延迟升序在前。
            val byUrl = sources.associateBy(urlOf)
            val orderedUrls = sortProbes(sources.map { urlOf(it) to probes[urlOf(it)] })
            for (url in orderedUrls) {
                val source = byUrl[url] ?: continue
                OnlineSourceCard(
                    sourceName = nameOf(source),
                    url = url,
                    note = noteOf(source),
                    probe = probes[url],
                    selected = selectedUrl == url,
                    enabled = !state.running,
                    onClick = { selectedUrl = url; manualSelected = true },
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
    }

    if (confirmStart) {
        val ordered = sources.sortedBy { urlOf(it) != confirmUrl }
        // 已安装 → 重装确认（与离线导入运行环境包同款弹窗，正文按层给）；
        // 未安装（或点击时仍在检测中）→ 原有通用确认，语义不变。
        val reinstalling = confirmReinstall
        AlertDialog(
            onDismissRequest = { confirmStart = false },
            title = {
                Text(
                    stringResource(
                        if (reinstalling) R.string.online_reinstall_title
                        else R.string.online_import_confirm_title,
                    ),
                )
            },
            text = {
                // 原说明 + 可选的一句警告（旧版 / 不兼容）。**只弹这一个**弹窗 ——
                // 警告不在选择版本行时单独弹，避免连续两个弹窗。
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (reinstalling) reinstallMessage
                        else stringResource(R.string.online_import_confirm_msg),
                    )
                    confirmExtraWarning?.let { warning ->
                        Text(
                            text = warning,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmStart = false
                    justUpdated = false
                    onStart(ordered)
                }) {
                    Text(
                        stringResource(
                            if (reinstalling) R.string.online_reinstall_action
                            else R.string.online_import_confirm_action,
                        ),
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmStart = false }) {
                    Text(stringResource(R.string.settings_cancel_action))
                }
            },
        )
    }
}

/**
 * 「安装状态」检测口：显示该层**当前**是否已安装，整行可点即重检。
 *
 * 三态：[installed] 为 null 表示首帧尚未检完（显示"检测中"），非"未安装"——
 * 把未检完与确实没装区分开，避免首帧闪一下"未安装"误导用户。
 */
@Composable
private fun OnlineInstallStatusRow(
    installed: Boolean?,
    /** 该会话内刚刚导入成功 → 显示「已安装 · 刚刚更新」，作为成功反馈。 */
    justUpdated: Boolean,
    onRefresh: () -> Unit,
) {
    val label = when {
        installed == true && justUpdated -> stringResource(R.string.online_layer_installed_just_now)
        installed == true -> stringResource(R.string.online_layer_installed)
        installed == false -> stringResource(R.string.online_layer_not_installed)
        else -> stringResource(R.string.online_layer_checking)
    }
    val accent = when (installed) {
        true -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onRefresh),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.online_layer_status_title),
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    text = stringResource(R.string.online_layer_status_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = accent,
            )
        }
    }
}

@Composable
private fun OnlineSourceCard(
    sourceName: String,
    url: String,
    note: String,
    probe: OnlineSourceProbe?,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val accent = when {
        probe == null -> MaterialTheme.colorScheme.onSurfaceVariant
        !probe.reachable -> MaterialTheme.colorScheme.error
        selected -> MaterialTheme.colorScheme.primary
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
            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = sourceName,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                )
                Text(
                    text = url,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = when {
                    probe == null -> stringResource(R.string.online_source_probing)
                    probe.reachable && probe.hasTarget -> stringResource(R.string.online_source_ok_ms, probe.latencyMs)
                    probe.reachable -> stringResource(R.string.online_source_no_target)
                    else -> stringResource(
                        R.string.online_source_unreachable_reason,
                        probe.error?.asString(context) ?: stringResource(R.string.online_source_unreachable),
                    )
                },
                style = MaterialTheme.typography.bodySmall,
                color = accent,
            )
        }
    }
}

@Composable
private fun OnlineImportProgressView(
    state: OnlineImportState,
    onCancel: () -> Unit,
    onBackToList: () -> Unit,
) {
    val context = LocalContext.current
    val result = state.result
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.running) {
                    CircularProgressIndicator(modifier = Modifier.height(18.dp).width(18.dp), strokeWidth = 2.dp)
                }
                Text(text = state.stage.asString(context), style = MaterialTheme.typography.titleSmall)
            }
            state.progress?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (state.logs.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    state.logs.asReversed().forEach { line ->
                        Text(
                            text = line,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            val failure = result as? AppResult.Failure
            if (failure != null) {
                Text(
                    text = failure.error.userMessage?.asString(context)
                        ?: (failure.error.message ?: stringResource(R.string.error_unknown)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                OutlinedButton(onClick = onBackToList) {
                    Text(stringResource(R.string.online_import_back_to_list))
                }
            } else if (state.running) {
                TextButton(onClick = onCancel) {
                    Text(stringResource(R.string.online_import_cancel))
                }
            }
        }
    }
}
