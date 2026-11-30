plugins {
    alias(libs.plugins.android.library)
}

extensions.configure<com.android.build.api.dsl.LibraryExtension> {
    namespace = "com.dshbox.dsh.renderer.gecko"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        minSdk = 29
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    api(project(":dsh-renderer:api"))

    // Fixed arm64-only release; the Mozilla repository is group-scoped in settings.gradle.kts.
    implementation(libs.geckoview.arm64)
}

// Keep the page-world compatibility implementation in the renderer API asset
// tree, and copy that single source into the built-in extension at build time.
abstract class CopyPageCompatAsset : DefaultTask() {
    @get:InputFile
    abstract val sourceFile: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun copyAsset() {
        val targetDirectory = outputDirectory.get().dir("dsh-status-bridge").asFile
        targetDirectory.mkdirs()
        sourceFile.get().asFile.copyTo(
            targetDirectory.resolve("dsh-page-compat.js"),
            overwrite = true,
        )
    }
}

abstract class GeneratePageCompatConfig : DefaultTask() {
    @get:InputFile
    abstract val constantsFile: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun generate() {
        val source = constantsFile.get().asFile.readText()
        val host = Regex("const\\s+val\\s+DSH_DEFAULT_HOST\\s*=\\s*\"([^\"]+)\"")
            .find(source)
            ?.groupValues
            ?.get(1)
            ?: error("DSH_DEFAULT_HOST not found in Constants.kt")
        val port = Regex("const\\s+val\\s+DSH_DEFAULT_PORT\\s*=\\s*(\\d+)")
            .find(source)
            ?.groupValues
            ?.get(1)
            ?: error("DSH_DEFAULT_PORT not found in Constants.kt")
        val portCount = Regex("const\\s+val\\s+DSH_PROBE_PORT_COUNT\\s*=\\s*(\\d+)")
            .find(source)
            ?.groupValues
            ?.get(1)?.toIntOrNull()
            ?: error("DSH_PROBE_PORT_COUNT not found in Constants.kt")
        require(portCount >= 1) { "DSH_PROBE_PORT_COUNT must be positive" }
        val minPort = port.toInt()
        val maxPort = minPort + portCount - 1
        val targetDirectory = outputDirectory.get().dir("dsh-status-bridge").asFile
        targetDirectory.mkdirs()
        targetDirectory.resolve("page-compat-config.js").writeText(
            """
            /*
             * Generated from common Constants (DSH_DEFAULT_HOST/PORT and
             * DSH_PROBE_PORT_COUNT). The gecko variant cannot carry the runtime
             * port into a built-in extension, so the shared page compatibility
             * script receives the whole probe span and verifies the actual
             * page origin against it. Known limitation: the DSH Enter key
             * switch is not carried here — the page layer keeps its built-in
             * "send" behaviour for gecko; revisit together with the DSH
             * keybinding review.
             */
            (function () {
              'use strict';
              var key = Symbol.for('com.dshbox.renderer.dsh-page-compat-config.v1');
              Object.defineProperty(globalThis, key, {
                configurable: true,
                enumerable: false,
                writable: false,
                value: Object.freeze({
                  trustedOriginRange: Object.freeze({
                    scheme: "http",
                    host: "$host",
                    minPort: $minPort,
                    maxPort: $maxPort
                  })
                })
              });
            }());
            """.trimIndent() + "\n",
        )
    }
}

val copyPageCompatAsset = tasks.register<CopyPageCompatAsset>("copyPageCompatAsset") {
    sourceFile.set(rootProject.layout.projectDirectory.file(
        "dsh-renderer/api/src/main/assets/dsh-renderer/dsh-page-compat.js"
    ))
    outputDirectory.set(layout.buildDirectory.dir("generated/dshPageCompatAssets"))
}

val generatePageCompatConfig = tasks.register<GeneratePageCompatConfig>(
    "generatePageCompatConfig",
) {
    constantsFile.set(rootProject.layout.projectDirectory.file(
        "common/src/main/java/com/dshbox/app/common/Constants.kt"
    ))
    outputDirectory.set(layout.buildDirectory.dir("generated/dshPageCompatConfigAssets"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(
            copyPageCompatAsset,
            CopyPageCompatAsset::outputDirectory,
        )
        variant.sources.assets?.addGeneratedSourceDirectory(
            generatePageCompatConfig,
            GeneratePageCompatConfig::outputDirectory,
        )
    }
}

val generatedPageCompatConfigFile =
    layout.buildDirectory.file("generated/dshPageCompatConfigAssets/dsh-status-bridge/page-compat-config.js")

val testStatusBridgeJavaScript = tasks.register<Exec>("testStatusBridgeJavaScript") {
    group = "verification"
    description = "Run Gecko status bridge Node behavior tests"
    dependsOn(generatePageCompatConfig)
    inputs.files(
        "src/main/assets/dsh-status-bridge/manifest.json",
        "src/main/assets/dsh-status-bridge/background.js",
        "src/main/assets/dsh-status-bridge/content.js",
        "src/test/js/gecko-status-bridge.test.cjs",
        generatedPageCompatConfigFile,
    )
    workingDir(projectDir)
    commandLine(
        "node",
        "src/test/js/gecko-status-bridge.test.cjs",
        generatedPageCompatConfigFile.get().asFile.absolutePath,
    )
}

// 共享页面兼容脚本（api 模块资产）的可信 origin 闸门行为测试：精确形态
// （system WebView 适配器运行期注入）与区间形态（本模块构建期生成配置）
// 双契约固定。脚本本体不在本模块，但其区间形态的唯一消费方是 gecko 变体，
// 测试与状态桥测试同通道执行。
val testPageCompatJavaScript = tasks.register<Exec>("testPageCompatJavaScript") {
    group = "verification"
    description = "Run shared page-compat trust-rule Node behavior tests"
    inputs.files(
        rootProject.layout.projectDirectory.file(
            "dsh-renderer/api/src/main/assets/dsh-renderer/dsh-page-compat.js"
        ),
        "src/test/js/dsh-page-compat.test.cjs",
    )
    workingDir(projectDir)
    commandLine(
        "node",
        "src/test/js/dsh-page-compat.test.cjs",
    )
}

tasks.matching { it.name == "testDebugUnitTest" || it.name == "testReleaseUnitTest" }
    .configureEach {
        dependsOn(testStatusBridgeJavaScript)
        dependsOn(testPageCompatJavaScript)
    }

gradle.projectsEvaluated {
    rootProject.project(":app").tasks.matching {
        it.name == "testGeckoDebugUnitTest"
    }.configureEach {
        dependsOn(testStatusBridgeJavaScript)
        dependsOn(testPageCompatJavaScript)
    }
}
