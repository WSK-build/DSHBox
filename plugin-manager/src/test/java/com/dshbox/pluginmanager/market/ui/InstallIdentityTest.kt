package com.dshbox.pluginmanager.market.ui

import com.dshbox.pluginmanager.market.model.ActivationState
import com.dshbox.pluginmanager.market.model.HostCompatibility
import com.dshbox.pluginmanager.market.model.InstalledPlugin
import com.dshbox.pluginmanager.market.model.RegistryPlugin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 安装身份匹配规则的固定用例。
 *
 * 目录条目有两种身份——npm 名（`displayName`）与 GitHub 短名（`name`）。已装
 * 清单读的是 profile manifest 的 **npm 包名**；GitHub 短名允许与**另一个**包的
 * npm 名撞车（实机案例：装了 `dsh-reasoning-effort`，未装的
 * `@ayanehana/dsh-reasoning-effort` 因短名撞车被显示为已安装）。所以「已安装」
 * 判定只认 npm 名，短名绝不参与；identity 为 null 时恒判未安装（保守侧）。
 * compatibility 查表是另一笔账——数据层以条目 `displayName` 建键（npm 名或
 * `owner/name`），查表也只走 `displayName`，短名同样不参与。
 */
class InstallIdentityTest {

    /** 实机案例形态：未装条目的短名撞上已装包的 npm 名。 */
    private val shortNameCollision = RegistryPlugin(
        name = "dsh-reasoning-effort",
        owner = "ayanehana",
        url = "https://github.com/ayanehana/dsh-reasoning-effort",
        categories = listOf("reasoning"),
        npm = "@ayanehana/dsh-reasoning-effort",
    )

    private val noNpmEntry = RegistryPlugin(
        name = "dsh-no-npm",
        owner = "someone",
        url = "https://github.com/someone/dsh-no-npm",
        categories = listOf("tool"),
        npm = null,
    )

    private fun installed(name: String) =
        InstalledPlugin(name = name, version = null, spec = null, activation = ActivationState.LIVE)

    // ── installIdentity：规则本体 ──────────────────────────────

    @Test
    fun installIdentityIsNpmNameWhenPresent() {
        assertEquals("@ayanehana/dsh-reasoning-effort", shortNameCollision.installIdentity())
    }

    @Test
    fun installIdentityIsNullWithoutNpmName() {
        assertNull(noNpmEntry.installIdentity())
    }

    // ── isInstalled / isInstalledInRegistry（同一口径） ──────────

    @Test
    fun shortNameCollisionIsNotInstalled() {
        // 已装的是 dsh-reasoning-effort；未装条目的 name 恰好同名，不得误报。
        val installed = listOf(installed("dsh-reasoning-effort"))
        assertFalse(isInstalled(shortNameCollision, installed))
        assertFalse(isInstalledInRegistry(shortNameCollision, setOf("dsh-reasoning-effort")))
    }

    @Test
    fun exactNpmNameMatchIsInstalled() {
        val installed = listOf(installed("@ayanehana/dsh-reasoning-effort"))
        assertTrue(isInstalled(shortNameCollision, installed))
        assertTrue(isInstalledInRegistry(shortNameCollision, setOf("@ayanehana/dsh-reasoning-effort")))
    }

    @Test
    fun entryWithoutNpmNameIsNeverInstalled() {
        // 没有 npm 名就没有可与 profile 包名比较的身份：即使短名 / owner/name
        // 出现在已装清单里，也只能如实显示未安装（保守侧）。
        assertFalse(isInstalled(noNpmEntry, listOf(installed("dsh-no-npm"))))
        assertFalse(isInstalled(noNpmEntry, listOf(installed("someone/dsh-no-npm"))))
        assertFalse(isInstalledInRegistry(noNpmEntry, setOf("dsh-no-npm", "someone/dsh-no-npm")))
        assertFalse(isInstalled(noNpmEntry, emptyList()))
    }

    // ── compatibilityFor（只读查表，宽松侧保留） ─────────────────

    @Test
    fun compatibilityWithNpmNameOnlyLooksUpDisplayName() {
        val byNpm = HostCompatibility(HostCompatibility.Status.COMPATIBLE, HostCompatibility.Basis.MANIFEST)
        val byShortName = HostCompatibility(HostCompatibility.Status.INCOMPATIBLE, HostCompatibility.Basis.MANIFEST)
        // 表里同时有 npm 键与短名键：npm 名存在时只认 npm 键，短名不参与，
        // 免得别的包按短名登记的结论错挂到这条上。
        val table = mapOf(
            "@ayanehana/dsh-reasoning-effort" to byNpm,
            "dsh-reasoning-effort" to byShortName,
        )
        assertSame(byNpm, compatibilityFor(shortNameCollision, table))
    }

    @Test
    fun compatibilityWithNpmNameMissesWhenOnlyShortNameKeyExists() {
        // npm 条目只有短名键时不得回落（回落就是撞名的口子）。
        val byShortName = HostCompatibility(HostCompatibility.Status.COMPATIBLE, HostCompatibility.Basis.MANIFEST)
        assertNull(compatibilityFor(shortNameCollision, mapOf("dsh-reasoning-effort" to byShortName)))
    }

    @Test
    fun compatibilityWithoutNpmNameLooksUpOwnerSlashNameOnly() {
        val byOwnerSlashName = HostCompatibility(HostCompatibility.Status.COMPATIBLE, HostCompatibility.Basis.MANIFEST)
        val byShortName = HostCompatibility(HostCompatibility.Status.INCOMPATIBLE, HostCompatibility.Basis.MANIFEST)
        // npm 为 null：displayName 即 owner/name，是数据层的真实键口径；
        // 短名键在真实数据流里不存在，也不得参与查表。
        assertEquals(
            byOwnerSlashName,
            compatibilityFor(noNpmEntry, mapOf("someone/dsh-no-npm" to byOwnerSlashName)),
        )
        assertNull(compatibilityFor(noNpmEntry, mapOf("dsh-no-npm" to byShortName)))
        assertNull(compatibilityFor(noNpmEntry, emptyMap()))
    }
}
