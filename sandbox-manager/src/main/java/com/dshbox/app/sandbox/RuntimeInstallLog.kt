package com.dshbox.app.sandbox

import com.dshbox.app.common.LogRedactor
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * 运行环境安装诊断日志（`logs/runtime-install.log`）。
 *
 * 与 `process-*.log` 分开：这里只记录「换层 / 装层」这一条链路——暂存区校验、
 * 旧 body 搬到 previous、新 body 上位（rename 还是拷贝）、失败原因与 errno。
 * 用户在「诊断与日志」页可导出本文件反馈，定位「只有个别设备装不上」一类问题。
 *
 * 约定：
 *  - 写入不抛异常（日志失败不得影响安装流程）；
 *  - 单文件 2 MB 轮转，保留一份 `.prev`，与 [SandboxProcessRunner] 的进程日志
 *    同款策略；
 *  - 内容经 [LogRedactor] 脱敏；写入前把应用 files 目录前缀折叠成 `files`，
 *    异常 message / 堆栈里的设备绝对路径不会原样进导出文件。
 */
internal object RuntimeInstallLog {

    const val FILE_NAME = "runtime-install.log"

    private const val MAX_LOG_BYTES = 2L * 1024 * 1024
    private const val MAX_STACK_LINES = 40

    private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")

    fun write(logsDir: File, message: String) = append(logsDir, message, null)

    fun write(logsDir: File, message: String, throwable: Throwable?) = append(logsDir, message, throwable)

    private fun append(logsDir: File, message: String, throwable: Throwable?) {
        runCatching {
            val logFile = File(logsDir, FILE_NAME)
            val raw = buildString {
                append('[').append(LocalDateTime.now().format(stamp)).append("] ").append(message)
                if (throwable != null) {
                    append('\n')
                    append(
                        throwable.stackTraceToString()
                            .lineSequence()
                            .take(MAX_STACK_LINES)
                            .joinToString("\n"),
                    )
                }
            }
            val line = LogRedactor.redact(stripAppFilesPrefix(raw, logsDir))
            synchronized(RuntimeInstallLog) {
                logsDir.mkdirs()
                if (logFile.length() + line.length + 2 > MAX_LOG_BYTES) {
                    val prev = File(logsDir, "$FILE_NAME.prev")
                    prev.delete()
                    logFile.renameTo(prev)
                }
                logFile.appendText(line + "\n")
            }
        }
    }

    /**
     * 把 `<appFilesDir>` 前缀折叠成 `files`：异常 message 与堆栈里的设备绝对路径
     * 不原样出现在用户可导出的日志里（[logsDir] 位于 files/ 之下）。
     */
    private fun stripAppFilesPrefix(text: String, logsDir: File): String {
        val root = logsDir.parentFile?.absolutePath?.takeIf { it.length >= 8 } ?: return text
        return text.replace(root, "files")
    }
}
