package com.dshbox.app.documents

import android.content.ContentResolver
import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import com.dshbox.app.DshApp
import com.dshbox.app.R
import com.dshbox.app.util.ConflictMode
import com.dshbox.app.util.resolveConflictName
import com.dshbox.app.util.sanitizeFileName
import com.dshbox.app.util.shareBinds
import java.io.File
import java.io.FileNotFoundException
import java.util.Locale

/**
 * 容器工作区的系统文件选择器入口：把 guest `/root` 下的「包」整体呈现为
 * 一个独立文档根，外部应用（MT 管理器等）经 SAF 浏览与读写容器内授权目录。
 *
 * ## 暴露面与保护模型（维护者裁定）
 *
 * 单一根，文档 id 形如 `root:/<guest 相对路径>`（见 [ContainerRoots]）；根条目名复用
 * `@string/app_name`、图标复用品牌图标（与 manifest `android:icon` 同源），不新增词条。
 * 暴露面为 guest `/root` 合并视图的**全部内容**（三段：projects 段 = 活跃实例 user-data、
 * share 段 = 内建 DSHBox + 用户全部挂载、rootfs `root/` 段 = guest home 其余文件，含
 * DSH home `.dsh` / `.dsh-emergency` 与主实例备份目录）——机主要在选择器里看到并
 * 读写自己的全部容器数据。**无内容级门禁**：保护模型是 MANAGE_DOCUMENTS 系统独占 +
 * 用户在选择器里逐次授权。
 *
 * 以下两类拒绝是**视图完整性**而非内容限制（[FileNotFoundException] 是 SAF 契约的
 * 标准失败信号，不会卡死选择器）：
 * - 虚拟/段根（根本身、projects、share、share/<别名>）拒绝 rename/delete
 *   （[ContainerRoots.isSegmentRoot]——覆盖段根改名会打断 id→物理映射，是防坏不是防看）；
 * - 符号链接越出所在段宿主根按无此文档（[ContainerRoots.isCanonicalWithin]——
 *   provider 的定义就是「容器 /root」，链接指向容器外是逃逸不是暴露）。
 *
 * 根常驻（宿主目录不随沙箱停机消失），bind 段缺失仅影响对应子树。
 *
 * ## 路径桥接与复用边界
 *
 * guest 相对路径 → 宿主 File 的判定整体委托 [ContainerRoots.resolve]：projects/rootfs
 * 两段共用 `util/SandboxFiles.kt` 的 `PathMapper`（文件页同源，映射逻辑仅此一份）；
 * share 段清单经 `util/ShareMounts.kt` 的 `shareBinds` 解码后传入（内建 DSHBox +
 * 用户挂载全量，与 guest PRoot 绑定同口径）。活跃槽位经
 * `AppContainer.sandboxConfig.userDataDir` 取工作区根——双槽共享同一物理 user-data，
 * 活跃槽仅决定其内 home 叶子（`.dsh` / `.dsh-emergency`），故根的宿主落点不随槽切换；
 * 若未来物理根分槽，仅需调整此取值处。
 *
 * ## 模块边界
 *
 * 本文件与其同目录文件自包含（无其他模块依赖本目录）；整体移除即回到无 provider
 * 状态，manifest 中的注册条目是唯一的外部接线。
 */
class ContainerDocumentsProvider : DocumentsProvider() {

    /** 与 manifest 注册值一致（沿用 FileProvider 的既有硬编码风格，无构建变体后缀）。 */
    private val authority = AUTHORITY

    // region SAF 契约：根与文档查询

    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<String>?): Cursor {
        val env = env() ?: return MatrixCursor(emptyArray<String>())
        val columns = projection?.filter { it in ROOT_COLUMNS } ?: DEFAULT_ROOT_PROJECTION
        val cursor = MatrixCursor(columns.toTypedArray())
        // 根提示语省略；root 物理目录（base rootfs 的 root/）缺失时不承诺根级新建；
        // 实现 isChildDocument，按契约同时宣告 FLAG_SUPPORTS_IS_CHILD。
        val rootDir = ContainerRoots.rootfsGuestHome(env.baseRoot)
        val flags = Root.FLAG_LOCAL_ONLY or Root.FLAG_SUPPORTS_IS_CHILD or
            (if (rootDir.isDirectory && rootDir.canWrite()) Root.FLAG_SUPPORTS_CREATE else 0)
        cursor.addRow(
            columns.map { column ->
                when (column) {
                    Root.COLUMN_ROOT_ID -> ContainerRoots.ROOT_ID
                    Root.COLUMN_DOCUMENT_ID -> ContainerRoots.docIdOf("")
                    Root.COLUMN_TITLE -> env.rootTitle
                    // 根图标：品牌图标资源 id，系统选择器到本包解析（真机实证缺图标即此列）。
                    Root.COLUMN_ICON -> R.mipmap.brand_icon
                    Root.COLUMN_FLAGS -> flags
                    else -> null
                }
            },
        )
        return cursor
    }

    override fun queryDocument(documentId: String, projection: Array<String>?): Cursor {
        val env = env() ?: throw FileNotFoundException("provider context unavailable")
        val row = documentRow(env, documentId) ?: throw FileNotFoundException(documentId)
        return documentCursor(projection, listOf(row))
    }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<String>?,
        sortOrder: String?,
    ): Cursor {
        val env = env() ?: throw FileNotFoundException("provider context unavailable")
        val parentGuest = ContainerRoots.guestPathOfDocId(parentDocumentId)
            ?: throw FileNotFoundException(parentDocumentId)
        val target = ContainerRoots.resolve(parentGuest, env.userDataDir, env.baseRoot, env.binds)
            ?: throw FileNotFoundException(parentDocumentId)
        val rows = when (target) {
            ContainerRoots.Target.RootView -> {
                val physicalNames = runCatching {
                    ContainerRoots.rootfsGuestHome(env.baseRoot).list()
                }.getOrNull()?.asList().orEmpty()
                ContainerRoots.mergedRootNames(physicalNames).mapNotNull { name ->
                    documentRow(env, ContainerRoots.docIdOf(name))
                }
            }
            ContainerRoots.Target.ShareView ->
                ContainerRoots.shareAliases(env.binds).mapNotNull { alias ->
                    documentRow(env, ContainerRoots.docIdOf("share/$alias"))
                }
            is ContainerRoots.Target.Physical -> {
                val children = runCatching { target.file.listFiles() }.getOrNull().orEmpty()
                children.mapNotNull { child ->
                    val childGuest = ContainerRoots.childGuestPath(parentGuest, child.name)
                        ?: return@mapNotNull null
                    documentRow(env, ContainerRoots.docIdOf(childGuest))
                }
            }
        }
        // 简单排序（名称；对齐 SandboxFiles 的 Locale.US 约定），忽略调用方 sortOrder，
        // 不引入索引。
        return documentCursor(projection, rows.sortedBy { it.displayName.lowercase(Locale.US) })
    }

    // endregion

    // region SAF 契约：文件读写

    override fun openDocument(
        documentId: String,
        mode: String,
        signal: CancellationSignal?,
    ): ParcelFileDescriptor {
        // resolvePhysical 经 ContainerRoots.resolve 的容界判定——越出所在段宿主根的
        // 符号链接按无此文档拒绝。
        val file = resolvePhysical(documentId)
        if (file.isDirectory) throw FileNotFoundException("document is a directory: $documentId")
        val modeBits = ParcelFileDescriptor.parseMode(mode)
        if (modeBits and ParcelFileDescriptor.MODE_READ_ONLY != 0 && !file.exists()) {
            throw FileNotFoundException(documentId)
        }
        // 大文件走 ParcelFileDescriptor.open 的 MODE 位读写（零拷贝 fd 直通内核）。
        return ParcelFileDescriptor.open(file, modeBits)
    }

    override fun createDocument(
        parentDocumentId: String,
        mimeType: String,
        displayName: String,
    ): String {
        val env = env() ?: throw FileNotFoundException("provider context unavailable")
        val parentGuest = ContainerRoots.guestPathOfDocId(parentDocumentId)
            ?: throw FileNotFoundException(parentDocumentId)
        val parentPhys = when (
            val target = ContainerRoots.resolve(parentGuest, env.userDataDir, env.baseRoot, env.binds)
        ) {
            // 根级新建落在 base rootfs 的 root/ 物理目录（rootfs 段的根）。
            ContainerRoots.Target.RootView -> ContainerRoots.rootfsGuestHome(env.baseRoot)
            // 命名空间壳只读（与 guest 内 /root/share 同口径），拒绝直建；
            // projects 段根（user-data 物理目录）可正常新建，无断链面。
            ContainerRoots.Target.ShareView -> throw FileNotFoundException(parentDocumentId)
            is ContainerRoots.Target.Physical -> target.file
            // 越权路径 / 缺失别名 / 越界符号链接：父文档不存在。
            null -> throw FileNotFoundException(parentDocumentId)
        }
        if (!parentPhys.isDirectory) throw FileNotFoundException(parentDocumentId)
        val cleanName = sanitizeFileName(displayName)
            ?: throw FileNotFoundException("invalid display name: $displayName")
        // 冲突命名复用既有策略（RENAME 追加序号），不覆盖既有内容。
        val freeName = resolveConflictName(parentPhys, cleanName, ConflictMode.RENAME)
            ?: throw FileNotFoundException("cannot create: $cleanName")
        val childGuest = ContainerRoots.childGuestPath(parentGuest, freeName)
            ?: throw FileNotFoundException("invalid display name: $displayName")
        val target = File(parentPhys, freeName)
        val created = if (mimeType == DocumentsContract.Document.MIME_TYPE_DIR) {
            target.mkdir()
        } else {
            target.createNewFile()
        }
        if (!created) throw FileNotFoundException("cannot create: $freeName")
        notifyChildrenChanged(parentDocumentId)
        return ContainerRoots.docIdOf(childGuest)
    }

    override fun renameDocument(documentId: String, displayName: String): String {
        // 段根（根本身 / projects / share / share/<别名>）不可改名：覆盖段根改名会
        // 断开 id→物理映射，虚拟根无物理落点。
        val guest = ContainerRoots.guestPathOfDocId(documentId) ?: throw FileNotFoundException(documentId)
        if (ContainerRoots.isSegmentRoot(guest)) {
            throw FileNotFoundException("cannot rename segment root: $documentId")
        }
        val file = resolvePhysical(documentId)
        val cleanName = sanitizeFileName(displayName)
            ?: throw FileNotFoundException("invalid display name: $displayName")
        val parent = file.parentFile ?: throw FileNotFoundException(documentId)
        val freeName = resolveConflictName(parent, cleanName, ConflictMode.RENAME)
            ?: throw FileNotFoundException("cannot rename to: $cleanName")
        val childGuest = ContainerRoots.childGuestPath(ContainerRoots.parentGuestPath(guest), freeName)
            ?: throw FileNotFoundException("invalid display name: $displayName")
        if (!file.renameTo(File(parent, freeName))) {
            throw FileNotFoundException("rename failed: $documentId")
        }
        notifyChildrenChanged(ContainerRoots.docIdOf(ContainerRoots.parentGuestPath(guest)))
        return ContainerRoots.docIdOf(childGuest)
    }

    override fun deleteDocument(documentId: String) {
        // 段根不可删除：projects 段根即宿主 user-data、share/<别名> 根即共享区宿主目录，
        // 即使为空也不得经本面删除；虚拟根无物理落点。
        val guest = ContainerRoots.guestPathOfDocId(documentId) ?: throw FileNotFoundException(documentId)
        if (ContainerRoots.isSegmentRoot(guest)) {
            throw FileNotFoundException("cannot delete segment root: $documentId")
        }
        val file = resolvePhysical(documentId)
        // 目录按 File.delete 语义仅在空时成功，与选择器对删除的预期一致。
        if (!file.delete()) throw FileNotFoundException("delete failed: $documentId")
        notifyChildrenChanged(ContainerRoots.docIdOf(ContainerRoots.parentGuestPath(guest)))
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        val parent = ContainerRoots.guestPathOfDocId(parentDocumentId) ?: return false
        val child = ContainerRoots.guestPathOfDocId(documentId) ?: return false
        return ContainerRoots.isChildGuestPath(parent, child)
    }

    // endregion

    // region 桥接与行组装

    /**
     * 一次查询的容器环境（每次现取，活跃槽 / 挂载清单变化即时生效）。
     * binds 为 `shareBinds` 的全量清单（内建 DSHBox + 用户全部挂载，与 guest PRoot 绑定
     * 同口径）——share 段完整暴露，用户挂载与内建别名同等可见可读写。
     * AppContainer 不可达时回退与文件页同约定的物理路径（主进程正常创建后不会走到）。
     */
    private fun env(): ContainerEnv? {
        val ctx = context ?: return null
        val app = runCatching { ctx.applicationContext as? DshApp }.getOrNull()
        val userDataDir = runCatching { app?.container?.sandboxConfig?.userDataDir }.getOrNull()
            ?: File(ctx.filesDir, "user-data")
        val baseRoot = File(ctx.filesDir, "runtime/runtime-current/base").takeIf { it.isDirectory }
            // 旧装机的单 bundle 目录回退（与文件页同约定；provider 只读，不代建目录）。
            ?: File(ctx.filesDir, "runtime/runtime-current/debian")
        val binds = runCatching { shareBinds(ctx) }.getOrDefault(emptyList())
        return ContainerEnv(userDataDir, baseRoot, binds, ctx.getString(R.string.app_name))
    }

    private class ContainerEnv(
        val userDataDir: File,
        val baseRoot: File,
        /** 共享区绑定全量清单（别名 → 宿主目录），与 guest PRoot 绑定同口径。 */
        val binds: List<Pair<String, File>>,
        val rootTitle: String,
    )

    /** 文档 id → 物理落点；虚拟目录（根 / 共享区命名空间）与越界符号链接按无文件处理。 */
    private fun resolvePhysical(documentId: String): File {
        val env = env() ?: throw FileNotFoundException("provider context unavailable")
        val guestPath = ContainerRoots.guestPathOfDocId(documentId)
            ?: throw FileNotFoundException(documentId)
        return when (
            val target = ContainerRoots.resolve(guestPath, env.userDataDir, env.baseRoot, env.binds)
        ) {
            is ContainerRoots.Target.Physical -> target.file
            else -> throw FileNotFoundException(documentId)
        }
    }

    /**
     * 单文档行；目标无对应落点或物理文件缺失（含 bind 段缺失的子树、越界符号链接）
     * 如实返回 null。
     */
    private fun documentRow(env: ContainerEnv, documentId: String): DocumentRow? {
        val guestPath = ContainerRoots.guestPathOfDocId(documentId) ?: return null
        return when (
            val target = ContainerRoots.resolve(guestPath, env.userDataDir, env.baseRoot, env.binds)
        ) {
            ContainerRoots.Target.RootView -> DocumentRow(
                documentId, env.rootTitle, DocumentsContract.Document.MIME_TYPE_DIR, 0L, 0L,
                // 根级新建走 base rootfs 的 root/ 物理目录，可写才承诺；不给删除/改位
                // （根本身不可 rename/delete）。
                if (ContainerRoots.rootfsGuestHome(env.baseRoot).canWrite()) {
                    DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE
                } else {
                    0
                },
            )
            ContainerRoots.Target.ShareView -> DocumentRow(
                documentId, ContainerRoots.SHARE_SEGMENT, DocumentsContract.Document.MIME_TYPE_DIR,
                0L, 0L, 0,
            )
            is ContainerRoots.Target.Physical -> {
                val file = target.file
                if (!file.exists()) return null
                val isDirectory = file.isDirectory
                val writable = file.canWrite()
                // flags 不以文件系统权限位冒充授权：段根（projects / share/<别名>）
                // 可在其下新建，但不给 DELETE/RENAME 位（本 provider 对段根拒绝改名/删除）。
                val segmentRoot = ContainerRoots.isSegmentRoot(guestPath)
                var flags = 0
                if (isDirectory && writable) {
                    flags = flags or DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE
                }
                if (!isDirectory && writable) {
                    flags = flags or DocumentsContract.Document.FLAG_SUPPORTS_WRITE
                }
                if (writable && !segmentRoot) {
                    flags = flags or (DocumentsContract.Document.FLAG_SUPPORTS_DELETE or
                        DocumentsContract.Document.FLAG_SUPPORTS_RENAME)
                }
                DocumentRow(
                    documentId,
                    // 展示名取 guest 路径叶（projects 段的物理根名是 user-data、share 段是宿主目录名，均非 guest 侧名）。
                    guestPath.substringAfterLast('/'),
                    if (isDirectory) {
                        DocumentsContract.Document.MIME_TYPE_DIR
                    } else {
                        mimeTypeOf(file)
                    },
                    if (isDirectory) 0L else file.length(),
                    file.lastModified(),
                    flags,
                )
            }
            // 越权路径 / 缺失别名 / 越界符号链接：无此文档。
            null -> null
        }
    }

    private fun documentCursor(projection: Array<String>?, rows: List<DocumentRow>): Cursor {
        val columns = projection?.filter { it in DOCUMENT_COLUMNS } ?: DEFAULT_DOCUMENT_PROJECTION
        val cursor = MatrixCursor(columns.toTypedArray())
        for (row in rows) {
            cursor.addRow(
                columns.map { column ->
                    when (column) {
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID -> row.documentId
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME -> row.displayName
                        DocumentsContract.Document.COLUMN_MIME_TYPE -> row.mimeType
                        DocumentsContract.Document.COLUMN_SIZE -> row.size
                        DocumentsContract.Document.COLUMN_LAST_MODIFIED -> row.lastModified
                        DocumentsContract.Document.COLUMN_FLAGS -> row.flags
                        else -> null
                    }
                },
            )
        }
        return cursor
    }

    private class DocumentRow(
        val documentId: String,
        val displayName: String,
        val mimeType: String,
        val size: Long,
        val lastModified: Long,
        val flags: Int,
    )

    /** 目录变更通知：父子两处 URI（客户端列举与单文档查询各订阅其一）。 */
    private fun notifyChildrenChanged(parentDocumentId: String) {
        val resolver: ContentResolver = context?.contentResolver ?: return
        runCatching {
            resolver.notifyChange(
                DocumentsContract.buildChildDocumentsUri(authority, parentDocumentId), null,
            )
            resolver.notifyChange(
                DocumentsContract.buildDocumentUri(authority, parentDocumentId), null,
            )
        }
    }

    /** 文件 MIME：按扩展名映射，未知回退通用二进制流。 */
    private fun mimeTypeOf(file: File): String {
        val extension = file.extension.lowercase(Locale.US)
        if (extension.isEmpty()) return DEFAULT_FILE_MIME
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: DEFAULT_FILE_MIME
    }

    // endregion

    private companion object {
        /** manifest 中注册的 authority（选择器按此寻址）。 */
        const val AUTHORITY = "com.dshbox.app.container-documents"

        private const val DEFAULT_FILE_MIME = "application/octet-stream"

        private val DEFAULT_ROOT_PROJECTION = listOf(
            Root.COLUMN_ROOT_ID,
            Root.COLUMN_DOCUMENT_ID,
            Root.COLUMN_TITLE,
            Root.COLUMN_ICON,
            Root.COLUMN_FLAGS,
        )

        private val DEFAULT_DOCUMENT_PROJECTION = listOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_FLAGS,
        )

        private val ROOT_COLUMNS = DEFAULT_ROOT_PROJECTION.toSet()

        private val DOCUMENT_COLUMNS = DEFAULT_DOCUMENT_PROJECTION.toSet()
    }
}
