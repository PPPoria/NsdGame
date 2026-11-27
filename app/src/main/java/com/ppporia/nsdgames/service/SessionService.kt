package com.ppporia.nsdgames.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.ppporia.nsdgames.App
import com.ppporia.nsdgames.R

/**
 * 前台服务：**只要有一条链路活着，就别让系统冻住/收走这个进程**。
 *
 * ## 为什么需要它
 *
 * 链路靠心跳发现断线：每 10 秒 ping、25 秒没动静就断开那条连接（`TcpLink`）。
 * 但应用退到后台后，Android 会冻结进程（Doze / App Standby / 各家省电策略）——
 * 一冻结，心跳协程跑不动，**对面** 25 秒后就判定你掉线，切回前台时看到的自然是"连接断了"。
 * 前台服务让进程在后台保持可运行，心跳照发，连接就活着。
 *
 * ## 它自己不碰网络
 *
 * 链路始终在 `App.session` 上（那是唯一的真相），这个服务只做一件事：**稳住进程**。
 * 所以它没有状态、没有协程、不订阅任何东西——通知里那句房间名也是现读的。
 *
 * ## 生命周期
 *
 * 由首页开关（那里本来就有"首页可见 = 没有连接"这条约定）：
 * 连上房间时 [start]，回到首页时 [stop]。`START_NOT_STICKY`：进程被杀了不要自愈，
 * 免得复活一个没有会话的空服务。
 */
class SessionService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 失败要看得见：类型/权限不对会抛 SecurityException，吞掉就变成"服务没跑但没人知道"
        val started = runCatching {
            startForeground(
                NOTIFICATION_ID,
                buildNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        }
        if (started.isSuccess) {
            Log.i(TAG, "前台服务已启动（房间/对局期间稳住进程）")
        } else {
            Log.w(TAG, "前台服务启动失败", started.exceptionOrNull())
        }
        return START_NOT_STICKY
    }

    private fun buildNotification(): Notification {
        ensureChannel()
        // 点通知 = 回到当前那个页面（不要指向首页：首页 onStart 会 `session.leave()`，等于把房间解散了）
        val launcher = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val open = launcher?.let {
            PendingIntent.getActivity(
                this,
                0,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        val roomName = App.session.connection?.lobby?.state?.value?.snapshot?.roomName.orEmpty()
        val text = if (roomName.isEmpty()) {
            getString(R.string.session_service_text)
        } else {
            getString(R.string.session_service_text_room, roomName)
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_session)
            .setContentTitle(getString(R.string.session_service_title))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return

        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.session_service_channel),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.session_service_channel_desc)
                setShowBadge(false)
            },
        )
    }

    companion object {

        private const val TAG = "SessionService"
        private const val CHANNEL_ID = "session"
        private const val NOTIFICATION_ID = 1001

        /** 进房间/进对局页时调，**幂等**：已经在跑就只是再下发一次。任意线程安全。 */
        fun start(context: Context) {
            val failure = runCatching {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, SessionService::class.java),
                )
            }.exceptionOrNull()
            if (failure != null) Log.w(TAG, "startForegroundService 失败", failure)
        }

        /** 回到首页（链路已经/即将收摊）之后调。 */
        fun stop(context: Context) {
            Log.i(TAG, "前台服务停止")
            runCatching { context.stopService(Intent(context, SessionService::class.java)) }
        }
    }
}
