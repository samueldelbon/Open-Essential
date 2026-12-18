package com.craft.capturespace.data

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.craft.capturespace.App
import com.craft.capturespace.R
import com.craft.capturespace.capture.CaptureActivity
import com.craft.capturespace.screenshots.ScreenshotActionReceiver
import com.craft.capturespace.ui.MainActivity
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

object Notifications {
    const val CH_READY = "ready"
    const val CH_REMIND = "reminders"
    const val CH_SHORTCUT = "shortcut"
    const val CH_RECORD = "recording"
    const val CH_DOWNLOAD = "model_download"
    const val CH_MESSAGES = "messages"
    const val CH_SCREENSHOT = "screenshots"
    private const val ID_SHORTCUT = 1
    const val ID_RECORD = 2
    const val ID_DOWNLOAD = 3
    const val ID_SCREENSHOT = 4000

    fun createChannels(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_READY, "Capturas listas", NotificationManager.IMPORTANCE_DEFAULT))
        nm.createNotificationChannel(NotificationChannel(CH_REMIND, "Tareas y eventos", NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel(CH_SHORTCUT, "Atajo de captura", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_RECORD, "Grabación", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_DOWNLOAD, "Descarga de modelos", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_MESSAGES, "Mensajes", NotificationManager.IMPORTANCE_DEFAULT))
        nm.createNotificationChannel(NotificationChannel(CH_SCREENSHOT, "Capturas de pantalla detectadas", NotificationManager.IMPORTANCE_HIGH))
    }

    fun canPost(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun builder(ctx: Context, channel: String): Notification.Builder =
        (if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, channel) else @Suppress("DEPRECATION") Notification.Builder(ctx))
            .setSmallIcon(R.drawable.ic_tile)

    fun openCardIntent(ctx: Context, cardId: Long): PendingIntent = PendingIntent.getActivity(
        ctx, cardId.toInt(),
        Intent(ctx, MainActivity::class.java).putExtra("card", cardId).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    fun captureIntent(ctx: Context, mode: String, request: Int): PendingIntent = PendingIntent.getActivity(
        ctx, request,
        Intent(ctx, CaptureActivity::class.java).setAction(CaptureActivity.ACTION).putExtra("mode", mode)
            .putExtra(CaptureActivity.EXTRA_HAPTIC, "notification").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    fun ready(ctx: Context, card: Card) {
        if (!canPost(ctx) || App.visible) return
        val n = builder(ctx, CH_READY)
            .setContentTitle(card.displayTitle)
            .setContentText(card.summary.ifBlank { "Tu captura está lista" })
            .setStyle(Notification.BigTextStyle().bigText(card.summary))
            .setContentIntent(openCardIntent(ctx, card.id))
            .setAutoCancel(true)
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(1000 + card.id.toInt(), n)
    }

    /** High-priority prompt after a new screenshot is detected, with Guardar / Descartar actions. */
    fun screenshotDetected(ctx: Context, mediaId: Long, uri: android.net.Uri, displayName: String?) {
        if (!canPost(ctx)) return
        if (Build.VERSION.SDK_INT >= 26) createChannels(ctx)
        val notifId = ID_SCREENSHOT + (mediaId % 100_000L).toInt()
        fun actionIntent(action: String, request: Int): PendingIntent = PendingIntent.getBroadcast(
            ctx, request,
            Intent(ctx, ScreenshotActionReceiver::class.java).setAction(action)
                .putExtra(ScreenshotActionReceiver.EXTRA_URI, uri.toString())
                .putExtra(ScreenshotActionReceiver.EXTRA_MEDIA_ID, mediaId)
                .putExtra(ScreenshotActionReceiver.EXTRA_DISPLAY_NAME, displayName)
                .putExtra(ScreenshotActionReceiver.EXTRA_NOTIFICATION_ID, notifId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val content = PendingIntent.getActivity(
            ctx, notifId,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = builder(ctx, CH_SCREENSHOT)
            .setContentTitle("Captura de pantalla detectada")
            .setContentText("¿Guardarla en tu espacio o descartarla?")
            .setPriority(Notification.PRIORITY_HIGH)
            .setContentIntent(content)
            .setAutoCancel(true)
            .addAction(Notification.Action.Builder(
                null, "Guardar", actionIntent(ScreenshotActionReceiver.ACTION_SAVE, notifId * 2)
            ).build())
            .addAction(Notification.Action.Builder(
                null, "Descartar", actionIntent(ScreenshotActionReceiver.ACTION_DISCARD, notifId * 2 + 1)
            ).build())
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(notifId, n)
    }

    /** Brief confirmation after an explicit reminder/task or event was created automatically. */
    fun autoCreated(ctx: Context, isEvent: Boolean, detail: String) {
        if (!canPost(ctx)) return
        val title = if (isEvent) "Evento creado" else "Recordatorio creado"
        val n = builder(ctx, CH_READY)
            .setContentTitle(title)
            .setContentText(detail)
            .setContentIntent(PendingIntent.getActivity(
                ctx, if (isEvent) 2102 else 2101,
                Intent(ctx, MainActivity::class.java).putExtra("open", "tasks").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            ))
            .setAutoCancel(true)
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(if (isEvent) 2102 else 2101, n)
    }

    /** Local reminder when a snoozed message returns to the Pending tab. */
    fun snoozedMessage(ctx: Context, messageId: Long, sender: String, text: String) {
        if (!canPost(ctx)) return
        if (Build.VERSION.SDK_INT >= 26) createChannels(ctx)
        val content = PendingIntent.getActivity(
            ctx, 3000 + messageId.toInt(),
            Intent(ctx, MainActivity::class.java).putExtra("open", "messages")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = builder(ctx, CH_MESSAGES)
            .setContentTitle(if (sender.isBlank()) "Mensaje pendiente" else "Mensaje de $sender")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(content)
            .setAutoCancel(true)
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(3000 + messageId.toInt(), n)
    }

    /** The persistent "notification shortcut": quick capture from the notification shade. */
    fun showShortcut(ctx: Context) {
        if (!canPost(ctx)) return
        val n = builder(ctx, CH_SHORTCUT)
            .setContentTitle("Open Essential")
            .setContentText("Captura tu pantalla, una nota de voz o una nota")
            .setOngoing(true)
            .setShowWhen(false)
            .setContentIntent(captureIntent(ctx, "menu", 10))
            .addAction(Notification.Action.Builder(null, "Pantalla", captureIntent(ctx, "screenshot", 11)).build())
            .addAction(Notification.Action.Builder(null, "Voz", captureIntent(ctx, "voice", 12)).build())
            .addAction(Notification.Action.Builder(null, "Nota", captureIntent(ctx, "note", 13)).build())
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(ID_SHORTCUT, n)
    }

    fun hideShortcut(ctx: Context) =
        ctx.getSystemService(NotificationManager::class.java).cancel(ID_SHORTCUT)

    fun reminder(ctx: Context, item: PlanItem) {
        if (!canPost(ctx)) return
        val whenText = item.start?.let {
            if (item.allDay) DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(it))
            else DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it))
        } ?: ""
        val content = item.cardId?.let { openCardIntent(ctx, it) } ?: PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java).putExtra("open", "tasks"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val b = builder(ctx, CH_REMIND)
            .setContentTitle(if (item.kind == "event") "RECORDATORIO · ${item.title}" else item.title)
            .setContentText(listOf(whenText, item.location).filter { it.isNotBlank() }.joinToString(" · "))
            .setContentIntent(content)
            .setAutoCancel(true)
        if (item.kind == "task") {
            val done = PendingIntent.getBroadcast(
                ctx, item.id.toInt(),
                Intent(ctx, ReminderReceiver::class.java).setAction(ReminderReceiver.ACTION_DONE).putExtra("item", item.id),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            b.addAction(Notification.Action.Builder(null, "Marcar como completada", done).build())
        }
        ctx.getSystemService(NotificationManager::class.java).notify(5000 + item.id.toInt(), b.build())
    }
}

/** Reminders for tasks and events, rebuilt after a restart. */
object Reminders {
    fun schedule(ctx: Context, item: PlanItem) {
        cancel(ctx, item.id)
        val s = App.instance.settings
        if (!s.reminders || item.done || item.start == null) return
        val lead = if (item.kind == "event" && !item.allDay) s.reminderLeadMinutes * 60_000L else 0L
        val at = if (item.allDay) item.start + 9 * 3600_000L else item.start - lead
        if (at <= System.currentTimeMillis()) return
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = pending(ctx, item.id)
        try {
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    fun cancel(ctx: Context, itemId: Long) {
        ctx.getSystemService(AlarmManager::class.java).cancel(pending(ctx, itemId))
    }

    fun rescheduleAll(ctx: Context) {
        App.instance.repo.items().forEach { schedule(ctx, it) }
    }

    private fun pending(ctx: Context, itemId: Long) = PendingIntent.getBroadcast(
        ctx, itemId.toInt(),
        Intent(ctx, ReminderReceiver::class.java).setAction(ReminderReceiver.ACTION_REMIND).putExtra("item", itemId),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val pending = goAsync()
        val app = App.instance
        app.scope.launch {
            try {
                when (intent.action) {
                    Intent.ACTION_BOOT_COMPLETED -> {
                        Reminders.rescheduleAll(ctx)
                        if (app.settings.notificationShortcut) Notifications.showShortcut(ctx)
                    }
                    ACTION_REMIND -> app.repo.item(intent.getLongExtra("item", -1))?.let {
                        if (!it.done) Notifications.reminder(ctx, it)
                    }
                    ACTION_DONE -> {
                        val id = intent.getLongExtra("item", -1)
                        app.repo.setItemDone(id, true)
                        ctx.getSystemService(NotificationManager::class.java).cancel(5000 + id.toInt())
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_REMIND = "com.craft.capturespace.REMIND"
        const val ACTION_DONE = "com.craft.capturespace.TASK_DONE"
    }
}
