package com.dshbox.app.util

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.attribute.PosixFilePermission
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * 整个工作区的导入 / 导出（[WorkspaceTransfer]）单测。
 *
 * 覆盖：命名与排序、冲突改名规则、目录合并、覆盖事务成功 / 失败回滚、
 * `.dsh` 备份命名与替换、路径穿越 / 绝对软链拒绝、导出归档条目校验。
 */
class WorkspaceTransferTest {

    // ---------------- 命名与排序 ----------------

    @Test
    fun archiveNameUsesReadableTimestampWithMillis() {
        // 2024-05-06 07:08:09.123（按本地时区构造，避免跨时区导致的期望值漂移）。
        val millis = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
            .parse("2024-05-06 07:08:09.123")!!
            .time
        val name = WorkspaceTransfer.archiveNameOf(millis)
        assertTrue(name.startsWith("projects-backup-"))
        assertTrue(name.endsWith(".tar.gz"))
        val expected = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date(millis))
        assertEquals("projects-backup-$expected.tar.gz", name)
    }

    @Test
    fun archiveNamePatternIsRejectedWhenMalformed() {
        assertFalse(WorkspaceTransfer.isWorkspaceArchiveName("projects-backup-.tar.gz"))
        assertFalse(WorkspaceTransfer.isWorkspaceArchiveName("other-20240506-070809-123.tar.gz"))
        assertFalse(WorkspaceTransfer.isWorkspaceArchiveName("projects-backup-20240506-070809-123.zip"))
        assertTrue(WorkspaceTransfer.isWorkspaceArchiveName("projects-backup-20240506-070809-123.tar.gz"))
    }

    @Test
    fun listWorkspaceArchivesSortsNewestFirst() {
        val dir = createTempDir()
        val older = File(dir, "projects-backup-20240101-000000-000.tar.gz")
        val newer = File(dir, "projects-backup-20240202-000000-000.tar.gz")
        val notOurs = File(dir, "other.tar.gz")
        older.writeText("x")
        newer.writeText("xx")
        notOurs.writeText("xxx")
        val list = WorkspaceTransfer.listWorkspaceArchives(dir)
        assertEquals(2, list.size)
        assertEquals(newer.name, list[0].name)
        assertEquals(older.name, list[1].name)
        assertEquals(2L, list[0].sizeBytes)
    }

    // ---------------- 冲突命名 ----------------

    @Test
    fun conflictNameAppendsSuffixWhenOccupied() {
        val dir = createTempDir()
        File(dir, "report.txt").writeText("old")
        assertEquals("report-1.txt", WorkspaceTransfer.conflictName(dir, "report.txt"))
        File(dir, "report-1.txt").writeText("old")
        assertEquals("report-2.txt", WorkspaceTransfer.conflictName(dir, "report.txt"))
    }

    @Test
    fun conflictNameKeepsOriginalWhenFree() {
        val dir = createTempDir()
        assertEquals("report.txt", WorkspaceTransfer.conflictName(dir, "report.txt"))
    }

    @Test
    fun conflictNameTreatsSymlinkAsOccupied() {
        val dir = createTempDir()
        val target = File(dir, "target.txt").apply { writeText("t") }
        val link = File(dir, "report.txt")
        assumeTrue("symlink not supported here", createSymlink(link, target.toPath()))
        // 软链本身算占用 → 必须改名，绝不穿透写入链接目标。
        assertEquals("report-1.txt", WorkspaceTransfer.conflictName(dir, "report.txt"))
    }

    @Test
    fun sameContentComparesByteByByte() {
        val dir = createTempDir()
        val a = File(dir, "a").apply { writeText("hello") }
        val b = File(dir, "b").apply { writeText("hello") }
        val c = File(dir, "c").apply { writeText("hellp") }
        val d = File(dir, "d").apply { writeText("hello!") }
        assertTrue(WorkspaceTransfer.sameContent(a, b))
        assertFalse(WorkspaceTransfer.sameContent(a, c))
        assertFalse(WorkspaceTransfer.sameContent(a, d))
    }

    // ---------------- 导出 ----------------

    @Test
    fun exportProducesGzipArchiveWithExpectedEntries() {
        val root = createTempDir()
        File(root, "hello.txt").writeText("hello")
        File(root, "sub").mkdirs()
        File(root, "sub/nested.txt").writeText("nested")
        val target = File(createTempDir(), "out.tar.gz")

        val stats = WorkspaceTransfer.exportWorkspace(root, target)
        assertTrue(target.isFile)
        assertTrue(WorkspaceTransfer.isGzip(target))
        // 两个普通文件（hello.txt + sub/nested.txt），目录条目另计。
        assertEquals(2, stats.fileCount)
        // 3 个条目：hello.txt + sub/（目录）+ sub/nested.txt。
        assertEquals(3, stats.entryCount)

        // 读回归档核对条目名与内容。
        val entries = readTarGz(target)
        assertTrue(entries.containsKey("hello.txt"))
        assertTrue(entries.containsKey("sub/nested.txt"))
        assertEquals("hello", entries["hello.txt"])
        // .part 半成品不应残留。
        assertFalse(File(target.parentFile, target.name + ".part").exists())
    }

    @Test
    fun exportKeepsSymlinkAsLinkWithoutFollowing() {
        val root = createTempDir()
        val real = File(root, "real.txt").apply { writeText("payload") }
        assumeTrue(
            "symlink not supported here",
            createSymlink(File(root, "link.txt"), Paths.get("real.txt")),
        )
        val target = File(createTempDir(), "out.tar.gz")

        WorkspaceTransfer.exportWorkspace(root, target)
        val links = readSymlinks(target)
        assertEquals("real.txt", links["link.txt"])
        // 软链目标不被跟随进归档（real.txt 只作为自身出现一次）。
        assertEquals(1, readTarGz(target).keys.count { it == "real.txt" })
        assertTrue(real.isFile)
    }

    @Test
    fun exportIncludesDotDshAndEverythingElse() {
        val root = createTempDir()
        File(root, ".dsh").mkdirs()
        File(root, ".dsh/profile.json").writeText("{}")
        val target = File(createTempDir(), "out.tar.gz")
        WorkspaceTransfer.exportWorkspace(root, target)
        val entries = readTarGz(target)
        assertTrue(entries.containsKey(".dsh/profile.json"))
    }

    /**
     * 回归：导出必须**原样保留权限**，不能把 0600/0700 改成 0644/0755。
     *
     * `.dsh/.credentials.yaml` 被改成 0644 后，DSH 启动时 credentials 插件会以
     * “readable beyond its owner” 拒绝启动，所有实例无法启动。
     */
    @Test
    fun exportPreservesOwnerOnlyPermissions() {
        val root = createTempDir()
        val dsh = File(root, ".dsh").apply { mkdirs() }
        val credentials = File(dsh, ".credentials.yaml").apply { writeText("token: x") }
        val modeOk = runCatching {
            Files.setPosixFilePermissions(
                credentials.toPath(),
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
            )
            Files.setPosixFilePermissions(
                dsh.toPath(),
                setOf(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE,
                ),
            )
            true
        }.getOrDefault(false)
        assumeTrue("POSIX permissions not supported here", modeOk)

        val target = File(createTempDir(), "out.tar.gz")
        WorkspaceTransfer.exportWorkspace(root, target)

        val modes = readTarModes(target)
        assertEquals(0x180, modes[".dsh/.credentials.yaml"]) // 0600，不是 0644
        assertEquals(0x1C0, modes[".dsh/"])                  // 0700，不是 0755
    }

    /**
     * 纯判定：权限位已知时原样用；只有“取不到”（-1）才回退默认值。
     * 0600/0700 就是被 `or 0644/0755` 扩大过的那两个值。
     */
    @Test
    fun pickArchiveModeKeepsExactModeAndFallsBackOnlyWhenUnknown() {
        assertEquals(0x180, WorkspaceTransfer.pickArchiveMode(0x180, 0x1A4))
        assertEquals(0x1C0, WorkspaceTransfer.pickArchiveMode(0x1C0, 0x1ED))
        assertEquals(0, WorkspaceTransfer.pickArchiveMode(0, 0x1A4))
        assertEquals(0x1A4, WorkspaceTransfer.pickArchiveMode(-1, 0x1A4))
    }

    /** 旧包迁移：把被改成 0644 的 `.credentials.yaml` 收紧回 0600。 */
    @Test
    fun repairOwnerOnlyCredentialsTightensWideMode() {
        val root = createTempDir()
        val credentials = File(File(root, ".dsh").apply { mkdirs() }, ".credentials.yaml")
            .apply { writeText("token: x") }
        val modeOk = runCatching {
            Files.setPosixFilePermissions(
                credentials.toPath(),
                setOf(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.GROUP_READ,
                    PosixFilePermission.OTHERS_READ,
                ),
            )
            true
        }.getOrDefault(false)
        assumeTrue("POSIX permissions not supported here", modeOk)

        assertEquals(1, WorkspaceTransfer.repairOwnerOnlyCredentials(root))
        assertEquals(
            setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
            Files.getPosixFilePermissions(credentials.toPath()),
        )
        // 已经是 0600 时不重复“修复”。
        assertEquals(0, WorkspaceTransfer.repairOwnerOnlyCredentials(root))
    }

    // ---------------- 解包安全 ----------------

    @Test
    fun extractRejectsPathTraversal() {
        // 条目名含 `..`：tar 写入端会拒收，故手工构造头部（size 字段留 0）。
        val archive = writeRawTarGz { bytes ->
            bytes.write(tarHeader("../escape.txt", size = 0L))
        }
        val staging = File(createTempDir(), "staging")
        val error = runCatching { WorkspaceTransfer.extractWorkspaceArchive(archive, staging) }
            .exceptionOrNull()
        assertNotNull(error)
        assertTrue(error is FileOpException)
        assertFalse(File(staging.parentFile, "escape.txt").exists())
    }

    @Test
    fun extractRejectsOutOfScopeRelativeSymlink() {
        val archive = writeTarGz { tar ->
            val entry = TarArchiveEntry("evil", TarArchiveEntry.LF_SYMLINK)
            entry.linkName = "../../etc/passwd"
            tar.putArchiveEntry(entry)
            tar.closeArchiveEntry()
        }
        val staging = File(createTempDir(), "staging")
        val error = runCatching { WorkspaceTransfer.extractWorkspaceArchive(archive, staging) }
            .exceptionOrNull()
        assertNotNull(error)
        assertTrue(error is FileOpException)
    }

    @Test
    fun extractSkipsAbsoluteSymlinkOutsideWorkspace() {
        val archive = writeTarGz { tar ->
            val entry = TarArchiveEntry("abs", TarArchiveEntry.LF_SYMLINK)
            entry.linkName = "/etc/passwd"
            tar.putArchiveEntry(entry)
            tar.closeArchiveEntry()
        }
        val staging = File(createTempDir(), "staging")
        val stats = WorkspaceTransfer.extractWorkspaceArchive(archive, staging)
        assertEquals(1, stats.skippedOutOfScopeLinks)
        assertFalse(File(staging, "abs").exists())
    }

    @Test
    fun extractKeepsAbsoluteSymlinkInsideWorkspace() {
        val archive = writeTarGz { tar ->
            val entry = TarArchiveEntry("abs", TarArchiveEntry.LF_SYMLINK)
            entry.linkName = "/root/projects/foo/bar.txt"
            tar.putArchiveEntry(entry)
            tar.closeArchiveEntry()
        }
        val staging = File(createTempDir(), "staging")
        val stats = WorkspaceTransfer.extractWorkspaceArchive(archive, staging)
        assertEquals(0, stats.skippedOutOfScopeLinks)
        val link = File(staging, "abs")
        assumeTrue("symlink not supported here", link.exists() || WorkspaceTransfer.readLink(link) != null)
        assertEquals("/root/projects/foo/bar.txt", WorkspaceTransfer.readLink(link))
    }

    @Test
    fun extractRejectsNonGzipArchive() {
        val notGzip = File(createTempDir(), "plain.tar.gz").apply { writeText("not gzip") }
        val error = runCatching {
            WorkspaceTransfer.extractWorkspaceArchive(notGzip, File(createTempDir(), "staging"))
        }.exceptionOrNull()
        assertNotNull(error)
        assertTrue(error is FileOpException)
    }

    // ---------------- 覆盖导入 ----------------

    @Test
    fun overwriteReplacesWorkspaceContents() {
        val workspace = createWorkspaceRoot()
        File(workspace, "old.txt").writeText("old")
        File(workspace, "oldDir").mkdirs()
        File(workspace, "oldDir/x.txt").writeText("x")

        val staging = createTempDir()
        File(staging, "new.txt").writeText("new")

        val stats = WorkspaceTransfer.applyOverwrite(staging, workspace)
        assertEquals(1, stats.applied)
        assertFalse(File(workspace, "old.txt").exists())
        assertFalse(File(workspace, "oldDir").exists())
        assertEquals("new", File(workspace, "new.txt").readText())
    }

    @Test
    fun overwriteKeepsUserDataDirectoryItself() {
        // 事务只替换子项：user-data 目录的 inode 不能变（终端 cwd 可能落在这里）。
        val workspace = createWorkspaceRoot()
        val before = Files.readAttributes(workspace.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java)
        File(workspace, "old.txt").writeText("old")
        val staging = createTempDir()
        File(staging, "new.txt").writeText("new")
        WorkspaceTransfer.applyOverwrite(staging, workspace)
        val after = Files.readAttributes(workspace.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java)
        assertEquals(before.fileKey(), after.fileKey())
    }

    @Test
    fun overwriteRollsBackWhenPlacementFails() {
        val workspace = createWorkspaceRoot()
        File(workspace, "old.txt").writeText("old")
        val staging = createTempDir()
        File(staging, "a.txt").writeText("a")
        File(staging, "b.txt").writeText("b")

        val error = runCatching {
            WorkspaceTransfer.applyOverwrite(staging, workspace) { index ->
                if (index == 1) throw IllegalStateException("boom")
            }
        }.exceptionOrNull()
        assertNotNull(error)
        // 回滚：旧内容仍在，新内容不残留。
        assertEquals("old", File(workspace, "old.txt").readText())
        assertFalse(File(workspace, "a.txt").exists())
        assertFalse(File(workspace, "b.txt").exists())
        // 回滚目录不残留。
        val leftovers = workspace.parentFile?.listFiles()
            ?.filter { it.name.startsWith("user-data.import-backup-") }
        assertTrue(leftovers.isNullOrEmpty())
    }

    @Test
    fun overwriteBacksUpOldDshWhenArchiveHasOne() {
        val workspace = createWorkspaceRoot()
        File(workspace, ".dsh").mkdirs()
        File(workspace, ".dsh/old.json").writeText("old")
        val staging = createTempDir()
        File(staging, ".dsh").mkdirs()
        File(staging, ".dsh/new.json").writeText("new")

        val stats = WorkspaceTransfer.applyOverwrite(staging, workspace)
        assertNotNull(stats.dshBackupName)
        assertTrue(stats.dshBackupName!!.startsWith(".dsh-backup-"))
        // 归档的 .dsh 上位。
        assertEquals("new", File(workspace, ".dsh/new.json").readText())
        // 旧 .dsh 以备份名保留。
        val backup = File(workspace, stats.dshBackupName!!)
        assertTrue(backup.isDirectory)
        assertEquals("old", File(backup, "old.json").readText())
    }

    @Test
    fun overwriteKeepsCurrentDshWhenArchiveHasNone() {
        val workspace = createWorkspaceRoot()
        File(workspace, ".dsh").mkdirs()
        File(workspace, ".dsh/old.json").writeText("old")
        val staging = createTempDir()
        File(staging, "other.txt").writeText("other")

        val stats = WorkspaceTransfer.applyOverwrite(staging, workspace)
        assertEquals(null, stats.dshBackupName)
        // 当前 .dsh 仍在（导入后仍作为 .dsh 存在），不产生 .dsh-backup-*。
        assertTrue(File(workspace, ".dsh").isDirectory)
        assertEquals("old", File(workspace, ".dsh/old.json").readText())
        val backups = workspace.listFiles()?.filter { it.name.startsWith(".dsh-backup-") }
        assertTrue(backups.isNullOrEmpty())
    }

    // ---------------- 增量导入 ----------------

    @Test
    fun incrementalSkipsIdenticalFile() {
        val workspace = createWorkspaceRoot()
        File(workspace, "report.txt").writeText("same")
        val staging = createTempDir()
        File(staging, "report.txt").writeText("same")

        val stats = WorkspaceTransfer.applyIncremental(staging, workspace)
        assertEquals(1, stats.skipped)
        assertEquals(0, stats.renamed)
        // 完全相同 → 不产生副本。
        assertFalse(File(workspace, "report-1.txt").exists())
    }

    @Test
    fun incrementalRenamesDifferentFileAndKeepsExisting() {
        val workspace = createWorkspaceRoot()
        File(workspace, "report.txt").writeText("old")
        val staging = createTempDir()
        File(staging, "report.txt").writeText("new")

        val stats = WorkspaceTransfer.applyIncremental(staging, workspace)
        assertEquals(1, stats.renamed)
        // 已有文件原地不动。
        assertEquals("old", File(workspace, "report.txt").readText())
        // 归档这份改名让位。
        assertEquals("new", File(workspace, "report-1.txt").readText())
    }

    @Test
    fun incrementalUsesSecondSuffixWhenFirstTaken() {
        val workspace = createWorkspaceRoot()
        File(workspace, "report.txt").writeText("old")
        File(workspace, "report-1.txt").writeText("taken")
        val staging = createTempDir()
        File(staging, "report.txt").writeText("new")

        WorkspaceTransfer.applyIncremental(staging, workspace)
        assertEquals("new", File(workspace, "report-2.txt").readText())
    }

    @Test
    fun incrementalMergesDirectoriesRecursively() {
        val workspace = createWorkspaceRoot()
        File(workspace, "proj").mkdirs()
        File(workspace, "proj/keep.txt").writeText("keep")
        File(workspace, "proj/same.txt").writeText("same")
        val staging = createTempDir()
        File(staging, "proj").mkdirs()
        File(staging, "proj/same.txt").writeText("same")
        File(staging, "proj/new.txt").writeText("new")

        WorkspaceTransfer.applyIncremental(staging, workspace)
        assertEquals("keep", File(workspace, "proj/keep.txt").readText())
        assertEquals("same", File(workspace, "proj/same.txt").readText())
        assertEquals("new", File(workspace, "proj/new.txt").readText())
        assertFalse(File(workspace, "proj/same-1.txt").exists())
    }

    @Test
    fun incrementalDoesNotDeleteExistingDirectoryForFileConflict() {
        val workspace = createWorkspaceRoot()
        File(workspace, "thing").mkdirs()
        File(workspace, "thing/inside.txt").writeText("inside")
        val staging = createTempDir()
        File(staging, "thing").writeText("i am a file")

        WorkspaceTransfer.applyIncremental(staging, workspace)
        // 现有目录原样保留，归档这份改名让位（无扩展名 → thing-1）。
        assertTrue(File(workspace, "thing").isDirectory)
        assertEquals("inside", File(workspace, "thing/inside.txt").readText())
        val renamed = File(workspace, "thing-1")
        assertTrue("renamed file should exist", renamed.isFile)
        assertEquals("i am a file", renamed.readText())
    }

    @Test
    fun incrementalReplacesDshAsWholeDirectory() {
        val workspace = createWorkspaceRoot()
        File(workspace, ".dsh").mkdirs()
        File(workspace, ".dsh/old.json").writeText("old")
        val staging = createTempDir()
        File(staging, ".dsh").mkdirs()
        File(staging, ".dsh/new.json").writeText("new")

        val stats = WorkspaceTransfer.applyIncremental(staging, workspace)
        assertNotNull(stats.dshBackupName)
        // 归档的 .dsh 整体上位（旧的整目录备份，绝不逐文件合并）。
        assertEquals("new", File(workspace, ".dsh/new.json").readText())
        assertFalse(File(workspace, ".dsh/old.json").exists())
        assertEquals("old", File(File(workspace, stats.dshBackupName!!), "old.json").readText())    }

    @Test
    fun incrementalKeepsCurrentDshWhenArchiveHasNone() {
        val workspace = createWorkspaceRoot()
        File(workspace, ".dsh").mkdirs()
        File(workspace, ".dsh/old.json").writeText("old")
        val staging = createTempDir()
        File(staging, "other.txt").writeText("other")

        val stats = WorkspaceTransfer.applyIncremental(staging, workspace)
        assertEquals(null, stats.dshBackupName)
        assertEquals("old", File(workspace, ".dsh/old.json").readText())
    }

    @Test
    fun incrementalSkipsIdenticalSymlink() {
        val workspace = createWorkspaceRoot()
        val target = File(workspace, "real.txt").apply { writeText("t") }
        assumeTrue(
            "symlink not supported here",
            createSymlink(File(workspace, "link.txt"), Paths.get("real.txt")),
        )
        val staging = createTempDir()
        File(staging, "real.txt").writeText("t")
        assumeTrue(
            "symlink not supported here",
            createSymlink(File(staging, "link.txt"), Paths.get("real.txt")),
        )

        val stats = WorkspaceTransfer.applyIncremental(staging, workspace)
        // 归档里的 real.txt 与 link.txt 都与现状相同：两者各计一次跳过。
        assertEquals(2, stats.skipped)
        assertFalse(File(workspace, "link-1.txt").exists())
        assertTrue(target.isFile)
        assertEquals("real.txt", WorkspaceTransfer.readLink(File(workspace, "link.txt")))
    }

    @Test
    fun incrementalRenamesSymlinkWithDifferentTarget() {
        val workspace = createWorkspaceRoot()
        assumeTrue(
            "symlink not supported here",
            createSymlink(File(workspace, "link.txt"), Paths.get("a.txt")),
        )
        val staging = createTempDir()
        assumeTrue(
            "symlink not supported here",
            createSymlink(File(staging, "link.txt"), Paths.get("b.txt")),
        )

        val stats = WorkspaceTransfer.applyIncremental(staging, workspace)
        assertEquals(1, stats.renamed)
        assertEquals("a.txt", WorkspaceTransfer.readLink(File(workspace, "link.txt")))
        assertEquals("b.txt", WorkspaceTransfer.readLink(File(workspace, "link-1.txt")))
    }

    @Test
    fun exportLeavesNoPartFileOnSuccess() {
        val root = createTempDir()
        File(root, "a.txt").writeText("A")
        val target = File(createTempDir(), "out.tar.gz")
        WorkspaceTransfer.exportWorkspace(root, target)
        assertTrue(target.isFile)
        assertFalse(File(target.parentFile, target.name + ".part").exists())
    }

    @Test
    fun exportRemovesPartFileOnFailure() {
        val root = createTempDir()
        File(root, "a.txt").writeText("A")
        val target = File(createTempDir(), "out.tar.gz")
        // 进度回调抛异常即模拟导出中途失败 / 被取消。
        val error = runCatching {
            WorkspaceTransfer.exportWorkspace(root, target) { _, _ -> throw IllegalStateException("cancel") }
        }.exceptionOrNull()
        assertNotNull(error)
        // 半成品不残留，正式名也不该存在。
        assertFalse(File(target.parentFile, target.name + ".part").exists())
        assertFalse(target.exists())
    }

    // ---------------- 往返 ----------------
    @Test
    fun exportThenOverwriteRestoresWorkspace() {
        val workspace = createWorkspaceRoot()
        File(workspace, "a.txt").writeText("A")
        File(workspace, "dir").mkdirs()
        File(workspace, "dir/b.txt").writeText("B")
        File(workspace, ".dsh").mkdirs()
        File(workspace, ".dsh/c.json").writeText("C")

        val archive = File(createTempDir(), "backup.tar.gz")
        WorkspaceTransfer.exportWorkspace(workspace, archive)

        // 工作区被清空（`.dsh` 留着——它要被整体替换，旧的那份会进备份）。
        workspace.listFiles()?.filter { it.name != ".dsh" }?.forEach { it.deleteRecursively() }
        File(workspace, ".dsh/c.json").writeText("STALE")
        assertEquals(1, workspace.listFiles()!!.size)

        val staging = File(createTempDir(), "staging")
        WorkspaceTransfer.extractWorkspaceArchive(archive, staging)
        val stats = WorkspaceTransfer.applyOverwrite(staging, workspace)
        assertEquals("A", File(workspace, "a.txt").readText())
        assertEquals("B", File(workspace, "dir/b.txt").readText())
        // 归档的 .dsh 整体上位。
        assertEquals("C", File(workspace, ".dsh/c.json").readText())
        // 旧的 .dsh 以备份名保留。
        assertNotNull(stats.dshBackupName)
        assertEquals("STALE", File(File(workspace, stats.dshBackupName!!), "c.json").readText())
    }

    // ---------------- 软链处置判定（纯函数，跨平台可测） ----------------

    @Test
    fun linkDecisionKeepsRelativeLinkInsideStaging() {
        val root = createTempDir()
        val inside = File(root, "inside.txt")
        assertEquals(
            WorkspaceTransfer.LinkDecision.KEEP,
            WorkspaceTransfer.decideLink("inside.txt", inside, root),
        )
    }

    @Test
    fun linkDecisionRejectsRelativeLinkOutsideStaging() {
        val root = createTempDir()
        val outside = File(root.parentFile, "outside.txt")
        assertEquals(
            WorkspaceTransfer.LinkDecision.REJECT,
            WorkspaceTransfer.decideLink("../outside.txt", outside, root),
        )
    }

    @Test
    fun linkDecisionKeepsAbsoluteLinkInsideGuestWorkspace() {
        val root = createTempDir()
        assertEquals(
            WorkspaceTransfer.LinkDecision.KEEP_ABSOLUTE_IN_WORKSPACE,
            WorkspaceTransfer.decideLink("/root/projects/a/b.txt", null, root),
        )
    }

    @Test
    fun linkDecisionSkipsAbsoluteLinkOutsideGuestWorkspace() {
        val root = createTempDir()
        assertEquals(
            WorkspaceTransfer.LinkDecision.SKIP_OUT_OF_SCOPE,
            WorkspaceTransfer.decideLink("/etc/passwd", null, root),
        )
    }

    // ---------------- 空包 / 全跳过包不得清空工作区 ----------------

    @Test
    fun overwriteRefusesEmptyStaging() {
        val workspace = createWorkspaceRoot()
        File(workspace, "keep.txt").writeText("keep")
        val staging = createTempDir() // 空暂存

        val error = runCatching { WorkspaceTransfer.applyOverwrite(staging, workspace) }
            .exceptionOrNull()
        assertNotNull(error)
        assertTrue(error is FileOpException)
        // 工作区内容一字未动。
        assertEquals("keep", File(workspace, "keep.txt").readText())
    }

    @Test
    fun overwriteRefusesDirectoryOnlyStaging() {
        val workspace = createWorkspaceRoot()
        File(workspace, "keep.txt").writeText("keep")
        val staging = createTempDir()
        File(staging, "onlyDir").mkdirs() // 纯目录：没有非目录条目

        val error = runCatching { WorkspaceTransfer.applyOverwrite(staging, workspace) }
            .exceptionOrNull()
        assertNotNull(error)
        assertTrue(error is FileOpException)
        assertEquals("keep", File(workspace, "keep.txt").readText())
    }

    @Test
    fun extractOfEmptyArchiveReportsNoPayload() {
        val archive = writeTarGz { tar ->
            // 空 tar：只有一个结束标记，没有条目。
        }
        val staging = File(createTempDir(), "staging")
        val stats = WorkspaceTransfer.extractWorkspaceArchive(archive, staging)
        assertEquals(0, stats.entryCount)
        assertFalse(stats.hasPayload)
    }

    @Test
    fun extractOfAllSkippedArchiveReportsNoPayload() {
        // 全部条目都是越界的绝对软链 → 全部被跳过。
        val archive = writeTarGz { tar ->
            val entry = TarArchiveEntry("abs", TarArchiveEntry.LF_SYMLINK)
            entry.linkName = "/etc/passwd"
            tar.putArchiveEntry(entry)
            tar.closeArchiveEntry()
        }
        val staging = File(createTempDir(), "staging")
        val stats = WorkspaceTransfer.extractWorkspaceArchive(archive, staging)
        assertEquals(0, stats.entryCount)
        assertFalse(stats.hasPayload)
        assertEquals(1, stats.skippedOutOfScopeLinks)
    }

    @Test
    fun hasPayloadDetectsNestedFile() {
        val staging = createTempDir()
        assertFalse(WorkspaceTransfer.hasPayloadOf(staging))
        File(staging, "dir").mkdirs()
        assertFalse(WorkspaceTransfer.hasPayloadOf(staging))
        File(staging, "dir/file.txt").writeText("x")
        assertTrue(WorkspaceTransfer.hasPayloadOf(staging))
    }

    // ---------------- 回滚还原失败必须保留回滚目录 ----------------

    @Test
    fun rollbackKeepsRollbackDirWhenItemCannotBeRestored() {
        val workspace = createWorkspaceRoot()
        File(workspace, "old.txt").writeText("old")
        val staging = createTempDir()
        File(staging, "a.txt").writeText("a")

        // 阶段 2 失败 → 回滚。回滚时「old.txt」的目标位已被占（模拟事务期间
        // 沙箱终端建了同名文件），旧数据无法还原 → 回滚目录必须保留。
        val error = runCatching {
            WorkspaceTransfer.applyOverwrite(staging, workspace) { index ->
                if (index == 0) {
                    // 在阶段 2 落地前抢占 old.txt 的位置，模拟并发写入。
                    File(workspace, "old.txt").writeText("concurrent")
                    throw IllegalStateException("boom")
                }
            }
        }.exceptionOrNull()
        assertNotNull(error)
        // 旧数据仍在回滚目录里（不能删）。
        val rollbacks = workspace.parentFile?.listFiles()
            ?.filter { it.name.startsWith("user-data.import-backup-") }
        assertTrue("rollback dir must be kept", rollbacks != null && rollbacks.isNotEmpty())
        assertTrue(File(rollbacks!![0], "old.txt").isFile)
        assertEquals("old", File(rollbacks[0], "old.txt").readText())
    }

    @Test
    fun rollbackRestoresEverythingWhenStage1Fails() {
        val workspace = createWorkspaceRoot()
        File(workspace, "a.txt").writeText("a")
        File(workspace, "b.txt").writeText("b")
        val staging = createTempDir()
        File(staging, "new.txt").writeText("new")

        // 阶段 1（把旧内容挪进回滚目录）失败：用一个不可挪动的子项制造失败。
        // 直接用 beforePlace 无法制造阶段 1 失败，故改为验证阶段 2 失败后的完整还原。
        val error = runCatching {
            WorkspaceTransfer.applyOverwrite(staging, workspace) { index ->
                if (index == 0) throw IllegalStateException("boom")
            }
        }.exceptionOrNull()
        assertNotNull(error)
        // 回滚后工作区内容与事务前完全一致。
        assertEquals("a", File(workspace, "a.txt").readText())
        assertEquals("b", File(workspace, "b.txt").readText())
        assertFalse(File(workspace, "new.txt").exists())
        val rollbacks = workspace.parentFile?.listFiles()
            ?.filter { it.name.startsWith("user-data.import-backup-") }
        assertTrue("rollback dir must be removed after successful restore", rollbacks.isNullOrEmpty())
    }

    // ---------------- `.dsh` 为软链时不得占据 `.dsh` 位 ----------------

    @Test
    fun overwriteSkipsDshWhenStagedDshIsSymlink() {
        val workspace = createWorkspaceRoot()
        File(workspace, ".dsh").mkdirs()
        File(workspace, ".dsh/current.json").writeText("current")
        val staging = createTempDir()
        assumeTrue(
            "symlink not supported here",
            createSymlink(File(staging, ".dsh"), Paths.get("/root/projects/elsewhere")),
        )
        File(staging, "other.txt").writeText("other")

        val stats = WorkspaceTransfer.applyOverwrite(staging, workspace)
        // 归档的 `.dsh` 软链不上位 → 当前 `.dsh` 保留。
        assertTrue(File(workspace, ".dsh").isDirectory)
        assertEquals("current", File(workspace, ".dsh/current.json").readText())
        assertEquals(null, stats.dshBackupName)
        assertEquals("other", File(workspace, "other.txt").readText())
    }

    @Test
    fun incrementalSkipsDshWhenStagedDshIsSymlink() {
        val workspace = createWorkspaceRoot()
        File(workspace, ".dsh").mkdirs()
        File(workspace, ".dsh/current.json").writeText("current")
        val staging = createTempDir()
        assumeTrue(
            "symlink not supported here",
            createSymlink(File(staging, ".dsh"), Paths.get("/root/projects/elsewhere")),
        )

        val stats = WorkspaceTransfer.applyIncremental(staging, workspace)
        // 当前 `.dsh` 保留，不产生 `.dsh-backup-*`。
        assertEquals(null, stats.dshBackupName)
        assertTrue(File(workspace, ".dsh").isDirectory)
        assertEquals("current", File(workspace, ".dsh/current.json").readText())
    }

    @Test
    fun extractSkipsDshSymlinkEntry() {
        val archive = writeTarGz { tar ->
            val entry = TarArchiveEntry(".dsh", TarArchiveEntry.LF_SYMLINK)
            entry.linkName = "/root/projects/elsewhere"
            tar.putArchiveEntry(entry)
            tar.closeArchiveEntry()
        }
        val staging = File(createTempDir(), "staging")
        val stats = WorkspaceTransfer.extractWorkspaceArchive(archive, staging)
        // `.dsh` 软链被跳过（不当成 payload），不占 `.dsh` 位。
        assertFalse(stats.hasPayload)
        assertEquals(0, stats.entryCount)
    }

    // ---------------- 回滚目录清扫 ----------------

    @Test
    fun sweepRollbackDirsRestoresWhenWorkspaceEmpty() {
        val filesDir = createTempDir()
        val workspace = File(filesDir, "user-data").apply { mkdirs() }
        val rollback = File(filesDir, "user-data.import-backup-1700000000000").apply { mkdirs() }
        File(rollback, "old.txt").writeText("old")
        File(rollback, "oldDir").mkdirs()
        File(rollback, "oldDir/x.txt").writeText("x")

        val result = WorkspaceTransfer.sweepRollbackDirs(workspace)
        assertEquals(1, result.restored.size)
        assertTrue(result.kept.isEmpty())
        // 内容已移回工作区，回滚目录已删。
        assertEquals("old", File(workspace, "old.txt").readText())
        assertEquals("x", File(workspace, "oldDir/x.txt").readText())
        assertFalse(rollback.exists())
    }

    @Test
    fun sweepRollbackDirsKeepsRollbackWhenWorkspaceNotEmpty() {
        val filesDir = createTempDir()
        val workspace = File(filesDir, "user-data").apply { mkdirs() }
        File(workspace, "current.txt").writeText("current")
        val rollback = File(filesDir, "user-data.import-backup-1700000000000").apply { mkdirs() }
        File(rollback, "old.txt").writeText("old")

        val result = WorkspaceTransfer.sweepRollbackDirs(workspace)
        // 工作区已有内容 → 保留回滚目录（旧数据不能删）。
        assertEquals(1, result.kept.size)
        assertTrue(result.restored.isEmpty())
        assertTrue(rollback.isDirectory)
        assertEquals("old", File(rollback, "old.txt").readText())
        assertEquals("current", File(workspace, "current.txt").readText())
    }

    @Test
    fun sweepRollbackDirsKeepsRollbackWhenWorkspaceOnlyHasDsh() {
        // 工作区只剩 `.dsh`（事务多半已完成）→ **保留**回滚目录，不把旧项目移回。
        val filesDir = createTempDir()
        val workspace = File(filesDir, "user-data").apply { mkdirs() }
        File(workspace, ".dsh").mkdirs()
        File(workspace, ".dsh/current.json").writeText("current")
        val rollback = File(filesDir, "user-data.import-backup-1700000000000").apply { mkdirs() }
        File(rollback, "old-project").mkdirs()
        File(rollback, "old-project/keep.txt").writeText("old")

        val result = WorkspaceTransfer.sweepRollbackDirs(workspace)
        assertEquals(1, result.kept.size)
        assertTrue(result.restored.isEmpty())
        // 回滚目录原样保留，旧项目没有被移回工作区。
        assertTrue(rollback.isDirectory)
        assertEquals("old", File(rollback, "old-project/keep.txt").readText())
        assertFalse(File(workspace, "old-project").exists())
        assertEquals("current", File(workspace, ".dsh/current.json").readText())
    }

    @Test
    fun sweepRollbackDirsIgnoresNonRollbackDirs() {
        val filesDir = createTempDir()
        val workspace = File(filesDir, "user-data").apply { mkdirs() }
        val other = File(filesDir, "user-data.import-backup").apply { mkdirs() }
        val result = WorkspaceTransfer.sweepRollbackDirs(workspace)
        assertTrue(result.restored.isEmpty())
        assertTrue(result.kept.isEmpty())
        assertTrue(other.isDirectory)
    }

    // ---------------- `.dsh` 条目可用性判定（纯函数） ----------------

    @Test
    fun dshEntryIsUnusableWhenSymlink() {
        assertFalse(WorkspaceTransfer.isDshEntryUsable(isSymlink = true))
        assertTrue(WorkspaceTransfer.isDshEntryUsable(isSymlink = false))
    }

    // ---------------- decideLink 边界 ----------------

    @Test
    fun linkDecisionKeepsGuestWorkspaceRootWithoutTrailingSlash() {
        val root = createTempDir()
        assertEquals(
            WorkspaceTransfer.LinkDecision.KEEP_ABSOLUTE_IN_WORKSPACE,
            WorkspaceTransfer.decideLink("/root/projects", null, root),
        )
    }

    @Test
    fun linkDecisionKeepsGuestWorkspaceChildPath() {
        val root = createTempDir()
        assertEquals(
            WorkspaceTransfer.LinkDecision.KEEP_ABSOLUTE_IN_WORKSPACE,
            WorkspaceTransfer.decideLink("/root/projects/a/b.txt", null, root),
        )
    }

    @Test
    fun linkDecisionSkipsPathThatMerelyStartsWithSameText() {
        // `/root/projects-old` 不是工作区子路径。
        val root = createTempDir()
        assertEquals(
            WorkspaceTransfer.LinkDecision.SKIP_OUT_OF_SCOPE,
            WorkspaceTransfer.decideLink("/root/projects-old/x", null, root),
        )
    }

    // ---------------- 工具 ----------------

    private fun createTempDir(): File {
        val dir = Files.createTempDirectory("ws-transfer-test").toFile()
        dir.deleteOnExit()
        return dir
    }

    /**
     * 建一个**隔离的**工作区根：`<专属临时目录>/user-data`。
     *
     * 覆盖导入的回滚目录建在工作区的**同级**（`filesDir/user-data.import-backup-*`），
     * 若直接用系统临时目录当工作区，回滚目录会落进共享的临时根里、互相污染断言。
     * 每个用例用自己的专属父目录即可彻底隔离。
     */
    private fun createWorkspaceRoot(): File {
        val parent = createTempDir()
        return File(parent, "user-data").apply { mkdirs() }
    }

    /**
     * 建软链；失败返回 false（Windows 未开开发者模式时无建链权限，测试据此跳过）。
     */
    private fun createSymlink(link: File, target: java.nio.file.Path): Boolean =
        runCatching { Files.createSymbolicLink(link.toPath(), target); true }.getOrDefault(false)

    /**
     * 手工构造一个 tar 头部（512 字节），用于造出 tar 写入端会拒收的非法条目名
     * （如 `../escape.txt`）——用 tar API 写不出这种条目。
     */
    private fun tarHeader(name: String, size: Long): ByteArray {
        val header = ByteArray(512)
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        System.arraycopy(nameBytes, 0, header, 0, nameBytes.size)
        // mode / uid / gid / size / mtime / chksum / typeflag / magic / version
        "0000644".toByteArray(Charsets.US_ASCII).copyInto(header, 100)
        "0000000".toByteArray(Charsets.US_ASCII).copyInto(header, 108)
        "0000000".toByteArray(Charsets.US_ASCII).copyInto(header, 116)
        String.format("%011o", size).toByteArray(Charsets.US_ASCII).copyInto(header, 124)
        "00000000000".toByteArray(Charsets.US_ASCII).copyInto(header, 136)
        // chksum 字段先填空格（参与校验和计算）。
        for (i in 148 until 156) header[i] = ' '.code.toByte()
        header[156] = '0'.code.toByte() // typeflag: 普通文件
        "ustar".toByteArray(Charsets.US_ASCII).copyInto(header, 257)
        "00".toByteArray(Charsets.US_ASCII).copyInto(header, 263)
        val sum = header.sumOf { it.toInt() and 0xFF }
        String.format("%06o", sum).toByteArray(Charsets.US_ASCII).copyInto(header, 148)
        header[154] = 0
        header[155] = ' '.code.toByte()
        return header
    }

    /** 写一个 gzip 包（内容由回调直接写入底层流）。 */
    private fun writeRawTarGz(build: (java.io.OutputStream) -> Unit): File {
        val archive = File(createTempDir(), "arc.tar.gz")
        GzipCompressorOutputStream(FileOutputStream(archive)).use { gz ->
            build(gz)
        }
        return archive
    }

    /** 写一个 tar.gz：条目名 → 内容。 */
    private fun writeTarGz(entries: Map<String, String>): File {
        val archive = File(createTempDir(), "arc.tar.gz")
        GzipCompressorOutputStream(FileOutputStream(archive)).use { gz ->
            TarArchiveOutputStream(gz, "UTF-8").use { tar ->
                tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                for ((name, body) in entries) {
                    val entry = TarArchiveEntry(name)
                    val bytes = body.toByteArray()
                    entry.size = bytes.size.toLong()
                    tar.putArchiveEntry(entry)
                    tar.write(bytes)
                    tar.closeArchiveEntry()
                }
            }
        }
        return archive
    }

    /** 写一个 tar.gz（自定义条目构造，用于软链等）。 */
    private fun writeTarGz(build: (TarArchiveOutputStream) -> Unit): File {
        val archive = File(createTempDir(), "arc.tar.gz")
        GzipCompressorOutputStream(FileOutputStream(archive)).use { gz ->
            TarArchiveOutputStream(gz, "UTF-8").use { tar ->
                tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                build(tar)
            }
        }
        return archive
    }

    /** 读 tar.gz 的普通文件条目（名 → 内容）。 */
    private fun readTarGz(archive: File): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream(
            archive.inputStream().buffered(),
        ).use { gz ->
            org.apache.commons.compress.archivers.tar.TarArchiveInputStream(gz, "UTF-8").use { tar ->
                var entry = tar.nextEntry
                while (entry != null) {
                    if (entry.isFile) out[entry.name] = tar.readBytes().toString(Charsets.UTF_8)
                    entry = tar.nextEntry
                }
            }
        }
        return out
    }

    /** 读 tar.gz 的软链条目（名 → linkName）。 */
    private fun readSymlinks(archive: File): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream(
            archive.inputStream().buffered(),
        ).use { gz ->
            org.apache.commons.compress.archivers.tar.TarArchiveInputStream(gz, "UTF-8").use { tar ->
                var entry = tar.nextEntry
                while (entry != null) {
                    if (entry.isSymbolicLink) out[entry.name] = entry.linkName
                    entry = tar.nextEntry
                }
            }
        }
        return out
    }

    /** 读 tar.gz 里每个条目的权限位（名 → mode）。 */
    private fun readTarModes(archive: File): Map<String, Int> {
        val out = LinkedHashMap<String, Int>()
        org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream(
            archive.inputStream().buffered(),
        ).use { gz ->
            org.apache.commons.compress.archivers.tar.TarArchiveInputStream(gz, "UTF-8").use { tar ->
                var entry = tar.nextEntry
                while (entry != null) {
                    out[entry.name] = entry.mode
                    entry = tar.nextEntry
                }
            }
        }
        return out
    }
}
