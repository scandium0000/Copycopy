package com.purecopy.reader.core.di

import android.content.Context
import androidx.room.Room
import com.purecopy.reader.core.database.BookshelfDao
import com.purecopy.reader.core.database.DownloadTaskDao
import com.purecopy.reader.core.database.LocalAssetDao
import com.purecopy.reader.core.database.LocalBookDao
import com.purecopy.reader.core.database.LocalChapterDao
import com.purecopy.reader.core.database.LocalImportJobDao
import com.purecopy.reader.core.database.LocalReadingProgressDao
import com.purecopy.reader.core.database.MIGRATION_1_2
import com.purecopy.reader.core.database.MIGRATION_2_3
import com.purecopy.reader.core.database.MIGRATION_3_4
import com.purecopy.reader.core.database.PureCopyDatabase
import com.purecopy.reader.core.database.ReadingHistoryDao
import com.purecopy.reader.domain.source.ContentSource
import com.purecopy.reader.source.copymanga.CopyMangaSource
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): PureCopyDatabase {
        return Room.databaseBuilder(
            context,
            PureCopyDatabase::class.java,
            "purecopy.db",
        )
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
            .build()
    }

    @Provides
    fun provideBookshelfDao(db: PureCopyDatabase): BookshelfDao = db.bookshelfDao()

    @Provides
    fun provideReadingHistoryDao(db: PureCopyDatabase): ReadingHistoryDao = db.readingHistoryDao()

    @Provides
    fun provideDownloadTaskDao(db: PureCopyDatabase): DownloadTaskDao = db.downloadTaskDao()

    @Provides
    fun provideLocalBookDao(db: PureCopyDatabase): LocalBookDao = db.localBookDao()

    @Provides
    fun provideLocalChapterDao(db: PureCopyDatabase): LocalChapterDao = db.localChapterDao()

    @Provides
    fun provideLocalAssetDao(db: PureCopyDatabase): LocalAssetDao = db.localAssetDao()

    @Provides
    fun provideLocalImportJobDao(db: PureCopyDatabase): LocalImportJobDao = db.localImportJobDao()

    @Provides
    fun provideLocalReadingProgressDao(db: PureCopyDatabase): LocalReadingProgressDao =
        db.localReadingProgressDao()
}

@Module
@InstallIn(SingletonComponent::class)
abstract class SourceModule {

    @Binds
    @Singleton
    abstract fun bindDefaultContentSource(impl: CopyMangaSource): ContentSource
}
