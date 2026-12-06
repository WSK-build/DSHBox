package com.dshbox.app.common

/**
 * Node.js 内置版本预设。
 *
 * Node 不随 APK 打包（独立层下载），但**可选哪些版本**由 App 内置预设决定：
 * 上游 DSH 把 Node 版本当硬性 `engines` 条件，升 DSH 门槛不该逼着重打 APK，
 * 而是随 App 发布增加一个预设条目。
 *
 * 三档定位（界面文案由上层按 [NodePresetTag] 渲染，common 不写界面字符串）：
 * - [RECOMMENDED]：当前主推，新装默认；
 * - [COMPATIBLE]：兼容档，主推出问题时的备选；
 * - [LEGACY]：旧版回退，仅应急用，不推荐长期使用。
 */
enum class NodePresetTag {
    /** 推荐：默认，新用户装它。 */
    RECOMMENDED,

    /** 兼容：主推版本出问题时可切。 */
    COMPATIBLE,

    /** 旧版：仅回退应急，存在已知安全风险。 */
    LEGACY,
}

/**
 * 一个 Node 版本预设。
 *
 * [version] 是精确版本号（`x.y.z`），既是 dist 下载路径的组成部分
 * （`v<version>/node-v<version>-linux-<arch>.tar.xz`），也是层内版本记录
 * （`runtime-current/node/.dshbox/version`）的精确内容。
 */
data class NodePreset(
    val version: String,
    val tag: NodePresetTag,
)

/**
 * App 内置的 Node 版本预设清单。
 *
 * 纯 Kotlin、无 UI 依赖：标签只用 [NodePresetTag] 枚举，具体文案（推荐/兼容/旧版）
 * 由界面层负责，common 不持有资源 id。
 */
object NodePresets {

    /** 26.x 主推档：当前 26 LTS 最新补丁。 */
    val V26_14_0 = NodePreset(version = "26.14.0", tag = NodePresetTag.RECOMMENDED)

    /** 24.x 兼容档：当前 24 LTS 最新补丁。 */
    val V24_23_0 = NodePreset(version = "24.23.0", tag = NodePresetTag.COMPATIBLE)

    /** 24.19.0 旧版回退档：DSHBox 原先用版本，仅应急回退。 */
    val V24_19_0 = NodePreset(version = "24.19.0", tag = NodePresetTag.LEGACY)

    /** 默认预设：新安装与引导主路径都用它。 */
    val DEFAULT: NodePreset = V26_14_0

    /** 全部预设（设置页列表与选择器的全集，顺序即展示顺序）。 */
    val ALL: List<NodePreset> = listOf(V26_14_0, V24_23_0, V24_19_0)

    /** 按精确版本号查找预设；不在内置清单内返回 null（离线包等外部来源的版本）。 */
    fun byVersion(version: String?): NodePreset? {
        if (version.isNullOrBlank()) return null
        return ALL.firstOrNull { it.version == version.trim() }
    }
}
