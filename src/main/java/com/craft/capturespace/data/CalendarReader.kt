package com.craft.capturespace.data

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Calendar

/** A read-only event instance from the device calendar, already resolved for today. */
data class CalendarEventItem(
    val id: Long,
    val title: String,
    val startTimeMillis: Long,
    val endTimeMillis: Long,
    val allDay: Boolean,
    val calendarColor: Int,
)

/** Read-only access to today's events through [CalendarContract.Instances]. */
object CalendarReader {

    fun hasPermission(ctx: Context): Boolean =
        ctx.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    /** Queries today's events (local midnight to 23:59:59), all-day first, then by start time. */
    suspend fun readTodayEvents(ctx: Context): List<CalendarEventItem> = withContext(Dispatchers.IO) {
        if (!hasPermission(ctx)) return@withContext emptyList()

        val now = Calendar.getInstance()
        val dayStart = Calendar.getInstance().apply {
            timeInMillis = now.timeInMillis
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val dayEnd = Calendar.getInstance().apply {
            timeInMillis = now.timeInMillis
            set(Calendar.HOUR_OF_DAY, 23)
            set(Calendar.MINUTE, 59)
            set(Calendar.SECOND, 59)
            set(Calendar.MILLISECOND, 999)
        }.timeInMillis

        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().apply {
            ContentUris.appendId(this, dayStart)
            ContentUris.appendId(this, dayEnd)
        }.build()

        val events = ArrayList<CalendarEventItem>()
        try {
            val projection = arrayOf(
                CalendarContract.Instances.EVENT_ID,
                CalendarContract.Instances.TITLE,
                CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.END,
                CalendarContract.Instances.ALL_DAY,
                CalendarContract.Instances.CALENDAR_COLOR,
            )
            ctx.contentResolver.query(uri, projection, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val title = c.getString(1)?.takeIf { it.isNotBlank() } ?: "(Sin título)"
                    val begin = c.getLong(2)
                    val end = if (c.isNull(3)) begin else c.getLong(3)
                    val allDay = c.getInt(4) != 0
                    val color = if (c.isNull(5)) 0 else c.getInt(5)
                    events += CalendarEventItem(id, title, begin, end, allDay, color)
                }
            }
        } catch (_: Exception) {
            // Devices without a calendar provider or with a restricted query simply show no events.
            return@withContext emptyList()
        }

        events.sortedWith(
            compareByDescending<CalendarEventItem> { it.allDay }
                .thenBy { it.startTimeMillis }
        )
    }
}
