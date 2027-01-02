package dev.notificationrelay

import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import org.json.JSONObject
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class RelayListener : NotificationListenerService() {

    private val executor: ExecutorService = Executors.newSingleThreadExecutor()

    /**
     * True while the system's "USB debugging connected" notification is posted, i.e. while an
     * adb host is attached. scrcpy runs through adb, so this is the closest signal to "phone is
     * mirrored on the computer right now": the scrcpy server runs as uid shell and /proc is
     * mounted hidepid=invisible, so its process is invisible to this app.
     */
    private val adbConnected = AtomicBoolean(false)

    /**
     * True while Digital Wellbeing's Bedtime mode is active. Bedtime mode turns on DND for
     * itself, so DND alone cannot tell bedtime apart from a manual DND toggle. Digital Wellbeing
     * has no public API for its state, but it posts an ongoing notification on channel
     * "wind_down_notifications" for the whole time Bedtime mode is on: two actions ("Pause",
     * "Turn off") when active, one action ("Restart bedtime") when paused/off.
     */
    private val bedtimeActive = AtomicBoolean(false)

    /** Fingerprint of (package, title, body) -> time it was last forwarded. */
    private val recentlySent = object : LinkedHashMap<Int, Long>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Long>?): Boolean =
            size > 500
    }

    /** Keys of notifications currently relayed to the PC (only while adb is attached). */
    private val relayedIds = object : LinkedHashSet<String>() {
        fun addBounded(id: String): Boolean {
            remove(id)
            add(id)
            if (size > 500) remove(iterator().next())
            return true
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        val adb = activeNotifications?.any { isAdbDebuggingNotification(it) } == true
        adbConnected.set(adb)
        val bedtime = activeNotifications?.any {
            isBedtimeNotification(it) && it.notification?.actions?.size == 2
        } == true
        bedtimeActive.set(bedtime)
        Log.i(TAG, "listener connected, adbConnected=$adb bedtimeActive=$bedtime")
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (isAdbDebuggingNotification(sbn)) {
            adbConnected.set(true)
            return
        }
        if (isBedtimeNotification(sbn)) {
            when (sbn.notification?.actions?.size) {
                2 -> bedtimeActive.set(true)
                1 -> bedtimeActive.set(false)
            }
            Log.i(TAG, "bedtime mode active=${bedtimeActive.get()}")
            return
        }
        if (sbn.packageName == packageName) return
        if (sbn.packageName in Prefs.excludedPackages(this)) return
        if (!adbConnected.get()) {
            if (bedtimeActive.get()) return
            if (!isDoNotDisturbActive()) return
            if (isAutomaticDndRuleActive()) {
                Log.i(TAG, "automatic DND rule active, not relaying")
                return
            }
        }

        val notification = sbn.notification ?: return
        // Group summaries only aggregate the per-message notifications (WhatsApp posts one for
        // every chat: title "Chat", body "N new messages" / "Sender: text"). Forwarding both
        // shows each message twice on the PC, so drop the summary.
        if (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (isSilent(sbn)) return

        val title = notification.extras
            .getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        var body = notification.extras
            .getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (body.isEmpty()) {
            body = notification.extras
                .getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        }
        if (title.isEmpty() && body.isEmpty()) return

        // Apps like WhatsApp post one message under several keys; dedupe on content, not key.
        val fingerprint = "${sbn.packageName}\u0000$title\u0000$body".hashCode()
        val now = SystemClock.elapsedRealtime()
        synchronized(recentlySent) {
            val last = recentlySent[fingerprint]
            if (last != null && now - last < DEDUPE_WINDOW_MS) return
            recentlySent[fingerprint] = now
        }

        val label = appLabel(sbn.packageName)
        if (adbConnected.get()) {
            // An adb host is attached (scrcpy is mirroring): hand the notification to the
            // PC-side phone-notifications watcher via logcat instead of the Discord webhook.
            val id = sbn.key ?: return
            relayedIds.addBounded(id)
            val payload = JSONObject()
                .put("id", id)
                .put("app", label)
                .put("title", title)
                .put("body", body)
                .toString()
            Log.i(TAG, "NOTIFY $payload")
            return
        }
        val webhook = Prefs.webhook(this)
        if (webhook.isEmpty()) return
        executor.execute { DiscordWebhook.send(webhook, label, title, body) }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (isAdbDebuggingNotification(sbn)) {
            adbConnected.set(false)
            Log.i(TAG, "adb host detached, relaying again")
            return
        }
        if (isBedtimeNotification(sbn)) {
            bedtimeActive.set(false)
            Log.i(TAG, "bedtime mode off")
            return
        }
        val id = sbn.key ?: return
        if (relayedIds.remove(id)) {
            Log.i(TAG, "DISMISS " + JSONObject().put("id", id))
        }
    }

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
    }

    /**
     * The system (pkg "android") posts this ongoing notification while an adb host is attached:
     * key -1|android|26|null|1000, channel DEVELOPER_IMPORTANT (verified on the device).
     */
    private fun isAdbDebuggingNotification(sbn: StatusBarNotification): Boolean {
        if (sbn.packageName != "android" || sbn.id != ADB_NOTIFICATION_ID) return false
        return sbn.notification?.channelId == ADB_NOTIFICATION_CHANNEL
    }

    private fun isBedtimeNotification(sbn: StatusBarNotification): Boolean =
        sbn.packageName == WELLBEING_PACKAGE &&
            sbn.notification?.channelId == BEDTIME_CHANNEL

    /**
     * GrapheneOS/AOSP have no Digital Wellbeing; "Sleeping" is an automatic DND rule owned by
     * the "android" package (EVERY_NIGHT_DEFAULT_RULE). Apps cannot read automatic rule states
     * (getAutomaticZenRule* only returns rules they own), but getConsolidatedNotificationPolicy()
     * returns the policy merged from whichever rule is active, while getNotificationPolicy()
     * returns the manual DND policy. If DND is on and the two differ, an automatic rule (Sleeping,
     * or any other schedule) is what turned DND on, not the manual toggle.
     */
    private fun isAutomaticDndRuleActive(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val manager = getSystemService(NotificationManager::class.java) ?: return false
        return try {
            manager.consolidatedNotificationPolicy != manager.notificationPolicy
        } catch (_: Exception) {
            false
        }
    }

    private fun isDoNotDisturbActive(): Boolean =
        when (currentInterruptionFilter) {
            INTERRUPTION_FILTER_PRIORITY,
            INTERRUPTION_FILTER_ALARMS,
            INTERRUPTION_FILTER_NONE -> true
            else -> false
        }

    private fun isSilent(sbn: StatusBarNotification): Boolean {
        val notification = sbn.notification ?: return true

        val ranking = NotificationListenerService.Ranking()
        val ranked = currentRanking?.getRanking(sbn.key, ranking) == true

        if (ranked) {
            val channelImportance = ranking.channel?.importance
            if (channelImportance != null) {
                return channelImportance <= NotificationManager.IMPORTANCE_LOW
            }
            if (ranking.importance >= NotificationManager.IMPORTANCE_MIN) {
                return ranking.importance <= NotificationManager.IMPORTANCE_LOW
            }
        }

        // No ranking info: look the channel up on the listener's side.
        val channelId = notification.channelId
        if (channelId != null) {
            val channel = try {
                getNotificationChannels(sbn.packageName, sbn.user)
                    ?.firstOrNull { it.id == channelId }
            } catch (_: Exception) {
                null
            }
            if (channel != null) {
                return channel.importance <= NotificationManager.IMPORTANCE_LOW
            }
        }

        val noSound = notification.sound == null &&
            (notification.defaults and Notification.DEFAULT_SOUND) == 0
        val noVibrate = notification.vibrate == null &&
            (notification.defaults and Notification.DEFAULT_VIBRATE) == 0
        return noSound && noVibrate
    }

    private fun appLabel(pkg: String): String = try {
        val info = packageManager.getApplicationInfo(pkg, 0)
        packageManager.getApplicationLabel(info).toString()
    } catch (_: Exception) {
        pkg
    }

    private companion object {
        const val TAG = "NotificationRelay"
        const val DEDUPE_WINDOW_MS = 60_000L
        const val ADB_NOTIFICATION_ID = 26
        const val ADB_NOTIFICATION_CHANNEL = "DEVELOPER_IMPORTANT"
        const val WELLBEING_PACKAGE = "com.google.android.apps.wellbeing"
        const val BEDTIME_CHANNEL = "wind_down_notifications"
    }
}
