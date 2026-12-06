import java.io.FileInputStream
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val keystoreProperties = Properties()
val keystorePropertiesFile = rootProject.file("keystore.properties")
val hasReleaseKeystore = keystorePropertiesFile.exists()
if (hasReleaseKeystore) {
    FileInputStream(keystorePropertiesFile).use { keystoreProperties.load(it) }
}

extensions.configure<com.android.build.api.dsl.ApplicationExtension> {
    namespace = "com.dshbox.app"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    signingConfigs {
        create("release") {
            // 启用 v2 和 v3 签名；v3 支持签名密钥轮换。
            enableV1Signing = false
            enableV2Signing = true
            enableV3Signing = true
            if (hasReleaseKeystore) {
                storeFile = file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
        // debug / 无正式 keystore 时的回退签名同样走 v2+v3：minSdk 29
        // 不需要 v1，v3 为后续密钥轮换留出通道。
        getByName("debug") {
            enableV1Signing = false
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    defaultConfig {
        applicationId = "com.dshbox.app"
        minSdk = 29
        targetSdk = 36
        // 多语言版本：联合国六语 + 语言选择器 + 硬编码清零 + 布局恒 LTR + i18n 门禁。
        versionCode = 16
        versionName = "1.6.0"
        buildConfigField("String", "DSH_GECKOVIEW_VERSION", "\"${libs.versions.geckoview.get()}\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables.useSupportLibrary = true
    }

    flavorDimensions += "dshRenderer"
    productFlavors {
        create("systemWebView") {
            dimension = "dshRenderer"
        }
        create("gecko") {
            dimension = "dshRenderer"
            ndk {
                abiFilters += "arm64-v8a"
            }
        }
    }

    buildTypes {
        debug {
            buildConfigField("boolean", "ENABLE_WEBVIEW_DEBUGGING", "true")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            buildConfigField("boolean", "ENABLE_WEBVIEW_DEBUGGING", "false")
            signingConfig = if (hasReleaseKeystore) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    sourceSets {
        getByName("main") {
            // 运行环境资产全部在源码内维护：app/src/main/assets/runtime 下只有
            // App 自有的 android-side 薄层（android-side.tar.zst + .sha256），
            // 已随仓库提交。Debian base / Node.js 大层走在线安装或离线运行环境包，
            // DSH 层走独立的 npm 在线安装 / 离线导入，三者都不再进 APK，
            // 因此不再引用源码外的 runtime/android-assets 目录。
        }
    }
    packaging {
        jniLibs.useLegacyPackaging = true
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        // BouncyCastle（bcprov/bcutil/bcpg 三个 jar 各自带一份同名文件）会在这里撞车：
        // "3 files found with path 'META-INF/versions/9/OSGI-INF/MANIFEST.MF'"，
        // 缺这一行整个 assemble 阶段就过不去（debug/release 都一样）。
        // 该文件是给 OSGi 用的，APK 里不需要。仅打包管道层面的排除，不改任何功能代码。
        resources.excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
    }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    // DSH 渲染器按 flavor 选择具体引擎，共享协议始终可用。
    add("systemWebViewImplementation", project(":dsh-renderer:api"))
    add("systemWebViewImplementation", project(":dsh-renderer:system"))
    add("geckoImplementation", project(":dsh-renderer:api"))
    add("geckoImplementation", project(":dsh-renderer:gecko"))
    // GeckoView 158 的 lifecycle 2.11 要求 Compose runtime 1.11；gecko 变体
    // 必须用与它匹配的 BOM 编译/运行，否则 LocalViewModelStoreOwner 会缺 HostDefaultKey。
    add("geckoImplementation", enforcedPlatform(libs.androidx.compose.bom.gecko))

    implementation(project(":common"))
    implementation(project(":browser:browser-api"))
    implementation(project(":browser:browser-runtime"))
    implementation(project(":browser:browser-bridge"))
    implementation(project(":bridge"))
    implementation(project(":sandbox-manager"))
    implementation(project(":agent-api-connectors:dsh-api-connector"))
    implementation(project(":terminal-session"))
    implementation(project(":terminal-view"))
    implementation(project(":plugin-manager"))
    // 实例注册表：应急实例槽位与 home 目录操作。
    implementation(project(":instance-manager"))
    // 手机助手适配层。核心层（interlock-relay-core）由它 api 传递，故此处不必再写一行。
    implementation(project(":pilot:dshbox-adapter"))
    // 远程连接面板：首页「远程」页签的内容模块。
    implementation(project(":remote-connection"))
    // 局域网访问页的二维码生成（version catalog 既有条目，remote-connection
    // 亦使用同一依赖做扫码解码——此处仅为编译期可见性，非新增外部依赖）。
    implementation(libs.zxing.core)

    implementation(libs.androidx.core.ktx)
    // 应用内语言切换（AppCompatDelegate.setApplicationLocales；
    // API<33 走 appcompat 持久化 + Activity 重建，API 33+ 委托系统 LocaleManager）
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.webkit)
    implementation(libs.androidx.documentfile)
    implementation(libs.commons.compress)
    // 代码编辑核心（撤销/搜索/行号），LGPL-2.1-or-later 未修改 aar
    implementation(libs.sora.editor)
    // Markdown 预览（Apache-2.0）
    implementation(libs.markwon.core)
    // Markdown 表格（GFM 扩展，ext-tables；Apache-2.0 同 markwon）
    implementation(libs.markwon.ext.tables)
    // XmlPullParser 仅测试期依赖（kxml2 供 JVM 单测；设备上走平台自带实现——
    // 若随 APK 打包会与平台库类冲突致 R8 失败，且徒增体积）
    testImplementation(libs.kxml2)
    // 测试期依赖：运行期末的 app 状态对象（AppDshAddressState / AppDshBehaviorState）
    // 中转化 mutableStateOf，需在测试 classpath 提供 compose-runtime（version 由
    // compose-bom 对齐，纯 JVM 可用——无 Android 依赖）。
    // tar.zst 条目枚举（zstd-jni classes；arm64 .so 已在 jniLibs，零下载）
    implementation(files("$rootDir/libs/zstd-jni-1.5.7-15-classes.jar"))
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui)
    // Android's JVM unit-test jar ships *throwing* org.json stubs, so the
    // packument parser (DshPackumentEngines) cannot parse anything under unit
    // tests. Use the real implementation for the test classpath only (same
    // pattern as browser/browser-runtime and plugin-manager).
    testImplementation("org.json:json:20240303")
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

apply(from = "license-assets.gradle")

// release 产物按发版命名规范输出：dshbox-v<version>-<flavor>-release.apk。
androidComponents {
    onVariants { variant ->
        if (variant.buildType != "release") return@onVariants
        val flavor = variant.flavorName ?: return@onVariants
        // 发版命名用 system/gecko 短名，构建变体名仍保留 systemWebView。
        val flavorSuffix = if (flavor == "systemWebView") "system" else flavor
        variant.outputs.forEach { output ->
            output.outputFileName.set(
                "dshbox-v${output.versionName.get()}-$flavorSuffix-release.apk",
            )
        }
    }
}

// Preserve the existing CI/release entry point after introducing renderer flavors.
// Without this aggregate, an unqualified testDebugUnitTest would omit app tests.
tasks.register("testDebugUnitTest") {
    group = "verification"
    description = "Run both DSH renderer app variants and compatibility semantics"
    dependsOn("testSystemWebViewDebugUnitTest", "testGeckoDebugUnitTest",
        ":dsh-renderer:system:testCompatibilityJavaScript")
}
