package com.dshbox.app.ui.onboarding

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dshbox.app.R
import com.dshbox.app.common.AppResult
import com.dshbox.app.common.DshNpmSource
import com.dshbox.app.common.DshSources
import com.dshbox.app.common.Versions
import com.dshbox.app.runtime.DshOnlineInstallState
import com.dshbox.app.runtime.DshSourceProbe
import com.dshbox.app.runtime.RuntimeUpdateManager
import com.dshbox.app.sandbox.SandboxManager
import com.dshbox.app.ui.asString
import com.dshbox.app.common.R as CommonR

/**
 * 仅接受上游 RC 版本：排除 alpha，不把稳定版或 dist-tags.latest 当兜底。
 *
 * 返回版本列表中的最高 RC；没有 RC 时返回 null。排序与 [Versions.compare] 同口径，
 * 保证 rc.10 > rc.9。
 */
internal fun latestRcVersion(versions: List<String>): String? {
    val rc = versions.filter { version -> RC_VERSION.matches(version) }
    return rc.maxWithOrNull { a, b -> Versions.compare(a, b) }
}

/** DSH 当前只接受 x.y.z-rc.n；alpha/带额外尾巴的版本一律拒绝。 */
private val RC_VERSION = Regex("""^\d+\.\d+\.\d+-rc\.\d+$""", RegexOption.IGNORE_CASE)

/**
 * DSH 页是否应当发起（或重新发起）源探测。
 *
 * 刻意**不看** installState.running：首个含 RC 的源会立刻触发安装，若把 running
 * 纳入判定/协程 key，安装一开始就把探测取消，剩余源永远停在「探测中」、列表再也不
 * 更新。探测只随这些条件启停：
 * - Node 层未就绪 → 不探测（页面被阻塞卡遮住，探测无意义）；
 * - DSH 已就绪 → 不探测（没有要装的东西）；
 * - 已有终态结果（成功/失败）且用户尚未点重试 → 不重复探测，避免无提示地重复安装。
 *
 * [retryTick] 由失败重试/换源自增：重试后重新探测一次（换源则走独立触发沿，
 * 不必重新探测全部源）。
 */
internal fun dshProbeShouldRun(
    nodeReady: Boolean,
    dshReady: Boolean,
    installRunning: Boolean,
    hasSettledResult: Boolean,
    dshStatus: OnboardingLayerStatus,
    retryTick: Int,
): Boolean {
    if (!nodeReady || dshReady) return false
    // 进页时若已有安装在途（用户中途回到本页），不重新探测：探测会清空源列表与
    // 选中源，把在途安装的上下文搅乱。安装终态由错误卡/就绪卡承载，用户点重试
    // 时 retryTick 自增 → 重新探测。
    if (installRunning) return false
    if (retryTick == 0) {
        if (hasSettledResult) return false
        if (dshStatus == OnboardingLayerStatus.FAILED) return false
    }
    return true
}

/**
 * 新手引导第三步：DSH 独立 Agent 层安装。
 *
 * 只负责展示与触发；真正的探测/安装由 [RuntimeUpdateManager] 完成：
 * - 逐源回调，首个含 RC 的可用源立即开装，不等待全部源探测完成；
 * - 安装跑在 manager 自有作用域，离开页面不中断；
 * - Node 未就绪时阻塞；
 * - 已安装/安装成功/安装失败都从 manager 状态收敛。
 *
 * 版式与 Debian / Node 页**同一套**：三层状态卡 + 折叠的「选择下载源」区
 * （见 [OnboardingSourceSection]）——本页不再平铺全部源。DSH 特有的部分只有
 * 版本口径（只收 RC、排除 alpha）与终态（无可用 RC）。
 */
@Composable
internal fun OnboardingDshPage(
    step: Int,
    debianStatus: OnboardingLayerStatus,
    nodeStatus: OnboardingLayerStatus,
    dshStatus: OnboardingLayerStatus,
    runtimeUpdateManager: RuntimeUpdateManager,
    sandboxManager: SandboxManager,
    onBack: () -> Unit,
    onNext: () -> Unit,
    onContinue: () -> Unit,
    onSkip: () -> Unit,
) {
    val installState by runtimeUpdateManager.installState.collectAsState()
    val installed by sandboxManager.dshLayerInstalled.collectAsState()

    val nodeReady = nodeStatus == OnboardingLayerStatus.DONE
    val blocked = !nodeReady
    val ready = installed || dshStatus == OnboardingLayerStatus.DONE

    var probes by remember { mutableStateOf<Map<String, DshSourceProbe>>(emptyMap()) }
    var selected by remember { mutableStateOf<DshNpmSource?>(null) }
    var selectedVersion by remember { mutableStateOf<String?>(null) }
    var started by remember { mutableStateOf(false) }
    var probing by remember { mutableStateOf(false) }
    var probeDone by remember { mutableStateOf(false) }
    var retryTick by remember { mutableIntStateOf(0) }
    // 手选源的独立触发沿：换源只重开安装，不重新探测全部源。
    var selectionTick by remember { mutableIntStateOf(0) }
    var startRejected by remember { mutableStateOf(false) }
    // 源区默认收起：折叠头一行（标题 + 已选源与延迟），与 Debian/Node 页同款。
    var expanded by remember { mutableStateOf(false) }

    // 探测：逐源回调只写 state；真正开装由下面的 started 闩驱动，避免每个源回调各起一次安装。
    //
    // key 刻意**不含** installState.running：首个含 RC 的源会立刻触发安装，若把
    // running 放进 key，安装一开始就把本协程取消，剩余源永远停在「探测中」，
    // 列表也再无更新。探测只随 nodeReady / 页面进入 / retryTick 启停；安装触发
    // 由下面那个独立 effect 负责，两者互不取消。
    LaunchedEffect(nodeReady, retryTick) {
        val settled = installState.result is AppResult.Failure || installState.result is AppResult.Success
        if (!dshProbeShouldRun(
                nodeReady = nodeReady,
                dshReady = ready,
                installRunning = installState.running,
                hasSettledResult = settled,
                dshStatus = dshStatus,
                retryTick = retryTick,
            )
        ) {
            return@LaunchedEffect
        }
        probes = emptyMap()
        selected = null
        selectedVersion = null
        started = false
        probing = true
        probeDone = false
        try {
            runtimeUpdateManager.probeSources { probe ->
                probes = probes + (probe.source.url to probe)
                if (selected == null && probe.reachable) {
                    val rc = latestRcVersion(probe.versions)
                    if (rc != null) {
                        selected = probe.source
                        selectedVersion = rc
                    }
                }
            }
            // 只有正常跑完才算“探测结束”；页面/重试取消时不能把取消误标成
            // 无可用 RC 的终态（取消后 anyway 不会再展示这一轮结果）。
            probeDone = true
        } finally {
            probing = false
        }
    }

    // 首个有效源出现即开装；started 闩保证每个 retryTick 只启动一次。
    LaunchedEffect(selected, selectedVersion, retryTick, selectionTick) {
        if (!blocked && !ready && !started && !installState.running) {
            val source = selected ?: return@LaunchedEffect
            val version = selectedVersion ?: return@LaunchedEffect
            started = true
            startRejected = false
            if (!runtimeUpdateManager.startDshInstall(source, version, allowDowngrade = false)) {
                // 管理器被另一安装/实例操作占用：必须回退闩并给出可重试提示，
                // 否则页面既无进度也无错误入口。
                started = false
                startRejected = true
            }
        }
    }

    val stage = installState.stage.asString().ifBlank { stringResource(R.string.onboarding_progress_idle) }
    val failure = installState.result as? AppResult.Failure
    val noRc = probeDone && !probing && selected == null && !installState.running && !ready

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OnboardingStepDots(currentIndex = step)
            Spacer(modifier = Modifier.weight(1f))
            TextButton(onClick = onSkip) { Text(stringResource(R.string.onboarding_skip)) }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = OnboardingContentMaxWidth)
                    .padding(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    text = stringResource(R.string.onboarding_step_eyebrow, step, OnboardingTotalSteps),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(text = stringResource(R.string.onboarding_dsh_title), style = MaterialTheme.typography.titleLarge)
                Text(
                    text = stringResource(R.string.onboarding_dsh_desc),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                LayerStack(
                    debianStatus = debianStatus,
                    nodeStatus = nodeStatus,
                    activeLayer = OnboardingLayer.DSH,
                    dshStatus = dshStatus,
                )

                if (blocked) {
                    DshBlockedCard(
                        title = stringResource(R.string.onboarding_dsh_blocked_title),
                        text = stringResource(R.string.onboarding_dsh_blocked_text),
                        action = stringResource(R.string.onboarding_dsh_blocked_action),
                        onAction = onBack,
                    )
                } else if (ready) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                    ) {
                        Text(
                            text = stringResource(R.string.onboarding_dsh_ready),
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                } else {
                    OnboardingSourceSection(
                        title = stringResource(R.string.onboarding_dsh_sources_title),
                        expanded = expanded,
                        onToggle = { expanded = !expanded },
                        probing = probing || !probeDone,
                        // 失败后必须允许换源；只有“已受理且尚未失败”或安装中才锁源。
                        locked = installState.running || (started && failure == null),
                        sourceCount = DshSources.ALL.size,
                        selectedUrl = selected?.url,
                        // npm 源适配：可达且**含 RC 版本**才算可用于安装；
                        // 可达但无 RC 的源与 Debian/Node 的「可达但缺内容」同档处理
                        // （不可选、置灰），区别只在整页的「无可用 RC」终态卡。
                        items = DshSources.ALL.map { source ->
                            val probe = probes[source.url]
                            val hasRc = probe != null && latestRcVersion(probe.versions) != null
                            OnboardingSourceItem(
                                url = source.url,
                                name = source.name.asString(),
                                reachable = probe?.reachable == true,
                                available = probe?.reachable == true && hasRc,
                                latencyMs = probe?.latencyMs ?: 0L,
                                status = when {
                                    probe == null -> OnboardingSourceStatus.PROBING
                                    !probe.reachable -> OnboardingSourceStatus.UNREACHABLE
                                    hasRc -> OnboardingSourceStatus.LATENCY
                                    else -> OnboardingSourceStatus.NO_TARGET
                                },
                            )
                        },
                        onSelect = { url ->
                            if (!installState.running && (!started || failure != null)) {
                                val source = DshSources.ALL.firstOrNull { it.url == url }
                                val rc = latestRcVersion(probes[url]?.versions.orEmpty())
                                if (source != null && rc != null) {
                                    selected = source
                                    selectedVersion = rc
                                    started = false
                                    selectionTick++
                                }
                            }
                        },
                    )
                    ProgressSection(state = installState, stage = stage)
                    if (startRejected) {
                        DshErrorCard(
                            message = stringResource(R.string.onboarding_dsh_start_busy),
                            onRetry = {
                                startRejected = false
                                selectionTick++
                            },
                        )
                    } else if (failure != null) {
                        DshErrorCard(
                            message = failure.error.userMessage?.asString()
                                ?: failure.error.message
                                ?: stringResource(R.string.error_unknown),
                            onRetry = {
                                runtimeUpdateManager.clearInstallResult()
                                started = false
                                retryTick++
                            },
                        )
                    } else if (noRc) {
                        DshErrorCard(
                            message = stringResource(R.string.onboarding_dsh_no_rc),
                            onRetry = {
                                started = false
                                retryTick++
                            },
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(onClick = onBack, modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.onboarding_back))
            }
            OutlinedButton(onClick = onNext, modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.onboarding_next))
            }
            Button(onClick = onContinue, modifier = Modifier.weight(1f), enabled = ready) {
                Text(stringResource(R.string.onboarding_continue))
            }
        }
    }
}

@Composable
private fun ProgressSection(state: DshOnlineInstallState, stage: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (state.running) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                }
                Text(text = stage, style = MaterialTheme.typography.titleSmall)
            }
            if (state.running) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun DshBlockedCard(title: String, text: String, action: String, onAction: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = ImageVector.vectorResource(CommonR.drawable.ic_alert_triangle),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(text = title, style = MaterialTheme.typography.titleSmall)
            }
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onAction) { Text(action) }
        }
    }
}

@Composable
private fun DshErrorCard(message: String, onRetry: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.onboarding_error_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.error,
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onRetry) { Text(stringResource(R.string.onboarding_retry)) }
        }
    }
}
