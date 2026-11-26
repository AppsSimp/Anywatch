package com.anywatch.services

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.util.Log

data class ActiveMediaInfo(
    val packageName: String,
    val positionMs: Long,
    val title: String?,
    val artist: String?,
    val isPlaying: Boolean
)

class MediaListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        Log.i(TAG, "MediaListenerService connected")
    }

    override fun onListenerDisconnected() {
        if (instance === this) {
            instance = null
        }
        super.onListenerDisconnected()
    }

    companion object {
        private const val TAG = "MediaListenerService"

        @Volatile
        private var instance: MediaListenerService? = null

        fun isPermissionGranted(context: Context): Boolean {
            val flat = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ) ?: return false
            val componentName = ComponentName(context, MediaListenerService::class.java)
            return flat.split(":").any {
                ComponentName.unflattenFromString(it) == componentName
            }
        }

        fun getActiveMediaInfo(context: Context): ActiveMediaInfo? {
            val controllers = getControllers(context)
            val chosen = selectPrimaryController(controllers) ?: return null
            val state = chosen.playbackState
            val meta = chosen.metadata

            return ActiveMediaInfo(
                packageName = chosen.packageName,
                positionMs = (state?.position ?: 0L).coerceAtLeast(0L),
                title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE),
                artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST),
                isPlaying = state?.state == PlaybackState.STATE_PLAYING
            )
        }

        fun pauseActiveMedia(context: Context): Boolean {
            val controllers = getControllers(context)
            val chosen = selectPrimaryController(controllers) ?: return false
            return runCatching {
                chosen.transportControls.pause()
                true
            }.getOrElse {
                Log.w(TAG, "Failed to pause ${chosen.packageName}: ${it.message}")
                false
            }
        }

        private fun getControllers(context: Context): List<MediaController> {
            return runCatching {
                val manager = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
                    ?: return emptyList()
                val component = ComponentName(context, MediaListenerService::class.java)
                manager.getActiveSessions(component)
            }.getOrElse {
                emptyList()
            }
        }

        private fun selectPrimaryController(controllers: List<MediaController>): MediaController? {
            if (controllers.isEmpty()) return null
            return controllers.firstOrNull {
                it.playbackState?.state == PlaybackState.STATE_PLAYING
            } ?: controllers.firstOrNull {
                it.playbackState?.state == PlaybackState.STATE_PAUSED ||
                    it.playbackState?.state == PlaybackState.STATE_BUFFERING
            } ?: controllers.firstOrNull()
        }
    }
}
