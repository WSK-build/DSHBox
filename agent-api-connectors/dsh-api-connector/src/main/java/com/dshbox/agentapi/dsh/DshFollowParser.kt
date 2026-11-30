package com.dshbox.agentapi.dsh

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * `session/follow` 帧解析：只做"线上 JSON → 领域事件"的映射，不联网、不持有状态。
 *
 * 线上形状（DSH 0.2.x）：
 * - `{"type":"item","streamId":...,"value":{...}}`，`value` 是 follow 帧；
 * - follow 帧：`snapshot | event | assistant-stream`；
 * - `snapshot.records[]` 是 `{"type":"event","event":{type,seq,time,data}}`。
 */
internal object DshFollowParser {

    /** 解析一条 WebSocket 文本消息；非 item 帧返回空列表。 */
    fun parseFrame(text: String, sessionId: String? = null): List<DshApiEvent> {
        val root = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull() ?: return emptyList()
        if (root.string("type") != "item") return emptyList()
        val value = root.objectOrNull("value") ?: return emptyList()
        return runCatching {
            when (value.string("type")) {
                "snapshot" -> parseSnapshot(value)
                "event" -> parseEvent(value.objectOrNull("event") ?: return emptyList(), sessionId)
                "assistant-stream" -> parseAssistantStream(value.objectOrNull("frame") ?: return emptyList(), sessionId)
                else -> emptyList()
            }
        }.getOrDefault(emptyList())
    }

    private fun parseSnapshot(snapshot: JsonObject): List<DshApiEvent> {
        val header = snapshot.objectOrNull("header")
        val sessionId = header?.string("id") ?: return emptyList()
        val title = snapshot.objectOrNull("projections")
            ?.objectOrNull("values")
            ?.string("title")
            ?.takeIf { it.isNotBlank() }
        val entries = mutableListOf<DshTranscriptEntry>()
        var lastTurnEndReason: String? = null
        var lastTurnEndSeq: Long? = null
        snapshot.arrayOrNull("records")?.forEach { record ->
            val event = record.asJsonObjectOrNull()?.objectOrNull("event") ?: return@forEach
            entries += transcriptEntriesOf(event)
            if (event.string("type") == "turn/end") {
                lastTurnEndReason = turnEndReasonOf(event)
                lastTurnEndSeq = event.number("seq")?.toLong()
            }
        }
        val streaming = snapshot.objectOrNull("assistantStream")
            ?.objectOrNull("activeAttempt")
            ?.arrayOrNull("stream")
            ?.let(::streamText)
            ?.takeIf { it.isNotBlank() }
        val cursor = snapshot.number("cursor")?.toLong()
        return listOf(
            DshApiEvent.Snapshot(
                sessionId = sessionId,
                title = title,
                entries = entries,
                streamingText = streaming,
                cursor = cursor,
                lastTurnEndReason = lastTurnEndReason,
                lastTurnEndSeq = lastTurnEndSeq,
            ),
        )
    }

    private fun parseEvent(event: JsonObject, sessionId: String?): List<DshApiEvent> =
        transcriptEntriesOf(event).map { entry ->
            when (entry.role) {
                DshRole.USER -> DshApiEvent.UserMessage(entry.turn, entry.text, sessionId)
                DshRole.ASSISTANT -> DshApiEvent.AssistantMessage(entry.turn, entry.step, entry.text, sessionId)
            }
        } + lifecycleOf(event, sessionId)

    /** 会话事件 → 可展示转录（只收真人用户消息与 assistant 最终消息）。 */
    private fun transcriptEntriesOf(event: JsonObject): List<DshTranscriptEntry> {
        val type = event.string("type") ?: return emptyList()
        val data = event.objectOrNull("data") ?: JsonObject()
        val seq = event.number("seq")?.toLong()
        return when (type) {
            "user/message" -> {
                // 注入上下文（runtime-context 等）不是用户亲手发的，不进口袋。
                // 只有明确标成注入上下文（source 存在且 kind != user）才过滤；
                // 缺 source 的版本按真实用户消息处理，避免静默丢正文。
                val sourceKind = data.objectOrNull("source")?.string("kind")
                if (sourceKind != null && sourceKind != "user") return emptyList()
                val text = textOf(data.arrayOrNull("content"))
                if (text.isBlank()) emptyList()
                else listOf(DshTranscriptEntry(DshRole.USER, text, seq = seq))
            }

            "assistant/message" -> {
                val message = data.objectOrNull("message") ?: return emptyList()
                val text = textOf(message.arrayOrNull("content"))
                if (text.isBlank()) emptyList()
                else listOf(
                    DshTranscriptEntry(
                        DshRole.ASSISTANT,
                        text,
                        turn = data.number("turn")?.toInt(),
                        step = data.number("step")?.toInt(),
                        seq = seq,
                    ),
                )
            }

            else -> emptyList()
        }
    }

    /** turn/end 的原因取 `data.reason.kind`；缺失时为 null。 */
    private fun turnEndReasonOf(event: JsonObject): String? =
        event.objectOrNull("data")?.objectOrNull("reason")?.string("kind")

    /** turn/title 生命周期事件。 */
    private fun lifecycleOf(event: JsonObject, sessionId: String?): List<DshApiEvent> {
        val type = event.string("type") ?: return emptyList()
        val data = event.objectOrNull("data") ?: JsonObject()
        return when (type) {
            "turn/start" -> listOf(DshApiEvent.TurnStart(data.number("turn")?.toInt(), sessionId))
            "turn/end" -> listOf(
                DshApiEvent.TurnEnd(
                    turn = data.number("turn")?.toInt(),
                    reason = turnEndReasonOf(event),
                    seq = event.number("seq")?.toLong(),
                    sessionId = sessionId,
                ),
            )

            "session/title" -> data.string("title")
                ?.takeIf { it.isNotBlank() }
                ?.let { listOf(DshApiEvent.TitleChanged(it, sessionId)) }
                ?: emptyList()

            else -> emptyList()
        }
    }

    private fun parseAssistantStream(frame: JsonObject, sessionId: String?): List<DshApiEvent> {
        if (frame.string("type") != "chunk") return emptyList()
        val chunk = frame.objectOrNull("chunk") ?: return emptyList()
        if (chunk.string("type") != "text-delta") return emptyList()
        val text = chunk.string("text") ?: return emptyList()
        if (text.isEmpty()) return emptyList()
        return listOf(
            DshApiEvent.AssistantDelta(
                turn = frame.number("turn")?.toInt(),
                step = frame.number("step")?.toInt(),
                text = text,
                sessionId = sessionId,
            ),
        )
    }

    /** 把 content 数组里所有 text 块拼起来（保留换行/段间顺序）。 */
    private fun textOf(parts: JsonArray?): String {
        if (parts == null) return ""
        val out = StringBuilder()
        for (part in parts) {
            val obj = part.asJsonObjectOrNull() ?: continue
            if (obj.string("type") == "text") {
                out.append(obj.string("text").orEmpty())
            }
        }
        return out.toString()
    }

    /** 快照里未完成 attempt 的流式文本：只拼 text-delta。 */
    private fun streamText(chunks: JsonArray): String {
        val out = StringBuilder()
        for (chunk in chunks) {
            val obj = chunk.asJsonObjectOrNull() ?: continue
            if (obj.string("type") == "text-delta") out.append(obj.string("text").orEmpty())
        }
        return out.toString()
    }

    /** 解析 `session/list` 的返回项（一元 RPC 的 value）。 */
    fun parseSessionList(value: JsonObject?): List<DshSessionSummary> {
        val items = value?.arrayOrNull("items") ?: return emptyList()
        return items.mapNotNull { item ->
            val obj = item.asJsonObjectOrNull() ?: return@mapNotNull null
            val id = obj.string("sessionId") ?: return@mapNotNull null
            DshSessionSummary(
                sessionId = id,
                title = obj.objectOrNull("projections")
                    ?.objectOrNull("values")
                    ?.string("title")
                    ?.takeIf { it.isNotBlank() },
                updatedAt = obj.number("updatedAt")?.toLong() ?: 0L,
                running = obj.boolean("running") ?: false,
            )
        }
    }
}

private fun JsonElement?.asJsonObjectOrNull(): JsonObject? =
    if (this != null && isJsonObject) asJsonObject else null

private fun JsonObject.objectOrNull(name: String): JsonObject? = get(name).asJsonObjectOrNull()

private fun JsonObject.arrayOrNull(name: String): JsonArray? {
    val value = get(name) ?: return null
    return if (value.isJsonArray) value.asJsonArray else null
}

private fun JsonObject.string(name: String): String? {
    val value = get(name) ?: return null
    return if (value.isJsonPrimitive && value.asJsonPrimitive.isString) value.asString else null
}

private fun JsonObject.number(name: String): Number? {
    val value = get(name) ?: return null
    if (!value.isJsonPrimitive || !value.asJsonPrimitive.isNumber) return null
    return value.asNumber
}

private fun JsonObject.boolean(name: String): Boolean? {
    val value = get(name) ?: return null
    if (!value.isJsonPrimitive || !value.asJsonPrimitive.isBoolean) return null
    return value.asBoolean
}
