package io.github.yayaya142.photoframe.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** A photo of the current source. Immutable: changes go through [PhotoRepository]. */
data class Photo(
    val id: String,
    /** https address (Google), content address (device), or picked: for a copy of a picked photo. */
    val url: String,
    val width: Int,
    val height: Int,
    val takenAt: Long,
    val tzOffsetMs: Int?,
    /** Name of the cached file; null when not downloaded. Always null for device photos. */
    val file: String? = null,
    val bytes: Long = 0,
    /** Already shown in the current shuffle round. */
    val shown: Boolean = false,
    val lastShown: Long = 0,
    val hidden: Boolean = false,
    val place: String? = null,
    val favorite: Boolean = false,
) {
    /** Read in place from the device, without a copy of our own. */
    val isLocal get() = url.startsWith("content:")
    /** The folder a network photo lies in, "" when it lies in the shared folder itself. */
    val folder get() = if (url.startsWith("net:")) url.substringAfter(':').substringBeforeLast('/', "").substringAfterLast('/') else ""
    val ready get() = !hidden && (isLocal || file != null)
}

class PhotoDb(context: Context) : SQLiteOpenHelper(context, "photos.db", null, 2) {
    init { setWriteAheadLoggingEnabled(true) }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE photo(
                source TEXT NOT NULL, id TEXT NOT NULL, url TEXT NOT NULL,
                w INTEGER NOT NULL, h INTEGER NOT NULL, taken INTEGER NOT NULL, tz INTEGER,
                file TEXT, bytes INTEGER NOT NULL DEFAULT 0,
                shown INTEGER NOT NULL DEFAULT 0, lastShown INTEGER NOT NULL DEFAULT 0,
                hidden INTEGER NOT NULL DEFAULT 0, place TEXT, fav INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(source, id)) WITHOUT ROWID""",
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        if (old < 2) db.execSQL("ALTER TABLE photo ADD COLUMN fav INTEGER NOT NULL DEFAULT 0")
    }

    fun load(source: String): List<Photo> = readableDatabase.rawQuery(
        "SELECT id,url,w,h,taken,tz,file,bytes,shown,lastShown,hidden,place,fav FROM photo WHERE source=?",
        arrayOf(source),
    ).use { c ->
        ArrayList<Photo>(c.count).apply {
            while (c.moveToNext()) add(
                Photo(
                    c.getString(0), c.getString(1), c.getInt(2), c.getInt(3), c.getLong(4),
                    if (c.isNull(5)) null else c.getInt(5), c.getString(6), c.getLong(7),
                    c.getInt(8) != 0, c.getLong(9), c.getInt(10) != 0, c.getString(11), c.getInt(12) != 0,
                ),
            )
        }
    }

    fun save(source: String, photos: Collection<Photo>) = tx { db ->
        for (p in photos) db.insertWithOnConflict("photo", null, ContentValues(14).apply {
            put("source", source); put("id", p.id); put("url", p.url)
            put("w", p.width); put("h", p.height); put("taken", p.takenAt); put("tz", p.tzOffsetMs)
            put("file", p.file); put("bytes", p.bytes); put("shown", p.shown); put("lastShown", p.lastShown)
            put("hidden", p.hidden); put("place", p.place); put("fav", p.favorite)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun delete(source: String, ids: Collection<String>) = tx { db ->
        for (id in ids) db.delete("photo", "source=? AND id=?", arrayOf(source, id))
    }

    fun newRound(source: String) {
        writableDatabase.execSQL("UPDATE photo SET shown=0 WHERE source=?", arrayOf(source))
    }

    fun deleteOtherSources(keep: String) {
        writableDatabase.delete("photo", "source<>?", arrayOf(keep))
    }

    private inline fun tx(block: (SQLiteDatabase) -> Unit) {
        val db = writableDatabase
        db.beginTransaction()
        try { block(db); db.setTransactionSuccessful() } finally { db.endTransaction() }
    }
}
