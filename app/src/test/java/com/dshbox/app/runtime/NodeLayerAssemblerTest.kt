package com.dshbox.app.runtime

import com.dshbox.app.sandbox.NodeLayerVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * node 层组装的层内元数据。
 *
 * 关键行为：版本 marker 随层一起上位，内容精确等于本次安装的目标版本——
 * 它是「实际安装版本」的首选读法，profile 重建与界面展示都靠它拿到真值。
 */
class NodeLayerAssemblerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun assemble_copiesContentAndWritesVersionMarker() {
        val inner = tmp.newFolder("node-inner")
        File(inner, "bin").mkdirs()
        File(inner, "bin/node").writeText("#!/bin/sh\n")
        File(inner, "include/node").mkdirs()
        File(inner, "include/node/node_version.h").writeText(
            "#define NODE_MAJOR_VERSION 26\n#define NODE_MINOR_VERSION 14\n" +
                "#define NODE_PATCH_VERSION 0\n",
        )
        val layer = File(tmp.root, "node-layer")

        NodeLayerAssembler.assemble(inner, layer, "26.14.0")

        // 发行包内容铺进层里。
        assertTrue(File(layer, "bin/node").isFile)
        assertTrue(File(layer, "include/node/node_version.h").isFile)
        // env 片段照旧。
        assertTrue(File(layer, NodeLayerAssembler.ENV_FILE).isFile)
        // 版本 marker 精确等于目标版本。
        assertEquals("26.14.0", File(layer, NodeLayerAssembler.VERSION_MARKER).readText())
        // 读取器能读到它（首选读法）。
        assertEquals("26.14.0", NodeLayerVersion.read(layer))
    }

    @Test
    fun assemble_markerFollowsTargetVersion() {
        val layer = File(tmp.root, "node-layer-2")

        // 每次安装都是新解包出来的发行包（组装会把内容搬进层里），
        // 故这里每次给一份新的源目录。
        NodeLayerAssembler.assemble(newNodeInner("node-inner-2a"), layer, "24.19.0")
        assertEquals("24.19.0", NodeLayerVersion.read(layer))

        // 再装另一版本：marker 必须跟着换，不能残留旧值。
        NodeLayerAssembler.assemble(newNodeInner("node-inner-2b"), layer, "26.14.0")
        assertEquals("26.14.0", NodeLayerVersion.read(layer))
    }

    /** 造一份最小 Node 发行包内容（bin/node）。 */
    private fun newNodeInner(name: String): File {
        val inner = tmp.newFolder(name)
        File(inner, "bin").mkdirs()
        File(inner, "bin/node").writeText("#!/bin/sh\n")
        return inner
    }
}
