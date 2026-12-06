package com.dshbox.app.common

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * node 版本 × semver range 的三态判定。
 *
 * 表驱动覆盖 DSH 实际用到的两个 range（`>=24.9.0` 与
 * `^24.22.3 || >=26.13.1`）以及各种边界写法。
 *
 * 三态的语义边界：
 * - NOT_SATISFIED 只是「提示用户确认后仍可尝试」，**不锁死**；
 * - UNKNOWN 表示「不知道」（缺字段 / 非法写法 / 预发布输入），绝不当成不满足。
 */
class NodeVersionRangeTest {

    private fun assertVerdict(
        expected: NodeRangeVerdict,
        nodeVersion: String?,
        range: String?,
    ) {
        assertEquals(
            "node=$nodeVersion range=$range",
            expected,
            NodeVersionRange.check(nodeVersion, range),
        )
    }

    // ------------------------------------------------- DSH 的两个实际 range

    @Test
    fun dshLowerBoundRange() {
        // >=24.9.0：三个内置预设都满足。
        assertVerdict(NodeRangeVerdict.SATISFIED, "24.19.0", ">=24.9.0")
        assertVerdict(NodeRangeVerdict.SATISFIED, "24.23.0", ">=24.9.0")
        assertVerdict(NodeRangeVerdict.SATISFIED, "26.14.0", ">=24.9.0")
        // 下界之下不满足。
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "24.8.9", ">=24.9.0")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "22.11.0", ">=24.9.0")
    }

    @Test
    fun dshCaretOrRange() {
        // ^24.22.3 || >=26.13.1 —— DSH 0.2.3-alpha.2+ 的实际声明。
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "24.19.0", "^24.22.3 || >=26.13.1")
        assertVerdict(NodeRangeVerdict.SATISFIED, "24.23.0", "^24.22.3 || >=26.13.1")
        assertVerdict(NodeRangeVerdict.SATISFIED, "26.14.0", "^24.22.3 || >=26.13.1")
        // 26.13.0 落在 gap 里（<26.13.1 且不在 24 的 caret 范围内）。
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "26.13.0", "^24.22.3 || >=26.13.1")
        // 25.x 两边都不沾。
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "25.0.0", "^24.22.3 || >=26.13.1")
    }

    @Test
    fun caretUpperBound() {
        // ^24.22.3：同主版本内抬次版本 —— 24.x 全含，25.0.0 不含。
        assertVerdict(NodeRangeVerdict.SATISFIED, "24.22.3", "^24.22.3")
        assertVerdict(NodeRangeVerdict.SATISFIED, "24.23.0", "^24.22.3")
        assertVerdict(NodeRangeVerdict.SATISFIED, "24.99.99", "^24.22.3")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "24.22.2", "^24.22.3")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "25.0.0", "^24.22.3")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "26.0.0", "^24.22.3")
    }

    @Test
    fun caretOnZeroMajorRaisesMinorInstead() {
        // 0.x 的 caret 语义：抬修订号而非主版本。
        assertVerdict(NodeRangeVerdict.SATISFIED, "0.2.9", "^0.2.3")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "0.3.0", "^0.2.3")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "0.2.2", "^0.2.3")
    }

    // --------------------------------------------------------- 比较符与组合

    @Test
    fun comparisonOperators() {
        assertVerdict(NodeRangeVerdict.SATISFIED, "24.9.0", ">=24.9.0")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "24.8.9", ">=24.9.0")
        assertVerdict(NodeRangeVerdict.SATISFIED, "24.9.1", ">24.9.0")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "24.9.0", ">24.9.0")
        assertVerdict(NodeRangeVerdict.SATISFIED, "24.9.0", "<=24.9.0")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "24.9.1", "<=24.9.0")
        assertVerdict(NodeRangeVerdict.SATISFIED, "24.8.9", "<24.9.0")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "24.9.0", "<24.9.0")
        assertVerdict(NodeRangeVerdict.SATISFIED, "24.9.0", "=24.9.0")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "24.9.1", "=24.9.0")
    }

    @Test
    fun spaceIsAnd() {
        // 空格 = 与：下界与上界同时成立才满足。
        assertVerdict(NodeRangeVerdict.SATISFIED, "24.23.0", ">=24.22.3 <27")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "24.19.0", ">=24.22.3 <27")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "27.0.0", ">=24.22.3 <27")
        assertVerdict(NodeRangeVerdict.SATISFIED, "26.14.0", ">=24.22.3 <27")
    }

    @Test
    fun tildeRaisesPatchOnly() {
        // ~26.14.0：抬修订号。
        assertVerdict(NodeRangeVerdict.SATISFIED, "26.14.0", "~26.14.0")
        assertVerdict(NodeRangeVerdict.SATISFIED, "26.14.5", "~26.14.0")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "26.15.0", "~26.14.0")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "26.13.9", "~26.14.0")
    }

    /**
     * `~` 的上界按**缺省段**处理。
     *
     * npm 语义：`~1.2.3` → [1.2.3,1.3.0)；`~1.2` → [1.2.0,1.3.0)；
     * `~1` → [1.0.0,2.0.0)（只给主版本时抬主版本，不是抬次版本）。
     */
    @Test
    fun tildeUpperBoundFollowsMissingSegments() {
        // ~1.2 → [1.2.0, 1.3.0)
        assertVerdict(NodeRangeVerdict.SATISFIED, "1.2.0", "~1.2")
        assertVerdict(NodeRangeVerdict.SATISFIED, "1.2.99", "~1.2")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "1.3.0", "~1.2")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "1.1.9", "~1.2")
        // ~1 → [1.0.0, 2.0.0)
        assertVerdict(NodeRangeVerdict.SATISFIED, "1.0.0", "~1")
        assertVerdict(NodeRangeVerdict.SATISFIED, "1.9.9", "~1")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "2.0.0", "~1")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "0.9.9", "~1")
    }

    /**
     * `^` 的上界按**最左非零段**处理。
     *
     * `^1.2` → [1.2.0,2.0.0)（不是 [1.2.0,1.3.0)）；`^0.2` → [0.2.0,0.3.0)。
     */
    @Test
    fun caretUpperBoundFollowsLeftmostNonZeroSegment() {
        assertVerdict(NodeRangeVerdict.SATISFIED, "1.2.0", "^1.2")
        assertVerdict(NodeRangeVerdict.SATISFIED, "1.99.99", "^1.2")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "2.0.0", "^1.2")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "1.1.9", "^1.2")
        // 0.x：抬次版本。
        assertVerdict(NodeRangeVerdict.SATISFIED, "0.2.9", "^0.2")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "0.3.0", "^0.2")
        // 0.0.x：抬修订号。
        assertVerdict(NodeRangeVerdict.SATISFIED, "0.0.3", "^0.0.3")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "0.0.4", "^0.0.3")
    }

    /**
     * 部分版本（缺段）在比较符下的 npm 语义。
     *
     * `<1.2` → <1.2.0；`<=1.2` → <1.3.0；`>1.2` → >=1.3.0。
     */
    @Test
    fun partialVersionsWithComparisonOperators() {
        assertVerdict(NodeRangeVerdict.SATISFIED, "1.1.9", "<1.2")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "1.2.0", "<1.2")
        assertVerdict(NodeRangeVerdict.SATISFIED, "1.2.9", "<=1.2")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "1.3.0", "<=1.2")
        assertVerdict(NodeRangeVerdict.SATISFIED, "1.3.0", ">1.2")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "1.2.9", ">1.2")
        assertVerdict(NodeRangeVerdict.SATISFIED, "1.2.0", ">=1.2")
    }

    @Test
    fun exactVersion() {
        assertVerdict(NodeRangeVerdict.SATISFIED, "24.19.0", "24.19.0")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "24.19.1", "24.19.0")
    }

    @Test
    fun wildcards() {
        // 26.x：整个 26 主版本。
        assertVerdict(NodeRangeVerdict.SATISFIED, "26.0.0", "26.x")
        assertVerdict(NodeRangeVerdict.SATISFIED, "26.14.0", "26.x")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "27.0.0", "26.x")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "25.9.9", "26.x")
        // 24.19.x：同主次版本。
        assertVerdict(NodeRangeVerdict.SATISFIED, "24.19.0", "24.19.x")
        assertVerdict(NodeRangeVerdict.SATISFIED, "24.19.7", "24.19.x")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "24.20.0", "24.19.x")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "24.18.9", "24.19.x")
        // *：无约束。
        assertVerdict(NodeRangeVerdict.SATISFIED, "26.14.0", "*")
    }

    /**
     * 通配位的下界/上界必须按**首个通配位**算。
     *
     * 若把「首个通配位的下标」当成「段数」：`1.x` 算成 [1.0.0,1.1.0)、
     * `1.2.x` 算成 [1.2.0,1.2.1)——都收窄了一个数量级，会把本该兼容的版本判成
     * 不兼容（进而误导用户）。
     */
    @Test
    fun wildcardUpperBoundUsesFirstWildcardPosition() {
        // 1.x → [1.0.0, 2.0.0)
        assertVerdict(NodeRangeVerdict.SATISFIED, "1.0.0", "1.x")
        assertVerdict(NodeRangeVerdict.SATISFIED, "1.9.9", "1.x")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "2.0.0", "1.x")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "0.9.9", "1.x")
        // 1.2.x → [1.2.0, 1.3.0)
        assertVerdict(NodeRangeVerdict.SATISFIED, "1.2.0", "1.2.x")
        assertVerdict(NodeRangeVerdict.SATISFIED, "1.2.99", "1.2.x")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "1.3.0", "1.2.x")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "1.1.9", "1.2.x")
        // 26.x → [26.0.0, 27.0.0)（与 26.14.0 同主版本内全部）
        assertVerdict(NodeRangeVerdict.SATISFIED, "26.14.0", "26.x")
        assertVerdict(NodeRangeVerdict.SATISFIED, "26.99.99", "26.x")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "27.0.0", "26.x")
    }

    @Test
    fun hyphenRange() {
        // 1.2.3 - 2.3.4 → >=1.2.3 且 <=2.3.4
        assertVerdict(NodeRangeVerdict.SATISFIED, "24.19.0", "24.0.0 - 24.23.0")
        assertVerdict(NodeRangeVerdict.SATISFIED, "24.23.0", "24.0.0 - 24.23.0")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "24.23.1", "24.0.0 - 24.23.0")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "23.9.9", "24.0.0 - 24.23.0")
    }

    // ------------------------------------------------------------ 未知口径

    @Test
    fun emptyOrMissingRange_isUnknown() {
        assertVerdict(NodeRangeVerdict.UNKNOWN, "24.19.0", null)
        assertVerdict(NodeRangeVerdict.UNKNOWN, "24.19.0", "")
        assertVerdict(NodeRangeVerdict.UNKNOWN, "24.19.0", "   ")
    }

    @Test
    fun unparsableRange_isUnknown() {
        // 解析不了的写法一律 UNKNOWN —— 绝不猜。
        assertVerdict(NodeRangeVerdict.UNKNOWN, "24.19.0", "not-a-range")
        assertVerdict(NodeRangeVerdict.UNKNOWN, "24.19.0", ">=")
        assertVerdict(NodeRangeVerdict.UNKNOWN, "24.19.0", ">=1.2.3 ||")
        // 残缺的 `~`（缺版本号）与 `&&`（npm 不认的连接符）。
        assertVerdict(NodeRangeVerdict.UNKNOWN, "24.19.0", ">=1.2.3 ~")
        assertVerdict(NodeRangeVerdict.UNKNOWN, "24.19.0", ">=1.2.3 && <2.0.0")
    }

    @Test
    fun unparsableNodeVersion_isUnknown() {
        assertVerdict(NodeRangeVerdict.UNKNOWN, null, ">=24.9.0")
        assertVerdict(NodeRangeVerdict.UNKNOWN, "", ">=24.9.0")
        assertVerdict(NodeRangeVerdict.UNKNOWN, "24", ">=24.9.0")
        assertVerdict(NodeRangeVerdict.UNKNOWN, "24.19", ">=24.9.0")
        assertVerdict(NodeRangeVerdict.UNKNOWN, "abc", ">=24.9.0")
    }

    @Test
    fun prereleaseNodeVersion_isUnknown() {
        // 预发布版本与 range 的关系在 semver 里是特例（默认不参与范围匹配），
        // 保守判 UNKNOWN —— 宁可说「不知道」，不要给可能错误的结论。
        assertVerdict(NodeRangeVerdict.UNKNOWN, "26.14.0-rc.1", ">=24.9.0")
        assertVerdict(NodeRangeVerdict.UNKNOWN, "24.19.0-nightly", ">=24.9.0")
    }

    @Test
    fun prereleaseRangeVersion_isUnknown() {
        // range 里带预发布版本同样不可判定。
        assertVerdict(NodeRangeVerdict.UNKNOWN, "24.19.0", ">=24.9.0-rc.1")
        assertVerdict(NodeRangeVerdict.UNKNOWN, "24.19.0", "24.19.0-rc.1")
    }

    @Test
    fun orChain_allowsOneSideToSatisfy() {
        // 第一分支就满足 → 满足。
        assertVerdict(NodeRangeVerdict.SATISFIED, "30.0.0", ">=24.9.0 || >=30.0.0")
        assertVerdict(NodeRangeVerdict.SATISFIED, "28.0.0", ">=24.9.0 || >=30.0.0")
        // 第二分支才满足 → 也满足。
        assertVerdict(NodeRangeVerdict.SATISFIED, "31.0.0", ">=40.0.0 || >=30.0.0")
        // 有上界的分支：28.0.0 落在两个分支的 gap 里 → 不满足。
        assertVerdict(
            NodeRangeVerdict.NOT_SATISFIED,
            "28.0.0",
            ">=24.9.0 <26.0.0 || >=30.0.0",
        )
        assertVerdict(NodeRangeVerdict.SATISFIED, "25.0.0", ">=24.9.0 <26.0.0 || >=30.0.0")
        assertVerdict(NodeRangeVerdict.SATISFIED, "30.0.0", ">=24.9.0 <26.0.0 || >=30.0.0")
    }

    /**
     * npm 允许比较符与 `^`/`~` 出现在同一个「与」集合里（取交集）。
     *
     * 把这种组合判成非法 → UNKNOWN 属过度保守：npm 本身接受
     * `>=1.2.3 ~1.2.3`（= ~1.2.3）。
     */
    @Test
    fun mixedOperatorsInOneAndSet_isIntersected() {
        // >=1.2.3 ~1.2.3 → 交集 = [1.2.3,1.3.0)
        assertVerdict(NodeRangeVerdict.SATISFIED, "1.2.3", ">=1.2.3 ~1.2.3")
        assertVerdict(NodeRangeVerdict.SATISFIED, "1.2.9", ">=1.2.3 ~1.2.3")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "1.3.0", ">=1.2.3 ~1.2.3")
        assertVerdict(NodeRangeVerdict.NOT_SATISFIED, "1.2.2", ">=1.2.3 ~1.2.3")
    }
}
