package com.dshbox.pluginmanager.market.model

/**
 * 市场的数据模型。字段刻意与上游 `dshmarket` 的目录 JSON、
 * `state.json`、激活状态等契约保持一致，便于与桌面端互迁与后续对齐。
 *
 * 这些类型是 UI 与数据层之间的稳定契约：数据层只能填充它们，
 * UI 只能读取它们；新增字段必须给默认值，不得改动既有字段语义。
 */

/** 目录条目（来自策展目录 JSON）。 */
data class RegistryPlugin(
    val name: String,
    val owner: String,
    val url: String,
    /** 归一后的分类；空集合表示该条目不可用（上游会直接拒绝这种条目）。 */
    val categories: List<String>,
    /** 语言 → 描述。 */
    val description: Map<String, String> = emptyMap(),
    val install: String = "",
    val added: String = "",
    val npm: String? = null,
    val tarball: String? = null,
    val stars: Int? = null,
    /** 缺失表示"没有 npm 包"，不是 0——排序时不得当 0 处理。 */
    val downloads: Int? = null,
    val version: String? = null,
    val deprecated: Boolean = false,
    val replacement: String? = null,
    /**
     * 作者在目录里策展的截图（只收 https 的 GitHub 图床地址）。
     *
     * 目录里只有约两成条目带这个字段；没有时卡片不显示图，不做额外的 README 抽取。
     */
    val screenshots: List<String> = emptyList(),
    /**
     * 目录策展的店面图标（与截图同一信任边界：只收 https 的 GitHub 图床地址）。
     * 缺席或加载失败时，界面回落到作者的 GitHub 头像。
     */
    val icon: String? = null,
) {
    /** 显示名：优先 npm 名，否则 owner/name。 */
    val displayName: String get() = npm ?: "$owner/$name"

    /**
     * 安装身份：与已装清单（profile manifest 包名）可比对的**唯一**标识。
     *
     * 规则：npm 名存在时它就是唯一安装身份；npm 为 null 时返回 null——该条目
     * 没有可与 profile 包名比较的身份。GitHub 短名（`name`）只是仓库短名，允许
     * 与**其他包**的 npm 名撞车（实测：装了 `dsh-reasoning-effort`，未装的
     * `@ayanehana/dsh-reasoning-effort` 因短名冲突被显示为已安装），
     * 所以绝不能拿它去比已装包名。误报"已安装"的危害大于漏报——漏报只是
     * 「发现」页少一个勾、用户仍可点安装；误报会让用户确信已装而跳过安装——
     * 匹配必须向保守侧收窄。
     */
    fun installIdentity(): String? = npm

    fun descriptionFor(language: String): String =
        description[language] ?: description["en"] ?: description.values.firstOrNull() ?: ""
}

/** 策展目录。 */
data class Registry(
    val updated: String,
    val count: Int,
    val categories: Map<String, Map<String, String>>,
    val plugins: List<RegistryPlugin>,
)

/** 宿主兼容性判定结果。 */
data class HostCompatibility(
    val status: Status,
    val basis: Basis,
    val requirement: String? = null,
) {
    enum class Status { COMPATIBLE, INCOMPATIBLE, UNKNOWN }

    /** `MANIFEST` = 有声明可判；`UNDECLARED` = 插件未声明；`UNAVAILABLE` = 取不到信息。 */
    enum class Basis { MANIFEST, UNDECLARED, UNAVAILABLE }

    companion object {
        /** 取不到信息时的默认值：**绝不**判成不兼容。 */
        val unknown = HostCompatibility(Status.UNKNOWN, Basis.UNAVAILABLE)
    }
}

/**
 * 激活状态。
 *
 * 与上游的差别有两处：[LIVE] 不是进程内观测，而是「在 profile bundle 层里、
 * 且没有已知的待生效变更」；[DISABLED_PENDING] 是上游没有的"停用待重启"态。
 */
enum class ActivationState {
    /** 已在 profile bundle 层，且没有待生效的变更。 */
    LIVE,

    /** 有变更要等宿主下次启动才生效（市场自己写的 `--patch` 层，或由用户补丁层引用）。 */
    RESTART,

    /** 装上但当前不参与组合（普通依赖 / 仅在客户端侧存在）。 */
    INERT,

    /** 装了但不可加载（缺入口产物等）。 */
    BROKEN,

    /** 清单里有，但文件不在。 */
    MISSING,

    /** 已停用，且停用已在宿主侧生效。 */
    DISABLED,

    /** 刚在市场里停用：行已写入，宿主下次启动才真正不再加载。 */
    DISABLED_PENDING,

    /** 兼容门禁会在每次启动时拒绝它：由清单声明推出，装完即可判定。 */
    INCOMPATIBLE,

    /** 宿主启动日志显示它被拒绝加载：需真正启动过一次，可覆盖兼容性以外的原因。 */
    DENIED,

    /**
     * 清单声明 `dsh.kind: "library"`（且无 bundle / client）：共享代码，
     * 不是等待启动的插件。上游对同形态判 inert 并单列 library 标记。
     */
    LIBRARY,
}

/** 已安装插件。 */
data class InstalledPlugin(
    val name: String,
    val version: String?,
    val spec: String?,
    val activation: ActivationState,
    /** 判定理由（双语串由上游格式沿用，UI 按 ` / ` 择半展示）。 */
    val reasons: List<String> = emptyList(),
    val deprecated: Boolean = false,
    val replacement: String? = null,
    /** 我在市场里写的备注（200 字以内）。 */
    val note: String? = null,
    /** 是否属于第三方（包名不以官方前缀开头）。 */
    val thirdParty: Boolean = true,
    /**
     * 市场能不能在这里启停它：条目 id 可解析、且不属于宿主基础设施。
     *
     * 由数据层判定——UI 只看激活态是猜不出来的（受保护的包同样是 `LIVE`）。
     */
    val toggleable: Boolean = false,
)

/** 更新检测结果。 */
data class UpdateStatus(
    /** 只向前进：semver 严格更高，或 git 的 commit 变化。 */
    val updateAvailable: Boolean = false,
    val current: String? = null,
    val latest: String? = null,
    /** `npm` / `github` / `linked` / `generation` / `file`。 */
    val kind: String? = null,
    /** 有更新但方向不是"升级"（如切通道）时置位，UI 不得当作更新。 */
    val channelSwitch: String? = null,
    /**
     * **是否真的完成了比较**（拿到了对端版本，且本地版本可比）。
     *
     * `false` 的含义是"我们没查到"，不是"已经是最新"：非 npm 来源
     * （`link:` / `file:` / `github:` / `generation`）与查询失败都落在这里。
     * UI 必须把 `!checked` 渲染成"未检测（附原因）"，只有
     * `checked && !updateAvailable` 才是「已是最新」。
     *
     * 新增字段带默认值 `false`：默认值必须是"保守的一侧"，忘记填的地方
     * 只会显示"未检测"，不会谎报"已是最新"。
     */
    val checked: Boolean = false,

    /** 对端确有更新，但它是普通库依赖而非插件：收回更新入口，只展示事实。 */
    val notAPlugin: Boolean = false,

    /** 用户跟的那条线（非 latest）上有更新的构建；纯事实，不参与 [updateAvailable]。 */
    val newerPrerelease: String? = null,
)

/** 目录加载失败的说明（用于 UI 给出具体原因，而不是"加载失败"四个字）。 */
data class RegistryFailure(
    val message: String,
    val attempts: Int,
    val elapsedMs: Long,
)

/** 市场页签。 */
enum class MarketTab { DISCOVER, INSTALLED }
