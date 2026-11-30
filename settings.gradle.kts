pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven("https://maven.mozilla.org/maven2/") {
            content {
                includeGroup("org.mozilla.geckoview")
            }
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "DSHapp"

include(":app")
include(":common")
include(":sandbox-manager")
include(":bridge")
include(":terminal-emulator")
include(":terminal-view")
include(":terminal-session")
include(":plugin-manager")
// 实例注册：DSH 主/应急实例的槽位持有、持久化与 home 目录操作。
include(":instance-manager")
include(":pilot")
// `:pilot` 是手机助手的模块容器：核心 interlock-relay-core（可独立发布的平台层）与
// dshbox 适配层 dshbox-adapter 分列其下；模块目录在源码树的 pilot/ 下。
include(":pilot:interlock-relay-core")
include(":pilot:dshbox-adapter")
// 开发者模式：设备级提权能力（ADB 通道与 Root 通道）的独立实现与面板。
include(":pilot:developer-access")
include(":browser:browser-api")
include(":browser:browser-runtime")
include(":browser:browser-bridge")
include(":browser:browser-devtools")
include(":dsh-renderer:api")
include(":dsh-renderer:system")
include(":dsh-renderer:gecko")
// 远程连接：手机端打开电脑端 DSH 远程插件的页面（扫码/手动输入配对 + 远程会话显示）。
include(":remote-connection")
// Agent API 接入层：DSH 等 Agent 的本机 API 连接器（/connect、/api、remote.mux）。
include(":agent-api-connectors:dsh-api-connector")
