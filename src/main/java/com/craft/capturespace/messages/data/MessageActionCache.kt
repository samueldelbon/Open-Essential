package com.craft.capturespace.messages.data

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory cache of the notification action that carries the RemoteInput for a message.
 * Notification.PendingIntent objects cannot be persisted, so a reply is possible while the
 * process is alive; snoozed messages keep their action until the app is killed.
 */
object MessageActionCache {
    data class CachedAction(
        val messageId: Long,
        val pendingIntent: PendingIntent,
        val action: Notification.Action,
        val remoteInput: RemoteInput?,
    )

    private val actions = ConcurrentHashMap<Long, CachedAction>()

    fun put(
        messageId: Long,
        pendingIntent: PendingIntent,
        action: Notification.Action,
        remoteInput: RemoteInput? = action.remoteInputs?.firstOrNull(),
    ) {
        actions[messageId] = CachedAction(messageId, pendingIntent, action, remoteInput)
    }

    fun put(entry: CachedAction) {
        actions[entry.messageId] = entry
    }

    fun get(messageId: Long): CachedAction? = actions[messageId]

    fun pendingIntent(messageId: Long): PendingIntent? = actions[messageId]?.pendingIntent

    fun action(messageId: Long): Notification.Action? = actions[messageId]?.action

    fun remove(messageId: Long): CachedAction? = actions.remove(messageId)

    fun clear() = actions.clear()

    fun size(): Int = actions.size
}
