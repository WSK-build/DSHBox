package com.dshbox.app.common

object Constants {
    const val DSH_DEFAULT_HOST = "127.0.0.1"
    const val DSH_DEFAULT_PORT = 3080

    /**
     * 本机 DSH 端口自适应的探测区间宽度：可监听端口为
     * [DSH_DEFAULT_PORT] .. [DSH_DEFAULT_PORT] + [DSH_PROBE_PORT_COUNT] - 1
     * （当前 3080..3099）。宿主端口探测与 Gecko 状态桥扩展的 origin 区间
     * （manifest match 规则、background/content 脚本、构建期页面兼容配置）
     * 都以这一常量为唯一宽度来源——任何一侧独改宽度都会出现「宿主挪了端口、
     * 桥不认」或反之的链路断裂。
     */
    const val DSH_PROBE_PORT_COUNT = 20

    /** WebView loads the DSH loopback URL. Both localhost and 127.0.0.1 are allowed by NSC. */
    const val DSH_BASE_URL = "http://$DSH_DEFAULT_HOST:$DSH_DEFAULT_PORT"

    // 旧的 DSH_MIRRORS / DSH_LAYER_BASE_URL（预构建 dsh_layer.tar.zst 下载源）已废弃——
    // 该下载源从未存在，在线更新改为「探测 npm 源 + guest 内 npm 拉包」，
    // 见 common/DshSources.kt 与 SandboxManager.installDshFromNpm。

    /** Online-update guard: minimum free bytes on the app storage before a guest npm install starts. */
    const val DSH_INSTALL_MIN_FREE_BYTES = 1L * 1024 * 1024 * 1024 // 1 GiB

    const val MIN_SUPPORTED_SDK = 29

    /** Default Linux workspace inside the Debian sandbox. */
    const val SANDBOX_WORKSPACE = "/root/projects"

    /** Android-side sandbox directory names (App-specific storage). */
    const val DIR_RUNTIME = "runtime"
    const val DIR_SANDBOX = "sandbox"
    const val DIR_USER_DATA = "user-data"
    const val DIR_LOGS = "logs"
    const val DIR_BACKUPS = "backups"
    const val DIR_UPDATES = "updates"

    const val MAX_AUTO_RESTART_ATTEMPTS = 3

    const val HEALTHCHECK_TIMEOUT_MS = 5_000L
    const val DSH_READY_TIMEOUT_MS = 120_000L

    /** SharedPreferences key: whether the app has completed the first-run bootstrap. */
    const val PREFS_NAME = "dshapp_prefs"
    const val PREF_FIRST_RUN_COMPLETED = "first_run_completed"

    /** Marker embedded in the sandbox keepalive command to distinguish the PRoot process. */
    const val SANDBOX_KEEPALIVE_MARKER = "dshapp-sandbox-keepalive"

    /**
     * Marker used to locate the DSH PRoot process at stop time. The DSH layer is
     * mounted at /opt/dshapp/runtime (bound by BOTH sandbox and DSH proot), so
     * "/opt/dshapp/runtime" would also match the sandbox keepalive cmdline and
     * stopDsh() would kill the whole sandbox tree. Instead match the DSH-ONLY
     * entry token `@deepseek-ai/dsh/lib/bin.js` (present only in the DSH PRoot
     * cmdline: `node --expose-internals .../@deepseek-ai/dsh/lib/bin.js --profile web`).
     */
    const val DSH_START_SCRIPT = "@deepseek-ai/dsh/lib/bin.js"

    /**
     * 宿主启动 DSH 时使用的 profile 名（`dsh --profile <名>`）。
     *
     * 是**唯一真相**，有两处消费者：启动参数（`SandboxProcessRunner`）与
     * profile 级文件路径推导（`DshWebViewScreen` 打开配置文件的目标）。
     * 上游把 profile 的配置文档定在 `<DSH_HOME>/profiles/<名>/cordis.patch.yml`，
     * 因此这个名字一旦改了、路径必须跟着改，不能各写一份字面量。
     */
    const val DSH_WEB_PROFILE = "web"

    /**
     * guest 内放置「Android 硬链接兼容垫片」的目录（宿主侧目录 bind 到此）。
     *
     * 垫片是 app 侧**运行期**注入的唯一 Android 兼容手段：它只替换
     * `node:fs/promises` 的 `link`，不修改 DSH 源码，因此不存在上游改名/改形态
     * 导致的锚点漂移。DSH 入口以 `--import` 预加载它（见 buildProotDshCommand）。
     */
    const val DSH_LINK_SHIM_GUEST_DIR = "/opt/dshbox"

    /** 垫片在 guest 内的完整路径（`--import` 的目标）。 */
    const val DSH_LINK_SHIM_GUEST_PATH = "$DSH_LINK_SHIM_GUEST_DIR/link-shim.mjs"

    /**
     * 包管理器用的硬链接垫片（aarch64 `.so`，由 `LD_PRELOAD` 注入）。
     *
     * 与上面的 Node 垫片同一个宿主侧目录、同一种交付方式，但作用对象不同：dpkg 在事务末尾
     * 创建账本备份时调用 `link(2)`，而 Android 应用数据文件系统不支持硬链接——本垫片把
     * 该调用退化为复制，使包事务能够完整走完。仅由 apt/dpkg 包装脚本按需注入。
     */
    const val DSH_LINK_SHIM_SO_GUEST_PATH = "$DSH_LINK_SHIM_GUEST_DIR/libdshbox-link.so"

    /**
     * `xdg-open` 垫片在 guest 内的文件名。与硬链接垫片同目录（`/opt/dshbox`）：
     * DSH 的 `openNativeTextFile` 按 PATH 查找 `xdg-open`，而 base 层没有这个
     * 二进制——本垫片把打开请求转写成请求文件交给宿主 APP（内置查看器），
     * 不修改 DSH 源码，System / Gecko 行为一致。
     */
    const val XDG_OPEN_SHIM_NAME = "xdg-open"

    /** `xdg-open` 垫片写出的请求文件名（宿主与 guest 同名，同在 `/opt/dshbox`）。 */
    const val XDG_OPEN_REQUEST_NAME = "xdg-open.request"

    /**
     * guest 内「工具链缓存」挂载点（宿主侧 `SandboxConfig.guestCacheDir` bind 到此）。
     *
     * 装 `dsh plugin` 用的 pnpm 时，pnpm 的 store **默认往 `$HOME` 写**：会落进 base 层
     * （Files 页看不见、清理规则也扫不到）。pnpm 包装脚本把 store 指到本挂载点的
     * `pnpm-store` 子目录；随包 pnpm 本体的释放目录也在本挂载点（由 bootstrap
     * 释放至此），见各常量说明。
     */
    const val DSHBOX_GUEST_CACHE_DIR = "/opt/dshbox-cache"

    /** guest-cache 挂载点的宿主侧目录名（appFilesDir 之下）。
     *  [com.dshbox.app.sandbox.SandboxConfig.guestCacheDir] 与市场判定面共引此常量，
     *  目录改名时编译期即断，避免两侧路径静默分叉。 */
    const val GUEST_CACHE_DIR_LEAF = "guest-cache"

    /** pnpm 镜像源覆盖文件名（guest `/opt/dshbox-cache/pnpm-registry`）。
     *  一行裸 URL；文件缺失或为空 = 未配置（回退官方 registry）。App 侧探测后原子
     *  写入；pnpm 包装脚本不读它，唯一消费者是插件市场的判定面（经 PluginPaths
     *  直读宿主侧同一文件，bind 挂载同一位）。 */
    const val PNPM_REGISTRY_FILE_LEAF = "pnpm-registry"

    /** pnpm 镜像源探测的单次总预算（毫秒）。双源竞速共用此预算。 */
    const val PNPM_REGISTRY_PROBE_BUDGET_MS = 2500

    /** 镜像探测看门狗的提前量（毫秒）：看门狗落点严格早于探测超时点，
     *  留出断开连接、解除阻塞读的时间窗。 */
    const val PNPM_REGISTRY_WATCHDOG_LEAD_MS = 250

    /** 官方 npm registry 基址（探测与未配置时的缺省，无尾斜杠）。 */
    const val PNPM_OFFICIAL_REGISTRY_BASE = "https://registry.npmjs.org"

    /** 国内镜像 npm registry 基址（探测候选；与上游 dsh-market China 区同源，无尾斜杠）。 */
    const val PNPM_CHINA_REGISTRY_BASE = "https://mirrors.cloud.tencent.com/npm"

    /** 随包 pnpm 缓存"就绪"标记文件名（内容 = 资产 sha256，用于幂等与版本一致性）。 */
    const val COREPACK_CACHE_READY_MARKER = ".ready-sha256"

    /** APK 内置工具链缓存的资产目录（构建脚本产物入库处）。 */
    const val TOOLCHAIN_CACHE_ASSET_DIR = "toolchain-cache"

    /** 内置 pnpm 缓存资产文件名（不含扩展名前缀；.tar.zst + .sha256 成对）。 */
    const val COREPACK_CACHE_ASSET_NAME = "corepack-pnpm-11.1.2.tar.zst"

    /** 随包 pnpm 的释放目录名（位于工具链缓存挂载点之下）。
     *  bootstrap 把 APK 内置的 pnpm 缓存释放到宿主侧 `guest-cache/corepack`，
     *  pnpm 包装脚本按 guest 侧同一路径定位 pnpm 入口。
     *  名称沿用 corepack 的缓存布局（`v1/<name>/<version>` + `lastKnownGood.json`），
     *  与是否使用 corepack 无关。 */
    const val COREPACK_CACHE_DIR_LEAF = "corepack"

    /**
     * opencode 终端 Agent 的安装落点（guest 侧）。
     *
     * 宿主侧是该缓存挂载点内的同名目录：**既不在工作区里、也不在运行环境层里**，
     * 因此换层不会丢、文件页也看不到它。插件面板里的安装/更新/删除三个动作都只作用于此目录。
     */
    const val OPENCODE_GUEST_DIR = "$DSHBOX_GUEST_CACHE_DIR/opencode"

    /**
     * opencode 的安装暂存目录（与安装落点**同一个挂载点内**）。
     *
     * 装完在同一卷内 `mv` 过去，是原子动作、不会留下"装到一半"的状态；中途被杀时残留只落在这里，
     * 由设置页的清理项兜底（见 `SandboxCleanup` 的缓存类白名单）。
     */
    const val OPENCODE_STAGING_GUEST_DIR = "$DSHBOX_GUEST_CACHE_DIR/.staging-opencode"

    /**
     * opencode 的命令包装脚本名：落在 CLI 垫片目录（终端 PATH 首项），因此终端里直接敲
     * `opencode` 即可。脚本常驻，内部自行判断有没有装（未装时给出引导，而不是"命令不存在"）。
     */
    const val OPENCODE_SHIM_NAME = "opencode"

    /** opencode 的启动器路径（安装目录下的 npm 产物）；包装脚本与安装态探测共用同一来源。 */
    const val OPENCODE_LAUNCHER = "$OPENCODE_GUEST_DIR/node_modules/.bin/opencode"

    /**
     * 共享区在 guest 内的挂载根：宿主 Android 公共存储的 `DSHBox` 目录绑定为
     * `/root/share/DSHBox`；用户后续自选挂载的目录也落在本挂载根之下。
     * 宿主目录不存在（未授权或未创建）时不绑定，会话照常启动。
     */
    const val SHARE_AREA_GUEST_DIR = "/root/share"

    /** 共享区内建目录名（宿主公共存储与 guest 两侧同名，即所有应用可见的那个文件夹）。 */
    const val SHARE_AREA_DIR_NAME = "DSHBox"

    /**
     * 应用管理的随包资产在工作区内的固定目录。
     *
     * 与 DSH 自己的数据（profiles / sessions / settings.yaml / storages / credentials）
     * 分开存放：`bin/` 目录使用 0555，文件使用 0444-0555，bootstrap 时重新设置权限；
     * 其余子目录保留运行期写入能力。
     *
     * 子目录用途：
     * - `bin/`                     CLI 包装脚本（基础设施）
     * - `dshbox-plugins/`          我方自有插件包的装配暂存
     * - `dsh-official-plugin/`     「DSH官方插件」的覆盖层
     * - `plugin-market/`           「插件市场」的停用行（与安全模式共写，见对应常量）
     * - `safe-mode/`               「绝对安全模式」独占层（将来容纳安全模式自身的产物）
     */
    const val DSHBOX_ASSETS_RELATIVE_DIR = ".dsh/dshbox"

    /** 同上，guest 侧绝对路径（`user-data` 绑定为 `/root/projects`）。 */
    const val DSHBOX_ASSETS_GUEST_DIR = "/root/projects/$DSHBOX_ASSETS_RELATIVE_DIR"

    /**
     * 自有插件包的装配暂存目录名，与源码目录 `plugin-manager/dshbox-plugins/` 同名。
     */
    const val DSHBOX_PLUGINS_LEAF = "dshbox-plugins"

    /** 同上，相对 user-data 的完整路径。 */
    const val DSHBOX_PLUGINS_RELATIVE_DIR = "$DSHBOX_ASSETS_RELATIVE_DIR/$DSHBOX_PLUGINS_LEAF"

    /** 同上，guest 侧绝对路径。 */
    const val DSHBOX_PLUGINS_GUEST_DIR = "/root/projects/$DSHBOX_PLUGINS_RELATIVE_DIR"

    /**
     * DSH `web` profile 在 guest 内的目录，自有插件装配到此目录。
     *
     * 宿主侧即 `user-data/.dsh/profiles/web`。由 dsh 自己创建：
     * 该目录不存在（DSH 从没跑过）时我们不装配，也不替它建目录。
     */
    const val DSH_WEB_PROFILE_GUEST_DIR = "/root/projects/.dsh/profiles/web"

    /**
     * **插件市场的**覆盖层（停用行）。
     *
     * ⚠️ 这份文件由**插件市场与安全模式共写**（`DefaultMarketRepository` 的停用/启用、
     * `PluginSafetyMode` 的加载失败隔离与隔离清单恢复），因此文件名带上了两者的名字。
     * **故意共用一份、不要拆**：它与"哪些第三方条目当前被停用"是同一个集合，拆成两份后
     * 两份都是 `disabled` 行、后层覆盖前层，一方"恢复启用"另一方看不见 —— 历史上真机上
     * 就是这么把已隔离的坏插件放回去、导致 DSH 起不来的。
     *
     * `--patch` 可重复，启动时按存在与否逐个追加（见 `DefaultSandboxManager.dshOverlayGuestPaths`）。
     */
    const val DSH_PLUGIN_MARKET_OVERLAY_GUEST_PATH =
        "/root/projects/.dsh/dshbox/plugin-market/market-and-safe-mode-overlay.yml"

    /** 宿主侧相对 user-data 的同一份文件。 */
    const val DSH_PLUGIN_MARKET_OVERLAY_RELATIVE_PATH =
        ".dsh/dshbox/plugin-market/market-and-safe-mode-overlay.yml"

    /**
     * **绝对安全模式独占的**覆盖层：整层只有"停用第三方条目"这一类行。
     *
     * 与市场那份分开是必须的，不是洁癖：该模式的"关闭 = 撤销我改的一切"一旦建立在前一份
     * 文件的快照上，快照过期就会把别人写的停用行翻回启用（同上，真机事故）。独占一层之后，
     * "关闭"只是删掉这个文件，谁也不会被覆盖。
     *
     * 追加在市场层**之后**：`disabled` 后层覆盖前层，绝对安全模式的语义
     * （不加载任何第三方插件）优先于其它层的判断。
     */
    const val DSH_SAFE_MODE_ABSOLUTE_OVERLAY_GUEST_PATH =
        "/root/projects/.dsh/dshbox/safe-mode/absolute-safe-mode.yml"

    /** 宿主侧相对 user-data 的同一份文件。 */
    const val DSH_SAFE_MODE_ABSOLUTE_OVERLAY_RELATIVE_PATH =
        ".dsh/dshbox/safe-mode/absolute-safe-mode.yml"

    /**
     * **「DSH官方插件」的覆盖层**：把上游"按 profile 类型默认关闭"的条目重新打开。
     *
     * 上游把部分 Web 能力做成默认关闭的条目（例如侧边栏浏览器在 web profile 下
     * 由 `disabled: !!js "ctx.get('profileContext')?.name !== 'desktop'"` 关闭）。
     * 宿主不改 DSH 源码、也不动 profile 里用户的 `cordis.patch.yml`，而是用 dsh
     * 官方的 `--patch` 入口（应用在 profile 层之后，按 id 逐键覆盖、后层胜）覆盖它。
     *
     * ⚠️ 这里的 "official" 指**上游官方插件**，与 `dshbox-plugins/` 下我们自己那两个包
     * （`@local/` 前缀）不是一回事。
     *
     * 独占一层的原因与市场/绝对安全模式一致：`--patch` 可重复，分层才能让各写入方互不覆盖。
     * 追加在市场层与绝对安全模式层**之前**：本层只开官方内置条目，
     * 绝对安全模式的语义（不加载第三方插件）应当保持最后发言权。
     */
    const val DSH_OFFICIAL_PLUGIN_OVERLAY_GUEST_PATH =
        "/root/projects/.dsh/dshbox/dsh-official-plugin/dsh-official-plugin-overlay.yml"

    /** 宿主侧相对 user-data 的同一份文件。 */
    const val DSH_OFFICIAL_PLUGIN_OVERLAY_RELATIVE_PATH =
        ".dsh/dshbox/dsh-official-plugin/dsh-official-plugin-overlay.yml"

    /**
     * **webserver host/port 覆盖层**（本机 DSH 端口自适应）。
     *
     * 取证（@deepseek-ai/dsh-web-app@0.2.2-rc.1 的 `cordis.patch.yml`，发布层源）：
     * webserver 条目为 `- id: webserver, name: '@deepseek-ai/dsh-host-webserver'`，
     * `config.host`（127.0.0.1|0.0.0.0，构造函数训注：通配地址被拒）、
     * `config.port`（natural，max 65535；`dsh-host-webserver/lib/index.js` 的
     * `z.object({host, port})`）。本层只逐键覆盖 host/port，条目其余键
     * （inject/tls/compression 等）不动 —— patch 语义本就是"替换整个 config"，
     * 因此**必须把要保的键一起带上**（见 DshWebserverOverlay.render）。
     *
     * 独立一层，与既有三层互不覆盖（`--patch` 可重复、按存在追加）；
     * 由宿主在每次启动 DSH 前整份重写，host/port 永远是本层说了算。
     */
    const val DSH_WEBSERVER_OVERLAY_GUEST_PATH =
        "/root/projects/.dsh/dshbox/webserver-port/webserver-port-overlay.yml"

    /** 宿主侧相对 user-data 的同一份文件：guest 内 `/root/projects` 绑定的
     *  正是 user-data，因此该相对路径 + [DSH_WEBSERVER_OVERLAY_GUEST_PATH]
     *  指向同一份文件——写入方与 DSH 读方一一映射，端口覆盖层必然可达。 */
    const val DSH_WEBSERVER_OVERLAY_RELATIVE_PATH =
        ".dsh/dshbox/webserver-port/webserver-port-overlay.yml"

    // ---- 实例参数化路径（活跃 home 随槽切换；上方常量为 [DshInstance.MAIN] 的特化） ----
    // 一致性由 ConstantsInstancePathsTest 锁定：常量必须恒等于对应函数(MAIN)。

    /** 我方随包资产目录（相对 user-data），按实例 home 解析。 */
    fun dshboxAssetsRelativeDir(instance: DshInstance): String = "${instance.homeLeaf}/dshbox"

    /** 同上，guest 侧绝对路径。 */
    fun dshboxAssetsGuestDir(instance: DshInstance): String =
        "$SANDBOX_WORKSPACE/${dshboxAssetsRelativeDir(instance)}"

    /** 自有插件装配暂存目录（相对 user-data），按实例 home 解析。 */
    fun dshboxPluginsRelativeDir(instance: DshInstance): String =
        "${dshboxAssetsRelativeDir(instance)}/$DSHBOX_PLUGINS_LEAF"

    /** 同上，guest 侧绝对路径。 */
    fun dshboxPluginsGuestDir(instance: DshInstance): String =
        "$SANDBOX_WORKSPACE/${dshboxPluginsRelativeDir(instance)}"

    /** DSH `web` profile 的 guest 目录，按实例 home 解析。 */
    fun dshWebProfileGuestDir(instance: DshInstance): String =
        "$SANDBOX_WORKSPACE/${instance.homeLeaf}/profiles/$DSH_WEB_PROFILE"

    /** 插件市场覆盖层（相对 user-data），按实例 home 解析。 */
    fun dshPluginMarketOverlayRelativePath(instance: DshInstance): String =
        "${dshboxAssetsRelativeDir(instance)}/plugin-market/market-and-safe-mode-overlay.yml"

    /** 同上，guest 侧绝对路径。 */
    fun dshPluginMarketOverlayGuestPath(instance: DshInstance): String =
        "$SANDBOX_WORKSPACE/${dshPluginMarketOverlayRelativePath(instance)}"

    /** 绝对安全模式覆盖层（相对 user-data），按实例 home 解析。 */
    fun dshSafeModeAbsoluteOverlayRelativePath(instance: DshInstance): String =
        "${dshboxAssetsRelativeDir(instance)}/safe-mode/absolute-safe-mode.yml"

    /** 同上，guest 侧绝对路径。 */
    fun dshSafeModeAbsoluteOverlayGuestPath(instance: DshInstance): String =
        "$SANDBOX_WORKSPACE/${dshSafeModeAbsoluteOverlayRelativePath(instance)}"

    /** 「DSH官方插件」覆盖层（相对 user-data），按实例 home 解析。 */
    fun dshOfficialPluginOverlayRelativePath(instance: DshInstance): String =
        "${dshboxAssetsRelativeDir(instance)}/dsh-official-plugin/dsh-official-plugin-overlay.yml"

    /** 同上，guest 侧绝对路径。 */
    fun dshOfficialPluginOverlayGuestPath(instance: DshInstance): String =
        "$SANDBOX_WORKSPACE/${dshOfficialPluginOverlayRelativePath(instance)}"

    /** webserver host/port 覆盖层（相对 user-data），按实例 home 解析。 */
    fun dshWebserverOverlayRelativePath(instance: DshInstance): String =
        "${dshboxAssetsRelativeDir(instance)}/webserver-port/webserver-port-overlay.yml"

    /** 同上，guest 侧绝对路径。 */
    fun dshWebserverOverlayGuestPath(instance: DshInstance): String =
        "$SANDBOX_WORKSPACE/${dshWebserverOverlayRelativePath(instance)}"

    /** webserver 覆盖层的目标 loader 条目 id（见上取证）。 */
    const val DSH_WEBSERVER_ENTRY_ID = "webserver"

    /** webserver 条目的提供者包名（覆盖行必须复述它，同 DshOfficialPlugins 的安全栓）。 */
    const val DSH_WEBSERVER_ENTRY_NAME = "@deepseek-ai/dsh-host-webserver"

    /**
     * 「移动端适配插件已装配」的偏好键（持久化于应用偏好，不进 user-data）。
     *
     * 由设置页在装配/移除成功时翻转。bootstrap 用它决定是否要把 profile 里的
     * 插件副本刷新为当前 APK 版本（见 SandboxService.ensureOwnPluginsAssembled）：
     * 用户装配过才刷新，没装配过就不擅自往他的 DSH profile 里塞插件。
     */
    /** 旧资产目录（`.dsh/bin` 等）是否已清理过（一次性，避免每次启动误删用户文件）。 */
    const val PREF_LEGACY_ASSETS_PURGED = "legacy_assets_purged"

    const val PREF_MOBILE_ADAPT_INSTALLED = "mobile_adapt_installed"

    /**
     * 「DSH连接手机（mobile-pilot）」是否装配的偏好键（与 [PREF_MOBILE_ADAPT_INSTALLED] 并列）。
     *
     * 语义与移动端适配包完全一致：**装配成功 = true，卸载成功 = false**，bootstrap 据此在
     * dsh 启动前确保该包装配到位（见 `SandboxService.ensureOwnPluginsAssembled`）。
     */
    const val PREF_MOBILE_PILOT_ENABLED = "mobile_pilot_enabled"

    /** Whether the Browser Cordis adapter should be assembled in the DSH profile. */
    const val PREF_BROWSER_PLUGIN_ENABLED = "browser_adapter_plugin_enabled"
    const val PREF_BROWSER_PLUGIN_LAST_ERROR = "browser_plugin_last_error"

    /**
     * 改名前的旧键（`mobile-pilot` 一度叫 `pilot`，且当时的开关只记状态、不做任何动作）。
     *
     * 保留它**只为一次性迁移**：老用户若拨过那条开关，其选择要跟着搬到新键上，
     * 不能被"默认开启"覆盖掉。迁移完成后本键不再被读写。
     */
    const val PREF_LEGACY_PILOT_ENABLED = "pilot_enabled"

    /**
     * 「最近一次 mobile-pilot 自动装配失败的原因」（偏好键），与 [PREF_MOBILE_ADAPT_LAST_ERROR] 同理：
     * 启动期失败没有前台 UI 可弹提示，但必须让用户可感知。
     */
    const val PREF_MOBILE_PILOT_LAST_ERROR = "mobile_pilot_last_error"

    /**
     * 「最近一次插件自动刷新失败的原因」（偏好键）。
     *
     * 自动刷新（bootstrap 阶段）失败时无法弹 Toast（没有可用的前台 UI 上下文），
     * 但**必须让用户可感知** —— 否则设置页只显示一个灰色开关，用户无从得知
     * 为什么插件没生效。因此把失败原因写在这里，由设置页读取并展示；
     * 刷新成功后清空该键。
     */
    const val PREF_MOBILE_ADAPT_LAST_ERROR = "mobile_adapt_last_error"
}
