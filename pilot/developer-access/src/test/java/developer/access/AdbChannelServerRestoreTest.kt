package developer.access

import developer.access.adb.AdbChannel
import developer.access.adb.AdbGateway
import developer.access.core.AssetSource
import developer.access.core.ConnectJournal
import developer.access.core.ElevationDirs
import developer.access.core.GuestCommandRunner
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * ADB server 重启后的恢复行为。
 *
 * 背景：server 运行于 guest 进程树；宿主进程或沙箱重启后 server 不存在，而通道开关
 * （wrapper 在位）保持不变。复检只补装文件、不重启 server，也不重发 connect。
 * 本测试固定四项行为：**何时**恢复（[AdbChannel.shouldRestoreServer]）、
 * 恢复使用**哪条命令**（必须与 enable 的 sandboxRunning 分支使用同一 wrapper 规则）、
 * 连接目标重发**如实计数**（成功 N 台 / 失败哪些，不虚报成功）、
 * 仅确定性失败信号（connection refused 等）裁出日志，超时/协议错误/认证未完成则保留。
 */
class AdbChannelServerRestoreTest {

    private val base = File(System.getProperty("java.io.tmpdir"), "dev-access-restore-test")
    private lateinit var dirs: ElevationDirs
    private lateinit var guest: RecordingGuest

    @Before
    fun setUp() {
        base.deleteRecursively()
        base.mkdirs()
        dirs = ElevationDirs(File(base, "files"))
        dirs.ensureLayout()
        guest = RecordingGuest()
    }

    private fun channel(): AdbChannel = AdbChannel(
        dirs = dirs,
        rootfsDir = File(base, "rootfs"),
        guest = guest,
        assets = object : AssetSource {
            override fun copyTo(assetName: String, target: File): Boolean = false
        },
    )

    /** 铺出"运行环境层内 adb 与依赖已就位"的 fixture，免去解包路径。 */
    private fun installRootfsAdb() {
        val rootfs = File(base, "rootfs")
        File(rootfs, developer.access.adb.AdbAssets.GUEST_ADB_PATH.trimStart('/')).apply {
            parentFile?.mkdirs()
            writeText("stub-adb")
        }
        val libDir = File(rootfs, "usr/lib/aarch64-linux-gnu/android")
        libDir.mkdirs()
        File(libDir, "liblog.so.0").writeText("stub")
        File(libDir, "libcrypto.so.0").writeText("stub")
    }

    @Test
    fun `恢复判定要求 wrapper 在位且沙箱在跑`() {
        assertTrue(AdbChannel.shouldRestoreServer(wrapperPresent = true, sandboxRunning = true))
        // 通道关闭时不应启动 server。
        assertFalse(AdbChannel.shouldRestoreServer(wrapperPresent = false, sandboxRunning = true))
        // 沙箱没跑 → server 的宿主进程不存在，命令必然失败，应推迟到就绪那一刻。
        assertFalse(AdbChannel.shouldRestoreServer(wrapperPresent = true, sandboxRunning = false))
        assertFalse(AdbChannel.shouldRestoreServer(wrapperPresent = false, sandboxRunning = false))
    }

    @Test
    fun `wrapper 在位时起 server 并按日志重发连接`() = runBlocking {
        installRootfsAdb()
        dirs.writeAdbWrapper()
        val journal = dirs.adbConnectJournalFile()
        // 夹具 IP 全用 RFC 5737 文档段（192.0.2.x / 198.51.100.x / 203.0.113.x）：
        // IETF 专为示例保留，不命中发布门禁的私网/代理扫描。
        ConnectJournal.append(journal, "192.0.2.5:37037")
        ConnectJournal.append(journal, "198.51.100.9:40000")
        ConnectJournal.append(journal, "203.0.113.7:41000")
        ConnectJournal.append(journal, "192.0.2.3:42000")
        // 一台重连成功；一台确定性死目标（Connection refused，端口轮换后的死端口）；
        // 一台认证未完成（手机侧还没点「允许调试」——暂时性失败，应保留）；
        // 一台超时（输出同句含 failed to connect 与 timed out——暂时性优先，应保留）。
        guest.connectOutput["192.0.2.5:37037"] = "connected to 192.0.2.5:37037"
        guest.connectOutput["198.51.100.9:40000"] =
            "failed to connect to '198.51.100.9:40000': Connection refused"
        guest.connectOutput["203.0.113.7:41000"] = "failed to authenticate to 203.0.113.7:41000"
        guest.connectOutput["192.0.2.3:42000"] = "failed to connect to '192.0.2.3:42000': timed out"

        val lines = mutableListOf<String>()
        val ok = channel().ensureServerLive { lines += it }

        assertTrue(ok)
        // 第一条命令必须与 enable 的 sandboxRunning 分支完全同一口径。
        assertEquals(AdbGateway.startServerCommand(), guest.commands.first())
        // start-server + 四条 connect，不多不少。
        assertEquals(5, guest.commands.size)
        val firstConnect = guest.commands.indexOfFirst { it.contains("192.0.2.5:37037") }
        val deadConnect = guest.commands.indexOfFirst { it.contains("198.51.100.9:40000") }
        val keptAuth = guest.commands.indexOfFirst { it.contains("203.0.113.7:41000") }
        val keptTimeout = guest.commands.indexOfFirst { it.contains("192.0.2.3:42000") }
        assertTrue(
            firstConnect > 0 && deadConnect > firstConnect &&
                keptAuth > deadConnect && keptTimeout > keptAuth,
        )
        // 结果如实计数：成功 1 台、失败 3 台，不假报成功。
        assertTrue(lines.any { it.contains("reconnected 1/4") })
        // 仅确定性死目标（Connection refused）裁出日志。
        assertTrue(lines.any { it.contains("removed from journal: 198.51.100.9:40000") })
        assertEquals(
            listOf("192.0.2.5:37037", "203.0.113.7:41000", "192.0.2.3:42000"),
            ConnectJournal.read(journal),
        )
        // 暂时性失败（认证未完成 / 超时）保留目标，下次恢复再试。
        assertTrue(lines.any { it.contains("failed to reconnect 203.0.113.7:41000") })
        assertTrue(lines.any { it.contains("failed to reconnect 192.0.2.3:42000") })
        assertTrue(lines.count { it.contains("kept in journal") } == 2)
    }

    @Test
    fun `wrapper 不在位时无事可做`() = runBlocking {
        installRootfsAdb()
        val lines = mutableListOf<String>()
        val ok = channel().ensureServerLive { lines += it }

        assertTrue(ok)
        assertEquals(0, guest.commands.size)
    }

    @Test
    fun `server 起不来时不重发连接目标`() = runBlocking {
        installRootfsAdb()
        dirs.writeAdbWrapper()
        ConnectJournal.append(dirs.adbConnectJournalFile(), "192.0.2.5:37037")
        guest.startServerSucceeds = false

        val ok = channel().ensureServerLive { }

        assertFalse(ok)
        // server 都没起来，重发 connect 只会得到一片失败——不制造误导性的日志。
        assertEquals(1, guest.commands.size)
        assertEquals(AdbGateway.startServerCommand(), guest.commands.single())
    }

    /** 记录全部命令、按目标回放固定输出的假 guest。 */
    private class RecordingGuest : GuestCommandRunner {
        val commands = mutableListOf<String>()
        var startServerSucceeds = true

        /** 目标 → 该次 connect 的 adb 输出（用于回放成功/失败文案）。 */
        val connectOutput = mutableMapOf<String, String>()

        override suspend fun run(command: String, onLine: (String) -> Unit): Boolean {
            commands += command
            return when {
                command == AdbGateway.startServerCommand() -> startServerSucceeds
                // guest 只会收到 start-server 与 connect 两类命令，前者不含 connect 字样。
                command.contains("connect") -> {
                    val target = connectOutput.keys.firstOrNull { command.contains(it) }
                    if (target != null) {
                        connectOutput.getValue(target).lineSequence().forEach(onLine)
                    }
                    true
                }
                else -> true
            }
        }
    }
}
