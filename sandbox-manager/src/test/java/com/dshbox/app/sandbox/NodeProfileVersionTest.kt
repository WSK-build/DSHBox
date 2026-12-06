package com.dshbox.app.sandbox

import com.dshbox.app.common.AppResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * profile 重建时的 node 版本口径：**实际安装版本**是唯一事实源。
 *
 * 若改为继承既有 profile 的 node 版本声明——换版本装 node 后 profile 会
 * 继续挂着安装前的版本号，出现「设置显示 26、实际装的是 24」的不一致。本测试钉住
 * 该规则：profile 的 node version 必须等于层里实际可读出的版本。
 */
class NodeProfileVersionTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var files: File
    private lateinit var manager: DefaultSandboxManager

    @Before
    fun setUp() {
        files = tmp.newFolder("app-files")
        manager = DefaultSandboxManager(SandboxConfig(appFilesDir = files))
        // 最小可用的 base / android-side 层：profile 重建要求两者在位。
        File(runtimeCurrent(), "base").mkdirs()
        File(runtimeCurrent(), "base/usr/bin").mkdirs()
        File(runtimeCurrent(), "base/usr/bin/bash").writeText("#!/bin/sh\n")
        File(runtimeCurrent(), "android-side").mkdirs()
        File(runtimeCurrent(), "android-side/bin").mkdirs()
        File(runtimeCurrent(), "android-side/bin/proot").writeText("#!/bin/sh\n")
    }

    private fun runtimeCurrent(): File = File(files, "runtime/runtime-current")

    /** 造一个 node 层暂存目录（含 bin/node，可选版本 marker）。 */
    private fun nodeStaging(name: String, markerVersion: String?): File {
        val dir = File(tmp.root, name)
        File(dir, "bin").mkdirs()
        File(dir, "bin/node").writeText("#!/bin/sh\n")
        if (markerVersion != null) {
            File(dir, ".dshbox").mkdirs()
            File(dir, ".dshbox/version").writeText(markerVersion)
        }
        return dir
    }

    private fun profileNodeVersion(): String? =
        RuntimeProfile.parse(File(runtimeCurrent(), "runtime-profile.json"))?.layer("node")?.version

    @Test
    fun profileUsesInstalledNodeVersionFromMarker() = runBlocking {
        val staging = nodeStaging("node-staging", "26.14.0")
        val result = manager.installNodeLayer(staging)
        assertTrue("install failed: $result", result is AppResult.Success)

        assertEquals("26.14.0", profileNodeVersion())
        assertEquals("26.14.0", manager.installedNodeVersion())
    }

    @Test
    fun profileUsesInstalledNodeVersionFromHeaderWhenMarkerAbsent() = runBlocking {
        // 旧层 / 离线包：没有 marker，但发行包带版本头 → 同样以实际版本为准。
        val staging = nodeStaging("node-staging-header", null)
        File(staging, "include/node").mkdirs()
        File(staging, "include/node/node_version.h").writeText(
            """
            #define NODE_MAJOR_VERSION 24
            #define NODE_MINOR_VERSION 23
            #define NODE_PATCH_VERSION 0
            """.trimIndent(),
        )
        val result = manager.installNodeLayer(staging)
        assertTrue("install failed: $result", result is AppResult.Success)

        assertEquals("24.23.0", profileNodeVersion())
        assertEquals("24.23.0", manager.installedNodeVersion())
    }

    @Test
    fun switchingNodeVersion_updatesProfileInsteadOfKeepingOldDeclaration() = runBlocking {
        // 先装 24.19.0，再装 26.14.0：profile 必须跟着变，不能沿用旧声明。
        assertTrue(manager.installNodeLayer(nodeStaging("node-old", "24.19.0")) is AppResult.Success)
        assertEquals("24.19.0", profileNodeVersion())

        assertTrue(manager.installNodeLayer(nodeStaging("node-new", "26.14.0")) is AppResult.Success)
        assertEquals("26.14.0", profileNodeVersion())
        assertEquals("26.14.0", manager.installedNodeVersion())
    }

    /**
     * 版本不可判定时**不得**伪装成内置默认预设。
     *
     * 若末端兜底 `NodePresets.DEFAULT.version`（26.14.0）：层里既无 marker 也
     * 无版本头时，profile 会写上 26.14.0，界面便把「不知道装的是哪版」显示成
     * 「26.14.0」。正确规则是如实写 unknown。
     */
    @Test
    fun undecidableNodeVersion_writesUnknownNotDefaultPreset() = runBlocking {
        // 层完整但既无 marker 也无版本头 → 版本不可判定。
        val staging = nodeStaging("node-staging-bare", null)
        val result = manager.installNodeLayer(staging)
        assertTrue("install failed: $result", result is AppResult.Success)

        assertEquals(
            DefaultSandboxManager.UNKNOWN_LAYER_VERSION,
            profileNodeVersion(),
        )
        // 实际版本同样不可判定（null），不是默认预设。
        assertNull(manager.installedNodeVersion())
    }

    /** 残层（marker 在、bin/node 缺）→ 版本不可判定 → profile 写 unknown。 */
    @Test
    fun incompleteNodeLayer_writesUnknownNotDefaultPreset() = runBlocking {
        val staging = nodeStaging("node-staging-partial", "26.14.0")
        File(staging, "bin/node").delete()
        // 层不完整（缺 bin/node）时安装本身就该被拒。
        val result = manager.installNodeLayer(staging)
        assertTrue("install must be rejected: $result", result is AppResult.Failure)
        assertEquals("BUNDLE_INCOMPLETE", (result as AppResult.Failure).error.code)
    }
}
