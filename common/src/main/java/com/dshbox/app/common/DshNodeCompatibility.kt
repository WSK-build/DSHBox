package com.dshbox.app.common

import java.io.File

/**
 * DSH × Node 的兼容判定助手。
 *
 * 面向上层（UI / 安装流程）的薄封装：把「某个 node 版本」与「某个 DSH 版本声明的
 * `engines.node`」放在一起判定，并给出**三态**结论（见 [NodeRangeVerdict]）。
 *
 * 判定规则：
 * - **不满足**只是「提示用户确认后仍可尝试」，**不锁死**用户；
 * - **未知**（缺 `engines.node` / 镜像没同步 / 写法解析不了）绝不当成不满足。
 */
object DshNodeCompatibility {

    /**
     * 用 DSH 版本声明的 `engines.node` 判定 [nodeVersion] 是否兼容。
     *
     * @param nodeVersion 当前/待装的 node 精确版本号。
     * @param enginesNode DSH 的 `engines.node` 原文（可能为 null / 空 / 非法）。
     */
    fun check(nodeVersion: String?, enginesNode: String?): NodeRangeVerdict =
        NodeVersionRange.check(nodeVersion, enginesNode)

    /**
     * 读取已安装 DSH 层声明的 `engines.node`。
     *
     * 从层内 `node_modules/@deepseek-ai/dsh/package.json` 的 `engines.node` 取——
     * **本地文件读取，不联网**。读不到（层未安装 / 文件缺失 / 字段缺失 / JSON 损坏）
     * 返回 null，交给 [check] 得到 UNKNOWN。
     *
     * @param dshLayerDir DSH 层根目录（`runtime-current/dsh`）。
     */
    fun readInstalledEnginesNode(dshLayerDir: File): String? {
        val pkg = File(dshLayerDir, DshEnginesPaths.PACKAGE_JSON)
        if (!pkg.isFile) return null
        val text = runCatching { pkg.readText() }.getOrNull() ?: return null
        return parseEnginesNode(text)
    }

    /**
     * 从一份 package.json 文本里解析 `engines.node`；取不到返回 null。
     *
     * 纯函数：便于 JVM 单测直接喂 JSON 字符串。
     */
    fun parseEnginesNode(packageJsonText: String): String? {
        val text = packageJsonText.trimStart('﻿')
        // org.json 在 JVM 单测里是抛异常的桩，设备上才是真实现。
        // 这里不引依赖：用一个极小的取值器只取 engines.node 字段。
        val engines = extractJsonObject(text, "engines") ?: return null
        val value = extractJsonString(engines, "node") ?: return null
        return value.takeIf { it.isNotBlank() }
    }

    /**
     * 从 JSON 文本里取出顶层对象的某个子对象（原始 JSON 片段）。
     *
     * 只做一层查找 + 括号配平，够用且不引依赖。找不到返回 null。
     */
    private fun extractJsonObject(text: String, key: String): String? {
        val idx = text.indexOf("\"$key\"")
        if (idx < 0) return null
        val colon = text.indexOf(':', idx + key.length + 2)
        if (colon < 0) return null
        val open = text.indexOf('{', colon)
        if (open < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        for (i in open until text.length) {
            val c = text[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (c == '\\') {
                if (inString) escaped = true
                continue
            }
            if (c == '"') {
                inString = !inString
                continue
            }
            if (inString) continue
            when (c) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return text.substring(open, i + 1)
                }
            }
        }
        return null
    }

    /**
     * 从一段 JSON 对象文本里取某个字符串字段值（不解转义序列）。
     *
     * 取不到返回 null。
     */
    private fun extractJsonString(objText: String, key: String): String? {
        val idx = objText.indexOf("\"$key\"")
        if (idx < 0) return null
        val colon = objText.indexOf(':', idx + key.length + 2)
        if (colon < 0) return null
        var i = colon + 1
        while (i < objText.length && objText[i].isWhitespace()) i++
        if (i >= objText.length || objText[i] != '"') return null
        val sb = StringBuilder()
        i++
        while (i < objText.length) {
            val c = objText[i]
            if (c == '\\' && i + 1 < objText.length) {
                // 常见转义还原；其它转义原样保留其字符。
                when (val esc = objText[i + 1]) {
                    'n' -> sb.append('\n')
                    't' -> sb.append('\t')
                    'r' -> sb.append('\r')
                    'b' -> sb.append('\b')
                    'f' -> sb.append('')
                    'u' -> {
                        val hex = objText.substring((i + 2).coerceAtMost(objText.length), (i + 6).coerceAtMost(objText.length))
                        val code = hex.toIntOrNull(16)
                        if (code != null) sb.append(code.toChar()) else sb.append(esc)
                        i += 4
                    }
                    else -> sb.append(esc)
                }
                i += 2
                continue
            }
            if (c == '"') return sb.toString()
            sb.append(c)
            i++
        }
        return null
    }
}

/** DSH 层内与 `engines` 相关的路径常量。 */
object DshEnginesPaths {
    /** DSH 包清单在层内的相对路径。 */
    const val PACKAGE_JSON = "node_modules/@deepseek-ai/dsh/package.json"
}
