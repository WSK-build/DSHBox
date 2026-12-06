package com.dshbox.app.ui.onboarding

/**
 * 新手引导的展示判定，可在 JVM 上验证就绪状态边界。
 *
 * 判定依据是**运行环境是否真正就绪**，而非一次性标志：
 * - [runtimeReady]（**装配级**判定：sandboxManager.isRuntimeInstalled()，含 base/node/
 *   android-side 逐层与 runtime-profile.json 校验——任一层损坏即 false）与
 *   [nodeReady]（node 层文件系统口径）**同时**就绪时不展示——环境可用，无需安装引导；
 *   任一未就绪（含 profile 缺失的半成品）即展示，用户重启后可接着补装。
 *   注意分工：门控的 [runtimeReady] 回答「环境整体是否可用」，而引导内 Debian 层
 *   的呈现用层级判定（只看 base）——两者口径不同是有意的，勿混用。
 * - [bundledRuntimeAvailable] 为真时不展示：APK 内置随包层由启动流程异步解包安装，
 *   首帧探测必然显示未就绪，若据此展示会让新装发布包用户误入引导并触发在线全量重装；
 *   该路径的安装进度由首页既有状态卡承载。
 *
 * DSH 明确**不参与当前门控**（这是产品语义，不是遗漏）：
 * - DSH 是可选 Agent，不属于 Debian/Node 这种必需运行环境；
 * - 跳过 DSH 后，下次启动不应因为它缺失而再次强制进入引导；
 * - DSH 缺失由首页「DSH 未安装」卡兜底，后续可在首页/设置页安装；
 * - 若要把某些 Agent 纳入首次引导或强制安装，必须同时修改本门控、
 *   [com.dshbox.app.ui.MainScreen] 的启动探测和对应测试，不能在这里直接把 DSH
 *   当成第三个 runtimeReady 条件，否则会破坏「DSH 可选、跳过不重弹」的语义。
 */
object OnboardingGate {

    fun shouldShow(
        runtimeReady: Boolean,
        nodeReady: Boolean,
        bundledRuntimeAvailable: Boolean,
    ): Boolean = !bundledRuntimeAvailable && !(runtimeReady && nodeReady)
}
