package com.dshbox.agentapi.dsh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * follow 帧与列表解析的纯 JVM 契约：字段路径按 DSH 0.2.x 的线上形状固定，
 * 错一个层级就会表现为“面板没有正文/没有标题”，必须有测试兜住。
 */
class DshFollowParserTest {

    @Test
    fun snapshotCarriesTitleHistoryAndStreamingText() {
        val json = """
        {"type":"item","streamId":"1","value":{"type":"snapshot",
          "header":{"id":"session-1"},
          "cursor":42,
          "projections":{"values":{"title":"修键盘"}},
          "records":[
            {"type":"event","event":{"type":"user/message","seq":3,"data":{"role":"user","source":{"kind":"user"},"content":[{"type":"text","text":"帮我修键盘"}]}}},
            {"type":"event","event":{"type":"assistant/message","seq":9,"data":{"turn":1,"step":1,"message":{"role":"assistant","content":[{"type":"text","text":"好的"}]}}}}
          ],
          "assistantStream":{"activeAttempt":{"turn":2,"step":1,"stream":[{"type":"text-delta","text":"正在"}]}}
        }}
        """.trimIndent()

        val events = DshFollowParser.parseFrame(json)
        val snapshot = events.single() as DshApiEvent.Snapshot
        assertEquals("session-1", snapshot.sessionId)
        assertEquals("修键盘", snapshot.title)
        assertEquals(2, snapshot.entries.size)
        assertEquals(DshRole.USER, snapshot.entries[0].role)
        assertEquals("帮我修键盘", snapshot.entries[0].text)
        assertEquals(DshRole.ASSISTANT, snapshot.entries[1].role)
        assertEquals("好的", snapshot.entries[1].text)
        assertEquals("正在", snapshot.streamingText)
        assertEquals(42L, snapshot.cursor)
        // 快照里没有 turn/end：最后一个 turn/end 信息保持为空。
        assertEquals(null, snapshot.lastTurnEndReason)
        assertEquals(null, snapshot.lastTurnEndSeq)
    }

    @Test
    fun snapshotCarriesLastTurnEndReasonAndSeq() {
        val json = """
        {"type":"item","streamId":"1","value":{"type":"snapshot",
          "header":{"id":"session-1"},
          "cursor":30,
          "records":[
            {"type":"event","event":{"type":"turn/end","seq":10,"data":{"turn":1,"reason":{"kind":"cancelled"}}}},
            {"type":"event","event":{"type":"user/message","seq":20,"data":{"role":"user","source":{"kind":"user"},"content":[{"type":"text","text":"继续"}]}}},
            {"type":"event","event":{"type":"turn/end","seq":30,"data":{"turn":2,"reason":{"kind":"completed"}}}}
          ]
        }}
        """.trimIndent()

        val snapshot = DshFollowParser.parseFrame(json).single() as DshApiEvent.Snapshot
        assertEquals("completed", snapshot.lastTurnEndReason)
        assertEquals(30L, snapshot.lastTurnEndSeq)
    }

    @Test
    fun userMessageSkipsInjectedContext() {
        val human = """
        {"type":"item","value":{"type":"event","event":{"type":"user/message","seq":1,"data":{
          "role":"user","source":{"kind":"user"},"content":[{"type":"text","text":"你好"}]}}}}
        """.trimIndent()
        val injected = """
        {"type":"item","value":{"type":"event","event":{"type":"user/message","seq":2,"data":{
          "role":"user","source":{"kind":"runtime-context"},"content":[{"type":"text","text":"系统上下文"}]}}}}
        """.trimIndent()

        val event = DshFollowParser.parseFrame(human).single() as DshApiEvent.UserMessage
        assertEquals("你好", event.text)
        assertTrue(DshFollowParser.parseFrame(injected).isEmpty())
    }

    @Test
    fun assistantStreamTextDeltaIsMapped() {
        val json = """
        {"type":"item","value":{"type":"assistant-stream","frame":{
          "type":"chunk","attemptId":"a","revision":1,"index":2,"time":9,
          "turn":3,"step":1,"chunk":{"type":"text-delta","index":0,"text":"实时"}}}}
        """.trimIndent()
        val event = DshFollowParser.parseFrame(json).single() as DshApiEvent.AssistantDelta
        assertEquals("实时", event.text)
        assertEquals(3, event.turn)
        assertEquals(1, event.step)
    }

    @Test
    fun turnEndKeepsReasonKind() {
        val json = """
        {"type":"item","value":{"type":"event","event":{"type":"turn/end","seq":5,"data":{
          "turn":4,"reason":{"kind":"completed"}}}}}
        """.trimIndent()
        val event = DshFollowParser.parseFrame(json).single() as DshApiEvent.TurnEnd
        assertEquals(4, event.turn)
        assertEquals("completed", event.reason)
    }

    @Test
    fun sessionTitleEventUpdatesTitle() {
        val json = """
        {"type":"item","value":{"type":"event","event":{"type":"session/title","seq":6,"data":{
          "title":"新标题","messageSeqs":[1],"source":{"kind":"fallback"}}}}}
        """.trimIndent()
        val event = DshFollowParser.parseFrame(json).single() as DshApiEvent.TitleChanged
        assertEquals("新标题", event.title)
    }

    @Test
    fun sessionListReadsTitleFromProjection() {
        val value = com.google.gson.JsonParser.parseString(
            """
            {"items":[
              {"sessionId":"s1","updatedAt":100,"running":true,"projections":{"values":{"title":"会话一"}}},
              {"sessionId":"s2","updatedAt":90,"running":false,"projections":{"values":{"title":null}}}
            ]}
            """.trimIndent(),
        ).asJsonObject
        val list = DshFollowParser.parseSessionList(value)
        assertEquals(2, list.size)
        assertEquals("s1", list[0].sessionId)
        assertEquals("会话一", list[0].title)
        assertTrue(list[0].running)
        assertEquals(null, list[1].title)
    }

    @Test
    fun nonItemOrUnknownFramesAreIgnored() {
        assertTrue(DshFollowParser.parseFrame("""{"type":"ready"}""").isEmpty())
        assertTrue(DshFollowParser.parseFrame("""{"type":"item","value":{"type":"mystery"}}""").isEmpty())
        assertTrue(DshFollowParser.parseFrame("not json").isEmpty())
    }
}
