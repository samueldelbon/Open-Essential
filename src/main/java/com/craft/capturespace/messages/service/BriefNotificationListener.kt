package com.craft.capturespace.messages.service

import android.app.Notification
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.craft.capturespace.App
import com.craft.capturespace.messages.data.MessageActionCache
import com.craft.capturespace.messages.data.MessageEntity
import com.craft.capturespace.messages.data.MessageStatus

/**
 * Reads messaging notifications (WhatsApp, Google/Samsung Messages and Telegram clients) and
 * stores the sender and text in the local Messages inbox. It never shows floating windows.
 * The first notification action with a RemoteInput is cached in memory so the inbox can reply
 * directly without opening the source app.
 */
class BriefNotificationListener : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notification = sbn?.notification ?: return
        val pkg = sbn.packageName ?: return
        if (pkg !in ALLOWED_PACKAGES) return
        // Ongoing notifications (music, timers, downloads, calls...) are not messages.
        if (sbn.isOngoing || (notification.flags and Notification.FLAG_ONGOING_EVENT) != 0) return
        // Group summaries only aggregate child notifications; each child is stored separately.
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val extras = notification.extras ?: return
        val sender = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()
        if (sender.isBlank() && text.isBlank()) return
        if (text.isBlank()) return
        // Reaction notifications are noise, not actual messages.
        if (text.startsWith("Reaccionó con ") || text.startsWith("Reacted ")) return

        // The same notification may be posted repeatedly while it updates; avoid duplicates.
        if (lastKey == sbn.key && lastText == text && lastSender == sender) return
        lastKey = sbn.key
        lastText = text
        lastSender = sender

        val timestamp = sbn.postTime.takeIf { it > 0L } ?: System.currentTimeMillis()

        val replyAction = notification.actions?.firstOrNull { action ->
            val inputs = action.remoteInputs
            inputs != null && inputs.isNotEmpty()
        }

        val dao = App.instance.repo.messageDao()
        val existing = dao.pendingBySender(pkg, sender)
        val id = if (existing != null) {
            dao.updateContent(existing.id, text, timestamp)
            existing.id
        } else {
            dao.insert(
                MessageEntity(
                    packageName = pkg,
                    sender = sender,
                    text = text,
                    timestamp = timestamp,
                    status = MessageStatus.PENDING,
                    snoozeUntil = null,
                )
            )
        }
        if (id > 0 && replyAction != null) {
            val pending = replyAction.actionIntent
            val inputs = replyAction.remoteInputs
            if (pending != null && !inputs.isNullOrEmpty()) {
                MessageActionCache.put(
                    messageId = id,
                    pendingIntent = pending,
                    action = replyAction,
                    remoteInput = inputs.firstOrNull(),
                )
            }
        }
    }

    private var lastKey: String? = null
    private var lastText: String? = null
    private var lastSender: String? = null

    companion object {
        /** Messaging packages whose notifications are captured. */
        val ALLOWED_PACKAGES: Set<String> = setOf(
            // WhatsApp (normal and Business)
            "com.whatsapp",
            "com.whatsapp.w4b",
            // Google Messages
            "com.google.android.apps.messaging",
            // Samsung Messages
            "com.samsung.android.messaging",
            // Telegram and alternative clients
            "org.telegram.messenger",
            "org.thunderdog.challegram",
            "com.radolyn.ayugram",
            "com.exteragram.messenger",
            "xyz.nextalone.nagram",
            "nu.gpu.nagram",
            "com.c3r5b8.telegram_monet",
            "fork.risin42.nagramx",
            "com.fahadali.xgram",
        )

        /**
         * Sends [reply] through the cached RemoteInput action of [messageId].
         * Returns false when the action is no longer available or the target rejects it.
         */
        fun sendDirectReply(context: Context, messageId: Long, reply: CharSequence): Boolean {
            val entry = MessageActionCache.get(messageId) ?: return false
            val action = entry.action
            val remoteInputs = action.remoteInputs
            if (remoteInputs == null || remoteInputs.isEmpty()) return false
            val results = Bundle().apply {
                remoteInputs.forEach { input -> putCharSequence(input.resultKey, reply) }
            }
            val fillIn = Intent()
            RemoteInput.addResultsToIntent(remoteInputs, fillIn, results)
            return try {
                entry.pendingIntent.send(context, 0, fillIn)
                true
            } catch (_: Exception) {
                try {
                    action.actionIntent.send(context, 0, fillIn)
                    true
                } catch (_: Exception) {
                    false
                }
            }
        }
    }
}
