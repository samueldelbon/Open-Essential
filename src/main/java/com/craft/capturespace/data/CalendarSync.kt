package com.craft.capturespace.data

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.widget.Toast
import com.craft.capturespace.App
import java.util.Calendar
import java.util.TimeZone

/**
 * Native Android calendar integration through CalendarContract: lists the phone's local
 * calendars and inserts/updates/deletes app events directly, without opening a form.
 */
object CalendarSync {
    data class CalendarInfo(val id: Long, val name: String, val account: String) {
        val label: String get() = if (account.isNotBlank() && !name.equals(account, true)) "$name · $account" else name
    }

    fun hasPermissions(ctx: Context): Boolean =
        ctx.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED &&
            ctx.checkSelfPermission(Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED

    fun shouldSync(ctx: Context): Boolean {
        val s = App.instance.settings
        return s.calendarSync && hasPermissions(ctx) && pickCalendarId(ctx) > 0
    }

    fun listCalendars(ctx: Context): List<CalendarInfo> {
        if (ctx.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) return emptyList()
        val out = ArrayList<CalendarInfo>()
        try {
            val projection = arrayOf(
                CalendarContract.Calendars._ID,
                CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
                CalendarContract.Calendars.ACCOUNT_NAME,
            )
            ctx.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                projection,
                null,
                null,
                CalendarContract.Calendars.CALENDAR_DISPLAY_NAME + " ASC",
            )?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val name = c.getString(1)?.takeIf { it.isNotBlank() } ?: "Calendario"
                    val account = c.getString(2).orEmpty()
                    if (out.none { it.id == id }) out += CalendarInfo(id, name, account)
                }
            }
        } catch (_: Exception) {
            // Some devices have no calendar provider or restrict the query.
        }
        return out
    }

    private fun pickCalendarId(ctx: Context): Long {
        val selected = App.instance.settings.calendarId
        if (selected > 0) return selected
        return listCalendars(ctx).firstOrNull()?.id ?: -1L
    }

    private fun valuesFor(ctx: Context, item: PlanItem, calendarId: Long?): ContentValues? {
        val start = item.start ?: return null
        val startMs: Long
        val endMs: Long
        val allDay = item.allDay
        if (allDay) {
            val local = Calendar.getInstance().apply { timeInMillis = start }
            val dayStart = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                clear()
                set(local.get(Calendar.YEAR), local.get(Calendar.MONTH), local.get(Calendar.DAY_OF_MONTH))
            }.timeInMillis
            val endLocal = item.end?.let { Calendar.getInstance().apply { timeInMillis = it } }
            val dayEnd = if (endLocal != null) Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                clear()
                set(endLocal.get(Calendar.YEAR), endLocal.get(Calendar.MONTH), endLocal.get(Calendar.DAY_OF_MONTH))
            }.timeInMillis else dayStart + 86_400_000L
            startMs = dayStart
            endMs = dayEnd.takeIf { it > dayStart } ?: (dayStart + 86_400_000L)
        } else {
            startMs = start
            endMs = (item.end ?: (start + 3_600_000L)).takeIf { it > start } ?: (start + 3_600_000L)
        }
        return ContentValues().apply {
            calendarId?.let { put(CalendarContract.Events.CALENDAR_ID, it) }
            put(CalendarContract.Events.TITLE, item.title)
            put(CalendarContract.Events.DTSTART, startMs)
            put(CalendarContract.Events.DTEND, endMs)
            put(CalendarContract.Events.ALL_DAY, if (allDay) 1 else 0)
            put(CalendarContract.Events.EVENT_TIMEZONE, if (allDay) "UTC" else TimeZone.getDefault().id)
            put(CalendarContract.Events.EVENT_LOCATION, item.location)
        }
    }

    /** Inserts [item] directly into CalendarContract.Events and returns the new event id (or null). */
    fun insertEvent(ctx: Context, item: PlanItem): Long? {
        if (!hasPermissions(ctx) || item.kind != "event") return null
        val calendarId = pickCalendarId(ctx)
        if (calendarId <= 0) return null
        val values = valuesFor(ctx, item, calendarId) ?: return null
        return try {
            val uri = ctx.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
            uri?.lastPathSegment?.toLongOrNull()
        } catch (_: Exception) {
            null
        }
    }

    fun updateEvent(ctx: Context, item: PlanItem): Boolean {
        val id = item.calendarEventId ?: return false
        if (!hasPermissions(ctx)) return false
        val values = valuesFor(ctx, item, null) ?: return false
        return try {
            val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id)
            ctx.contentResolver.update(uri, values, null, null) > 0
        } catch (_: Exception) {
            false
        }
    }

    fun deleteEvent(ctx: Context, eventId: Long?) {
        if (eventId == null || eventId <= 0) return
        if (ctx.checkSelfPermission(Manifest.permission.WRITE_CALENDAR) != PackageManager.PERMISSION_GRANTED) return
        try {
            val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
            ctx.contentResolver.delete(uri, null, null)
        } catch (_: Exception) {
        }
    }

    /** Saves a manually inserted event id on the item (used by the explicit calendar action). */
    fun addToCalendar(ctx: Context, item: PlanItem): Boolean {
        if (!hasPermissions(ctx)) {
            Toast.makeText(ctx, "Permite el acceso al calendario en Ajustes › Calendario.", Toast.LENGTH_SHORT).show()
            return false
        }
        val repo = App.instance.repo
        val current = repo.item(item.id) ?: item
        val existing = current.calendarEventId
        if (existing != null) {
            if (updateEvent(ctx, current)) {
                Toast.makeText(ctx, "Evento actualizado en el calendario.", Toast.LENGTH_SHORT).show()
                return true
            }
        }
        val id = insertEvent(ctx, current)
        if (id == null) {
            Toast.makeText(ctx, "No se pudo añadir el evento al calendario.", Toast.LENGTH_SHORT).show()
            return false
        }
        repo.setCalendarEventId(current.id, id)
        Toast.makeText(ctx, "Evento añadido al calendario.", Toast.LENGTH_SHORT).show()
        return true
    }
}
