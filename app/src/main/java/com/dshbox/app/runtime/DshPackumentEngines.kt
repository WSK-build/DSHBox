package com.dshbox.app.runtime

import org.json.JSONObject

/**
 * npm packument 里 DSH 各版本的 `engines.node` 提取。
 *
 * **不增加任何网络请求**：探测时已经把整份 packument JSON 下载下来了，这里只是
 * 在同一份数据里多看一眼 `versions[version].engines.node`。
 *
 * 纯函数（只吃 JSON 字符串），便于 JVM 单测直接喂构造的 packument。
 */
object DshPackumentEngines {

    /**
     * 从 packument JSON 文本里取出 `versions[*].engines.node`。
     *
     * @return 版本号 → `engines.node` 原文的映射；缺字段的版本不出现在结果里
     *   （调用方据此判 UNKNOWN）。JSON 损坏时返回空映射。
     */
    fun parseEnginesNodeByVersion(packumentText: String): Map<String, String> {
        val root = runCatching { JSONObject(packumentText) }.getOrNull() ?: return emptyMap()
        val versions = root.optJSONObject("versions") ?: return emptyMap()
        val out = HashMap<String, String>()
        for (key in versions.keys()) {
            val versionObj = versions.optJSONObject(key) ?: continue
            val engines = versionObj.optJSONObject("engines") ?: continue
            val nodeRange = engines.optString("node").takeIf { it.isNotBlank() } ?: continue
            out[key] = nodeRange
        }
        return out
    }
}
