package com.dshbox.app.util

import com.dshbox.app.R
import com.dshbox.app.common.Constants
import com.dshbox.app.common.UiText
import java.io.File
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

/**
 * 沙盒 / 工作区文件视图的路径映射与列表项模型。
 *
 * ## 为什么需要路径映射
 *
 * PRoot 启动时将宿主 `user-data` 绑定为 guest 的 `/root/projects`：
 *
 * ```
 * --bind=user-data:/root/projects
 * ```
 *
 * 因此 guest 中的 `/root/projects` 与宿主 `user-data` 是**同一份数据**。
 * 沙盒视图展示 rootfs 时，rootfs 里自带的 `root/projects` 是解包时的空目录，
 * 若直接读写会造成「文件目录与虚拟系统（PRoot guest）脱节」。
 * [PathMapper] 把 rootfs 视图中的 `root/projects/...` 逻辑路径映射到 `user-data/...`
 * 物理路径，保证两视图始终看到同一份数据、操作实时同步，绝不固化。
 *
 * 映射纪律**仅此一份**，双消费方：文件页（ui/files/FilesScreen）与容器文档提供器
 * （documents/ContainerRoots，系统文件选择器入口按 guest `/root` 相对路径现建本类
 * 复用 [resolvePhysical]），共享映射逻辑、不各持副本。
 *
 * ## 视图约定
 *
 * - 沙盒模式：逻辑根 = rootfs（`runtime/runtime-current/base`，分层 L0），对应 guest `/`
 * - 工作区模式：逻辑根 = `user-data`，对应 guest `/root/projects`
 * - UI 全部基于「逻辑路径」导航 / 展示，磁盘读写统一经 [PathMapper.resolvePhysical]
 */
class PathMapper(
    val sandboxRoot: File,
    val workspaceRoot: File,
    val nodeLayer: File? = null,
    val dshLayer: File? = null,
    /** 共享区宿主根（公共存储 DSHBox）；见 [guestPathOf] 的共享区分支。 */
    val shareRoot: File? = null,
) {
    /** rootfs 中对应 guest `/root/projects` 的逻辑路径（物理映射到 workspaceRoot）。 */
    val rootfsProjects: File = File(File(sandboxRoot, "root"), "projects")

    /** guest `/usr/local`（L1 node 由 PRoot 绑定到此处）。 */
    val rootfsUsrLocal: File = File(File(sandboxRoot, "usr"), "local")

    /** guest `/opt/dshapp/runtime`（L2 DSH 由 PRoot 绑定到此处）。 */
    val rootfsOptDshRuntime: File = File(File(File(sandboxRoot, "opt"), "dshapp"), "runtime")

    /** 进入文件页时兜底创建根目录 + 各层挂载点，确保 guest 目录树可从文件管理器到达。 */
    fun ensureRoots() {
        sandboxRoot.mkdirs()
        workspaceRoot.mkdirs()
        // 镜像 PRoot 层绑定：node -> /usr/local、dsh -> /opt/dshapp/runtime。
        rootfsUsrLocal.mkdirs()
        rootfsOptDshRuntime.mkdirs()
    }

    /** 将逻辑路径解析为真实物理路径；rootfs 视图的 /root/projects、/usr/local、/opt/dshapp/runtime 分别映射到各层。 */
    fun resolvePhysical(logical: File): File {
        val lp = logical.absolutePath
        val sp = rootfsProjects.absolutePath
        if (lp == sp) return workspaceRoot
        if (lp.startsWith("$sp${File.separator}")) {
            return File(workspaceRoot, lp.removePrefix("$sp${File.separator}"))
        }
        nodeLayer?.let { nl ->
            val mp = rootfsUsrLocal.absolutePath
            if (lp == mp) return nl
            if (lp.startsWith("$mp${File.separator}")) {
                return File(nl, lp.removePrefix("$mp${File.separator}"))
            }
        }
        dshLayer?.let { dl ->
            val mp = rootfsOptDshRuntime.absolutePath
            if (lp == mp) return dl
            if (lp.startsWith("$mp${File.separator}")) {
                return File(dl, lp.removePrefix("$mp${File.separator}"))
            }
        }
        return logical
    }

    /** 将物理路径反映射为逻辑路径（breadcrumb / 展示用）。 */
    fun toLogical(physical: File): File {
        nodeLayer?.let { nl ->
            val np = nl.absolutePath
            val p = physical.absolutePath
            if (p == np) return rootfsUsrLocal
            if (p.startsWith("$np${File.separator}")) {
                return File(rootfsUsrLocal, p.removePrefix("$np${File.separator}"))
            }
        }
        dshLayer?.let { dl ->
            val dp = dl.absolutePath
            val p = physical.absolutePath
            if (p == dp) return rootfsOptDshRuntime
            if (p.startsWith("$dp${File.separator}")) {
                return File(rootfsOptDshRuntime, p.removePrefix("$dp${File.separator}"))
            }
        }
        val wp = workspaceRoot.absolutePath
        val p = physical.absolutePath
        if (p == wp) return rootfsProjects
        if (p.startsWith("$wp${File.separator}")) {
            return File(rootfsProjects, p.removePrefix("$wp${File.separator}"))
        }
        return physical
    }

    /** 判断物理路径是否位于 user-data（即是否是通过 /root/projects 映射进入的）。 */
    fun isWorkspaceData(physical: File): Boolean {
        val wp = workspaceRoot.absolutePath
        val p = physical.absolutePath
        return p == wp || p.startsWith("$wp${File.separator}")
    }
}

/**
 * 物理路径 → **guest 内**的绝对路径。
 *
 * 依据是 PRoot 的层绑定在 [PathMapper.sandboxRoot] 内部是镜像的（`ensureRoots()` 建立的那套）：
 * 工作区物理路径先经 [PathMapper.toLogical] 变成 `rootfs/root/projects/...`，
 * 再相对 [PathMapper.sandboxRoot] 取相对路径，得到的正是 guest 里看到的 `/root/projects/...`；
 * node 层同理得到 `/usr/local/...`，base 层则原样得到 `/tmp/...` 这类路径。
 *
 * 分隔符统一按 `/` 处理，因此在非 Android 环境（JVM 测试）里也能得到同一结论；
 * 共享区（[PathMapper.shareRoot]）不经 rootfs 镜像，直接映射到 `/root/share/DSHBox`。
 */
fun guestPathOf(mapper: PathMapper, physical: File): String {
    // 共享区：物理路径 → guest 挂载根下的对应路径（与 PRoot 的共享区绑定一一对应）。
    mapper.shareRoot?.let { sr ->
        val prefix = sr.absolutePath.replace(File.separatorChar, '/').trimEnd('/')
        val p = physical.absolutePath.replace(File.separatorChar, '/')
        val guestRoot = "${Constants.SHARE_AREA_GUEST_DIR}/${Constants.SHARE_AREA_DIR_NAME}"
        if (p == prefix) return guestRoot
        if (p.startsWith("$prefix/")) return "$guestRoot/${p.removePrefix("$prefix/")}"
    }
    val logical = mapper.toLogical(physical).absolutePath.replace(File.separatorChar, '/')
    val root = mapper.sandboxRoot.absolutePath.replace(File.separatorChar, '/').trimEnd('/')
    return when {
        logical == root -> "/"
        logical.startsWith("$root/") -> logical.removePrefix(root)
        else -> logical
    }
}

/** 文件风险级别：用于软保护（可操作，但操作时弹窗提醒）。 */
enum class RiskLevel { NORMAL, SYSTEM_DIR, DSH_DATA }

/**
 * 统一物理层判定结果。
 *
 * [WORKSPACE]/[BASE] 直接放行；[SYSTEM_DIR]/[NODE]/[DSH]/[DSH_DATA] 需强确认。
 * 视图（沙盒/工作区）无关——UI 据此决定"某视图下哪些 Layer 要弹窗"。
 */
enum class Layer { WORKSPACE, BASE, NODE, DSH, SYSTEM_DIR, DSH_DATA }

/** [layerOf] 所需的四层物理根（层未安装时对应字段为 null）。 */
data class LayerRoots(
    val sandboxRoot: File,
    val workspaceRoot: File,
    val nodeLayer: File?,
    val dshLayer: File?,
) {
    constructor(mapper: PathMapper) : this(
        mapper.sandboxRoot,
        mapper.workspaceRoot,
        mapper.nodeLayer,
        mapper.dshLayer,
    )
}

private const val DSH_DATA_SEGMENT = ".dsh"

/** 全部实例 home 段名（主 `.dsh` 与应急 `.dsh-emergency`）：文件页同等保护。 */
private val DSH_HOME_SEGMENTS = com.dshbox.app.common.DshInstance.entries.map { it.homeLeaf }.toSet()

/** 我方随包资产目录名（`.dsh/dshbox`，见 Constants.DSHBOX_ASSETS_RELATIVE_DIR）。 */
private const val DSHBOX_SEGMENT = "dshbox"

/**
 * **物理路径**是否落在我方固定资产目录（`<workspaceRoot>/.dsh/dshbox`）内。
 *
 * 调用方传 `PathMapper.resolvePhysical(...)` 的结果与 `mapper.workspaceRoot`：只认工作区根下
 * 第一层的那一对段，用户自己建的深层同名目录不受影响。判定纯字符串、不做磁盘 IO。
 * 用途：文件页写操作的前置拦截（权限位对 guest 无效，见 SandboxService 的说明）。
 */
fun isAppManagedAsset(physicalPath: String, workspaceRoot: File): Boolean {
    // 统一成 '/' 再比：Android 上本来就是 '/'，Windows 上跑单测时 File.separatorChar 是 '\'，
    // 用分隔符拼前缀会让同一份判定在两个平台得出不同结果。
    val root = workspaceRoot.absolutePath.replace('\\', '/').trimEnd('/')
    val target = physicalPath.replace('\\', '/').trimEnd('/')
    // 只认「工作区根下第一层的 <实例 home>/dshbox」：任意深度匹配会把用户自建的
    // `myproj/.dsh/dshbox` 也锁成只读（审查 P2-5）。主/应急 home 同等保护。
    return DSH_HOME_SEGMENTS.any { home ->
        val prefix = "$root/$home/$DSHBOX_SEGMENT"
        target == prefix || target.startsWith("$prefix/")
    }
}

/** 路径按段拆分（兼容 / 与 \，Windows 测试环境友好）。 */
private fun pathSegments(path: String): List<String> =
    path.replace('\\', '/').split('/').filter { it.isNotEmpty() }

/**
 * 路径是否位于 [root] 之下（含自身；带分隔符边界，`…/DSHBox2` 不命中 `…/DSHBox`）。
 * 两侧统一按 `/` 比较（Windows 单测与 Android 同结论）；空根一律 false，避免恒真。
 */
fun isUnderRoot(root: File, path: String): Boolean {
    val prefix = root.absolutePath.replace('\\', '/').trimEnd('/')
    if (prefix.isEmpty()) return false
    val p = path.replace('\\', '/')
    return p == prefix || p.startsWith("$prefix/")
}

private fun isUnder(path: String, root: String?): Boolean {
    if (root.isNullOrEmpty()) return false
    return isUnderRoot(File(root), path)
}

/**
 * 视图无关的物理层判定（按顺序）：
 *
 * 1. **`.dsh` 段匹配优先**：路径任一段等于 `.dsh` → [Layer.DSH_DATA]（任意嵌套深度，
 *    如 `user-data/foo/.dsh/secret.txt`）。
 * 2. **系统目录仅限 rootfs 顶层**：`proc/sys/dev/system/apex/tmp/.dshbox` 是 PRoot `--bind`
 *    的一级挂载点，只存在于 sandbox 根的首段；**不按任意深度匹配**——用户自建目录
 *    （如 workspace 下的 `tmp/`）不得被误判为系统目录（按任意深度段匹配时会把
 *    `/tmp/...` 临时目录整体判为 SYSTEM_DIR，测试与真实用例均受影响）。
 * 3. **前缀归属**：位于 node 层根及其下 → [Layer.NODE]；dsh 层根及其下 → [Layer.DSH]；
 *    workspaceRoot 及其下 → [Layer.WORKSPACE]；其余（sandboxRoot 下）→ [Layer.BASE]。
 * 4. 层未安装（nodeLayer/dshLayer == null）时跳过相应前缀判断。
 *
 * 判定基于路径字符串，不做磁盘 IO；调用方传入的应为 [PathMapper.resolvePhysical] 之后的物理路径。
 */
fun layerOf(physicalPath: String, roots: LayerRoots): Layer {
    val segments = pathSegments(physicalPath)
    if (segments.any { it in DSH_HOME_SEGMENTS }) return Layer.DSH_DATA
    val p = physicalPath.replace('/', File.separatorChar)
    val sb = roots.sandboxRoot.absolutePath.trimEnd(File.separatorChar)
    val sandboxPrefix = "$sb${File.separatorChar}"
    val underSandbox = p == sb || p.startsWith(sandboxPrefix)
    if (underSandbox && p.length > sandboxPrefix.length) {
        val top = p.substring(sandboxPrefix.length).substringBefore(File.separatorChar)
        if (top in SYSTEM_DIR_NAMES) return Layer.SYSTEM_DIR
    }
    if (roots.nodeLayer != null && isUnder(p, roots.nodeLayer.absolutePath)) return Layer.NODE
    if (roots.dshLayer != null && isUnder(p, roots.dshLayer.absolutePath)) return Layer.DSH
    if (isUnder(p, roots.workspaceRoot.absolutePath)) return Layer.WORKSPACE
    return Layer.BASE
}

/**
 * 文件列表项：全部元数据在 IO 线程预计算，避免 Compose 渲染时在主线程执行
 * `isDirectory / length / lastModified` 磁盘 IO（大目录卡顿）。
 */
data class FileEntry(
    val name: String,
    /** 逻辑路径（绝对路径字符串），UI 用其导航。 */
    val logicalPath: String,
    val isDirectory: Boolean,
    val size: Long,
    val lastModified: Long,
    val risk: RiskLevel,
    /** 可执行位（IO 预计算，查看器信息卡用；目录表示可进入）。 */
    val canExecute: Boolean = false,
    /** rwx 权限文本（如 `rwx` / `rw-`，IO 预计算）。 */
    val permissionText: String = "",
    /** 宿主目标当前不可达（如共享区挂载目录被外部删除 / 卷已卸载）；仅虚拟条目使用。 */
    val unavailable: Boolean = false,
) {
    val isHidden: Boolean get() = name.startsWith(".")
}

/** rootfs 顶层系统绑定目录（guest 内由 PRoot --bind 提供，修改无意义且风险高）+ 层元数据标记。
 * 由 private 放开为 internal，供 MovePlanner / FolderPicker 等模块内复用。 */
internal val SYSTEM_DIR_NAMES = listOf("proc", "sys", "dev", "system", "apex", "tmp", ".dshbox")

/** 判断单个条目的风险级别：rootfs 顶层系统目录 / DSH 内部数据目录。 */
fun riskOf(name: String, isTopLevelRootfs: Boolean): RiskLevel = when {
    name in DSH_HOME_SEGMENTS -> RiskLevel.DSH_DATA
    isTopLevelRootfs && name in SYSTEM_DIR_NAMES -> RiskLevel.SYSTEM_DIR
    else -> RiskLevel.NORMAL
}

/**
 * 单目录**文件**条数上限：目录不受限（导航不能被截断），仅文件按名称保留前 N 条，
 * 超出部分丢弃并以 [DirectoryListing.truncated] 标记（界面据此提示）。
 */
const val MAX_DIRECTORY_FILES = 10_000

/** 目录列举结果：[entries] 为条目（目录在前），[truncated] 表示文件数超限被截断。 */
data class DirectoryListing(
    val entries: List<FileEntry>,
    val truncated: Boolean,
)

/**
 * 文件条目按名称取前 [limit] 条；返回（保留的文件, 是否截断）。
 * 目录不参与截断（由调用方单独保留）。抽成纯函数以便直接单测边界（无需真的造出上万文件）。
 */
internal fun capDirectoryFiles(files: List<File>, limit: Int = MAX_DIRECTORY_FILES): Pair<List<File>, Boolean> =
    if (files.size <= limit) {
        files to false
    } else {
        files.sortedBy { it.name.lowercase() }.take(limit) to true
    }

/**
 * 在 IO 线程扫描逻辑目录，返回预计算元数据的列表项。
 * [isTopLevel] 用于 rootfs 视图首层识别系统绑定目录（仅沙盒模式顶层为 true）。
 *
 * 目录条目始终全部保留；文件超过 [MAX_DIRECTORY_FILES] 时按名称取前 N 条（结果确定），
 * 避免超大目录一次性构造海量元数据对象。
 */
fun scanDirectory(logicalDir: File, mapper: PathMapper, isTopLevel: Boolean): DirectoryListing {
    val physical = mapper.resolvePhysical(logicalDir)
    val children = physical.listFiles() ?: return DirectoryListing(emptyList(), false)
    val dirs = ArrayList<File>(children.size)
    val files = ArrayList<File>(children.size)
    for (child in children) {
        if (child.isDirectory) dirs.add(child) else files.add(child)
    }
    val (keptFiles, truncated) = capDirectoryFiles(files)
    val entries = ArrayList<FileEntry>(dirs.size + keptFiles.size)
    for (f in dirs) entries.add(toFileEntry(f, logicalDir, isTopLevel))
    for (f in keptFiles) entries.add(toFileEntry(f, logicalDir, isTopLevel))
    return DirectoryListing(entries, truncated)
}

/** 单个目录项的元数据预计算（与列举策略无关，保持逐字段容错）。 */
private fun toFileEntry(f: File, logicalDir: File, isTopLevel: Boolean): FileEntry {
    val name = f.name
    return FileEntry(
        name = name,
        logicalPath = File(logicalDir, name).absolutePath,
        isDirectory = f.isDirectory,
        size = if (f.isDirectory) 0L else runCatching { f.length() }.getOrDefault(0L),
        lastModified = runCatching { f.lastModified() }.getOrDefault(0L),
        risk = riskOf(name, isTopLevel),
        canExecute = runCatching { f.canExecute() }.getOrDefault(false),
        permissionText = runCatching {
            (if (f.canRead()) "r" else "-") + (if (f.canWrite()) "w" else "-") + (if (f.canExecute()) "x" else "-")
        }.getOrDefault(""),
    )
}

// 固定 Locale.US——文件时间戳保持 ISO 风格西文数字，
    // 且不缓存系统 Locale（应用内切语言后仍按西文数字渲染）。
    private val timeFmt = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.US)
        .withZone(ZoneId.systemDefault())

/** 列表副标题：不可达条目提示路径不可用，目录显示「目录」，文件显示「大小 · 时间」（可本地化）。 */
fun entrySubtitle(entry: FileEntry): UiText = when {
    entry.unavailable -> UiText.Res(R.string.files_share_path_unavailable)
    entry.isDirectory -> UiText.Res(R.string.files_entry_directory)
    else -> UiText.Raw("${formatFileSize(entry.size)} · ${timeFmt.format(Date(entry.lastModified).toInstant())}")
}

/**
 * 加强版名称消毒：拦截空名、`.`、`..`、含路径分隔符、控制字符、前后空白等，
 * 防止路径穿越（Zip Slip / 目录穿越）。返回 null 表示非法。
 */
fun sanitizeFileName(name: String): String? {
    val trimmed = name.trim()
    if (trimmed.isEmpty() || trimmed == "." || trimmed == "..") return null
    if (trimmed.contains('/') || trimmed.contains('\\')) return null
    // 控制字符（含换行）会破坏文件系统 / 列表显示
    if (trimmed.any { it.code < 0x20 || it.code == 0x7F }) return null
    return trimmed
}

/**
 * 冲突命名策略：在 [parent] 下为 [baseName] 生成不冲突的名字。
 * [mode] = OVERWRITE 时返回原名（由调用方覆盖写入）；SKIP 返回 null；RENAME 追加 -1/-2...
 */
enum class ConflictMode { OVERWRITE, SKIP, RENAME }

fun resolveConflictName(parent: File, baseName: String, mode: ConflictMode): String? {
    val target = File(parent, baseName)
    if (!target.exists()) return baseName
    return when (mode) {
        ConflictMode.OVERWRITE -> baseName
        ConflictMode.SKIP -> null
        ConflictMode.RENAME -> {
            val dot = baseName.lastIndexOf('.')
            val stem = if (dot > 0) baseName.substring(0, dot) else baseName
            val ext = if (dot > 0) baseName.substring(dot) else ""
            var counter = 1
            var candidate: File
            do {
                candidate = File(parent, "${stem}-$counter$ext")
                counter++
            } while (candidate.exists())
            candidate.name
        }
    }
}
