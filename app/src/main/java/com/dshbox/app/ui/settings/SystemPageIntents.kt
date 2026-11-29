package com.dshbox.app.ui.settings

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * 统一解析器要打开的系统页类别：后台高耗电管理（[SystemPage.BACKGROUND]）、
 * 自启动管理（[SystemPage.AUTOSTART]）、敏感弹窗权限管理
 * （[SystemPage.POPUP]，暂未接入 UI，仅保留入口）。
 */
internal enum class SystemPage { BACKGROUND, AUTOSTART, POPUP }

/**
 * 统一的厂商系统页解析器：各系统页的入口组件作为数据表维护，解析与启动
 * 流程完全一致，不写任何按品牌的分支。
 *
 * 解析规则（候选逐一尝试，第一个成功即返回 true）：
 * - 候选按设备品牌排序：[Build.MANUFACTURER] 与 [Build.BRAND]（小写）命中
 *   候选的品牌标签组时排前，未命中保持表内顺序。
 * - 启动前先 [PackageManager.resolveActivity] 确认组件可解析，且
 *   [ActivityInfo.exported] 为 true，避免把用户带到打不开的页面。
 * - 启动用 [runCatching] 包裹；[Context] 不是 [Activity] 时补
 *   [Intent.FLAG_ACTIVITY_NEW_TASK]。
 * - 全部候选失败时退到本应用的应用详情页；详情页也失败才返回 false，
 *   由调用方负责提示失败。
 */
internal object SystemPageIntents {
    /** extra 取值类型：包名 / 应用显示名。 */
    private enum class ExtraValue {
        PACKAGE {
            override fun resolve(context: Context): String = context.packageName
        },
        APP_LABEL {
            override fun resolve(context: Context): String =
                context.packageManager.getApplicationLabel(context.applicationInfo).toString()
        },
        ;

        abstract fun resolve(context: Context): String
    }

    /**
     * 一个候选入口：组件名或 action 二选一（[className] 为 null 时用
     * [action]），[brandTags] 是该候选所属的品牌标签组，[extras] 为启动时
     * 附带的固定键值（取值按 [ExtraValue] 解析）。
     */
    private class Candidate(
        val brandTags: Set<String>,
        val packageName: String,
        val className: String? = null,
        val action: String? = null,
        val extras: List<Pair<String, ExtraValue>> = emptyList(),
    ) {
        fun buildIntent(context: Context): Intent? {
            val intent = when {
                className != null -> Intent().setComponent(ComponentName(packageName, className))
                action != null -> Intent(action).setPackage(packageName)
                else -> return null
            }
            for ((key, value) in extras) {
                intent.putExtra(key, value.resolve(context))
            }
            return intent
        }
    }

    // 品牌标签组：设备的 MANUFACTURER / BRAND（小写）包含其中之一即命中。
    private val vivoFamily = setOf("vivo", "iqoo")
    private val xiaomiFamily = setOf("xiaomi", "redmi", "poco")
    private val huaweiFamily = setOf("huawei")
    private val honorFamily = setOf("honor", "hihonor")
    private val oppoFamily = setOf("oppo", "oneplus", "realme", "coloros")

    private val tables: Map<SystemPage, List<Candidate>> = mapOf(
        SystemPage.BACKGROUND to listOf(
            Candidate(vivoFamily, "com.vivo.abe", "com.vivo.applicationbehaviorengine.ui.ExcessivePowerManagerActivity"),
            Candidate(vivoFamily, "com.iqoo.powersaving", "com.iqoo.powersaving.PowerSavingManagerActivity"),
            Candidate(
                xiaomiFamily,
                "com.miui.powerkeeper",
                "com.miui.powerkeeper.ui.HiddenAppsConfigActivity",
                extras = listOf(
                    "package_name" to ExtraValue.PACKAGE,
                    "package_label" to ExtraValue.APP_LABEL,
                ),
            ),
            Candidate(huaweiFamily, "com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
        ),
        SystemPage.AUTOSTART to listOf(
            Candidate(vivoFamily, "com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
            Candidate(vivoFamily, "com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"),
            Candidate(vivoFamily, "com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
            Candidate(xiaomiFamily, "com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
            Candidate(huaweiFamily, "com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            Candidate(huaweiFamily, "com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"),
            Candidate(honorFamily, "com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
        ),
        SystemPage.POPUP to listOf(
            Candidate(
                vivoFamily,
                "com.vivo.permissionmanager",
                "com.vivo.permissionmanager.activity.SoftPermissionDetailActivity",
                extras = listOf("packagename" to ExtraValue.PACKAGE),
            ),
            Candidate(
                vivoFamily,
                "com.vivo.permissionmanager",
                action = "permission.intent.action.softPermissionDetail",
                extras = listOf("packagename" to ExtraValue.PACKAGE),
            ),
            Candidate(vivoFamily, "com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.PurviewTabActivity"),
            Candidate(
                xiaomiFamily,
                "com.miui.securitycenter",
                "com.miui.permcenter.permissions.PermissionsEditorActivity",
                extras = listOf("extra_pkgname" to ExtraValue.PACKAGE),
            ),
            Candidate(
                xiaomiFamily,
                "com.miui.securitycenter",
                "com.miui.permcenter.permissions.AppPermissionsEditorActivity",
                extras = listOf("extra_pkgname" to ExtraValue.PACKAGE),
            ),
        ),
    )

    /** 设备品牌标识：小写的厂商与品牌，空串剔除。 */
    private val deviceTags: Set<String> = setOf(
        Build.MANUFACTURER.orEmpty().lowercase(),
        Build.BRAND.orEmpty().lowercase(),
    ).filterTo(mutableSetOf()) { it.isNotEmpty() }

    /** 打开指定类别的系统页；返回是否成功，失败由调用方提示。 */
    internal fun open(context: Context, page: SystemPage): Boolean {
        for (candidate in orderedCandidates(page)) {
            if (tryLaunch(context, candidate)) return true
        }
        // 全部候选失败：退到本应用的应用详情页，系统有什么开关由系统呈现。
        return start(context, appDetailsIntent(context))
    }

    /** 候选排序：命中设备品牌的排前（稳定排序，组内保持表内顺序）。 */
    private fun orderedCandidates(page: SystemPage): List<Candidate> {
        val candidates = tables.getValue(page)
        if (deviceTags.isEmpty()) return candidates
        return candidates.sortedBy { if (it.matchesDevice()) 0 else 1 }
    }

    /** 纯函数：给定设备品牌标签，返回该页的候选顺序（单测直接锁表内约束）。 */
    internal fun orderedKeys(page: SystemPage, tags: Set<String>): List<String> {
        val candidates = tables.getValue(page)
        val ordered = if (tags.isEmpty()) candidates
        else candidates.sortedBy { if (it.matchesDevice(tags)) 0 else 1 }
        return ordered.map { it.key() }
    }

    /** 纯函数：候选的稳定标识（包名/组件或 action），供单测核对表内容。 */
    internal fun candidateKeys(page: SystemPage): List<String> =
        tables.getValue(page).map { it.key() }

    private fun Candidate.matchesDevice(tags: Set<String> = deviceTags): Boolean =
        brandTags.any { tag -> tags.any { it.contains(tag) } }

    /** 稳定标识：包名 + 组件类名（或 action）。 */
    private fun Candidate.key(): String = "$packageName/${className ?: action}"

    /** 组装 intent、确认可解析且已导出后启动；任一步失败都返回 false。 */
    private fun tryLaunch(context: Context, candidate: Candidate): Boolean {
        val intent = runCatching { candidate.buildIntent(context) }.getOrNull() ?: return false
        val resolvable = runCatching {
            val info = context.packageManager.resolveActivity(intent, 0)?.activityInfo
            info != null && info.exported
        }.getOrDefault(false)
        if (!resolvable) return false
        return start(context, intent)
    }

    private fun start(context: Context, intent: Intent): Boolean {
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    private fun appDetailsIntent(context: Context): Intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.parse("package:${context.packageName}"),
    )
}
