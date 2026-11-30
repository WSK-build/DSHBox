package com.dshbox.app.documents

import com.dshbox.app.util.PathMapper
import com.dshbox.app.util.isUnderRoot
import com.dshbox.app.util.sanitizeFileName
import java.io.File

/**
 * 容器文档根（系统文件选择器入口，消费方见 [ContainerDocumentsProvider]）的路径桥接层：
 * **guest `/root` 相对路径 → 宿主物理落点**的判定纯函数（容界校验含一次 canonical 磁盘
 * 解析），可在 JVM 单测直接覆盖（app/src/test/.../documents/）。
 *
 * ## 三段合并视图
 *
 * guest `/root` 不是单一物理目录，而是 PRoot 绑定拼成的合并视图（绑定清单见
 * sandbox-manager `SandboxProcessRunner#layeredProotPrefix`）：
 *
 * 1. `projects/...` → 活跃实例 user-data（`--bind=user-data:/root/projects`）；
 * 2. `share/<别名>/...` → 共享区宿主目录（内建 `DSHBox` + 用户全部挂载，与
 *    `shareBinds` / guest PRoot 绑定同口径）；
 * 3. 其余相对路径 → base rootfs 的 `root/` 物理目录（rootfs 自带的 `root/projects`、
 *    `root/share` 是解包占位空目录，被上两段整体覆盖，不得直读）。
 *
 * ## 暴露面与保护模型（维护者裁定）
 *
 * 暴露面为 guest `/root` 合并视图的**全部内容**（三段，含 DSH home `.dsh` / `.dsh-emergency`
 * 与主实例备份目录、含用户挂载别名）——机主要经系统文件选择器看到并读写自己的全部
 * 容器数据（对话记录、profiles、sessions、storages 等）。**无内容级门禁**：保护模型是
 * MANAGE_DOCUMENTS 系统独占 + 用户在选择器里逐次授权。
 *
 * 以下两类拒绝是**视图完整性**而非内容限制：
 * - **越权路径**：`.`、`..` 段一律拒绝（null 即「无此文档」）。
 * - **符号链接容界**（[isCanonicalWithin]）：物理落点 canonical 解析后必须仍位于所在段
 *   的宿主根（user-data / 共享区目录 / rootfs `root/`）之内——provider 的定义就是
 *   「容器 /root」，链接指向容器外是逃逸不是暴露。判定复用
 *   `util/SandboxFiles.kt` 的 `isUnderRoot`（分隔符归一 + 前缀边界），与
 *   `ShareMounts.normalizedSharePath` 同思路。
 * - **段根**（[isSegmentRoot]）：根本身、`projects`、`share`、`share/<别名>` 四类
 *   虚拟/段根拒绝 rename/delete——覆盖段根改名会打断 id→物理映射，是防坏不是防看。
 *
 * 第 1、3 段的落点判定直接实例化并复用 `util/SandboxFiles.kt` 的 [PathMapper]
 * （文件页与容器 provider 的双消费方，映射逻辑仅此一份）；share 段清单解码由调用方
 * 经 `util/ShareMounts.kt` 的 `shareBinds` 完成后传入，本层不重复解码纪律。
 */
object ContainerRoots {

    /** 文档根 id（文档 id 形如 `root:/<guest 相对路径>` 的固定前缀段）。 */
    const val ROOT_ID = "root"

    /** guest `/root/projects` 段名（→ 活跃实例 user-data）。 */
    const val PROJECTS_SEGMENT = "projects"

    /** guest `/root/share` 段名（→ 共享区命名空间，别名合并视图）。 */
    const val SHARE_SEGMENT = "share"

    /** 解析结果：虚拟根与共享区命名空间为合并视图，其余为单一物理落点。 */
    sealed interface Target {
        /** guest `/root`：三段合并视图（projects + share + rootfs 其余）。 */
        object RootView : Target

        /** guest `/root/share`：别名合并视图（内建 DSHBox + 用户全部挂载）。 */
        object ShareView : Target

        /** 三段之一的宿主物理落点（已通过 canonical 容界校验）。 */
        data class Physical(val file: File) : Target
    }

    /**
     * 虚拟/段根判定（provider 的 rename/delete 拒绝依据与 flags 收敛依据）：
     * 根本身（空路径）、`projects`、`share`、`share/<别名>` 四类——覆盖段根改名/删除
     * 会打断 id→物理映射或波及宿主目录，一律按不可变更处理。越权路径
     * （segments 校验失败）保守返回 true。
     */
    fun isSegmentRoot(guestPath: String): Boolean {
        val segments = segmentsOf(guestPath) ?: return true
        if (segments.isEmpty() || segments == listOf(PROJECTS_SEGMENT) || segments == listOf(SHARE_SEGMENT)) {
            return true
        }
        return segments.first() == SHARE_SEGMENT && segments.size == 2
    }

    /**
     * 符号链接容界判定：物理落点 canonical 解析后必须仍位于 [root]（含自身）之内。
     * provider 的定义就是「容器 /root」——链接指向容器外（宿主私有路径）按不存在处理。
     * 终点比较复用 `util/SandboxFiles.kt` 的 [isUnderRoot]（分隔符归一 + 前缀边界，
     * `…/DSHBox2` 不命中 `…/DSHBox`）；canonical 取不到（SecurityException 等罕见场景）
     * 回退绝对路径，该场景下后续 File 操作本就会失败，按不存在处理。
     */
    fun isCanonicalWithin(file: File, root: File): Boolean {
        val rootPath = runCatching { root.canonicalPath }.getOrDefault(root.absolutePath)
        val target = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        return isUnderRoot(File(rootPath), target)
    }

    /** base rootfs 中对应 guest `/root` 的物理目录（rootfs 段根与容界校验的预期根；单一构造点）。 */
    fun rootfsGuestHome(baseRoot: File): File = File(baseRoot, "root")

    /**
     * guest 相对路径（相对 `/root`，容许首尾斜杠与空串）→ 解析结果；null 表示无此文档
     * （越权路径、缺失别名、符号链接越出所在段宿主根）。容器未启动不影响本判定——
     * 宿主目录不随沙箱停机消失，存在性由调用方对返回的 [Target.Physical] 按 File 语义
     * 如实判断。
     *
     * 大小写敏感：段名与别名均按字面匹配（Android 文件系统区分大小写），
     * `Projects` 不走 projects 段而落入 rootfs 段，`dshbox` 不匹配别名 `DSHBox`。
     */
    fun resolve(
        guestPath: String,
        userDataDir: File,
        baseRoot: File,
        shareMounts: List<Pair<String, File>>,
    ): Target? {
        val segments = segmentsOf(guestPath) ?: return null
        if (segments.isEmpty()) return Target.RootView
        // 映射纪律双消费方（文件页 + 容器 provider）：projects/rootfs 两段共用 PathMapper。
        val mapper = PathMapper(sandboxRoot = baseRoot, workspaceRoot = userDataDir)
        val guestHome = rootfsGuestHome(baseRoot)
        val relative = segments.joinToString("/")
        return when (segments.first()) {
            PROJECTS_SEGMENT -> physicalWithin(
                mapper.resolvePhysical(File(guestHome, relative)),
                userDataDir,
            )
            SHARE_SEGMENT -> {
                val rest = segments.drop(1)
                if (rest.isEmpty()) return Target.ShareView
                val bind = shareMounts.lastOrNull { it.first == rest.first() } ?: return null
                physicalWithin(File(bind.second, rest.drop(1).joinToString("/")), bind.second)
            }
            else -> physicalWithin(
                mapper.resolvePhysical(File(guestHome, relative)),
                guestHome,
            )
        }
    }

    /** 落点越出所在段宿主根（符号链接指向容器外）即无此文档。 */
    private fun physicalWithin(file: File, root: File): Target.Physical? =
        if (isCanonicalWithin(file, root)) Target.Physical(file) else null

    /** 文档 id（`root:/<guest 相对路径>`；根本身为 `root:/`）。 */
    fun docIdOf(guestPath: String): String {
        val normalized = segmentsOf(guestPath)?.joinToString("/") ?: ""
        return if (normalized.isEmpty()) "$ROOT_ID:/" else "$ROOT_ID:/$normalized"
    }

    /** 文档 id → guest 相对路径；前缀不符或含越权段返回 null。 */
    fun guestPathOfDocId(documentId: String): String? {
        if (!documentId.startsWith("$ROOT_ID:")) return null
        val rest = documentId.removePrefix("$ROOT_ID:")
        if (rest.isNotEmpty() && !rest.startsWith("/")) return null
        return segmentsOf(rest.removePrefix("/"))?.joinToString("/")
    }

    /**
     * 根目录合并视图的条目名：物理 `root/` 子项（剔除被覆盖的占位段——rootfs 自带的
     * `root/projects`、`root/share` 不得直读）+ projects + share。
     */
    fun mergedRootNames(physicalRootChildren: List<String>): List<String> =
        (physicalRootChildren.filterNot { it == PROJECTS_SEGMENT || it == SHARE_SEGMENT } +
            PROJECTS_SEGMENT + SHARE_SEGMENT).sorted()

    /**
     * 共享区命名空间的可见别名（内建 DSHBox + 用户全部挂载，与绑定清单同口径；
     * 去重 + 名称排序保证列举稳定）。
     */
    fun shareAliases(shareMounts: List<Pair<String, File>>): List<String> =
        shareMounts.mapTo(LinkedHashSet()) { it.first }.sorted()

    /**
     * 父 guest 相对路径 + 展示名 → 子 guest 相对路径；展示名经既有 `sanitizeFileName`
     * 消毒，非法名（空、`.`、`..`、分隔符、控制字符）返回 null，调用方按无此文档处理。
     */
    fun childGuestPath(parentGuestPath: String, name: String): String? {
        val clean = sanitizeFileName(name) ?: return null
        return if (parentGuestPath.isEmpty()) clean else "$parentGuestPath/$clean"
    }

    /** guest 相对路径的父路径（根的父即根自身，供变更通知定位父文档）。 */
    fun parentGuestPath(guestPath: String): String {
        val index = guestPath.lastIndexOf('/')
        return if (index <= 0) "" else guestPath.substring(0, index)
    }

    /** 父子判定（纯路径比较，不做磁盘 IO）：根是任意文档的祖先；`…/DSHBox2` 不算 `…/DSHBox` 的子。 */
    fun isChildGuestPath(parentGuestPath: String, childGuestPath: String): Boolean =
        parentGuestPath.isEmpty() ||
            childGuestPath == parentGuestPath ||
            childGuestPath.startsWith("$parentGuestPath/")

    /** 段级拆分与越权校验：兼容 `/` 与 `\`（Windows 测试环境友好）；`.`、`..` 段拒绝。 */
    private fun segmentsOf(guestPath: String): List<String>? {
        val segments = guestPath.replace('\\', '/').split('/').filter { it.isNotEmpty() }
        if (segments.any { it == "." || it == ".." }) return null
        return segments
    }
}
