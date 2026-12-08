package com.dshbox.app.util

import com.dshbox.instance.InstanceRegistry
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermission
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 整个工作区的导入 / 导出。
 *
 * ## 路径事实
 *
 * - guest `/root/projects` = 宿主 `context.filesDir/user-data`（工作区根，记作 userDataDir）；
 * - guest `/root/share/DSHBox` = 宿主 `/storage/emulated/0/DSHBox`（`ShareArea.hostRoot()`）；
 * - 备份目录：`<共享区宿主根>/projects-backup`（[backupDirOf]）；
 * - 当前实例 home：`<工作区根>/.dsh`。
 *
 * 本类只做**文件层**的事（打包 / 解包 / 事务 / 合并 / 命名 / 列举），不碰进程与 UI，
 * 全部走 java.io + java.nio，便于 JVM 单测直接驱动。
 *
 * ## 覆盖导入的事务顺序
 *
 * **只替换 `user-data` 的子项，绝不改名 / 替换 `user-data` 目录本身**——live 沙箱的
 * 终端 cwd 可能正落在这个 inode 上，改名目录会让 cwd 失效，且 PRoot 按路径解析绑定。
 *
 * 1. 建回滚目录 `filesDir/user-data.import-backup-<epochMillis>`；
 * 2. 把 `user-data` 的每个子项 rename 进回滚目录（失败 → 已移的移回，abort）；
 * 3. 把暂存区的每个子项 rename 进 `user-data`（失败 → 删掉已放入的新内容、把回滚
 *    子项移回，abort）；
 * 4. 处理 `.dsh`：归档含 `.dsh` → 回滚目录里的旧 `.dsh` 改名为
 *    `user-data/.dsh-backup-<yyyyMMdd-HHmmss-SSS>`；归档不含 `.dsh` → 回滚目录里的
 *    旧 `.dsh` 移回 `user-data/.dsh`（导入后仍是 `.dsh`，不产生 `.dsh-backup-*`）；
 * 5. 删回滚目录（0555 子树先补 owner 权限再删；删不净只记日志，**不判导入失败**——
 *    数据此时已成功替换）。
 *
 * ## 增量导入
 *
 * 目录递归合并；同名先比内容（大小不同即不同，大小相同逐字节比较）：完全相同 → 跳过
 * （删掉暂存副本，不产生副本）；不同 → **已有文件原地不动**，归档这份按
 * [conflictName] 的规则改名（`report.txt` → `report-1.txt`，占用则 `-2`…）。
 * `.dsh` 是例外：整目录上位，绝不做 `.dsh` 内逐文件合并。
 *
 * ## 存在性判定
 *
 * 所有「目标是否已占用」的判断一律 **NOFOLLOW**（`File.exists()` 会跟随软链：悬空链接
 * 被判「不存在」，随后写入会穿透到链接目标）。软链本身也算「占用」。
 */
object WorkspaceTransfer {

    /** 备份目录名（共享区宿主根下的子目录）。 */
    const val BACKUP_DIR_NAME = "projects-backup"

    /** 工作区压缩包名前缀。 */
    const val ARCHIVE_PREFIX = "projects-backup-"

    /** 工作区压缩包扩展名。 */
    const val ARCHIVE_SUFFIX = ".tar.gz"

    /** 压缩包名里的时间格式（与实例备份目录一致：可读日期 + 毫秒防撞）。 */
    private const val ARCHIVE_TIME_PATTERN = "yyyyMMdd-HHmmss-SSS"

    /** 覆盖导入的回滚目录名（宿主 filesDir 下）。 */
    private const val ROLLBACK_DIR_PREFIX = "user-data.import-backup-"

    /** 主实例 home 目录名（`.dsh`）。 */
    private const val DSH_HOME_NAME = ".dsh"

    /** guest 侧工作区绝对路径（绝对软链的映射依据）。 */
    private const val GUEST_WORKSPACE_ROOT = "/root/projects"

    /** guest 侧工作区绝对路径前缀（绝对软链的映射依据）。 */
    private const val GUEST_WORKSPACE_PREFIX = "$GUEST_WORKSPACE_ROOT/"

    /** 传输进度回调：done/total 单位字节；total <= 0 表示总量未知。 */
    fun interface TransferProgress {
        fun onProgress(done: Long, total: Long)
    }

    // ---------------- 命名与列举 ----------------

    /** 共享区宿主根下的备份目录（不创建）。 */
    fun backupDirOf(shareRoot: File): File = File(shareRoot, BACKUP_DIR_NAME)

    /**
     * 工作区压缩包名：`projects-backup-yyyyMMdd-HHmmss-SSS.tar.gz`。
     * 时间格式与实例备份目录一致；毫秒位防同秒碰撞。
     */
    fun archiveNameOf(now: Long = System.currentTimeMillis()): String =
        ARCHIVE_PREFIX + SimpleDateFormat(ARCHIVE_TIME_PATTERN, Locale.US).format(Date(now)) +
            ARCHIVE_SUFFIX

    /** 文件名是否是工作区压缩包（`projects-backup-*.tar.gz`）。 */
    fun isWorkspaceArchiveName(name: String): Boolean =
        name.startsWith(ARCHIVE_PREFIX) && name.endsWith(ARCHIVE_SUFFIX) &&
            name.length > ARCHIVE_PREFIX.length + ARCHIVE_SUFFIX.length

    /** 备份目录里的一个工作区压缩包。 */
    data class WorkspaceArchive(
        val name: String,
        val sizeBytes: Long,
        val modifiedAtMillis: Long,
        /** 解析自文件名的创建时间（毫秒）；文件名不合规则退回修改时间。 */
        val createdAtMillis: Long,
    )

    /**
     * 列出备份目录下的工作区压缩包，**时间倒序**（新→旧）。
     * 只收 `projects-backup-*.tar.gz`；时间源取文件名内嵌的时间戳（可读、可排序），
     * 解析不出时退回文件修改时间。
     */
    fun listWorkspaceArchives(dir: File): List<WorkspaceArchive> {
        val children = dir.listFiles() ?: return emptyList()
        return children
            .filter { it.isFile && isWorkspaceArchiveName(it.name) }
            .map {
                WorkspaceArchive(
                    name = it.name,
                    sizeBytes = it.length(),
                    modifiedAtMillis = it.lastModified(),
                    createdAtMillis = parseArchiveTime(it.name) ?: it.lastModified(),
                )
            }
            .sortedWith(
                compareByDescending<WorkspaceArchive> { it.createdAtMillis }
                    .thenByDescending { it.modifiedAtMillis }
                    .thenByDescending { it.name },
            )
    }

    /** 解析压缩包名里的时间戳（`yyyyMMdd-HHmmss-SSS`）；不合规则 null。 */
    private fun parseArchiveTime(name: String): Long? {
        if (!isWorkspaceArchiveName(name)) return null
        val body = name.removePrefix(ARCHIVE_PREFIX).removeSuffix(ARCHIVE_SUFFIX)
        return runCatching {
            val fmt = SimpleDateFormat(ARCHIVE_TIME_PATTERN, Locale.US)
            fmt.isLenient = false
            fmt.parse(body)?.time
        }.getOrNull()
    }

    // ---------------- 导出 ----------------

    /** 导出结果统计。 */
    data class ExportStats(
        /** 写入归档的条目数（含目录）。 */
        val entryCount: Int,
        /** 写入归档的普通文件数。 */
        val fileCount: Int,
        /** 跳过的特殊文件数（设备 / FIFO / socket）。 */
        val skippedSpecial: Int,
        /** 实际产出的归档文件。 */
        val archive: File,
    )

    /**
     * 把 [sourceDir]（工作区根）下的**全部内容**打包为 tar.gz 写到 [target]。
     *
     * - 全量打包，不排除任何内容（含 `.dsh` 与历史 `.dsh-backup-*`）；
     * - 保留目录、普通文件（权限位）、**相对软链**（原样存 linkName）；不跟随软链
     *   （避免环与体积爆炸）；绝对软链同样原样存 linkName；
     * - 特殊文件（设备 / FIFO / socket）跳过并计数；
     * - tar 走 `LONGFILE_POSIX`（node_modules 下路径轻易超 100 字符），非 ASCII 文件名
     *   自动加 PAX 头。
     *
     * 失败 / 取消时**不留半成品**：先写 `<target>.part`，成功才改名到位。
     */
    fun exportWorkspace(
        sourceDir: File,
        target: File,
        progress: TransferProgress? = null,
    ): ExportStats {
        if (!sourceDir.isDirectory) {
            throw FileOpException("Workspace directory not found: ${sourceDir.absolutePath}")
        }
        val root = sourceDir.canonicalFile
        val total = regularFileBytes(root)
        var done = 0L
        var entryCount = 0
        var fileCount = 0
        var skipped = 0

        target.parentFile?.mkdirs()
        val part = File(target.parentFile, target.name + ".part")
        part.delete()
        try {
            GzipCompressorOutputStream(BufferedOutputStream(FileOutputStream(part))).use { gz ->
                TarArchiveOutputStream(gz, "UTF-8").use { tar ->
                    // 长路径（>100 字符）走 PAX 扩展，否则 node_modules 下的条目会被截断。
                    tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                    tar.setAddPaxHeadersForNonAsciiNames(true)
                    Files.walkFileTree(
                        root.toPath(),
                        object : SimpleFileVisitor<Path>() {
                            override fun preVisitDirectory(
                                dir: Path,
                                attrs: BasicFileAttributes,
                            ): FileVisitResult {
                                if (dir == root.toPath()) return FileVisitResult.CONTINUE
                                val entry = TarArchiveEntry(relativeName(root, dir) + "/")
                                // 原样保留权限：`or 0755` 会把 0700 改成 0755。
                                entry.setMode(archiveMode(dir, MODE_DIR_DEFAULT))
                                tar.putArchiveEntry(entry)
                                tar.closeArchiveEntry()
                                entryCount++
                                return FileVisitResult.CONTINUE
                            }

                            override fun visitFile(
                                file: Path,
                                attrs: BasicFileAttributes,
                            ): FileVisitResult {
                                val rel = relativeName(root, file)
                                if (attrs.isSymbolicLink) {
                                    // 软链：原样存 linkName（相对 / 绝对都不解析、不跟随）。
                                    val entry = TarArchiveEntry(rel, TarConstants.LF_SYMLINK)
                                    entry.setLinkName(Files.readSymbolicLink(file).toString())
                                    entry.setMode(MODE_SYMLINK)
                                    tar.putArchiveEntry(entry)
                                    tar.closeArchiveEntry()
                                    entryCount++
                                    return FileVisitResult.CONTINUE
                                }
                                if (!attrs.isRegularFile) {
                                    // 设备 / FIFO / socket：跳过并计数。
                                    skipped++
                                    return FileVisitResult.CONTINUE
                                }
                                val size = Files.size(file)
                                val entry = TarArchiveEntry(rel)
                                entry.setSize(size)
                                // 原样保留权限：`or 0644` 会把 0600 的凭证文件改成 0644，
                                // DSH 启动时要求 `.credentials.yaml` 仅属主可读，否则拒绝启动。
                                entry.setMode(archiveMode(file, MODE_FILE_DEFAULT))
                                tar.putArchiveEntry(entry)
                                Files.newInputStream(file).use { input ->
                                    copyWithProgress(input, tar, done, total, progress)
                                }
                                tar.closeArchiveEntry()
                                done += size
                                fileCount++
                                entryCount++
                                progress?.onProgress(done, total)
                                return FileVisitResult.CONTINUE
                            }

                            override fun visitFileFailed(file: Path, exc: IOException?): FileVisitResult {
                                throw exc ?: IOException("export failed at $file")
                            }
                        },
                    )
                    tar.finish()
                }
            }
            if (target.exists() && !target.delete()) {
                throw FileOpException("Cannot replace existing archive: ${target.name}")
            }
            if (!part.renameTo(target)) {
                throw FileOpException("Cannot rename archive into place: ${target.name}")
            }
        } catch (t: Throwable) {
            // 失败 / 取消：不留半成品。
            part.delete()
            throw t
        }
        progress?.onProgress(total, total)
        return ExportStats(entryCount, fileCount, skipped, target)
    }

    // ---------------- 解包 ----------------

    /** 解包结果统计。 */
    data class ExtractStats(
        /** 落地的条目数（目录 + 文件 + 软链）。 */
        val entryCount: Int,
        /** 跳过的条目数（特殊文件等）。 */
        val skipped: Int,
        /** 因指向工作区之外而被跳过的软链数。 */
        val skippedOutOfScopeLinks: Int,
        /**
         * 是否含**非目录**条目（至少一个文件 / 软链）。
         *
         * 这是「这份归档能不能用来覆盖工作区」的判据：纯目录包或全跳过包一旦用于
         * 覆盖，会把工作区清空成空壳。判定见 [hasPayloadOf]。
         */
        val hasPayload: Boolean,
    )

    /**
     * 安全解包 tar.gz 到 [staging]（本次操作专用暂存目录）。
     *
     * 安全约束：
     * - 路径穿越（`..` 段、解析后越出暂存根）**直接拒绝**并中止；
     * - 相对软链：解析后的目标必须落在暂存根内，否则拒绝并中止；
     * - 绝对软链：以 `/root/projects/` 开头才接受（它指的就是工作区内部，导入后
     *   在 guest 里仍然正确）；其余绝对软链**跳过并计数**；
     * - 名为 `.dsh` 的**软链**条目一律跳过并计数：让软链占据 `.dsh` 位会在宿主
     *   留下一个悬空链接，DSH home 直接失效；
     * - tar 硬链接：目标已在暂存内且是普通文件 → `Files.createLink`（失败退回复制
     *   内容）；目标解析成目录 → 跳过并计数；条目自带内容时按内容写出；
     * - 权限位尽量回填（目录权限在全部条目落地后统一回填，否则 0555 目录无法写入子项）。
     *
     * 进度口径：对外回调的 `done` 用 **gzip 已消费的压缩字节**累计（与
     * `total = archive.length()` 同量纲），保证进度条不会超过 100%。
     */
    fun extractWorkspaceArchive(
        archive: File,
        staging: File,
        progress: TransferProgress? = null,
    ): ExtractStats {
        if (!archive.isFile) {
            throw FileOpException("Archive not found: ${archive.absolutePath}")
        }
        if (!isGzip(archive)) {
            throw FileOpException("Not a gzip archive: ${archive.name}")
        }
        val root = staging.canonicalFile
        root.mkdirs()
        val total = archive.length()
        var done = 0L
        var lastCompressed = 0L
        var entryCount = 0
        var fileCount = 0
        var skipped = 0
        var skippedLinks = 0
        // 目录权限延后回填：先落 0555 会让后续子项写不进去。
        val dirModes = LinkedHashMap<Path, Int>()

        GzipCompressorInputStream(BufferedInputStream(FileInputStream(archive))).use { gz ->
            TarArchiveInputStream(gz, "UTF-8").use { tar ->
                var entry = tar.nextEntry
                while (entry != null) {
                    val name = entry.name
                    if (name.isNotEmpty()) {
                        val target = resolveInside(root, name)
                        when {
                            entry.isDirectory -> {
                                target.mkdirs()
                                dirModes[target.toPath()] = entry.mode
                                entryCount++
                            }

                            entry.isSymbolicLink -> {
                                val linkName = entry.linkName.orEmpty()
                                if (linkName.isEmpty() || isDshLeaf(root, target)) {
                                    // `.dsh` 位绝不让软链占据（宿主会留下悬空链接）。
                                    skipped++
                                } else {
                                    val resolved = if (linkName.startsWith("/")) {
                                        null
                                    } else {
                                        File(target.parentFile ?: root, linkName).canonicalFile
                                    }
                                    when (decideLink(linkName, resolved, root)) {
                                        LinkDecision.KEEP,
                                        LinkDecision.KEEP_ABSOLUTE_IN_WORKSPACE,
                                        -> {
                                            target.parentFile?.mkdirs()
                                            if (createSymlink(target, linkName)) {
                                                entryCount++
                                                fileCount++
                                            } else {
                                                skipped++
                                            }
                                        }

                                        LinkDecision.SKIP_OUT_OF_SCOPE -> {
                                            skipped++
                                            skippedLinks++
                                        }

                                        LinkDecision.REJECT -> throw FileOpException(
                                            "Archive contains out-of-bounds link, aborted: $name -> $linkName",
                                        )
                                    }
                                }
                            }

                            entry.isLink -> {
                                val linkName = entry.linkName.orEmpty()
                                // 硬链目标必须落在暂存根内；越界的**跳过**（不中止整包）——
                                // 与软链的「越界即拒绝」不同：硬链没有「原样保留」的价值，
                                // 条目自带内容时可退回按内容写出。
                                val resolved = if (linkName.isEmpty()) {
                                    null
                                } else {
                                    resolveInsideOrNull(root, linkName)
                                }
                                if (resolved != null && resolved.isFile && existsNoFollow(resolved)) {
                                    target.parentFile?.mkdirs()
                                    val created = runCatching {
                                        Files.createLink(target.toPath(), resolved.toPath())
                                        true
                                    }.getOrDefault(false)
                                    if (!created) {
                                        copyFileContents(resolved, target)
                                    }
                                    entryCount++
                                    fileCount++
                                } else if (entry.size > 0L) {
                                    target.parentFile?.mkdirs()
                                    target.outputStream().use { out ->
                                        copyWithProgress(tar, out, 0L, total, null)
                                    }
                                    entryCount++
                                    fileCount++
                                } else {
                                    skipped++
                                }
                            }

                            entry.isFile -> {
                                target.parentFile?.mkdirs()
                                target.outputStream().use { out ->
                                    copyWithProgress(tar, out, 0L, total, null)
                                }
                                applyMode(target.toPath(), entry.mode)
                                entryCount++
                                fileCount++
                            }

                            else -> skipped++ // 设备 / socket / fifo
                        }
                    }
                    // 进度用 gzip 已消费的**压缩字节**累计（与 total = 压缩文件长度同量纲）：
                    // 用解压字节累计会远超 total，进度条必然超 100%。
                    val currentCompressed = gz.compressedCount
                    done += (currentCompressed - lastCompressed)
                    lastCompressed = currentCompressed
                    progress?.onProgress(done, total)
                    entry = tar.nextEntry
                }
            }
        }
        // 深→浅回填目录权限（父目录最后改，避免中途把父目录锁死）。
        dirModes.entries.sortedByDescending { it.key.nameCount }.forEach { (path, mode) ->
            applyMode(path, mode)
        }
        progress?.onProgress(total, total)
        return ExtractStats(entryCount, skipped, skippedLinks, fileCount > 0)
    }

    /** 文件是否为 gzip（按魔数判断，不受扩展名欺骗）。 */
    fun isGzip(file: File): Boolean {
        if (!file.isFile) return false
        return runCatching {
            file.inputStream().buffered().use { input ->
                val head = ByteArray(2)
                if (input.read(head) < 2) {
                    false
                } else {
                    head[0] == 0x1F.toByte() && head[1] == 0x8B.toByte()
                }
            }
        }.getOrDefault(false)
    }

    /** 解包时软链条目的处置方式。 */
    enum class LinkDecision {
        /** 保留（相对软链，且解析后落在暂存根内）。 */
        KEEP,

        /** 保留（绝对软链，且指向 guest 侧工作区内部）。 */
        KEEP_ABSOLUTE_IN_WORKSPACE,

        /** 跳过并计数（绝对软链指向工作区之外）。 */
        SKIP_OUT_OF_SCOPE,

        /** 拒绝并中止（相对软链解析后越出暂存根）。 */
        REJECT,
    }

    /**
     * 软链条目的处置判定（纯函数，便于直测）。
     *
     * - 相对软链：目标必须落在暂存根内 → 否则 [LinkDecision.REJECT]（中止整包）；
     * - 绝对软链：以 `/root/projects` 开头（**含无尾斜杠的 `/root/projects` 本身**）
     *   → [LinkDecision.KEEP_ABSOLUTE_IN_WORKSPACE]（guest 侧 `/root/projects` 就是
     *   工作区根，原样保留仍然正确）；其余 → [LinkDecision.SKIP_OUT_OF_SCOPE]
     *   （跳过并计数）。
     */
    fun decideLink(linkName: String, resolvedTarget: File?, stagingRoot: File): LinkDecision {
        if (linkName.startsWith("/")) {
            return if (isGuestWorkspacePath(linkName)) {
                LinkDecision.KEEP_ABSOLUTE_IN_WORKSPACE
            } else {
                LinkDecision.SKIP_OUT_OF_SCOPE
            }
        }
        if (resolvedTarget == null) return LinkDecision.REJECT
        return if (isWithin(resolvedTarget, stagingRoot)) {
            LinkDecision.KEEP
        } else {
            LinkDecision.REJECT
        }
    }

    /** 绝对路径是否指向 guest 侧工作区（`/root/projects` 本身或其子路径）。 */
    fun isGuestWorkspacePath(linkName: String): Boolean =
        linkName == GUEST_WORKSPACE_ROOT || linkName.startsWith(GUEST_WORKSPACE_PREFIX)

    /**
     * 暂存区里是否含**非目录**条目（至少一个文件 / 软链）。
     *
     * 这是「这份暂存内容能不能用来覆盖工作区」的判据：空暂存、纯目录暂存、
     * 全被跳过的暂存一旦用于覆盖，会把工作区清空成空壳——旧数据被删且无处可寻。
     * 判定结果由 [applyOverwrite] 与 [applyIncremental] 强制执行。
     */
    fun hasPayloadOf(staging: File): Boolean {
        val children = staging.listFiles() ?: return false
        for (child in children) {
            if (Files.isSymbolicLink(child.toPath())) return true
            if (child.isFile) return true
            // 目录：递归找第一个非目录条目。
            if (hasPayloadIn(child)) return true
        }
        return false
    }

    /** 递归判定目录里是否有非目录条目。 */
    private fun hasPayloadIn(dir: File): Boolean {
        val children = dir.listFiles() ?: return false
        for (child in children) {
            if (Files.isSymbolicLink(child.toPath())) return true
            if (child.isFile) return true
            if (child.isDirectory && hasPayloadIn(child)) return true
        }
        return false
    }

    /**
     * 条目是否是**工作区根下**的 `.dsh`（软链不得占据该位）。
     *
     * 只认暂存根的**第一层** `.dsh`：用户自建的深层同名目录（如 `myproj/.dsh`）
     * 是合法内容，不受影响（与 `isAppManagedAsset` 的口径一致）。
     */
    private fun isDshLeaf(root: File, target: File): Boolean {
        if (target.name != DSH_HOME_NAME) return false
        val parent = target.parentFile ?: return false
        return sameDirectory(parent, root)
    }

    /** 两个目录是否指向同一处（比较规范化路径）。 */
    private fun sameDirectory(a: File, b: File): Boolean = runCatching {
        a.canonicalFile == b.canonicalFile
    }.getOrDefault(a.absolutePath == b.absolutePath)

    /**
     * 暂存里的 `.dsh` 条目是否可用。
     *
     * 软链**不可用**：让软链占据 `.dsh` 位会在宿主留下一个悬空链接，DSH home
     * 直接失效。判据抽成纯函数，便于在没有建链权限的环境（如 Windows 单测）直测。
     */
    fun isDshEntryUsable(isSymlink: Boolean): Boolean = !isSymlink

    // ---------------- 覆盖导入 ----------------

    /** 覆盖导入结果统计。 */
    data class ApplyStats(
        /** 放入工作区的条目数。 */
        val applied: Int,
        /** 旧 `.dsh` 备份名（`.dsh-backup-…`）；无则 null。 */
        val dshBackupName: String? = null,
        /** 回滚目录是否已删净（false = 有残留，调用方记日志；**不影响导入成功判定**）。 */
        val rollbackRemoved: Boolean = true,
        /** 回滚目录残留路径（未删净时非空；里面是导入前的旧数据，供人工找回）。 */
        val rollbackResidue: String? = null,
    )

    /**
     * 覆盖导入：把暂存区的内容整体替换进 [userDataDir]（事务语义见类头 KDoc）。
     *
     * [beforePlace] 是单测用的失败注入点（第 n 个子项落地前调用，抛异常即模拟失败）。
     *
     * ## 空暂存防护
     *
     * 暂存区里**必须有至少一个非目录条目**（文件 / 软链）才允许覆盖：空归档、全条目
     * 被跳过（越界绝对软链 / 设备文件）或纯目录包一旦覆盖，会把工作区清空成空壳——
     * 旧数据已删且无处可寻。判据见 [hasPayloadOf]。
     */
    fun applyOverwrite(
        staging: File,
        userDataDir: File,
        beforePlace: (Int) -> Unit = {},
    ): ApplyStats {
        // 空 / 全跳过 / 纯目录暂存一律拒绝，**不动工作区**。
        if (!hasPayloadOf(staging)) {
            throw FileOpException(
                "Archive contains no payload entries; refusing to overwrite the workspace",
            )
        }
        if (!userDataDir.exists() && !userDataDir.mkdirs()) {
            throw FileOpException("Cannot create workspace directory: ${userDataDir.absolutePath}")
        }
        val parent = userDataDir.parentFile
            ?: throw FileOpException("Workspace directory has no parent: ${userDataDir.absolutePath}")
        val rollback = File(parent, ROLLBACK_DIR_PREFIX + System.currentTimeMillis())
        if (rollback.exists()) {
            throw FileOpException("Rollback directory already exists: ${rollback.name}")
        }
        if (!rollback.mkdirs()) {
            throw FileOpException("Cannot create rollback directory: ${rollback.name}")
        }

        // 暂存里的 `.dsh` 是软链 → 视同「归档不含 `.dsh`」（软链不得占据该位）。
        val stagedDsh = File(staging, DSH_HOME_NAME)
        val stagedHadDsh = existsNoFollow(stagedDsh) &&
            isDshEntryUsable(Files.isSymbolicLink(stagedDsh.toPath()))
        // moved：已挪进回滚目录的旧子项（回滚时移回）。
        val moved = ArrayList<File>()
        // placed：已放进工作区的新子项（回滚时删除）。
        val placed = ArrayList<File>()
        // preserved：回滚时必须保住的旧 `.dsh`（已改名为 `.dsh-backup-*`）。
        var preserved: File? = null
        try {
            // 阶段 1：把工作区的子项挪进回滚目录（目录本身不动）。
            val current = userDataDir.listFiles()?.sortedBy { it.name } ?: emptyList()
            for (child in current) {
                val dest = File(rollback, child.name)
                if (!child.renameTo(dest)) {
                    throw FileOpException("Cannot move aside workspace item: ${child.name}")
                }
                moved += dest
            }
            // 阶段 2：把暂存区的子项挪进工作区（软链 `.dsh` 跳过）。
            val staged = staging.listFiles()?.sortedBy { it.name } ?: emptyList()
            staged.forEachIndexed { index, child ->
                beforePlace(index)
                if (child.name == DSH_HOME_NAME &&
                    !isDshEntryUsable(Files.isSymbolicLink(child.toPath()))
                ) {
                    // 软链 `.dsh` 不上位：宿主会留下悬空链接，DSH home 直接失效。
                    return@forEachIndexed
                }
                val dest = File(userDataDir, child.name)
                if (!child.renameTo(dest)) {
                    throw FileOpException("Cannot place workspace item: ${child.name}")
                }
                placed += dest
            }
            // 阶段 3：`.dsh` 归位。
            val dshBackupName = handleDshAfterOverwrite(rollback, userDataDir, stagedHadDsh) { preserved = it }
            // 阶段 4：删回滚目录（删不净只记日志，不判失败——数据此时已成功替换）。
            val removed = deleteTreeNoFollow(rollback)
            return ApplyStats(
                applied = placed.size,
                dshBackupName = dshBackupName,
                rollbackRemoved = removed,
                rollbackResidue = if (removed) null else rollback.absolutePath,
            )
        } catch (t: Throwable) {
            // 回滚：删掉已放入的新内容（不跟随链接），把回滚子项移回。
            placed.forEach { deleteTreeNoFollow(it) }
            // 未成功还原的条目必须**留在回滚目录里**（里面有导入前的旧数据）：
            // 还原失败就删回滚目录 = 旧数据永久丢失。
            val notRestored = ArrayList<String>()
            // 旧 `.dsh` 还原失败时，它仍以 `.dsh-backup-<ts>` 的名字留在工作区里
            // （数据没丢，只是名字变了）——单独记账，不混进「留在回滚目录」那一类。
            var dshRestoreFailed = false
            preserved?.let {
                // 旧 `.dsh` 已在阶段 3 改名为 `.dsh-backup-*`：还原回 `.dsh`。
                if (!it.renameTo(File(userDataDir, DSH_HOME_NAME))) {
                    dshRestoreFailed = true
                }
            }
            moved.forEach { movedItem ->
                // 阶段 3 已把回滚目录里的 `.dsh` 挪走（改名成备份或移回原位）：
                // 这类条目不在回滚目录里了，无需（也无法）再还原。
                if (!existsNoFollow(movedItem)) return@forEach
                val dest = File(userDataDir, movedItem.name)
                if (existsNoFollow(dest)) {
                    // 目标位已被占（事务期间沙箱终端建了同名文件）：不能覆盖它，
                    // 旧数据留在回滚目录里等人工处理。
                    notRestored += movedItem.name
                } else if (!movedItem.renameTo(dest)) {
                    notRestored += movedItem.name
                }
            }
            if (notRestored.isEmpty() && !dshRestoreFailed) {
                deleteTreeNoFollow(rollback)
                throw t
            }
            // 有旧数据没能原样还原 → **保留回滚目录**，路径随异常信息上报。
            val detail = buildString {
                if (notRestored.isNotEmpty()) {
                    append("old data preserved in ").append(rollback.absolutePath)
                    append(": ").append(notRestored.joinToString(", "))
                }
                if (dshRestoreFailed) {
                    if (isNotEmpty()) append("; ")
                    append("previous .dsh kept as .dsh-backup-* in ")
                    append(userDataDir.absolutePath)
                }
            }
            throw FileOpException(
                "Import failed; $detail",
                cause = t,
            )
        }
    }

    /**
     * 覆盖事务里的 `.dsh` 归位：
     * - 归档含 `.dsh` → 回滚目录里的旧 `.dsh` 改名为 `user-data/.dsh-backup-<ts>`；
     * - 归档不含 `.dsh` → 回滚目录里的旧 `.dsh` 移回 `user-data/.dsh`。
     *
     * [onPreserved] 回调告知调用方旧 `.dsh` 被保留到哪里（供回滚时还原）。
     */
    private fun handleDshAfterOverwrite(
        rollback: File,
        userDataDir: File,
        stagedHadDsh: Boolean,
        onPreserved: (File) -> Unit,
    ): String? {
        val oldDsh = File(rollback, DSH_HOME_NAME)
        if (!existsNoFollow(oldDsh)) return null
        if (stagedHadDsh) {
            val backupName = uniqueBackupName(userDataDir)
            val backup = File(userDataDir, backupName)
            if (!oldDsh.renameTo(backup)) {
                throw FileOpException("Cannot back up current .dsh to $backupName")
            }
            onPreserved(backup)
            return backupName
        }
        val dest = File(userDataDir, DSH_HOME_NAME)
        if (!oldDsh.renameTo(dest)) {
            throw FileOpException("Cannot restore current .dsh")
        }
        return null
    }

    // ---------------- 增量导入 ----------------

    /** 增量导入结果统计。 */
    data class MergeStats(
        /** 新放入工作区的条目数。 */
        val moved: Int,
        /** 内容相同被跳过的条目数。 */
        val skipped: Int,
        /** 冲突改名后放入的条目数。 */
        val renamed: Int,
        /** 旧 `.dsh` 备份名；无则 null。 */
        val dshBackupName: String? = null,
        /** 失败但已容忍的条目数（内容保留在工作区，不删用户文件）。 */
        val failed: Int = 0,
    )

    /**
     * 增量导入：暂存区内容递归合并进 [userDataDir]。
     *
     * - 目标缺失 → 直接放入；
     * - 同名且内容完全相同 → 跳过（删掉暂存副本，不产生副本）；
     * - 同名但内容不同（或类型不同）→ **已有文件原地不动**，归档这份按
     *   [conflictName] 改名（`report.txt` → `report-1.txt`，占用则 `-2`…）；
     * - `.dsh` 例外：整目录上位（当前 `.dsh` 先改名为 `.dsh-backup-<ts>`），
     *   绝不做 `.dsh` 内逐文件合并；暂存里的 `.dsh` 若是**软链**则跳过
     *   （等同归档不含 `.dsh`，当前 `.dsh` 保留）；
     * - 单个条目失败不影响其余条目（允许部分已应用），失败数如实上报，绝不删用户文件。
     */
    fun applyIncremental(
        staging: File,
        userDataDir: File,
        beforePlace: (Int) -> Unit = {},
    ): MergeStats {
        if (!userDataDir.exists() && !userDataDir.mkdirs()) {
            throw FileOpException("Cannot create workspace directory: ${userDataDir.absolutePath}")
        }
        val counters = MergeCounters()
        var dshBackup: String? = null

        // `.dsh` 单独处理：整目录上位，绝不逐文件合并。
        val stagedDsh = File(staging, DSH_HOME_NAME)
        val stagedDshUsable = existsNoFollow(stagedDsh) &&
            isDshEntryUsable(Files.isSymbolicLink(stagedDsh.toPath()))
        if (stagedDshUsable) {
            val currentDsh = File(userDataDir, DSH_HOME_NAME)
            if (existsNoFollow(currentDsh)) {
                val backupName = uniqueBackupName(userDataDir)
                if (!currentDsh.renameTo(File(userDataDir, backupName))) {
                    throw FileOpException("Cannot back up current .dsh to $backupName")
                }
                dshBackup = backupName
            }
            if (!stagedDsh.renameTo(currentDsh)) {
                // 还原备份再报错。
                dshBackup?.let { File(userDataDir, it).renameTo(currentDsh) }
                throw FileOpException("Cannot place imported .dsh")
            }
            counters.moved++
        }

        val children = staging.listFiles()?.sortedBy { it.name } ?: emptyList()
        children.forEachIndexed { index, child ->
            if (child.name == DSH_HOME_NAME) return@forEachIndexed
            try {
                beforePlace(index)
                mergeEntry(child, File(userDataDir, child.name), counters)
            } catch (t: Throwable) {
                counters.failed++
            }
        }
        return MergeStats(
            moved = counters.moved,
            skipped = counters.skipped,
            renamed = counters.renamed,
            dshBackupName = dshBackup,
            failed = counters.failed,
        )
    }

    /** 增量合并的计数器。 */
    private class MergeCounters {
        var moved = 0
        var skipped = 0
        var renamed = 0
        var failed = 0
    }

    /**
     * 单个条目的合并：
     * - 目标不存在 → 直接放入；
     * - 同为软链且 linkName 相同 → 跳过；
     * - 同为软链但 linkName 不同 → 改名放入；
     * - 同为目录 → 递归合并（合并完删掉空的暂存目录）；
     * - 同为普通文件且内容完全相同 → 跳过；否则改名放入；
     * - 类型不同（文件 vs 目录）→ 改名放入，**绝不删除现有目录来让位**。
     */
    private fun mergeEntry(src: File, dst: File, counters: MergeCounters) {
        if (!existsNoFollow(dst)) {
            moveInto(src, dst)
            counters.moved++
            return
        }
        val srcIsLink = Files.isSymbolicLink(src.toPath())
        val dstIsLink = Files.isSymbolicLink(dst.toPath())
        if (srcIsLink || dstIsLink) {
            if (srcIsLink && dstIsLink && readLink(src) == readLink(dst)) {
                deleteTreeNoFollow(src)
                counters.skipped++
                return
            }
            renameInto(src, dst)
            counters.renamed++
            return
        }
        val srcIsDir = src.isDirectory
        val dstIsDir = dst.isDirectory
        if (srcIsDir && dstIsDir) {
            val children = src.listFiles()?.sortedBy { it.name } ?: emptyList()
            for (child in children) {
                mergeEntry(child, File(dst, child.name), counters)
            }
            // 暂存目录已合并完，删掉（内容为空或已全部移走）。
            deleteTreeNoFollow(src)
            return
        }
        if (!srcIsDir && !dstIsDir && sameContent(src, dst)) {
            deleteTreeNoFollow(src)
            counters.skipped++
            return
        }
        // 类型不同或内容不同：已有文件原地不动，归档这份改名放入。
        renameInto(src, dst)
        counters.renamed++
    }

    // ---------------- 冲突命名与内容比较 ----------------

    /**
     * 冲突命名：与仓库既有 `resolveConflictName(parent, name, ConflictMode.RENAME)` 同规则
     * （`report.txt` → `report-1.txt`，占用则 `-2`…），但存在性判定 **NOFOLLOW**——
     * 既有实现用 `File.exists()`，悬空软链会被判「不存在」而让后续写入穿透到链接目标。
     * 软链本身也算占用。
     */
    fun conflictName(parent: File, name: String): String {
        if (!existsNoFollow(File(parent, name))) return name
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var counter = 1
        var candidate: File
        do {
            candidate = File(parent, "$stem-$counter$ext")
            counter++
        } while (existsNoFollow(candidate))
        return candidate.name
    }

    /** 两个普通文件内容是否完全相同（大小不同即不同；大小相同逐字节比较）。 */
    fun sameContent(a: File, b: File): Boolean {
        if (!a.isFile || !b.isFile) return false
        if (a.length() != b.length()) return false
        a.inputStream().buffered().use { left ->
            b.inputStream().buffered().use { right ->
                val lbuf = ByteArray(BUFFER_SIZE)
                val rbuf = ByteArray(BUFFER_SIZE)
                while (true) {
                    val lr = left.read(lbuf)
                    val rr = right.read(rbuf)
                    if (lr != rr) return false
                    if (lr <= 0) return true
                    for (i in 0 until lr) {
                        if (lbuf[i] != rbuf[i]) return false
                    }
                }
            }
        }
    }

    // ---------------- 回滚目录清扫 ----------------

    /** 回滚目录清扫的结果。 */
    data class SweepResult(
        /** 已把内容移回工作区并删掉回滚目录的回滚目录名。 */
        val restored: List<String>,
        /** 保留未动的回滚目录名（里面有导入前的旧数据，等人工处理）。 */
        val kept: List<String>,
    )

    /**
     * 清扫上一次**进程在事务中途异常退出**留下的回滚目录（`user-data.import-backup-*`）。
     *
     * 判定与处置：
     * - 工作区**完全为空**（`listFiles()` 为空，**含** `.dsh`）→ 说明事务在「把旧
     *   内容挪进回滚目录」之后就没了下文：把回滚目录里的内容**移回工作区**，再删
     *   回滚目录；
     * - 工作区有任何内容（哪怕只剩 `.dsh`）→ 事务多半已经完成（或已进入新状态），
     *   **保留回滚目录**（里面是旧数据，删掉就是数据丢失），只上报路径。
     *
     * 「完全为空」而不是「排除 `.dsh` 后为空」：真实崩溃态的工作区必然不含 `.dsh`
     *（`.dsh` 也在回滚目录里），而「只剩 `.dsh` + 历史 kept 回滚目录」这种状态
     * 恰恰说明事务**已经完成**，把旧项目凭空移回来反而是错的。
     *
     * 纯函数式实现（只碰传入的两个目录），便于单测。
     */
    fun sweepRollbackDirs(userDataDir: File): SweepResult {
        val parent = userDataDir.parentFile ?: return SweepResult(emptyList(), emptyList())
        val rollbacks = parent.listFiles()
            ?.filter { it.isDirectory && it.name.startsWith(ROLLBACK_DIR_PREFIX) }
            ?.sortedBy { it.name }
            ?: return SweepResult(emptyList(), emptyList())

        val restored = ArrayList<String>()
        val kept = ArrayList<String>()
        for (rollback in rollbacks) {
            // 工作区必须**完全为空**（含 `.dsh`）才把回滚内容移回。
            if (userDataDir.listFiles()?.isEmpty() != true) {
                // 工作区已有内容 → 保留回滚目录（旧数据在里面）。
                kept += rollback.name
                continue
            }
            // 工作区是空的：把回滚目录里的内容移回去。
            val children = rollback.listFiles()?.sortedBy { it.name } ?: emptyList()
            var allMoved = true
            for (child in children) {
                val dest = File(userDataDir, child.name)
                if (existsNoFollow(dest) || !child.renameTo(dest)) {
                    allMoved = false
                }
            }
            if (allMoved) {
                deleteTreeNoFollow(rollback)
                restored += rollback.name
            } else {
                kept += rollback.name
            }
        }
        return SweepResult(restored, kept)
    }

    /**
     * 修复旧版本导出/导入留下的权限放大（迁移用）。
     *
     * DSH 的 credentials 插件要求各实例 home 下的 `.credentials.yaml` **仅属主可读**
     * （0600），否则拒绝启动（"readable beyond its owner"）。旧版导出用
     * `mode or 0644` 把它改成了 0644，导致「导出→导入」后所有实例无法启动。
     *
     * 这里只做**收紧**：模式不是 0600 时改回 owner rw（只删 group/other 位，绝不加权限）；
     * 文件不存在、是软链、或非 POSIX 文件系统时跳过。返回修复的文件数。
     *
     * 放在 bootstrap 里调用，是为了让**已经导入过旧包**的用户在下次启动时自动恢复，
     * 不必手动 chmod。
     */
    fun repairOwnerOnlyCredentials(userDataDir: File): Int {
        var repaired = 0
        for (homeLeaf in listOf(".dsh", ".dsh-emergency")) {
            val file = File(File(userDataDir, homeLeaf), ".credentials.yaml")
            if (!existsNoFollow(file) || Files.isSymbolicLink(file.toPath())) continue
            if (modeOf(file.toPath()) == CREDENTIALS_MODE) continue
            val ok = runCatching {
                Files.setPosixFilePermissions(
                    file.toPath(),
                    setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
                )
            }.isSuccess
            if (ok) repaired++
        }
        return repaired
    }

    /** `.credentials.yaml` 要求的权限：0600（仅属主可读写）。 */
    private const val CREDENTIALS_MODE = 0x180

    // ---------------- 文件系统小工具 ----------------

    /** 目标是否「已占用」（NOFOLLOW：软链本身也算占用，悬空软链不算空）。 */
    fun existsNoFollow(file: File): Boolean =
        Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)

    /** 读软链目标（不是软链返回 null）。 */
    fun readLink(file: File): String? {
        if (!Files.isSymbolicLink(file.toPath())) return null
        return runCatching { Files.readSymbolicLink(file.toPath()).toString() }.getOrNull()
    }

    /**
     * 建软链；失败返回 false（调用方按「跳过并计数」处理，不因单条链接中止整包）。
     * Android 上建软链总是成功；JVM 单测环境（Windows 未开开发者模式）可能失败。
     */
    private fun createSymlink(link: File, target: String): Boolean = runCatching {
        Files.createSymbolicLink(link.toPath(), java.nio.file.Paths.get(target))
        true
    }.getOrDefault(false)

    /**
     * 删除目录树：不跟随任何符号链接（链接只删自身），并**先补 owner 权限**再删——
     * `.dsh/dshbox` 是 0555 硬化目录，不补权限删不净。
     * 返回是否删干净（删不净只记日志，调用方据此「不判失败」）。
     */
    fun deleteTreeNoFollow(target: File?): Boolean {
        if (target == null) return true
        if (!target.exists() && !Files.isSymbolicLink(target.toPath())) return true
        makeOwnerWritable(target)
        return runCatching {
            Files.walkFileTree(
                target.toPath(),
                object : SimpleFileVisitor<Path>() {
                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        Files.delete(file)
                        return FileVisitResult.CONTINUE
                    }

                    override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                        if (exc != null) throw exc
                        Files.delete(dir)
                        return FileVisitResult.CONTINUE
                    }
                },
            )
            true
        }.getOrDefault(false)
    }

    /**
     * 自顶向下补回 owner 的 rwx（0555 硬化目录必须先解锁才删得掉）。
     * 只改 owner 位，不动 group/other；链接本身不改（chmod 会作用到链接目标）。
     */
    fun makeOwnerWritable(root: File) {
        if (!root.exists() && !Files.isSymbolicLink(root.toPath())) return
        runCatching {
            Files.walkFileTree(
                root.toPath(),
                object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(
                        dir: Path,
                        attrs: BasicFileAttributes,
                    ): FileVisitResult {
                        chmodOwnerRwx(dir)
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFile(
                        file: Path,
                        attrs: BasicFileAttributes,
                    ): FileVisitResult {
                        if (!attrs.isSymbolicLink) chmodOwnerRwx(file)
                        return FileVisitResult.CONTINUE
                    }
                },
            )
        }
    }

    private fun chmodOwnerRwx(path: Path) {
        runCatching {
            val perms = Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS).toMutableSet()
            perms.add(PosixFilePermission.OWNER_READ)
            perms.add(PosixFilePermission.OWNER_WRITE)
            perms.add(PosixFilePermission.OWNER_EXECUTE)
            Files.setPosixFilePermissions(path, perms)
        }.onFailure {
            // 非 POSIX 文件系统（Windows 单测环境）退化为 File API。
            runCatching {
                path.toFile().setReadable(true, false)
                path.toFile().setWritable(true, false)
                path.toFile().setExecutable(true, false)
            }
        }
    }

    /** 生成 `user-data` 下不冲突的 `.dsh-backup-<时间戳>` 名（格式与实例备份一致）。 */
    private fun uniqueBackupName(userDataDir: File): String {
        var now = System.currentTimeMillis()
        var name = InstanceRegistry.newBackupName(now)
        var counter = 0
        while (existsNoFollow(File(userDataDir, name)) && counter < 1000) {
            now += 1
            name = InstanceRegistry.newBackupName(now)
            counter++
        }
        return name
    }

    /** 把条目移入目标（rename 优先，跨卷时复制兜底）。 */
    private fun moveInto(src: File, dst: File) {
        if (src.renameTo(dst)) return
        try {
            copyTree(src, dst)
        } catch (t: Throwable) {
            // 复制失败：清掉半成品目标，别留半个文件在用户工作区里。
            deleteTreeNoFollow(dst)
            throw t
        }
        deleteTreeNoFollow(src)
    }

    /** 把条目改名后移入目标所在目录（冲突改名）。 */
    private fun renameInto(src: File, dst: File) {
        val parent = dst.parentFile ?: throw FileOpException("Target has no parent: ${dst.name}")
        val name = conflictName(parent, dst.name)
        moveInto(src, File(parent, name))
    }

    /** 复制目录树（不跟随软链，链接原样重建）。 */
    private fun copyTree(src: File, dst: File) {
        if (Files.isSymbolicLink(src.toPath())) {
            val link = readLink(src) ?: ""
            createSymlink(dst, link)
            return
        }
        if (src.isDirectory) {
            dst.mkdirs()
            val children = src.listFiles() ?: emptyArray()
            for (child in children) {
                copyTree(child, File(dst, child.name))
            }
            applyMode(dst.toPath(), modeOf(src.toPath()))
            return
        }
        copyFileContents(src, dst)
        applyMode(dst.toPath(), modeOf(src.toPath()))
    }

    /** 复制普通文件内容（并回填权限位）。 */
    private fun copyFileContents(src: File, dst: File) {
        dst.parentFile?.mkdirs()
        src.inputStream().use { input ->
            dst.outputStream().use { output -> input.copyTo(output) }
        }
    }

    // ---------------- 内部小工具 ----------------

    /** 条目相对工作区根的路径（统一用 `/`）。 */
    private fun relativeName(root: File, path: Path): String =
        root.toPath().relativize(path).toString().replace(File.separatorChar, '/')

    /** 路径是否位于 [root] 之下（含自身；带分隔符边界）。 */
    private fun isWithin(path: File, root: File): Boolean {
        val rootPath = root.absolutePath.replace('\\', '/').trimEnd('/')
        val pathPath = path.absolutePath.replace('\\', '/')
        return pathPath == rootPath || pathPath.startsWith("$rootPath/")
    }

    /**
     * 把归档条目名安全解析到暂存根内：拒绝 `..` 段、解析后越界。
     * 绝对路径按「去掉前导 `/` 后相对暂存根」处理（仍在根内，不构成穿越）。
     */
    private fun resolveInside(root: File, name: String): File {
        val cleaned = name.replace('\\', '/').trimStart('/')
        if (cleaned.isEmpty()) throw FileOpException("Archive entry has empty name")
        val parts = cleaned.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.any { it == ".." }) {
            throw FileOpException("Archive contains illegal path, blocked: $name")
        }
        val target = File(root, parts.joinToString(File.separator)).canonicalFile
        if (!isWithin(target, root)) {
            throw FileOpException("Archive path escapes target directory, blocked: $name")
        }
        return target
    }

    /** [resolveInside] 的宽松版：越界 / 非法名返回 null（用于硬链目标这类可跳过的情形）。 */
    private fun resolveInsideOrNull(root: File, name: String): File? = runCatching {
        resolveInside(root, name)
    }.getOrNull()

    /**
     * 读条目的权限位；非 POSIX 文件系统（取不到）返回 **-1**。
     *
     * 必须与「权限位恰好是 0（000）」区分开：000 是合法权限，导出时必须原样保留；
     * 只有取不到权限（-1）才退回默认值。
     */
    private fun modeOf(path: Path): Int = runCatching {
        permsToMode(Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS))
    }.getOrDefault(-1)

    /**
     * 写进 tar 条目的权限：**原样保留**，取不到时才用默认值。
     *
     * 不能用 `or 默认值`：那会把 0600 改成 0644、0700 改成 0755。`.dsh/.credentials.yaml`
     * 被改成 0644 后 DSH 会拒绝启动（要求仅属主可读）。
     */
    private fun archiveMode(path: Path, fallback: Int): Int =
        pickArchiveMode(modeOf(path), fallback)

    /**
     * 纯函数：权限位 >= 0 时**原样使用**，只有取不到（-1）才用默认值。
     * 抽出来便于在没有 POSIX 权限的环境（Windows 单测）直接验证判定规则。
     */
    fun pickArchiveMode(mode: Int, fallback: Int): Int = if (mode >= 0) mode else fallback

    /** 权限集合 → 八进制模式位（tar 用的那套）。 */
    private fun permsToMode(perms: Set<PosixFilePermission>): Int {
        var mode = 0
        if (PosixFilePermission.OWNER_READ in perms) mode = mode or 0x100
        if (PosixFilePermission.OWNER_WRITE in perms) mode = mode or 0x080
        if (PosixFilePermission.OWNER_EXECUTE in perms) mode = mode or 0x040
        if (PosixFilePermission.GROUP_READ in perms) mode = mode or 0x020
        if (PosixFilePermission.GROUP_WRITE in perms) mode = mode or 0x010
        if (PosixFilePermission.GROUP_EXECUTE in perms) mode = mode or 0x008
        if (PosixFilePermission.OTHERS_READ in perms) mode = mode or 0x004
        if (PosixFilePermission.OTHERS_WRITE in perms) mode = mode or 0x002
        if (PosixFilePermission.OTHERS_EXECUTE in perms) mode = mode or 0x001
        return mode
    }

    /** 回填权限位（尽力而为：非 POSIX 文件系统忽略）。 */
    private fun applyMode(path: Path, mode: Int) {
        if (mode <= 0) return
        runCatching {
            val perms = mutableSetOf<PosixFilePermission>()
            if (mode and 0x100 != 0) perms += PosixFilePermission.OWNER_READ
            if (mode and 0x080 != 0) perms += PosixFilePermission.OWNER_WRITE
            if (mode and 0x040 != 0) perms += PosixFilePermission.OWNER_EXECUTE
            if (mode and 0x020 != 0) perms += PosixFilePermission.GROUP_READ
            if (mode and 0x010 != 0) perms += PosixFilePermission.GROUP_WRITE
            if (mode and 0x008 != 0) perms += PosixFilePermission.GROUP_EXECUTE
            if (mode and 0x004 != 0) perms += PosixFilePermission.OTHERS_READ
            if (mode and 0x002 != 0) perms += PosixFilePermission.OTHERS_WRITE
            if (mode and 0x001 != 0) perms += PosixFilePermission.OTHERS_EXECUTE
            Files.setPosixFilePermissions(path, perms)
        }
    }

    /** 工作区里普通文件的总字节（不跟随软链）。 */
    private fun regularFileBytes(root: File): Long {
        var sum = 0L
        runCatching {
            Files.walkFileTree(
                root.toPath(),
                object : SimpleFileVisitor<Path>() {
                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (attrs.isRegularFile) sum += attrs.size()
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFileFailed(file: Path, exc: IOException?): FileVisitResult =
                        FileVisitResult.CONTINUE
                },
            )
        }
        return sum
    }

    /** 带进度的流复制（回调里抛异常即中断）。 */
    private fun copyWithProgress(
        input: InputStream,
        output: OutputStream,
        offset: Long,
        total: Long,
        progress: TransferProgress?,
    ) {
        val buffer = ByteArray(BUFFER_SIZE)
        var copied = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            output.write(buffer, 0, read)
            copied += read
            progress?.onProgress(offset + copied, total)
        }
        output.flush()
    }

    private const val BUFFER_SIZE = 64 * 1024

    /** 软链在 tar 里的默认权限位（0777）。 */
    private const val MODE_SYMLINK = 0x1FF

    /** 目录权限兜底位（保证归档里目录至少可读可进入）。 */
    private const val MODE_DIR_DEFAULT = 0x1ED // 0755

    /** 普通文件权限兜底位。 */
    private const val MODE_FILE_DEFAULT = 0x1A4 // 0644
}
