package com.dshbox.app.sandbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Node 层**实际安装版本**的读取口径。
 *
 * 真值表：
 * - 层不完整（缺 `bin/node`）→ null（残层的版本没有意义，与
 *   isNodeLayerInstalled 同口径）；
 * - marker（`.dshbox/version`）在位且内容合法 → 取 marker 内容；
 * - marker 缺失/内容非法 → 读 Node 发行包的 `include/node/node_version.h`；
 * - 版本头也没有 → null（不可判定）。
 *
 * marker 优先于版本头：marker 是安装时写下的**目标**版本，版本头是发行包自带的
 * 事实；两者一致时无差别，但 marker 在「包被就地改过」等边界上更贴近安装语义。
 */
class NodeLayerVersionTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var layerDir: File

    @Before
    fun setUp() {
        layerDir = tmp.newFolder("node")
        // 默认造一个**完整**层（bin/node 在位）；残层用例单独删掉它。
        File(layerDir, "bin").mkdirs()
        File(layerDir, "bin/node").writeText("#!/bin/sh\n")
    }

    private fun writeMarker(content: String) {
        File(layerDir, NodeLayerVersion.VERSION_MARKER).apply {
            parentFile?.mkdirs()
            writeText(content)
        }
    }

    private fun writeHeader(major: Int, minor: Int, patch: Int) {
        File(layerDir, NodeLayerVersion.VERSION_HEADER).apply {
            parentFile?.mkdirs()
            writeText(
                """
                #ifndef SRC_NODE_VERSION_H_
                #define SRC_NODE_VERSION_H_

                #define NODE_MAJOR_VERSION $major
                #define NODE_MINOR_VERSION $minor
                #define NODE_PATCH_VERSION $patch
                #define NODE_VERSION_IS_LTS 1

                #endif  // SRC_NODE_VERSION_H_
                """.trimIndent(),
            )
        }
    }

    @Test
    fun noMarkerNoHeader_returnsNull() {
        assertNull(NodeLayerVersion.read(layerDir))
    }

    @Test
    fun markerOnly_returnsMarkerVersion() {
        writeMarker("26.14.0")
        assertEquals("26.14.0", NodeLayerVersion.read(layerDir))
    }

    @Test
    fun headerOnly_returnsParsedHeaderVersion() {
        writeHeader(24, 19, 0)
        assertEquals("24.19.0", NodeLayerVersion.read(layerDir))
    }

    @Test
    fun markerWinsOverHeader() {
        // 两者都在位时以 marker 为准（安装时写下的目标版本）。
        writeMarker("26.14.0")
        writeHeader(24, 19, 0)
        assertEquals("26.14.0", NodeLayerVersion.read(layerDir))
    }

    @Test
    fun emptyMarkerFallsBackToHeader() {
        // 空 marker 视为不可判定，继续看版本头。
        writeMarker("")
        writeHeader(24, 23, 0)
        assertEquals("24.23.0", NodeLayerVersion.read(layerDir))
    }

    @Test
    fun blankMarkerWithWhitespaceFallsBackToHeader() {
        writeMarker("   \n")
        writeHeader(26, 14, 0)
        assertEquals("26.14.0", NodeLayerVersion.read(layerDir))
    }

    /**
     * 残层（有 marker、没有 `bin/node`）的版本**不可判定**。
     *
     * 只看 marker 会把「装到一半被打断」的层当成有版本，界面显示一个版本号，
     * 实际 node 根本跑不起来——与 isNodeLayerInstalled 的口径必须一致。
     */
    @Test
    fun incompleteLayerWithMarker_returnsNull() {
        writeMarker("26.14.0")
        File(layerDir, "bin/node").delete()
        assertNull(NodeLayerVersion.read(layerDir))
    }

    /** 残层即便带版本头也不可判定（层本身不可用）。 */
    @Test
    fun incompleteLayerWithHeader_returnsNull() {
        writeHeader(24, 19, 0)
        File(layerDir, "bin/node").delete()
        assertNull(NodeLayerVersion.read(layerDir))
    }

    /** 非法 marker 内容（带 v 前缀 / 非三段 / 混文本）视为不存在，回退版本头。 */
    @Test
    fun invalidMarkerFallsBackToHeader() {
        writeMarker("v26.14.0")
        writeHeader(24, 19, 0)
        assertEquals("24.19.0", NodeLayerVersion.read(layerDir))

        writeMarker("26.14")
        assertEquals("24.19.0", NodeLayerVersion.read(layerDir))

        writeMarker("not-a-version")
        assertEquals("24.19.0", NodeLayerVersion.read(layerDir))

        writeMarker("26.14.0-rc.1")
        assertEquals("24.19.0", NodeLayerVersion.read(layerDir))
    }

    /** 非法 marker 且没有版本头 → 不可判定（不返回半截内容）。 */
    @Test
    fun invalidMarkerWithoutHeader_returnsNull() {
        writeMarker("v26.14.0")
        assertNull(NodeLayerVersion.read(layerDir))
    }

    @Test
    fun headerWithMissingMacro_returnsNull() {
        // 缺任一宏即不可判定：绝不拼半截版本号。
        File(layerDir, NodeLayerVersion.VERSION_HEADER).apply {
            parentFile?.mkdirs()
            writeText(
                """
                #define NODE_MAJOR_VERSION 26
                #define NODE_MINOR_VERSION 14
                """.trimIndent(),
            )
        }
        assertNull(NodeLayerVersion.read(layerDir))
    }

    @Test
    fun headerWithTrailingComment_isParsed() {
        File(layerDir, NodeLayerVersion.VERSION_HEADER).apply {
            parentFile?.mkdirs()
            writeText(
                """
                #define NODE_MAJOR_VERSION 26 /* major */
                #define NODE_MINOR_VERSION 14
                #define NODE_PATCH_VERSION 0
                """.trimIndent(),
            )
        }
        assertEquals("26.14.0", NodeLayerVersion.read(layerDir))
    }

    @Test
    fun headerWithNonNumericValue_returnsNull() {
        File(layerDir, NodeLayerVersion.VERSION_HEADER).apply {
            parentFile?.mkdirs()
            writeText(
                """
                #define NODE_MAJOR_VERSION 26
                #define NODE_MINOR_VERSION x14
                #define NODE_PATCH_VERSION 0
                """.trimIndent(),
            )
        }
        assertNull(NodeLayerVersion.read(layerDir))
    }

    @Test
    fun markerWithSurroundingWhitespace_isTrimmed() {
        writeMarker("  24.23.0\n")
        assertEquals("24.23.0", NodeLayerVersion.read(layerDir))
    }
}
