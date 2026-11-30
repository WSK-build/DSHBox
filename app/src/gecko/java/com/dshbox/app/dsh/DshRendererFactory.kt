package com.dshbox.app.dsh

import com.dshbox.dsh.renderer.api.DshRendererAdapter
import com.dshbox.dsh.renderer.gecko.GeckoDshRendererAdapter

internal object DshRendererFactory {
    fun adapter(): DshRendererAdapter = GeckoDshRendererAdapter()

    /**
     * 本构建变体（gecko）的渲染器。其状态桥扩展的 match 规则、content/background
     * 脚本与构建期 page-compat 配置按**端口区间**（`http://127.0.0.1:3080..3099`，
     * 宽度取自 `Constants.DSH_PROBE_PORT_COUNT`）信任本机 DSH origin，原生侧仍按
     * 运行期精确 origin 复核——因此本机 DSH 的 webserver 端口随宿主端口自适应在
     * 区间内挪动时整链仍然成立（`SandboxConfig.dshPortAdaptationEnabled` 对本变体
     * 同样开启）。
     */
    const val isGeckoVariant: Boolean = true
}
