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
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.data.repository.PiperRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first

/**
 * Application-scoped holder for the local Piper HTTP REST server so it survives Activity
 * backgrounding/recreation when companion apps (Seven, Mamma) call http://127.0.0.1:5000.
 */
object PiperServerHost {

    @Volatile
    private var serverInstance: PiperHttpServer? = null

    @Volatile
    private var repositoryInstance: PiperRepository? = null

    private val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun getOrCreateServer(context: Context): PiperHttpServer {
        return serverInstance ?: synchronized(this) {
            serverInstance ?: run {
                val appContext = context.applicationContext
                val repo = repositoryInstance ?: PiperRepository(appContext).also {
                    repositoryInstance = it
                }
                PiperHttpServer(
                    scope = serverScope,
                    getInstalledVoices = { repo.getInstalledVoicesSnapshot() },
                    getActiveVoice = {
                        val installed = repo.getInstalledVoicesSnapshot()
                        val activeKey = repo.settings.first().activeVoiceKey
                        installed.firstOrNull { it.voiceKey == activeKey } ?: installed.firstOrNull()
                    },
                    synthesizeHandler = { text, requestedVoiceKey, params ->
                        val currentSettings = repo.settings.first()
                        val installed = repo.getInstalledVoicesSnapshot()
                        val targetVoice = if (!requestedVoiceKey.isNullOrBlank()) {
                            installed.firstOrNull { it.voiceKey.equals(requestedVoiceKey, ignoreCase = true) }
                                ?: installed.firstOrNull { it.name.equals(requestedVoiceKey, ignoreCase = true) }
                                ?: installed.firstOrNull { it.voiceKey.contains(requestedVoiceKey, ignoreCase = true) }
                        } else {
                            installed.firstOrNull { it.voiceKey == currentSettings.activeVoiceKey }
                                ?: installed.firstOrNull()
                        }
                        repo.synthesizeApiWav(
                            text = text,
                            activeVoice = targetVoice,
                            params = params,
                            allowDeviceTtsFallback = currentSettings.useDeviceTtsFallback
                        )
                    }
                ).also { serverInstance = it }
            }
        }
    }

    fun observeState(context: Context): StateFlow<LocalServerState> =
        getOrCreateServer(context).state

    fun startForegroundServer(context: Context, port: Int? = null, bindAllInterfaces: Boolean? = null) {
        val server = getOrCreateServer(context)
        val current = server.state.value
        val targetPort = (port ?: current.port).coerceIn(1024, 65535)
        val targetBindAll = bindAllInterfaces ?: current.bindAllInterfaces
        val intent = Intent(context.applicationContext, PiperServerService::class.java).apply {
            action = PiperServerService.ACTION_START
            putExtra(PiperServerService.EXTRA_PORT, targetPort)
            putExtra(PiperServerService.EXTRA_BIND_ALL, targetBindAll)
        }
        ContextCompat.startForegroundService(context.applicationContext, intent)
    }

    fun stopForegroundServer(context: Context) {
        serverInstance?.stop()
        val intent = Intent(context.applicationContext, PiperServerService::class.java).apply {
            action = PiperServerService.ACTION_STOP
        }
        runCatching { context.applicationContext.startService(intent) }
    }

    fun updateConfig(context: Context, port: Int, bindAllInterfaces: Boolean) {
        val server = getOrCreateServer(context)
        val wasRunning = server.state.value.isRunning
        if (wasRunning) {
            server.updateConfig(port, bindAllInterfaces)
            // Refresh foreground notification with updated bind address/port
            startForegroundServer(context, port, bindAllInterfaces)
        } else {
            server.updateConfig(port, bindAllInterfaces)
        }
    }

    fun clearLogs(context: Context) {
        getOrCreateServer(context).clearLogs()
    }
}

/**
 * Non-exported Foreground Service (`dataSync`, `START_NOT_STICKY`) that keeps the local
 * Piper HTTP server alive in the background while Seven or Mamma send POST /api/tts requests.
 */
class PiperServerService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            PiperServerHost.getOrCreateServer(this).stop()
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }

        val server = PiperServerHost.getOrCreateServer(this)
        val current = server.state.value
        val port = intent?.getIntExtra(EXTRA_PORT, current.port)?.coerceIn(1024, 65535) ?: current.port
        val bindAll = intent?.getBooleanExtra(EXTRA_BIND_ALL, current.bindAllInterfaces) ?: current.bindAllInterfaces

        ensureNotificationChannel()
        val endpoint = "http://${if (bindAll) current.localIpAddress else "127.0.0.1"}:$port"
        val notification = buildNotification(endpoint)

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIF_ID, notification)
            }
        } catch (_: Exception) {
            server.stop()
            stopSelf()
            return START_NOT_STICKY
        }

        if (!server.state.value.isRunning) {
            server.start(port = port, bindAllInterfaces = bindAll)
        } else if (server.state.value.port != port || server.state.value.bindAllInterfaces != bindAll) {
            server.updateConfig(port = port, bindAllInterfaces = bindAll)
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        PiperServerHost.getOrCreateServer(this).stop()
        super.onDestroy()
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Piper TTS Local Server",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps the local Piper TTS HTTP server active for companion apps (Seven & Mamma)."
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(endpoint: String): Notification {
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
            .setContentTitle("Piper TTS Server Running")
            .setContentText("Listening on $endpoint for Seven & Mamma")
            .setOngoing(true)
            .setContentIntent(openPending)
            .addAction(0, "Stop Server", stopPending)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "piper_tts_local_server"
        const val NOTIF_ID = 5001
        const val ACTION_START = "com.example.piper.action.START_SERVER"
        const val ACTION_STOP = "com.example.piper.action.STOP_SERVER"
        const val EXTRA_PORT = "extra_port"
        const val EXTRA_BIND_ALL = "extra_bind_all"
    }
}
