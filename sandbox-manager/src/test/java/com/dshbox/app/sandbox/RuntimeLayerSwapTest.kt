package com.dshbox.app.sandbox

import com.dshbox.app.common.AppResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 换层（node 层）的 fail-closed 与旧副本保留语义。
 *
 * 覆盖两类真实前提：
 *  - 全新安装时 runtime-current/previous 并不存在——旧实现直接 rename 到不存在
 *    的父目录，失败后静默 `deleteRecursively()` 把旧层删掉；
 *  - 上次失败留下的 previous/node、runtime-current/node 残留必须先清掉，否则
 *    rename 因目标非空失败（ENOTEMPTY），退化到拷贝并命中悬空软链。
 */
class RuntimeLayerSwapTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var files: File

    private fun manager(): DefaultSandboxManager =
        DefaultSandboxManager(SandboxConfig(appFilesDir = files))

    private fun runtimeCurrent(): File = File(files, "runtime/runtime-current")

    private fun seedRuntime() {
        files = tmp.newFolder("app-files")
        File(runtimeCurrent(), "base/bin").mkdirs()
        File(runtimeCurrent(), "base/bin/bash").writeText("#!/bin/sh\n")
        File(runtimeCurrent(), "android-side/bin").mkdirs()
        File(runtimeCurrent(), "android-side/bin/proot").writeText("proot\n")
    }

    private fun stagingNode(name: String): File {
        val dir = tmp.newFolder("node-staging-$name")
        File(dir, "bin").mkdirs()
        File(dir, "bin/node").writeText("#!/bin/sh\necho $name\n")
        File(dir, ".dshbox/env.d").mkdirs()
        File(dir, ".dshbox/env.d/node.sh").writeText("export PATH=/opt/node/bin:\$PATH\n")
        return dir
    }

    @Test
    fun installNodeLayer_createsPreviousAndKeepsOldBody() = runBlocking {
        seedRuntime()
        val oldNode = File(runtimeCurrent(), "node")
        File(oldNode, "bin").mkdirs()
        File(oldNode, "bin/node").writeText("#!/bin/sh\necho old\n")
        // 全新安装形态：previous 目录尚不存在。
        assertFalse(File(runtimeCurrent(), "previous").exists())

        val result = manager().installNodeLayer(stagingNode("new"))

        assertTrue(result is AppResult.Success)
        assertEquals("#!/bin/sh\necho new\n", File(runtimeCurrent(), "node/bin/node").readText())
        // previous 由本次调用创建，旧 node 完整保留（而不是 rename 失败后被删掉）。
        assertEquals("#!/bin/sh\necho old\n", File(runtimeCurrent(), "previous/node/bin/node").readText())
        // 诊断日志落盘（诊断与日志页导出用）。
        assertTrue(File(files, "logs/runtime-install.log").isFile)
    }

    @Test
    fun installNodeLayer_clearsStaleResidueBeforeSwap() = runBlocking {
        seedRuntime()
        // 上次失败留下的残留：previous/node 与 runtime-current/node 都有半棵树。
        File(runtimeCurrent(), "previous/node/partial").mkdirs()
        File(runtimeCurrent(), "previous/node/partial/leftover").writeText("stale")
        val oldNode = File(runtimeCurrent(), "node")
        File(oldNode, "bin").mkdirs()
        File(oldNode, "bin/node").writeText("old\n")
        File(oldNode, "residue.txt").writeText("stale")

        val result = manager().installNodeLayer(stagingNode("new"))

        assertTrue(result is AppResult.Success)
        // 旧 previous 残留被清掉，取而代之的是本次搬走的旧 node。
        assertFalse(File(runtimeCurrent(), "previous/node/partial").exists())
        assertEquals("old\n", File(runtimeCurrent(), "previous/node/bin/node").readText())
        // 新层是完整替换，不继承目标位置的残留。
        assertFalse(File(runtimeCurrent(), "node/residue.txt").exists())
        assertEquals("#!/bin/sh\necho new\n", File(runtimeCurrent(), "node/bin/node").readText())
    }
}
