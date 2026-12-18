package com.craft.capturespace.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.craft.capturespace.messages.data.MessageDao
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.locks.ReentrantReadWriteLock

/** Days a deleted capture stays in Trash (the original shows the same 30-day rule). */
const val TRASH_DAYS = 30

private class Db(ctx: Context) : SQLiteOpenHelper(ctx, "space.db", null, 8) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE cards(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                type TEXT NOT NULL,
                created INTEGER NOT NULL,
                title TEXT NOT NULL DEFAULT '',
                note TEXT NOT NULL DEFAULT '',
                file TEXT, mime TEXT, source_app TEXT,
                status TEXT NOT NULL DEFAULT 'pending',
                summary TEXT NOT NULL DEFAULT '',
                tags TEXT NOT NULL DEFAULT '[]',
                details TEXT NOT NULL DEFAULT '[]',
                transcript TEXT NOT NULL DEFAULT '',
                topics TEXT NOT NULL DEFAULT '[]',
                actions TEXT NOT NULL DEFAULT '[]',
                key_moments TEXT NOT NULL DEFAULT '[]',
                marks TEXT NOT NULL DEFAULT '[]',
                duration_ms INTEGER NOT NULL DEFAULT 0,
                error TEXT,
                deleted_at INTEGER,
                embedding BLOB,
                suggestion TEXT,
                audio TEXT,
                audio_ms INTEGER NOT NULL DEFAULT 0,
                user_title INTEGER NOT NULL DEFAULT 0,
                meta TEXT)"""
        )
        db.execSQL("CREATE TABLE collections(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL UNIQUE COLLATE NOCASE, created INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE card_collections(card_id INTEGER NOT NULL, collection_id INTEGER NOT NULL, PRIMARY KEY(card_id, collection_id))")
        db.execSQL(
            """CREATE TABLE items(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                card_id INTEGER,
                kind TEXT NOT NULL,
                title TEXT NOT NULL,
                start INTEGER, end_time INTEGER,
                all_day INTEGER NOT NULL DEFAULT 0,
                location TEXT NOT NULL DEFAULT '',
                done INTEGER NOT NULL DEFAULT 0,
                created INTEGER NOT NULL,
                suggested INTEGER NOT NULL DEFAULT 0,
                source_capture_id TEXT,
                delete_source_on_complete INTEGER NOT NULL DEFAULT 0,
                calendar_event_id INTEGER)"""
        )
        db.execSQL(MessageDao.CREATE_TABLE)
        createIndices(db)
        // FTS5 is part of the SQLite bundled with supported Android versions; the guard only keeps
        // an unusual build from preventing the app from opening its database.
        runCatching { createCardSearch(db) }
    }

    // Version 2: tasks and events the AI finds are stored as suggestions (suggested = 1) and only
    // become real items, with reminders, when the person taps to add them.
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) db.execSQL("ALTER TABLE items ADD COLUMN suggested INTEGER NOT NULL DEFAULT 0")
        // Version 3: a voice note held down on the photo/screenshot screen is kept with the picture.
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE cards ADD COLUMN audio TEXT")
            db.execSQL("ALTER TABLE cards ADD COLUMN audio_ms INTEGER NOT NULL DEFAULT 0")
        }
        // Version 4: a title the person typed is kept across analyses; a shared link's public
        // preview or a document's type and page count (JSON, see Meta).
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE cards ADD COLUMN user_title INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE cards ADD COLUMN meta TEXT")
        }
        // Version 5: a task remembers the capture it came from and can delete it on completion.
        // Each ALTER is guarded: an interrupted or already-partially-applied upgrade keeps working.
        if (oldVersion < 5) {
            runCatching { db.execSQL("ALTER TABLE items ADD COLUMN source_capture_id TEXT") }
            runCatching { db.execSQL("ALTER TABLE items ADD COLUMN delete_source_on_complete INTEGER NOT NULL DEFAULT 0") }
        }
        // Version 6: events synced to the phone calendar remember their CalendarContract id.
        if (oldVersion < 6) {
            runCatching { db.execSQL("ALTER TABLE items ADD COLUMN calendar_event_id INTEGER") }
        }
        // Version 7: integrated Messages module (captured message notifications and their state).
        if (oldVersion < 7) {
            db.execSQL(MessageDao.CREATE_TABLE)
        }
        // Version 8: indexes for the lookups every screen makes, plus an FTS5 index over the text a
        // capture holds. Triggers keep it in sync, so searching no longer loads the whole table.
        if (oldVersion < 8) {
            runCatching { createIndices(db) }
            runCatching { createCardSearch(db) }
        }
    }
}

/** Indexes for the columns the app filters and sorts by (cards, items, collections, messages). */
private fun createIndices(db: SQLiteDatabase) {
    listOf(
        "CREATE INDEX IF NOT EXISTS idx_cards_deleted_created ON cards(deleted_at, created DESC)",
        "CREATE INDEX IF NOT EXISTS idx_cards_deleted_type_created ON cards(deleted_at, type, created DESC)",
        "CREATE INDEX IF NOT EXISTS idx_cards_status ON cards(status)",
        "CREATE INDEX IF NOT EXISTS idx_items_card ON items(card_id)",
        "CREATE INDEX IF NOT EXISTS idx_items_suggested_done ON items(suggested, done)",
        "CREATE INDEX IF NOT EXISTS idx_items_kind ON items(kind)",
        "CREATE INDEX IF NOT EXISTS idx_card_collections_collection ON card_collections(collection_id)",
        "CREATE INDEX IF NOT EXISTS idx_messages_status_timestamp ON messages(status, timestamp DESC)",
        "CREATE INDEX IF NOT EXISTS idx_messages_pending_sender ON messages(status, package_name, sender)",
    ).forEach { db.execSQL(it) }
}

/**
 * FTS5 index over the text of every capture, with triggers that mirror inserts, updates and
 * deletes. Existing rows are backfilled once, when the index is first created.
 */
private fun createCardSearch(db: SQLiteDatabase) {
    db.execSQL(
        """CREATE VIRTUAL TABLE IF NOT EXISTS cards_fts USING fts5(
            title, note, summary, transcript, tags, topics, actions, key_moments, details)"""
    )
    db.execSQL(
        """CREATE TRIGGER IF NOT EXISTS cards_fts_ai AFTER INSERT ON cards BEGIN
            INSERT INTO cards_fts(rowid, title, note, summary, transcript, tags, topics, actions, key_moments, details)
            VALUES (new.id, new.title, new.note, new.summary, new.transcript, new.tags, new.topics, new.actions, new.key_moments, new.details);
        END"""
    )
    db.execSQL(
        """CREATE TRIGGER IF NOT EXISTS cards_fts_ad AFTER DELETE ON cards BEGIN
            DELETE FROM cards_fts WHERE rowid = old.id;
        END"""
    )
    db.execSQL(
        """CREATE TRIGGER IF NOT EXISTS cards_fts_au AFTER UPDATE ON cards BEGIN
            DELETE FROM cards_fts WHERE rowid = old.id;
            INSERT INTO cards_fts(rowid, title, note, summary, transcript, tags, topics, actions, key_moments, details)
            VALUES (new.id, new.title, new.note, new.summary, new.transcript, new.tags, new.topics, new.actions, new.key_moments, new.details);
        END"""
    )
    val empty = db.rawQuery("SELECT COUNT(*) FROM cards_fts", null).use { it.moveToFirst() && it.getLong(0) == 0L }
    if (empty) {
        db.execSQL(
            """INSERT INTO cards_fts(rowid, title, note, summary, transcript, tags, topics, actions, key_moments, details)
               SELECT id, title, note, summary, transcript, tags, topics, actions, key_moments, details FROM cards"""
        )
    }
}

class Repo(private val ctx: Context) {
    @Volatile private var db: SQLiteDatabase = Db(ctx).writableDatabase
    private val dbLock = ReentrantReadWriteLock()

    private inline fun <T> readDb(block: () -> T): T {
        val l = dbLock.readLock()
        l.lock()
        try { return block() } finally { l.unlock() }
    }

    private inline fun <T> writeDb(block: () -> T): T {
        val l = dbLock.writeLock()
        l.lock()
        try { return block() } finally { l.unlock() }
    }

    /** Tables a screen can watch independently, so unrelated writes don't force a reload. */
    enum class Table { CARDS, ITEMS, MESSAGES, COLLECTIONS }

    /** Bumped on every change, for screens that read several tables at once. */
    val changes = MutableStateFlow(0)
    private val tableChanges = Table.entries.associateWith { MutableStateFlow(0) }

    /** The change counter of one table (cards, items, messages or collections). */
    fun changesFor(table: Table): StateFlow<Int> = tableChanges.getValue(table)

    private fun bump(vararg tables: Table) {
        synchronized(changes) {
            changes.value = changes.value + 1
            tables.forEach { tableChanges.getValue(it).value = tableChanges.getValue(it).value + 1 }
        }
    }

    private fun bumpAll() = bump(*Table.entries.toTypedArray())

    fun capturesDir(): File = File(ctx.filesDir, "captures").apply { mkdirs() }
    fun newFile(ext: String): File =
        File(capturesDir(), "${System.currentTimeMillis()}_${(1000..9999).random()}.$ext")

    // ---------- cards ----------

    fun insertCard(
        type: String,
        note: String = "",
        file: String? = null,
        mime: String? = null,
        sourceApp: String? = null,
        durationMs: Long = 0,
        marks: List<Long> = emptyList(),
        status: String = Status.PENDING,
        audio: String? = null,
        audioMs: Long = 0,
        meta: String? = null,
    ): Long {
        val v = ContentValues().apply {
            put("type", type)
            put("meta", meta)
            put("created", System.currentTimeMillis())
            put("note", note)
            put("file", file)
            put("mime", mime)
            put("source_app", sourceApp)
            put("duration_ms", durationMs)
            put("marks", Json.longs(marks))
            put("status", status)
            put("audio", audio)
            put("audio_ms", audioMs)
        }
        val id = writeDb { db.insert("cards", null, v) }
        bump(Table.CARDS)
        return id
    }

    fun card(id: Long): Card? =
        readDb {
            db.rawQuery("SELECT * FROM cards WHERE id=?", arrayOf(id.toString())).use { c ->
                if (c.moveToFirst()) c.toCard() else null
            }
        }

    fun cards(type: String? = null): List<Card> {
        val sql = if (type == null) "SELECT * FROM cards WHERE deleted_at IS NULL ORDER BY created DESC"
        else "SELECT * FROM cards WHERE deleted_at IS NULL AND type=? ORDER BY created DESC"
        val args = if (type == null) null else arrayOf(type)
        return readDb {
            db.rawQuery(sql, args).use { c -> buildList { while (c.moveToNext()) add(c.toCard()) } }
        }
    }

    fun cardsWithStatus(vararg statuses: String): List<Card> {
        val marks = statuses.joinToString(",") { "?" }
        return readDb {
            db.rawQuery(
                "SELECT * FROM cards WHERE deleted_at IS NULL AND status IN ($marks) ORDER BY created",
                arrayOf(*statuses)
            ).use { c -> buildList { while (c.moveToNext()) add(c.toCard()) } }
        }
    }

    fun trash(): List<Card> =
        readDb {
            db.rawQuery("SELECT * FROM cards WHERE deleted_at IS NOT NULL ORDER BY deleted_at DESC", null)
                .use { c -> buildList { while (c.moveToNext()) add(c.toCard()) } }
        }

    /**
     * Ids of the captures whose text matches every word of [query], newest first. Uses the FTS5
     * index (see [createCardSearch]), so it reads only the matches instead of the whole table.
     * Returns an empty list when the query is blank or the index is unavailable.
     */
    fun searchCardIds(query: String, limit: Int = 200): List<Long> {
        val words = query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        val match = words.joinToString(" AND ") { "\"" + it.replace("\"", "\"\"") + "\"*" }
        return runCatching {
            readDb {
                db.rawQuery(
                    """SELECT c.id FROM cards c JOIN cards_fts ON cards_fts.rowid = c.id
                       WHERE cards_fts MATCH ? AND c.deleted_at IS NULL
                       ORDER BY c.created DESC LIMIT ?""",
                    arrayOf(match, limit.toString())
                ).use { c -> buildList { while (c.moveToNext()) add(c.getLong(0)) } }
            }
        }.getOrDefault(emptyList())
    }

    fun update(id: Long, v: ContentValues) {
        writeDb { db.update("cards", v, "id=?", arrayOf(id.toString())) }
        bump(Table.CARDS)
    }

    fun setStatus(id: Long, status: String, error: String? = null) =
        update(id, ContentValues().apply { put("status", status); put("error", error) })

    fun setNote(id: Long, note: String) = update(id, ContentValues().apply { put("note", Meta.fixDomainSpaces(note)) })
    fun setTags(id: Long, tags: List<String>) = update(id, ContentValues().apply { put("tags", Json.strings(tags)) })
    /** A title typed by the person: kept across analyses (an empty one hands the title back to the analysis). */
    fun setTitle(id: Long, title: String) = update(id, ContentValues().apply {
        put("title", title.trim()); put("user_title", if (title.isBlank()) 0 else 1)
    })

    /** Facts found by code, as JSON: a document's type and pages, a link's public preview (see [Meta]). */
    fun setMeta(id: Long, json: String?) = update(id, ContentValues().apply { put("meta", json) })
    fun setSuggestion(id: Long, s: Suggestion?) =
        update(id, ContentValues().apply { put("suggestion", Json.suggestion(s)) })

    fun setEmbedding(id: Long, e: FloatArray?) =
        update(id, ContentValues().apply { put("embedding", e?.let { floatsToBytes(it) }) })

    /** Drops every search index (after the search model changes) so they are rebuilt. */
    fun clearEmbeddings() {
        writeDb { db.execSQL("UPDATE cards SET embedding = NULL") }
        bump(Table.CARDS)
    }

    fun moveToTrash(id: Long) {
        deleteCalendarEventsForCard(id)
        update(id, ContentValues().apply { put("deleted_at", System.currentTimeMillis()) })
        writeDb { db.delete("items", "card_id=?", arrayOf(id.toString())) }
        bump(Table.ITEMS)
    }

    fun restore(id: Long) = update(id, ContentValues().apply { putNull("deleted_at") })

    fun deleteForever(id: Long) {
        card(id)?.let { c ->
            c.file?.let { File(it).delete() }; c.audio?.let { File(it).delete() }
            // Pictures made for the card: a document's cover, a link's preview picture.
            listOfNotNull(Meta.doc(c.meta)?.cover, Meta.link(c.meta)?.image).forEach { File(it).delete() }
        }
        deleteCalendarEventsForCard(id)
        writeDb {
            db.delete("cards", "id=?", arrayOf(id.toString()))
            db.delete("card_collections", "card_id=?", arrayOf(id.toString()))
            db.delete("items", "card_id=?", arrayOf(id.toString()))
        }
        bump(Table.CARDS, Table.ITEMS, Table.COLLECTIONS)
    }

    fun purgeTrash() {
        val cutoff = System.currentTimeMillis() - TRASH_DAYS * 24L * 3600_000L
        trash().filter { (it.deletedAt ?: 0) < cutoff }.forEach { deleteForever(it.id) }
    }

    fun embeddings(): List<Pair<Long, FloatArray>> =
        readDb {
            db.rawQuery("SELECT id, embedding FROM cards WHERE deleted_at IS NULL AND embedding IS NOT NULL", null)
                .use { c ->
                    buildList {
                        while (c.moveToNext()) add(c.getLong(0) to bytesToFloats(c.getBlob(1)))
                    }
                }
        }

    // ---------- collections ----------

    fun collections(): List<CollectionInfo> = readDb {
        db.rawQuery(
            """SELECT co.id, co.name, co.created,
                   (SELECT COUNT(*) FROM card_collections cc JOIN cards ca ON ca.id=cc.card_id
                     WHERE cc.collection_id=co.id AND ca.deleted_at IS NULL),
                   (SELECT ca.file FROM card_collections cc JOIN cards ca ON ca.id=cc.card_id
                     WHERE cc.collection_id=co.id AND ca.deleted_at IS NULL AND ca.type='image'
                     ORDER BY ca.created DESC LIMIT 1)
               FROM collections co ORDER BY co.created DESC""", null
        ).use { c ->
            buildList {
                while (c.moveToNext()) add(
                    CollectionInfo(c.getLong(0), c.getString(1), c.getLong(2), c.getInt(3), c.getStringOrNull(4))
                )
            }
        }
    }

    fun collection(id: Long): CollectionInfo? = collections().firstOrNull { it.id == id }

    /** Returns the new id, or -1 when a collection with that name already exists. */
    fun createCollection(name: String): Long {
        val clean = name.trim()
        if (clean.isEmpty()) return -1
        val id = writeDb {
            val exists = db.rawQuery("SELECT id FROM collections WHERE name=? COLLATE NOCASE", arrayOf(clean))
                .use { it.moveToFirst() }
            if (exists) -1L else db.insert("collections", null, ContentValues().apply {
                put("name", clean); put("created", System.currentTimeMillis())
            })
        }
        if (id >= 0) bump(Table.COLLECTIONS)
        return id
    }

    fun renameCollection(id: Long, name: String): Boolean {
        val clean = name.trim()
        if (clean.isEmpty()) return false
        val renamed = writeDb {
            val clash = db.rawQuery(
                "SELECT id FROM collections WHERE name=? COLLATE NOCASE AND id<>?", arrayOf(clean, id.toString())
            ).use { it.moveToFirst() }
            if (clash) false else {
                db.update("collections", ContentValues().apply { put("name", clean) }, "id=?", arrayOf(id.toString()))
                true
            }
        }
        if (renamed) bump(Table.COLLECTIONS)
        return renamed
    }

    fun deleteCollection(id: Long) {
        writeDb {
            db.delete("collections", "id=?", arrayOf(id.toString()))
            db.delete("card_collections", "collection_id=?", arrayOf(id.toString()))
        }
        bump(Table.COLLECTIONS)
    }

    fun addToCollection(cardId: Long, collectionId: Long) {
        writeDb {
            db.insertWithOnConflict("card_collections", null, ContentValues().apply {
                put("card_id", cardId); put("collection_id", collectionId)
            }, SQLiteDatabase.CONFLICT_IGNORE)
        }
        bump(Table.COLLECTIONS)
    }

    fun removeFromCollection(cardId: Long, collectionId: Long) {
        writeDb {
            db.delete("card_collections", "card_id=? AND collection_id=?", arrayOf(cardId.toString(), collectionId.toString()))
        }
        bump(Table.COLLECTIONS)
    }

    fun collectionCards(collectionId: Long): List<Card> = readDb {
        db.rawQuery(
            """SELECT ca.* FROM cards ca JOIN card_collections cc ON cc.card_id=ca.id
               WHERE cc.collection_id=? AND ca.deleted_at IS NULL ORDER BY ca.created DESC""",
            arrayOf(collectionId.toString())
        ).use { c -> buildList { while (c.moveToNext()) add(c.toCard()) } }
    }

    fun cardCollectionIds(cardId: Long): List<Long> =
        readDb {
            db.rawQuery("SELECT collection_id FROM card_collections WHERE card_id=?", arrayOf(cardId.toString()))
                .use { c -> buildList { while (c.moveToNext()) add(c.getLong(0)) } }
        }

    // ---------- tasks and events ----------

    fun addItem(
        kind: String, title: String, start: Long?, end: Long?, allDay: Boolean,
        location: String = "", cardId: Long? = null, suggested: Boolean = false,
        sourceCaptureId: String? = null, deleteSourceOnComplete: Boolean = false,
        calendarEventId: Long? = null,
    ): Long {
        val id = writeDb {
            db.insert("items", null, ContentValues().apply {
                put("card_id", cardId); put("kind", kind); put("title", title.trim())
                put("start", start); put("end_time", end); put("all_day", if (allDay) 1 else 0)
                put("location", location); put("created", System.currentTimeMillis())
                put("suggested", if (suggested) 1 else 0)
                put("source_capture_id", sourceCaptureId ?: cardId?.toString())
                put("delete_source_on_complete", if (deleteSourceOnComplete) 1 else 0)
                put("calendar_event_id", calendarEventId)
            })
        }
        // A real event (manual or auto-created, not a suggestion) syncs to the phone calendar.
        if (kind == "event" && !suggested && calendarEventId == null && CalendarSync.shouldSync(ctx)) {
            item(id)?.let { added ->
                CalendarSync.insertEvent(ctx, added)?.let { eventId ->
                    writeDb { db.update("items", ContentValues().apply { put("calendar_event_id", eventId) }, "id=?", arrayOf(id.toString())) }
                }
            }
        }
        bump(Table.ITEMS)
        return id
    }

    /** The person tapped to add a suggestion: it becomes a real task or event. */
    fun confirmItem(id: Long, deleteSourceOnComplete: Boolean? = null): PlanItem? {
        writeDb {
            db.update("items", ContentValues().apply {
                put("suggested", 0)
                if (deleteSourceOnComplete != null) put("delete_source_on_complete", if (deleteSourceOnComplete) 1 else 0)
            }, "id=?", arrayOf(id.toString()))
        }
        bump(Table.ITEMS)
        item(id)?.let { current ->
            if (current.kind == "event" && current.calendarEventId == null && CalendarSync.shouldSync(ctx)) {
                CalendarSync.insertEvent(ctx, current)?.let { eventId ->
                    writeDb { db.update("items", ContentValues().apply { put("calendar_event_id", eventId) }, "id=?", arrayOf(id.toString())) }
                    bump(Table.ITEMS)
                }
            }
        }
        return item(id)
    }

    fun setCalendarEventId(id: Long, eventId: Long?) {
        writeDb { db.update("items", ContentValues().apply { put("calendar_event_id", eventId) }, "id=?", arrayOf(id.toString())) }
        bump(Table.ITEMS)
    }

    /**
     * Marks a task done/undone. When a task marked done asked to delete its source capture,
     * the capture row and its media file on disk are removed as well.
     */
    fun setItemDone(id: Long, done: Boolean): PlanItem? {
        val current = item(id) ?: return null
        updateItem(current.copy(done = done))
        if (done && current.kind == "task" && current.deleteSourceOnComplete) {
            val captureId = current.sourceCaptureId?.toLongOrNull() ?: current.cardId
            if (captureId != null && captureId > 0) deleteForever(captureId)
        }
        return current.copy(done = done)
    }

    /** Suggestions found in captures that the person hasn't added or dismissed yet. */
    fun suggestedItems(): List<PlanItem> =
        readDb {
            db.rawQuery("SELECT * FROM items WHERE suggested=1 AND done=0 ORDER BY start IS NULL, start, created DESC", null)
                .use { c -> buildList { while (c.moveToNext()) add(c.toItem()) } }
        }

    fun updateItem(item: PlanItem) {
        var eventId = item.calendarEventId
        // Converting an event back to a task removes it from the phone calendar.
        if (item.kind != "event" && eventId != null) {
            CalendarSync.deleteEvent(ctx, eventId)
            eventId = null
        } else if (item.kind == "event") {
            if (eventId != null) {
                CalendarSync.updateEvent(ctx, item)
            } else if (CalendarSync.shouldSync(ctx)) {
                eventId = CalendarSync.insertEvent(ctx, item)
            }
        }
        writeDb {
            db.update("items", ContentValues().apply {
                put("kind", item.kind); put("title", item.title); put("start", item.start)
                put("end_time", item.end); put("all_day", if (item.allDay) 1 else 0)
                put("location", item.location); put("done", if (item.done) 1 else 0)
                put("source_capture_id", item.sourceCaptureId ?: item.cardId?.toString())
                put("delete_source_on_complete", if (item.deleteSourceOnComplete) 1 else 0)
                put("calendar_event_id", eventId)
            }, "id=?", arrayOf(item.id.toString()))
        }
        bump(Table.ITEMS)
    }

    fun deleteItem(id: Long) {
        item(id)?.let { current ->
            if (current.calendarEventId != null) CalendarSync.deleteEvent(ctx, current.calendarEventId)
        }
        writeDb { db.delete("items", "id=?", arrayOf(id.toString())) }
        bump(Table.ITEMS)
    }

    private fun deleteCalendarEventsForCard(cardId: Long) {
        val eventIds = readDb {
            db.rawQuery("SELECT calendar_event_id FROM items WHERE card_id=? AND calendar_event_id IS NOT NULL", arrayOf(cardId.toString()))
                .use { c -> buildList { while (c.moveToNext()) add(c.getLong(0)) } }
        }
        eventIds.forEach { CalendarSync.deleteEvent(ctx, it) }
    }

    fun item(id: Long): PlanItem? =
        readDb {
            db.rawQuery("SELECT * FROM items WHERE id=?", arrayOf(id.toString())).use { c ->
                if (c.moveToFirst()) c.toItem() else null
            }
        }

    fun items(kind: String? = null): List<PlanItem> {
        val sql = if (kind == null) "SELECT * FROM items WHERE suggested=0 ORDER BY done, start IS NULL, start, created DESC"
        else "SELECT * FROM items WHERE suggested=0 AND kind=? ORDER BY done, start IS NULL, start, created DESC"
        return readDb {
            db.rawQuery(sql, kind?.let { arrayOf(it) }).use { c ->
                buildList { while (c.moveToNext()) add(c.toItem()) }
            }
        }
    }

    fun itemsForCard(cardId: Long): List<PlanItem> =
        readDb {
            db.rawQuery("SELECT * FROM items WHERE card_id=? ORDER BY start", arrayOf(cardId.toString()))
                .use { c -> buildList { while (c.moveToNext()) add(c.toItem()) } }
        }

    fun deleteItemsForCard(cardId: Long) {
        deleteCalendarEventsForCard(cardId)
        writeDb { db.delete("items", "card_id=?", arrayOf(cardId.toString())) }
        bump(Table.ITEMS)
    }

    // ---------- backup ----------

    /** Flushes the SQLite WAL so space.db is a complete, self-contained file. */
    fun checkpointWal() {
        writeDb {
            runCatching {
                db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
            }
        }
    }

    fun databaseFile(): File = ctx.getDatabasePath("space.db")

    /** Closes the open database, replaces space.db with [source] and reopens it (running migrations). */
    fun replaceDatabase(source: File): Boolean {
        val target = databaseFile()
        val backup = File(target.path + ".restore-bak")
        val l = dbLock.writeLock()
        l.lock()
        try {
            return try {
                runCatching { db.close() }
                if (target.exists()) target.copyTo(backup, overwrite = true)
                target.parentFile?.mkdirs()
                File(target.path + "-wal").delete()
                File(target.path + "-shm").delete()
                source.copyTo(target, overwrite = true)
                db = Db(ctx).writableDatabase
                backup.delete()
                bumpAll()
                true
            } catch (_: Exception) {
                runCatching {
                    if (backup.exists()) backup.copyTo(target, overwrite = true)
                    File(target.path + "-wal").delete()
                    File(target.path + "-shm").delete()
                    db = Db(ctx).writableDatabase
                }
                backup.delete()
                false
            }
        } finally {
            l.unlock()
        }
    }

    fun notifyDataChanged() = bumpAll()

    /** DAO for the messages table in the same space.db database. */
    fun messageDao(): MessageDao = MessageDao({ db }, { bump(Table.MESSAGES) })

    // ---------- helpers ----------

    private fun Cursor.str(name: String): String = getString(getColumnIndexOrThrow(name)) ?: ""
    private fun Cursor.strOrNull(name: String): String? = getColumnIndex(name).let { if (it < 0 || isNull(it)) null else getString(it) }
    private fun Cursor.bool(name: String, d: Boolean = false): Boolean = getColumnIndex(name).let { if (it < 0) d else getInt(it) == 1 }
    private fun Cursor.getStringOrNull(i: Int): String? = if (isNull(i)) null else getString(i)
    private fun Cursor.lng(name: String): Long = getLong(getColumnIndexOrThrow(name))
    private fun Cursor.lngOrNull(name: String): Long? = getColumnIndexOrThrow(name).let { if (isNull(it)) null else getLong(it) }

    private fun Cursor.toCard(): Card {
        val embIdx = getColumnIndexOrThrow("embedding")
        return Card(
            id = lng("id"), type = str("type"), created = lng("created"), title = str("title"),
            note = str("note"), file = strOrNull("file"), mime = strOrNull("mime"),
            sourceApp = strOrNull("source_app"), status = str("status"), summary = str("summary"),
            tags = Json.parseStrings(str("tags")), details = Json.parseDetails(str("details")),
            transcript = str("transcript"), topics = Json.parseStrings(str("topics")),
            actions = Json.parseStrings(str("actions")), keyMoments = Json.parseStrings(str("key_moments")),
            marks = Json.parseLongs(str("marks")), durationMs = lng("duration_ms"),
            error = strOrNull("error"), deletedAt = lngOrNull("deleted_at"),
            embedding = if (isNull(embIdx)) null else bytesToFloats(getBlob(embIdx)),
            suggestion = Json.parseSuggestion(strOrNull("suggestion")),
            audio = strOrNull("audio"), audioMs = lng("audio_ms"),
            userTitle = lng("user_title") == 1L, meta = strOrNull("meta"),
        )
    }

    private fun Cursor.toItem() = PlanItem(
        id = lng("id"), cardId = lngOrNull("card_id"), kind = str("kind"), title = str("title"),
        start = lngOrNull("start"), end = lngOrNull("end_time"), allDay = lng("all_day") == 1L,
        location = str("location"), done = lng("done") == 1L, created = lng("created"),
        suggested = lng("suggested") == 1L,
        sourceCaptureId = strOrNull("source_capture_id") ?: lngOrNull("card_id")?.toString(),
        deleteSourceOnComplete = bool("delete_source_on_complete"),
        calendarEventId = getColumnIndex("calendar_event_id").let { i ->
            if (i < 0 || isNull(i)) null else getLong(i)
        },
    )

    companion object {
        fun floatsToBytes(f: FloatArray): ByteArray {
            val b = ByteBuffer.allocate(f.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            f.forEach { b.putFloat(it) }
            return b.array()
        }

        fun bytesToFloats(b: ByteArray): FloatArray {
            val buf = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
            return FloatArray(b.size / 4) { buf.getFloat() }
        }
    }
}
