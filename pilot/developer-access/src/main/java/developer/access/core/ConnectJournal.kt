package developer.access.core

import java.io.File

/**
 * ADB 无线连接目标日志：每行一个 `ip:port`，恢复时逐条重发 `adb connect`。
 *
 * ## 设计背景
 *
 * adb server 是独立进程，**不跨重启持久化连接目标**——沙箱或应用重启后，即使重新
 * 启动 server，曾通过 `adb connect` 连接的设备也不会自动恢复（已配对不等于在线）。
 * 在宿主侧记录连接目标，恢复流程才能重新连接这些设备。
 *
 * ## 记录规则
 *
 * - **追加**：宿主 connect 成功（输出判定为已连接）时追加一条；
 * - **清空**：用户显式执行“断开全部”成功后清空；
 * - **移除**：恢复流程判定输出命中**确定性失败信号**（[shouldPrune]：connection
 *   refused / no route to host / failed to connect）时移除——无线调试端口轮换后
 *   旧端口不会恢复，保留日志只会让每次重启重复连接失效端口；
 * - **保留**：暂时性失败（超时/协议错误/认证未完成）、进程崩溃等其他路径均不修改日志；
 * - 恢复时**只执行有限重试并如实记录结果**，不虚报成功。
 *
 * ## 容错
 *
 * 文件可能因进程终止只写入一半，或被手工编辑：解析时仅接受整行合法的 `host:port`，
 * 跳过异常行并对重复行去重——单行损坏不得导致整体恢复失败。追加时先按解析结果
 * 去重，保证同一目标至多一条。
 */
object ConnectJournal {

    /** 单行是否为合法的连接目标（host 非空、端口在可绑定范围）。 */
    fun isValidTarget(raw: String): Boolean {
        val text = raw.trim()
        if (text.isEmpty()) return false
        val host = text.substringBeforeLast(':', "")
        val port = text.substringAfterLast(':', "").toIntOrNull() ?: return false
        return host.isNotBlank() && port in 1..65535
    }

    /**
     * 解析日志全文：跳过坏行、去重（保序，首次出现的位置为准）。
     *
     * 与追加共用同一套合法性判定，保证"写进去的"与"读出来的"始终一致。
     */
    fun parse(text: String): List<String> {
        val seen = LinkedHashSet<String>()
        for (line in text.lineSequence()) {
            val target = line.trim()
            if (target.isEmpty() || !isValidTarget(target)) continue
            seen += target
        }
        return seen.toList()
    }

    /** 读取日志；文件缺失或读失败（视为空，恢复流程无需为它失败）。 */
    fun read(file: File): List<String> =
        parse(runCatching { file.readText() }.getOrDefault(""))

    /**
     * 追加一条连接目标（已存在则不重复写）。
     *
     * 目标非法时不写也不抛：坏输入来自内部调用方，日志被污染比丢一条更麻烦。
     *
     * @return 追加后日志是否包含该目标。
     */
    fun append(file: File, target: String): Boolean {
        val text = target.trim()
        if (!isValidTarget(text)) return false
        val existing = read(file)
        if (text in existing) return true
        return runCatching {
            file.parentFile?.mkdirs()
            // 逐条换行追加而非整表覆写：并发追加互不覆盖，进程被杀也至多丢最后一条。
            file.appendText("$text\n")
            true
        }.getOrDefault(false)
    }

    /** 清空日志（用户显式断开全部连接时调用）。 */
    fun clear(file: File): Boolean = runCatching { file.delete() }.getOrDefault(false)

    /**
     * 恢复时是否应从日志移除目标（纯函数判据，便于单测固定规则）。
     *
     * `AdbOutput.classify` 的 Unreachable 是个**大筐**：`connection refused`、
     * `no route to host`、`failed to connect` 是确定性死信号（无线调试端口轮换后
     * 旧端口不会复活），但 `timed out` 与 `protocol fault` 只是"这一次没连上"——
     * 按 Unreachable 一刀切会把过一会儿就能连上的有效目标永久裁掉。
     * 故裁剪只认死信号，且**暂时性信号优先**：`failed to connect to 'x' (timed out)`
     * 一句里同时带着两类词，必须按超时处理、保留目标。
     */
    fun shouldPrune(rawOutput: String): Boolean {
        val lower = rawOutput.lowercase()
        if (lower.contains("timed out") || lower.contains("protocol fault")) return false
        return lower.contains("connection refused") ||
            lower.contains("no route to host") ||
            lower.contains("failed to connect")
    }

    /**
     * 从日志移除一条目标。
     *
     * 供恢复流程裁剪**死目标**（输出命中确定性死信号，见 [shouldPrune]）；
     * 与超时/协议错这类"可能只是暂时的"失败不同，死目标留在日志里只会让
     * 每次重启都对它重试一遍。
     *
     * @return 移除是否成功（目标本就不在也算成功——终态一致即可）。
     */
    fun remove(file: File, target: String): Boolean {
        val text = target.trim()
        if (!isValidTarget(text)) return false
        return runCatching {
            val remaining = read(file).filterNot { it == text }
            // 移除必然伴随一次重写（与追加的“只增不改”不同）：恢复流程为单飞执行，
            // 本方法不存在并发写者。
            if (remaining.isEmpty()) file.delete() else file.writeText(remaining.joinToString("\n") + "\n")
            true
        }.getOrDefault(false)
    }
}
