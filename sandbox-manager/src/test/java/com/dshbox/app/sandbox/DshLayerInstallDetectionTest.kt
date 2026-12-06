package com.dshbox.app.sandbox

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * DSH 层安装检测的严格真值表。
 *
 * 判定**只认实际入口文件** `node_modules/@deepseek-ai/dsh/lib/bin.js`：
 * `.dshbox/version` 只是版本记录，安装中断/半成品会留下"有记录、无入口"的
 * 残缺层——若按「bin || version」判定，那种层会被算成已安装，于是首页不显示
 * 未安装兜底、startDsh 才在 proot 内部报难懂错误。
 */
class DshLayerInstallDetectionTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var runtimeDir: File
    private lateinit var layer: DshLayer

    @Before
    fun setUp() {
        runtimeDir = File(tmp.root, "runtime")
        layer = DshLayer(runtimeDir, BundleManager(SandboxConfig(appFilesDir = tmp.root)))
    }

    private fun writeBin(dir: File) {
        File(dir, DshLayer.DSHPK_GUEST_PATH).apply {
            parentFile?.mkdirs()
            writeText("// dsh entry\n")
        }
    }

    private fun writeVersion(dir: File, version: String) {
        File(dir, DshLayer.VERSION_FILE).apply {
            parentFile?.mkdirs()
            writeText(version)
        }
    }

    @Test
    fun noLayerAtAll_isNotInstalled() {
        assertFalse(layer.isInstalled())
    }

    @Test
    fun binOnly_isInstalled() {
        writeBin(layer.dshDir())
        assertTrue(layer.isInstalled())
    }

    @Test
    fun versionOnly_isNotInstalled() {
        // 只有版本记录、没有入口文件 = 残缺层：不得判为已安装。
        writeVersion(layer.dshDir(), "0.2.2-rc.2")
        assertFalse(layer.isInstalled())
    }

    @Test
    fun binAndVersion_isInstalled() {
        writeBin(layer.dshDir())
        writeVersion(layer.dshDir(), "0.2.2-rc.2")
        assertTrue(layer.isInstalled())
    }

    @Test
    fun binInPreviousOnly_isNotInstalled() {
        // previous/ 里的副本不算现役层。
        writeBin(layer.previousDshDir())
        assertFalse(layer.isInstalled())
    }

    @Test
    fun versionRecordSurvivesButDetectionStaysStrict() {
        // 版本记录仍按既有口径可读（dshVersion 行为不变），但安装检测严格。
        writeVersion(layer.dshDir(), "0.2.2-rc.2")
        assertTrue(layer.installedVersion() == "0.2.2-rc.2")
        assertFalse(layer.isInstalled())
    }
}
