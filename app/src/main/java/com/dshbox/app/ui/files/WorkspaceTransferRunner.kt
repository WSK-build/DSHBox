package com.dshbox.app.ui.files

import android.content.Context
import android.content.res.Resources
import com.dshbox.app.R
import com.dshbox.app.common.AppResult
import com.dshbox.app.common.DshInstance
import com.dshbox.app.common.UiText
import com.dshbox.app.instance.InstanceOpState
import com.dshbox.app.sandbox.DshState
import com.dshbox.app.sandbox.SandboxManager
import com.dshbox.app.util.BackgroundOps
import com.dshbox.app.util.FileOps
import com.dshbox.app.util.ShareArea
import com.dshbox.app.util.WorkspaceTransfer
import com.dshbox.app.util.formatFileSize
import com.dshbox.instance.InstanceRegistry
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 整个工作区的导入模式。 */
internal enum class WorkspaceImportMode {
    /** 覆盖：暂存内容整体替换工作区。 */
    OVERWRITE,

    /** 增量：目录递归合并，同名不同内容者改名让位。 */
    INCREMENTAL,
}

/**
 * 整个工作区的导入 / 导出编排。
 *
 * ## 取消语义
 *
 * 取消**不使用协程取消**，而是一个显式标记（[cancelRequested]）：
 * - 导出与解包阶段检查该标记，命中即中止并清理临时物；
 * - 进入「移动子项」事务后**不再响应取消**——事务必须走完（成功或回滚），
 *   否则工作区会停在半替换状态。
 *
 * ## 并发
 *
 * - 自身用 [running] 标记防重入；
 * - 导入与实例操作（切换 / 重置 / 还原备份）共用 [InstanceOpState] 那把锁：
 *   `tryBegin(WORKSPACE_TRANSFER)` 失败即拒绝本次点击；
 * - 整个操作由 [BackgroundOps] 包住，阻止设置页清理并发删除暂存区。
 */
internal class WorkspaceTransferRunner(
    private val context: Context,
    private val scope: CoroutineScope,
    private val sandboxManager: SandboxManager,
    private val instanceRegistry: InstanceRegistry,
    /** 工作区根（宿主 `filesDir/user-data`，guest 侧 `/root/projects`）。 */
    private val userDataDir: File,
    /** 共享区宿主根（`ShareArea.hostRoot()`）。 */
    private val shareRoot: File,
    /** 取当前语言的资源（应用内切语言后需取最新）。 */
    private val resourcesProvider: () -> Resources,
    private val onProgress: (ProgressUi) -> Unit,
    private val onClearProgress: () -> Unit,
    private val onToast: (String) -> Unit,
    private val onError: (String) -> Unit,
    /** 导入完成后刷新文件列表（工作区内容已被整体替换 / 合并）。 */
    private val onRefresh: () -> Unit,
    /** 未授权公共存储时引导授权（调用方负责跳系统设置页）。 */
    private val requestShareAccess: () -> Unit,
) {

    private companion object {
        const val TAG = "WorkspaceTransfer"
    }

    /** 运行中标记（防重入）。 */
    val running = AtomicBoolean(false)

    /** 取消请求标记（导出 / 解包阶段生效；事务阶段忽略）。 */
    private val cancelRequested = AtomicBoolean(false)

    /** 当前是否处于「可取消」阶段（导出 / 解包；事务阶段不可取消）。 */
    private val cancellable = AtomicBoolean(false)

    /** 备份目录（共享区宿主根下）。 */
    private fun backupDir(): File = WorkspaceTransfer.backupDirOf(shareRoot)

    /**
     * 请求取消。
     *
     * 返回 true = 取消已被受理（当前处于导出 / 解包阶段，会真的中止）；
     * 返回 false = 当前处于事务写入阶段，**不可取消**（必须走完或回滚），
     * 调用方据此给用户明确反馈而不是静默无反应。
     */
    fun requestCancel(): Boolean {
        if (!cancellable.get()) return false
        cancelRequested.set(true)
        return true
    }

    /** 列出备份目录里的工作区压缩包（时间倒序）。 */
    fun listArchives(): List<WorkspaceTransfer.WorkspaceArchive> =
        WorkspaceTransfer.listWorkspaceArchives(backupDir())

    // ---------------- 导出 ----------------

    /** 导出整个工作区到共享区备份目录。 */
    fun exportWorkspace() {
        if (!running.compareAndSet(false, true)) {
            onToast(text(R.string.files_workspace_busy))
            return
        }
        cancelRequested.set(false)
        scope.launch {
            var errorMessage: String? = null
            var lockTaken = false
            var cancelled = false
            try {
                BackgroundOps.begin()
                if (!ensureShareAccess()) return@launch
                // 与实例操作互斥：导出读的是工作区，实例操作（切换 / 重置 / 还原备份）
                // 会整体改写它，两者并发会导出到一半被换掉的内容。
                if (!InstanceOpState.tryBegin(InstanceOpState.Kind.WORKSPACE_TRANSFER)) {
                    errorMessage = text(R.string.files_workspace_busy)
                    return@launch
                }
                lockTaken = true
                val dir = backupDir()
                if (!dir.exists() && !dir.mkdirs()) {
                    errorMessage = text(R.string.files_workspace_not_writable)
                    return@launch
                }
                if (!ShareArea.isWritableDir(dir)) {
                    errorMessage = text(R.string.files_workspace_not_writable)
                    return@launch
                }
                // 目标卷剩余空间预检：tar.gz 体积不会超过原始字节数，用原始大小做保守下界。
                val need = workspaceBytes()
                val usable = dir.usableSpace
                if (need > 0L && usable in 1 until need) {
                    errorMessage = text(
                        R.string.files_workspace_no_space,
                        formatFileSize(need),
                        formatFileSize(usable),
                    )
                    return@launch
                }
                val target = File(dir, WorkspaceTransfer.archiveNameOf())
                showProgress(R.string.files_workspace_progress_export)
                // 导出阶段可取消。
                cancellable.set(true)
                withContext(Dispatchers.IO) {
                    WorkspaceTransfer.exportWorkspace(userDataDir, target) { done, total ->
                        if (cancelRequested.get()) throw TransferCancelled()
                        onProgress(
                            ProgressUi(
                                active = true,
                                stage = UiText.Res(R.string.files_workspace_progress_export),
                                done = done,
                                total = total,
                            ),
                        )
                    }
                }
                cancellable.set(false)
                onClearProgress()
                onToast(text(R.string.files_workspace_export_done, target.name))
            } catch (e: TransferCancelled) {
                cancellable.set(false)
                cancelled = true
                onClearProgress()
                onToast(text(R.string.files_progress_cancelled))
            } catch (e: CancellationException) {
                // 协程取消（离开页面等）：**不能**报成「导出失败」。
                // 半成品 .part 已由 exportWorkspace 自行清理。
                cancellable.set(false)
                cancelled = true
                onClearProgress()
                onToast(text(R.string.files_progress_cancelled))
                throw e
            } catch (e: Exception) {
                cancellable.set(false)
                onClearProgress()
                errorMessage = text(
                    R.string.files_export_failed,
                    e.message ?: text(R.string.error_unknown),
                )
            } finally {
                cancellable.set(false)
                if (lockTaken) {
                    if (cancelled) InstanceOpState.finishCancelled()
                    else InstanceOpState.finish(errorMessage == null)
                }
                BackgroundOps.end()
                running.set(false)
            }
            errorMessage?.let { onError(it) }
        }
    }

    // ---------------- 导入 ----------------

    /**
     * 导入指定的工作区压缩包。
     *
     * 流程：权限校验 → 解包到 `cacheDir` 专用暂存目录 → **空包防护** → 停 DSH →
     * 应用（覆盖 / 增量）→ 需要时重启 DSH → 清理暂存。事务阶段不响应取消。
     *
     * ## 取消与 DSH 状态
     *
     * - 事务段本身不可取消；但**协程取消**（离开页面）可能在外层到达；
     *   此时若 apply 已完成 → 按**成功**处理（提示导入完成，不报失败）；
     *   若 apply 未完成 → 工作区已由 apply 内部回滚，同样按「已取消」口径提示。
     * - 任何路径下只要**我们停过 DSH**，就必须在 finally 里 best-effort 重启
     *   （失败只记日志），否则 DSH 会一直停着。
     */
    fun importWorkspace(archive: File, mode: WorkspaceImportMode) {
        if (!running.compareAndSet(false, true)) {
            onToast(text(R.string.files_workspace_busy))
            return
        }
        cancelRequested.set(false)
        scope.launch {
            var staging: File? = null
            var lockTaken = false
            var errorMessage: String? = null
            var dshWasRunning = false
            // 我们是否停过 DSH（决定 finally 里要不要重启）。
            var dshStoppedByUs = false
            // apply 是否已经完成（决定协程取消到达时按成功还是取消处理）。
            var applyDone = false
            // 本次操作是否被取消（取消不算成功）。
            var cancelled = false
            // 已放入工作区的条目数（取消分支也要用它报完成数）。
            var applied = 0
            try {
                BackgroundOps.begin()
                if (!ensureShareAccess()) return@launch
                if (!archive.isFile) {
                    errorMessage = text(R.string.files_workspace_archive_missing)
                    return@launch
                }
                if (!WorkspaceTransfer.isGzip(archive)) {
                    errorMessage = text(R.string.files_workspace_archive_invalid)
                    return@launch
                }
                // 与实例操作互斥：整体替换 `.dsh` 不能与切换 / 重置 / 还原并发。
                if (!InstanceOpState.tryBegin(InstanceOpState.Kind.WORKSPACE_TRANSFER)) {
                    errorMessage = text(R.string.files_workspace_busy)
                    return@launch
                }
                lockTaken = true
                staging = File(context.cacheDir, "workspace-import-${System.currentTimeMillis()}")
                staging.mkdirs()
                showProgress(R.string.files_workspace_progress_extract)
                // 解包阶段可取消。
                cancellable.set(true)
                val extracted = withContext(Dispatchers.IO) {
                    WorkspaceTransfer.extractWorkspaceArchive(archive, staging) { done, total ->
                        if (cancelRequested.get()) throw TransferCancelled()
                        onProgress(
                            ProgressUi(
                                active = true,
                                stage = UiText.Res(R.string.files_workspace_progress_extract),
                                done = done,
                                total = total,
                            ),
                        )
                    }
                }
                cancellable.set(false)
                // 空包 / 全跳过包 / 纯目录包 → 当作无效归档，**此时还没停 DSH**。
                if (extracted.entryCount == 0 || !extracted.hasPayload) {
                    errorMessage = text(R.string.files_workspace_archive_invalid)
                    return@launch
                }
                // 事务阶段：不再响应取消，必须走完（成功或回滚）。
                showProgress(R.string.files_workspace_progress_apply)
                dshWasRunning = dshIsActive()
                if (dshWasRunning) {
                    sandboxManager.stopDsh()
                    dshStoppedByUs = true
                }
                var partialFailures = 0
                withContext(Dispatchers.IO) {
                    when (mode) {
                        WorkspaceImportMode.OVERWRITE -> {
                            val result = WorkspaceTransfer.applyOverwrite(staging, userDataDir)
                            // 回滚目录删不净 → 只记日志，**不判导入失败**（数据已成功替换）。
                            result.rollbackResidue?.let {
                                android.util.Log.w(TAG, "workspace import rollback residue: $it")
                            }
                            applied = result.applied
                        }

                        WorkspaceImportMode.INCREMENTAL -> {
                            val merged = WorkspaceTransfer.applyIncremental(staging, userDataDir)
                            applied = merged.moved + merged.renamed
                            partialFailures = merged.failed
                        }
                    }
                    // 「已落地」标记放在块**末尾**：块内无挂起点，协程取消只会在边界
                    // 投递，因此不会把已经写成功的一次导入误判成取消。
                    applyDone = true
                }
                // 导入前 DSH 在跑才重启；ERROR / STOPPED / UNINITIALIZED 不动。
                if (dshWasRunning) {
                    // 切回主实例后再启动：活跃槽是应急实例时，工作区里的 `.dsh-emergency`
                    // 刚被整体替换过，对着它启动会拿到不一致的 home。
                    //
                    // 整段包在 NonCancellable 里：协程已取消时，suspend 调用会在第一个
                    // 挂起点抛 CancellationException —— 那样 DSH 会一直停着。
                    // 恢复进程状态不属于「可取消的用户操作」。
                    withContext(NonCancellable) {
                        instanceRegistry.switchTo(DshInstance.MAIN)
                        when (val started = sandboxManager.startDsh()) {
                            is AppResult.Failure -> errorMessage = text(
                                R.string.files_workspace_dsh_restart_failed,
                                started.error.message ?: text(R.string.error_unknown),
                            )

                            else -> Unit
                        }
                    }
                    dshStoppedByUs = false
                }
                onClearProgress()
                onToast(text(R.string.files_workspace_import_done, applied))
                // 工作区内容已被替换 / 合并 → 刷新文件列表。
                onRefresh()
                // 增量允许部分已应用，但必须**如实**报错（用户文件一个都不删）。
                if (partialFailures > 0) {
                    errorMessage = text(R.string.files_workspace_partial_failure, partialFailures)
                }
            } catch (e: TransferCancelled) {
                cancellable.set(false)
                cancelled = true
                onClearProgress()
                onToast(text(R.string.files_progress_cancelled))
            } catch (e: CancellationException) {
                // 协程取消（离开页面等）：**不能**报成「导入失败」。
                // apply 已完成 → 按成功处理；未完成 → 工作区已由 apply 内部回滚。
                cancellable.set(false)
                cancelled = true
                onClearProgress()
                if (applyDone) {
                    // 导入已落地：按成功记账，不计入取消。
                    cancelled = false
                    onToast(text(R.string.files_workspace_import_done, applied))
                    onRefresh()
                } else {
                    onToast(text(R.string.files_progress_cancelled))
                }
                throw e
            } catch (e: Exception) {
                cancellable.set(false)
                onClearProgress()
                errorMessage = text(
                    R.string.files_import_failed,
                    e.message ?: text(R.string.error_unknown),
                )
            } finally {
                cancellable.set(false)
                staging?.let { WorkspaceTransfer.deleteTreeNoFollow(it) }
                // 我们停过 DSH 就必须重启（失败只记日志，不覆盖主错误信息）。
                //
                // **必须包在 NonCancellable 里**：协程已取消时，suspend 调用会在第一个
                // 挂起点抛 CancellationException——那样 DSH 会一直停着，用户只能手动
                // 重启。恢复进程状态不属于「可取消的用户操作」。
                if (dshStoppedByUs) {
                    withContext(NonCancellable) {
                        runCatching { sandboxManager.startDsh() }
                            .onFailure {
                                android.util.Log.w(TAG, "dsh restart after failed import: ${it.message}")
                            }
                    }
                }
                // 取消不算成功：用 finishCancelled 记「cancelled」，不误报为完成。
                if (lockTaken) {
                    if (cancelled) InstanceOpState.finishCancelled()
                    else InstanceOpState.finish(errorMessage == null)
                }
                BackgroundOps.end()
                running.set(false)
            }
            errorMessage?.let { onError(it) }
        }
    }

    // ---------------- 内部 ----------------

    /** 内部用的「已取消」信号（不与协程取消混用，避免打断事务）。 */
    private class TransferCancelled : Exception("cancelled")

    /** 公共存储读写能力：未授权时引导授权并中止本次点击（不伪造成功）。 */
    private fun ensureShareAccess(): Boolean {
        if (ShareArea.hasAccess(context)) return true
        requestShareAccess()
        return false
    }

    /** DSH 是否处于活动态（STARTING / RUNNING / READY）。 */
    private fun dshIsActive(): Boolean = when (sandboxManager.dshState.value) {
        DshState.STARTING, DshState.RUNNING, DshState.READY -> true
        else -> false
    }

    /** 工作区里普通文件的总字节（不跟随软链）。 */
    private fun workspaceBytes(): Long = runCatching {
        FileOps.totalSize(userDataDir)
    }.getOrDefault(0L)

    private fun showProgress(stageRes: Int) {
        onProgress(
            ProgressUi(
                active = true,
                stage = UiText.Res(stageRes),
                done = 0L,
                total = -1L,
            ),
        )
    }

    private fun text(resId: Int, vararg args: Any): String =
        resourcesProvider().getString(resId, *args)
}
