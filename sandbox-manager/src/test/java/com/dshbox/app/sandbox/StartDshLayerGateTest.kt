package com.dshbox.app.sandbox

import com.dshbox.app.common.AppResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * startDsh 的前置闸门：node 层缺失 → DSH 层缺失 → 才允许真的起进程。
 *
 * 闸门顺序有讲究：node 层是 DSH 的运行时依赖，DSH 层是 Agent 本体；两者都缺时
 * 先说 node（更底层），都齐了才放行。DSH 缺失必须**提前**拦下并给明确错误码，
 * 不能把错误拖到 proot 内部（"找不到 /opt/dshapp/runtime/…/bin.js"）才暴露。
 */
class StartDshLayerGateTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var files: File
    private lateinit var manager: DefaultSandboxManager

    @Before
    fun setUp() {
        files = tmp.newFolder("app-files")
        manager = DefaultSandboxManager(SandboxConfig(appFilesDir = files))
        manager.setSandboxStateForTest(SandboxState.RUNNING)
    }

    private fun runtimeCurrent(): File = File(files, "runtime/runtime-current")

    private fun installNodeLayer() {
        File(runtimeCurrent(), "node/bin").apply {
            mkdirs()
            File(this, "node").writeText("#!/bin/sh\n")
        }
    }

    private fun installDshLayer() {
        File(runtimeCurrent(), "dsh/${DshLayer.DSHPK_GUEST_PATH}").apply {
            parentFile?.mkdirs()
            writeText("// dsh entry\n")
        }
    }

    @Test
    fun nodeLayerMissing_isRejectedWithNodeCode() = runBlocking {
        val result = manager.startDsh()
        assertTrue(result is AppResult.Failure)
        assertEquals("NODE_LAYER_MISSING", (result as AppResult.Failure).error.code)
    }

    @Test
    fun dshLayerMissing_isRejectedWithDshCode() = runBlocking {
        // node 层在位、DSH 层不在：拦在 DSH 闸门上（不是 node 闸）。
        installNodeLayer()
        val result = manager.startDsh()
        assertTrue(result is AppResult.Failure)
        assertEquals("DSH_LAYER_MISSING", (result as AppResult.Failure).error.code)
    }

    @Test
    fun dshLayerWithVersionRecordOnly_isStillRejected() = runBlocking {
        // 残缺层（有版本记录、无入口文件）：严格检测必须判为未安装。
        installNodeLayer()
        File(runtimeCurrent(), "dsh/.dshbox").apply {
            mkdirs()
            File(this, "version").writeText("0.2.2-rc.2")
        }
        val result = manager.startDsh()
        assertTrue(result is AppResult.Failure)
        assertEquals("DSH_LAYER_MISSING", (result as AppResult.Failure).error.code)
    }

    @Test
    fun dshLayerInstalled_passesTheGate() = runBlocking {
        // 两层齐备：闸门放行（后续失败必然来自 proot 启动本身，而非层缺失）。
        installNodeLayer()
        installDshLayer()
        val result = manager.startDsh()
        assertTrue(result is AppResult.Failure)
        val code = (result as AppResult.Failure).error.code
        assertTrue("unexpected error code: $code", code != "NODE_LAYER_MISSING" && code != "DSH_LAYER_MISSING")
    }

    @Test
    fun sandboxNotRunning_isRejectedBeforeLayerGates() = runBlocking {
        manager.setSandboxStateForTest(SandboxState.STOPPED)
        val result = manager.startDsh()
        assertTrue(result is AppResult.Failure)
        assertEquals("SANDBOX_NOT_RUNNING", (result as AppResult.Failure).error.code)
    }

    @Test
    fun dshLayerInstalled_detectionApiTracksLayerFiles() {
        assertTrue(!manager.isDshLayerInstalled())
        installDshLayer()
        assertTrue(manager.isDshLayerInstalled())
    }
}
