package com.craft.capturespace.screenshots

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.craft.capturespace.App
import com.craft.capturespace.ai.Pipeline
import com.craft.capturespace.data.Status
import com.craft.capturespace.data.TYPE_IMAGE
import kotlinx.coroutines.launch
import java.util.Locale

/** Handles the notification's "Guardar" and "Descartar" actions. */
class ScreenshotActionReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val notifId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, -1)
        if (notifId >= 0) {
            ctx.getSystemService(NotificationManager::class.java).cancel(notifId)
        }
        when (intent.action) {
            ACTION_DISCARD -> {
                // Only the notification is dismissed; the gallery is left untouched.
            }
            ACTION_SAVE -> {
                val rawUri = intent.getStringExtra(EXTRA_URI) ?: return
                val displayName = intent.getStringExtra(EXTRA_DISPLAY_NAME)
                val pending = goAsync()
                val appCtx = ctx.applicationContext
                App.instance.scope.launch {
                    try {
                        save(appCtx, Uri.parse(rawUri), displayName)
                    } catch (_: Exception) {
                        // The image may have been deleted or permission revoked in the meantime.
                    } finally {
                        pending.finish()
                    }
                }
            }
        }
    }

    private fun save(ctx: Context, uri: Uri, displayName: String?) {
        val app = App.instance
        val repo = app.repo
        val mime = runCatching { ctx.contentResolver.getType(uri) }.getOrNull() ?: "image/png"
        val file = repo.newFile(extensionFor(displayName, mime))
        val copied = runCatching {
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            }
        }.getOrNull()
        if (copied == null || file.length() <= 0L) {
            file.delete()
            return
        }
        val id = repo.insertCard(
            type = TYPE_IMAGE,
            file = file.absolutePath,
            mime = mime,
            sourceApp = "Captura de pantalla",
        )
        if (app.settings.autoAnalyze) Pipeline.enqueue(ctx, id) else repo.setStatus(id, Status.OFF)
    }

    private fun extensionFor(displayName: String?, mime: String): String {
        val fromName = displayName?.substringAfterLast('.', "")?.lowercase(Locale.ROOT)
        if (!fromName.isNullOrBlank() && fromName in setOf("png", "jpg", "jpeg", "webp", "heic", "heif", "gif", "bmp")) {
            return fromName
        }
        return when (mime.lowercase(Locale.ROOT)) {
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/heic", "image/heif" -> "heic"
            "image/gif" -> "gif"
            "image/bmp" -> "bmp"
            else -> "jpg"
        }
    }

    companion object {
        const val ACTION_SAVE = "com.craft.capturespace.action.SAVE_SCREENSHOT"
        const val ACTION_DISCARD = "com.craft.capturespace.action.DISCARD_SCREENSHOT"
        const val EXTRA_URI = "uri"
        const val EXTRA_MEDIA_ID = "media_id"
        const val EXTRA_DISPLAY_NAME = "display_name"
        const val EXTRA_NOTIFICATION_ID = "notification_id"
    }
}
