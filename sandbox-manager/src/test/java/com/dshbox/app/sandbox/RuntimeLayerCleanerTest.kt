package com.dshbox.app.sandbox

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

/**
 * 旧层/残留删除：guest 在 PRoot 里以 "root" 创建、实际以 App uid 落盘的 000/0500
 * 目录（如层内临时目录下的检查残留）必须先补回 owner 权限再删，
 * 否则 `deleteRecursively` 会把非空目录当文件删、留下删不掉的子树。
 *
 * POSIX 权限在 Windows 上不可用，测试跳过（Ubuntu CI 会实跑）。
 */
class RuntimeLayerCleanerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun posixSupported(dir: File): Boolean = runCatching {
        val probe = File(dir, "probe").apply { writeText("x") }
        Files.setPosixFilePermissions(probe.toPath(), Files.getPosixFilePermissions(probe.toPath()))
        true
    }.getOrDefault(false)

    @Test
    fun deletesTreeWithUnreadableDirectory() {
        val root = tmp.newFolder("cleaner")
        Assume.assumeTrue("POSIX permissions unsupported on this platform", posixSupported(root))

        val layer = File(root, "base")
        val locked = File(layer, "tmp/dsi-inspect").apply { mkdirs() }
        File(locked, "payload.txt").writeText("x")
        // 模拟 guest 留下的不可读/不可进目录。
        Files.setPosixFilePermissions(locked.toPath(), emptySet())

        val outcome = RuntimeLayerCleaner.delete(layer)

        assertTrue("expected the locked subtree to be removed", outcome.deleted)
        assertFalse(layer.exists())
    }

    @Test
    fun missingDirectoryCountsAsDeleted() {
        val root = tmp.newFolder("cleaner-missing")
        val outcome = RuntimeLayerCleaner.delete(File(root, "not-there"))
        assertTrue(outcome.deleted)
    }
}
