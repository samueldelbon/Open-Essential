package com.craft.capturespace.messages.service

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.craft.capturespace.App
import com.craft.capturespace.data.Notifications
import com.craft.capturespace.messages.data.MessageStatus
import java.util.concurrent.TimeUnit

/**
 * Snooze scheduling without exact-alarm permission: WorkManager delays a OneTimeWorkRequest
 * until snoozeUntil (initialDelay), then returns the message to PENDING and posts a local
 * Open Essential notification if the user allows notifications.
 */
object MessageSnooze {
    private const val TAG = "message-snooze"
    private fun workName(id: Long) = "message-snooze-$id"

    fun schedule(ctx: Context, messageId: Long, snoozeUntil: Long) {
        val delay = (snoozeUntil - System.currentTimeMillis()).coerceAtLeast(0L)
        val request = OneTimeWorkRequestBuilder<MessageSnoozeWorker>()
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setInputData(workDataOf(MessageSnoozeWorker.KEY_MESSAGE_ID to messageId))
            .addTag(TAG)
            .build()
        try {
            WorkManager.getInstance(ctx.applicationContext)
                .enqueueUniqueWork(workName(messageId), ExistingWorkPolicy.REPLACE, request)
        } catch (_: Exception) {
            // If WorkManager is unavailable the message stays snoozed in the database.
        }
    }

    fun cancel(ctx: Context, messageId: Long) {
        try {
            WorkManager.getInstance(ctx.applicationContext).cancelUniqueWork(workName(messageId))
        } catch (_: Exception) {
        }
    }
}

/** Wakes up when a snoozed message is due. */
class MessageSnoozeWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        val id = inputData.getLong(KEY_MESSAGE_ID, -1L)
        if (id <= 0) return Result.success()
        val app = App.instance
        val dao = app.repo.messageDao()
        val message = dao.get(id) ?: return Result.success()
        if (message.status != MessageStatus.SNOOZED) return Result.success()
        val until = message.snoozeUntil
        val now = System.currentTimeMillis()
        // WorkManager's initialDelay is a minimum, but guard against an early execution anyway.
        if (until != null && until > now + 1000L) {
            MessageSnooze.schedule(applicationContext, id, until)
            return Result.success()
        }
        dao.updateStatus(id, MessageStatus.PENDING, null)
        if (Notifications.canPost(applicationContext)) {
            Notifications.snoozedMessage(applicationContext, id, message.sender, message.text)
        }
        return Result.success()
    }

    companion object {
        const val KEY_MESSAGE_ID = "message_id"
    }
}
