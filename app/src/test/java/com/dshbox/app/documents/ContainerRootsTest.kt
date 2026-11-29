package com.dshbox.app.documents

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * 容器文档根的路径桥接（guest `/root` 相对路径 → 宿主 File）纯 JVM 覆盖：
 * 三段合并视图路由、占位段覆盖、全量内容暴露（DSH home 与用户挂载完整可见——
 * 维护者裁定无内容级门禁，保护模型为 MANAGE_DOCUMENTS 系统独占 + 选择器逐次授权）、
 * 段根 rename/delete 拒绝、符号链接容界（越出段宿主根按无此文档，段内良性链接可达）、
 * 越权拒绝、大小写敏感、根目录合并列举与文档 id 编解码。
 */
class ContainerRootsTest {

    private fun tmp(tag: String): File = Files.createTempDirectory(tag).toFile()

    /** 一次测试的三段宿主根：user-data、base rootfs（含 root/ 家目录）、共享区内建目录与用户挂载目录。 */
    private class Fixture {
        val userDataDir: File = Files.createTempDirectory("croots-user-data").toFile()
        val baseRoot: File = Files.createTempDirectory("croots-base").toFile()
        val guestHome: File = File(baseRoot, "root").apply { mkdirs() }
        val shareDir: File = Files.createTempDirectory("croots-share").toFile()
        val userMountDir: File = Files.createTempDirectory("croots-usermount").toFile()
        val mounts: List<Pair<String, File>> = listOf(
            "DSHBox" to shareDir,
            "Docs" to userMountDir,
        )
    }

    private fun fixture() = Fixture()

    private fun physical(f: Fixture, guestPath: String): File? =
        (ContainerRoots.resolve(guestPath, f.userDataDir, f.baseRoot, f.mounts)
            as? ContainerRoots.Target.Physical)?.file

    @Test
    fun `routes the three segments of the merged root view`() {
        val f = fixture()
        // 虚拟根：guest /root 本身是合并视图。
        assertEquals(
            ContainerRoots.Target.RootView,
            ContainerRoots.resolve("", f.userDataDir, f.baseRoot, f.mounts),
        )
        // projects 段 → 活跃实例 user-data（含段自身与深层）。
        assertEquals(f.userDataDir.absolutePath, physical(f, "projects")?.absolutePath)
        assertEquals(
            File(f.userDataDir, "a/b.txt").absolutePath,
            physical(f, "projects/a/b.txt")?.absolutePath,
        )
        // share 段 → 共享区命名空间（段自身）与全部绑定别名宿主目录（内建 + 用户挂载）。
        assertEquals(
            ContainerRoots.Target.ShareView,
            ContainerRoots.resolve("share", f.userDataDir, f.baseRoot, f.mounts),
        )
        assertEquals(f.shareDir.absolutePath, physical(f, "share/DSHBox")?.absolutePath)
        assertEquals(
            File(f.shareDir, "x/y.txt").absolutePath,
            physical(f, "share/DSHBox/x/y.txt")?.absolutePath,
        )
        assertEquals(f.userMountDir.absolutePath, physical(f, "share/Docs")?.absolutePath)
        assertEquals(
            File(f.userMountDir, "x/y.txt").absolutePath,
            physical(f, "share/Docs/x/y.txt")?.absolutePath,
        )
        // rootfs 段 → base rootfs 的 root/ 物理目录（占位段被覆盖，其余直落 rootfs）。
        assertEquals(
            File(f.guestHome, ".npm").absolutePath,
            physical(f, ".npm")?.absolutePath,
        )
        assertEquals(
            File(f.guestHome, "foo/bar").absolutePath,
            physical(f, "foo/bar")?.absolutePath,
        )
    }

    @Test
    fun `dsh home and backups are fully visible`() {
        val f = fixture()
        // 维护者裁定：无内容级门禁——DSH home 全系（.dsh / .dsh-emergency / 备份目录）
        // 与深层任意位置的同名目录，在 provider 面与普通文件同等解析。
        assertEquals(
            File(f.userDataDir, ".dsh/.credentials.yaml").absolutePath,
            physical(f, "projects/.dsh/.credentials.yaml")?.absolutePath,
        )
        assertEquals(
            File(f.userDataDir, ".dsh-emergency/credentials").absolutePath,
            physical(f, "projects/.dsh-emergency/credentials")?.absolutePath,
        )
        assertEquals(
            File(f.userDataDir, ".dsh-backup-20251118/x").absolutePath,
            physical(f, "projects/.dsh-backup-20251118/x")?.absolutePath,
        )
        assertEquals(
            File(f.userDataDir, "someproj/.dsh/secret.txt").absolutePath,
            physical(f, "projects/someproj/.dsh/secret.txt")?.absolutePath,
        )
        assertEquals(
            File(f.guestHome, ".dsh/x").absolutePath,
            physical(f, ".dsh/x")?.absolutePath,
        )
        assertEquals(
            File(f.shareDir, ".dsh/token").absolutePath,
            physical(f, "share/DSHBox/.dsh/token")?.absolutePath,
        )
    }

    @Test
    fun `projects and share overlays never expose the rootfs placeholders directly`() {
        val f = fixture()
        // 占位目录即使真实存在于 rootfs（root/projects、root/share），也必须被段覆盖。
        File(f.guestHome, "projects").mkdirs()
        File(f.guestHome, "share").mkdirs()
        File(File(f.guestHome, "projects"), "stale.txt").writeText("placeholder")
        assertEquals(
            f.userDataDir.absolutePath,
            physical(f, "projects")?.absolutePath,
        )
        assertEquals(
            ContainerRoots.Target.ShareView,
            ContainerRoots.resolve("share", f.userDataDir, f.baseRoot, f.mounts),
        )
    }

    @Test
    fun `user mounts are exposed alongside the built-in alias`() {
        val f = fixture()
        // share 段与 guest PRoot 绑定同口径：内建 DSHBox 与用户全部挂载同等可见可读写。
        assertEquals(listOf("DSHBox", "Docs"), ContainerRoots.shareAliases(f.mounts))
        assertEquals(f.userMountDir.absolutePath, physical(f, "share/Docs")?.absolutePath)
        assertEquals(
            File(f.userMountDir, "x/y.txt").absolutePath,
            physical(f, "share/Docs/x/y.txt")?.absolutePath,
        )
        // rootfs 缺失（未安装运行层）时根目录仍列出宿主侧常驻的两段入口。
        assertEquals(
            listOf("projects", "share"),
            ContainerRoots.mergedRootNames(emptyList()),
        )
    }

    @Test
    fun `missing share alias resolves to no document`() {
        val f = fixture()
        // 清单里没有的别名：段自身与其子树一律「无此文档」。
        assertNull(physical(f, "share/missing"))
        assertNull(physical(f, "share/missing/x.txt"))
        // 命名空间段自身不依赖清单——零挂载时仍是可列举的空命名空间。
        assertEquals(
            ContainerRoots.Target.ShareView,
            ContainerRoots.resolve("share", f.userDataDir, f.baseRoot, emptyList()),
        )
    }

    @Test
    fun `duplicate alias takes the last bind`() {
        val f = fixture()
        val other = tmp("croots-share-dup")
        val mounts = listOf("DSHBox" to f.shareDir, "DSHBox" to other)
        val resolved = (ContainerRoots.resolve("share/DSHBox/x", f.userDataDir, f.baseRoot, mounts)
            as? ContainerRoots.Target.Physical)?.file
        // 与共享区落点判定的「最深/最后匹配」同口径，避免清单改写出重名时两处分叉。
        assertEquals(File(other, "x").absolutePath, resolved?.absolutePath)
    }

    @Test
    fun `rejects traversal and escape attempts`() {
        val f = fixture()
        for (path in listOf(
            "..",
            "a/../b",
            "projects/..",
            "share/../projects",
            "share/DSHBox/../../x",
            "a/./b",
            "./projects",
        )) {
            assertNull("expected rejection: $path", ContainerRoots.resolve(path, f.userDataDir, f.baseRoot, f.mounts))
        }
        // 文档 id 携带的始终是相对路径：首斜杠按根相对容错，不构成逃逸。
        assertEquals(
            File(f.guestHome, "etc/motd").absolutePath,
            physical(f, "/etc/motd")?.absolutePath,
        )
    }

    @Test
    fun `segment and alias matching is case sensitive`() {
        val f = fixture()
        // 段名大小写不同即落入 rootfs 段，绝不映射到 user-data。
        assertEquals(
            File(f.guestHome, "Projects/x").absolutePath,
            physical(f, "Projects/x")?.absolutePath,
        )
        // 别名按字面匹配：小写别名不等于清单里的 DSHBox / Docs。
        assertNull(physical(f, "share/dshbox"))
        assertNull(physical(f, "share/dshbox/x"))
    }

    @Test
    fun `segment roots are never renameable or deleteable`() {
        // 四类虚拟/段根：根本身、projects、share、share/<别名>（别名是否命中均按
        // 段根口径——未命中的路径在 provider 侧解析即无此文档）。
        for (path in listOf("", "projects", "share", "share/DSHBox", "share/whatever")) {
            assertTrue("expected segment root: <$path>", ContainerRoots.isSegmentRoot(path))
        }
        // 普通文档不误伤。
        for (path in listOf(
            "projects/a.txt",
            "projects/a/b",
            "share/DSHBox/x",
            "share/DSHBox/x/y",
            "foo",
            "foo/bar",
        )) {
            assertFalse("expected ordinary document: $path", ContainerRoots.isSegmentRoot(path))
        }
    }

    @Test
    fun `canonical containment rejects symlink escapes out of the segment root`() {
        val root = tmp("croots-contain")
        val otherRoot = tmp("croots-contain-out")
        // 判定本体（不依赖符号链接创建权限，任何环境必跑）：含自身、边界不误伤、
        // 越根拒绝。
        assertTrue(ContainerRoots.isCanonicalWithin(root, root))
        assertTrue(ContainerRoots.isCanonicalWithin(File(root, "a/b.txt"), root))
        assertFalse(ContainerRoots.isCanonicalWithin(File(otherRoot, "a"), root))
        assertFalse(
            "…/DSHBox2 must not count as inside …/DSHBox",
            ContainerRoots.isCanonicalWithin(File("${root}2", "a"), root),
        )

        // 符号链接行为面（需要文件系统支持；不支持的环境跳过本段而非误报）。
        // provider 的定义就是「容器 /root」：链接指向容器外（段宿主根之外）是逃逸
        // 不是暴露，按无此文档处理。
        val link = File(root, "link")
        val inner = File(root, "inner").apply { mkdirs() }
        val innerLink = File(root, "inner-link")
        val linksCreated = runCatching {
            Files.createSymbolicLink(link.toPath(), otherRoot.toPath())
            Files.createSymbolicLink(innerLink.toPath(), inner.toPath())
        }.isSuccess
        assumeTrue("symbolic links unavailable on this host", linksCreated)

        val userDataDir = tmp("croots-symlink-ud")
        val baseRoot = tmp("croots-symlink-base")
        File(baseRoot, "root").mkdirs()
        val mounts = emptyList<Pair<String, File>>()
        val escape = File(userDataDir, "escape")
        val outDir = tmp("croots-symlink-out")
        Files.createSymbolicLink(escape.toPath(), outDir.toPath())
        // guest 内 `ln -s 宿主私有路径 projects/escape` 后经 SAF 打开——canonical
        // 解析越出 user-data，按无此文档拒绝。
        assertNull(
            ContainerRoots.resolve("projects/escape/secret.txt", userDataDir, baseRoot, mounts),
        )
        assertNull(ContainerRoots.resolve("projects/escape", userDataDir, baseRoot, mounts))
        // 段宿主根内的良性链接不受影响（段内导航语义保留）。resolve 返回未规范化的
        // 链接路径（打开时由 ParcelFileDescriptor 跟随），断言按 canonical 终点比对。
        val inside = File(userDataDir, "inside-target").apply { mkdirs() }
        val insideLink = File(userDataDir, "inside-link")
        Files.createSymbolicLink(insideLink.toPath(), inside.toPath())
        val resolved = ContainerRoots.resolve("projects/inside-link", userDataDir, baseRoot, mounts)
            as? ContainerRoots.Target.Physical
        assertEquals(
            File(userDataDir, "inside-target").canonicalPath,
            resolved?.file?.canonicalPath,
        )
    }

    @Test
    fun `root listing merges three segments and hides placeholders`() {
        // rootfs root/ 下真实存在的占位段被覆盖：入口只保留 projects + share 各一份；
        // 其余物理子项（含 .dsh 全系）如实列举，无内容级过滤。
        assertEquals(
            listOf(".dsh", ".dsh-backup-x", ".npm", "bashrc", "projects", "share"),
            ContainerRoots.mergedRootNames(
                listOf("projects", "share", ".dsh", ".npm", "bashrc", ".dsh-backup-x"),
            ),
        )
        // 共享区命名空间的可见别名：内建 + 用户全部挂载，去重 + 名称排序。
        assertEquals(
            listOf("DSHBox", "Docs"),
            ContainerRoots.shareAliases(
                listOf("Docs" to tmp("a"), "DSHBox" to tmp("b"), "Docs" to tmp("c")),
            ),
        )
    }

    @Test
    fun `document id round trips and rejects malformed ids`() {
        assertEquals("root:/", ContainerRoots.docIdOf(""))
        assertEquals("", ContainerRoots.guestPathOfDocId("root:/"))
        assertEquals("", ContainerRoots.guestPathOfDocId("root:"))
        assertEquals("root:/projects/a.txt", ContainerRoots.docIdOf("projects/a.txt"))
        assertEquals("projects/a.txt", ContainerRoots.guestPathOfDocId("root:/projects/a.txt"))
        // 容错形态：首尾多斜杠归一为同一文档。
        assertEquals("projects", ContainerRoots.guestPathOfDocId("root:/projects/"))
        for (bad in listOf("other:/x", "root", "root:x", "root:/../x", "root:/projects/..")) {
            assertNull("expected malformed: $bad", ContainerRoots.guestPathOfDocId(bad))
        }
    }

    @Test
    fun `child and parent helpers sanitize names and bound containment`() {
        assertEquals("projects", ContainerRoots.childGuestPath("", "projects"))
        assertEquals("projects/a.txt", ContainerRoots.childGuestPath("projects", "a.txt"))
        // 消毒纪律（既有 sanitizeFileName）：上跳、分隔符、控制字符、空白名一律拒绝。
        assertNull(ContainerRoots.childGuestPath("projects", "../evil"))
        assertNull(ContainerRoots.childGuestPath("projects", "a/b"))
        assertNull(ContainerRoots.childGuestPath("projects", " .. "))
        assertNull(ContainerRoots.childGuestPath("projects", " "))
        assertEquals("projects", ContainerRoots.parentGuestPath("projects/a.txt"))
        assertEquals("", ContainerRoots.parentGuestPath("projects"))
        assertEquals("", ContainerRoots.parentGuestPath(""))
        // 父子判定带分隔符边界：projects2 不是 projects 的子。
        assertTrue(ContainerRoots.isChildGuestPath("projects", "projects/a.txt"))
        assertTrue(ContainerRoots.isChildGuestPath("projects", "projects"))
        assertFalse(ContainerRoots.isChildGuestPath("projects", "projects2/a.txt"))
        assertTrue(ContainerRoots.isChildGuestPath("", "projects"))
        assertTrue(ContainerRoots.isChildGuestPath("share", "share/DSHBox"))
        assertFalse(ContainerRoots.isChildGuestPath("share", "projects"))
    }
}
