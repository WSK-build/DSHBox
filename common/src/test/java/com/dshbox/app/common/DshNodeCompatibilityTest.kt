package com.dshbox.app.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * DSH `engines.node` 的读取与兼容判定。
 *
 * 读取全部走**本地文件**（已安装 DSH 层的 package.json），不联网。
 * 取不到 engines / node 字段时返回 null → 判定为 UNKNOWN（未知不锁死）。
 */
class DshNodeCompatibilityTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun pkg(enginesNode: String?): String {
        val engines = if (enginesNode == null) {
            ""
        } else {
            ""","engines": { "node": "$enginesNode" }"""
        }
        return """
        {
          "name": "@deepseek-ai/dsh",
          "version": "0.2.3-alpha.3"$engines
        }
        """.trimIndent()
    }

    // ------------------------------------------------------ package.json 解析

    @Test
    fun parse_readsEnginesNode() {
        assertEquals(
            "^24.22.3 || >=26.13.1",
            DshNodeCompatibility.parseEnginesNode(pkg("^24.22.3 || >=26.13.1")),
        )
    }

    @Test
    fun parse_returnsNullWhenNoEnginesField() {
        assertNull(DshNodeCompatibility.parseEnginesNode(pkg(null)))
    }

    @Test
    fun parse_returnsNullWhenEnginesHasNoNodeField() {
        val text = """
        { "name": "@deepseek-ai/dsh", "engines": { "npm": ">=8" } }
        """.trimIndent()
        assertNull(DshNodeCompatibility.parseEnginesNode(text))
    }

    @Test
    fun parse_returnsNullForBlankNodeValue() {
        val text = """
        { "name": "@deepseek-ai/dsh", "engines": { "node": "   " } }
        """.trimIndent()
        assertNull(DshNodeCompatibility.parseEnginesNode(text))
    }

    @Test
    fun parse_handlesUtf8Bom() {
        // 上游发版清单带 BOM；不剥掉会解析失败。
        val text = "﻿" + pkg(">=24.9.0")
        assertEquals(">=24.9.0", DshNodeCompatibility.parseEnginesNode(text))
    }

    @Test
    fun parse_returnsNullForBrokenJson() {
        assertNull(DshNodeCompatibility.parseEnginesNode("{ not json at all"))
        assertNull(DshNodeCompatibility.parseEnginesNode(""))
        assertNull(DshNodeCompatibility.parseEnginesNode("[]"))
    }

    @Test
    fun parse_returnsNullWhenEnginesIsNotAnObject() {
        val text = """
        { "name": "@deepseek-ai/dsh", "engines": ">=24.9.0" }
        """.trimIndent()
        assertNull(DshNodeCompatibility.parseEnginesNode(text))
    }

    // ---------------------------------------------- 已安装层的本地读取

    @Test
    fun readInstalled_returnsEnginesNodeFromLayer() {
        val layer = tmp.newFolder("dsh")
        writePackageJson(layer, pkg(">=24.9.0"))
        assertEquals(">=24.9.0", DshNodeCompatibility.readInstalledEnginesNode(layer))
    }

    @Test
    fun readInstalled_returnsNullWhenFileMissing() {
        val layer = tmp.newFolder("dsh-empty")
        assertNull(DshNodeCompatibility.readInstalledEnginesNode(layer))
    }

    @Test
    fun readInstalled_returnsNullWhenPackageJsonIsBroken() {
        val layer = tmp.newFolder("dsh-broken")
        writePackageJson(layer, "{ broken")
        assertNull(DshNodeCompatibility.readInstalledEnginesNode(layer))
    }

    private fun writePackageJson(layerDir: File, content: String) {
        File(layerDir, DshEnginesPaths.PACKAGE_JSON).apply {
            parentFile?.mkdirs()
            writeText(content)
        }
    }

    // ------------------------------------------------------------ 兼容判定

    @Test
    fun check_mapsVerdict() {
        assertEquals(
            NodeRangeVerdict.SATISFIED,
            DshNodeCompatibility.check("24.23.0", "^24.22.3 || >=26.13.1"),
        )
        assertEquals(
            NodeRangeVerdict.NOT_SATISFIED,
            DshNodeCompatibility.check("24.19.0", "^24.22.3 || >=26.13.1"),
        )
        assertEquals(
            NodeRangeVerdict.UNKNOWN,
            DshNodeCompatibility.check("24.19.0", null),
        )
    }
}
