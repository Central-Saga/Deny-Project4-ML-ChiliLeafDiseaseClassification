package com.example.chilileafdisease.di

import android.content.Context
import com.example.chilileafdisease.core.AndroidAppLogger
import com.example.chilileafdisease.core.AppLogger
import com.example.chilileafdisease.core.DefaultDispatcherProvider
import com.example.chilileafdisease.core.DispatcherProvider
import com.example.chilileafdisease.data.HistoryRepository
import com.example.chilileafdisease.data.ImageRepository
import com.example.chilileafdisease.domain.AbstainPolicy
import com.example.chilileafdisease.domain.CameraPhotoStorage
import com.example.chilileafdisease.domain.HistoryStore
import com.example.chilileafdisease.domain.ImageSourceReader
import com.example.chilileafdisease.domain.LeafClassifierEngine
import com.example.chilileafdisease.ml.ChiliLeafClassifier
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Modul Hilt DI produksi yang menyediakan utilitas `core/`, `ml/`, dan mengikat
 * seluruh `*Repository` di `data/` melalui `@Binds` (tanpa instansiasi manual).
 */
@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideDispatcherProvider(): DispatcherProvider = DefaultDispatcherProvider()

    @Provides
    @Singleton
    fun provideAppLogger(): AppLogger = AndroidAppLogger()

    @Provides
    @Singleton
    fun provideLeafClassifierEngine(
        @ApplicationContext context: Context
    ): LeafClassifierEngine = ChiliLeafClassifier(context)

    @Provides
    @Singleton
    fun provideAbstainPolicy(): AbstainPolicy = AbstainPolicy
}

@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryBindingsModule {

    @Binds
    @Singleton
    abstract fun bindHistoryStore(impl: HistoryRepository): HistoryStore

    @Binds
    @Singleton
    abstract fun bindImageSourceReader(impl: ImageRepository): ImageSourceReader

    @Binds
    @Singleton
    abstract fun bindCameraPhotoStorage(impl: ImageRepository): CameraPhotoStorage
}
