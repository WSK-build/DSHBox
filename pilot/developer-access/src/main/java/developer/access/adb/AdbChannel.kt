package developer.access.adb

import developer.access.core.AssetSource
import developer.access.core.ElevationDirs
import developer.access.core.ElevationPaths
import developer.access.core.GuestCommandRunner
import java.io.File

/**
 * ADB 通道的开关实现。
 *
 * ## 开关语义
 *
 * - **开**：确保运行环境层内有 adb 与依赖 → 把真身复制到开关目录 → 写 wrapper。
 *   此后 guest 内 `adb` 命中 `/opt/elevation/bin/adb`。
 * - **关**：终止 adb server → 删除 wrapper 与真身。此后 `command -v adb` **为空**
 *   （依赖 `AdbAssets.unpackCommand` 已移除 deb 自带的 `/usr/bin/adb` 软链）。
 *
 * ## 为什么开启时要先复检
 *
 * 运行环境层会被"在线获取"或"离线导入"整体替换，替换后 adb 与依赖全消失。
 * 只靠"沙箱启动前复检"不够——用户可能在沙箱未启动时先拨开关，
 * 此时复制源不存在。故**开关开启流程自带一次"缺则解包"复检**。
 *
 * ## 为什么关开关要杀 server
 *
 * adb server 是独立进程，删文件不会让它退出；它仍持有与设备的连接。
 * 但它跑在 guest 进程树内，故按**可执行路径**精确定位——**绝不按 uid 批量杀**：
 * 本 App 与 guest 同 uid，按 uid 杀会把整个 DSH 主进程与 PRoot 树一起杀掉。
 */
class AdbChannel(
    private val dirs: ElevationDirs,
    /** 运行环境层根（`runtime-current/base`）。 */
    private val rootfsDir: File,
    private val guest: GuestCommandRunner,
    private val assets: AssetSource,
) {

    /** 运行环境层内 adb 主程序。 */
    private fun rootfsAdb(): File = File(rootfsDir, AdbAssets.GUEST_ADB_PATH.trimStart('/'))

    /**
     * 探测 adb 与依赖是否在运行环境层内就位。
     *
     * 探测**文件在位**而非标记文件：运行环境层被替换后标记会残留，文件不会。
     */
    fun isInstalled(): Boolean {
        if (!rootfsAdb().isFile) return false
        // 抽查两个关键依赖：任一缺失说明整批解包没跑完或层被替换。
        val androidLibDir = File(rootfsDir, "usr/lib/aarch64-linux-gnu/android")
        return File(androidLibDir, "liblog.so.0").exists() &&
            File(androidLibDir, "libcrypto.so.0").exists()
    }

    /**
     * 缺则解包：把资产复制到开关目录内的暂存区，在 guest 内解包进运行环境层。
     *
     * 暂存区放在开关目录内（guest 可见），解包完成后立即清理——
     * deb 本身没有留在沙箱内的必要。
     *
     * @return 解包后 adb 是否就位。
     */
    suspend fun ensureInstalled(onLine: (String) -> Unit = {}): Boolean {
        if (isInstalled()) return true
        dirs.ensureLayout()
        val stage = File(dirs.elevationDir, STAGE_DIR_NAME).apply { mkdirs() }
        try {
            val guestPaths = mutableListOf<String>()
            for (name in AdbAssets.DEB_FILES) {
                val target = File(stage, name)
                if (!assets.copyTo(name, target) || target.length() == 0L) {
                    onLine("asset missing: $name")
                    return false
                }
                guestPaths += "$GUEST_STAGE_DIR/$name"
            }
            var ok = false
            guest.run(AdbAssets.unpackCommand(guestPaths)) { line ->
                onLine(line)
                if (line.contains("DEVMODE_UNPACK=")) {
                    ok = AdbAssets.parseUnpackResult(line)
                }
            }
            return ok && isInstalled()
        } finally {
            stage.deleteRecursively()
        }
    }

    /**
     * 开关处于开启态时（wrapper 在位）复检安装，缺则补装。
     *
     * 供沙箱启动前调用：运行环境层可能在开关开启之后被整体替换，
     * 而开关状态未变（wrapper 仍在），此时若不复检，guest 内的 adb 会指向不存在的真身。
     * 开关从未开启时直接返回——不做无谓解包。
     *
     * @return 复检后安装是否就位（开关未开启时恒为 true，表示无需处理）。
     */
    suspend fun ensureInstalledIfEnabled(onLine: (String) -> Unit = {}): Boolean {
        if (!dirs.adbWrapperFile().exists()) return true
        val installed = ensureInstalled(onLine)
        // 真身在层替换后一并消失，wrapper 指向失效路径；补装成功后重复制一次。
        if (installed && !dirs.hasAdbReal()) {
            enable(onLine)
        }
        return installed
    }

    /**
     * 开启通道：复检安装 → 复制真身 → 写 wrapper。
     *
     * @return 开启后 guest 内是否具备可执行的 adb。
     */
    suspend fun enable(
        onLine: (String) -> Unit = {},
        /** 沙箱是否在运行；决定是否立即起 server。 */
        sandboxRunning: Boolean = false,
    ): Boolean {
        dirs.ensureLayout()
        if (!ensureInstalled(onLine)) return false
        val source = rootfsAdb()
        if (!source.isFile) return false
        val target = dirs.adbRealFile()
        target.parentFile?.mkdirs()
        source.copyTo(target, overwrite = true)
        target.setExecutable(true, false)
        dirs.writeAdbWrapper()
        val ready = dirs.hasAdbReal()
        dirs.writeState(ready)
        // 沙箱在跑 → 起 server 并让 adb 自动重连已配对设备；
        // 沙箱未跑 → 跳过起 server 与建连，延后到首次 guest 调用（懒启动）。
        if (ready && sandboxRunning) {
            guest.run(AdbGateway.startServerCommand()) { onLine(it) }
        }
        return ready
    }

    /**
     * 把 adb server 拉活并尽力重发日志里记录过的连接目标。
     *
     * 供沙箱/APP 重启后的恢复入口调用：server 跑在 guest 进程树内，宿主进程与沙箱
     * 任何一个重启它都不在了，而开关状态（wrapper 在位）不变——此前
     * [ensureInstalledIfEnabled] 只补装文件、从不重启 server 也不重发 connect，
     * 导致"重启必断"。本方法补上这一步：
     *
     * 1. 与 [enable] 的 sandboxRunning 分支**同一命令、同一 wrapper 口径**
     *    （[AdbGateway.startServerCommand]）——server 已在跑时该命令是无害的 no-op，
     *    故无需先探测存活，直接执行即可；
     * 2. 重发 [developer.access.core.ConnectJournal] 里的连接目标：结果**只如实记录
     *    日志**（成功 N 台、失败哪些），不假报成功。仅当输出命中**确定性死信号**
     *    （见 [developer.access.core.ConnectJournal.shouldPrune]）才把目标从日志裁掉
     *    ——classify 的 Unreachable 同时涵盖 timed out / protocol fault 这类暂时性
     *    失败，不能按它一刀切；暂时性失败保留目标，下次恢复再试。
     *
     * @return server 拉起命令是否执行成功；重连失败不影响返回值（那是"尽力"的部分）。
     */
    suspend fun ensureServerLive(onLine: (String) -> Unit = {}): Boolean {
        // wrapper 不在位 → 通道本来就是关的，无事可做（与 ensureInstalledIfEnabled 同口径）。
        if (!dirs.adbWrapperFile().exists()) return true
        // wrapper 在、真身不在 → 层被替换过；先补装再起 server，否则起的是空入口。
        if (!ensureInstalledIfEnabled(onLine)) return false
        if (!guest.run(AdbGateway.startServerCommand()) { onLine(it) }) return false
        val targets = developer.access.core.ConnectJournal.read(dirs.adbConnectJournalFile())
        if (targets.isEmpty()) return true
        var reconnected = 0
        for (target in targets) {
            // 分类只依据输出文本：adb connect 对不可达/被拒的端口照样以非零退出，
            // 但"退出码"说不出"端口轮换"与"网络不通"的区别，而输出文案可以。
            val out = StringBuilder()
            val ran = guest.run(AdbGateway.command(listOf("connect", target))) { line ->
                out.append(line).append('\n')
            }
            val result = AdbOutput.classify(out.toString(), AdbOutput.Operation.CONNECT)
            when {
                ran && result is PairingResult.Success -> {
                    reconnected++
                    onLine("adb restore: reconnected $target")
                }
                // 仅**确定性死信号**才裁剪（逐字判文本，见 shouldPrune）：死目标
                // （端口轮换后对端拒绝/路由不通）不会复活，留着只会让每次重启都对
                // 死端口重试一遍。classify 的 Unreachable 不足以当判据——它把
                // timed out / protocol fault 也归进来，那类目标过一会儿可能就通了。
                result == PairingResult.Unreachable &&
                    developer.access.core.ConnectJournal.shouldPrune(out.toString()) -> {
                    developer.access.core.ConnectJournal.remove(dirs.adbConnectJournalFile(), target)
                    onLine("adb restore: target unreachable, removed from journal: $target")
                }
                else -> {
                    // 暂时性失败（超时、协议错、认证未完成、命令没跑起来）：不删目标，
                    // 下次恢复再试——目标是否仍有效只有用户能判断。
                    onLine("adb restore: failed to reconnect $target (kept in journal)")
                }
            }
        }
        onLine("adb restore: reconnected $reconnected/${targets.size} recorded target(s)")
        return true
    }

    /**
     * 关闭通道：终止 server → 删除 guest 侧入口。
     *
     * 删除顺序无关紧要，但**必须先杀 server 再删文件**：先删文件会让新起的客户端
     * 找不到可执行文件而报出无关错误，掩盖真正原因。
     */
    fun disable(): Int {
        val killed = killServers()
        dirs.removeAdbEntryPoints()
        dirs.writeState(false)
        return killed
    }

    /**
     * 只终止 server，不动入口文件。
     *
     * 供"切换连接方式"使用：改配置后旧 server 仍在旧 socket 上监听，必须杀掉；
     * 但通道本身仍处于开启态——删 wrapper 属于关闭通道，是另一个动作。
     */
    fun terminateServers(): Int = killServers()

    /**
     * 终止本通道启动的 adb server 进程。
     *
     * ## 判据为什么是"elevation 标记 + fork-server"
     *
     * 设备上验证：guest 内的进程由 PRoot 装载，`/proc/<pid>/exe` 指向
     * `libproot-loader.so` 而**不是** adb 真身；server 的 `cmdline` 也只是
     * `adb -L tcp:localhost:5037 fork-server server …`，同样不含真身路径。
     * 因此"按可执行路径匹配"在 PRoot 下无法区分——改用本通道独有的标记：
     *
     * - `fork-server`：server 独有，排除客户端与其它进程；
     * - `/opt/elevation`：出现在 wrapper 注入的 `HOME`/`ADB_VENDOR_KEYS` 环境
     *   （unix 档还出现在 `-L localfilesystem:/opt/elevation/adb.sock` 命令行里）。
     *
     * 两条同时满足才杀，故不会命中：PRoot 主进程（有 `--bind=…:/opt/elevation`
     * 但无 `fork-server`）、DSH 的 node、以及用户自装的另一个 adb（无本通道标记）。
     *
     * @return 被终止的进程数。
     */
    internal fun killServers(): Int {
        var killed = 0
        for (pid in runningPids()) {
            val cmdline = readCmdline(pid) ?: continue
            if (!isOurServer(cmdline, readEnviron(pid))) continue
            if (runCatching { android.os.Process.killProcess(pid) }.isSuccess) killed++
        }
        return killed
    }

    /**
     * 判定某进程是否本通道启动的 adb server（纯函数，便于单测）。
     *
     * @param cmdline `/proc/<pid>/cmdline`（NUL 已替换为空格）。
     * @param environ `/proc/<pid>/environ`（NUL 已替换为空格）；不可读时传 null。
     */
    internal fun isOurServer(cmdline: String, environ: String?): Boolean {
        if (!cmdline.contains("fork-server")) return false
        val marker = ElevationPaths.GUEST_ELEVATION_DIR
        return cmdline.contains(marker) || environ?.contains(marker) == true
    }

    /** 读取进程环境（同 uid 可读）；不可读或异常时返回 null。 */
    internal fun readEnviron(pid: Int): String? = runCatching {
        File("/proc/$pid/environ").readBytes()
            .toString(Charsets.UTF_8)
            .replace('\u0000', ' ')
    }.getOrNull()

    /** 枚举同 uid 的进程号。 */
    private fun runningPids(): List<Int> {
        val procDir = File("/proc")
        return procDir.list()?.mapNotNull { it.toIntOrNull() } ?: emptyList()
    }

    /** 读取进程命令行（参数以 NUL 分隔，此处拼接为单串便于匹配）。 */
    internal fun readCmdline(pid: Int): String? = runCatching {
        File("/proc/$pid/cmdline").readBytes()
            .toString(Charsets.UTF_8)
            .replace('\u0000', ' ')
            .trim()
            .ifEmpty { null }
    }.getOrNull()

    companion object {
        // 暂存区常量与恢复判据位于同一伴生体；伴生体只能有一个，常量显式标记
        // private 以保持封装。
        private const val STAGE_DIR_NAME = ".stage"
        private const val GUEST_STAGE_DIR = "${ElevationPaths.GUEST_ELEVATION_DIR}/.stage"

        /**
         * 判定是否需要恢复 adb server（纯函数，便于单测固定判据）。
         *
         * 两个前提同时成立：
         * - **wrapper 在位**（通道开启）：通道关闭时不应启动 server；
         * - **沙箱运行中**：server 运行于 guest，沙箱未启动时命令必然失败；恢复动作
         *   应推迟到沙箱就绪后，由宿主调用方传入当前沙箱状态。
         */
        fun shouldRestoreServer(wrapperPresent: Boolean, sandboxRunning: Boolean): Boolean =
            wrapperPresent && sandboxRunning
    }
}
