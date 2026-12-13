package com.example.data.network

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.data.repository.PiperRepository
import com.example.ui.PiperViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first

/**
 * Process-wide coordinator for the on-device Piper HTTP REST server and its backing
 * foreground [PiperServerService], allowing background clients to reach POST /api/tts
 * even when the UI Activity is backgrounded.
 */
object PiperServerHost {

    private val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var repository: PiperRepository? = null

    @Volatile
    private var httpServer: PiperHttpServer? = null

    private fun ensureServer(context: Context): PiperHttpServer {
        val existing = httpServer
        if (existing != null) return existing
        return synchronized(this) {
            httpServer ?: run {
                val appCtx = context.applicationContext
                val repo = repository ?: PiperRepository(appCtx).also { repository = it }
                PiperHttpServer(
                    scope = serverScope,
                    getInstalledVoices = { repo.getInstalledVoicesSnapshot() },
                    getActiveVoice = {
                        val installed = repo.getInstalledVoicesSnapshot()
                        val activeKey = repo.settings.first().activeVoiceKey
                        if (activeKey == PiperViewModel.DEVICE_TTS_VOICE_KEY) {
                            null
                        } else {
                            installed.firstOrNull { it.voiceKey == activeKey }
                                ?: installed.firstOrNull()
                        }
                    },
                    synthesizeHandler = { text, requestedVoiceKey, params ->
                        val currentSettings = repo.settings.first()
                        val installed = repo.getInstalledVoicesSnapshot()
                        val targetVoice = when {
                            !requestedVoiceKey.isNullOrBlank() -> {
                                installed.firstOrNull { it.voiceKey == requestedVoiceKey }
                                    ?: installed.firstOrNull { it.name.equals(requestedVoiceKey, ignoreCase = true) }
                            }
                            currentSettings.activeVoiceKey == PiperViewModel.DEVICE_TTS_VOICE_KEY -> null
                            else -> {
                                installed.firstOrNull { it.voiceKey == currentSettings.activeVoiceKey }
                                    ?: installed.firstOrNull()
                            }
                        }
                        repo.synthesizeApiWav(
                            text = text,
                            activeVoice = targetVoice,
                            params = params,
                            allowDeviceTtsFallback = currentSettings.useDeviceTtsFallback
                        )
                    }
                ).also { httpServer = it }
            }
        }
    }

    fun observeState(context: Context): StateFlow<LocalServerState> {
        return ensureServer(context).state
    }

    fun startForegroundServer(
        context: Context,
        port: Int? = null,
        bindAllInterfaces: Boolean? = null
    ) {
        val appCtx = context.applicationContext
        val server = ensureServer(appCtx)
        val current = server.state.value
        val targetPort = (port ?: current.port).coerceIn(1024, 65535)
        val targetLan = bindAllInterfaces ?: current.bindAllInterfaces

        val intent = Intent(appCtx, PiperServerService::class.java).apply {
            action = PiperServerService.ACTION_START
            putExtra(PiperServerService.EXTRA_PORT, targetPort)
            putExtra(PiperServerService.EXTRA_BIND_ALL, targetLan)
        }
        ContextCompat.startForegroundService(appCtx, intent)
    }

    fun stopForegroundServer(context: Context) {
        val appCtx = context.applicationContext
        httpServer?.stop()
        appCtx.stopService(Intent(appCtx, PiperServerService::class.java))
    }

    fun updateConfig(context: Context, port: Int, bindAllInterfaces: Boolean) {
        val appCtx = context.applicationContext
        val server = ensureServer(appCtx)
        val wasRunning = server.state.value.isRunning
        server.updateConfig(port, bindAllInterfaces)
        if (wasRunning) {
            val intent = Intent(appCtx, PiperServerService::class.java).apply {
                action = PiperServerService.ACTION_UPDATE_NOTIFICATION
            }
            runCatching { appCtx.startService(intent) }
        }
    }

    fun clearLogs(context: Context) {
        ensureServer(context).clearLogs()
    }

    internal fun startSocketInternal(context: Context, port: Int, bindAllInterfaces: Boolean) {
        val server = ensureServer(context)
        if (server.state.value.isRunning &&
            (server.state.value.port != port || server.state.value.bindAllInterfaces != bindAllInterfaces)
        ) {
            server.updateConfig(port, bindAllInterfaces)
        } else {
            server.start(port = port, bindAllInterfaces = bindAllInterfaces)
        }
    }

    internal fun stopSocketInternal() {
        httpServer?.stop()
    }

    internal fun currentState(context: Context): LocalServerState {
        return ensureServer(context).state.value
    }
}

class PiperServerService : Service() {

    companion object {
        const val CHANNEL_ID = "piper_rest_server_channel"
        const val NOTIFICATION_ID = 4102
        const val ACTION_START = "com.example.action.PIPER_SERVER_START"
        const val ACTION_STOP = "com.example.action.PIPER_SERVER_STOP"
        const val ACTION_UPDATE_NOTIFICATION = "com.example.action.PIPER_SERVER_UPDATE_NOTIF"
        const val EXTRA_PORT = "extra_port"
        const val EXTRA_BIND_ALL = "extra_bind_all"
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                PiperServerHost.stopSocketInternal()
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_UPDATE_NOTIFICATION -> {
                val state = PiperServerHost.currentState(this)
                if (state.isRunning) {
                    val notification = buildNotification(state.baseUrl)
                    val nm = getSystemService(NotificationManager::class.java)
                    nm?.notify(NOTIFICATION_ID, notification)
                }
                return START_STICKY
            }

            else -> {
                val current = PiperServerHost.currentState(this)
                val port = intent?.getIntExtra(EXTRA_PORT, current.port) ?: current.port
                val bindAll = intent?.getBooleanExtra(EXTRA_BIND_ALL, current.bindAllInterfaces)
                    ?: current.bindAllInterfaces

                val previewUrl = "http://${if (bindAll) current.localIpAddress else "127.0.0.1"}:$port"
                val notification = buildNotification(previewUrl)
                val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                } else {
                    0
                }
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
                PiperServerHost.startSocketInternal(this, port, bindAll)
                return START_STICKY
            }
        }
    }

    override fun onDestroy() {
        PiperServerHost.stopSocketInternal()
        super.onDestroy()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Piper REST API Server",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps the local Piper TTS HTTP server active in the background."
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(baseUrl: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, PiperServerService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Piper REST Server Active")
            .setContentText("POST $baseUrl/api/tts")
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openPending)
            .addAction(0, "Stop", stopPending)
            .build()
    }
}
