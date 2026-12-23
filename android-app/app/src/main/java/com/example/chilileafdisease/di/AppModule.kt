package com.example.chilileafdisease.di

import android.content.Context
import com.example.chilileafdisease.core.AndroidAppLogger
import com.example.chilileafdisease.core.AppLogger
import com.example.chilileafdisease.core.DefaultDispatcherProvider
import com.example.chilileafdisease.core.DispatcherProvider
import com.example.chilileafdisease.data.HistoryRepository
import com.example.chilileafdisease.data.LocalImageSource
import com.example.chilileafdisease.domain.AbstainPolicy
import com.example.chilileafdisease.domain.CameraPhotoStorage
import com.example.chilileafdisease.domain.HistoryStore
import com.example.chilileafdisease.domain.ImageSourceReader
import com.example.chilileafdisease.domain.LeafClassifierEngine
import com.example.chilileafdisease.ml.ChiliLeafClassifier
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Modul Hilt DI produksi yang mengikat implementasi `data/` dan `ml/` ke antarmuka `domain/`
 * serta menyediakan utilitas `core/`.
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
    fun provideHistoryStore(
        @ApplicationContext context: Context
    ): HistoryStore = HistoryRepository.create(context)

    @Provides
    @Singleton
    fun provideLocalImageSource(
        @ApplicationContext context: Context
    ): LocalImageSource = LocalImageSource(context)

    @Provides
    @Singleton
    fun provideImageSourceReader(
        localImageSource: LocalImageSource
    ): ImageSourceReader = localImageSource

    @Provides
    @Singleton
    fun provideCameraPhotoStorage(
        localImageSource: LocalImageSource
    ): CameraPhotoStorage = localImageSource

    @Provides
    @Singleton
    fun provideLeafClassifierEngine(
        @ApplicationContext context: Context
    ): LeafClassifierEngine = ChiliLeafClassifier(context)

    @Provides
    @Singleton
    fun provideAbstainPolicy(): AbstainPolicy = AbstainPolicy
}
