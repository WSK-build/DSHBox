package com.dshbox.app.common

/**
 * node 版本与 semver range 的兼容判定结果。
 *
 * **三态**是刻意的：DSH 的 `engines.node` 可能缺失、可能是镜像没同步的数据、
 * 也可能是解析不了的写法。这些情况既不能判成「满足」也不能判成「不满足」——
 * 判成「不满足」会锁死用户（不兼容**不锁死**，允许确认后尝试），
 * 判成「满足」会掩盖真实不兼容。故一律 [UNKNOWN]，由上层决定提示方式。
 */
enum class NodeRangeVerdict {
    /** 明确满足 range。 */
    SATISFIED,

    /** 明确不满足 range。 */
    NOT_SATISFIED,

    /** 无法判定（range 缺失 / 非法 / 版本不可解析 / 预发布输入）。 */
    UNKNOWN,
}

/**
 * 纯 Kotlin 的 node 版本 × semver range 判定。
 *
 * 不引第三方依赖、不联网、不执行 node —— 判定必须在宿主侧、离线、瞬间完成
 * （DSH 安装前的兼容提示与「切换 Node 后能否启动」检查都要用）。
 *
 * 支持的 range 语法（npm `engines.node` 实际用到的子集），语义对齐 npm：
 * - `||` 分隔的**或**；空格分隔的**与**；
 * - 比较符 `>=` `>` `<=` `<` `=`；
 * - 波浪 `~`、尖括号 `^`；
 * - 精确版本、`x` / `*` 通配（任意位）；
 * - hyphen range（`1.2.3 - 2.3.4`）。
 *
 * 部分版本（缺段 / 通配）的 npm 语义（本实现的依据）：
 * ```
 * 1.2.3    → [1.2.3, 1.2.4)     1.2    → [1.2.0, 1.3.0)
 * 1.2.x   → [1.2.0, 1.3.0)     1.x    → [1.0.0, 2.0.0)
 * >=1.2   → >=1.2.0            >1.2   → >=1.3.0
 * <=1.2   → <1.3.0             <1.2   → <1.2.0
 * ~1.2.3  → [1.2.3, 1.3.0)     ~1.2   → [1.2.0, 1.3.0)
 * ~1      → [1.0.0, 2.0.0)     ^1.2   → [1.2.0, 2.0.0)
 * ^0.2.3  → [0.2.3, 0.3.0)     ^0.0.3 → [0.0.3, 0.0.4)
 * ^1.2.3 - 2.3.4 → >=1.2.3 <=2.3.4
 * ```
 *
 * 保守口径：
 * - range 为空 / 解析不了 / 含不支持的语法 → [NodeRangeVerdict.UNKNOWN]；
 * - 传入的 node 版本不是纯 `x.y.z`（带预发布段 / 带 v 前缀 / 段数不足）→ UNKNOWN
 *   ——预发布版本与 range 的关系在 semver 里是特例（默认不参与范围匹配），
 *   宁可说「不知道」也不要给出可能错误的结论。
 */
object NodeVersionRange {

    /**
     * 判定 node 版本 [nodeVersion] 是否满足 [range]。
     *
     * @param nodeVersion 形如 `24.19.0` 的精确版本号。
     * @param range semver range 字符串（DSH `engines.node` 的原始值）。
     */
    fun check(nodeVersion: String?, range: String?): NodeRangeVerdict {
        val version = parseExactVersion(nodeVersion) ?: return NodeRangeVerdict.UNKNOWN
        val comparatorSets = parseRange(range) ?: return NodeRangeVerdict.UNKNOWN
        // 空集合（range 只由空白组成）视为无法判定。
        if (comparatorSets.isEmpty()) return NodeRangeVerdict.UNKNOWN
        // `||` 之间取「或」：任一分支满足即满足。
        for (set in comparatorSets) {
            if (set.all { it.matches(version) }) return NodeRangeVerdict.SATISFIED
        }
        return NodeRangeVerdict.NOT_SATISFIED
    }

    /**
     * 解析精确版本 `x.y.z`：三段十进制数，不带预发布段与 v 前缀。
     *
     * 带预发布段（`26.14.0-rc.1`）一律判为不可解析 → UNKNOWN。
     */
    internal fun parseExactVersion(raw: String?): IntArray? {
        val text = raw?.trim() ?: return null
        if (text.isEmpty()) return null
        // 预发布/构建元数据：semver 里它们与 range 的关系是特例，保守判未知。
        if (text.contains('-') || text.contains('+')) return null
        val parts = text.split('.')
        if (parts.size != 3) return null
        val nums = IntArray(3)
        for (i in 0 until 3) {
            val n = parts[i].toIntOrNull() ?: return null
            if (n < 0) return null
            nums[i] = n
        }
        return nums
    }

    /**
     * 把 range 解析成「或」的一组「与」子集。
     *
     * 返回 null 表示**解析不了**（含不支持的语法）；返回空列表表示 range 为空。
     */
    internal fun parseRange(range: String?): List<List<Comparator>>? {
        val text = range?.trim() ?: return null
        if (text.isEmpty()) return null
        val sets = mutableListOf<List<Comparator>>()
        for (orPart in text.split("||")) {
            val trimmed = orPart.trim()
            if (trimmed.isEmpty()) return null
            val comparators = mutableListOf<Comparator>()
            // hyphen range 优先：`1.2.3 - 2.3.4`
            val hyphen = parseHyphenRange(trimmed)
            if (hyphen != null) {
                comparators.addAll(hyphen)
            } else {
                // 每个空白分隔的 token 独立按 npm 规则解析：比较符、`^`、`~`
                // 可以出现在同一个「与」集合里（`>=1.2.3 ~1.2.3` 是合法的 npm
                // AND 组合），各自转成区间后取交集。解析不了的 token → UNKNOWN。
                for (token in trimmed.split(Regex("\\s+"))) {
                    if (token.isEmpty()) continue
                    val parsed = parseComparator(token) ?: return null
                    comparators.add(parsed)
                }
            }
            if (comparators.isEmpty()) return null
            sets.add(comparators)
        }
        return sets
    }

    /** hyphen range：`1.2.3 - 2.3.4` → `>=1.2.3` 与 `<=2.3.4`（右端缺段则取 < 上界）。 */
    private fun parseHyphenRange(text: String): List<Comparator>? {
        val parts = text.split(Regex("\\s+"))
        if (parts.size != 3 || parts[1] != "-") return null
        val lower = parsePartial(parts[0]) ?: return null
        val upper = parsePartial(parts[2]) ?: return null
        val comparators = mutableListOf<Comparator>()
        comparators.add(Comparator.Gte(lower.lower))
        comparators.add(
            if (upper.isExact) Comparator.Lte(upper.lower) else Comparator.Lt(upper.upper),
        )
        return comparators
    }

    /**
     * 解析一个比较项：`>=1.2.3` / `^1.2.3` / `~1.2` / `1.2.x` / `1.2.3`。
     *
     * 返回 null 表示不支持的写法。
     */
    private fun parseComparator(token: String): Comparator? {
        // 比较符前缀（长的先匹配：`>=` 优于 `>`）。
        for (op in listOf(">=", "<=", ">", "<", "=")) {
            if (token.startsWith(op)) {
                val rest = token.removePrefix(op).trim()
                if (rest.isEmpty()) return null
                val partial = parsePartial(rest) ?: return null
                return when (op) {
                    ">=" -> Comparator.Gte(partial.lower)
                    // 完整版本用严格比较；缺段按 npm 语义折成「下一段起」。
                    "<=" -> if (partial.isExact) {
                        Comparator.Lte(partial.lower)
                    } else {
                        Comparator.Lt(partial.upper)
                    }
                    ">" -> if (partial.isExact) {
                        Comparator.Gt(partial.lower)
                    } else {
                        Comparator.Gte(partial.upper)
                    }
                    // `<` 缺段时补 0（`<1.2` → `<1.2.0`）。
                    "<" -> Comparator.Lt(partial.lower)
                    else -> Comparator.Range(partial.lower, partial.upper)
                }
            }
        }
        if (token.startsWith("^")) {
            val partial = parsePartial(token.removePrefix("^").trim()) ?: return null
            return Comparator.Caret(partial.lower, caretUpper(partial))
        }
        if (token.startsWith("~")) {
            val partial = parsePartial(token.removePrefix("~").trim()) ?: return null
            return Comparator.Tilde(partial.lower, tildeUpper(partial))
        }
        // 裸版本：可能是精确版本，也可能是通配（`1.2.x` / `1.x` / `*`）。
        val partial = parsePartial(token) ?: return null
        return Comparator.Range(partial.lower, partial.upper)
    }

    /**
     * 解析「部分版本」：`1.2.3` / `1.2.x` / `1.x` / `*` / `1.2`（缺段）。
     *
     * [Partial.specified] 是**显式给出的数字段数**（通配位及其后不算）；
     * [Partial.wildcardIndex] 是**通配位下标**——没有显式通配时取「缺段起点」
     * （即缺段位置，等价于把缺失段当通配）。上界统一按「通配位前一位抬一」计算：
     * `1.2.x` → <1.3.0；`1.x` → <2.0.0；`1.2` → <1.3.0；`1.2.3` → <1.2.4。
     */
    private fun parsePartial(raw: String): Partial? {
        val text = raw.trim().removePrefix("v")
        if (text.isEmpty()) return null
        if (text == "*" || text == "x" || text == "X") {
            return Partial(
                lower = intArrayOf(0, 0, 0),
                upper = intArrayOf(MAX, MAX, MAX),
                specified = 0,
                wildcardIndex = 0,
            )
        }
        val parts = text.split('.')
        if (parts.size > 3) return null
        val nums = IntArray(3)
        var specified = 0
        var wildcardIndex = -1
        for (i in parts.indices) {
            val p = parts[i]
            if (p == "x" || p == "X" || p == "*") {
                wildcardIndex = i
                break
            }
            val n = p.toIntOrNull() ?: return null
            if (n < 0) return null
            nums[i] = n
            specified = i + 1
        }
        if (wildcardIndex < 0) wildcardIndex = specified
        val lower = intArrayOf(nums[0], nums[1], nums[2])
        // 上界 = 通配位前一位抬一；通配位为 0（`*`）时无上界。
        val upper = if (wildcardIndex == 0) {
            intArrayOf(MAX, MAX, MAX)
        } else {
            incrementAt(lower, wildcardIndex - 1)
        }
        return Partial(lower, upper, specified, wildcardIndex)
    }

    /**
     * 在 [index] 位抬一：0 → 抬主版本，1 → 抬次版本，2 → 抬修订号。
     * index >= 3（不可能出现）时返回无上界。
     */
    private fun incrementAt(lower: IntArray, index: Int): IntArray = when (index) {
        0 -> intArrayOf(lower[0] + 1, 0, 0)
        1 -> intArrayOf(lower[0], lower[1] + 1, 0)
        2 -> intArrayOf(lower[0], lower[1], lower[2] + 1)
        else -> intArrayOf(MAX, MAX, MAX)
    }

    /**
     * `^` 的上界（开）：允许改动**最左的非零段**，但不越过已给出的段数。
     *
     * - `^1.2.3` → <2.0.0；`^1.2` → <2.0.0；
     * - `^0.2.3` → <0.3.0；`^0.2` → <0.3.0；
     * - `^0.0.3` → <0.0.4；`^0.0` → <0.1.0；`^0` → <1.0.0。
     */
    private fun caretUpper(partial: Partial): IntArray {
        val lower = partial.lower
        // 最左的非零段（只在已给出的段里找）。
        var leftmostNonZero = -1
        for (i in 0 until partial.specified) {
            if (lower[i] != 0) {
                leftmostNonZero = i
                break
            }
        }
        val index = if (leftmostNonZero >= 0) {
            minOf(leftmostNonZero, partial.specified - 1)
        } else {
            // 全零：抬最后一个已给出的段（`^0.0` → <0.1.0；`^0` → <1.0.0）。
            partial.specified - 1
        }
        if (index < 0) return intArrayOf(MAX, MAX, MAX)
        return incrementAt(lower, index)
    }

    /**
     * `~` 的上界（开）：给到次版本就抬次版本，只给主版本就抬主版本。
     *
     * - `~1.2.3` → <1.3.0；`~1.2` → <1.3.0；
     * - `~1` → <2.0.0；`~1.x` → <2.0.0。
     */
    private fun tildeUpper(partial: Partial): IntArray {
        val lower = partial.lower
        return if (partial.specified >= 2) {
            incrementAt(lower, 1)
        } else {
            incrementAt(lower, 0)
        }
    }

    /** 上界哨兵（大于任何真实版本）。 */
    private const val MAX = Int.MAX_VALUE

    /**
     * 「部分版本」的解析结果。
     *
     * @param lower 显式段（缺段补 0）。
     * @param upper 闭开区间的上界（不含）。
     * @param specified 显式给出的数字段数（0..3）。
     * @param wildcardIndex 通配位下标（无显式通配时 = 缺段起点；0 = `*` 无约束）。
     */
    internal data class Partial(
        val lower: IntArray,
        val upper: IntArray,
        val specified: Int,
        val wildcardIndex: Int,
    ) {
        /** 是否是完整精确版本（三段齐备且无通配）。 */
        val isExact: Boolean get() = specified == 3 && wildcardIndex == 3
    }

    /** 单个比较项。 */
    internal sealed interface Comparator {
        fun matches(version: IntArray): Boolean

        /** `>=x.y.z` */
        data class Gte(val bound: IntArray) : Comparator {
            override fun matches(version: IntArray) = compare(version, bound) >= 0
        }

        /** `<=x.y.z` */
        data class Lte(val bound: IntArray) : Comparator {
            override fun matches(version: IntArray) = compare(version, bound) <= 0
        }

        /** `>x.y.z` */
        data class Gt(val bound: IntArray) : Comparator {
            override fun matches(version: IntArray) = compare(version, bound) > 0
        }

        /** `<x.y.z` */
        data class Lt(val bound: IntArray) : Comparator {
            override fun matches(version: IntArray) = compare(version, bound) < 0
        }

        /** 闭开区间 [lower, upper)：裸部分版本 / 通配。 */
        data class Range(val lower: IntArray, val upper: IntArray) : Comparator {
            override fun matches(version: IntArray) =
                compare(version, lower) >= 0 && compare(version, upper) < 0
        }

        /** `^x.y.z`：闭开区间，上界按最左非零段抬。 */
        data class Caret(val lower: IntArray, val upper: IntArray) : Comparator {
            override fun matches(version: IntArray) =
                compare(version, lower) >= 0 && compare(version, upper) < 0
        }

        /** `~x.y.z`：闭开区间，上界按缺省段抬。 */
        data class Tilde(val lower: IntArray, val upper: IntArray) : Comparator {
            override fun matches(version: IntArray) =
                compare(version, lower) >= 0 && compare(version, upper) < 0
        }
    }

    /** 逐段比较（缺段视为 0）。 */
    private fun compare(a: IntArray, b: IntArray): Int {
        for (i in 0 until 3) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x - y
        }
        return 0
    }
}
