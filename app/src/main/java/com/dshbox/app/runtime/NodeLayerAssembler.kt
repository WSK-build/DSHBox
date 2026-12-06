package com.dshbox.app.runtime

import java.io.File

/**
 * node 层的组装：把解包出来的 Node 发行包铺成一层，并写入层内元数据。
 *
 * 独立成对象，使「层内版本 marker 随层上位」这条行为可在 JVM 单测里覆盖
 * ——它是「实际安装版本」成为唯一事实源的关键一环（marker 是首选读法）。
 */
object NodeLayerAssembler {

    /** 层内 env 片段路径（相对层根目录）。 */
    const val ENV_FILE = ".dshbox/env.d/node.sh"

    /** 层内版本 marker 路径（相对层根目录）。 */
    const val VERSION_MARKER = ".dshbox/version"

    /**
     * 把 [innerDir]（Node 发行包解开后的顶层目录）的内容铺到 [nodeLayerDir]，
     * 并写入 env 片段与版本 marker。
     *
     * [targetVersion] 是本次安装的目标版本，marker 内容精确等于它。
     */
    fun assemble(innerDir: File, nodeLayerDir: File, targetVersion: String) {
        nodeLayerDir.deleteRecursively()
        nodeLayerDir.mkdirs()
        for (child in innerDir.listFiles() ?: emptyArray()) {
            if (!child.renameTo(File(nodeLayerDir, child.name))) {
                child.copyRecursively(File(nodeLayerDir, child.name), overwrite = true)
            }
        }
        File(File(nodeLayerDir, ".dshbox/env.d").apply { mkdirs() }, "node.sh").writeText(
            "# L1 node (Node runtime is bound at /usr/local in the guest)\n" +
                "export NODE_BIN=\"@NODE_BIN@\"\n",
        )
        // 层内版本 marker：精确记下本次装的目标版本。它是「实际安装版本」的首选
        // 读法（NodeLayerVersion），让 profile 重建与界面展示都取到真实版本，
        // 而不是沿用旧 profile 的声明。
        File(File(nodeLayerDir, ".dshbox").apply { mkdirs() }, "version")
            .writeText(targetVersion)
    }
}
