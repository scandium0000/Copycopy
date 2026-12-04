package com.purecopy.reader.data.repository.local.parser

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object LocalBookParserModule {
    @Provides
    @Singleton
    fun provideLocalBookContentStore(
        @ApplicationContext context: Context,
    ): LocalBookContentStore = LocalBookContentStore(File(context.filesDir, "library"))

    @Provides
    @Singleton
    fun provideLocalBookParser(contentStore: LocalBookContentStore): LocalBookParser =
        LocalBookParser(contentStore)
}
