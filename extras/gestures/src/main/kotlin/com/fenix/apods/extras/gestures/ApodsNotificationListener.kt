package com.fenix.apods.extras.gestures

import android.app.Activity
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.net.toUri
import com.fenix.apods.engine.ApodsEngine
import com.fenix.apods.engine.MediaSessionInspector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** Testable bridge allowing [GesturesCoordinator] to act on actionable notifications via head gestures. */
interface NotificationGestureBridge {
    fun onHeadGesture(gesture: HeadGesture): Boolean
}

/**
 * Notification listener powering:
 * 1. [MediaSessionInspector] registration on [ApodsEngine] (`PLAYING` package lookup for Task 10 handoff).
 * 2. Head-gesture notification control (`NOD_YES` executes primary safe action; `SHAKE_NO` dismisses).
 * 3. Live [isListenerConnected] status for UI & ColorOS Restricted Settings onboarding.
 */
class ApodsNotificationListener : NotificationListenerService() {

    private data class TrackedNotification(
        val key: String,
        val packageName: String,
        val positiveAction: PendingIntent?,
        val negativeAction: PendingIntent?,
        val contentIntent: PendingIntent?,
        val isClearable: Boolean,
        val postedAtEpochMs: Long
    )

    private val tracked = ConcurrentHashMap<String, TrackedNotification>()

    override fun onCreate() {
        super.onCreate()
        registerMediaInspectorSafely(applicationContext)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        activeInstance = this
        _isListenerConnected.value = true
        registerMediaInspectorSafely(applicationContext)
        refreshActiveNotifications()
    }

    override fun onListenerDisconnected() {
        tracked.clear()
        if (activeInstance === this) {
            activeInstance = null
            _isListenerConnected.value = false
        }
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        tracked.clear()
        if (activeInstance === this) {
            activeInstance = null
            _isListenerConnected.value = false
        }
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        trackIfActionable(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val key = sbn?.key ?: return
        tracked.remove(key)
    }

    private fun refreshActiveNotifications() {
        tracked.clear()
        val current = runCatching { activeNotifications }.getOrNull() ?: return
        for (sbn in current) {
            trackIfActionable(sbn)
        }
    }

    private fun trackIfActionable(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        val notification = sbn.notification ?: return
        val flags = notification.flags
        if ((flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if ((flags and Notification.FLAG_ONGOING_EVENT) != 0 && !sbn.isClearable) return

        val actions = notification.actions.orEmpty()
        val nonRemoteActions = actions.filter { action ->
            action.actionIntent != null && action.remoteInputs.isNullOrEmpty()
        }

        val category = notification.category
        val isPriorityCategory = category == Notification.CATEGORY_MESSAGE ||
            category == Notification.CATEGORY_SOCIAL ||
            category == Notification.CATEGORY_EMAIL ||
            category == Notification.CATEGORY_CALL ||
            category == Notification.CATEGORY_REMINDER ||
            category == Notification.CATEGORY_EVENT

        if (!isPriorityCategory && nonRemoteActions.isEmpty() && !sbn.isClearable) {
            tracked.remove(sbn.key)
            return
        }

        val positiveAction = pickPositiveAction(nonRemoteActions)
        val negativeAction = pickNegativeAction(nonRemoteActions)
        val contentIntent = notification.contentIntent

        if (positiveAction == null && negativeAction == null && contentIntent == null && !sbn.isClearable) {
            tracked.remove(sbn.key)
            return
        }

        tracked[sbn.key] = TrackedNotification(
            key = sbn.key,
            packageName = sbn.packageName,
            positiveAction = positiveAction,
            negativeAction = negativeAction,
            contentIntent = contentIntent,
            isClearable = sbn.isClearable,
            postedAtEpochMs = sbn.postTime
        )
    }

    private fun handleGesture(gesture: HeadGesture): Boolean {
        val latest = tracked.values.maxByOrNull { it.postedAtEpochMs } ?: return false
        return when (gesture) {
            HeadGesture.NOD_YES -> {
                val target = latest.positiveAction ?: latest.contentIntent ?: return false
                val sent = sendPendingIntentSafely(target)
                if (sent && latest.isClearable && latest.positiveAction != null) {
                    runCatching { cancelNotification(latest.key) }
                    tracked.remove(latest.key)
                }
                sent
            }

            HeadGesture.SHAKE_NO -> {
                val negative = latest.negativeAction
                var handled = false
                if (negative != null) {
                    handled = sendPendingIntentSafely(negative)
                }
                if (latest.isClearable) {
                    runCatching {
                        cancelNotification(latest.key)
                        tracked.remove(latest.key)
                        handled = true
                    }
                }
                handled
            }
        }
    }

    private fun sendPendingIntentSafely(pendingIntent: PendingIntent): Boolean = try {
        pendingIntent.send()
        true
    } catch (_: Throwable) {
        false
    }

    private fun pickPositiveAction(actions: List<Notification.Action>): PendingIntent? {
        if (actions.isEmpty()) return null
        val preferred = actions.firstOrNull { action ->
            val label = action.title?.toString().orEmpty()
            hasPositiveActionKeyword(label) && !hasNegativeActionKeyword(label)
        }
        if (preferred != null) return preferred.actionIntent
        return actions.firstOrNull { action ->
            val label = action.title?.toString().orEmpty()
            !hasNegativeActionKeyword(label)
        }?.actionIntent
    }

    private fun pickNegativeAction(actions: List<Notification.Action>): PendingIntent? {
        if (actions.isEmpty()) return null
        return actions.firstOrNull { action ->
            val label = action.title?.toString().orEmpty()
            hasNegativeActionKeyword(label)
        }?.actionIntent
    }

    companion object {
        private val WORD_SPLIT_REGEX = Regex("[^a-z0-9]+")
        private val POSITIVE_KEYWORDS = setOf("mark", "read", "yes", "accept", "confirm", "like", "ok", "allow", "answer")
        private val NEGATIVE_KEYWORDS = setOf("dismiss", "decline", "cancel", "no", "mute", "archive", "delete", "ignore")

        internal fun hasPositiveActionKeyword(label: String): Boolean {
            val words = tokenizeActionLabel(label)
            return words.any { it in POSITIVE_KEYWORDS }
        }

        internal fun hasNegativeActionKeyword(label: String): Boolean {
            val words = tokenizeActionLabel(label)
            return words.any { it in NEGATIVE_KEYWORDS }
        }

        private fun tokenizeActionLabel(label: String): List<String> =
            label.lowercase(Locale.US)
                .split(WORD_SPLIT_REGEX)
                .filter { it.isNotEmpty() }

        private val _isListenerConnected = MutableStateFlow(false)
        val isListenerConnected: StateFlow<Boolean> = _isListenerConnected.asStateFlow()

        @Volatile
        private var activeInstance: ApodsNotificationListener? = null

        fun isPermissionGranted(context: Context): Boolean {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return false
            val component = ComponentName(context.applicationContext, ApodsNotificationListener::class.java)
            return runCatching { manager.isNotificationListenerAccessGranted(component) }.getOrDefault(false)
        }

        fun createMediaSessionInspector(context: Context): MediaSessionInspector {
            val appContext = context.applicationContext
            val component = ComponentName(appContext, ApodsNotificationListener::class.java)
            return object : MediaSessionInspector {
                override fun activePlayingPackages(): Set<String> {
                    if (!isPermissionGranted(appContext)) return emptySet()
                    val manager = appContext.getSystemService(MediaSessionManager::class.java)
                        ?: return emptySet()
                    return try {
                        val sessions = manager.getActiveSessions(component)
                        sessions.mapNotNull { controller ->
                            val isPlaying = controller.playbackState?.state == PlaybackState.STATE_PLAYING
                            val pkg = controller.packageName
                            if (isPlaying && !pkg.isNullOrBlank()) pkg else null
                        }.toSet()
                    } catch (_: SecurityException) {
                        emptySet()
                    } catch (_: Throwable) {
                        emptySet()
                    }
                }
            }
        }

        fun registerMediaInspectorSafely(context: Context) {
            runCatching {
                val appContext = context.applicationContext
                ApodsEngine.getInstance(appContext).mediaSessionInspector =
                    createMediaSessionInspector(appContext)
            }
        }

        fun createGestureBridge(): NotificationGestureBridge = object : NotificationGestureBridge {
            override fun onHeadGesture(gesture: HeadGesture): Boolean {
                val instance = activeInstance ?: return false
                return instance.handleGesture(gesture)
            }
        }

        fun createNotificationListenerSettingsIntent(context: Context): Intent {
            val component = ComponentName(context.applicationContext, ApodsNotificationListener::class.java)
            val detailIntent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).apply {
                putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component.flattenToString())
                if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val resolved = context.packageManager.resolveActivity(detailIntent, 0)
            if (resolved != null) return detailIntent

            return Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        fun createAppDetailsIntent(context: Context): Intent =
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                "package:${context.packageName}".toUri()
            ).apply {
                if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
    }
}
