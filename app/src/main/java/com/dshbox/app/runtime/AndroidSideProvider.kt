package com.dshbox.app.runtime

import android.content.Context
import android.util.Log
import com.dshbox.app.common.AppResult
import com.dshbox.app.sandbox.BundleManager
import com.dshbox.app.sandbox.SandboxConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * App 内置 android-side 层（第三层）的取用口。
 *
 * android-side 是 **App 自有**的随包薄层（proot / shmem / loader），随 APK 的
 * `assets/runtime/android-side.tar.zst` 分发；它**不属于**用户导入的运行环境包。
 * 运行环境包只带 base + node，缺的那一层由本类从 APK 资产解出交给
 * 导入流程注入暂存区。
 *
 * 与 [OnlineRuntimeImportManager.prepareAndroidSide] 共用同一份资产口径：
 * 同一处解包、同一处校验侧车 SHA，避免两条路径给出不同内容的第三层。
 *
 * 本类在 app 层（它才拿得到 APK assets）；sandbox-manager 通过
 * [SandboxConfig.androidSideProvider] 回调取用，不持有 Android Context。
 */
class AndroidSideProvider(
    private val context: Context,
    /** 应用 filesDir：解出的层暂存于此（不进 user-data，不进运行环境本体）。 */
    private val appFilesDir: File,
    private val bundleManager: BundleManager = BundleManager(SandboxConfig(appFilesDir = appFilesDir)),
) {
    companion object {
        private const val TAG = "AndroidSideProvider"

        /** APK 资产目录（与 [com.dshbox.app.sandbox.BundledRuntimeInstaller.ASSETS_DIR] 同口径）。 */
        const val ASSETS_DIR = "runtime"

        /** 层归档文件名（源码内维护，随仓库提交）。 */
        const val ARCHIVE_NAME = "android-side.tar.zst"

        /** 层目录名（与 profile 的层名一致）。 */
        const val LAYER_DIR_NAME = "android-side"

        /** 暂存根目录名：解出的层目录放在这里，供导入流程拷进暂存区。 */
        private const val STAGING_ROOT = "android-side-bundled"
    }

    /**
     * 解出 APK 内置的 android-side 层，返回**已就绪的层目录**（含 `bin/proot`）。
     *
     * 每次都按**当前 APK 资产**重新解包（111 KB，成本可忽略）：不复用缓存里
     * 已解出的层，否则 App 升级后导入的仍是旧 android-side。
     *
     * 失败返回 null（资产缺失/损坏/解包失败）——调用方据此明确失败，不允许
     * 带着缺层的 body 上位。
     */
    suspend fun stagedLayer(): File? = withContext(Dispatchers.IO) {
        val stagingRoot = File(appFilesDir, STAGING_ROOT).apply { mkdirs() }
        val dest = File(stagingRoot, LAYER_DIR_NAME)
        dest.deleteRecursively()
        val archive = File(stagingRoot, ARCHIVE_NAME)
        try {
            context.assets.open("$ASSETS_DIR/$ARCHIVE_NAME").use { input ->
                archive.outputStream().use { output -> input.copyTo(output) }
            }
            val expected = readSidecarSha()
            if (expected != null && !bundleManager.verifySha256(archive, expected)) {
                Log.w(TAG, "bundled android-side failed SHA-256 verification")
                return@withContext null
            }
            when (val r = bundleManager.extractTarGz(archive, dest)) {
                is AppResult.Failure -> {
                    Log.w(TAG, "bundled android-side extraction failed: ${r.error.message}")
                    dest.deleteRecursively()
                    null
                }
                is AppResult.Success -> {
                    if (!File(dest, "bin/proot").isFile) {
                        Log.w(TAG, "bundled android-side layer is malformed (bin/proot missing)")
                        dest.deleteRecursively()
                        null
                    } else {
                        dest
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "bundled android-side read failed: ${t.message}")
            dest.deleteRecursively()
            null
        } finally {
            archive.delete()
        }
    }

    /** 资产侧的 `.sha256` 侧车内容（缺失则返回 null = 不做校验）。 */
    private fun readSidecarSha(): String? = try {
        context.assets.open("$ASSETS_DIR/$ARCHIVE_NAME.sha256")
            .bufferedReader()
            .use { it.readText().trim().split(Regex("\\s+")).firstOrNull() }
            ?.takeIf { it.isNotBlank() }
    } catch (t: Throwable) {
        Log.w(TAG, "no sha256 sidecar for bundled android-side: ${t.message}")
        null
    }
}
