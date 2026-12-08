package com.dshbox.app.sandbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.Paths

/**
 * 保留软链的整树复制（换层 rename 失败时的兜底）。
 *
 * 关键回归点：base 层里 766 条 `etc/ssl/certs` 下的绝对软链（指向 /usr/share/...）在
 * 宿主上全部悬空。Kotlin 的 `File.copyRecursively` 会因悬空软链抛
 * `NoSuchFileException("The source file doesn't exist.")`。本复制器必须原样重建
 * 软链，不跟随、不判目标存在。
 */
class RuntimeLayerCopierTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /** 能否创建悬空软链（Windows 无开发者模式时会失败，测试跳过而不是误报）。 */
    private fun danglingSymlinkSupported(dir: File): Boolean = runCatching {
        val link = File(dir, "probe-dangling")
        Files.createSymbolicLink(link.toPath(), Paths.get("/definitely/not/here"))
        Files.deleteIfExists(link.toPath())
        true
    }.getOrDefault(false)

    @Test
    fun copiesDanglingAbsoluteSymlinkVerbatim() {
        val root = tmp.newFolder("copier")
        val src = File(root, "src")
        val certs = File(src, "etc/ssl/certs").apply { mkdirs() }
        Assume.assumeTrue("dangling symlinks unsupported on this platform", danglingSymlinkSupported(root))

        // 绝对目标必须在**任何宿主**上都不存在，否则“悬空”前提不成立：
        // 真实的证书路径在装有 ca-certificates 的 Linux 上存在，会让悬空断言失效。
        val absoluteTarget = "/nonexistent-dshbox-import-check/ACCVRAIZ1.pem"
        val link = File(certs, "ACCVRAIZ1.pem")
        Files.createSymbolicLink(link.toPath(), Paths.get(absoluteTarget))

        val dest = File(root, "dest")
        val stats = RuntimeLayerCopier.copyPreservingLinks(src, dest)

        assertEquals(1, stats.links)
        assertEquals(0, stats.files)
        val copied = File(dest, "etc/ssl/certs/ACCVRAIZ1.pem")
        assertTrue(Files.isSymbolicLink(copied.toPath()))
        assertEquals(absoluteTarget, Files.readSymbolicLink(copied.toPath()).toString())
        // 复制后仍悬空（宿主上）：复制不跟随、不判存在，悬空软链不导致异常。
        assertFalse(copied.exists())
    }

    @Test
    fun copiesRegularFilesAndRelativeDirLink() {
        val root = tmp.newFolder("copier2")
        val src = File(root, "src")
        File(src, "usr/bin").mkdirs()
        File(src, "usr/bin/hello").writeText("hello\n")
        File(src, "etc/motd").apply { parentFile.mkdirs() }.writeText("welcome\n")
        Assume.assumeTrue("symlinks unsupported on this platform", danglingSymlinkSupported(root))
        Files.createSymbolicLink(File(src, "bin").toPath(), Paths.get("usr/bin"))

        val dest = File(root, "dest")
        val stats = RuntimeLayerCopier.copyPreservingLinks(src, dest)

        assertEquals(2, stats.files)
        assertEquals(1, stats.links)
        assertEquals("hello\n", File(dest, "usr/bin/hello").readText())
        assertEquals("welcome\n", File(dest, "etc/motd").readText())
        assertTrue(Files.isSymbolicLink(File(dest, "bin").toPath()))
        assertEquals("usr/bin", Files.readSymbolicLink(File(dest, "bin").toPath()).toString())
        assertTrue(File(dest, "bin/hello").isFile) // 相对链接在目标树内可解析
    }
}
