package com.trainalarm.app.tracking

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
import androidx.core.app.ServiceCompat
import com.trainalarm.app.AppEnvironment
import com.trainalarm.app.BackgroundHost
import com.trainalarm.app.MainActivity
import com.trainalarm.app.R

/**
 * Foreground service (type location) that keeps the process alive while a journey is tracked. `SessionModel`
 * starts and stops it through [ServiceBackgroundHost]. After a kill the system may restart it with a null
 * intent (START_STICKY); whether that works on a device is unconfirmed, so it is best-effort: it asks the
 * environment to resume the saved journey and stops itself if nothing resumed.
 */
class TrackingService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_IM_OFF) {
            try {
                AppEnvironment.get(applicationContext, null).imOff()
            } catch (e: Exception) {
                Log.w(TAG, "could not end the journey from the notification", e)
            }
            stopSelf()
            return START_NOT_STICKY
        }
        val text = intent?.getStringExtra(EXTRA_TEXT) ?: TrackingNotifications.RESTART_TEXT
        try {
            ServiceCompat.startForeground(this, TrackingNotifications.NOTIFICATION_ID, TrackingNotifications.build(this, text),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } catch (e: Exception) {
            // e.g. SecurityException or ForegroundServiceStartNotAllowedException: the exact alarm still fires.
            Log.w(TAG, "could not go foreground; stopping", e)
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent == null) {
            try {
                AppEnvironment.get(applicationContext, null).resumeJourneyIfReal { resumed -> if (!resumed) stopSelf() }
            } catch (e: Exception) {
                Log.w(TAG, "restart could not resume the journey", e)
                stopSelf()
            }
        }
        return START_STICKY
    }

    companion object {
        private const val TAG = "TrackingService"
        const val ACTION_IM_OFF = "com.trainalarm.app.tracking.IM_OFF"
        const val EXTRA_TEXT = "text"
    }
}

object TrackingNotifications {
    const val CHANNEL_ID = "tracking"
    const val NOTIFICATION_ID = 1002
    const val RESTART_TEXT = "TrainAlarm is tracking your journey"

    fun build(context: Context, text: String): Notification {
        ensureChannel(context)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), flags)
        val imOff = PendingIntent.getService(context, 1,
            Intent(context, TrackingService::class.java).setAction(TrackingService.ACTION_IM_OFF), flags)
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_directions)
            .setContentTitle(text)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, context.getString(R.string.tracking_im_off), imOff)
            .build()
    }

    private fun ensureChannel(context: Context) {
        val channel = NotificationChannel(CHANNEL_ID, context.getString(R.string.tracking_channel_name), NotificationManager.IMPORTANCE_LOW)
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }
}

/** The real [BackgroundHost]. Android 12+ can refuse to start a foreground service from the background, so every call is guarded. */
class ServiceBackgroundHost(private val context: Context) : BackgroundHost {
    override fun start(text: String) = send(text)
    override fun update(text: String) = send(text)

    private fun send(text: String) {
        try {
            context.startForegroundService(Intent(context, TrackingService::class.java).putExtra(TrackingService.EXTRA_TEXT, text))
        } catch (e: Exception) {
            Log.w("TrackingService", "could not start the tracking service", e)
        }
    }

    override fun stop() {
        try {
            context.stopService(Intent(context, TrackingService::class.java))
        } catch (e: Exception) {
            Log.w("TrackingService", "could not stop the tracking service", e)
        }
    }
}
