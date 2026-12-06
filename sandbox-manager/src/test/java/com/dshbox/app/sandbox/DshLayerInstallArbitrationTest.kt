package com.dshbox.app.sandbox

import com.dshbox.app.common.AppResult
import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream

/**
 * DSH 层安装的版本仲裁：只有**现役层真正完整**时，"已是同版本/更新版本"才允许跳过。
 *
 * 覆盖场景：严格检测带来的连带风险——安装中断留下残层，只有
 * `.dshbox/version`、没有 `node_modules/@deepseek-ai/dsh/lib/bin.js`。
 * 若仲裁只看版本记录，同版本 bundle 会被判为"已是最新"而跳过安装，
 * 残层永远修不好，startDsh 一直报 DSH_LAYER_MISSING。
 */
class DshLayerInstallArbitrationTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var runtimeDir: File
    private lateinit var layer: DshLayer

    @Before
    fun setUp() {
        runtimeDir = File(tmp.root, "runtime")
        layer = DshLayer(runtimeDir, BundleManager(SandboxConfig(appFilesDir = tmp.root)))
    }

    /** 造一个 DSH 层包（tar）：入口文件 + package.json。 */
    private fun buildBundle(version: String): File {
        val bundle = File(tmp.root, "dsh-$version.tar")
        FileOutputStream(bundle).use { fos ->
            TarArchiveOutputStream(fos).use { tar ->
                val entries = mapOf(
                    DshLayer.DSHPK_GUEST_PATH to "// bin $version\n",
                    "node_modules/@deepseek-ai/dsh/package.json" to "{\"name\":\"dsh\",\"version\":\"$version\"}\n",
                )
                for ((path, content) in entries) {
                    val entry = TarArchiveEntry(path)
                    val bytes = content.toByteArray()
                    entry.size = bytes.size.toLong()
                    tar.putArchiveEntry(entry)
                    tar.write(bytes)
                    tar.closeArchiveEntry()
                }
            }
        }
        return bundle
    }

    /** 残层：只有版本记录，没有入口文件。 */
    private fun makeIncompleteLayer(version: String) {
        File(layer.dshDir(), DshLayer.VERSION_FILE).apply {
            parentFile?.mkdirs()
            writeText(version)
        }
    }

    /** 完整层：入口文件 + 版本记录。 */
    private fun makeCompleteLayer(version: String) {
        File(layer.dshDir(), DshLayer.DSHPK_GUEST_PATH).apply {
            parentFile?.mkdirs()
            writeText("// bin $version\n")
        }
        File(layer.dshDir(), DshLayer.VERSION_FILE).apply {
            parentFile?.mkdirs()
            writeText(version)
        }
    }

    @Test
    fun incompleteLayerWithSameVersion_isReinstalled() = runBlocking {
        makeIncompleteLayer("0.2.2-rc.2")
        assertFalse("precondition: layer must be incomplete", layer.isInstalled())

        val result = layer.installFromBundle(buildBundle("0.2.2-rc.2"), null, "0.2.2-rc.2")
        assertTrue("install failed: $result", result is AppResult.Success)
        val outcome = (result as AppResult.Success).value
        assertTrue("incomplete layer must be replaced", outcome.changed)
        assertTrue("bin.js must be restored", File(layer.dshDir(), DshLayer.DSHPK_GUEST_PATH).isFile)
        assertTrue("layer must now be complete", layer.isInstalled())
        assertEquals("0.2.2-rc.2", outcome.version)
    }

    @Test
    fun incompleteLayerWithNewerBundle_isReinstalled() = runBlocking {
        makeIncompleteLayer("0.2.2-rc.2")

        val result = layer.installFromBundle(buildBundle("0.2.3-rc.1"), null, "0.2.3-rc.1")
        assertTrue(result is AppResult.Success)
        assertTrue((result as AppResult.Success).value.changed)
        assertTrue(File(layer.dshDir(), DshLayer.DSHPK_GUEST_PATH).isFile)
    }

    @Test
    fun completeLayerWithSameVersion_isSkipped() = runBlocking {
        makeCompleteLayer("0.2.2-rc.2")

        val result = layer.installFromBundle(buildBundle("0.2.2-rc.2"), null, "0.2.2-rc.2")
        assertTrue(result is AppResult.Success)
        val outcome = (result as AppResult.Success).value
        assertFalse("complete layer of the same version must be kept", outcome.changed)
        assertEquals("0.2.2-rc.2", outcome.version)
    }

    @Test
    fun completeLayerWithOlderBundle_isKeptWithoutDowngrade() = runBlocking {
        // installed-newer wins：已装 0.2.3-rc.1，来的是 0.2.2-rc.2 → 保留现役层。
        makeCompleteLayer("0.2.3-rc.1")

        val result = layer.installFromBundle(buildBundle("0.2.2-rc.2"), null, "0.2.2-rc.2")
        assertTrue(result is AppResult.Success)
        val outcome = (result as AppResult.Success).value
        assertFalse(outcome.changed)
        assertEquals("0.2.3-rc.1", outcome.version)
        assertEquals("// bin 0.2.3-rc.1\n", File(layer.dshDir(), DshLayer.DSHPK_GUEST_PATH).readText())
    }
}
