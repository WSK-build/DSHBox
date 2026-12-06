package com.dshbox.app.sandbox

import java.io.File

/**
 * Node 层**实际安装版本**的读取器。
 *
 * 「实际安装版本」是 node 版本的唯一事实源：profile 声明、设置页展示与 DSH
 * 兼容判断都必须取自这里，不能拿旧 profile 或预设常量推断——否则会出现
 * 「设置显示 26、实际装的是 24」这类不一致。
 *
 * 读取顺序：
 * 1. 层内 marker `runtime-current/node/.dshbox/version`（在线安装时写入的精确
 *    目标版本）——最准，成本最低；
 * 2. Node 发行包自带的 `include/node/node_version.h` 里的
 *    `NODE_MAJOR_VERSION` / `NODE_MINOR_VERSION` / `NODE_PATCH_VERSION` 宏——
 *    覆盖没有 marker 的旧层与离线导入的包；
 * 3. 都没有 → null（调用方自行决定回退口径）。
 *
 * **不执行 node 二进制、不联网**：两者在宿主侧都不可行（node 二进制要 proot
 * 才能跑，联网取版本既慢又不可靠）。
 */
object NodeLayerVersion {

    /** 层内版本 marker 的相对路径（相对 node 层根目录）。 */
    const val VERSION_MARKER = ".dshbox/version"

    /** Node 发行包内的版本头文件（相对 node 层根目录）。 */
    const val VERSION_HEADER = "include/node/node_version.h"

    /** node 可执行文件在层内的相对路径（层的完整性判据）。 */
    const val NODE_BINARY = "bin/node"

    /** 合法版本号：`x.y.z`（精确三段，不接受 `v` 前缀或其它尾巴）。 */
    private val VERSION_PATTERN = Regex("^\\d+\\.\\d+\\.\\d+$")

    /**
     * 读取 node 层根目录下的实际版本；无法判定返回 null。
     *
     * **层不完整时返回 null**：只有 marker/版本头、却没有 `bin/node` 的残层
     * （安装中断或层被部分删除）不是可用的 node 层——它的版本号没有意义。
     * 该口径与 [DefaultSandboxManager.isNodeLayerInstalled] 一致：残层既不算
     * 已安装，也不该被当成有版本。
     */
    fun read(nodeLayerDir: File): String? {
        // 层完整性优先：残层的版本不可判定。
        if (!File(nodeLayerDir, NODE_BINARY).isFile) return null
        val marker = File(nodeLayerDir, VERSION_MARKER)
        if (marker.isFile) {
            val text = runCatching { marker.readText().trim() }.getOrDefault("")
            // marker 必须是精确版本号；非法内容视为不存在（回退版本头），
            // 免得半截/带 v 前缀的内容被当成版本号写进 profile。
            if (VERSION_PATTERN.matches(text)) return text
        }
        return readFromHeader(File(nodeLayerDir, VERSION_HEADER))
    }

    /**
     * 从 `node_version.h` 解析版本号：三个宏各取一个十进制整数。
     *
     * 形如 `#define NODE_MAJOR_VERSION 26`；容忍空白差异与结尾注释。任一宏缺失
     * 即判不可判定（返回 null），不拼凑半截版本号。
     */
    fun readFromHeader(headerFile: File): String? {
        if (!headerFile.isFile) return null
        val text = runCatching { headerFile.readText() }.getOrNull() ?: return null
        val major = macroValue(text, "NODE_MAJOR_VERSION") ?: return null
        val minor = macroValue(text, "NODE_MINOR_VERSION") ?: return null
        val patch = macroValue(text, "NODE_PATCH_VERSION") ?: return null
        return "$major.$minor.$patch"
    }

    /** 取 `#define <name> <整数>` 的整数值；格式不符返回 null。 */
    private fun macroValue(header: String, name: String): String? {
        val prefix = "#define $name"
        for (line in header.lineSequence()) {
            val trimmed = line.trim()
            if (!trimmed.startsWith(prefix)) continue
            val rest = trimmed.removePrefix(prefix).trim()
            // 去掉行尾注释（`26 /* major */`）。
            val value = rest.substringBefore("/*").trim()
            if (!value.matches(Regex("\\d+"))) return null
            return value
        }
        return null
    }
}
