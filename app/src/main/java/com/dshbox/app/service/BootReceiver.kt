package com.dshbox.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.dshbox.app.ui.theme.AppAutoStartState

/**
 * 开机完成接收器：manifest 静态注册后应用才会出现在系统「自启动」名单里
 * （RECEIVE_BOOT_COMPLETED 权限已在清单中声明）。
 *
 * 与 DshApp 的「应用自启」共用同一幂等状态机：先确保前台服务存活
 * （[SandboxService.start]，后台启动被系统拒绝时返回 false 并吞异常），
 * 再发 ACTION_START_ALL 静默拉起沙箱与 DSH；服务侧状态机自带防重入，
 * 重复意图不会造成二次启动。
 *
 * 只发意图、不等结果：不持唤醒锁、不做其它工作、不显示 toast。
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (!shouldStartOnBoot(intent.action, AppAutoStartState.autoStart)) return
        if (!SandboxService.start(context)) {
            Log.w(TAG, "Boot: foreground service start rejected; sandbox and DSH not started")
            return
        }
        runCatching {
            context.startService(
                Intent(context, SandboxService::class.java)
                    .setAction(SandboxService.ACTION_START_ALL)
                    .putExtra(SandboxService.EXTRA_SILENT, true),
            )
        }.onFailure { e ->
            Log.w(TAG, "Boot: failed to start sandbox and DSH: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    companion object {
        private const val TAG = "BootReceiver"
    }
}
