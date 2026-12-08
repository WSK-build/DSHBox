package com.dshbox.app.sandbox

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission

/**
 * 旧层/残留目录的删除。
 *
 * 为什么不直接 `deleteRecursively()`：guest 里的 PRoot "root" 实际以 App uid 落盘，
 * 但会留下 000/0500 之类权限的目录（如层内临时目录下的检查残留，
 * `du` 都报 Permission denied）。Kotlin 的递归删除在 `listFiles()` 返回 null 时
 * 把目录当作文件，`delete()` 因非空失败，最终留下删不掉的子树：
 *  - 换层时 → 目标位置非空 → rename 撞 ENOTEMPTY；
 *  - `previous/` 里的旧副本 → 下一次升级清理 previous 时再次卡住（问题只是被推迟）。
 *
 * 这里自顶向下先给目录补回 owner 的 rwx（属主仍是本 App，chmod 合法），再删。
 * 返回首个无法恢复权限的条目，供 runtime-install.log 定位（路径由日志层折叠）。
 *
 * 纯 java.io / java.nio.file，不触 Android API，可在 JVM 单测覆盖。
 */
internal object RuntimeLayerCleaner {

    data class Outcome(val deleted: Boolean, val blocker: String?)

    private val OWNER_RWX = setOf(
        PosixFilePermission.OWNER_READ,
        PosixFilePermission.OWNER_WRITE,
        PosixFilePermission.OWNER_EXECUTE,
    )

    fun delete(dir: File): Outcome {
        if (!dir.exists() && !Files.isSymbolicLink(dir.toPath())) return Outcome(deleted = true, blocker = null)
        val blocker = restoreOwnerAccess(dir)
        if (dir.deleteRecursively()) return Outcome(deleted = true, blocker = null)
        if (!dir.exists() && !Files.isSymbolicLink(dir.toPath())) return Outcome(deleted = true, blocker = null)
        return Outcome(deleted = false, blocker = blocker ?: dir.absolutePath)
    }

    /**
     * 自顶向下把目录补成 owner rwx，保证后续 `listFiles()` 能进得去。
     * 返回首个 chmod 失败的条目（删除失败时作为 blocker 上报）。
     */
    private fun restoreOwnerAccess(dir: File): String? {
        var firstFailure: String? = null

        fun walk(current: File) {
            if (!current.isDirectory || Files.isSymbolicLink(current.toPath())) return
            val perms = runCatching { Files.getPosixFilePermissions(current.toPath()) }.getOrNull()
            if (perms != null && !perms.containsAll(OWNER_RWX)) {
                val restored = runCatching {
                    Files.setPosixFilePermissions(current.toPath(), perms + OWNER_RWX)
                }.isSuccess
                if (!restored && firstFailure == null) firstFailure = current.path
            }
            // chmod 之后再列目录；仍为 null 说明属主不是本 App（chmod 也救不了）。
            current.listFiles()?.forEach { child ->
                if (child.isDirectory) walk(child)
            }
        }

        walk(dir)
        return firstFailure
    }
}
