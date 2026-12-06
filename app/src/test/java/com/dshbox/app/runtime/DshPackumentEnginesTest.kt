package com.dshbox.app.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * npm packument 里 `versions[*].engines.node` 的提取。
 *
 * 纯函数：直接喂构造的 packument JSON 文本，验证「有 engines / 无 engines /
 * 多版本 / 坏 JSON / versions 非对象」五种情形。
 */
class DshPackumentEnginesTest {

    @Test
    fun parse_mapsEachVersionToItsEnginesNode() {
        val json = """
        {
          "dist-tags": { "latest": "0.2.3-alpha.3" },
          "versions": {
            "0.2.2-rc.2": { "engines": { "node": ">=24.9.0" } },
            "0.2.3-alpha.2": { "engines": { "node": "^24.22.3 || >=26.13.1" } },
            "0.2.3-alpha.3": { "engines": { "node": "^24.22.3 || >=26.13.1" } }
          }
        }
        """.trimIndent()
        val map = DshPackumentEngines.parseEnginesNodeByVersion(json)
        assertEquals(
            mapOf(
                "0.2.2-rc.2" to ">=24.9.0",
                "0.2.3-alpha.2" to "^24.22.3 || >=26.13.1",
                "0.2.3-alpha.3" to "^24.22.3 || >=26.13.1",
            ),
            map,
        )
    }

    @Test
    fun parse_skipsVersionsWithoutEngines() {
        // 镜像没同步 engines 字段的版本被跳过（缺失 → 兼容判定 UNKNOWN）。
        val json = """
        {
          "versions": {
            "0.2.3-alpha.1": { "engines": { "node": ">=24.9.0" } },
            "0.2.3-alpha.2": { "name": "@deepseek-ai/dsh" }
          }
        }
        """.trimIndent()
        val map = DshPackumentEngines.parseEnginesNodeByVersion(json)
        assertEquals(mapOf("0.2.3-alpha.1" to ">=24.9.0"), map)
    }

    @Test
    fun parse_skipsVersionsWhoseEnginesHasNoNodeField() {
        val json = """
        {
          "versions": {
            "0.2.3-alpha.1": { "engines": { "npm": ">=8" } },
            "0.2.3-alpha.2": { "engines": { "node": "" } }
          }
        }
        """.trimIndent()
        assertTrue(DshPackumentEngines.parseEnginesNodeByVersion(json).isEmpty())
    }

    @Test
    fun parse_returnsEmptyMapForBrokenJson() {
        assertTrue(DshPackumentEngines.parseEnginesNodeByVersion("{ not json").isEmpty())
        assertTrue(DshPackumentEngines.parseEnginesNodeByVersion("").isEmpty())
    }

    @Test
    fun parse_returnsEmptyMapWhenVersionsIsNotAnObject() {
        val json = """
        { "versions": [ "0.2.3-alpha.1" ] }
        """.trimIndent()
        assertTrue(DshPackumentEngines.parseEnginesNodeByVersion(json).isEmpty())
    }

    @Test
    fun parse_returnsEmptyMapWhenVersionsMissing() {
        assertTrue(DshPackumentEngines.parseEnginesNodeByVersion("""{ "name": "x" }""").isEmpty())
    }
}
