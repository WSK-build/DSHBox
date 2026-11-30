package developer.access

import developer.access.core.ConnectJournal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 连接目标日志的序列化与解析。
 *
 * 日志可能因进程终止只写入一半，或被用户手工编辑：单行损坏不得导致整体恢复失败，
 * 因此解析必须跳过异常行、去重并保持顺序。本测试固定这些约束。
 */
class ConnectJournalTest {

    private val file: File =
        File(File(System.getProperty("java.io.tmpdir"), "dev-access-journal-test"), "journal")

    private fun freshFile(): File {
        file.parentFile?.deleteRecursively()
        file.parentFile?.mkdirs()
        return file
    }

    @Test
    fun `合法行按首现顺序解析`() {
        val text = """
            192.0.2.5:37037
            198.51.100.8:5037
        """.trimIndent()
        assertEquals(listOf("192.0.2.5:37037", "198.51.100.8:5037"), ConnectJournal.parse(text))
    }

    @Test
    fun `重复行去重且以首次出现的位置为准`() {
        val text = """
            192.0.2.5:37037
            198.51.100.8:5037
            192.0.2.5:37037
        """.trimIndent()
        assertEquals(
            listOf("192.0.2.5:37037", "198.51.100.8:5037"),
            ConnectJournal.parse(text),
        )
    }

    @Test
    fun `坏行跳过而非整体失败`() {
        val text = """
            192.0.2.5:37037
            not-a-target
            :5037
            host:0
            host:99999
            198.51.100.8:5037
        """.trimIndent()
        // host 缺失、端口越界（0 与 65535+）、非 host:port 形态都算坏行；
        // 上下两行好目标必须原样保留。
        assertEquals(listOf("192.0.2.5:37037", "198.51.100.8:5037"), ConnectJournal.parse(text))
    }

    @Test
    fun `空白行与行首尾空格被容忍`() {
        val text = "\n  192.0.2.5:37037  \n\n\t198.51.100.8:5037\t\n"
        assertEquals(
            listOf("192.0.2.5:37037", "198.51.100.8:5037"),
            ConnectJournal.parse(text),
        )
    }

    @Test
    fun `文件缺失时读取为空`() {
        assertEquals(emptyList<String>(), ConnectJournal.read(freshFile()))
    }

    @Test
    fun `追加后往返一致`() {
        val journal = freshFile()
        assertTrue(ConnectJournal.append(journal, "192.0.2.5:37037"))
        assertTrue(ConnectJournal.append(journal, "198.51.100.8:5037"))
        assertEquals(
            listOf("192.0.2.5:37037", "198.51.100.8:5037"),
            ConnectJournal.read(journal),
        )
    }

    @Test
    fun `重复追加不产生第二行`() {
        val journal = freshFile()
        ConnectJournal.append(journal, "192.0.2.5:37037")
        assertTrue(ConnectJournal.append(journal, "192.0.2.5:37037"))
        assertEquals(1, ConnectJournal.read(journal).size)
    }

    @Test
    fun `坏目标不追加也不抛`() {
        val journal = freshFile()
        assertFalse(ConnectJournal.append(journal, "host:0"))
        assertFalse(ConnectJournal.append(journal, ""))
        assertEquals(emptyList<String>(), ConnectJournal.read(journal))
    }

    @Test
    fun `清空后读取为空`() {
        val journal = freshFile()
        ConnectJournal.append(journal, "192.0.2.5:37037")
        assertTrue(ConnectJournal.clear(journal))
        assertEquals(emptyList<String>(), ConnectJournal.read(journal))
    }

    @Test
    fun `移除指定目标后其余保留`() {
        val journal = freshFile()
        ConnectJournal.append(journal, "192.0.2.5:37037")
        ConnectJournal.append(journal, "198.51.100.9:40000")
        assertTrue(ConnectJournal.remove(journal, "198.51.100.9:40000"))
        assertEquals(listOf("192.0.2.5:37037"), ConnectJournal.read(journal))
    }

    @Test
    fun `移除不存在的目标算成功且不改动`() {
        val journal = freshFile()
        ConnectJournal.append(journal, "192.0.2.5:37037")
        assertTrue(ConnectJournal.remove(journal, "198.51.100.9:40000"))
        assertEquals(listOf("192.0.2.5:37037"), ConnectJournal.read(journal))
    }

    @Test
    fun `移除最后一个目标后读取为空`() {
        val journal = freshFile()
        ConnectJournal.append(journal, "192.0.2.5:37037")
        assertTrue(ConnectJournal.remove(journal, "192.0.2.5:37037"))
        assertEquals(emptyList<String>(), ConnectJournal.read(journal))
    }

    @Test
    fun `坏目标不移除也不抛`() {
        val journal = freshFile()
        ConnectJournal.append(journal, "192.0.2.5:37037")
        assertFalse(ConnectJournal.remove(journal, "host:0"))
        assertEquals(listOf("192.0.2.5:37037"), ConnectJournal.read(journal))
    }

    @Test
    fun `目标合法性判定与解析口径一致`() {
        assertTrue(ConnectJournal.isValidTarget("192.0.2.5:37037"))
        assertFalse(ConnectJournal.isValidTarget("192.0.2.5"))
        assertFalse(ConnectJournal.isValidTarget("192.0.2.5:0"))
        assertFalse(ConnectJournal.isValidTarget("192.0.2.5:65536"))
        assertFalse(ConnectJournal.isValidTarget("  "))
    }

    @Test
    fun `确定性死信号才判裁剪`() {
        // 三类死信号：端口轮换后旧端口不会复活，裁掉免得每次重启都对死端口重试。
        assertTrue(ConnectJournal.shouldPrune("cannot connect to 198.51.100.9:40000: Connection refused"))
        assertTrue(ConnectJournal.shouldPrune("failed to connect to '198.51.100.9:40000': No route to host"))
        assertTrue(ConnectJournal.shouldPrune("failed to connect to '198.51.100.9:40000'"))
    }

    @Test
    fun `超时与协议错不判裁剪`() {
        // classify 把这两类也归 Unreachable，但它们只是"这一次没连上"——
        // 按 Unreachable 一刀切会把过一会儿就能连上的有效目标永久裁掉。
        assertFalse(ConnectJournal.shouldPrune("failed to connect to '192.0.2.3:42000' (timed out)"))
        assertFalse(ConnectJournal.shouldPrune(
            "protocol fault (couldn't read status message): No error",
        ))
    }

    @Test
    fun `死信号与超时同句时按超时保留`() {
        // 真实 adb 输出会两者并出：暂时性信号必须优先，否则超时目标被误裁。
        // 夹具 IP 用 RFC 5737 文档段（203.0.113.x），避免命中发布门禁的私网扫描。
        assertFalse(ConnectJournal.shouldPrune("failed to connect to '203.0.113.3:42000': timed out"))
        assertFalse(ConnectJournal.shouldPrune(
            "failed to connect to '203.0.113.3:42000': protocol fault (couldn't read status message)",
        ))
    }

    @Test
    fun `成功与未知输出不判裁剪`() {
        assertFalse(ConnectJournal.shouldPrune("connected to 192.0.2.5:37037"))
        assertFalse(ConnectJournal.shouldPrune("failed to authenticate to 203.0.113.7:41000"))
        assertFalse(ConnectJournal.shouldPrune(""))
    }
}
