package io.github.roostqq.mobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import java.io.Closeable

class BotService : Service() {
    private val app get() = application as RoostApp
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private val networks by lazy { getSystemService(ConnectivityManager::class.java) }
    private var calls: Calls? = null
    private var gateway: Gateway? = null
    private var pump: ReplyPump? = null
    private var listener: ConnectivityManager.NetworkCallback? = null
    private var wakeEvents: BroadcastReceiver? = null
    private var generation = 0
    private var active = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            finishBot()
            return START_NOT_STICKY
        }
        if (intent?.action == RETRY) {
            // An old notification must never start a stopped or taken-over bot.
            if (!active) {
                stopSelf(startId)
                return START_NOT_STICKY
            }
            if (app.link.canRetryNow) retryNow()
            return START_STICKY
        }
        // A sticky restart or delayed start intent must not undo a stop / QQ takeover.
        if (!app.recovery.requested) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (active) return START_STICKY
        active = true
        app.service = this
        val run = ++generation
        try {
            notifications.createNotificationChannel(NotificationChannel(
                CHANNEL, getString(R.string.bot_channel), NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.bot_channel_desc)
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            })
            val initial = Link(Phase.STARTING, "正在连接 QQ…")
            val notification = notification(initial)
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else startForeground(ID, notification)
            app.status(initial)
        } catch (_: Exception) {
            // Some systems allow the restart request but deny foreground promotion.
            // In that case keep the previous request for the next visible activity.
            finishBot("系统不允许在后台运行，请检查通知和应用后台权限。", retryVisible = !app.foreground)
            return START_NOT_STICKY
        }
        app.afterLoad {
            if (active && run == generation) {
                val config = app.config
                if (config == null || app.readError) finishBot("请先完成机器人配置。")
                else if (!app.recovery.canConnect(config.account.appId)) finishBot()
                else connect(config, run)
            }
        }
        // Android may recreate this service after memory pressure. An explicit stop always uses stopSelf.
        return START_STICKY
    }

    private fun connect(config: Config, run: Int) {
        val http = app.newCalls()
        calls = http
        val qq = QqApi(config.account, http, SystemClock::elapsedRealtime)
        val writer = ModelApi(config.model, http)
        fun post(work: () -> Unit) {
            app.main.post { if (active && run == generation) work() }
        }
        val queue = ReplyPump(config, qq, writer, app.ledger,
            storageFailure = { post { finishBot("无法安全保存收信记录，请检查本机存储后再启动。") } },
            wake = ::holdForReply, plugins = app.plugins, linked = app.linked,
            currentConfig = { app.config ?: config })
        queue.overload = { post { app.status(app.link.copy(detail = "消息过多，部分消息已跳过。")) } }
        pump = queue
        val connection = Gateway(qq, app.sockets(http), config.rules,
            state = { link ->
                post {
                    if (link.phase == Phase.ERROR) finishBot(link.detail, link.takenOver)
                    else {
                        if (link.phase == Phase.ONLINE) app.recovery.confirmed(config.account.appId)
                        app.status(link)
                        runCatching { notifications.notify(ID, notification(link)) }
                    }
                }
            },
            inbound = queue::receive, clock = SystemClock::elapsedRealtime,
            pulse = { post { app.pulse() } })
        gateway = connection
        var network = networks.activeNetwork
        fun online(net: Network?): Boolean = net != null &&
            networks.getNetworkCapabilities(net)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(next: Network) {
                val changed = network != null && network != next
                network = next
                connection.networkChanged(online(next), changed)
            }
            override fun onLost(old: Network) {
                if (network == old) {
                    network = null
                    connection.networkChanged(false)
                }
            }
            override fun onCapabilitiesChanged(next: Network, caps: NetworkCapabilities) {
                if (next == network) connection.networkChanged(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
            }
            override fun onBlockedStatusChanged(next: Network, blocked: Boolean) {
                if (next == network && !blocked) connection.probeAfterWake()
            }
        }
        connection.start(online(network))
        runCatching {
            networks.registerDefaultNetworkCallback(callback, app.main)
            listener = callback
        }.onFailure {
            // Polling/reconnect remains available even if a vendor disallows the callback.
            connection.networkChanged(true)
        }
        val awake = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (active && run == generation && !getSystemService(PowerManager::class.java).isDeviceIdleMode)
                    connection.probeAfterWake()
            }
        }
        val actions = IntentFilter(Intent.ACTION_SCREEN_ON).apply {
            addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(awake, actions, RECEIVER_NOT_EXPORTED)
            else registerReceiver(awake, actions)
            wakeEvents = awake
        }
    }

    /** CPU only while handling an actual reply. Never hold a permanent wake lock. */
    private fun holdForReply(): Closeable {
        val lock = runCatching {
            getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Roost:Reply").apply {
                    setReferenceCounted(false)
                    acquire(110_000L)
                }
        }.getOrNull()
        return Closeable { runCatching { if (lock?.isHeld == true) lock.release() } }
    }

    private fun notification(link: Link): Notification {
        val immutable = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val show = PendingIntent.getActivity(this, 11, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), immutable)
        val stop = PendingIntent.getService(this, 12, Intent(this, BotService::class.java).setAction(STOP), immutable)
        val status = when (link.phase) {
            Phase.ONLINE -> when {
                app.config?.rules?.groupAt == false -> "正在接收 QQ 私聊"
                app.config?.rules?.privateChat == false -> "正在接收 QQ 群 @"
                else -> "正在接收 QQ 私聊和群 @"
            }
            Phase.RETRYING -> link.detail
            else -> "正在连接 QQ 官方网关"
        }
        return Notification.Builder(this, CHANNEL)
            .setContentTitle("Roost · " + link.title)
            .setContentText(status)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(0xff17664f.toInt())
            .setContentIntent(show)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setCategory(Notification.CATEGORY_SERVICE)
            .apply {
                // System UI counts down without waking the service every second.
                link.retryRemaining(SystemClock.elapsedRealtime())?.takeIf { it > 0 }?.let { remaining ->
                    setWhen(System.currentTimeMillis() + remaining)
                    setShowWhen(true)
                    setUsesChronometer(true)
                    setChronometerCountDown(true)
                }
                if (link.canRetryNow) {
                    val retry = PendingIntent.getService(this@BotService, 13,
                        Intent(this@BotService, BotService::class.java).setAction(RETRY), immutable)
                    addAction(Notification.Action.Builder(null, "立即重连", retry).build())
                }
            }
            .addAction(Notification.Action.Builder(null, "停止回复", stop).build())
            .apply {
                if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            }.build()
    }

    internal fun retryNow() { if (active) gateway?.retryNow() }

    internal fun finishBot(failure: String? = null, takenOver: Boolean = false, retryVisible: Boolean = false) {
        if (retryVisible) app.recovery.interrupted() else app.endConnection(takenOver)
        release()
        app.status(if (failure == null) Link() else Link(Phase.ERROR, failure, takenOver = takenOver))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun release() {
        if (!active) return
        ++generation
        active = false
        listener?.let { runCatching { networks.unregisterNetworkCallback(it) } }
        listener = null
        wakeEvents?.let { runCatching { unregisterReceiver(it) } }
        wakeEvents = null
        gateway?.close()
        pump?.close()
        calls?.close()
        gateway = null
        pump = null
        calls = null
        if (app.service === this) app.service = null
        app.interruptPending()
    }

    override fun onDestroy() {
        if (active) {
            app.recovery.interrupted()
            release()
            app.status(Link(Phase.STOPPED, "后台服务已结束。"))
        }
        super.onDestroy()
    }

    companion object {
        const val START = "io.github.roostqq.mobile.START"
        private const val RETRY = "io.github.roostqq.mobile.RETRY"
        private const val STOP = "io.github.roostqq.mobile.STOP"
        private const val CHANNEL = "roost_runtime"
        private const val ID = 101
    }
}

class BotUpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as RoostApp
        when (intent.action) {
            Intent.ACTION_MY_PACKAGE_REPLACED -> app.packageReplaced()
            Intent.ACTION_BOOT_COMPLETED -> app.bootCompleted()
        }
    }
}
