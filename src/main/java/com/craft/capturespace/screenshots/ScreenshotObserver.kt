package com.craft.capturespace.screenshots

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import com.craft.capturespace.App
import com.craft.capturespace.data.Notifications
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Watches MediaStore for new screenshots. Detection only stores the newest media id and
 * timestamp so the same image is never offered twice; the person decides in the notification
 * whether to save it to the space or discard it.
 */
object ScreenshotObserver {
    private const val PREFS = "screenshot_observer"
    private const val KEY_LAST_MEDIA_ID = "last_media_id"
    private const val KEY_LAST_TIMESTAMP = "last_timestamp"
    private const val KEY_INITIALIZED = "initialized"
    private const val DEBOUNCE_MS = 400L

    private val checking = AtomicBoolean(false)
    private var observer: ContentObserver? = null
    private val handler = Handler(Looper.getMainLooper())
    private var pendingCheck: Runnable? = null

    fun requiredPermission(): String =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES
        else Manifest.permission.READ_EXTERNAL_STORAGE

    fun hasPermission(ctx: Context): Boolean =
        ctx.checkSelfPermission(requiredPermission()) == PackageManager.PERMISSION_GRANTED

    /** Registers the MediaStore observer; safe to call more than once. */
    @Synchronized
    fun start(ctx: Context) {
        if (observer != null) return
        val appCtx = ctx.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_INITIALIZED, false)) {
            // Remember the newest existing screenshot before watching, so old ones are not offered.
            runCatching { queryLatest(appCtx) }.onSuccess { shot ->
                val edit = prefs.edit().putBoolean(KEY_INITIALIZED, true)
                if (shot != null) {
                    edit.putLong(KEY_LAST_MEDIA_ID, shot.id)
                    edit.putLong(KEY_LAST_TIMESTAMP, shot.timestamp)
                }
                edit.apply()
            }
        }
        val o = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                super.onChange(selfChange)
                scheduleCheck(appCtx)
            }

            override fun onChange(selfChange: Boolean, uri: Uri?) {
                super.onChange(selfChange, uri)
                scheduleCheck(appCtx)
            }
        }
        runCatching {
            appCtx.contentResolver.registerContentObserver(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, o
            )
            observer = o
        }
    }

    @Synchronized
    fun stop(ctx: Context) {
        pendingCheck?.let { handler.removeCallbacks(it) }
        pendingCheck = null
        val o = observer ?: return
        observer = null
        runCatching { ctx.applicationContext.contentResolver.unregisterContentObserver(o) }
    }

    fun isRunning(): Boolean = observer != null

    private fun scheduleCheck(ctx: Context) {
        if (!hasPermission(ctx)) return
        val appCtx = ctx.applicationContext
        pendingCheck?.let { handler.removeCallbacks(it) }
        val r = Runnable {
            pendingCheck = null
            performCheck(appCtx)
        }
        pendingCheck = r
        handler.postDelayed(r, DEBOUNCE_MS)
    }

    private fun performCheck(ctx: Context) {
        if (!checking.compareAndSet(false, true)) return
        App.instance.scope.launch {
            try {
                checkLatest(ctx)
            } catch (_: Exception) {
                // Permission revoked or MediaStore busy: nothing to do until the next change.
            } finally {
                checking.set(false)
            }
        }
    }

    private data class Shot(val id: Long, val name: String?, val timestamp: Long)

    /** True when the name or folder path contains "Screenshots" or "Capturas" (any case). */
    internal fun isScreenshot(name: String?, path: String?): Boolean {
        val text = listOfNotNull(name, path).joinToString(" ").lowercase(Locale.ROOT)
        return text.contains("screenshot") || text.contains("captura")
    }

    private fun queryLatest(ctx: Context): Shot? {
        val hasRelativePath = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val pathColumn = if (hasRelativePath) MediaStore.MediaColumns.RELATIVE_PATH else
            @Suppress("DEPRECATION") MediaStore.MediaColumns.DATA
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.DATE_ADDED,
            pathColumn,
        )
        val baseSelection = "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? OR " +
            "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? OR " +
            "$pathColumn LIKE ? OR $pathColumn LIKE ?"
        val selection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "($baseSelection) AND ${MediaStore.MediaColumns.IS_PENDING} = 0"
        } else {
            baseSelection
        }
        val args = arrayOf("%Screenshots%", "%Capturas%", "%Screenshots%", "%Capturas%")
        val sort = "${MediaStore.MediaColumns.DATE_ADDED} DESC, ${MediaStore.MediaColumns._ID} DESC"
        val cursor = ctx.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            selection,
            args,
            sort,
        ) ?: return null
        cursor.use { c ->
            val idIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val nameIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val dateIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
            val pathIdx = c.getColumnIndexOrThrow(pathColumn)
            while (c.moveToNext()) {
                val name = if (c.isNull(nameIdx)) null else c.getString(nameIdx)
                val path = if (c.isNull(pathIdx)) null else c.getString(pathIdx)
                if (!isScreenshot(name, path)) continue
                val raw = if (c.isNull(dateIdx)) 0L else c.getLong(dateIdx)
                // Most providers report DATE_ADDED in seconds; normalise to milliseconds.
                val ts = if (raw in 1L..9_999_999_999L) raw * 1000L else raw
                return Shot(c.getLong(idIdx), name, ts)
            }
        }
        return null
    }

    private fun checkLatest(ctx: Context) {
        val shot = queryLatest(ctx)
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val initialized = prefs.getBoolean(KEY_INITIALIZED, false)
        if (!initialized) {
            // First run: remember the newest existing screenshot so old ones are not offered.
            val edit = prefs.edit().putBoolean(KEY_INITIALIZED, true)
            if (shot != null) {
                edit.putLong(KEY_LAST_MEDIA_ID, shot.id)
                edit.putLong(KEY_LAST_TIMESTAMP, shot.timestamp)
            }
            edit.apply()
            return
        }
        if (shot == null) return
        val lastId = prefs.getLong(KEY_LAST_MEDIA_ID, -1L)
        val lastTs = prefs.getLong(KEY_LAST_TIMESTAMP, 0L)
        val isNew = shot.id > lastId || (shot.id != lastId && shot.timestamp > lastTs)
        if (!isNew) return

        prefs.edit()
            .putLong(KEY_LAST_MEDIA_ID, shot.id)
            .putLong(KEY_LAST_TIMESTAMP, shot.timestamp)
            .apply()

        if (!App.instance.settings.detectScreenshots) return
        val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, shot.id)
        Notifications.screenshotDetected(ctx, shot.id, uri, shot.name)
    }
}
