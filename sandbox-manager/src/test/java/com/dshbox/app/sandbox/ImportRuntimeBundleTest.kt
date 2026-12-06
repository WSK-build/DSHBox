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
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 离线运行环境包导入（运行环境拆分后的语义）。
 *
 * 新包只含 base + node；android-side 由 App 内置层注入。两种形态都必须落到
 * **三层一致**的运行环境：profile 声明三层、哨兵与声明相符、
 * isRuntimeInstalled() 继续成立。
 *
 * 覆盖：
 *  - 包内无 android-side + App 能提供 → 导入成功，三层齐备；
 *  - 包内无 android-side + App 也提供不了 → 明确失败（不换层、不留半成品）；
 *  - 包内缺 base → 仍失败（必需层语义不变）；
 *  - 包内自带 android-side 的三层包 → 兼容，仍重建 profile 与哨兵。
 */
class ImportRuntimeBundleTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var files: File
    private lateinit var bundleManager: BundleManager
    private var androidSideSource: File? = null

    @Before
    fun setUp() {
        files = tmp.newFolder("app-files")
        bundleManager = BundleManager(SandboxConfig(appFilesDir = files))
    }

    /** 造一个含指定层的运行环境包（zip：层归档 + profile）。 */
    private fun buildBundle(
        dir: File,
        layers: List<String>,
        profile: String,
    ): File {
        val zip = File(dir, "runtime-bundle.zip")
        ZipOutputStream(FileOutputStream(zip)).use { out ->
            for (layer in layers) {
                val archive = buildLayerArchive(dir, layer)
                out.putNextEntry(ZipEntry("$layer.tar"))
                archive.inputStream().use { it.copyTo(out) }
                out.closeEntry()
            }
            out.putNextEntry(ZipEntry(RuntimeBundleLayout.PROFILE_NAME))
            out.write(profile.toByteArray(Charsets.UTF_8))
            out.closeEntry()
        }
        return zip
    }

    /** 造一层归档（tar.gz），内容是该层的最小可用形态。 */
    private fun buildLayerArchive(dir: File, layer: String): File {
        val archive = File(dir, "$layer.tar")
        FileOutputStream(archive).use { fos ->
            TarArchiveOutputStream(fos).use { tar ->
                val entries = when (layer) {
                    "base" -> listOf("usr/bin/bash" to "#!/bin/sh\n", "etc/hostname" to "dshbox\n")
                    // node 层带发行包自带的版本头：离线包的实际版本由它决定
                    //（层内 marker 缺失时读它，见 NodeLayerVersion）。
                    "node" -> listOf(
                        "bin/node" to "#!/bin/sh\n",
                        "include/node/node_version.h" to
                            "#define NODE_MAJOR_VERSION 24\n#define NODE_MINOR_VERSION 19\n" +
                            "#define NODE_PATCH_VERSION 0\n",
                    )
                    "android-side" -> listOf(
                        "bin/proot" to "#!/bin/sh\n# package-android-side\n",
                        ".dshbox/env.d/android-side.sh" to "export LD_LIBRARY_PATH=\"@PROOT_LIB@\"\n",
                    )
                    else -> listOf("placeholder" to "x")
                }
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
        return archive
    }

    /** 一个只声明 base 的最小 profile（导入后会被重建，这里只用于通过包内校验）。 */
    private fun minimalProfile(): String = """
{
  "bundle": { "kind": "runtime", "name": "dshapp-runtime-debian-arm64", "version": "0.1.0", "arch": "arm64", "compression": "zstd", "zstd_level": 19 },
  "layers": [
    { "name": "base", "version": "0.1.0", "compression": "zstd", "sha256": "", "size_bytes": 1, "env_file": ".dshbox/env.d/base.sh", "file": "base.tar", "deps": [] }
  ],
  "assembly": ["base"]
}
""".trimIndent()

    private fun manager(): DefaultSandboxManager = DefaultSandboxManager(
        SandboxConfig(
            appFilesDir = files,
            androidSideProvider = { androidSideSource },
        ),
    )

    private fun runtimeCurrent(): File = File(files, "runtime/runtime-current")

    private fun appAndroidSideLayer(): File {
        val dir = tmp.newFolder("app-android-side")
        File(dir, "bin").mkdirs()
        File(dir, "bin/proot").writeText("#!/bin/sh\n# app-android-side\n")
        File(dir, ".dshbox/env.d").mkdirs()
        File(dir, ".dshbox/env.d/android-side.sh").writeText("export LD_LIBRARY_PATH=\"@PROOT_LIB@\"\n")
        return dir
    }

    @Test
    fun bundleWithoutAndroidSide_isImportedWithAppProvidedLayer() = runBlocking {
        androidSideSource = appAndroidSideLayer()
        val zip = buildBundle(tmp.root, listOf("base", "node"), minimalProfile())

        val result = manager().importRuntimeBundle(zip)
        assertTrue("import failed: $result", result is AppResult.Success)

        val current = runtimeCurrent()
        assertTrue("base layer missing", File(current, "base").isDirectory)
        assertTrue("node layer missing", File(current, "node").isDirectory)
        assertTrue("android-side layer missing", File(current, "android-side").isDirectory)
        // 注入的是 App 那份（内容可辨）。
        assertEquals(
            "#!/bin/sh\n# app-android-side\n",
            File(current, "android-side/bin/proot").readText(),
        )
        // profile 重建为三层。
        val profile = RuntimeProfile.parse(File(current, "runtime-profile.json"))
        assertTrue("profile missing/unparsable", profile != null)
        assertEquals(
            listOf("base", "node", "android-side"),
            profile!!.assembly,
        )
        // 哨兵与 profile 声明一致。
        for (layer in profile.assembly) {
            val sentinel = File(current, "$layer/.dshbox/layer-$layer.sha256")
            assertTrue("sentinel missing for $layer", sentinel.isFile)
            assertEquals(
                profile.layer(layer)!!.sha256,
                sentinel.readText().trim(),
            )
        }
        // 注入后运行环境完整性判断继续成立。
        assertTrue("isRuntimeInstalled() must hold after import", manager().isRuntimeInstalled())
        // profile 的 node 版本 = 包内 node 层的实际版本（发行包版本头）。
        assertEquals("24.19.0", profile.layer("node")?.version)
        assertEquals("24.19.0", manager().installedNodeVersion())
    }

    @Test
    fun bundleWithoutAndroidSide_andNoAppLayer_failsExplicitly() = runBlocking {
        androidSideSource = null
        val zip = buildBundle(tmp.root, listOf("base", "node"), minimalProfile())

        val result = manager().importRuntimeBundle(zip)
        assertTrue(result is AppResult.Failure)
        assertEquals("BUNDLE_NO_ANDROID_SIDE", (result as AppResult.Failure).error.code)
        // 失败不得留下半成品：运行环境本体不被替换。
        assertFalse(File(runtimeCurrent(), "base").exists())
    }

    @Test
    fun bundleMissingBase_stillFails() = runBlocking {
        androidSideSource = appAndroidSideLayer()
        val zip = buildBundle(tmp.root, listOf("node"), minimalProfile())

        val result = manager().importRuntimeBundle(zip)
        assertTrue(result is AppResult.Failure)
        assertEquals("BUNDLE_MISSING_LAYER", (result as AppResult.Failure).error.code)
        assertFalse(File(runtimeCurrent(), "base").exists())
    }

    @Test
    fun bundleMissingNode_stillFails() = runBlocking {
        // node 也是包必须提供的层（只有 android-side 可由 App 补齐）。
        androidSideSource = appAndroidSideLayer()
        val zip = buildBundle(tmp.root, listOf("base"), minimalProfile())

        val result = manager().importRuntimeBundle(zip)
        assertTrue(result is AppResult.Failure)
        assertEquals("BUNDLE_MISSING_LAYER", (result as AppResult.Failure).error.code)
        assertFalse(File(runtimeCurrent(), "base").exists())
    }

    @Test
    fun legacyBundleWithAndroidSide_isStillAccepted() = runBlocking {
        // 自带 android-side 归档的三层包 → 以包内那份为准（不注入 App 那份）。
        androidSideSource = appAndroidSideLayer()
        val zip = buildBundle(tmp.root, listOf("base", "node", "android-side"), minimalProfile())

        val result = manager().importRuntimeBundle(zip)
        assertTrue("import failed: $result", result is AppResult.Success)

        val current = runtimeCurrent()
        assertTrue(File(current, "android-side").isDirectory)
        // 包内自带 android-side 时必须用包内那份，不能被 App 内置层覆盖。
        assertEquals(
            "#!/bin/sh\n# package-android-side\n",
            File(current, "android-side/bin/proot").readText(),
        )
        val profile = RuntimeProfile.parse(File(current, "runtime-profile.json"))
        assertTrue(profile != null)
        assertEquals(listOf("base", "node", "android-side"), profile!!.assembly)
        for (layer in profile.assembly) {
            val sentinel = File(current, "$layer/.dshbox/layer-$layer.sha256")
            assertTrue("sentinel missing for $layer", sentinel.isFile)
            assertEquals(profile.layer(layer)!!.sha256, sentinel.readText().trim())
        }
    }
}
