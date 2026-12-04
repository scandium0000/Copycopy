package com.purecopy.reader.data.repository.local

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
object LocalBookImportModule {
    @Provides
    @Singleton
    fun provideLocalBookFileStore(
        @ApplicationContext context: Context,
    ): LocalBookFileStore = LocalBookFileStore(File(context.filesDir, "library"))
}
