package com.dshbox.app.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Node 内置版本预设的清单与默认值。
 *
 * 预设是「App 允许安装哪些 node 版本」的唯一出处：node 不随 APK 打包，上游 DSH
 * 抬高 `engines.node` 门槛时只增一条预设，不重打 APK。
 */
class NodePresetsTest {

    @Test
    fun defaultIsTheRecommended26() {
        assertEquals("26.14.0", NodePresets.DEFAULT.version)
        assertEquals(NodePresetTag.RECOMMENDED, NodePresets.DEFAULT.tag)
        assertSame(NodePresets.V26_14_0, NodePresets.DEFAULT)
    }

    @Test
    fun allContainsExactlyTheThreePresets() {
        assertEquals(
            listOf("26.14.0", "24.23.0", "24.19.0"),
            NodePresets.ALL.map { it.version },
        )
    }

    @Test
    fun tagsDistinguishRecommendedCompatibleLegacy() {
        assertEquals(NodePresetTag.RECOMMENDED, NodePresets.V26_14_0.tag)
        assertEquals(NodePresetTag.COMPATIBLE, NodePresets.V24_23_0.tag)
        assertEquals(NodePresetTag.LEGACY, NodePresets.V24_19_0.tag)
    }

    @Test
    fun byVersionFindsEachPreset() {
        assertEquals(NodePresets.V26_14_0, NodePresets.byVersion("26.14.0"))
        assertEquals(NodePresets.V24_23_0, NodePresets.byVersion("24.23.0"))
        assertEquals(NodePresets.V24_19_0, NodePresets.byVersion("24.19.0"))
    }

    @Test
    fun byVersionIgnoresSurroundingWhitespace() {
        assertEquals(NodePresets.V24_23_0, NodePresets.byVersion("  24.23.0\n"))
    }

    @Test
    fun byVersionReturnsNullForUnknownOrBlank() {
        // 不在内置清单内的版本（离线包自带的其它版本）不是预设。
        assertNull(NodePresets.byVersion("22.11.0"))
        assertNull(NodePresets.byVersion("26.14.1"))
        assertNull(NodePresets.byVersion(null))
        assertNull(NodePresets.byVersion(""))
        assertNull(NodePresets.byVersion("   "))
    }

    @Test
    fun exactlyOneRecommendedPreset() {
        assertEquals(1, NodePresets.ALL.count { it.tag == NodePresetTag.RECOMMENDED })
        assertTrue(NodePresets.ALL.all { it.version.matches(Regex("\\d+\\.\\d+\\.\\d+")) })
    }
}
