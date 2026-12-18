package com.craft.capturespace.messages.data

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase

/**
 * SQLite access for the `messages` table in space.db. Data changes notify [onChange] so the
 * rest of the app (and the messages ViewModel) can refresh immediately.
 */
class MessageDao(
    private val db: () -> SQLiteDatabase,
    private val onChange: () -> Unit = {},
) {
    fun insert(message: MessageEntity): Long {
        val id = db().insert("messages", null, ContentValues().apply {
            put("package_name", message.packageName)
            put("sender", message.sender)
            put("text", message.text)
            put("timestamp", message.timestamp)
            put("status", message.status.name)
            put("snooze_until", message.snoozeUntil)
        })
        if (id > 0) onChange()
        return id
    }

    fun get(id: Long): MessageEntity? =
        db().rawQuery("SELECT * FROM messages WHERE id=?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) c.toMessage() else null
        }

    fun all(): List<MessageEntity> =
        db().rawQuery("SELECT * FROM messages ORDER BY timestamp DESC", null).use { c ->
            buildList { while (c.moveToNext()) add(c.toMessage()) }
        }

    fun byStatus(status: MessageStatus): List<MessageEntity> {
        val order = if (status == MessageStatus.SNOOZED) "snooze_until IS NULL, snooze_until ASC, timestamp DESC"
        else "timestamp DESC"
        return db().rawQuery(
            "SELECT * FROM messages WHERE status=? ORDER BY $order",
            arrayOf(status.name),
        ).use { c -> buildList { while (c.moveToNext()) add(c.toMessage()) } }
    }

    /** Latest pending message from the same app and sender, used to update instead of duplicating. */
    fun pendingBySender(packageName: String, sender: String): MessageEntity? =
        db().rawQuery(
            "SELECT * FROM messages WHERE status=? AND package_name=? AND sender=? ORDER BY timestamp DESC LIMIT 1",
            arrayOf(MessageStatus.PENDING.name, packageName, sender),
        ).use { c -> if (c.moveToFirst()) c.toMessage() else null }

    fun updateContent(id: Long, text: String, timestamp: Long) {
        db().update("messages", ContentValues().apply {
            put("text", text)
            put("timestamp", timestamp)
        }, "id=?", arrayOf(id.toString()))
        onChange()
    }

    fun updateStatus(id: Long, status: MessageStatus, snoozeUntil: Long? = null) {
        db().update("messages", ContentValues().apply {
            put("status", status.name)
            put("snooze_until", snoozeUntil)
        }, "id=?", arrayOf(id.toString()))
        onChange()
    }

    fun delete(id: Long) {
        db().delete("messages", "id=?", arrayOf(id.toString()))
        onChange()
    }

    fun deleteById(id: Long) {
        db().delete("messages", "id=?", arrayOf(id.toString()))
        onChange()
    }

    fun deleteAllDone() {
        db().delete("messages", "status=?", arrayOf(MessageStatus.DONE.name))
        onChange()
    }

    fun clear() {
        db().delete("messages", null, null)
        onChange()
    }

    private fun Cursor.toMessage(): MessageEntity {
        val statusIndex = getColumnIndexOrThrow("status")
        val snoozeIndex = getColumnIndexOrThrow("snooze_until")
        return MessageEntity(
            id = getLong(getColumnIndexOrThrow("id")),
            packageName = getString(getColumnIndexOrThrow("package_name")).orEmpty(),
            sender = getString(getColumnIndexOrThrow("sender")).orEmpty(),
            text = getString(getColumnIndexOrThrow("text")).orEmpty(),
            timestamp = getLong(getColumnIndexOrThrow("timestamp")),
            status = runCatching { MessageStatus.valueOf(getString(statusIndex)) }.getOrDefault(MessageStatus.PENDING),
            snoozeUntil = if (isNull(snoozeIndex)) null else getLong(snoozeIndex),
        )
    }

    companion object {
        const val TABLE = "messages"
        const val CREATE_TABLE =
            """CREATE TABLE IF NOT EXISTS messages(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                package_name TEXT NOT NULL,
                sender TEXT NOT NULL DEFAULT '',
                text TEXT NOT NULL DEFAULT '',
                timestamp INTEGER NOT NULL,
                status TEXT NOT NULL DEFAULT 'PENDING',
                snooze_until INTEGER)"""
    }
}
