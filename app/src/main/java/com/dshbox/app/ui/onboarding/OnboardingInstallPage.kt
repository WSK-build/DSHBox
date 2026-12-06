package com.dshbox.app.ui.onboarding

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.unit.dp
import com.dshbox.app.R
import com.dshbox.app.common.AppResult
import com.dshbox.app.runtime.OnlineImportState
import com.dshbox.app.runtime.OnlineSourceProbe
import com.dshbox.app.ui.asString
import com.dshbox.app.common.R as CommonR

/** 引导 eyebrow 的步进总数：Debian / Node / DSH 三层安装各占一步（欢迎页与结束页不计数）。 */
internal const val OnboardingTotalSteps = 3

/** 内容列最大宽度：大屏下居中收窄，避免正文行长过宽。 */
internal val OnboardingContentMaxWidth = 600.dp

/** 步进指示：按总步数绘制圆点，1-based，当前步及更早的步高亮，纯装饰（语义由 eyebrow 文案承担）。 */
@Composable
internal fun OnboardingStepDots(currentIndex: Int, total: Int = OnboardingTotalSteps) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(total) { index ->
            val active = index <= currentIndex - 1
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(
                        if (active) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.outlineVariant
                        },
                        CircleShape,
                    ),
            )
        }
    }
}


/**
 * 新手引导的安装页模板（Debian / Node.js 两个实例共用）。
 *
 * 一页承载本层的完整安装编排：并行探测全部镜像源 → 预选「含所需内容且延迟最低」
 * 的源 → 自动开装 → 阶段文案与进度（底层只有阶段文本、无百分比，故用不确定态
 * 进度条，不伪造数值）→ 失败可重试、可手选源重开。
 *
 * 探测与选中状态是页内的：探测协程随本页组合生命周期启停，离开页面即取消，
 * 不留悬空状态；而**安装**由 manager 的独立作用域推进，离开页面不中断——页只
 * 负责发起与呈现。两层的状态由 [OnboardingFlow] 持有并传入，保证 Node 页能看
 * 到 Debian 页的实时态。
 */
@Composable
internal fun <S> OnboardingInstallPage(
    step: Int,
    title: String,
    desc: String,
    debianStatus: OnboardingLayerStatus,
    nodeStatus: OnboardingLayerStatus,
    /**
     * DSH 层状态。三层安装页一律展示 Debian/Node/DSH 三张卡（全局统一），
     * 故本参数由 [OnboardingFlow] 在所有安装页传入；null 时该卡不渲染
     * （保留给非引导调用方）。
     */
    dshStatus: OnboardingLayerStatus? = null,
    activeLayer: OnboardingLayer,
    activeProbing: Boolean,
    onProbingChange: (Boolean) -> Unit,
    state: OnlineImportState,
    sources: List<S>,
    urlOf: (S) -> String,
    nameOf: (S) -> String,
    onProbe: suspend ((S, OnlineSourceProbe) -> Unit) -> Unit,
    onStart: (List<S>) -> Unit,
    /** 非空时展示前置阻塞卡（Node 页在 Debian 层未就绪时），并隐藏源区与进度区。 */
    blockedText: String?,
    onBlockedAction: () -> Unit,
    onBack: () -> Unit,
    onNext: () -> Unit,
    onContinue: () -> Unit,
    onSkip: () -> Unit,
) {
    val probes = remember { mutableStateMapOf<String, OnlineSourceProbe>() }
    var selectedUrl by remember { mutableStateOf<String?>(null) }
    var expanded by remember { mutableStateOf(false) }
    var probeDone by remember { mutableStateOf(false) }
    // 重试以自增触发：失败后选中源与探测结果都不变，靠它重新发起同一份安装。
    var retryTick by remember { mutableIntStateOf(0) }
    // 已开装的 retryTick 闩：选中首个可用源即开装，探测继续刷新选中源时不重复触发。
    var startedTick by remember { mutableIntStateOf(-1) }

    val blocked = blockedText != null
    val activeReady = if (activeLayer == OnboardingLayer.DEBIAN) {
        debianStatus == OnboardingLayerStatus.DONE
    } else {
        nodeStatus == OnboardingLayerStatus.DONE
    }
    // 前置条件：Debian 页只需本层未就绪；Node 页还要求 Debian 层已就绪。
    val gateOpen = if (activeLayer == OnboardingLayer.DEBIAN) {
        !activeReady
    } else {
        debianStatus == OnboardingLayerStatus.DONE && !activeReady
    }

    // 进页即探测（阻塞时不探测：源区整体隐藏，探测无意义）。探测协程挂在页的
    // 生命周期上，离开页面自动取消；finally 保证上报的「探测中」不会被取消卡住。
    // key 刻意**不含** state.running：安装开始不能取消探测，否则剩余源会一直
    // 停在「探测中」。
    LaunchedEffect(blocked) {
        if (blocked) return@LaunchedEffect
        probes.clear()
        selectedUrl = null
        probeDone = false
        onProbingChange(true)
        try {
            onProbe { source, probe ->
                val url = urlOf(source)
                probes[url] = probe
                // 预选：可达且含所需内容中延迟最低者（不覆盖用户后续手选）。
                val current = selectedUrl?.let { probes[it] }
                if (probe.reachable && probe.hasTarget &&
                    (current == null || !current.hasTarget || probe.latencyMs < current.latencyMs)
                ) {
                    selectedUrl = url
                }
            }
        } finally {
            onProbingChange(false)
        }
        probeDone = true
    }

    // 前置满足 + 选中可用源即开装（不必等全部源探测完成，慢网无需久等）；排序后
    // 全清单选中源排第一，与设置页同一底层语义。startedTick 闩保证每个 retryTick
    // 只开装一次：探测继续刷新选中源时不重复触发，安装中由 importBusy 早退兜底，
    // 完成后 gateOpen=false 防重装；失败重试自增 retryTick 重新放行。
    LaunchedEffect(gateOpen, selectedUrl, retryTick) {
        if (!gateOpen || startedTick == retryTick) return@LaunchedEffect
        val chosen = selectedUrl ?: return@LaunchedEffect
        startedTick = retryTick
        onStart(sources.sortedBy { urlOf(it) != chosen })
    }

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
            TextButton(onClick = onSkip) {
                Text(stringResource(R.string.onboarding_skip))
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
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
                Text(text = title, style = MaterialTheme.typography.titleLarge)
                Text(
                    text = desc,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                LayerStack(
                    debianStatus = debianStatus,
                    nodeStatus = nodeStatus,
                    activeLayer = activeLayer,
                    dshStatus = dshStatus,
                )

                if (blocked) {
                    BlockedCard(text = blockedText.orEmpty(), onAction = onBlockedAction)
                } else {
                    OnboardingSourceSection(
                        title = stringResource(R.string.onboarding_sources_title),
                        expanded = expanded,
                        onToggle = { expanded = !expanded },
                        probing = activeProbing || !probeDone,
                        locked = state.running,
                        sourceCount = sources.size,
                        selectedUrl = selectedUrl,
                        // 在线导入的源模型适配：Debian/Node 的探测结果按设置页同一
                        // 规则分四档——可达且含所需内容 / 可达但缺内容 / 不可达 / 探测中。
                        items = sources.map { source ->
                            val url = urlOf(source)
                            val probe = probes[url]
                            val usable = probe?.reachable == true && probe.hasTarget
                            OnboardingSourceItem(
                                url = url,
                                name = nameOf(source),
                                reachable = probe?.reachable == true,
                                available = usable,
                                latencyMs = probe?.latencyMs ?: 0L,
                                status = when {
                                    probe == null -> OnboardingSourceStatus.PROBING
                                    usable -> OnboardingSourceStatus.LATENCY
                                    probe.reachable -> OnboardingSourceStatus.NO_TARGET
                                    else -> OnboardingSourceStatus.UNREACHABLE
                                },
                            )
                        },
                        onSelect = { url -> selectedUrl = url },
                    )
                    ProgressSection(state = state)
                    // 「node 装好了、但 DSH 起不来」的告警：独立于导入成败，
                    // 即使 result 是 Success 也要显示。asString() 是 @Composable，
                    // 不能用 ?. 调用，故用显式 if。
                    val warning = state.warning
                    if (warning != null) {
                        InlineWarningCard(text = warning.asString())
                    }
                    ErrorSection(state = state, onRetry = { retryTick++ })
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 「返回」「下一步」为 ghost 描边风格（同首页状态卡按钮），「继续」为实心主色。
            OutlinedButton(onClick = onBack, modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.onboarding_back))
            }
            OutlinedButton(onClick = onNext, modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.onboarding_next))
            }
            Button(
                onClick = onContinue,
                modifier = Modifier.weight(1f),
                enabled = activeReady,
            ) {
                Text(stringResource(R.string.onboarding_continue))
            }
        }
    }
}

/** 层叠卡：自上而下 Debian → Node → DSH；三个安装页与结束页统一显示三层。 */
@Composable
internal fun LayerStack(
    debianStatus: OnboardingLayerStatus,
    nodeStatus: OnboardingLayerStatus,
    activeLayer: OnboardingLayer?,
    dshStatus: OnboardingLayerStatus? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LayerCard(
            label = stringResource(R.string.onboarding_layer_debian),
            status = debianStatus,
            active = activeLayer == OnboardingLayer.DEBIAN,
        )
        LayerCard(
            label = stringResource(R.string.onboarding_layer_node),
            status = nodeStatus,
            active = activeLayer == OnboardingLayer.NODE,
        )
        if (dshStatus != null) {
            LayerCard(
                label = stringResource(R.string.onboarding_layer_dsh),
                status = dshStatus,
                active = activeLayer == OnboardingLayer.DSH,
            )
        }
    }
}

@Composable
internal fun LayerCard(label: String, status: OnboardingLayerStatus, active: Boolean) {
    val accent = layerAccent(status)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            if (status == OnboardingLayerStatus.DONE) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outlineVariant
            },
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .background(accent, CircleShape),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = layerStateLabel(status = status, active = active),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = accent,
            )
        }
    }
}

@Composable
private fun layerAccent(status: OnboardingLayerStatus) = when (status) {
    OnboardingLayerStatus.DONE,
    OnboardingLayerStatus.INSTALLING,
    -> MaterialTheme.colorScheme.primary
    OnboardingLayerStatus.FAILED -> MaterialTheme.colorScheme.error
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

@Composable
private fun layerStateLabel(status: OnboardingLayerStatus, active: Boolean): String = when (status) {
    OnboardingLayerStatus.PENDING -> stringResource(R.string.onboarding_state_pending)
    OnboardingLayerStatus.INSTALLING -> stringResource(
        if (active) R.string.onboarding_state_installing else R.string.onboarding_state_background,
    )
    OnboardingLayerStatus.DONE -> stringResource(R.string.onboarding_state_ready)
    OnboardingLayerStatus.FAILED -> stringResource(R.string.onboarding_state_failed)
    OnboardingLayerStatus.SKIPPED -> stringResource(R.string.onboarding_state_skipped)
}

/** Node 页前置阻塞卡：Debian 层未就绪时按缺失原因展示对应文案与回退入口。 */
@Composable
private fun BlockedCard(text: String, onAction: () -> Unit) {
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
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = ImageVector.vectorResource(CommonR.drawable.ic_alert_triangle),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.onboarding_node_blocked_title),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onAction) {
                Text(stringResource(R.string.onboarding_node_blocked_action))
            }
        }
    }
}

/** 进度区：阶段文案 + 技术性进度文本 + 不确定态进度条（底层无百分比，不伪造数值）。 */
@Composable
private fun ProgressSection(state: OnlineImportState) {
    val stage = state.stage.asString().ifBlank { stringResource(R.string.onboarding_progress_idle) }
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
            state.progress?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (state.running) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

/** 错误卡：失败时给出本层原因与「重试」（以当前选中源重新发起）。 */
@Composable
private fun ErrorSection(state: OnlineImportState, onRetry: () -> Unit) {
    val failure = state.result as? AppResult.Failure ?: return
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.onboarding_error_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.error,
            )
            Text(
                text = failure.error.userMessage?.asString()
                    ?: failure.error.message
                    ?: stringResource(R.string.error_unknown),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onRetry) {
                Text(stringResource(R.string.onboarding_retry))
            }
        }
    }
}

/**
 * 紧凑警示条：一句短文本，不堆说明。
 *
 * 用于「装是装好了，但连带动作失败」这类**独立于主结果**的告警
 * （如 node 装好了、DSH 起不来）。
 */
@Composable
internal fun InlineWarningCard(text: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        )
    }
}
