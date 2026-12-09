package com.freefcc.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Foreground service that keeps the FCC region in place while DJI Fly runs.
 *
 * Every [INTERVAL_MS] it re-writes the short region switch. That set is five
 * frames that only touch the radio's region descriptor, so the loop is cheap
 * and has no flight-controller side effects.
 *
 * The loop skips a tick when the radio cannot be reached at all, so a dead
 * link does not turn into a stream of failed socket connects. It holds the
 * shared [HardwareLock] silently: background ticks must never disable the UI.
 *
 * The persistent flag is read on a sticky restart, so a system kill cannot
 * revive a keepalive the user turned off.
 */
class FccKeepaliveService : Service() {

    companion object {
        const val CHANNEL_ID = "fcc_keepalive"
        const val NOTIFICATION_ID = 9012
        const val ACTION_START = "com.freefcc.app.START_KEEPALIVE"
        const val ACTION_STOP = "com.freefcc.app.STOP_KEEPALIVE"
        private const val INTERVAL_MS = 2000L
        private const val PREFS_NAME = "freefcc"
        private const val PREF_KEEPALIVE = "keepalive_running"
        private const val WAKE_TAG = "FreeFCC:keepalive"
        private const val WAKE_LOCK_TIMEOUT_MS = 10 * 60 * 1000L
        fun start(context: Context) {
            setFlag(context, true)
            val intent = Intent(context, FccKeepaliveService::class.java).apply { action = ACTION_START }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Exception) {
                setFlag(context, false)
            }
        }

        fun stop(context: Context) {
            setFlag(context, false)
            val intent = Intent(context, FccKeepaliveService::class.java).apply { action = ACTION_STOP }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        /** Returns whether the service should be running, based on the persistent flag. */
        fun isRunningFlagSet(context: Context): Boolean =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(PREF_KEEPALIVE, false)

        private fun setFlag(context: Context, running: Boolean) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean(PREF_KEEPALIVE, running).apply()
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var keepaliveJob: Job? = null
    private val transport = DumlTransport()
    private var wakeLock: PowerManager.WakeLock? = null

    /** Cached at onCreate — loading JSON + building frames on every tick is wasteful. */
    private var cachedFrames: List<ByteArray>? = null
    private var cachedInterFrameDelay: Long = 30
    private var cachedInterRoundDelay: Long = 200
    private var cachedReadWindowMs: Int = 80
    private var cachedPort: Int = DumlTransport.PORT
    private var device: String = ""

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        device = try { Build.DEVICE } catch (_: Exception) { "" }
        runCatching {
            val profile = Profiles.load(this, "fcc.json")
            cachedFrames = profile.frames
            cachedInterFrameDelay = profile.interFrameDelay
            cachedInterRoundDelay = profile.interRoundDelay
            cachedReadWindowMs = profile.readWindowMs
            cachedPort = profile.port
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                keepaliveJob?.cancel()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                if (intent?.action == null && !isRunningFlagSet(this)) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (cachedFrames == null) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                startForeground(NOTIFICATION_ID, createNotification())
                acquireWakeLock()
                startKeepaliveLoop()
            }
        }
        return START_STICKY
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java) ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_TAG).apply {
            setReferenceCounted(false)
            acquire(WAKE_LOCK_TIMEOUT_MS)
        }
    }

    private fun startKeepaliveLoop() {
        keepaliveJob?.cancel()
        keepaliveJob = scope.launch {
            val frames = cachedFrames ?: return@launch
            val applier = RegionApplier(transport, device)
            while (true) {
                delay(INTERVAL_MS)
                // Skip when nothing is listening: a link that is down produces
                // no useful writes, only failed connects.
                if (!transport.isReachable() && !isWlmReachable()) continue
                val lockToken = HardwareLock.tryBeginWithinToken(500, silent = true) ?: continue
                try {
                    applier.apply(
                        Profiles.Profile(
                            sender = 130,
                            cmdType = 32,
                            rounds = 1,
                            interFrameDelay = cachedInterFrameDelay,
                            interRoundDelay = cachedInterRoundDelay,
                            readWindowMs = cachedReadWindowMs,
                            needsResponse = false,
                            port = cachedPort,
                            frames = frames
                        ),
                        Region.FCC,
                        verify = false
                    )
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // A failed tick is retried on the next one; logging every
                    // 2 s would flood the activity log instead of helping.
                } finally {
                    HardwareLock.end(lockToken)
                }
            }
        }
    }

    /** True when the wireless-link datagram endpoint can be connected to. */
    private fun isWlmReachable(): Boolean {
        var socket: LocalSocket? = null
        return try {
            socket = LocalSocket(LocalSocket.SOCKET_DGRAM)
            socket.connect(LocalSocketAddress("/duss/mb/0x205", LocalSocketAddress.Namespace.ABSTRACT))
            true
        } catch (_: Exception) {
            false
        } finally {
            try { socket?.close() } catch (_: Exception) {}
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "FCC keepalive",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps the FCC region applied in the background"
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    private fun createNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle("FreeFCC")
            .setContentText("Keeping the FCC region applied")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setOngoing(true)
            .setContentIntent(pendingIntent)
            .build()
    }

    override fun onDestroy() {
        keepaliveJob?.cancel()
        scope.cancel()
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
        wakeLock = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
