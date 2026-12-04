package com.purecopy.reader.core.database

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "ALTER TABLE reading_history ADD COLUMN anchorBlockIndex INTEGER NOT NULL DEFAULT 0"
        )
        db.execSQL(
            "ALTER TABLE reading_history ADD COLUMN scrollOffsetPx INTEGER NOT NULL DEFAULT 0"
        )
    }
}

@Database(
    entities = [
        BookshelfEntity::class,
        ReadingHistoryEntity::class,
        DownloadTaskEntity::class,
    ],
    version = 2,
    exportSchema = false,
)
abstract class PureCopyDatabase : RoomDatabase() {
    abstract fun bookshelfDao(): BookshelfDao
    abstract fun readingHistoryDao(): ReadingHistoryDao
    abstract fun downloadTaskDao(): DownloadTaskDao
}
