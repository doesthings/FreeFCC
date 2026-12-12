package com.freefcc.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * Foreground service that keeps the FCC region in place while DJI Fly runs.
 *
 * Every [KeepalivePolicy.TICK_MS] it reads the region back and, when the
 * radio reports CE or does not answer, re-sends the small radio-only hold
 * profile (fcc_keepalive.json: AU country code + force-FCC register). See
 * [KeepalivePolicy] for the exact rule. It never sends the RC stick-lock
 * command or flight-controller writes, which the v1.5.x keepalive did every
 * 2 s (that is what froze the zoom/right wheel on some controllers).
 *
 * The loop skips a tick when the DUML proxy cannot be reached at all, so a
 * dead link does not turn into a stream of failed socket connects. It holds
 * the shared [HardwareLock] silently: background ticks never disable the UI.
 *
 * The persistent flag is read on a sticky restart, so a system kill cannot
 * revive a keepalive the user turned off.
 */
class FccKeepaliveService : Service() {

    companion object {
        const val CHANNEL_ID = "fcc_keepalive"
        const val NOTIFICATION_ID = 9012
        const val ACTION_START = "com.freefcc.app.START_KEEPALIVE"
        private const val PREFS_NAME = "freefcc"
        private const val PREF_KEEPALIVE = "keepalive_running"
        private const val WAKE_TAG = "FreeFCC:keepalive"
        private const val WAKE_LOCK_TIMEOUT_MS = 60 * 1000L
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
            // stopService, not startForegroundService(ACTION_STOP): the latter
            // obliges the service to call startForeground() within seconds,
            // which the stop path never does, and Android 8+ then kills the
            // app with ForegroundServiceDidNotStartInTimeException.
            runCatching { context.stopService(Intent(context, FccKeepaliveService::class.java)) }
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
    private var cachedReadWindowMs: Int = 80
    private var cachedPort: Int = DumlTransport.PORT

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        runCatching {
            val profile = Profiles.load(this, "fcc_keepalive.json")
            cachedFrames = profile.frames
            cachedInterFrameDelay = profile.interFrameDelay
            cachedReadWindowMs = profile.readWindowMs
            cachedPort = profile.port
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Enter the foreground first, unconditionally: a service started with
        // startForegroundService() that stops without ever calling
        // startForeground() crashes the app on Android 8+.
        try {
            startForeground(NOTIFICATION_ID, createNotification())
        } catch (_: Exception) {
            setFlag(this, false)
            stopSelf()
            return START_NOT_STICKY
        }
        // A sticky restart (null intent) must respect the user's last choice.
        if ((intent?.action == null && !isRunningFlagSet(this)) || cachedFrames == null) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        acquireWakeLock()
        startKeepaliveLoop()
        return START_STICKY
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(PowerManager::class.java) ?: return
        val lock = wakeLock ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_TAG).apply {
            setReferenceCounted(false)
        }.also { wakeLock = it }
        // Not reference-counted, so re-acquiring just pushes the timeout out.
        runCatching { lock.acquire(WAKE_LOCK_TIMEOUT_MS) }
    }

    private fun startKeepaliveLoop() {
        keepaliveJob?.cancel()
        keepaliveJob = scope.launch {
            val frames = cachedFrames ?: return@launch
            var tick = 0L
            while (true) {
                delay(KeepalivePolicy.TICK_MS)
                // Renew the wake lock every tick: it is acquired with a timeout
                // so a crashed service cannot hold it forever, which also means
                // a single acquire would silently expire mid-flight.
                acquireWakeLock()
                // Skip when nothing is listening: a link that is down produces
                // no useful writes, only failed connects.
                if (!transport.isReachable(transport.getDetectedPort().takeIf { it > 0 } ?: DumlTransport.PORT)) {
                    if (!transport.connect()) continue
                }
                // The region read is a query on its own connection, so it needs
                // no lock; only the write is serialized with user actions, which
                // keeps the lock held for ~100 ms instead of a whole tick.
                val action = try {
                    KeepalivePolicy.decide(transport.readRegion(readWindowMs = 400), tick)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    KeepalivePolicy.decide(null, tick)
                }
                tick++
                if (action != KeepalivePolicy.Action.RESEND) continue
                val lockToken = HardwareLock.tryBeginWithinToken(1_000, silent = true) ?: continue
                try {
                    // Stopped while waiting for the lock (e.g. Restore CE)? Then
                    // do not write FCC frames after the user asked for CE.
                    ensureActive()
                    if (!isRunningFlagSet(this@FccKeepaliveService)) continue
                    transport.sendFrames(
                        frames = frames,
                        rounds = 1,
                        interFrameDelayMs = cachedInterFrameDelay,
                        readWindowMs = cachedReadWindowMs,
                        port = cachedPort
                    )
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // A failed tick is retried on the next one; logging every
                    // tick would flood the activity log instead of helping.
                } finally {
                    HardwareLock.end(lockToken)
                }
            }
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
