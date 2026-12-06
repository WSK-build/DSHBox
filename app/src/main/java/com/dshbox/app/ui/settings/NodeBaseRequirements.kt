package com.dshbox.app.ui.settings

import java.io.File

/**
 * Node 预设对 Debian base 的系统库要求。
 *
 * 只登记**当前已确认**的依赖，不预先造通用依赖框架：
 * - Node 26.14.0 arm64 动态链接 `libatomic.so.1`，旧 base 没有这个库；
 * - 24.23.0 / 24.19.0 不依赖它。
 *
 * 新增 Node 版本时，发布测试确认依赖，再在这里补一条即可。
 */
internal object NodeBaseRequirements {

    private val REQUIRED_LIBRARIES: Map<String, List<String>> = mapOf(
        "26.14.0" to listOf("libatomic.so.1"),
    )

    /** Debian arm64 常规库目录（`lib` 与 `usr/lib` 都查，兼容合并 /usr 的镜像）。 */
    private val LIB_DIRS = listOf(
        "lib/aarch64-linux-gnu",
        "usr/lib/aarch64-linux-gnu",
        "lib",
        "usr/lib",
    )

    /**
     * 返回 base rootfs 中缺失的库文件名；空列表表示满足要求。
     *
     * 只查文件存在性，不执行 Node —— 目标 Node 此时可能根本无法启动。
     */
    fun missingLibraries(baseRootfs: File, nodeVersion: String): List<String> {
        val required = REQUIRED_LIBRARIES[nodeVersion] ?: return emptyList()
        return required.filterNot { lib ->
            LIB_DIRS.any { dir -> File(baseRootfs, "$dir/$lib").isFile }
        }
    }
}
