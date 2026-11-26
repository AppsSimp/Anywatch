package com.anywatch.core

import android.Manifest
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.anywatch.R
import com.anywatch.ui.MainActivity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class QueuedHandoff(
    val payload: HandoffPayload,
    val expiresAtMs: Long
)

class TtlQueueManager(
    private val context: Context,
    private val settings: AnywatchSettings
) {
    private val mutex = Mutex()
    private val queue = mutableListOf<QueuedHandoff>()
    private val keyguardManager = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
    private val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager

    init {
        ensureNotificationChannel()
    }

    fun isDeviceLocked(): Boolean = keyguardManager.isKeyguardLocked

    suspend fun enqueue(payload: HandoffPayload) {
        val ttlMs = payload.ttl_seconds.coerceAtLeast(1) * 1000L
        val expiresAt = System.currentTimeMillis() + ttlMs
        mutex.withLock {
            pruneExpiredLocked()
            queue.removeAll { it.payload.event_id == payload.event_id }
            queue.add(QueuedHandoff(payload = payload, expiresAtMs = expiresAt))
        }

        if (settings.wakeScreenOnLockedHandoff) {
            wakeScreenBriefly()
        }
        showUnlockNotification(payload)
    }

    suspend fun drainValidAndExecute(executor: suspend (HandoffPayload) -> Unit) {
        val validItems = mutex.withLock {
            pruneExpiredLocked()
            val items = queue.map { it.payload }
            queue.clear()
            items
        }
        notificationManager.cancel(TTL_NOTIFICATION_ID)
        for (item in validItems) {
            executor(item)
        }
    }

    suspend fun clear() {
        mutex.withLock {
            queue.clear()
        }
        notificationManager.cancel(TTL_NOTIFICATION_ID)
    }

    private fun pruneExpiredLocked() {
        val now = System.currentTimeMillis()
        queue.removeAll { it.expiresAtMs < now }
    }

    @Suppress("DEPRECATION")
    private fun wakeScreenBriefly() {
        runCatching {
            val flags = PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                PowerManager.ACQUIRE_CAUSES_WAKEUP or
                PowerManager.ON_AFTER_RELEASE
            val wakeLock = powerManager.newWakeLock(flags, "anywatch:ttl_wake")
            wakeLock.acquire(5000L)
        }
    }

    private fun showUnlockNotification(payload: HandoffPayload) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        val tapIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            0,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val titleText = context.getString(R.string.notification_ttl_unlock)
        val contentText = buildString {
            append(payload.sender_device.device_name)
            payload.payload.metadata.title?.takeIf { it.isNotBlank() }?.let {
                append(" • ")
                append(it)
            }
        }

        val notification = NotificationCompat.Builder(context, TTL_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(titleText)
            .setContentText(contentText)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setTimeoutAfter(payload.ttl_seconds * 1000L)
            .setContentIntent(pendingIntent)
            .build()

        notificationManager.notify(TTL_NOTIFICATION_ID, notification)
    }

    private fun ensureNotificationChannel() {
        val channel = NotificationChannel(
            TTL_CHANNEL_ID,
            context.getString(R.string.notification_channel_ttl),
            NotificationManager.IMPORTANCE_HIGH
        )
        notificationManager.createNotificationChannel(channel)
    }

    companion object {
        private const val TTL_CHANNEL_ID = "anywatch_ttl_queue"
        private const val TTL_NOTIFICATION_ID = 1002
    }
}
