package com.dshbox.app.signals

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.dshbox.app.MainActivity
import com.dshbox.app.R
import com.dshbox.app.remote.DshConversationStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 会话信号消费器：把 [DshConversationStore] 的会话边界信号分发为通知与震动。
 *
 * 事件源已从“插件写 JSONL + 文件轮询”换成 DSH 自己的 Remote `session/follow`：
 * 本对象只做**执行**（通知/震动/去重），不再解析任何文件，也不再与 pilot 有任何关系。
 *
 * 分发：
 * - Ongoing：turn 进行中的低优先静音通知，正文随流式回复刷新（store 已节流）；
 * - Completed：turn/end + completed 时发完成通知（正文截到 600 字）并按开关震动；
 * - Idle：取消 ongoing。
 */
object SignalNotifyService {
    private const val TAG = "SignalNotifyService"

    private const val CHANNEL_ID = "dsh_signals"
    private const val NOTIFICATION_ID = 0xD5B000 + 2
    private const val VIBRATE_MS = 200L

    /** 通知正文上限：比旧版 200 字长，可读性更好；完整正文留给悬浮球面板。 */
    private const val NOTIFICATION_PREVIEW_MAX = 600

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var pollJob: Job? = null

    @Volatile
    private var appContext: Context? = null

    /** DSH 进入 READY：开始消费 store 的边界信号（重复调用幂等）。 */
    fun start(context: Context, store: DshConversationStore) {
        if (pollJob?.isActive == true) return
        val app = context.applicationContext
        ensureChannel(app)
        appContext = app
        pollJob = scope.launch {
            store.signals.collect { signal ->
                when (signal) {
                    is DshConversationStore.Signal.Ongoing -> {
                        if (AppSignalPrefs.conversationNotify) {
                            showOngoing(app, signal.preview)
                        }
                    }

                    is DshConversationStore.Signal.Completed -> {
                        cancelOngoing(app)
                        if (AppSignalPrefs.conversationNotify) showDone(app, signal.preview)
                        if (AppSignalPrefs.taskVibrate) vibrate(app)
                    }

                    DshConversationStore.Signal.Idle -> cancelOngoing(app)
                }
            }
        }
    }

    /** DSH 离开 READY：停止消费并清掉 ongoing（完成通知保留供回看）。 */
    fun stop() {
        pollJob?.cancel()
        pollJob = null
        appContext?.let { cancelOngoing(it) }
        appContext = null
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.signal_channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ),
            )
        }
    }

    private fun showOngoing(context: Context, preview: String?) {
        val text = notificationPreview(preview)
        val notification = baseBuilder(context)
            .setContentTitle(context.getString(R.string.signal_channel_name))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setSilent(true)
            .build()
        notifySafely(context, notification)
    }

    private fun showDone(context: Context, preview: String?) {
        val text = notificationPreview(preview)
        val notification = baseBuilder(context)
            .setContentTitle(context.getString(R.string.signal_done_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        notifySafely(context, notification)
    }

    private fun notificationPreview(text: String?): String =
        text?.take(NOTIFICATION_PREVIEW_MAX).orEmpty()

    private fun baseBuilder(context: Context): NotificationCompat.Builder =
        NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentIntent(mainContentIntent(context))
            .setSmallIcon(R.drawable.ic_notification)
            .setAutoCancel(true)

    private fun notifySafely(context: Context, notification: Notification) {
        try {
            if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        } catch (e: SecurityException) {
            Log.w(TAG, "notify threw SecurityException: ${e.message}")
        }
    }

    private fun cancelOngoing(context: Context) {
        try {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
        } catch (e: SecurityException) {
            Log.w(TAG, "cancel threw SecurityException: ${e.message}")
        }
    }

    private fun mainContentIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        0,
        Intent(context, MainActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP,
        ),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /** 任务完成 200ms 短震；通知用途标签保证静音模式不被厂商策略折成 0ms。 */
    private fun vibrate(context: Context) {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                manager?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return
            if (!vibrator.hasVibrator()) return
            val effect = VibrationEffect.createOneShot(VIBRATE_MS, VibrationEffect.DEFAULT_AMPLITUDE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                vibrator.vibrate(
                    effect,
                    VibrationAttributes.createForUsage(VibrationAttributes.USAGE_NOTIFICATION),
                )
            } else {
                vibrator.vibrate(
                    effect,
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build(),
                )
            }
        } catch (t: Throwable) {
            Log.w(TAG, "vibrate failed: ${t.message}")
        }
    }
}
