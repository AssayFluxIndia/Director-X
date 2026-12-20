package com.directorx.editor.engine

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import com.directorx.editor.engine.db.ProjectDatabase
import com.directorx.editor.engine.db.ProjectDao
import com.directorx.editor.nativeengine.NativeMediaEngine
import com.directorx.editor.nativeengine.NativeMediaEngineImpl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): ProjectDatabase {
        return Room.databaseBuilder(
            context,
            ProjectDatabase::class.java,
            ProjectDatabaseIdentity.resolve(context)
        )
            .setDriver(AndroidSQLiteDriver())
            .addMigrations(*ProjectDatabase.ALL_MIGRATIONS)
            .build()
    }

    @Provides
    fun provideProjectDao(db: ProjectDatabase): ProjectDao = db.projectDao()

    /** Application-owned scope for native jobs; individual jobs remain cancellable. */
    @Provides
    @Singleton
    fun provideNativeMediaScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Exposes the typed native media API to feature engines through Hilt. */
    @Provides
    @Singleton
    fun provideNativeMediaEngine(
        @ApplicationContext context: Context,
        scope: CoroutineScope,
    ): NativeMediaEngine = NativeMediaEngineImpl(context, scope)

    @Provides
    @Singleton
    fun provideMemoryTrimBreadcrumbStore(
        @ApplicationContext context: Context,
    ): MemoryTrimBreadcrumbStore {
        return MemoryTrimBreadcrumbStore.forContextFilesDir(context.filesDir)
    }
}
